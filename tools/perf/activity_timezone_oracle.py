#!/usr/bin/env python3
"""Generate SQLite localtime bucket fixtures for ActivityAggregator tests."""

from __future__ import annotations

import argparse
import csv
import os
import sqlite3
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path
from zoneinfo import ZoneInfo


ZONES = (
    "Europe/Rome",
    "America/New_York",
    "Asia/Kolkata",
    "Asia/Kathmandu",
    "Australia/Lord_Howe",
    "UTC",
)
START = datetime(2023, 1, 1, tzinfo=timezone.utc)
END = datetime(2026, 1, 1, tzinfo=timezone.utc)
BASE_TIMESTAMPS = {0, 1_000, 1_711_846_799_000, 1_711_846_800_000, 1_730_412_000_000}
TIMESTAMP_COLUMNS = ("timestamp_ms", "hour", "weekday", "day", "month", "year", "utc_month")
SQL = """
SELECT
    CAST(strftime('%H', datetime(? / 1000, 'unixepoch', 'localtime')) AS INTEGER),
    CAST(strftime('%w', datetime(? / 1000, 'unixepoch', 'localtime')) AS INTEGER),
    CAST(strftime('%d', datetime(? / 1000, 'unixepoch', 'localtime')) AS INTEGER),
    CAST(strftime('%m', datetime(? / 1000, 'unixepoch', 'localtime')) AS INTEGER),
    CAST(strftime('%Y', datetime(? / 1000, 'unixepoch', 'localtime')) AS INTEGER),
    strftime('%Y-%m', datetime(? / 1000, 'unixepoch'))
"""


def transition_timestamps(zone: ZoneInfo) -> set[int]:
    timestamps: set[int] = set()
    cursor = START
    previous_offset = cursor.astimezone(zone).utcoffset()
    step = timedelta(hours=6)

    while cursor < END:
        next_cursor = min(cursor + step, END)
        next_offset = next_cursor.astimezone(zone).utcoffset()
        if next_offset != previous_offset:
            low = int(cursor.timestamp())
            high = int(next_cursor.timestamp())
            while high - low > 1:
                middle = (low + high) // 2
                if datetime.fromtimestamp(middle, timezone.utc).astimezone(zone).utcoffset() == previous_offset:
                    low = middle
                else:
                    high = middle
            timestamps.update(((high - 1) * 1000, high * 1000, (high + 1) * 1000))
        cursor = next_cursor
        previous_offset = next_offset
    return timestamps


def expected_python(timestamp_ms: int | None, zone: ZoneInfo) -> tuple[int | None, ...]:
    if timestamp_ms is None:
        return (None, None, None, None, None, None)
    utc_seconds = timestamp_ms // 1000
    local = datetime.fromtimestamp(utc_seconds, timezone.utc).astimezone(zone)
    utc = datetime.fromtimestamp(utc_seconds, timezone.utc)
    return (local.hour, (local.weekday() + 1) % 7, local.day, local.month, local.year, utc.strftime("%Y-%m"))


def rows_for_zone(zone_name: str) -> list[tuple[object, ...]]:
    zone = ZoneInfo(zone_name)
    timestamps: list[int | None] = [None, *sorted(BASE_TIMESTAMPS | transition_timestamps(zone))]
    os.environ["TZ"] = zone_name
    if not hasattr(time, "tzset"):
        raise RuntimeError("SQLite timezone fixtures require time.tzset")
    time.tzset()

    connection = sqlite3.connect(":memory:")
    rows = []
    try:
        for timestamp_ms in timestamps:
            parameters = (timestamp_ms,) * 6
            sqlite_values = connection.execute(SQL, parameters).fetchone()
            expected = expected_python(timestamp_ms, zone)
            normalized = tuple(value if value is not None else None for value in sqlite_values)
            if normalized != expected:
                raise ValueError(f"SQLite/Python timezone mismatch for {zone_name} at {timestamp_ms}: {normalized} != {expected}")
            rows.append((zone_name, "NULL" if timestamp_ms is None else timestamp_ms, *normalized))
    finally:
        connection.close()
    return rows


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, required=True, help="Output CSV path")
    args = parser.parse_args()
    args.out.parent.mkdir(parents=True, exist_ok=True)
    with args.out.open("w", encoding="utf-8", newline="") as output:
        writer = csv.writer(output, lineterminator="\n")
        writer.writerow(("zone", *TIMESTAMP_COLUMNS))
        for zone_name in ZONES:
            writer.writerows(rows_for_zone(zone_name))
    print(f"Saved SQLite timezone oracle: {args.out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
