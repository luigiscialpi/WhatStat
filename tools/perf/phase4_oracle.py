#!/usr/bin/env python3
"""Phase 4 SQL oracle, EXPLAIN QUERY PLAN verifier (B-5), parity checker (B-6), and SQLite bench."""

# Source reference: branch chatstat, commit a899f8af (MessageDao.kt).
# Legacy queries copied from MessageDao.kt before Phase 4 rewrites.

from __future__ import annotations

import argparse
import json
import shutil
import sqlite3
import statistics
import sys
import tempfile
import time
from collections import Counter
from pathlib import Path
from typing import Any


SOURCE_COMMIT = "a899f8af"


def has_column(connection: sqlite3.Connection, table_name: str, column_name: str) -> bool:
    rows = connection.execute(f"PRAGMA table_info({table_name})").fetchall()
    return any(str(row[1]).lower() == column_name.lower() for row in rows)


def build_legacy_get_media_files(
    *,
    has_duration: bool,
    chat_id: int | None = None,
    jid: str | None = None,
    start_time: int | None = None,
    end_time: int | None = None,
    include_stickers: bool = False,
) -> tuple[str, list[Any]]:
    dur_expr = "media_duration" if has_duration else "NULL AS media_duration"
    base = f"""
    WITH all_media AS (
        SELECT message_row_id, file_path, mime_type, {dur_expr} FROM message_media
        UNION ALL
        SELECT message_row_id, file_path, mime_type, NULL FROM addon_message_media
    )
    SELECT
        mm.file_path AS file_path,
        CASE
            WHEN mm.mime_type IS NOT NULL THEN mm.mime_type
            WHEN m.message_type = 1 THEN 'image/jpeg'
            WHEN m.message_type = 2 THEN 'audio/ogg'
            WHEN m.message_type = 3 THEN 'video/mp4'
            WHEN m.message_type = 13 THEN 'video/mp4'
            ELSE 'application/octet-stream'
        END AS mime_type,
        m.timestamp AS timestamp,
        mm.message_row_id AS message_row_id,
        mm.media_duration AS media_duration
    FROM message m
    JOIN all_media mm ON m._id = mm.message_row_id
    """
    conditions, args = _media_files_conditions(
        chat_id=chat_id,
        jid=jid,
        start_time=start_time,
        end_time=end_time,
        include_stickers=include_stickers,
        alias="mm",
    )
    return base + " WHERE " + " AND ".join(conditions) + " ORDER BY m.timestamp DESC", args


def build_rewritten_get_media_files(
    *,
    has_duration: bool,
    chat_id: int | None = None,
    jid: str | None = None,
    start_time: int | None = None,
    end_time: int | None = None,
    include_stickers: bool = False,
) -> tuple[str, list[Any]]:
    dur_expr = "mm.media_duration AS media_duration" if has_duration else "NULL AS media_duration"

    def branch(table: str, duration_sql: str) -> tuple[str, list[Any]]:
        conditions, args = _media_files_conditions(
            chat_id=chat_id,
            jid=jid,
            start_time=start_time,
            end_time=end_time,
            include_stickers=include_stickers,
            alias="mm",
        )
        sql = f"""
        SELECT
            mm.file_path AS file_path,
            CASE
                WHEN mm.mime_type IS NOT NULL THEN mm.mime_type
                WHEN m.message_type = 1 THEN 'image/jpeg'
                WHEN m.message_type = 2 THEN 'audio/ogg'
                WHEN m.message_type = 3 THEN 'video/mp4'
                WHEN m.message_type = 13 THEN 'video/mp4'
                ELSE 'application/octet-stream'
            END AS mime_type,
            m.timestamp AS timestamp,
            mm.message_row_id AS message_row_id,
            {duration_sql}
        FROM message m
        JOIN {table} mm ON m._id = mm.message_row_id
        WHERE {" AND ".join(conditions)}
        """
        return sql, args

    sql1, args1 = branch("message_media", dur_expr)
    sql2, args2 = branch("addon_message_media", "NULL AS media_duration")
    return f"{sql1}\nUNION ALL\n{sql2}\nORDER BY timestamp DESC", args1 + args2


