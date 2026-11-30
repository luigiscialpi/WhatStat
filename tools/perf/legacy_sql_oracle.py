#!/usr/bin/env python3
"""Run the frozen MessageDao activity queries and save their rows as JSON."""

# Source commit: dcbf19d4c00a566c06658a131988b83fdaf4ac69
# Queries copied verbatim from MessageDao.kt at that commit.

from __future__ import annotations

import argparse
import json
import os
import sqlite3
import sys
import time
from pathlib import Path
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError


SOURCE_COMMIT = "dcbf19d4c00a566c06658a131988b83fdaf4ac69"

GLOBAL_QUERIES = {
    "hourly": """
        SELECT
            CAST(strftime('%H', datetime(m.timestamp / 1000, 'unixepoch', 'localtime')) AS INTEGER) AS hour,
            CASE
                WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
                WHEN m.sender_jid_row_id > 0 THEN j_sender.raw_string
                ELSE j_chat.raw_string
            END AS jid,
            COUNT(*) AS count
        FROM message m
        LEFT JOIN jid j_sender ON m.sender_jid_row_id = j_sender._id
        JOIN chat c ON m.chat_row_id = c._id
        JOIN jid j_chat ON c.jid_row_id = j_chat._id
        WHERE m.message_type NOT IN (7, 15, 90)
        GROUP BY hour, jid ORDER BY hour
    """,
    "weekly": """
        SELECT
            CAST(strftime('%w', datetime(m.timestamp / 1000, 'unixepoch', 'localtime')) AS INTEGER) AS day,
            CASE
                WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
                WHEN m.sender_jid_row_id > 0 THEN j_sender.raw_string
                ELSE j_chat.raw_string
            END AS jid,
            COUNT(*) AS count
        FROM message m
        LEFT JOIN jid j_sender ON m.sender_jid_row_id = j_sender._id
        JOIN chat c ON m.chat_row_id = c._id
        JOIN jid j_chat ON c.jid_row_id = j_chat._id
        WHERE m.message_type NOT IN (7, 15, 90)
        GROUP BY day, jid ORDER BY day
    """,
    "day_of_month": """
        SELECT
            CAST(strftime('%d', datetime(m.timestamp / 1000, 'unixepoch', 'localtime')) AS INTEGER) AS day,
            CASE
                WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
                WHEN m.sender_jid_row_id > 0 THEN j_sender.raw_string
                ELSE j_chat.raw_string
            END AS jid,
            COUNT(*) AS count
        FROM message m
        LEFT JOIN jid j_sender ON m.sender_jid_row_id = j_sender._id
        JOIN chat c ON m.chat_row_id = c._id
        JOIN jid j_chat ON c.jid_row_id = j_chat._id
        WHERE m.message_type NOT IN (7, 15, 90)
        GROUP BY day, jid ORDER BY day
    """,
    "month_of_year": """
        SELECT
            CAST(strftime('%m', datetime(m.timestamp / 1000, 'unixepoch', 'localtime')) AS INTEGER) AS month,
            CASE
                WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
                WHEN m.sender_jid_row_id > 0 THEN j_sender.raw_string
                ELSE j_chat.raw_string
            END AS jid,
            COUNT(*) AS count
        FROM message m
        LEFT JOIN jid j_sender ON m.sender_jid_row_id = j_sender._id
        JOIN chat c ON m.chat_row_id = c._id
        JOIN jid j_chat ON c.jid_row_id = j_chat._id
        WHERE m.message_type NOT IN (7, 15, 90)
        GROUP BY month, jid ORDER BY month
    """,
    "year_trend": """
        SELECT
            CAST(strftime('%Y', datetime(m.timestamp / 1000, 'unixepoch', 'localtime')) AS INTEGER) AS year,
            CASE
                WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
                WHEN m.sender_jid_row_id > 0 THEN j_sender.raw_string
                ELSE j_chat.raw_string
            END AS jid,
            COUNT(*) AS count
        FROM message m
        LEFT JOIN jid j_sender ON m.sender_jid_row_id = j_sender._id
        JOIN chat c ON m.chat_row_id = c._id
        JOIN jid j_chat ON c.jid_row_id = j_chat._id
        WHERE m.message_type NOT IN (7, 15, 90)
        GROUP BY year, jid ORDER BY year
    """,
}

