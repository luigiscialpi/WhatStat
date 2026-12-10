#!/usr/bin/env python3
"""Phase 5 SQL oracle: legacy per-sender queries vs single pass (B-7).

Source reference: commit c420d99e (MessageDao.kt). The three legacy queries are
copied verbatim from getMessageCountBySender, getConversationStartersBySender and
getAverageResponseTime. The parity run uses the OVER (ORDER BY timestamp, _id)
variant (decision D13).

Usage:
    python3 tools/perf/phase5_oracle.py                      # adversarial + fuzz
    python3 tools/perf/phase5_oracle.py root_S.db root_L.db  # plus these databases
"""

from __future__ import annotations

import argparse
import contextlib
import io
import random
import sqlite3
import statistics
import sys
import tempfile
import time
from pathlib import Path

SOURCE_COMMIT = "c420d99e"
ME_JID = "me@s.whatsapp.net"
GAP_MS = 10_800_000
RESPONSE_LIMIT_MS = 86_400_000
BASE_TIME = 1_600_000_000_000

LEGACY_SENDERS = """
SELECT
    CASE
        WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
        WHEN real_jid.raw_string IS NOT NULL THEN real_jid.raw_string
        WHEN sender_jid.raw_string IS NOT NULL THEN sender_jid.raw_string
        ELSE COALESCE(chat_jid.raw_string, 'unknown')
    END AS canonical_jid,
    CASE
        WHEN m.from_me = 1 THEN 'Tu'
        WHEN real_jid.raw_string IS NOT NULL THEN real_jid.raw_string
        WHEN sender_jid.raw_string IS NOT NULL THEN sender_jid.raw_string
        ELSE COALESCE(chat_jid.raw_string, 'Sconosciuto')
    END AS sender_name,
    COUNT(*) AS msg_count
FROM message m
LEFT JOIN jid sender_jid ON m.sender_jid_row_id = sender_jid._id AND m.sender_jid_row_id > 0
LEFT JOIN jid_map jm ON jm.lid_row_id = sender_jid._id
LEFT JOIN jid real_jid ON real_jid._id = jm.jid_row_id
LEFT JOIN chat c ON m.chat_row_id = c._id
LEFT JOIN jid chat_jid ON c.jid_row_id = chat_jid._id
WHERE {conditions}
GROUP BY canonical_jid
ORDER BY msg_count DESC
"""

LEGACY_STARTERS = """
SELECT
    CASE
        WHEN from_me = 1 THEN 'me@s.whatsapp.net'
        WHEN real_jid IS NOT NULL THEN real_jid
        WHEN sender_jid IS NOT NULL THEN sender_jid
        ELSE COALESCE(chat_jid, 'unknown')
    END AS starter_jid,
    COUNT(*) AS starter_count
FROM (
    SELECT
        m.from_me,
        CASE WHEN m.sender_jid_row_id > 0 THEN sj.raw_string ELSE NULL END AS sender_jid,
        CASE WHEN m.sender_jid_row_id > 0 THEN rj.raw_string ELSE NULL END AS real_jid,
        cj.raw_string AS chat_jid,
        m.timestamp,
        LAG(m.timestamp) OVER (ORDER BY {order_m}) AS prev_timestamp
    FROM message m
    LEFT JOIN jid sj ON m.sender_jid_row_id = sj._id AND m.sender_jid_row_id > 0
    LEFT JOIN jid_map jm ON jm.lid_row_id = sj._id
    LEFT JOIN jid rj ON rj._id = jm.jid_row_id
    LEFT JOIN chat c ON m.chat_row_id = c._id
    LEFT JOIN jid cj ON c.jid_row_id = cj._id
    WHERE m.chat_row_id = ? AND m.message_type NOT IN (7, 15, 90) {time_filter}
)
WHERE prev_timestamp IS NULL
   OR (timestamp - prev_timestamp) > 10800000
GROUP BY starter_jid
ORDER BY starter_count DESC
"""

