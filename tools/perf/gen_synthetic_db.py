#!/usr/bin/env python3
"""Generate deterministic SQLite databases for ChatStat performance work."""

from __future__ import annotations

import argparse
import math
import random
import sqlite3
import sys
from bisect import bisect_right
from datetime import datetime, timezone
from pathlib import Path
from typing import Callable, Iterator
from zoneinfo import ZoneInfo


CHAT_COUNT = 200
EMPTY_CHAT_ID = CHAT_COUNT
SINGLE_MESSAGE_CHAT_ID = CHAT_COUNT - 1
BATCH_SIZE = 10_000
ROME = ZoneInfo("Europe/Rome")
UTC = timezone.utc

COMMON_WORDS = (
    "ciao", "come", "stai", "bene", "grazie", "perche", "quando", "dove", "oggi",
    "domani", "ieri", "casa", "lavoro", "amore", "amico", "famiglia", "mamma",
    "pap\u00e0", "s\u00ec", "no", "forse", "dopo", "prima", "sempre", "mai", "molto", "poco",
    "tutto", "niente", "anche", "solo", "ancora", "gi\u00e0", "adesso", "presto", "tardi",
    "andare", "fare", "dire", "vedere", "sapere", "volere", "potere", "bello", "buono",
)
ACCENTED_WORDS = ("perch\u00e9", "citt\u00e0", "cos\u00ec", "pi\u00f9", "caff\u00e8", "\u00e8", "luned\u00ec", "universit\u00e0")
PUNCTUATION = (".", "!", "?", ",", ";", ":", "...", " :) ")
EMOJIS = (
    "\U0001f600", "\U0001f602", "\u2764\ufe0f", "\U0001f44d", "\U0001f44b\U0001f3fd", "\U0001f468\u200d\U0001f469\u200d\U0001f467\u200d\U0001f466", "\U0001f1ee\U0001f1f9", "1\ufe0f\u20e3", "\U0001f979", "\U0001f91d\U0001f3fb",
)

SPECIAL_TEXTS = (
    "U+0130 \u0130, Kelvin \u212a, angstrom \u212b",
    "",
    "Link https://example.test/percorso?id=10",
    "www.example.test e 10/12",
    "daiii aaaaaaah ripetizioni",
    "accenti citt\u00e0 perch\u00e9 caff\u00e8",
    "emoji \U0001f44b\U0001f3fd e tono pelle",
    "famiglia \U0001f468\u200d\U0001f469\u200d\U0001f467\u200d\U0001f466 con ZWJ",
    "bandiera \U0001f1ee\U0001f1f9 e keycap 1\ufe0f\u20e3",
    "spazi\u00a0unicode\u202fnarrow",
    "altra emoji \U0001f979",
    "testo corto per il corpus",
    "messaggio del mittente @lid",
    "messaggio orfano chat",
    "messaggio orfano jid",
    "nome mittente emoji",
)


def epoch_ms(value: datetime) -> int:
    return int(value.timestamp() * 1000)


def local_ms(year: int, month: int, day: int, hour: int, minute: int, *, fold: int = 0) -> int:
    return epoch_ms(datetime(year, month, day, hour, minute, tzinfo=ROME, fold=fold))


def forced_timestamps() -> list[int]:
    # These values keep DST, midnight, month, and year boundaries in every dataset.
    return sorted(
        (
            local_ms(2024, 3, 31, 1, 59),
            local_ms(2024, 3, 31, 3, 1),
            local_ms(2024, 3, 31, 23, 59),
            local_ms(2024, 4, 1, 0, 1),
            local_ms(2024, 4, 30, 23, 59),
            local_ms(2024, 5, 1, 0, 1),
            local_ms(2024, 10, 27, 2, 30, fold=0),
            local_ms(2024, 12, 31, 23, 59),
            local_ms(2025, 1, 1, 0, 1),
        )
    )