def _media_files_conditions(
    *,
    chat_id: int | None,
    jid: str | None,
    start_time: int | None,
    end_time: int | None,
    include_stickers: bool,
    alias: str,
) -> tuple[list[str], list[Any]]:
    conditions: list[str] = []
    args: list[Any] = []
    if chat_id is not None and jid is not None:
        conditions.append("m.chat_row_id = ?")
        args.append(str(chat_id))
        if jid == "me@s.whatsapp.net":
            conditions.append("m.from_me = 1")
        else:
            conditions.append(
                """(
                    m.sender_jid_row_id IN (
                        SELECT _id FROM jid WHERE raw_string = ?
                        UNION
                        SELECT lid_row_id FROM jid_map WHERE jid_row_id = (SELECT _id FROM jid WHERE raw_string = ?)
                    )
                    OR (m.from_me = 0 AND m.sender_jid_row_id = 0)
                )"""
            )
            args.extend((jid, jid))
    elif chat_id is not None:
        conditions.append("m.chat_row_id = ?")
        args.append(str(chat_id))
    elif jid is not None:
        conditions.append("m.chat_row_id = (SELECT c._id FROM chat c JOIN jid j ON c.jid_row_id = j._id WHERE j.raw_string = ?)")
        args.append(jid)

    if start_time is not None:
        conditions.append("m.timestamp >= ?")
        args.append(str(start_time))
    if end_time is not None:
        conditions.append("m.timestamp <= ?")
        args.append(str(end_time))

    conditions.append("m.message_type != 7")
    if not include_stickers:
        conditions.append("m.message_type != 20")

    sticker_or = " OR m.message_type = 20" if include_stickers else ""
    conditions.append(
        f"({alias}.mime_type LIKE 'image/%' OR {alias}.mime_type LIKE 'video/%' OR {alias}.mime_type LIKE 'audio/%' "
        f"OR ({alias}.mime_type IS NULL AND m.message_type IN (1, 2, 3, 13)){sticker_or})"
    )
    return conditions, args


def build_legacy_get_media_stats(
    *,
    chat_id: int,
    start_time: int | None = None,
    end_time: int | None = None,
    include_stickers: bool = False,
) -> tuple[str, list[Any]]:
    sticker_filter = "" if include_stickers else "AND m.message_type != 20"
    conditions = [f"m.chat_row_id = ? AND m.message_type != 7 {sticker_filter}"]
    args: list[Any] = [str(chat_id)]
    if start_time is not None:
        conditions.append("m.timestamp >= ?")
        args.append(str(start_time))
    if end_time is not None:
        conditions.append("m.timestamp <= ?")
        args.append(str(end_time))
    sql = f"""
    WITH all_media AS (
        SELECT message_row_id, mime_type, file_size FROM message_media
        UNION ALL
        SELECT message_row_id, mime_type, file_size FROM addon_message_media
    )
    SELECT
        CASE
            WHEN mm.mime_type IS NOT NULL THEN mm.mime_type
            WHEN m.message_type = 1 THEN 'image/jpeg'
            WHEN m.message_type = 2 THEN 'audio/ogg'
            WHEN m.message_type = 3 THEN 'video/mp4'
            WHEN m.message_type = 13 THEN 'video/mp4'
            ELSE 'unknown'
        END AS mime_type,
        COUNT(*) AS count,
        COALESCE(SUM(mm.file_size), 0) AS total_size
    FROM message m
    JOIN all_media mm ON m._id = mm.message_row_id
    WHERE {" AND ".join(conditions)}
    GROUP BY CASE
        WHEN mm.mime_type IS NOT NULL THEN mm.mime_type
        WHEN m.message_type = 1 THEN 'image/jpeg'
        WHEN m.message_type = 2 THEN 'audio/ogg'
        WHEN m.message_type = 3 THEN 'video/mp4'
        WHEN m.message_type = 13 THEN 'video/mp4'
        ELSE 'unknown'
    END
    ORDER BY count DESC
    """
    return sql, args


def build_rewritten_get_media_stats(
    *,
    chat_id: int,
    start_time: int | None = None,
    end_time: int | None = None,
    include_stickers: bool = False,
) -> tuple[str, list[Any]]:
    sticker_filter = "" if include_stickers else "AND m.message_type != 20"
    conditions = [f"m.chat_row_id = ? AND m.message_type != 7 {sticker_filter}"]
    args: list[Any] = [str(chat_id)]
    if start_time is not None:
        conditions.append("m.timestamp >= ?")
        args.append(str(start_time))
    if end_time is not None:
        conditions.append("m.timestamp <= ?")
        args.append(str(end_time))
    where_sql = " AND ".join(conditions)

    def branch(table: str) -> str:
        return f"""
        SELECT
            CASE
                WHEN mm.mime_type IS NOT NULL THEN mm.mime_type
                WHEN m.message_type = 1 THEN 'image/jpeg'
                WHEN m.message_type = 2 THEN 'audio/ogg'
                WHEN m.message_type = 3 THEN 'video/mp4'
                WHEN m.message_type = 13 THEN 'video/mp4'
                ELSE 'unknown'
            END AS mime_type,
            mm.file_size AS file_size
        FROM message m
        JOIN {table} mm ON m._id = mm.message_row_id
        WHERE {where_sql}
        """

    sql = f"""
    SELECT mime_type, COUNT(*) AS count, COALESCE(SUM(file_size), 0) AS total_size
    FROM (
        {branch("message_media")}
        UNION ALL
        {branch("addon_message_media")}
    )
    GROUP BY mime_type
    ORDER BY count DESC
    """
    return sql, args + args


