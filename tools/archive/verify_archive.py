#!/usr/bin/env python3
"""Check a whole unencrypted .chatstat archive (core + media volumes) received on the PC.

Usage: python3 verify_archive.py [--quick] [--verbose] <folder>

The folder holds chatstat-<uuid>-core.chatstat and chatstat-<uuid>-media-NNN.chatstat.
It prints numbers only: never chat text, contact names or media file names.
--quick skips the CRC check of every media entry (listing only).
--verbose prints every passed check; by default only the summary and the first failure.
Exit code 0 if every check passes, 1 otherwise. Standard library only.
"""
import json
import re
import shutil
import sqlite3
import struct
import sys
import tempfile
import uuid
import zipfile
from pathlib import Path

HEADER = struct.Struct(">8sHHBI16s")
# formatVersion values the app can read (ArchiveHeader.MIN_SUPPORTED_FORMAT_VERSION..CURRENT_FORMAT_VERSION).
SUPPORTED_VERSIONS = (1, 2)
VOLUME_NAME = re.compile(r"^chatstat-([0-9a-f-]{36})-(core|media-(\d{3}))\.chatstat$")
DATABASES = ("lite_msgstore.db", "lite_wa.db")
REQUIRED = ("manifest.json",) + DATABASES + ("prefs/badge_unlocks.json", "prefs/sender_colors.json")
PHYSICAL_EXTENSIONS = {"mp4", "3gp", "mov", "m4v", "opus", "aac", "mp3", "m4a", "wav"}
ZIP_SCHEME = "zip://"


class CheckFailed(Exception):
    pass


VERBOSE = False
PASSED = [0]


def check(condition, message):
    if not condition:
        raise CheckFailed(message)
    PASSED[0] += 1
    if VERBOSE:
        print("OK  " + message)


def read_header(path):
    with open(path, "rb") as source:
        raw = source.read(HEADER.size)
    check(len(raw) == HEADER.size, "intestazione completa (%s)" % short(path))
    magic, version, flags, role, index, archive_id = HEADER.unpack(raw)
    check(magic == b"CHATSTAT" and version in SUPPORTED_VERSIONS, "firma e versione %d (%s)" % (version, short(path)))
    check(flags == 0, "volume non cifrato (%s)" % short(path))
    return role, index, str(uuid.UUID(bytes=archive_id)), version


def read_scope(manifest, version):
    """Manifest v2 declares scope (all/chats) and importKeys; v1 and omitted defaults mean the whole source."""
    scope = manifest.get("scope", "all")
    import_keys = manifest.get("importKeys", [])
    check(scope in ("all", "chats"), "scope del manifest valido")
    check(version >= 2 or scope == "all", "il formato v1 non puo' dichiarare scope chat")
    if scope == "all":
        check(not import_keys, "scope tutto: nessun importKeys")
    else:
        check(len(import_keys) >= 1, "scope chat: almeno un importKey")
    return scope, import_keys


def check_import_keys(connection, scope, import_keys):
    if scope != "chats":
        return
    rows = connection.execute(
        "SELECT DISTINCT import_key FROM chat WHERE import_key IS NOT NULL AND import_key != ''"
    ).fetchall()
    keys = sorted(row[0] for row in rows)
    check(keys == sorted(import_keys), "importKeys del manifest = chat nel database (database %d, manifest %d)" % (len(keys), len(import_keys)))


def short(path):
    match = VOLUME_NAME.match(path.name)
    return match.group(2) if match else "file non riconosciuto"


def is_valid_entry_name(name):
    return (
        bool(name)
        and not name.startswith("/")
        and "\\" not in name
        and "\x00" not in name
        and "|" not in name
        and all(part not in ("", ".", "..") for part in name.split("/"))
    )


def is_physical(entry_name):
    base = entry_name.rsplit("/", 1)[-1]
    return "." in base and base.rsplit(".", 1)[-1].lower() in PHYSICAL_EXTENSIONS


def decode_zip_entry(encoded):
    return encoded.replace("%2B", "+").replace("%25", "%")