LEGACY_RESPONSE = """
SELECT AVG(response_time) FROM (
    SELECT
        timestamp - LAG(timestamp) OVER (ORDER BY {order}) AS response_time,
        from_me,
        LAG(from_me) OVER (ORDER BY {order}) AS prev_from_me
    FROM message
    WHERE chat_row_id = ? AND message_type NOT IN (7, 15, 90){time_filter}
)
WHERE prev_from_me IS NOT NULL AND from_me != prev_from_me
  AND response_time > 0 AND response_time < 86400000
"""

NEW_PASS = (
    "SELECT from_me, sender_jid_row_id, timestamp FROM message "
    "WHERE chat_row_id = ? AND message_type NOT IN (7, 15, 90){time_filter} "
    "ORDER BY timestamp, _id"
)


def time_conditions(column: str, start: int | None, end: int | None) -> tuple[list[str], list[int]]:
    conditions: list[str] = []
    args: list[int] = []
    if start is not None:
        conditions.append(f"{column} >= ?")
        args.append(start)
    if end is not None:
        conditions.append(f"{column} <= ?")
        args.append(end)
    return conditions, args


def legacy_stats(db: sqlite3.Connection, chat_id: int, start: int | None, end: int | None):
    conditions, args = time_conditions("m.timestamp", start, end)
    where = " AND ".join(["m.chat_row_id = ?", "m.message_type NOT IN (7, 15, 90)", *conditions])
    # The name of the "me" group comes from an arbitrary row when a jid row also holds ME_JID.
    # AnalyticsRepository always shows "Tu" for that jid, so only that field is normalized.
    senders = [
        (jid, "Tu" if jid == ME_JID else name, count)
        for jid, name, count in db.execute(LEGACY_SENDERS.format(conditions=where), [chat_id, *args])
    ]

    bare, _ = time_conditions("timestamp", start, end)
    suffix = "".join(f" AND {condition}" for condition in bare)
    starters_sql = LEGACY_STARTERS.format(order_m="m.timestamp, m._id", time_filter=suffix)
    starters = [tuple(row) for row in db.execute(starters_sql, [chat_id, *args])]

    response_sql = LEGACY_RESPONSE.format(order="timestamp, _id", time_filter=suffix)
    average = db.execute(response_sql, [chat_id, *args]).fetchone()[0]
    return senders, starters, 0 if average is None else int(average)


def single_pass_stats(db: sqlite3.Connection, chat_id: int, start: int | None, end: int | None):
    conditions, args = time_conditions("timestamp", start, end)
    suffix = "".join(f" AND {condition}" for condition in conditions)
    counts: dict[int, int] = {}
    starters: dict[int, int] = {}
    previous_time = previous_from_me = None
    total = responses = 0
    for from_me, sender, timestamp in db.execute(NEW_PASS.format(time_filter=suffix), [chat_id, *args]):
        key = -1 if from_me == 1 else (sender if sender is not None and sender > 0 else 0)
        counts[key] = counts.get(key, 0) + 1
        if previous_time is None or (timestamp is not None and timestamp - previous_time > GAP_MS):
            starters[key] = starters.get(key, 0) + 1
        if (
            previous_from_me is not None
            and from_me is not None
            and from_me != previous_from_me
            and timestamp is not None
            and previous_time is not None
        ):
            delta = timestamp - previous_time
            if 0 < delta < RESPONSE_LIMIT_MS:
                total += delta
                responses += 1
        previous_time, previous_from_me = timestamp, from_me

    chat_row = db.execute(
        "SELECT j.raw_string FROM chat c LEFT JOIN jid j ON j._id = c.jid_row_id WHERE c._id = ?", [chat_id]
    ).fetchone()
    chat_jid = chat_row[0] if chat_row else None

    ids = sorted(key for key in {*counts, *starters} if key > 0)
    raw: dict[int, str | None] = {}
    real: dict[int, str] = {}
    for offset in range(0, len(ids), 500):
        chunk = ids[offset : offset + 500]
        marks = ",".join("?" * len(chunk))
        raw.update(db.execute(f"SELECT _id, raw_string FROM jid WHERE _id IN ({marks})", chunk))
        mapped = db.execute(
            "SELECT jm.lid_row_id, j.raw_string FROM jid_map jm JOIN jid j ON j._id = jm.jid_row_id "
            f"WHERE jm.lid_row_id IN ({marks}) AND j.raw_string IS NOT NULL "
            "ORDER BY jm.lid_row_id, jm.jid_row_id",
            chunk,
        )
        for lid, jid in mapped:
            real.setdefault(lid, jid)

    def resolve(source: dict[int, int]) -> list[tuple[str, str, int]]:
        merged: dict[str, tuple[str, int]] = {}
        for key, count in source.items():
            if key == -1:
                jid, name = ME_JID, "Tu"
            else:
                resolved = None
                if key in raw:
                    resolved = real.get(key) or raw[key]
                resolved = resolved if resolved is not None else chat_jid
                jid = "unknown" if resolved is None else resolved
                name = "Sconosciuto" if resolved is None else resolved
            if jid == ME_JID:
                name = "Tu"
            merged[jid] = (name, merged.get(jid, (name, 0))[1] + count)
        rows = [(jid, name, count) for jid, (name, count) in merged.items()]
        rows.sort(key=lambda row: row[0], reverse=True)
        rows.sort(key=lambda row: row[2], reverse=True)
        return rows

    average = 0 if responses == 0 else int(total / responses)
    return resolve(counts), [(jid, count) for jid, _, count in resolve(starters)], average