def build_legacy_get_media_count(
    *,
    start_time: int | None = None,
    end_time: int | None = None,
    include_stickers: bool = False,
) -> tuple[str, list[Any]]:
    sticker_filter = "" if include_stickers else "AND m.message_type != 20"
    conditions = [f"m.message_type != 7 {sticker_filter}"]
    args: list[Any] = []
    if start_time is not None:
        conditions.append("m.timestamp >= ?")
        args.append(str(start_time))
    if end_time is not None:
        conditions.append("m.timestamp <= ?")
        args.append(str(end_time))
    sql = f"""
    WITH all_media AS (
        SELECT message_row_id FROM message_media
        UNION ALL
        SELECT message_row_id FROM addon_message_media
    )
    SELECT COUNT(*)
    FROM message m
    JOIN all_media mm ON m._id = mm.message_row_id
    WHERE {" AND ".join(conditions)}
    """
    return sql, args


def build_rewritten_get_media_count(
    *,
    start_time: int | None = None,
    end_time: int | None = None,
    include_stickers: bool = False,
) -> tuple[str, list[Any]]:
    sticker_filter = "" if include_stickers else "AND m.message_type != 20"
    conditions = [f"m.message_type != 7 {sticker_filter}"]
    args: list[Any] = []
    if start_time is not None:
        conditions.append("m.timestamp >= ?")
        args.append(str(start_time))
    if end_time is not None:
        conditions.append("m.timestamp <= ?")
        args.append(str(end_time))
    where_sql = " AND ".join(conditions)
    sql = f"""
    SELECT
        (SELECT COUNT(*) FROM message m JOIN message_media mm ON m._id = mm.message_row_id WHERE {where_sql})
        +
        (SELECT COUNT(*) FROM message m JOIN addon_message_media mm ON m._id = mm.message_row_id WHERE {where_sql})
    """
    return sql, args + args


def _exists_media_predicate(include_stickers: bool) -> str:
    mime_cond = (
        "({a}.mime_type LIKE 'image/%' OR {a}.mime_type LIKE 'video/%' "
        "OR {a}.mime_type LIKE 'audio/%' OR ({a}.mime_type IS NULL AND m.message_type IN (1, 2, 3, 13)))"
    )
    core = (
        f"(EXISTS (SELECT 1 FROM message_media mm WHERE mm.message_row_id = m._id AND {mime_cond.format(a='mm')}) "
        f"OR EXISTS (SELECT 1 FROM addon_message_media amm WHERE amm.message_row_id = m._id AND {mime_cond.format(a='amm')}) "
        f"OR (m.message_type IN (1, 2, 3, 13) "
        f"AND NOT EXISTS (SELECT 1 FROM message_media mm WHERE mm.message_row_id = m._id) "
        f"AND NOT EXISTS (SELECT 1 FROM addon_message_media amm WHERE amm.message_row_id = m._id)))"
    )
    if include_stickers:
        return f"(m.message_type = 20 OR {core})"
    return f"(m.message_type != 20 AND {core})"


def build_legacy_get_link_stats(
    *,
    chat_id: int | None = None,
    start_time: int | None = None,
    end_time: int | None = None,
    limit: int = 20,
    include_stickers: bool = False,
) -> tuple[str, list[Any]]:
    conditions = ["m.message_type != 7"]
    args: list[Any] = []
    if chat_id is not None:
        conditions.append("m.chat_row_id = ?")
        args.append(str(chat_id))
    if start_time is not None:
        conditions.append("m.timestamp >= ?")
        args.append(str(start_time))
    if end_time is not None:
        conditions.append("m.timestamp <= ?")
        args.append(str(end_time))

    sticker_join = "" if include_stickers else "AND m.message_type != 20"
    sticker_case = "OR m.message_type = 20" if include_stickers else ""

    sql = f"""
    WITH all_media AS (
        SELECT message_row_id, mime_type FROM message_media
        UNION ALL
        SELECT message_row_id, mime_type FROM addon_message_media
    )
    SELECT
        j.raw_string AS jid,
        j.raw_string AS display_name,
        COUNT(DISTINCT CASE WHEN m.text_data LIKE 'http%' OR m.text_data LIKE 'https%' THEN m._id ELSE NULL END) AS total_links,
        COUNT(DISTINCT CASE WHEN mm.mime_type LIKE 'image/%' OR mm.mime_type LIKE 'video/%' OR mm.mime_type LIKE 'audio/%' OR (mm.mime_type IS NULL AND m.message_type IN (1, 2, 3, 13)) {sticker_case} THEN m._id ELSE NULL END) AS media_count
    FROM message m
    INNER JOIN chat c ON m.chat_row_id = c._id
    INNER JOIN jid j ON c.jid_row_id = j._id
    LEFT JOIN all_media mm ON m._id = mm.message_row_id {sticker_join}
    WHERE {" AND ".join(conditions)}
    GROUP BY j.raw_string
    HAVING total_links > 0 OR media_count > 0
    ORDER BY (total_links + media_count) DESC
    LIMIT {limit}
    """
    return sql, args