def create_schema(connection: sqlite3.Connection, schema: str) -> None:
    if schema == "lite":
        statements = (
            """
            CREATE TABLE jid (
                _id INTEGER PRIMARY KEY AUTOINCREMENT,
                raw_string TEXT NOT NULL UNIQUE,
                server TEXT NOT NULL DEFAULT 's.whatsapp.net',
                user TEXT
            )
            """,
            """
            CREATE TABLE chat (
                _id INTEGER PRIMARY KEY AUTOINCREMENT,
                jid_row_id INTEGER UNIQUE,
                import_key TEXT,
                hidden INTEGER DEFAULT 0,
                subject TEXT,
                sort_timestamp INTEGER,
                display_message_row_id INTEGER,
                last_message_row_id INTEGER,
                unseen_message_count INTEGER DEFAULT 0,
                group_type INTEGER DEFAULT 0
            )
            """,
            """
            CREATE TABLE message (
                _id INTEGER PRIMARY KEY AUTOINCREMENT,
                chat_row_id INTEGER NOT NULL,
                from_me INTEGER NOT NULL DEFAULT 0,
                sender_jid_row_id INTEGER DEFAULT 0,
                timestamp INTEGER NOT NULL,
                message_type INTEGER NOT NULL DEFAULT 0,
                text_data TEXT,
                key_id TEXT,
                received_timestamp INTEGER DEFAULT 0,
                receipt_server_timestamp INTEGER DEFAULT 0
            )
            """,
            """
            CREATE TABLE message_media (
                message_row_id INTEGER PRIMARY KEY,
                file_path TEXT,
                mime_type TEXT,
                file_size INTEGER DEFAULT 0,
                file_hash TEXT
            )
            """,
            """
            CREATE TABLE lite_chat_metadata (
                chat_id INTEGER PRIMARY KEY,
                import_timestamp INTEGER NOT NULL,
                FOREIGN KEY (chat_id) REFERENCES chat (_id)
            )
            """,
            """
            CREATE TABLE jid_map (
                _id INTEGER PRIMARY KEY AUTOINCREMENT,
                lid_row_id INTEGER,
                jid_row_id INTEGER
            )
            """,
            """
            CREATE TABLE addon_message_media (
                _id INTEGER PRIMARY KEY AUTOINCREMENT,
                message_row_id INTEGER NOT NULL,
                addon_message_index INTEGER NOT NULL,
                chat_row_id INTEGER,
                file_path TEXT,
                mime_type TEXT,
                file_size INTEGER DEFAULT 0
            )
            """,
            """
            CREATE TABLE call_log (
                _id INTEGER PRIMARY KEY,
                jid_row_id INTEGER,
                from_me INTEGER,
                timestamp INTEGER,
                video_call INTEGER,
                duration INTEGER,
                call_result INTEGER,
                group_jid_row_id INTEGER DEFAULT 0
            )
            """,
            "CREATE TABLE call_log_participant_v3 (_id INTEGER PRIMARY KEY, call_log_row_id INTEGER, jid_row_id INTEGER, call_result INTEGER)",
            "CREATE TABLE message_system (message_row_id INTEGER PRIMARY KEY, action_type INTEGER, is_me_joined INTEGER DEFAULT 0)",
            "CREATE TABLE message_system_chat_participant (message_row_id INTEGER, user_jid_row_id INTEGER)",
            "CREATE TABLE message_system_value_change (message_row_id INTEGER PRIMARY KEY, old_data TEXT, new_data TEXT)",
        )
    else:
        statements = (
            "CREATE TABLE jid (_id INTEGER PRIMARY KEY AUTOINCREMENT, user TEXT NOT NULL, server TEXT NOT NULL, agent INTEGER, type INTEGER, raw_string TEXT, device INTEGER)",
            """
            CREATE TABLE chat (
                _id INTEGER PRIMARY KEY AUTOINCREMENT,
                jid_row_id INTEGER UNIQUE,
                hidden INTEGER,
                subject TEXT,
                created_timestamp INTEGER,
                display_message_row_id INTEGER,
                last_message_row_id INTEGER,
                last_read_message_row_id INTEGER,
                last_read_receipt_sent_message_row_id INTEGER,
                last_important_message_row_id INTEGER,
                archived INTEGER,
                sort_timestamp INTEGER,
                mod_tag INTEGER,
                gen REAL,
                spam_detection INTEGER,
                unseen_earliest_message_received_time INTEGER,
                unseen_message_count INTEGER,
                unseen_missed_calls_count INTEGER,
                unseen_row_count INTEGER,
                plaintext_disabled INTEGER,
                vcard_ui_dismissed INTEGER,
                change_number_notified_message_row_id INTEGER,
                show_group_description INTEGER,
                ephemeral_expiration INTEGER,
                last_read_ephemeral_message_row_id INTEGER,
                ephemeral_setting_timestamp INTEGER,
                unseen_important_message_count INTEGER NOT NULL DEFAULT 0,
                ephemeral_disappearing_messages_initiator INTEGER,
                group_type INTEGER NOT NULL DEFAULT 0,
                last_message_reaction_row_id INTEGER,
                last_seen_message_reaction_row_id INTEGER,
                unseen_message_reaction_count INTEGER,
                growth_lock_level INTEGER,
                growth_lock_expiration_ts INTEGER,
                last_read_message_sort_id INTEGER,
                display_message_sort_id INTEGER,
                last_message_sort_id INTEGER,
                last_read_receipt_sent_message_sort_id INTEGER,
                has_new_community_admin_dialog_been_acknowledged INTEGER NOT NULL DEFAULT 0,
                history_sync_progress INTEGER,
                ephemeral_displayed_exemptions INTEGER,
                chat_lock INTEGER,
                chat_origin TEXT,
                unseen_comment_message_count INTEGER,
                participation_status INTEGER,
                account_jid_row_id INTEGER,
                chat_encryption_state INTEGER,
                group_member_count INTEGER,
                limited_sharing INTEGER,
                limited_sharing_setting_timestamp INTEGER,
                is_contact INTEGER
            )
            """,
            """
            CREATE TABLE message (
                _id INTEGER PRIMARY KEY AUTOINCREMENT,
                chat_row_id INTEGER NOT NULL,
                from_me INTEGER NOT NULL,
                key_id TEXT NOT NULL,
                sender_jid_row_id INTEGER,
                status INTEGER,
                broadcast INTEGER,
                recipient_count INTEGER,
                participant_hash TEXT,
                origination_flags INTEGER,
                origin INTEGER,
                timestamp INTEGER,
                received_timestamp INTEGER,
                receipt_server_timestamp INTEGER,
                message_type INTEGER,
                text_data TEXT,
                starred INTEGER,
                lookup_tables INTEGER,
                sort_id INTEGER NOT NULL DEFAULT 0,
                message_add_on_flags INTEGER,
                view_mode INTEGER,
                translated_text TEXT,
                view_replies_thread_id INTEGER
            )
            """,
            "CREATE TABLE jid_map (lid_row_id INTEGER PRIMARY KEY NOT NULL, jid_row_id INTEGER NOT NULL, sort_id INTEGER)",
            "CREATE TABLE message_media (message_row_id INTEGER PRIMARY KEY, chat_row_id INTEGER, file_path TEXT, file_size INTEGER, file_hash TEXT, mime_type TEXT, media_duration INTEGER)",
            """
            CREATE TABLE addon_message_media (
                _id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                message_row_id INTEGER NOT NULL,
                addon_message_index INTEGER NOT NULL,
                chat_row_id INTEGER,
                file_path TEXT,
                file_size INTEGER,
                mime_type TEXT
            )
            """,
            "CREATE TABLE call_log (_id INTEGER PRIMARY KEY AUTOINCREMENT, jid_row_id INTEGER, from_me INTEGER, call_id TEXT, transaction_id INTEGER, timestamp INTEGER, video_call INTEGER, duration INTEGER, call_result INTEGER, bytes_transferred INTEGER, group_jid_row_id INTEGER NOT NULL DEFAULT 0, is_joinable_group_call INTEGER, call_creator_device_jid_row_id INTEGER NOT NULL DEFAULT 0, call_random_id TEXT, call_link_row_id INTEGER NOT NULL DEFAULT 0, is_dnd_mode_on INTEGER, call_type INTEGER, offer_silence_reason INTEGER, scheduled_id TEXT, telecom_uuid TEXT, terminated_by_device_switch INTEGER)",
        )

    for statement in statements:
        connection.execute(statement)