def check_parity(db: sqlite3.Connection, label: str, chat_ids: list[int]) -> int:
    differences = 0
    comparisons = 0
    for chat_id in chat_ids:
        low, high = db.execute(
            "SELECT MIN(timestamp), MAX(timestamp) FROM message WHERE chat_row_id = ? AND timestamp > 0", [chat_id]
        ).fetchone()
        filters: list[tuple[int | None, int | None]] = [(None, None)]
        if low is not None:
            third = (high - low) // 3
            filters += [(low + third, None), (None, high - third), (low + third, high - third)]
        for start, end in filters:
            legacy = legacy_stats(db, chat_id, start, end)
            new = single_pass_stats(db, chat_id, start, end)
            comparisons += 1
            if legacy != new:
                differences += 1
                if differences <= 3:
                    print(f"DIFF {label} chat={chat_id} start={start} end={end}\n  legacy={legacy}\n  new={new}")
    print(f"B-7 parity {label}: {comparisons} comparisons, {differences} differences")
    return differences


def build_adversarial(path: Path, seed: int) -> list[int]:
    """Minimal database: nullable columns allow cases the app schemas reject."""
    rng = random.Random(seed)
    db = sqlite3.connect(path)
    db.executescript(
        """
        CREATE TABLE jid (_id INTEGER PRIMARY KEY, raw_string TEXT);
        CREATE TABLE jid_map (lid_row_id INTEGER PRIMARY KEY, jid_row_id INTEGER);
        CREATE TABLE chat (_id INTEGER PRIMARY KEY, jid_row_id INTEGER);
        CREATE TABLE message (_id INTEGER PRIMARY KEY, chat_row_id INTEGER, from_me INTEGER,
            sender_jid_row_id INTEGER, timestamp INTEGER, message_type INTEGER);
        CREATE INDEX idx_message_cover_chat
            ON message (chat_row_id, timestamp, message_type, from_me, sender_jid_row_id);
        """
    )
    db.executemany(
        "INSERT INTO jid VALUES (?, ?)",
        [
            (1, "chat@s.whatsapp.net"),
            (2, "anna@s.whatsapp.net"),
            (3, "bruno@s.whatsapp.net"),
            (4, None),
            (5, "mapped@lid"),
            (6, "orphan@lid"),
            (7, "\U0001f642@s.whatsapp.net"),
            (8, "\uff21@s.whatsapp.net"),
            (9, "group@g.us"),
            (10, ME_JID),
            (11, "dup@lid"),
        ],
    )
    # 5 -> 2 (shared canonical jid), 6 -> missing jid, 11 -> jid without raw_string.
    db.executemany("INSERT INTO jid_map VALUES (?, ?)", [(5, 2), (6, 999), (11, 4)])
    # Chat 1: 1-to-1, chat 2: group, chat 3: no jid, chat 4: empty, chat 5: one message.
    db.executemany("INSERT INTO chat VALUES (?, ?)", [(1, 1), (2, 9), (3, 999), (4, 1), (5, 1)])

    senders = [None, 0, -1, 999, 2, 3, 4, 5, 6, 7, 8, 10, 11]
    steps = [0, 0, 1, 1_000, GAP_MS, GAP_MS + 1, RESPONSE_LIMIT_MS - 1, RESPONSE_LIMIT_MS, 5_000_000]
    rows = []
    for chat_id in (1, 2, 3):
        now = BASE_TIME
        for _ in range(rng.randint(2, 120)):
            now += rng.choice(steps)
            roll = rng.random()
            timestamp = None if roll < 0.03 else 0 if roll < 0.05 else now
            from_me = None if rng.random() < 0.03 else rng.randint(0, 1)
            message_type = rng.choice([0, 0, 0, 1, 20, 7, 15, 90])
            rows.append((chat_id, from_me, rng.choice(senders), timestamp, message_type))
    rows.append((5, 0, 2, BASE_TIME, 0))
    rng.shuffle(rows)
    db.executemany(
        "INSERT INTO message (chat_row_id, from_me, sender_jid_row_id, timestamp, message_type) VALUES (?, ?, ?, ?, ?)",
        rows,
    )
    db.commit()
    db.close()
    return [1, 2, 3, 4, 5]