def build_rewritten_get_link_stats(
    *,
    chat_id: int | None = None,
    start_time: int | None = None,
    end_time: int | None = None,
    limit: int = 20,
    include_stickers: bool = False,
) -> tuple[str, list[Any]]:
    conditions = ["m.message_type != 7"]
    args: list[Any] = []
    if chat_id is not None:
        conditions.append("m.chat_row_id = ?")
        args.append(str(chat_id))
    if start_time is not None:
        conditions.append("m.timestamp >= ?")
        args.append(str(start_time))
    if end_time is not None:
        conditions.append("m.timestamp <= ?")
        args.append(str(end_time))

    media_pred = _exists_media_predicate(include_stickers)
    sql = f"""
    SELECT
        j.raw_string AS jid,
        j.raw_string AS display_name,
        SUM(CASE WHEN m.text_data LIKE 'http%' OR m.text_data LIKE 'https%' THEN 1 ELSE 0 END) AS total_links,
        SUM(CASE WHEN {media_pred} THEN 1 ELSE 0 END) AS media_count
    FROM message m
    INNER JOIN chat c ON m.chat_row_id = c._id
    INNER JOIN jid j ON c.jid_row_id = j._id
    WHERE {" AND ".join(conditions)}
    GROUP BY j.raw_string
    HAVING total_links > 0 OR media_count > 0
    ORDER BY (total_links + media_count) DESC
    LIMIT {limit}
    """
    return sql, args


def build_legacy_get_link_stats_by_sender(
    *,
    chat_id: int,
    start_time: int | None = None,
    end_time: int | None = None,
    include_stickers: bool = False,
) -> tuple[str, list[Any]]:
    conditions = ["m.chat_row_id = ?", "m.message_type != 7"]
    args: list[Any] = [str(chat_id)]
    if start_time is not None:
        conditions.append("m.timestamp >= ?")
        args.append(str(start_time))
    if end_time is not None:
        conditions.append("m.timestamp <= ?")
        args.append(str(end_time))

    sticker_join = "" if include_stickers else "AND m.message_type != 20"
    sticker_case = "OR m.message_type = 20" if include_stickers else ""

    sql = f"""
    WITH all_media AS (
        SELECT message_row_id, mime_type FROM message_media
        UNION ALL
        SELECT message_row_id, mime_type FROM addon_message_media
    )
    SELECT
        CASE
            WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
            WHEN sender_jid.raw_string IS NOT NULL THEN sender_jid.raw_string
            ELSE COALESCE(chat_jid.raw_string, 'other@s.whatsapp.net')
        END AS sender_jid,
        CASE
            WHEN m.from_me = 1 THEN 'Tu'
            WHEN sender_jid.raw_string IS NOT NULL THEN sender_jid.raw_string
            ELSE chat_jid.raw_string
        END AS sender_name,
        COUNT(DISTINCT CASE WHEN m.text_data LIKE 'http%' OR m.text_data LIKE 'https%' THEN m._id ELSE NULL END) AS total_links,
        COUNT(DISTINCT CASE WHEN mm.mime_type LIKE 'image/%' OR mm.mime_type LIKE 'video/%' OR mm.mime_type LIKE 'audio/%' OR (mm.mime_type IS NULL AND m.message_type IN (1, 2, 3, 13)) {sticker_case} THEN m._id ELSE NULL END) AS media_count
    FROM message m
    LEFT JOIN jid sender_jid ON m.sender_jid_row_id = sender_jid._id AND m.sender_jid_row_id > 0
    LEFT JOIN chat c ON m.chat_row_id = c._id
    LEFT JOIN jid chat_jid ON c.jid_row_id = chat_jid._id
    LEFT JOIN all_media mm ON m._id = mm.message_row_id {sticker_join}
    WHERE {" AND ".join(conditions)}
    GROUP BY m.from_me, CASE
        WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
        WHEN sender_jid.raw_string IS NOT NULL THEN sender_jid.raw_string
        ELSE COALESCE(chat_jid.raw_string, 'other@s.whatsapp.net')
    END
    HAVING total_links > 0 OR media_count > 0
    ORDER BY (total_links + media_count) DESC
    """
    return sql, args


def build_rewritten_get_link_stats_by_sender(
    *,
    chat_id: int,
    start_time: int | None = None,
    end_time: int | None = None,
    include_stickers: bool = False,
) -> tuple[str, list[Any]]:
    conditions = ["m.chat_row_id = ?", "m.message_type != 7"]
    args: list[Any] = [str(chat_id)]
    if start_time is not None:
        conditions.append("m.timestamp >= ?")
        args.append(str(start_time))
    if end_time is not None:
        conditions.append("m.timestamp <= ?")
        args.append(str(end_time))

    media_pred = _exists_media_predicate(include_stickers)
    sql = f"""
    SELECT
        CASE
            WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
            WHEN sender_jid.raw_string IS NOT NULL THEN sender_jid.raw_string
            ELSE COALESCE(chat_jid.raw_string, 'other@s.whatsapp.net')
        END AS sender_jid,
        CASE
            WHEN m.from_me = 1 THEN 'Tu'
            WHEN sender_jid.raw_string IS NOT NULL THEN sender_jid.raw_string
            ELSE chat_jid.raw_string
        END AS sender_name,
        SUM(CASE WHEN m.text_data LIKE 'http%' OR m.text_data LIKE 'https%' THEN 1 ELSE 0 END) AS total_links,
        SUM(CASE WHEN {media_pred} THEN 1 ELSE 0 END) AS media_count
    FROM message m
    LEFT JOIN jid sender_jid ON m.sender_jid_row_id = sender_jid._id AND m.sender_jid_row_id > 0
    LEFT JOIN chat c ON m.chat_row_id = c._id
    LEFT JOIN jid chat_jid ON c.jid_row_id = chat_jid._id
    WHERE {" AND ".join(conditions)}
    GROUP BY m.from_me, CASE
        WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
        WHEN sender_jid.raw_string IS NOT NULL THEN sender_jid.raw_string
        ELSE COALESCE(chat_jid.raw_string, 'other@s.whatsapp.net')
    END
    HAVING total_links > 0 OR media_count > 0
    ORDER BY (total_links + media_count) DESC
    """
    return sql, args