def insert_jids(connection: sqlite3.Connection, schema: str) -> tuple[list[int], int, int]:
    chat_jid_ids = []
    jid_rows = []
    for index in range(CHAT_COUNT):
        is_group = index < CHAT_COUNT // 5
        raw = f"gruppo_{index:03d}@g.us" if is_group else f"persona_{index:03d}@s.whatsapp.net"
        if schema == "lite":
            jid_rows.append((raw, "g.us" if is_group else "s.whatsapp.net", raw.split("@", 1)[0]))
        else:
            user, server = raw.split("@", 1)
            jid_rows.append((user, server, None, None, raw, None))
        chat_jid_ids.append(index + 1)

    sender_jid_ids = {}
    extra_names = [f"partecipante_{index:02d}@s.whatsapp.net" for index in range(2, 31)]
    extra_names.extend(("persona_lid@lid", "\U0001f642emoji@s.whatsapp.net"))
    for name in extra_names:
        if schema == "lite":
            jid_rows.append((name, name.rsplit("@", 1)[-1], name.split("@", 1)[0]))
        else:
            user, server = name.split("@", 1)
            jid_rows.append((user, server, None, None, name, None))
        sender_jid_ids[name] = len(jid_rows)

    if schema == "lite":
        connection.executemany("INSERT INTO jid (raw_string, server, user) VALUES (?, ?, ?)", jid_rows)
    else:
        connection.executemany(
            "INSERT INTO jid (user, server, agent, type, raw_string, device) VALUES (?, ?, ?, ?, ?, ?)",
            jid_rows,
        )

    return chat_jid_ids, sender_jid_ids["persona_lid@lid"], sender_jid_ids["\U0001f642emoji@s.whatsapp.net"]