def largest_chat(db: sqlite3.Connection) -> int:
    return db.execute(
        "SELECT chat_row_id FROM message GROUP BY chat_row_id ORDER BY COUNT(*) DESC, chat_row_id LIMIT 1"
    ).fetchone()[0]


def check_database(path: str) -> int:
    with tempfile.TemporaryDirectory() as directory:
        copy = Path(directory) / "copy.db"
        source = sqlite3.connect(f"file:{path}?mode=ro", uri=True)
        db = sqlite3.connect(copy)
        source.backup(db)
        source.close()
        db.execute(
            "CREATE INDEX IF NOT EXISTS idx_message_cover_chat "
            "ON message (chat_row_id, timestamp, message_type, from_me, sender_jid_row_id)"
        )
        label = Path(path).name
        biggest = largest_chat(db)
        some = [row[0] for row in db.execute("SELECT _id FROM chat ORDER BY _id")]
        chats = sorted({biggest, *some[:3], *some[39:42], *some[-2:]})
        differences = check_parity(db, label, chats)

        plan = " | ".join(
            row[3] for row in db.execute("EXPLAIN QUERY PLAN " + NEW_PASS.format(time_filter=""), [biggest])
        )
        covering = "COVERING INDEX idx_message_cover_chat" in plan and "SCAN message" not in plan
        print(f"B-7 plan {label}: {'PASS' if covering else 'FAIL'} {plan}")

        count = db.execute("SELECT COUNT(*) FROM message WHERE chat_row_id = ?", [biggest]).fetchone()[0]
        for name, function in (("legacy", legacy_stats), ("single_pass", single_pass_stats)):
            function(db, biggest, None, None)
            runs = []
            for _ in range(3):
                begin = time.perf_counter()
                function(db, biggest, None, None)
                runs.append((time.perf_counter() - begin) * 1000)
            print(f"B-7 time {label} chat={biggest} rows={count} {name}: median {statistics.median(runs):.1f} ms")
        db.close()
        return differences + (0 if covering else 1)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("databases", nargs="*", help="synthetic databases (root or lite)")
    parser.add_argument("--seeds", type=int, default=200, help="adversarial databases to fuzz")
    options = parser.parse_args()
    if sqlite3.sqlite_version_info < (3, 25):
        parser.error("SQLite 3.25+ required for the legacy window functions")

    print(f"SQLite {sqlite3.sqlite_version}, legacy queries from {SOURCE_COMMIT}")
    differences = 0
    for seed in range(options.seeds):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "adversarial.db"
            chats = build_adversarial(path, seed)
            db = sqlite3.connect(path)
            output = io.StringIO()
            with contextlib.redirect_stdout(output):
                found = check_parity(db, f"adversarial seed={seed}", chats)
            if found:
                print(output.getvalue(), end="")
            differences += found
            db.close()
    print(f"B-7 parity adversarial: {options.seeds} databases, {differences} differences")

    for path in options.databases:
        differences += check_database(path)
    print("B-7 PASS" if differences == 0 else "B-7 FAIL")
    return 0 if differences == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