def pick_sample_chats(connection: sqlite3.Connection) -> tuple[int, int, str]:
    largest_row = connection.execute(
        """
        SELECT c._id, j.raw_string
        FROM chat c
        JOIN jid j ON c.jid_row_id = j._id
        JOIN message m ON m.chat_row_id = c._id
        GROUP BY c._id
        ORDER BY COUNT(*) DESC, c._id ASC
        LIMIT 1
        """
    ).fetchone()
    small_row = connection.execute(
        """
        SELECT c._id, j.raw_string
        FROM chat c
        JOIN jid j ON c.jid_row_id = j._id
        JOIN message m ON m.chat_row_id = c._id
        WHERE m.message_type IN (1, 2, 3, 9, 20)
        GROUP BY c._id
        HAVING COUNT(*) >= 5
        ORDER BY COUNT(*) ASC, c._id ASC
        LIMIT 1
        """
    ).fetchone()
    assert largest_row is not None and small_row is not None
    return int(small_row[0]), int(largest_row[0]), str(small_row[1])


def pick_time_window(connection: sqlite3.Connection) -> tuple[int, int]:
    row = connection.execute(
        "SELECT MIN(timestamp), MAX(timestamp) FROM message WHERE timestamp > 1000000000000 AND timestamp < 1900000000000"
    ).fetchone()
    assert row is not None and row[0] is not None and row[1] is not None
    span = int(row[1]) - int(row[0])
    start = int(row[0]) + span // 3
    end = int(row[0]) + (2 * span) // 3
    return start, end


def explain_plan(connection: sqlite3.Connection, sql: str, args: list[Any]) -> list[str]:
    return [str(row[3]) for row in connection.execute("EXPLAIN QUERY PLAN " + sql, args).fetchall()]


def run_explain_checks(db_path: Path) -> dict[str, Any]:
    with tempfile.TemporaryDirectory() as tmp_dir:
        copy_path = Path(tmp_dir) / "explain_copy.db"
        shutil.copy2(db_path, copy_path)
        conn = sqlite3.connect(copy_path)
        try:
            conn.execute("CREATE INDEX IF NOT EXISTS idx_addon_media_row ON addon_message_media (message_row_id)")
            conn.execute("ANALYZE")
            has_dur = has_column(conn, "message_media", "media_duration")
            small_chat, large_chat, small_jid = pick_sample_chats(conn)

            checks: list[tuple[str, tuple[str, list[Any]], list[str], list[str]]] = [
                (
                    "getMediaFiles(chat)",
                    build_rewritten_get_media_files(has_duration=has_dur, chat_id=small_chat),
                    ["MERGE (UNION ALL)", "idx_message_cover_chat"],
                    ["CO-ROUTINE all_media", "SCAN mm", "USE TEMP B-TREE FOR ORDER BY"],
                ),
                (
                    "getMediaFiles(jid)",
                    build_rewritten_get_media_files(has_duration=has_dur, jid=small_jid),
                    ["MERGE (UNION ALL)", "idx_message_cover_chat"],
                    ["CO-ROUTINE all_media", "SCAN mm", "USE TEMP B-TREE FOR ORDER BY"],
                ),
                (
                    "getMediaFiles(chat+jid small)",
                    build_rewritten_get_media_files(has_duration=has_dur, chat_id=small_chat, jid="me@s.whatsapp.net"),
                    ["MERGE (UNION ALL)", "idx_message_cover_chat"],
                    ["CO-ROUTINE all_media", "SCAN mm", "USE TEMP B-TREE FOR ORDER BY"],
                ),
                (
                    "getMediaFiles(chat+jid large)",
                    build_rewritten_get_media_files(has_duration=has_dur, chat_id=large_chat, jid="me@s.whatsapp.net"),
                    ["MERGE (UNION ALL)", "idx_message_cover_chat"],
                    ["CO-ROUTINE all_media", "MATERIALIZE all_media", "AUTOMATIC COVERING INDEX"],
                ),
                (
                    "getMediaStats(chat)",
                    build_rewritten_get_media_stats(chat_id=small_chat),
                    [],
                    ["CO-ROUTINE all_media", "MATERIALIZE all_media", "AUTOMATIC COVERING INDEX"],
                ),
                (
                    "getMediaCount(global)",
                    build_rewritten_get_media_count(),
                    [],
                    ["CO-ROUTINE all_media", "MATERIALIZE all_media", "AUTOMATIC COVERING INDEX"],
                ),
                (
                    "getLinkStats(global)",
                    build_rewritten_get_link_stats(limit=20),
                    [],
                    ["CO-ROUTINE all_media", "MATERIALIZE all_media", "AUTOMATIC COVERING INDEX", "TEMP B-TREE FOR count(DISTINCT)"],
                ),
                (
                    "getLinkStatsBySender(chat)",
                    build_rewritten_get_link_stats_by_sender(chat_id=small_chat),
                    [],
                    ["CO-ROUTINE all_media", "MATERIALIZE all_media", "AUTOMATIC COVERING INDEX", "TEMP B-TREE FOR count(DISTINCT)"],
                ),
            ]

            legacy_samples = {
                "legacy_getMediaFiles(chat)": explain_plan(conn, *build_legacy_get_media_files(has_duration=has_dur, chat_id=small_chat)),
                "legacy_getMediaStats(chat)": explain_plan(conn, *build_legacy_get_media_stats(chat_id=small_chat)),
                "legacy_getLinkStats(global)": explain_plan(conn, *build_legacy_get_link_stats()),
                "legacy_getLinkStatsBySender(chat)": explain_plan(conn, *build_legacy_get_link_stats_by_sender(chat_id=small_chat)),
            }

            results: dict[str, Any] = {"sqlite_version": sqlite3.sqlite_version, "legacy": legacy_samples, "rewritten": {}}
            for name, (sql, args), required_substrings, forbidden_substrings in checks:
                plan_lines = explain_plan(conn, sql, args)
                joined = " | ".join(plan_lines)
                for req in required_substrings:
                    assert req in joined, f"{name}: missing {req!r} in plan: {plan_lines}"
                for forb in forbidden_substrings:
                    assert forb not in joined, f"{name}: forbidden {forb!r} found in plan: {plan_lines}"
                results["rewritten"][name] = plan_lines
            return results
        finally:
            conn.close()