def insert_chats(connection: sqlite3.Connection, schema: str, chat_jid_ids: list[int]) -> None:
    rows = []
    for index, jid_id in enumerate(chat_jid_ids):
        is_group = index < CHAT_COUNT // 5
        subject = f"Gruppo sintetico {index + 1}" if is_group else None
        if schema == "lite":
            rows.append((jid_id, f"synthetic-{index + 1:03d}", 0, subject, None, None, None, 0, int(is_group)))
        else:
            rows.append((jid_id, 0, subject, 0, 0, int(is_group), 1))

    if schema == "lite":
        connection.executemany(
            "INSERT INTO chat (jid_row_id, import_key, hidden, subject, sort_timestamp, display_message_row_id, last_message_row_id, unseen_message_count, group_type) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            rows,
        )
    else:
        connection.executemany(
            "INSERT INTO chat (jid_row_id, hidden, subject, created_timestamp, unseen_message_count, group_type, is_contact) VALUES (?, ?, ?, ?, ?, ?, ?)",
            rows,
        )


def make_timestamp_generator(message_count: int, seed: int) -> Callable[[int], int | None]:
    start = epoch_ms(datetime(2015, 1, 1, tzinfo=UTC))
    future = epoch_ms(datetime(2030, 1, 1, tzinfo=UTC))
    events = forced_timestamps()
    event_start = message_count // 2
    pins: list[tuple[int, int | None]] = [(0, 0), (1, None), (2, start)]
    pins.extend((event_start + offset, value) for offset, value in enumerate(events))
    pins.append((message_count - 1, future))
    pin_indexes = [index for index, _ in pins]
    assert len(pin_indexes) == len(set(pin_indexes))
    pin_values = dict(pins)
    anchor_pins = [(index, value) for index, value in pins if value is not None]
    anchor_indexes = [index for index, _ in anchor_pins]
    jitter_rng = random.Random(seed + 7919)

    def timestamp_for(index: int) -> int | None:
        if index in pin_values:
            return pin_values[index]
        right_position = bisect_right(anchor_indexes, index)
        left_index, left_time = anchor_pins[right_position - 1]
        right_index, right_time = anchor_pins[right_position]
        interval = right_time - left_time
        step = interval / (right_index - left_index)
        fraction = (index - left_index) / (right_index - left_index)
        value = int(left_time + interval * fraction)
        # A bounded jitter keeps timestamps increasing while adding realistic spread.
        jitter = max(1, int(step * 0.2))
        return value + jitter_rng.randint(-jitter, jitter)

    return timestamp_for