CHAT_QUERIES = {
    "hourly": """
        SELECT
            CAST(strftime('%H', datetime(m.timestamp / 1000, 'unixepoch', 'localtime')) AS INTEGER) AS hour,
            CASE
                WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
                WHEN m.sender_jid_row_id > 0 THEN j_sender.raw_string
                ELSE j_chat.raw_string
            END AS jid,
            COUNT(*) AS count
        FROM message m
        LEFT JOIN jid j_sender ON m.sender_jid_row_id = j_sender._id
        JOIN chat c ON m.chat_row_id = c._id
        JOIN jid j_chat ON c.jid_row_id = j_chat._id
        WHERE m.chat_row_id = ? AND m.message_type NOT IN (7, 15, 90)
        GROUP BY hour, jid ORDER BY hour
    """,
    "weekly": """
        SELECT
            CAST(strftime('%w', datetime(m.timestamp / 1000, 'unixepoch', 'localtime')) AS INTEGER) AS day,
            CASE
                WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
                WHEN m.sender_jid_row_id > 0 THEN j_sender.raw_string
                ELSE j_chat.raw_string
            END AS jid,
            COUNT(*) AS count
        FROM message m
        LEFT JOIN jid j_sender ON m.sender_jid_row_id = j_sender._id
        JOIN chat c ON m.chat_row_id = c._id
        JOIN jid j_chat ON c.jid_row_id = j_chat._id
        WHERE m.chat_row_id = ? AND m.message_type NOT IN (7, 15, 90)
        GROUP BY day, jid ORDER BY day
    """,
    "day_of_month": """
        SELECT
            CAST(strftime('%d', datetime(m.timestamp / 1000, 'unixepoch', 'localtime')) AS INTEGER) AS day,
            CASE
                WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
                WHEN m.sender_jid_row_id > 0 THEN j_sender.raw_string
                ELSE j_chat.raw_string
            END AS jid,
            COUNT(*) AS count
        FROM message m
        LEFT JOIN jid j_sender ON m.sender_jid_row_id = j_sender._id
        JOIN chat c ON m.chat_row_id = c._id
        JOIN jid j_chat ON c.jid_row_id = j_chat._id
        WHERE m.chat_row_id = ? AND m.message_type NOT IN (7, 15, 90)
        GROUP BY day, jid ORDER BY day
    """,
    "month_of_year": """
        SELECT
            CAST(strftime('%m', datetime(m.timestamp / 1000, 'unixepoch', 'localtime')) AS INTEGER) AS month,
            CASE
                WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
                WHEN m.sender_jid_row_id > 0 THEN j_sender.raw_string
                ELSE j_chat.raw_string
            END AS jid,
            COUNT(*) AS count
        FROM message m
        LEFT JOIN jid j_sender ON m.sender_jid_row_id = j_sender._id
        JOIN chat c ON m.chat_row_id = c._id
        JOIN jid j_chat ON c.jid_row_id = j_chat._id
        WHERE m.chat_row_id = ? AND m.message_type NOT IN (7, 15, 90)
        GROUP BY month, jid ORDER BY month
    """,
    "year_trend": """
        SELECT
            CAST(strftime('%Y', datetime(m.timestamp / 1000, 'unixepoch', 'localtime')) AS INTEGER) AS year,
            CASE
                WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
                WHEN m.sender_jid_row_id > 0 THEN j_sender.raw_string
                ELSE j_chat.raw_string
            END AS jid,
            COUNT(*) AS count
        FROM message m
        LEFT JOIN jid j_sender ON m.sender_jid_row_id = j_sender._id
        JOIN chat c ON m.chat_row_id = c._id
        JOIN jid j_chat ON c.jid_row_id = j_chat._id
        WHERE m.chat_row_id = ? AND m.message_type NOT IN (7, 15, 90)
        GROUP BY year, jid ORDER BY year
    """,
    "monthly_trend": """
        SELECT
            strftime('%Y-%m', datetime(m.timestamp / 1000, 'unixepoch')) AS month,
            CASE
                WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
                WHEN m.sender_jid_row_id > 0 THEN j_sender.raw_string
                ELSE j_chat.raw_string
            END AS jid,
            COUNT(*) AS count
        FROM message m
        LEFT JOIN jid j_sender ON m.sender_jid_row_id = j_sender._id
        JOIN chat c ON m.chat_row_id = c._id
        JOIN jid j_chat ON c.jid_row_id = j_chat._id
        WHERE m.chat_row_id = ? AND m.message_type NOT IN (7, 15, 90)
        GROUP BY month, jid ORDER BY month
    """,
}


def configure_timezone(name: str | None) -> str:
    if name is None:
        return time.tzname[0]
    ZoneInfo(name)
    if not hasattr(time, "tzset"):
        raise ValueError("--timezone is not supported on this platform")
    os.environ["TZ"] = name
    time.tzset()
    return name


def query_rows(connection: sqlite3.Connection, sql: str, parameters: tuple[object, ...] = ()) -> list[dict[str, object]]:
    cursor = connection.execute(sql, parameters)
    names = [column[0] for column in cursor.description]
    return [dict(zip(names, row)) for row in cursor.fetchall()]


def run_oracle(database: Path, timezone_name: str | None) -> dict[str, object]:
    zone = configure_timezone(timezone_name)
    connection = sqlite3.connect(f"file:{database.resolve()}?mode=ro", uri=True)
    try:
        chat_ids = [row[0] for row in connection.execute("SELECT _id FROM chat ORDER BY _id")]
        global_results = {name: query_rows(connection, sql) for name, sql in GLOBAL_QUERIES.items()}
        chat_results = {
            str(chat_id): {
                name: query_rows(connection, sql, (chat_id,))
                for name, sql in CHAT_QUERIES.items()
            }
            for chat_id in chat_ids
        }
        return {
            "source_commit": SOURCE_COMMIT,
            "source_file": "app/src/main/java/com/whatstats/data/db/dao/MessageDao.kt",
            "database": database.name,
            "sqlite_version": sqlite3.sqlite_version,
            "timezone": zone,
            "global": global_results,
            "chats": chat_results,
        }
    finally:
        connection.close()


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--db", type=Path, required=True, help="Synthetic SQLite database")
    parser.add_argument("--out", type=Path, required=True, help="JSON output path")
    parser.add_argument("--timezone", help="IANA timezone for SQLite localtime, for example Europe/Rome")
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    try:
        output = args.out.resolve()
        if output == args.db.resolve():
            raise ValueError("--out must not overwrite the database")
        result = run_oracle(args.db, args.timezone)
        output.parent.mkdir(parents=True, exist_ok=True)
        output.write_text(json.dumps(result, ensure_ascii=False, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    except (OSError, sqlite3.Error, ValueError, ZoneInfoNotFoundError) as error:
        print(f"error: {error}", file=sys.stderr)
        return 2
    print(f"Saved legacy SQL results: {args.out} ({len(result['chats'])} chats)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