def classify(path, archive_id):
    """Return (kind, volume_index_or_None, entry_name_or_None) for a rewritten media path."""
    if not path:
        return "vuoto", None, None
    folder = "lite_archive_" + archive_id
    prefix = ZIP_SCHEME + folder + "/media/"
    if path.startswith(prefix):
        rest = path[len(prefix):]
        match = re.match(r"^(\d+)\.zip\|(.+)$", rest)
        if not match:
            return "malformato", None, None
        return "zip", int(match.group(1)), decode_zip_entry(match.group(2))
    files_prefix = folder + "/files/"
    if path.startswith(files_prefix):
        return "files", None, path[len(files_prefix):]
    return "originale", None, None


def verify(folder, work, quick):
    files = sorted(p for p in folder.iterdir() if p.is_file())
    parts = [p for p in files if p.name.endswith(".part") or p.name.startswith(".chatstat-")]
    check(not parts, "nessun file temporaneo .part (%d)" % len(parts))
    volumes = {}
    for path in files:
        match = VOLUME_NAME.match(path.name)
        if not match:
            continue
        role = 0 if match.group(2) == "core" else 1
        index = 0 if role == 0 else int(match.group(3))
        check((role, index) not in volumes, "volume non duplicato")
        volumes[(role, index)] = (path, match.group(1))
    cores = [key for key in volumes if key[0] == 0]
    media = sorted(key[1] for key in volumes if key[0] == 1)
    check(len(cores) == 1, "un solo volume core (%d)" % len(cores))
    check(media == list(range(1, len(media) + 1)), "volumi media contigui da 1 a %d" % len(media))
    print("    volumi media: %d" % len(media))

    ids = set()
    versions = set()
    for (role, index), (path, name_id) in volumes.items():
        header_role, header_index, header_id, header_version = read_header(path)
        versions.add(header_version)
        check(header_role == role and header_index == index, "ruolo e indice di %s %d" % (("core", "media")[role], index))
        check(header_id == name_id, "archiveId uguale al nome file (%s %d)" % (("core", "media")[role], index))
        ids.add(header_id)
    check(len(ids) == 1, "un solo archiveId in tutti i volumi")
    check(len(versions) == 1, "una sola versione di formato in tutti i volumi")
    archive_id = ids.pop()
    format_version = versions.pop()

    core_path = volumes[(0, 0)][0]
    with zipfile.ZipFile(core_path) as core:
        names = core.namelist()
        check(core.testzip() is None, "CRC di tutte le voci del core")
        missing = [name for name in REQUIRED if name not in names]
        check(not missing, "voci obbligatorie del core presenti" + (": mancano %d" % len(missing) if missing else ""))
        manifest = json.loads(core.read("manifest.json").decode("utf-8"))
        extracted = {}
        for name in DATABASES:
            target = work / name
            with core.open(name) as source, open(target, "wb") as output:
                shutil.copyfileobj(source, output)
            extracted[name] = target
    check(manifest["archiveId"] == archive_id, "archiveId del manifest uguale a quello dei volumi")
    check(manifest["formatVersion"] == format_version, "formatVersion del manifest uguale a quella degli header")
    scope, import_keys = read_scope(manifest, format_version)
    print("    formato v%d, scope: %s, importKeys: %d" % (format_version, scope, len(import_keys)))
    counts = manifest["counts"]
    print("    sorgente: %s, app %s (%s)" % (manifest["source"], manifest["appVersionName"], manifest["appVersionCode"]))
    print("    avvisi: %s" % manifest.get("warnings", []))

    listed = {(v["role"], v["index"]): v for v in manifest["volumes"]}
    check(set(listed) == {("core", 0)} | {("media", i) for i in media}, "volumi del manifest = volumi ricevuti")

    entries_by_volume = {}
    seen = {}
    total_entries = 0
    total_bytes = 0
    for index in media:
        path, _ = volumes[(1, index)]
        info = listed[("media", index)]
        check(info["fileName"] == path.name, "nome file del manifest, media %d" % index)
        check(info["bytes"] == path.stat().st_size, "byte del manifest = dimensione file, media %d" % index)
        with zipfile.ZipFile(path) as archive:
            infos = archive.infolist()
            names = [i.filename for i in infos]
            check(len(names) == len(set(names)), "nessuna voce duplicata nel volume %d" % index)
            check(all(is_valid_entry_name(n) for n in names), "nomi voce validi nel volume %d" % index)
            check(info.get("entries") == len(names), "voci del manifest = voci dello ZIP, media %d (%d)" % (index, len(names)))
            if not quick:
                check(archive.testzip() is None, "CRC di tutte le voci del volume %d" % index)
            for name in names:
                if name in seen:
                    raise CheckFailed("una voce compare in piu' volumi")
                seen[name] = index
            entries_by_volume[index] = set(names)
            total_entries += len(names)
            total_bytes += sum(i.file_size for i in infos)
    print("    voci media totali: %d, byte non compressi: %d" % (total_entries, total_bytes))

    referenced = set()
    kinds = {"vuoto": 0, "originale": 0, "zip": 0, "files": 0, "malformato": 0}
    dangling = 0
    wrong_form = 0
    for name, database in extracted.items():
        connection = sqlite3.connect(str(database))
        try:
            check(connection.execute("PRAGMA integrity_check").fetchone()[0] == "ok", "integrity_check di " + name)
            if name != "lite_msgstore.db":
                continue
            chats = connection.execute("SELECT COUNT(*) FROM chat").fetchone()[0]
            messages = connection.execute("SELECT COUNT(*) FROM message").fetchone()[0]
            check(chats == counts["chats"], "chat: database %d, manifest %d" % (chats, counts["chats"]))
            check(messages == counts["messages"], "messaggi: database %d, manifest %d" % (messages, counts["messages"]))
            check_import_keys(connection, scope, import_keys)
            rows = 0
            for table in ("message_media", "addon_message_media"):
                for (path,) in connection.execute("SELECT file_path FROM %s" % table):
                    rows += 1
                    kind, volume, entry = classify(path, archive_id)
                    kinds[kind] += 1
                    if kind == "zip":
                        if volume not in entries_by_volume or entry not in entries_by_volume[volume]:
                            dangling += 1
                        else:
                            referenced.add(entry)
                            wrong_form += 1 if is_physical(entry) else 0
                    elif kind == "files":
                        if entry not in seen:
                            dangling += 1
                        else:
                            referenced.add(entry)
                            wrong_form += 0 if is_physical(entry) else 1
            check(rows == counts["mediaFiles"], "righe media: database %d, manifest %d" % (rows, counts["mediaFiles"]))
        finally:
            connection.close()
    print(
        "    righe media: vuote %d, originali (non impacchettate) %d, in zip %d, file fisici %d"
        % (kinds["vuoto"], kinds["originale"], kinds["zip"], kinds["files"])
    )
    check(kinds["malformato"] == 0, "nessun percorso media malformato")
    check(dangling == 0, "nessun riferimento a voci inesistenti (%d)" % dangling)
    check(wrong_form == 0, "forma del percorso coerente con l'estensione (%d)" % wrong_form)
    orphans = total_entries - len(referenced)
    check(orphans == 0, "ogni voce dei volumi e' referenziata dal core (non referenziate: %d)" % orphans)


def main(arguments):
    global VERBOSE
    quick = "--quick" in arguments
    VERBOSE = "--verbose" in arguments
    arguments = [a for a in arguments if a not in ("--quick", "--verbose")]
    if len(arguments) != 1 or not Path(arguments[0]).is_dir():
        print(__doc__)
        return 1
    # The databases hold chats in clear: the temporary copy is always removed.
    with tempfile.TemporaryDirectory(prefix="chatstat-verify-") as directory:
        try:
            verify(Path(arguments[0]), Path(directory), quick)
        except CheckFailed as failure:
            print("FALLITO  %s" % failure)
            print("RISULTATO: FALLITO")
            return 1
        except Exception as error:  # damaged ZIP, JSON or database
            print("FALLITO  %s: %s" % (type(error).__name__, error))
            print("RISULTATO: FALLITO")
            return 1
    print("controlli superati: %d" % PASSED[0])
    print("RISULTATO: OK")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