def random_text(rng: random.Random) -> str:
    count = rng.randint(1, 18)
    words = []
    for _ in range(count):
        if rng.random() < 0.7:
            word = rng.choice(COMMON_WORDS)
        else:
            word = f"parola{rng.randrange(20_000):05d}"
        if rng.random() < 0.08:
            word = rng.choice(ACCENTED_WORDS)
        if rng.random() < 0.04:
            word = word.upper()
        if rng.random() < 0.04:
            word += rng.choice(("aaa", "iii", "oooo"))
        words.append(word)

    text = " ".join(words)
    if rng.random() < 0.2:
        text += rng.choice(PUNCTUATION)
    if rng.random() < 0.05:
        text += " https://example.test/" + str(rng.randrange(100_000))
    if rng.random() < 0.01:
        text += " www.example.test"
    if rng.random() < 0.01:
        text += " 10/12"
    if rng.random() < 0.1:
        text += " " + rng.choice(EMOJIS)
    return text


def make_rows(
    count: int,
    schema: str,
    rng: random.Random,
    timestamp_for: Callable[[int], int | None],
    lid_jid_id: int,
    emoji_jid_id: int,
) -> Iterator[tuple[object, ...]]:
    chat_weights = [1 / math.pow(rank, 0.9) for rank in range(1, CHAT_COUNT - 1)]
    available_chats = list(range(1, CHAT_COUNT - 1))
    message_types = (0, 1, 2, 3, 9, 20, 7, 15, 90)
    message_type_weights = (85, 4, 3, 2, 2, 1.5, 1, 1, 0.5)

    for index in range(count):
        timestamp = timestamp_for(index)
        from_me = int(rng.random() < 0.45)
        if index == 2:
            chat_id = SINGLE_MESSAGE_CHAT_ID
        elif index == 13:
            chat_id = CHAT_COUNT + 1000
        elif index in (12, 14, 15):
            chat_id = 1
        else:
            chat_id = rng.choices(available_chats, weights=chat_weights, k=1)[0]

        is_group = chat_id <= CHAT_COUNT // 5
        if index == 14:
            sender_jid_id = 999_999
        elif index == 12:
            sender_jid_id = lid_jid_id
            from_me = 0
        elif index == 15:
            sender_jid_id = emoji_jid_id
            from_me = 0
        elif from_me or not is_group:
            sender_jid_id = 0
        else:
            sender_jid_id = rng.randint(2, 30)

        message_type = 0 if index < len(SPECIAL_TEXTS) else rng.choices(message_types, weights=message_type_weights, k=1)[0]
        text = SPECIAL_TEXTS[index] if index < len(SPECIAL_TEXTS) else (random_text(rng) if message_type == 0 else None)
        if schema == "lite":
            if timestamp is None:
                timestamp = 0
            yield (
                chat_id,
                from_me,
                sender_jid_id,
                timestamp,
                message_type,
                text,
                f"synthetic-key-{index:07d}",
                timestamp,
                timestamp,
            )
        else:
            yield (
                chat_id,
                from_me,
                f"synthetic-key-{index:07d}",
                sender_jid_id,
                0,
                0,
                1,
                None,
                0,
                0,
                timestamp,
                timestamp,
                timestamp,
                message_type,
                text,
                0,
                0,
                index,
                0,
                0,
                None,
                None,
            )


