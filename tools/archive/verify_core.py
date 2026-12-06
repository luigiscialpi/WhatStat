#!/usr/bin/env python3
"""Check an unencrypted .chatstat core volume. Prints numbers only, never chat content.

Usage: python3 verify_core.py <file.chatstat>
Exit code 0 if every check passes, 1 otherwise. Standard library only.
"""
import json
import shutil
import sqlite3
import struct
import sys
import tempfile
import uuid
import zipfile
from pathlib import Path

HEADER = struct.Struct(">8sHHBI16s")
DATABASES = ("lite_msgstore.db", "lite_wa.db")
REQUIRED = ("manifest.json",) + DATABASES + ("prefs/badge_unlocks.json", "prefs/sender_colors.json")


class CheckFailed(Exception):
    pass


def check(condition, message):
    if not condition:
        raise CheckFailed(message)
    print("OK  " + message)


def scalar(connection, query):
    return connection.execute(query).fetchone()[0]


def extract(archive, name, directory):
    target = directory / name
    with archive.open(name) as source, open(target, "wb") as output:
        shutil.copyfileobj(source, output)
    return target


def verify(path, work):
    with open(path, "rb") as source:
        raw = source.read(HEADER.size)
        check(len(raw) == HEADER.size, "intestazione completa")
        magic, version, flags, role, index, archive_id = HEADER.unpack(raw)
        check(magic == b"CHATSTAT", "firma CHATSTAT")
        check(version == 1, "versione formato 1")
        check(flags == 0, "volume non cifrato")
        check(role == 0 and index == 0, "volume core con indice 0")
        archive_id = str(uuid.UUID(bytes=archive_id))
        payload = work / "payload.zip"
        with open(payload, "wb") as output:
            shutil.copyfileobj(source, output)

    with zipfile.ZipFile(payload) as archive:
        check(archive.testzip() is None, "CRC di tutte le voci ZIP")
        names = archive.namelist()
        check(len(names) == len(set(names)), "nessuna voce duplicata")
        missing = [name for name in REQUIRED if name not in names]
        check(not missing, "voci obbligatorie presenti" + (": mancano " + ", ".join(missing) if missing else ""))
        extra = [name for name in names if name not in REQUIRED and not name.startswith("avatars/")]
        check(not extra, "nessuna voce inattesa (%d)" % len(extra))
        print("    avatar: %d" % sum(1 for name in names if name.startswith("avatars/")))

        manifest = json.loads(archive.read("manifest.json").decode("utf-8"))
        check(manifest["formatVersion"] == 1, "formatVersion del manifest")
        check(manifest["archiveId"] == archive_id, "archiveId uguale tra intestazione e manifest")
        volumes = [(volume["role"], volume["index"]) for volume in manifest["volumes"]]
        check(volumes == [("core", 0)], "manifest con il solo volume core")
        counts = manifest["counts"]
        print("    sorgente: %s, app %s (%s)" % (manifest["source"], manifest["appVersionName"], manifest["appVersionCode"]))
        print("    avvisi: %s" % manifest.get("warnings", []))

        databases = {name: extract(archive, name, work) for name in DATABASES}

    for name, database in databases.items():
        connection = sqlite3.connect(str(database))
        try:
            check(scalar(connection, "PRAGMA integrity_check") == "ok", "integrity_check di " + name)
            if name == "lite_msgstore.db":
                chats = scalar(connection, "SELECT COUNT(*) FROM chat")
                messages = scalar(connection, "SELECT COUNT(*) FROM message")
                media = scalar(connection, "SELECT COUNT(*) FROM message_media") + scalar(
                    connection, "SELECT COUNT(*) FROM addon_message_media"
                )
                check(chats == counts["chats"], "chat: database %d, manifest %d" % (chats, counts["chats"]))
                check(
                    messages == counts["messages"],
                    "messaggi: database %d, manifest %d" % (messages, counts["messages"]),
                )
                check(media == counts["mediaFiles"], "righe media: database %d, manifest %d" % (media, counts["mediaFiles"]))
            else:
                print("    contatti: %d" % scalar(connection, "SELECT COUNT(*) FROM wa_contacts"))
        finally:
            connection.close()


def main(arguments):
    if len(arguments) != 1:
        print(__doc__)
        return 1
    # The archive holds chats in clear: the temporary copy is always removed.
    with tempfile.TemporaryDirectory(prefix="chatstat-verify-") as directory:
        try:
            print("file: %d byte" % Path(arguments[0]).stat().st_size)
            verify(arguments[0], Path(directory))
        except CheckFailed as failure:
            print("FALLITO  %s" % failure)
            print("RISULTATO: FALLITO")
            return 1
        except Exception as error:  # damaged ZIP, JSON or database
            print("FALLITO  %s: %s" % (type(error).__name__, error))
            print("RISULTATO: FALLITO")
            return 1
    print("RISULTATO: OK")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