def _assert_media_files_equal(name: str, legacy_rows: list[tuple[Any, ...]], new_rows: list[tuple[Any, ...]]) -> None:
    assert len(legacy_rows) == len(new_rows), f"{name}: row count {len(legacy_rows)} != {len(new_rows)}"
    assert Counter(legacy_rows) == Counter(new_rows), f"{name}: multiset mismatch"
    legacy_ts = [row[2] for row in legacy_rows]
    new_ts = [row[2] for row in new_rows]
    assert legacy_ts == sorted(legacy_ts, reverse=True), f"{name}: legacy timestamps not descending"
    assert new_ts == sorted(new_ts, reverse=True), f"{name}: rewritten timestamps not descending"


def _assert_link_stats_equal(name: str, legacy_rows: list[tuple[Any, ...]], new_rows: list[tuple[Any, ...]]) -> None:
    assert len(legacy_rows) == len(new_rows), f"{name}: row count {len(legacy_rows)} != {len(new_rows)}"
    # When LIMIT is applied, tie ordering at boundary could theoretically differ only if count equals; compare totals order + exact map when not truncated.
    assert Counter(legacy_rows) == Counter(new_rows), f"{name}: row mismatch: {Counter(legacy_rows) ^ Counter(new_rows)}"
    legacy_scores = [row[2] + row[3] for row in legacy_rows]
    new_scores = [row[2] + row[3] for row in new_rows]
    assert legacy_scores == new_scores, f"{name}: score order mismatch"


