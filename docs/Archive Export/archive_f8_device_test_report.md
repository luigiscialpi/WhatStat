# Report collaudo reale — Fase F8 (P6)

Data: 2026-12-09

## 1. Ambiente e artefatti testati

- **Sorgente Root:** Redmi Note 9 Pro (`d511899c`, Android 12)
- **Destinazione Lite:** Samsung SM-A366B (`RFCY81GL5CW`, Android 17)
- **Commit iniziale (Fase 0 + primo tentativo F1.3):** `cc6fa40756ff54785244d36153a01efb2442f859`
- **Commit finale testato (dopo fix ricevitore v2):** `0370eab5cadd99c2a6d585200b2916fca29ae93d`
- **APK debug (`it.luigiscialpi.chatstat.debug`) SHA-256:** `2ffd42981bd36bab2f191eb90ff54b12251979c4b7ef357ce8504b9b20602190`

Chat usate nel test (alias convenzionali, nessun dato personale):
- **A ("Lavoro"):** `chat_id = 708`, 1-a-1 (`...8988`), 56 messaggi e 18 media in E1; 59 messaggi (+3) e 19 media (+1) in E2.
- **B ("Regalo mamma & papà"):** `chat_id = 17`, gruppo (`...4683`), 519 messaggi e 30 media in E2.

## 2. Tabella delle verifiche

| ID | Esito | Evidenza |
|---|---|---|
| F0.a | PASS | P3, P4, P5 e gate verdi confermati su `cc6fa407` |
| F0.b | PASS | Nessun dato da conservare nei pacchetti debug |
| F0.c (Redmi) | PASS | `d511899c` su `cc6fa407`: 17/17 test passati (`ChatIdentityByIdTest`, `ArchiveMediaCleanerTest`, `ArchiveCoreBuilderTest`, `ArchiveImporterEndToEndTest`, `ArchiveAdditiveImporterTest`, `LiteCoreExporterTest`) |
| F0.c (Samsung) | PASS | `RFCY81GL5CW` su `cc6fa407`: 17/17 test passati (stesse 6 classi) |
| F0.d | PASS | APK debug installato su Redmi e Samsung (su `cc6fa407` e reinstallato su `0370eab5`) |
| F1.1 | PASS | Setup Root completato sul Redmi |
| F1.2 | PASS | Candidate identificate da `msgstore.db` (`708` e `17`) |
| F1.3 | PASS | Su `cc6fa407` FAIL per ricevitore PC fermo a header v1 (risolto in `0370eab5`). Su `0370eab5`: export solo A verso `pc-receiver` completato (`archiveId=c2b0f18e-ccba-4f81-b28f-1e5ffbec54ed`, core `72641` B, media-001 `12541028` B) |
| F1.4 | PASS | `verify_archive.py`: 41/41 controlli OK. Header/manifest v2, `scope=chats`, `importKeys=1`, `chats=1`, `messages=56`, `mediaFiles=18`, `E1 createdAtMs=1796807819915`, `accountKey=null` |
| F2.5 | PASS | Samsung vuoto (`files/` assente); E1 copiato in `Download/f8_e1/` con MediaScanner |
| F2.6 | PASS | Import E1 su Samsung completato senza dialogo di conflitto e senza errori |
| F2.7 | PASS | DB Samsung (`S1`): `chats=1`, `messages=56`, `root_id_reliable=1` su 56, `duplicates=0`, `lite_archive` 1 riga (`c2b0f18e...`, `core_imported_at` valorizzato), `import_timestamp=1796807819915` (`E1`), `message_media=18`, `missing/broken=0` |
| F2.8 | PASS | ChatList data `E1`, dettaglio `54==54` messaggi visibili tra Redmi e Samsung, Media Gallery senza placeholder, screenshot salvato |
| F2.9 | PASS | Snapshot S1 salvato (`lite_msgstore.db` SHA-256 `4508106d...`, `lite_wa.db` `c69c7c83...`); logcat `ArchiveImporter`/`ArchiveMediaCleaner` senza errori |
| F3.10 | PASS | Nuovo messaggio su "Lavoro" + ri-estrazione DB Root Redmi: A `59` msg (+3), `19` media (+1); B `519` msg, `30` media |
| F3.11 | PASS | Export A+B su `0370eab5` (`archiveId=6e32f58f-621c-497c-b1d0-6828001afb87`, core `181543` B, media-001 `16008518` B). `verify_archive.py`: 41/41 OK (`v2`, `scope=chats`, `importKeys=2`, `chats=2`, `messages=578`, `mediaFiles=49`, 45 voci nei volumi, 3 mancanti in origine su Redmi). `E2 createdAtMs=1796808470643` |
| F4.12 | PASS | Dialogo conflitto mostrato solo per A (default `Salta`), B assente dal dialogo. Snapshot S2 salvato prima della conferma: `lite_msgstore.db` e `lite_wa.db` identici a S1 |
| F4.13 | PASS | Scelta esplicita `Unisci` su A, import completato |
| F4.14 | PASS | `chats=2` (`chat_id=1` A `59` msg, `chat_id=2` B `519` msg, `duplicates=0`). Media A: `18` in `arch1` (`c2b0f18e...`) preservati + `1` nuovo in `arch2` (`6e32f58f...`); Media B: `27` in `arch2` (+3 vuoti mancanti in origine); `missing/broken=0`. `lite_archive`: 2 righe; `import_timestamp=1796808470643` (`E2`) su entrambe |
| F4.15 | PASS | ChatList, Media Gallery e ricerca globale senza doppioni verificati in app su Samsung |
| F5.a (Annulla) | PASS | Da S1 (`560c01ac...`), premuto `Annulla` su E2: `lite_msgstore.db` e `lite_wa.db` identici a S1, nessuna `.chatstat-core-import-*` residua, solo `lite_archive_c2b0f18e...` in `lite_media/` |
| F5.b (Salta) | PASS | B aggiunta (`chat_id=2`, `519` msg, `E2`), A invariata (`chat_id=1`, `56` msg, `E1`) |
| F5.c (Sostituisci) | PASS | A sostituita con E2 (`59` msg, `0` duplicati), B aggiunta (`519` msg); `lite_archive_c2b0f18e...` rimossa da `lite_media/` e `lite_archive`; tutti i media in `arch2`; toast con spazio liberato confermato |
| F5.d (Chat distinta) | PASS | 3 chat nel DB (`chat_id=1` `...8988` `56` msg `E1`, `chat_id=2` `...4683` `519` msg `E2`, `chat_id=3` `...8988` `59` msg `E2`). Gallery, link/domini e dettaglio separati; lista Media con 2 righe distinte senza crash |
| F5.e (Interruzione) | NON ESEGUITO | Caso facoltativo omesso su decisione finale del proprietario |