def populate_media(connection: sqlite3.Connection, schema: str, media_rng: random.Random) -> None:
    mm_rows: list[tuple[object, ...]] = []
    amm_rows: list[tuple[object, ...]] = []
    read_cursor = connection.execute("SELECT _id, chat_row_id, message_type FROM message ORDER BY _id")

    while True:
        chunk = read_cursor.fetchmany(BATCH_SIZE)
        if not chunk:
            break
        for msg_id, chat_id, message_type in chunk:
            if msg_id <= 16:
                continue

            if message_type in (1, 2, 3, 9, 20):
                omit_mm = message_type == 1 and media_rng.random() < 0.03
                is_mixed_pdf_addon = message_type == 9 and media_rng.random() < 0.15

                if not omit_mm:
                    if message_type == 1:
                        mime = None if media_rng.random() < 0.03 else media_rng.choice(("image/jpeg", "image/webp"))
                        ext = "webp" if mime == "image/webp" else "jpg"
                        path = f"Media/WhatsApp Images/IMG-{msg_id:07d}.{ext}"
                        duration = 0
                        file_hash = f"img-hash-{msg_id % 500}"
                    elif message_type == 2:
                        mime = None if media_rng.random() < 0.03 else "audio/ogg; codecs=opus"
                        path = f"Media/WhatsApp Voice Notes/PTT-{msg_id:07d}.opus"
                        duration = media_rng.randint(1, 180)
                        file_hash = f"aud-hash-{msg_id % 500}"
                    elif message_type == 3:
                        mime = None if media_rng.random() < 0.03 else "video/mp4"
                        path = f"Media/WhatsApp Video/VID-{msg_id:07d}.mp4"
                        duration = media_rng.randint(1, 300)
                        file_hash = f"vid-hash-{msg_id % 500}"
                    elif message_type == 9:
                        mime = "image/png" if (not is_mixed_pdf_addon and media_rng.random() < 0.10) else "application/pdf"
                        path = f"Media/WhatsApp Documents/DOC-{msg_id:07d}.pdf"
                        duration = 0
                        file_hash = f"doc-hash-{msg_id % 500}"
                    else:
                        mime = None if (schema == "root" and media_rng.random() < 0.10) else "image/webp"
                        path = f"Media/WhatsApp Stickers/STK-{msg_id:07d}.webp"
                        duration = 0
                        file_hash = f"stk-hash-{msg_id % 40}"

                    file_size = media_rng.randint(8_000, 4_500_000)
                    if schema == "lite":
                        mm_rows.append((msg_id, path, mime, file_size, file_hash))
                    else:
                        mm_rows.append((msg_id, chat_id, path, file_size, file_hash, mime, duration))

                if omit_mm or is_mixed_pdf_addon or media_rng.random() < 0.06:
                    addon_count = 2 if media_rng.random() < 0.25 else 1
                    for addon_idx in range(addon_count):
                        if is_mixed_pdf_addon and addon_idx == 0:
                            amm_mime: str | None = "image/jpeg"
                        elif addon_idx == 1:
                            amm_mime = media_rng.choice(("application/pdf", "video/mp4", None))
                        else:
                            amm_mime = media_rng.choice(("image/jpeg", "video/mp4", "application/pdf", None))
                        amm_path = f"Media/WhatsApp Addons/ADD-{msg_id:07d}-{addon_idx}.dat"
                        amm_size = media_rng.randint(4_000, 1_500_000)
                        amm_rows.append((msg_id, addon_idx, chat_id, amm_path, amm_mime, amm_size))
            elif message_type == 0 and msg_id % 250 == 0:
                amm_mime = "image/jpeg" if (msg_id // 250) % 2 == 0 else "video/mp4"
                amm_rows.append(
                    (
                        msg_id,
                        0,
                        chat_id,
                        f"Media/WhatsApp Addons/ADD-{msg_id:07d}-0.dat",
                        amm_mime,
                        media_rng.randint(5_000, 500_000),
                    )
                )

            if len(mm_rows) >= BATCH_SIZE:
                _flush_message_media(connection, schema, mm_rows)
                mm_rows.clear()
            if len(amm_rows) >= BATCH_SIZE:
                _flush_addon_media(connection, amm_rows)
                amm_rows.clear()

    if mm_rows:
        _flush_message_media(connection, schema, mm_rows)
    if amm_rows:
        _flush_addon_media(connection, amm_rows)


def _flush_message_media(connection: sqlite3.Connection, schema: str, rows: list[tuple[object, ...]]) -> None:
    if schema == "lite":
        connection.executemany(
            "INSERT INTO message_media (message_row_id, file_path, mime_type, file_size, file_hash) VALUES (?, ?, ?, ?, ?)",
            rows,
        )
    else:
        connection.executemany(
            "INSERT INTO message_media (message_row_id, chat_row_id, file_path, file_size, file_hash, mime_type, media_duration) VALUES (?, ?, ?, ?, ?, ?, ?)",
            rows,
        )


def _flush_addon_media(connection: sqlite3.Connection, rows: list[tuple[object, ...]]) -> None:
    connection.executemany(
        "INSERT INTO addon_message_media (message_row_id, addon_message_index, chat_row_id, file_path, mime_type, file_size) VALUES (?, ?, ?, ?, ?, ?)",
        rows,
    )


def create_indexes(connection: sqlite3.Connection, schema: str) -> None:
    statements = [
        "CREATE INDEX idx_message_chat_type_ts ON message (chat_row_id, message_type, timestamp)",
        "CREATE INDEX idx_message_chat_type_from ON message (chat_row_id, message_type, from_me)",
        "CREATE INDEX idx_message_sender_jid ON message (sender_jid_row_id)",
        "CREATE INDEX idx_message_media_row ON message_media (message_row_id)",
        "CREATE INDEX idx_chat_jid ON chat (jid_row_id)",
        "CREATE INDEX idx_message_type_ts ON message (message_type, timestamp)",
        "CREATE INDEX idx_message_cover_global ON message (timestamp, message_type, chat_row_id, from_me, sender_jid_row_id)",
        "CREATE INDEX idx_message_cover_chat ON message (chat_row_id, timestamp, message_type, from_me, sender_jid_row_id)",
    ]
    if schema == "root":
        statements.extend(
            (
                "CREATE INDEX idx_call_log_jid ON call_log (jid_row_id)",
                "CREATE INDEX idx_message_chat_text ON message (chat_row_id, message_type) WHERE text_data IS NOT NULL",
            )
        )
    else:
        statements.append("CREATE UNIQUE INDEX idx_chat_import_key ON chat (import_key)")
    for statement in statements:
        connection.execute(statement)


def validate_dataset(connection: sqlite3.Connection, count: int, schema: str) -> None:
    assert connection.execute("SELECT COUNT(*) FROM message").fetchone()[0] == count
    assert connection.execute("SELECT COUNT(*) FROM chat").fetchone()[0] == CHAT_COUNT
    assert connection.execute("SELECT COUNT(*) FROM message WHERE chat_row_id = ?", (EMPTY_CHAT_ID,)).fetchone()[0] == 0
    assert connection.execute("SELECT COUNT(*) FROM message WHERE chat_row_id = ?", (SINGLE_MESSAGE_CHAT_ID,)).fetchone()[0] == 1
    assert connection.execute("SELECT COUNT(*) FROM message WHERE timestamp = 0").fetchone()[0] >= 1
    assert connection.execute("SELECT COUNT(*) FROM message WHERE chat_row_id = ?", (CHAT_COUNT + 1000,)).fetchone()[0] == 1
    assert connection.execute("SELECT COUNT(*) FROM message WHERE sender_jid_row_id = 999999").fetchone()[0] == 1
    assert connection.execute("SELECT COUNT(*) FROM jid WHERE raw_string = 'persona_lid@lid'").fetchone()[0] == 1
    assert connection.execute("SELECT COUNT(*) FROM jid WHERE raw_string = '\U0001f642emoji@s.whatsapp.net'").fetchone()[0] == 1
    if schema == "root":
        assert connection.execute("SELECT COUNT(*) FROM message WHERE timestamp IS NULL").fetchone()[0] == 1
        assert connection.execute("SELECT COUNT(*) FROM pragma_table_info('message')").fetchone()[0] == 23
        assert connection.execute("SELECT COUNT(*) FROM pragma_table_info('jid_map') WHERE name = 'lid_row_id' AND pk = 1").fetchone()[0] == 1
    assert connection.execute("SELECT MAX(timestamp) FROM message").fetchone()[0] >= epoch_ms(datetime(2029, 1, 1, tzinfo=UTC))
    assert connection.execute("SELECT COUNT(*) FROM message WHERE text_data = ''").fetchone()[0] == 1
    assert connection.execute("SELECT COUNT(*) FROM message_media").fetchone()[0] > 0
    assert connection.execute("SELECT COUNT(*) FROM addon_message_media").fetchone()[0] > 0


def generate_database(path: Path, schema: str, count: int, seed: int) -> None:
    if count < 64:
        raise ValueError("--messages must be at least 64 to preserve all forced cases")
    if path.exists():
        raise FileExistsError(f"output already exists: {path}")

    path.parent.mkdir(parents=True, exist_ok=True)
    rng = random.Random(seed)
    timestamp_for = make_timestamp_generator(count, seed)
    try:
        connection = sqlite3.connect(path)
        with connection:
            connection.execute("PRAGMA journal_mode = OFF")
            connection.execute("PRAGMA synchronous = OFF")
            connection.execute("PRAGMA temp_store = MEMORY")
            create_schema(connection, schema)
            chat_jid_ids, lid_jid_id, emoji_jid_id = insert_jids(connection, schema)
            insert_chats(connection, schema, chat_jid_ids)

            insert_sql = (
                "INSERT INTO message (chat_row_id, from_me, sender_jid_row_id, timestamp, message_type, text_data, key_id, received_timestamp, receipt_server_timestamp) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)"
                if schema == "lite"
                else "INSERT INTO message (chat_row_id, from_me, key_id, sender_jid_row_id, status, broadcast, recipient_count, participant_hash, origination_flags, origin, timestamp, received_timestamp, receipt_server_timestamp, message_type, text_data, starred, lookup_tables, sort_id, message_add_on_flags, view_mode, translated_text, view_replies_thread_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
            )
            batch = []
            for row in make_rows(count, schema, rng, timestamp_for, lid_jid_id, emoji_jid_id):
                batch.append(row)
                if len(batch) == BATCH_SIZE:
                    connection.executemany(insert_sql, batch)
                    batch.clear()
            if batch:
                connection.executemany(insert_sql, batch)
            media_rng = random.Random(seed + 104729)
            populate_media(connection, schema, media_rng)
            create_indexes(connection, schema)
            validate_dataset(connection, count, schema)
        connection.close()
    except Exception:
        try:
            connection.close()
        except UnboundLocalError:
            pass
        path.unlink(missing_ok=True)
        raise


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--schema", choices=("lite", "root"), required=True)
    parser.add_argument("--messages", type=int, required=True)
    parser.add_argument("--seed", type=int, default=1)
    parser.add_argument("--out", type=Path, required=True)
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    try:
        generate_database(args.out, args.schema, args.messages, args.seed)
    except (OSError, sqlite3.Error, ValueError) as error:
        print(f"error: {error}", file=sys.stderr)
        return 2
    size_mb = args.out.stat().st_size / (1024 * 1024)
    print(f"Generated {args.schema} database: {args.out} ({args.messages:,} messages, {size_mb:.1f} MiB)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