def run_parity_checks(db_path: Path) -> dict[str, int]:
    conn = sqlite3.connect(f"file:{db_path.resolve()}?mode=ro", uri=True)
    try:
        has_dur = has_column(conn, "message_media", "media_duration")
        small_chat, large_chat, small_jid = pick_sample_chats(conn)
        start_w, end_w = pick_time_window(conn)
        group_row = conn.execute(
            "SELECT chat_row_id, j.raw_string FROM message m JOIN jid j ON m.sender_jid_row_id = j._id WHERE m.sender_jid_row_id > 0 LIMIT 1"
        ).fetchone()
        cases_checked = 0

        for include_stickers in (False, True):
            for start_t, end_t in ((None, None), (start_w, end_w)):
                # 1. getMediaFiles variants
                mf_variants: list[tuple[str, dict[str, Any]]] = [
                    ("chat_small", {"chat_id": small_chat}),
                    ("chat_large", {"chat_id": large_chat}),
                    ("jid_only", {"jid": small_jid}),
                    ("chat_me", {"chat_id": large_chat, "jid": "me@s.whatsapp.net"}),
                    ("global", {}),
                ]
                if group_row is not None:
                    mf_variants.append(("chat_sender", {"chat_id": int(group_row[0]), "jid": str(group_row[1])}))
                for label, kwargs in mf_variants:
                    l_sql, l_args = build_legacy_get_media_files(
                        has_duration=has_dur, start_time=start_t, end_time=end_t, include_stickers=include_stickers, **kwargs
                    )
                    r_sql, r_args = build_rewritten_get_media_files(
                        has_duration=has_dur, start_time=start_t, end_time=end_t, include_stickers=include_stickers, **kwargs
                    )
                    _assert_media_files_equal(
                        f"getMediaFiles({label}, stickers={include_stickers}, win={start_t is not None})",
                        conn.execute(l_sql, l_args).fetchall(),
                        conn.execute(r_sql, r_args).fetchall(),
                    )
                    cases_checked += 1

                # 2. getMediaStats
                for cid in (small_chat, large_chat):
                    l_sql, l_args = build_legacy_get_media_stats(
                        chat_id=cid, start_time=start_t, end_time=end_t, include_stickers=include_stickers
                    )
                    r_sql, r_args = build_rewritten_get_media_stats(
                        chat_id=cid, start_time=start_t, end_time=end_t, include_stickers=include_stickers
                    )
                    l_rows = conn.execute(l_sql, l_args).fetchall()
                    r_rows = conn.execute(r_sql, r_args).fetchall()
                    assert Counter(l_rows) == Counter(r_rows), f"getMediaStats(chat={cid}) mismatch"
                    assert [r[1] for r in l_rows] == [r[1] for r in r_rows], f"getMediaStats(chat={cid}) order mismatch"
                    cases_checked += 1

                # 3. getMediaCount
                l_sql, l_args = build_legacy_get_media_count(start_time=start_t, end_time=end_t, include_stickers=include_stickers)
                r_sql, r_args = build_rewritten_get_media_count(start_time=start_t, end_time=end_t, include_stickers=include_stickers)
                assert conn.execute(l_sql, l_args).fetchone() == conn.execute(r_sql, r_args).fetchone(), "getMediaCount mismatch"
                cases_checked += 1

                # 4. getLinkStats (limit large enough to avoid arbitrary tie cutoff, plus limit=20)
                for cid in (None, small_chat, large_chat):
                    for lim in (20, 500):
                        l_sql, l_args = build_legacy_get_link_stats(
                            chat_id=cid, start_time=start_t, end_time=end_t, limit=lim, include_stickers=include_stickers
                        )
                        r_sql, r_args = build_rewritten_get_link_stats(
                            chat_id=cid, start_time=start_t, end_time=end_t, limit=lim, include_stickers=include_stickers
                        )
                        _assert_link_stats_equal(
                            f"getLinkStats(chat={cid}, lim={lim}, stickers={include_stickers})",
                            conn.execute(l_sql, l_args).fetchall(),
                            conn.execute(r_sql, r_args).fetchall(),
                        )
                        cases_checked += 1

                # 5. getLinkStatsBySender
                for cid in (small_chat, large_chat):
                    l_sql, l_args = build_legacy_get_link_stats_by_sender(
                        chat_id=cid, start_time=start_t, end_time=end_t, include_stickers=include_stickers
                    )
                    r_sql, r_args = build_rewritten_get_link_stats_by_sender(
                        chat_id=cid, start_time=start_t, end_time=end_t, include_stickers=include_stickers
                    )
                    _assert_link_stats_equal(
                        f"getLinkStatsBySender(chat={cid}, stickers={include_stickers})",
                        conn.execute(l_sql, l_args).fetchall(),
                        conn.execute(r_sql, r_args).fetchall(),
                    )
                    cases_checked += 1

        return {"cases_checked": cases_checked, "small_chat": small_chat, "large_chat": large_chat}
    finally:
        conn.close()


def _time_query_ms(connection: sqlite3.Connection, sql: str, args: list[Any], runs: int = 3) -> dict[str, Any]:
    # Warmup once, then measure 3 runs.
    rows = connection.execute(sql, args).fetchall()
    samples: list[float] = []
    for _ in range(runs):
        t0 = time.perf_counter()
        connection.execute(sql, args).fetchall()
        samples.append(round((time.perf_counter() - t0) * 1000.0, 2))
    return {"rows": len(rows), "runs_ms": samples, "median_ms": round(statistics.median(samples), 2)}