## 3. Bug trovato e risolto durante il collaudo

- **F1.3 su `cc6fa407`:** `ArchiveExporter` inviava volumi con header `v2` (`ArchiveHeader.CURRENT_FORMAT_VERSION = 2`), mentre `PcTransferReceiver.validateVolumeHeader` (`ARCHIVE_FORMAT_VERSION = 1`) li rifiutava con HTTP 422 (`Esportazione non riuscita`).
- **Risoluzione:** commit `0370eab5` (`fix(archive-F8): accept format v2 in PC receiver and verify tools, document version compatibility`). Tutti i test reali da F1.3 a F5.d sono stati poi eseguiti e superati su `0370eab5`.

## 4. Osservazioni UI e limiti non bloccanti

- In **F5.d (chat distinta)**, la ricerca parole globale (`WordSearchScreen`) aggrega i risultati per mittente (`result.jid`) e mostra il solo titolo della chat senza `chat_id`: con due chat distinte aventi lo stesso contatto/titolo non si distingue a colpo d'occhio da quale delle due provenga il singolo messaggio. I dati nei DB e nelle schermate per chat restano comunque separati.

## 5. Cosa NON e' stato verificato

- **Test strumentati su `0370eab5`:** la suite mirata (`F0.c`) e' stata eseguita su `cc6fa407` prima del fix al ricevitore/script, non rieseguita su `0370eab5`.
- **F5.e (Interruzione durante il dialogo):** caso facoltativo non eseguito.
- **Cifratura (F5) e volumi multipli (> 500 MB):** fuori dal perimetro di questo collaudo F8 (usati archivi in chiaro a singolo volume media).

## 6. Stato finale dei dispositivi

- **Redmi (`d511899c`):** `it.luigiscialpi.chatstat.debug` installata con DB Root estratto (stato E2); nessun `adb reverse` attivo; app release e WhatsApp non toccati.
- **Samsung (`RFCY81GL5CW`):** `it.luigiscialpi.chatstat.debug` installata nello stato finale di F5.d (3 chat, 2 archivi); file di test in `Download/f8_e1/` e `Download/f8_e2/`; app release e WhatsApp non toccati.