def run_benchmarks(db_path: Path) -> dict[str, Any]:
    with tempfile.TemporaryDirectory() as tmp_dir:
        copy_path = Path(tmp_dir) / "bench_copy.db"
        shutil.copy2(db_path, copy_path)
        conn = sqlite3.connect(copy_path)
        try:
            conn.execute("CREATE INDEX IF NOT EXISTS idx_addon_media_row ON addon_message_media (message_row_id)")
            conn.execute("ANALYZE")
            has_dur = has_column(conn, "message_media", "media_duration")
            small_chat, large_chat, _ = pick_sample_chats(conn)

            word_sql_global = """
            SELECT m.from_me, COALESCE(rj.raw_string, sj.raw_string, cj.raw_string, 'unknown'), m.text_data
            FROM message m
            LEFT JOIN jid sj ON m.sender_jid_row_id = sj._id AND m.sender_jid_row_id > 0
            LEFT JOIN jid_map jm ON jm.lid_row_id = sj._id
            LEFT JOIN jid rj ON rj._id = jm.jid_row_id
            LEFT JOIN chat c ON m.chat_row_id = c._id
            LEFT JOIN jid cj ON c.jid_row_id = cj._id
            WHERE m.text_data IS NOT NULL AND m.message_type = 0 AND m.text_data LIKE '%' || ? || '%'
            """

            metrics = [
                ("getMediaFiles_small_chat", build_legacy_get_media_files(has_duration=has_dur, chat_id=small_chat), build_rewritten_get_media_files(has_duration=has_dur, chat_id=small_chat)),
                ("getMediaFiles_large_chat", build_legacy_get_media_files(has_duration=has_dur, chat_id=large_chat), build_rewritten_get_media_files(has_duration=has_dur, chat_id=large_chat)),
                ("getMediaStats_small_chat", build_legacy_get_media_stats(chat_id=small_chat), build_rewritten_get_media_stats(chat_id=small_chat)),
                ("getMediaStats_large_chat", build_legacy_get_media_stats(chat_id=large_chat), build_rewritten_get_media_stats(chat_id=large_chat)),
                ("getMediaCount_global", build_legacy_get_media_count(), build_rewritten_get_media_count()),
                ("getLinkStats_global", build_legacy_get_link_stats(), build_rewritten_get_link_stats()),
                ("getLinkStatsBySender_small_chat", build_legacy_get_link_stats_by_sender(chat_id=small_chat), build_rewritten_get_link_stats_by_sender(chat_id=small_chat)),
                ("getLinkStatsBySender_large_chat", build_legacy_get_link_stats_by_sender(chat_id=large_chat), build_rewritten_get_link_stats_by_sender(chat_id=large_chat)),
            ]

            report: dict[str, Any] = {
                "sqlite_version": sqlite3.sqlite_version,
                "small_chat": small_chat,
                "large_chat": large_chat,
                "media_link": {},
                "word_search_sql": {
                    "searchWordFrequency_like_ciao_global": _time_query_ms(conn, word_sql_global, ["ciao"]),
                    "searchWordFrequency_like_parola00001_global": _time_query_ms(conn, word_sql_global, ["parola00001"]),
                },
            }
            for name, legacy_q, rewritten_q in metrics:
                report["media_link"][name] = {
                    "legacy": _time_query_ms(conn, legacy_q[0], legacy_q[1]),
                    "rewritten": _time_query_ms(conn, rewritten_q[0], rewritten_q[1]),
                }
            return report
        finally:
            conn.close()


def dump_oracle(db_path: Path) -> dict[str, Any]:
    conn = sqlite3.connect(f"file:{db_path.resolve()}?mode=ro", uri=True)
    try:
        has_dur = has_column(conn, "message_media", "media_duration")
        small_chat, large_chat, small_jid = pick_sample_chats(conn)

        def fetch(q: tuple[str, list[Any]]) -> list[list[Any]]:
            return [list(r) for r in conn.execute(q[0], q[1]).fetchall()]

        return {
            "source_commit": SOURCE_COMMIT,
            "database": db_path.name,
            "sqlite_version": sqlite3.sqlite_version,
            "small_chat": small_chat,
            "large_chat": large_chat,
            "get_media_files_small": fetch(build_legacy_get_media_files(has_duration=has_dur, chat_id=small_chat)),
            "get_media_files_jid": fetch(build_legacy_get_media_files(has_duration=has_dur, jid=small_jid)),
            "get_media_stats_large": fetch(build_legacy_get_media_stats(chat_id=large_chat)),
            "get_media_count": fetch(build_legacy_get_media_count()),
            "get_link_stats_global": fetch(build_legacy_get_link_stats()),
            "get_link_stats_by_sender_large": fetch(build_legacy_get_link_stats_by_sender(chat_id=large_chat)),
        }
    finally:
        conn.close()


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--db", type=Path, required=True, help="Synthetic SQLite database")
    parser.add_argument("--check-plans", action="store_true", help="Run B-5 EXPLAIN QUERY PLAN checks")
    parser.add_argument("--check-parity", action="store_true", help="Run B-6 parity checks")
    parser.add_argument("--bench", action="store_true", help="Run desktop SQLite benchmarks (legacy vs rewritten)")
    parser.add_argument("--out", type=Path, help="Optional JSON output file")
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    output: dict[str, Any] = {"database": args.db.name}
    try:
        if args.check_plans:
            output["b5_explain"] = run_explain_checks(args.db)
        if args.check_parity:
            output["b6_parity"] = run_parity_checks(args.db)
        if args.bench:
            output["bench"] = run_benchmarks(args.db)
        if not (args.check_plans or args.check_parity or args.bench):
            output["oracle"] = dump_oracle(args.db)

        text = json.dumps(output, ensure_ascii=False, indent=2, sort_keys=True) + "\n"
        if args.out is not None:
            out_path = args.out.resolve()
            if out_path == args.db.resolve():
                raise ValueError("--out must not overwrite the database")
            out_path.parent.mkdir(parents=True, exist_ok=True)
            out_path.write_text(text, encoding="utf-8")
            print(f"Saved Phase 4 report: {args.out}")
        else:
            print(text)
    except (AssertionError, OSError, sqlite3.Error, ValueError) as error:
        print(f"error: {error}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
