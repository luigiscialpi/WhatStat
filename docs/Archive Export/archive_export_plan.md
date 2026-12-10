# WhatStat - Piano di sviluppo: Archivio ChatStat (export/import completo)

Data: 2026-12-07
Stato: F1-F6, F8, P6a/P6b e P8 implementate. Export e import completi sono stati collaudati su Redmi e Samsung il 2026-12-09: 28 volumi media, 1 core, 14.317.766.453 byte sorgente. Restano aperti il problema media su Android 9, la decisione sulla deduplica delle chiamate globali e la verifica del ricevitore distribuito. La disconnessione durante il core, l'interruzione manuale e la misura del picco multi-GB sono opzionali e non verificate. R5 da valutare; R6e/F7 opzionali. SAF/cloud sospesi; P7 non pianificata. Dettagli e limiti nella sezione 7.

Scopo: esportare tutto cio' che ChatStat usa per le statistiche (DB messaggi, contatti, avatar, media, preferenze), in modo che sia importabile su un telefono SENZA root e poi ampliabile con nuovi import ZIP in Lite Mode.

Caso d'uso guida: oggi il telefono ha root e ChatStat legge il DB live di WhatsApp. Domani non ci sara' piu' root. L'utente vuole portare tutto sul nuovo telefono, senza perdere statistiche e media, e continuare ad aggiungere chat/messaggi con gli ZIP di WhatsApp.

Questo documento e' scritto per un esecutore che NON conosce il codice. Ogni fase ha: obiettivo, file, cosa fare, criteri di accettazione. Le parti ad alto rischio (SQL di conversione, formato file, ZIP, crittografia) sono specificate in dettaglio: seguile alla lettera.

## Indice

0. Regole per chi esegue
1. Decisioni prese
2. Fatti verificati / trappole
3. F0 - Spike su device (verifiche per il rilascio F4)
4. Specifica del formato archivio
5. Fasi di sviluppo (F1-F8; ordine di esecuzione: F8 prima di F6 e F7; follow-up P6a, P6b, P8 decisi il 2026-12-09; P7 ragionata e NON pianificata)
6. Fuori scope
7. Checklist di chiusura

---

## 0. Regole per chi esegue

- Se un simbolo citato qui (classe, funzione, file) non si trova nel codice, FERMATI e chiedi. Non inventare un'alternativa.
- Cerca sempre per nome di simbolo, mai fidandoti del solo numero di riga.
- UNA fase per sessione. Non iniziare la fase successiva senza richiesta esplicita.
- Leggi `README.md` (indice) e `AGENTS.md` prima di iniziare. Approfondisci solo le sezioni 3, 12, 13, 18 del README.
- Le regole ktlint e di stile Kotlin sono quelle di `docs/engagement_features_plan.md`, sezione 0 (un parametro per riga con virgola finale, riga max 140, import in ordine lessicografico, niente wildcard, niente FQN inline, `when` multi-riga con graffe).
- Dopo OGNI task che tocca Kotlin/Compose, esegui in ordine e considera valido solo l'esito di Gradle:
  1. `./gradlew ktlintFormat`
  2. `./gradlew ktlintCheck`
  3. `./gradlew :app:compileDebugKotlin :app:compileReleaseKotlin`
  4. `./gradlew :app:testDebugUnitTest`
- Non fare mai commit. Non toccare git.
- Non modificare il comportamento di: `LiteDbWriter.writeChat`, `LiteModeManager.importAndProcess`, i flussi Root (`SetupService`, `WhatsAppRepository`). I refactor richiesti (F2) sono ESTRAZIONI pure: stesso comportamento, stessi test.
- Non modificare il costruttore di `AnalyticsRepository` ne' `di/AppModule.kt`. Le nuove classi usano `@Singleton` + `@Inject constructor`.
- Lavoro pesante sempre su `Dispatchers.IO`. Mai query o I/O grosso sul main thread. Progresso esposto con `StateFlow`.
- Stringhe utente: tutte in `res/values/strings.xml` E in ogni cartella `res/values-*` esistente (le traduzioni usano i caratteri nativi della lingua, come i file esistenti). Niente stringhe hardcoded in Kotlin/Compose.
- Codice, commenti e questo documento: solo ASCII, niente emoji.
- Nel progetto NON ci sono Robolectric ne' sqlite-jdbc: i test JVM (`app/src/test`) non possono usare `android.database`. Quindi: tutta la logica che non tocca SQLite/Android va in classi Kotlin pure (testabili con JUnit4); la parte SQL si verifica con il test di parita' (F2) su device/emulatore.
- Le verifiche su device reale (root, SAF, provider cloud, trasferimento USB/ADB al PC e volumi grandi) le fa il proprietario del progetto. Non dichiarare "verificato" cio' che non hai potuto eseguire: scrivilo in chiaro nel report finale.

---

## 1. Decisioni prese

Il proprietario puo' cambiarle; chi esegue NON deve cambiarle di sua iniziativa.

| Argomento | Decisione |
|---|---|
| Nome e formato | "Archivio ChatStat", estensione `.chatstat`, insieme di VOLUMI indipendenti (non uno ZIP spezzato) |
| Modello dati | Archivio sempre in schema Lite (un solo DB), anche se la sorgente e' Root. Si conservano JID reali, chiamate e tabelle di sistema dei gruppi |
| Volumi | 1 volume `core` (DB, contatti, avatar, preferenze, manifest) + N volumi `media`. Ogni volume e' importabile da solo |
| Ambito del `core` | (2026-12-07, F8) Il `core` contiene SOLO le chat selezionate, con i loro messaggi, tabelle correlate, contatti e avatar dei partecipanti. "Tutte le chat" produce un `core` completo ma con la stessa semantica (nessun caso speciale) |
| Media | Scelta dell'utente: per chat, per tipo, per periodo. "Tutto" e' ammesso |
| Dimensione volume media | Scelta tra 500 MB, 1 GB, 2 GB (default), 3,5 GB. Mai oltre 50000 entry per volume (vedi trappola T14) |
| Destinazione | Flusso base F4: SAF verso locale/SD o provider cloud solo se testato. Fallback: staging e trasferimento manuale di un volume alla volta. Nessun upload cloud nativo in v1. Export PC diretto via USB/ADB: proposta da validare con S4 |
| Cifratura | Passphrase opzionale. PBKDF2-HMAC-SHA256 + AES-256-GCM a streaming. La passphrase non viene MAI salvata su disco |
| Import | Sempre in Lite Mode. (2026-12-07, F8) L'import AGGIUNGE chat al Lite esistente: non sostituisce mai l'intero DB, nemmeno con un `core` completo. Per ogni chat gia' presente l'utente sceglie Unisci, Sostituisci questa chat o Salta. Unisci e' il default solo se l'account coincide; altrimenti serve conferma esplicita, con Salta come default. Nessun dato Lite si perde senza conferma. Comportamento attuale (F3, sostituzione totale) valido fino a F8 |
| Account sorgente | (2026-12-07, F8) Una stessa persona in due account WhatsApp diversi = due conversazioni distinte. L'identita' di una chat e' `(account, JID)`, non solo il JID. Archivi di account diversi non si uniscono mai in automatico |
| Ampliamento | Merge guidato di un ZIP WhatsApp dentro una chat gia' presente (F6). Sempre confermato dall'utente |
| Eliminazione chat Lite | (2026-12-09) Eliminare una chat Lite elimina TUTTI i suoi dati, qualunque sia l'origine (ZIP WhatsApp o archivio): righe del DB, JID/contatti/avatar/colori non piu' usati e media. Nei volumi condivisi si eliminano le singole voci non piu' referenziate (P6a) |
| ZIP su chat esistente | (2026-12-09) Il ZIP della stessa conversazione deve AGGIUNGERSI alla chat gia' presente, anche se questa arriva da un archivio (es. chat esportata da un telefono Root, poi ZIP esportato dal nuovo telefono Lite). Il riconoscimento usa anche un campione di messaggi (F6 esteso, P6b). L'unione resta sempre confermata dall'utente. Un re-import ZIP non cancella mai una chat con dati da archivio |
| Merge di chat da ChatList | (2026-12-09) P7: ragionata, NON DA FARE per ora. Non iniziare senza una nuova decisione del proprietario. Note di progetto nella sezione "Follow-up" |
| Spazio durante l'import | (2026-12-09) Il picco di spazio all'import (oggi circa 2x la dimensione dell'archivio) va ridotto. Strada scelta come obiettivo: streaming dal PC (P8) e, prima, cancellazione guidata delle sorgenti gia' importate. Da eseguire dopo il test reale F8 |
| Feature solo-Root | Restano nascoste in Lite anche dopo il restore (v1). Riattivarle per capability e' fuori scope |
| Cache | Non esportate (CacheManager, indici parole, indice media): si rigenerano |
| Preferenze esportate | `badge_unlocks` (`BadgeUnlockStore`) e `override_map_v1` (`SenderColorOverrideStore`). Le rinomine chat sono gia' nel DB |
| Telemetria | Nessun evento nuovo in v1 |

---

## 2. Fatti verificati / trappole

Verificati leggendo il codice attuale. Non ri-verificarli, sono gia' certi.

### Sorgente Root

T1. Root copia in `filesDir`: `msgstore.db` (piu' `-wal`/`-shm`), `wa.db`, `avatars/` (incluso `me.jpg`). Vedi `FileExtractor.extractLiveDb` e `extractAvatarDir` (`data/root/FileExtractor.kt`). `tryRestoreSession` (`WhatsAppRepository`) riapre `filesDir/msgstore.db` senza root. Quindi il DB e' gia' locale: la parte "DB" dell'export e' economica.

T2. I media Root NON sono copiati. `RootFileFetcher` (`ui/component/RootFileFetcher.kt`) li copia uno per uno in `cacheDir` con `su cp` (file `media_*.tmp`, cap LRU 250 MB). Percorso sorgente: base WhatsApp (candidati in `AnalyticsRepository.WHATSAPP_BASE_CANDIDATES`, es. `/sdcard/Android/media/com.whatsapp/WhatsApp`) + `message_media.file_path` relativo (es. `Media/WhatsApp Images/IMG-...jpg`). Il file puo' stare anche nella variante `Sent/`: usa la funzione `buildMediaCandidatePaths(statPath, base)` in fondo a `AnalyticsRepository.kt` (ritorna `direct` e `sent`).

T3. `SuFileInputStream` NON e' usabile per i path WhatsApp perche' contengono spazi (commento in `RootFileFetcher`). Il commento in `FileExtractor` stima ~41 ms per ogni `cp`/apertura root: 100.000 file sono circa 70 minuti di soli processi. Per questo esiste lo spike F0.

T4. `build.gradle.kts` ha `libsu:core` e `libsu:io` 5.3.0. Non c'e' `libsu:nio`. Non ci sono Tink ne' zip4j.

### Schema Lite (destinazione)

T5. `LiteDatabase.createSchema` (`data/lite/LiteDatabase.kt`) e' PRIVATO e crea nel file `filesDir/lite_msgstore.db`. Tabelle: `jid`, `chat`, `message`, `message_media`, `lite_chat_metadata`, `jid_map`, `addon_message_media`, `call_log`, `call_log_participant_v3`, `message_system`, `message_system_chat_participant`, `message_system_value_change`. `lite_wa.db` ha solo `wa_contacts(_id, jid UNIQUE, display_name, given_name, number)`.

T6. Le tabelle che i DAO leggono sono solo: `jid`, `message`, `chat`, `jid_map`, `message_media`, `wa_contacts`, `addon_message_media`, `message_system`, `call_log`, `message_thumbnail` (solo Root, per `DbThumbnailFetcher`), `message_system_value_change`, `message_system_chat_participant`, `lite_chat_metadata` (con fallback Root). Lo schema Lite le ha quasi tutte: manca solo `message_thumbnail`.

T7. Quirk di `LiteDbWriter.writeChat` (`data/lite/LiteDbWriter.kt`): `jid.raw_string` e' il NOME del mittente (non un JID); per le chat 1-a-1 anche il JID della chat e' il nome chat; `message.key_id` contiene il nome del mittente; `sender_jid_row_id` e' sempre valorizzato anche nei 1-a-1 (Root invece usa 0); `chat.subject` e' sempre valorizzato; `chat.import_key` e' UNIQUE (indice `idx_chat_import_key`); un re-import con lo stesso `import_key` CANCELLA e riscrive i messaggi della chat.

T8. Differenze di schema Root -> Lite da gestire nella conversione (colonne reali in `docs/DBs Structures/DB_Messages.md`):
- Root `jid.raw_string` e' nullable e puo' avere duplicati; Lite lo vuole `NOT NULL UNIQUE`. Root `jid.user` e `jid.server` sono NOT NULL.
- Root `message.key_id` e' NOT NULL; Lite e' nullable.
- Root `message_system` ha solo `(message_row_id, action_type)`; il Lite ha anche `is_me_joined`.
- Root `jid_map` ha PK `lid_row_id` e `sort_id`; il Lite ha `_id AUTOINCREMENT`.
- Root `wa_contacts` ha molte piu' colonne e `jid` non e' UNIQUE.
- Il Lite NON ha `message_media.media_duration`. `MessageDao.getMediaFiles` controlla la colonna con `hasColumn` UNA volta per processo (cache): se la colonna esiste, usa la durata.

T9. `ChatDao` calcola il nome chat come `COALESCE(c.subject, j.raw_string)`. Nei 1-a-1 Root `subject` e' NULL e il nome si risolve dopo con `resolveContactNames` su `wa_contacts` (`ContactDao`). Quindi nella conversione NON impostare `subject` per i 1-a-1: copia `subject` com'e'.

### Media in Lite e cancellazioni

T10. Percorsi media nel DB Lite: immagini/documenti come `zip://lite_chat_X/source.zip|<entry>` (letti da `ZipFileFetcher`, base `filesDir/lite_media`); video/audio come percorso relativo fisico `lite_chat_X/<file>` (servono seek reali). `AnalyticsRepository.getMediaFiles` in Lite scarta le righe il cui file/zip non esiste: un volume media mancante nasconde solo i suoi media, senza errori.

T11. `LiteDbWriter.getChatMediaFolders` raccoglie le cartelle con prefisso `lite_chat_` e `cleanupMediaFolders` le cancella ricorsivamente a ogni `deleteChat` e re-import. Le cartelle dell'archivio DEVONO chiamarsi `lite_archive_<archiveId>` (mai `lite_chat_`), cosi' una cancellazione di chat non puo' distruggere volumi condivisi tra piu' chat.

T12. `MainViewModel.fullReset(clearLite = true)` e `AnalyticsRepository.fullResetLiteMode` (richiamata anche da `ChatListViewModel` quando si cancella l'ultima chat Lite) cancellano `lite_msgstore.db`, `lite_wa.db` e `lite_media/` ricorsivamente: distruggono anche l'archivio importato. `fullReset(clearRoot = true)` cancella `filesDir/avatars`, che e' condivisa tra Root e Lite. Servono dialoghi di avviso (F3).

T13. `FileProvider` (`res/xml/file_paths.xml`) espone solo `files/lite_media/`. I video/audio da riprodurre devono quindi stare sotto `lite_media/`.

### ZIP, servizi, test

T14. `java.util.zip.ZipOutputStream` con metodo `STORED` richiede `size`, `compressedSize` e `crc` PRIMA di `putNextEntry` (altrimenti `ZipException`). NON usare `STORED`. Usare `DEFLATED` con `setLevel(Deflater.NO_COMPRESSION)`: nessun costo CPU, nessuna pre-lettura per il CRC, lettura sequenziale con `ZipInputStream` ok. Limiti ZIP classico: massimo 65535 entry e 4 GiB totali: un volume si chiude a dimensione target OPPURE a 50000 entry. Nomi entry sempre UTF-8 (`ZipOutputStream(out, Charsets.UTF_8)`).

T15. I servizi foreground esistenti (`SetupService`, `LiteImportService`, `LexicalAnalysisService`) sono dichiarati con `foregroundServiceType="dataSync"` e permessi `FOREGROUND_SERVICE_DATA_SYNC` e `POST_NOTIFICATIONS` sono gia' nel manifest. `LiteImportService` usa il canale `SetupService.CHANNEL_ID` e notification id 1002: i nuovi servizi usano id diversi (1003 export, 1004 import) e vanno dichiarati nel manifest. Da Android 15 il tipo `dataSync` ha un timeout cumulativo (circa 6 ore ogni 24; conferma i valori esatti nella documentazione Android prima di implementare): il servizio deve gestire `onTimeout`, salvare lo stato e fermarsi in modo pulito; l'export deve essere riprendibile.

T16. `AndroidManifest`: `allowBackup="false"`. Se l'utente disinstalla l'app perde tutto: l'archivio e' l'unica protezione.

T17. `ownerName` NON e' persistito globalmente: si sceglie a ogni import ZIP (picker "Chi sei tu?") e finisce solo in `message.from_me`. Il merge (F6) deve richiederlo di nuovo.

T18. In Lite i timestamp del `.txt` hanno risoluzione al minuto; nel DB Root sono in millisecondi UTC. Il dedup del merge deve lavorare al minuto.

T19. Gli sticker Root (`message_type = 20`) sono esclusi dalle query media Root perche' mancano di `mime_type`; in Lite le query li includono (`includeStickers = isLiteMode`). Dopo il restore in Lite gli sticker Root verrebbero contati come media: nella conversione imposta `mime_type = 'image/webp'` se NULL per `message_type = 20`, e nel packing includi anche i file sticker. Differenze nel conteggio media rispetto a Root sono attese e documentate nel test di parita' (F2).

T20. (verificato 2026-12-08) Import ZIP, `LiteModeManager.resolveChatDescriptor` e `LiteDbWriter.writeChat`: il JID della chat e' `<nome chat>@s.whatsapp.net` (o `@g.us`), non un JID reale; `import_key = <dm|group>:<slug del nome>:<impronta dei primi timestamp>`. Le chat che arrivano da un archivio hanno JID reali e chiavi di altro formato (`rootjid:...` per la sorgente Root). Un ZIP non coincide quindi mai con una chat da archivio, e oggi nasce una chat omonima con suffisso "(2)" (`disambiguateDisplayName`).

T21. `LiteDbWriter.insertOrUpdateChat`: con la stessa `import_key` (o chat legacy senza chiave e stesso JID) cancella messaggi e righe media della chat e li riscrive. Va bene per i ZIP; sarebbe distruttivo se una chat con dati da archivio ottenesse la stessa chiave (per esempio tramite alias). Serve una guardia (P6b).

T22. `LiteDbWriter.deleteChat` cancella solo `message_media`, `message` e `chat`, piu' le cartelle `lite_chat_*`. Restano: `addon_message_media`, `message_system*`, `call_log*`, `lite_call_metadata`, `lite_chat_metadata`, `jid`/`jid_map`, `wa_contacts`, avatar, colori mittente e i media in `lite_archive_*`. `ArchiveCoreFilter` conosce gia' l'elenco delle tabelle per chat.

T23. I volumi media dell'archivio contengono i media di piu' chat dentro lo stesso ZIP (`zip://lite_archive_<id>/media/N.zip|<voce>`). Una cartella `lite_archive_<id>` e' referenziata finche' una sola voce lo e': senza compattazione per voce, cancellare una chat non libera i suoi byte (P5 libera solo cartelle intere non piu' referenziate, e solo durante un import).

T24. (verificato 2026-12-08) Il dedup per id dell'Unisci vale solo per messaggi con `root_id_reliable = 1` (archivi Root importati dal percorso additivo). `ArchiveChatMatcher` conta fino a 5 messaggi con `(key_id, from_me, timestamp)` solo su quelli. Per chat da ZIP, archivi con sorgente Lite e import precedenti alla F8 non c'e' dedup per id e non c'e' un blocco: i messaggi sovrapposti verrebbero aggiunti due volte.

T25. (verificato 2026-12-08; risolto da P8 il 2026-12-09) Spazio e trasferimento all'import: `ArchiveStorageGuard.requireSpace` controlla lo spazio per volume piu' una riserva. Con SAF, le sorgenti restano sul telefono finche' l'utente non le elimina, quindi il picco pratico e' circa 2x. P8 aggiunge l'import diretto dal ricevitore PC: il telefono riceve ogni volume in streaming e non salva il `.chatstat` locale. `ArchiveVolumeSource` distingue SAF e PC nei tre punti di lettura: `ArchiveImporter`, `ArchiveCoreInstaller`, `ArchiveMediaInstaller`.

---

## 3. F0 - Spike su device (verifiche per il rilascio F4)

F0 raccoglie quattro verifiche tecniche. Per F4, completare S1 e l'integrazione S4 prima del rilascio. S2 riguarda SAF e cloud: resta sospesa e non blocca l'export PC. S3 serve solo prima della cifratura F5. S1 richiede un device rootato; S4 richiede il device e un PC. Registrare gli esiti nella tabella.

| ID | Domanda | Come misurare | Esito |
|---|---|---|---|
| S1 | Come leggere 100.000 file WhatsApp via root senza 1 processo per file? | Confronta: (a) `cp` per file (baseline); (b) `libsu:nio` con `RootService` e stream diretto; (c) un solo `su` con `tar -c -T lista` in pipe verso l'app. Misura file/secondo su 5000 file reali | COMPLETATO: due giri da 5000; stima lineare per 100000, senza run diretto da 100000 |
| S2 | I provider SAF di OneDrive, MEGA e Google Drive supportano scrittura e lettura affidabili? | Sul device target, controlla `CREATE_DOCUMENT`, `OPEN_DOCUMENT_TREE` e `OPEN_DOCUMENT`. Per ogni provider disponibile, scrivi e rileggi volumi da 500 MB e 2 GB. Registra app/versione, tempo, errori, ripresa e spazio occupato sul telefono. Ripeti su locale e SD | IN SOSPESO: SAF e cloud esclusi dalla fase PC |
| S3 | Libreria per lo streaming cifrato e firma esatta | Verifica che `com.google.crypto.tink:tink-android` (classe `AesGcmHkdfStreaming`, pacchetto `subtle`) sia disponibile e leggi la firma del costruttore nella versione scelta. Alternativa: JCA puro con costruzione STREAM a chunk | COMPLETATO: scelto JCA puro STREAM AES-256-GCM (segmenti 1 MiB, PBKDF2WithHmacSHA256, zero nuove dipendenze) |
| S4 | Si puo' esportare direttamente su PC Windows e macOS senza salvare i volumi sul telefono? | Verifica un ricevitore desktop cross-platform collegato via USB/ADB. Prova `adb reverse`, trasferimento di volumi da 500 MB e 2 GB, spazio libero sul PC, disconnessione, ripresa e spazio temporaneo usato sul telefono. Ripeti su Windows e macOS | PARZIALE: prova sintetica su macOS; test Windows PENDING per decisione del proprietario |

**Esito parziale S1 storico (2026-12-05, Redmi Note 9 Pro Android 12):** benchmark locale su 5.000 file non vuoti sotto 20 MiB, per 716,071,559 byte totali. Il file piu' grande misura 15,465,978 byte. Nomi e contenuti sono rimasti sul dispositivo.

La prova ha eseguito tre metodi sullo stesso campione. I tempi includono una sola sessione ADB e misurano il lavoro sul telefono.

- `cp` per file verso un solo file temporaneo: 3m 6.227s. Il file temporaneo e' stato sovrascritto e rimosso.
- `cat` per file verso `/dev/null`: 3m 4.497s. Questo e' un proxy di stream diretto, non `RootService`.
- `tar -c -T` in una sola invocazione verso `/dev/null`: 1.198s con i dati gia' letti in precedenza.

La misura `tar` usa page cache calda e non e' confrontabile come throughput a freddo. Il test non misura `RootFileFetcher`, il dispatch di `Shell.cmd` dall'app o `libsu:nio`; all'epoca il progetto non includeva `libsu:nio`. S1 restava parziale.

`DeviceRootReadBenchmarkTest` (T5 di `docs/Archive Export/archive_export_device_tests.md`) era stato eseguito sul Redmi in due giri da 5000 file, 1515,0 MB per giro. `cp` aveva impiegato 173,0-176,1 s; `tar` 27,4-33,3 s. Entrambi avevano letto 5000 file in ogni prova. La prova `RootService` era ancora aperta.

**Esito S1 completato (2026-12-06, Redmi Note 9 Pro Android 12):** T5 ha confrontato `cp` per file, `RootService` + `libsu:nio` e `tar` sullo stesso campione di 5000 file non vuoti sotto 20 MiB. Entrambi i giri hanno letto 1561,4 MB; `available=40575`. Tutte le sei misure per giro hanno letto 5000 file e prodotto gli stessi byte. Esiti: `OK (1 test)`, `Time: 605,772 s` e `Time: 577,303 s`. Il bind RootService ha impiegato 2,3 s in entrambi i giri. Nomi e contenuti non sono stati stampati o salvati nel report.

| Metodo | Cache | Secondi, giro 1 | Secondi, giro 2 | File/s, giro 1 / 2 | MB/s, giro 1 / 2 | Minuti/100000, giro 1 / 2 |
|---|---|---:|---:|---:|---:|---:|
| `cp` per file | fredda | 223,5 | 217,0 | 22,4 / 23,0 | 7,0 / 7,2 | 74,5 / 72,3 |
| `cp` per file | calda | 226,4 | 212,9 | 22,1 / 23,5 | 6,9 / 7,3 | 75,5 / 71,0 |
| `RootService NIO` | fredda | 38,4 | 36,0 | 130,3 / 138,8 | 40,7 / 43,3 | 12,8 / 12,0 |
| `RootService NIO` | calda | 39,2 | 35,3 | 127,6 / 141,5 | 39,9 / 44,2 | 13,1 / 11,8 |
| `tar` unico | fredda | 34,2 | 32,8 | 146,0 / 152,6 | 45,6 / 47,6 | 11,4 / 10,9 |
| `tar` unico | calda | 33,1 | 31,7 | 151,1 / 157,9 | 47,2 / 49,3 | 11,0 / 10,6 |

`tar` e' risultato piu' veloce di `RootService NIO` di 3,2-6,1 s per 5000 file. `RootService NIO` e' circa 5,8-6,0 volte piu' veloce di `cp` per file. I valori per 100000 file sono proiezioni lineari dai file/s, non misure dirette. Le dipendenze `libsu:service` e `libsu:nio` e il servizio di benchmark restano nella build Debug; Release non li include.

**Esito misure F4 (2026-12-06, Redmi Note 9 Pro, Android 12):**

- Planning vecchio: un processo per file costa 36,6 ms per `stat` e 37,7 ms per `printf`, misurati su 55 processi nel campione di 500 file con 445 file assenti. Stima ~43 minuti su 34.823 file: stima, non misurata per intero.
- Planning nuovo (`find | xargs stat`, una sola passata): 16.260 ms totali. Elenco chat: 1.711 ms; query DB: 8.890 ms; inventario: 4.324 ms; resolve: 445 ms; build: 882 ms. Piano: 34.823 voci, 14 volumi, 14.158.555.927 byte, 5.504 media mancanti.
- C1: righe media 45.028 = vuote 952 + non sicure 6 + assenti 4.546 + presenti 39.524. File distinti: 34.823. Righe condivise: 5.991.
- C2: volume 1 59,192 s, 17,957 MB/s, 3.797 file. Volume 14 9,915 s, 26,998 MB/s, 266 file.
- D1: volume 14 283.117.193 byte, 267 voci, ZIP valido senza errori, sha256 uguale su telefono, ricevitore e Mac, reinvio duplicate `true`. Il volume 14 e' passato da 266 voci (C2) a 267 (D1) e da 267.686.367 a 283.117.193 byte: il piano si ricalcola a ogni test e sul telefono sono arrivati nuovi media (probabile, non verificato).
- D2: una sola altra base, 40.725 file nell'inventario, nessuna delle 4.546 righe sicure assenti ritrovata.
- D3: buffer 256 KiB, volume 1 57,701 s / 18,421 MB/s, volume 14 9,679 s / 29,251 MB/s. Miglioramento volume 1 inferiore al 10%, quindi il buffer e' stato ripristinato.
- T7: export dalla UI completato e archivio verificato con `RISULTATO: OK`; 191 controlli superati. Cartella: 15 file, 1 volume core, 14 volumi media, 0 file `.part`; dimensione file 14.295.916.851 byte, occupazione `du -sk` 13.966.184 KiB. Il verificatore riporta sorgente `root`, app 2.0.0 (42), 197 messaggi senza chat saltati, 5.504 media mancanti o non leggibili, 34.827 voci media, 14.174.720.708 byte non compressi, righe media: 952 vuote, 4.552 originali non impacchettate, 33.084 in ZIP e 6.445 file fisici. Tempi: preparazione piano media circa 20 s; export/media circa 10:58:30-11:13:30 (~15 min); invio core iniziato circa 11:14:20 e durato pochi secondi. Ripresa: DA COMPILARE dal proprietario.
- Packing, hash, reinvio ed export completo dalla UI sono stati misurati. Windows resta PENDING.
- R7 (2026-12-07):
  - Samsung (`SM_A366B`): import completo archivio T7 (15 file, 14.295.916.851 byte) via SAF riuscito; Dashboard, Media Gallery e ricerche verificati OK.
  - Redmi (`Redmi_Note_9_Pro`): verificato dialogo riepilogo R3; interruzione per scollegamento USB durante invio media (ricevitore ha eliminato il `.part` con `ERROR connection closed before all data received`); ripresa dopo ricollegamento USB completata con 2 volumi media (`524.631.060` e `59.200.996` byte) e core (`112.424.962` byte), tutti `duplicate=false`; preparazione core R1 misurata `core_preparation_ms=50799` (~50,8 s); `verify_archive.py` su 3 volumi: 47 controlli superati, `RISULTATO: OK`.

**Esito parziale S2 (2026-12-04/05, Redmi Note 9 Pro Android 12):** il picker `CREATE_DOCUMENT` mostra Download, memoria interna e Scheda SD, ma non MEGA. Anche `OPEN_DOCUMENT_TREE` non ha mostrato MEGA. MEGA 16.16 e' installato e l'utente ha confermato il login. `dumpsys package` mostra `CloudDriveDocumentProvider` registrato con authority `mega.privacy.android.app.cloud.documents` e azione `android.content.action.DOCUMENTS_PROVIDER`, ma questo non lo rende selezionabile nei picker. OneDrive e Google Drive non sono installati. La misura piu' recente indica 5,172,140 KiB disponibili su `/data`. I picker sono stati annullati prima di creare file: nessun upload e' avvenuto. `OPEN_DOCUMENT`, lettura e volumi da 500 MiB/2 GiB non sono stati provati. S2 resta incompleto.

**Esito parziale S4 (2026-12-05, Redmi Note 9 Pro Android 12 e macOS):** un ricevitore HTTP temporaneo ha ascoltato su loopback. `adb reverse` ha creato il tunnel USB. Il telefono ha inviato payload sintetici da 500 MiB (`524288000` byte) e 2 GiB (`2147483648` byte), generati da `/dev/zero`. Il Mac ha scritto entrambi i file temporanei. Dimensioni e hash SHA-256 ricevuti corrispondono ai valori attesi. L'invio e' avvenuto in streaming, senza creare file sul telefono. Dopo il test, `df -k /data /storage/emulated/0` riportava 5,078,592 KiB disponibili. Ricevitore, file temporanei e regola `adb reverse` sono stati rimossi.

Il test copre solo un prototipo di trasporto. Non verifica l'integrazione nell'app, disconnessione, ripresa o gestione del disco PC quasi pieno. Le prove Windows restano PENDING per decisione del proprietario. S4 resta parziale.

**Vincolo S4:** MTP permette al PC di accedere ai file condivisi del telefono, ma non fornisce all'app Android uno stream verso una cartella del PC. MTP richiede quindi staging sul telefono.

La proposta S4 usa un ricevitore desktop che scrive nella cartella scelta sul PC. Il ricevitore resta in ascolto su loopback; `adb reverse` crea il tunnel USB verso l'app. L'utente deve attivare USB debugging e autorizzare il PC. L'app invia un volume alla volta, senza salvarlo interamente sul telefono. Il ricevitore scrive un file temporaneo, verifica il trasferimento, lo rinomina e conferma la ricezione. Identificare ogni volume con `archiveId`, indice e hash: se l'app si interrompe dopo la rinomina ma prima della conferma locale, il ricevitore deve riconoscere il reinvio identico senza duplicare o sovrascrivere dati diversi. Una disconnessione elimina il file incompleto e consente di ripetere il volume. Usare un token monouso per sessione; non salvarlo nel job. Il file `.chatstat` mantiene la cifratura opzionale prevista dal formato.

**Perimetro attivo:** usare solo l'export diretto su PC via USB/ADB. SAF, cloud, staging locale/SD e condivisione Android restano sospesi. Non usare staging come fallback se la connessione PC non e' disponibile.

---

## 4. Specifica del formato archivio

### 4.1 Layout dei file

Per un export con `archiveId` (UUID) il ricevitore PC genera nomi univoci e coerenti con i metadati del trasferimento:

- `chatstat-<archiveId>-core.chatstat` (1 file)
- `chatstat-<archiveId>-media-001.chatstat`, `...-media-002.chatstat`, ... (N file)

Il manifest usa gli stessi nomi. L'import raggruppa i volumi dall'header binario, non dal nome del file.

Ogni file e' una sequenza di byte: HEADER in chiaro, poi PAYLOAD. Il payload e' uno ZIP (non cifrato) oppure lo stesso ZIP cifrato a streaming. I tool standard possono lamentare "dati prima dell'archivio": e' atteso.

### 4.2 Header (in chiaro, big endian)

| Offset | Campo | Dimensione |
|---|---|---|
| 0 | magic ASCII `CHATSTAT` | 8 byte |
| 8 | `formatVersion` (v1 = 1, v2 = 2 dalla F8) | 2 byte |
| 10 | `flags`: bit0 = cifrato | 2 byte |
| 12 | `role`: 0 = core, 1 = media | 1 byte |
| 13 | `volumeIndex` (core = 0, media da 1) | 4 byte |
| 17 | `archiveId` (UUID, 2 x long) | 16 byte |
| 33 | solo se cifrato: `kdfId` (1 = PBKDF2-HMAC-SHA256) | 1 byte |
| 34 | solo se cifrato: `iterations` | 4 byte |
| 38 | solo se cifrato: `salt` | 16 byte |
| fine header | payload | resto del file |

`PBKDF2` con almeno 600000 iterazioni (SHA-256), chiave da 32 byte. Header troppo corto o magic errato: errore "file non valido". `formatVersion` maggiore del supportato: errore "archivio creato da una versione piu' recente di ChatStat".

### 4.2.1 Compatibilita' tra versioni (decisa il 2026-12-09)

Il primo collaudo reale e' stato bloccato perche' il ricevitore PC rifiutava i volumi v2 (controllava `formatVersion == 1`) e gli script `verify_*` facevano lo stesso. Da qui in poi i contratti sono tre, separati, e ognuno ha la sua regola.

1. **File `.chatstat` (`formatVersion`).** Ogni app legge tutte le versioni da `MIN_SUPPORTED_FORMAT_VERSION` a `CURRENT_FORMAT_VERSION`: un backup vecchio resta sempre importabile. Una versione piu' nuova viene rifiutata con "archivio creato da una versione piu' recente di ChatStat": e' voluto, leggere male un backup e' peggio che rifiutarlo. `MIN_SUPPORTED_FORMAT_VERSION` non si alza senza una decisione esplicita. `CURRENT_FORMAT_VERSION` si alza solo per un cambiamento che un'app vecchia leggerebbe in modo sbagliato o pericoloso (come lo scope parziale della v2). Un campo nuovo e opzionale del manifest non richiede il bump: il manifest ignora i campi sconosciuti (`ignoreUnknownKeys`).
2. **Trasferimento app/PC (`PROTOCOL_VERSION`).** L'app rifiuta un ricevitore con protocollo diverso e lo dice. P8 usa protocollo 2: mantiene `POST /api/v1/volumes` e aggiunge l'elenco `GET /api/v1/volumes` e il download `GET /api/v1/volumes/{archiveId}/{role}/{index}` con `Range`. Il ricevitore non controlla la versione del formato: accetta qualsiasi `formatVersion >= 1` e verifica solo il prefisso di 33 byte (firma, versione, flags, ruolo, indice, `archiveId`) e lo SHA-256. Quel prefisso e' congelato per tutte le versioni (lo blocca `ArchiveHeaderTest.clearHeaderPrefixLayoutIsFrozenForThePcReceiver`); se dovesse cambiare serve un nuovo `PROTOCOL_VERSION`. Lo stesso vale per i flags: un flag nuovo, oltre a "cifrato", richiede un ricevitore aggiornato e quindi un nuovo `PROTOCOL_VERSION`.
3. **Database dentro il core (`liteSchemaVersion`).** Il manifest dichiara lo schema del Lite; l'installer rifiuta uno schema piu' nuovo del supportato. Un cambio di schema del Lite richiede la migrazione nell'installer/merger e un test con l'archivio della versione precedente.

Gli script in `tools/archive/` accettano tutte le versioni leggibili dall'app e, per la v2, controllano anche `scope` e `importKeys`.

Checklist quando si cambia il formato: header o manifest e relativi test; un archivio della versione precedente tra i test (deve restare importabile); ricevitore PC e `PROTOCOL_VERSION` solo se cambia il prefisso o il protocollo HTTP; `verify_archive.py` e `verify_core.py`; questa sezione.

### 4.3 Contenuto dello ZIP del volume `core`

- `manifest.json` (vedi 4.4)
- `lite_msgstore.db`
- `lite_wa.db`
- `avatars/<file>` (copia di `filesDir/avatars`)
- `prefs/badge_unlocks.json`, `prefs/sender_colors.json`

### 4.4 `manifest.json`

```json
{
  "formatVersion": 1,
  "archiveId": "uuid",
  "createdAtMs": 0,
  "appVersionName": "2.0.0",
  "appVersionCode": 42,
  "source": "root",
  "liteSchemaVersion": 1,
  "counts": { "chats": 0, "messages": 0, "mediaFiles": 0 },
  "volumes": [
    { "role": "core", "index": 0, "fileName": "...", "bytes": 0 },
    { "role": "media", "index": 1, "fileName": "...", "bytes": 0, "entries": 0 }
  ],
  "warnings": []
}
```

Serializzazione con `kotlinx-serialization-json` (gia' nel progetto). `source` e' `root` oppure `lite`. `warnings` e' una lista di stringhe tecniche (es. "chat duplicate dopo remap jid: 2").

### 4.5 Contenuto dello ZIP di un volume `media`

Solo file media. Nome entry = percorso relativo WhatsApp (es. `Media/WhatsApp Images/IMG-20240101-WA0001.jpg`). Data di modifica dell'entry = `lastModified` del file originale. Metodo `DEFLATED` livello 0 (trappola T14).

### 4.6 Layout locale dopo l'import

```
filesDir/lite_msgstore.db , lite_wa.db
filesDir/avatars/...
filesDir/lite_media/lite_archive_<archiveId>/media/<volumeIndex>.zip   (entry non video/audio)
filesDir/lite_media/lite_archive_<archiveId>/files/<entry>             (video/audio fisici)
```

Regola di classificazione (la stessa di Lite): estensione video `mp4`, `3gp`, `mov`, `m4v` oppure audio `opus`, `aac`, `mp3`, `m4a`, `wav` (case-insensitive) => FISICO; tutto il resto => dentro lo ZIP locale.

Valori di `message_media.file_path` nel DB dell'archivio:

- zip: `zip://lite_archive_<archiveId>/media/<volumeIndex>.zip|<entry>`
- fisico: `lite_archive_<archiveId>/files/<entry>`

Una sola funzione pura `ArchivePaths.localPathFor(archiveId, volumeIndex, entry)` produce questi valori ed e' usata sia dall'export (per riscrivere il DB) sia dall'import: i due lati non possono divergere.
Ogni altro `file_path` non vuoto (media fuori selezione, mancanti o non impacchettati) viene azzerato a `''` da `rewriteMediaPaths`: un path WhatsApp originale non esiste sul telefono di destinazione e produrrebbe placeholder. Il controllo usa `ArchivePaths.localPathPrefixes(archiveId)`. Le statistiche restano invariate (la riga `message_media` resta).
Per i path `zip://`, `ArchivePaths` codifica `%` e `+` nell'entry: `ZipFileFetcher` applica `URLDecoder` all'intero URI. Rifiuta entry assolute, segmenti `.`/`..`, backslash e `|` (delimitatore tra ZIP ed entry).

---

## 5. Fasi di sviluppo

Dipendenze: F1 -> F2 -> F3. F4 richiede F1 e F0. F5 richiede F1 (si innesta sui flussi di F2/F3/F4). F6 richiede F3. F7 richiede F4.

### F1 - Fondamenta pure (manifest, header, pianificatore volumi, percorsi)

**Obiettivo:** tutta la logica senza Android, testata con JUnit.

**File (nuovo package `it.luigiscialpi.chatstat.data.archive`):**
- `ArchiveManifest.kt`: data class `@Serializable` come in 4.4 + `ArchiveVolumeInfo`.
- `ArchiveHeader.kt`: lettura/scrittura dell'header 4.2 da `InputStream`/`OutputStream`. Errori tipizzati: `InvalidArchiveFile`, `UnsupportedArchiveVersion`.
- `ArchivePaths.kt`: `localPathFor(...)` e `isPhysicalMedia(entryName)` (regola 4.6), solo stringhe.
- `VolumePlanner.kt`: dato un elenco ordinato di `PlannedFile(entryName, sizeBytes)`, `maxBytes` e `maxEntries` (50000), restituisce la lista di volumi (liste di indici). Un file piu' grande di `maxBytes` ha un volume tutto suo (non si spezza mai un file).
- `ArchiveStreams.kt`: interfaccia `ArchiveStreamFactory` con `wrapOutput(OutputStream, header, passphrase: CharArray?)` e `wrapInput(InputStream, header, passphrase)`. Il chiamante crea l'header cifrato (salt e parametri KDF) prima di aprire il payload. In F1 esiste solo l'implementazione "senza cifratura" (identita'), che rifiuta header cifrati o passphrase. F5 aggiunge quella cifrata.

**Test (`app/src/test/.../data/archive/`):**
- Header: round-trip chiaro e cifrato; magic errato; versione futura; header troncato.
- Manifest: round-trip JSON; campi sconosciuti ignorati (`ignoreUnknownKeys = true`).
- `VolumePlanner`: taglio per byte, taglio per entry, file gigante da solo, lista vuota, ordine mantenuto, nessun file perso o duplicato (somma delle liste = input).
- `ArchivePaths`: video/audio fisici, resto zip, estensioni maiuscole, entry con spazi.

**Accettazione:** gate (sezione 0) verdi; i test sopra passano.

### F2 - Core: schema Lite condiviso, conversione Root -> Lite, export Lite -> archivio

**Obiettivo:** produrre il volume `core` da qualunque sorgente (Root o Lite), senza toccare i DB vivi dell'app.

**Stato:** F2.1-F2.4 implementati e F2 chiusa. `ktlintCheck`, compilazione Debug/Release, test JVM e test Android del core passati. `LiteZipImportRegressionTest` e' passato sul baseline pre-refactor `df9ca9de` e sul codice corrente `d0bd36f8` (`OK (1 test)` per build), con le stesse righe SQLite attese. Il core reale supera `PRAGMA quick_check` (`ok`): 675 chat e 1.152.634 messaggi, conteggi uguali al manifest. T2 ha confrontato metriche Root/Lite; la prova manuale su Samsung senza root ha confermato la parita' della Dashboard su "Sempre", del dettaglio chat e della ricerca parole.

**Task F2.1 - Estrazione dello schema Lite (refactor puro).**
In `data/lite/` crea `LiteSchema.kt` (object `internal`) con `fun create(db: SQLiteDatabase)` (corpo identico a `LiteDatabase.createSchema`, incluso `ensureColumnExists`) e `fun createIndexes(db: SQLiteDatabase)` (gli indici di `LiteDatabase.ensureIndexes`). `LiteDatabase` li richiama. Zero cambi di comportamento: stessi DDL, stesso ordine.

**Implementato:** `LiteDatabase` delega schema e indici a `LiteSchema`; `LiteDatabaseIndexTest` e' passato su emulatore.

**Task F2.2 - Costruzione del DB archivio dal Root (`RootToLiteConverter`).**
File: `data/archive/RootToLiteConverter.kt`. Lavora in `cacheDir/archive_build_<archiveId>/` (mai su `filesDir/lite_*`).

**Nota implementativa:** `convert(...)` riceve i due file sorgente e la cartella di output dal chiamante. Il converter non crea la cartella con `archiveId` e non ri-estrae il DB WhatsApp; apre il file Root sorgente, esegue il checkpoint WAL e produce `ArchiveCoreSnapshot`. Se il DB contatti e' assente, crea comunque un `lite_wa.db` vuoto.

Passi:
1. Crea `out/lite_msgstore.db` con `LiteSchema.create`. Crea `out/lite_wa.db` con la stessa tabella `wa_contacts` di `LiteDatabase.getWaDb`.
2. Assicura che la sorgente sia consistente. Se l'utente ha scelto "ri-estrai ora", chiama `FileExtractor.extractLiveDb()` e riapri il DB con `WhatsAppDatabase.open(...)` (stesso flusso di `SetupService`). La sorgente e' la copia `filesDir/msgstore.db`, la stessa che l'app usa gia'. Esegui su di essa `PRAGMA wal_checkpoint(TRUNCATE)` tramite la connessione gia' aperta (`WhatsAppDatabase.getMsgDb()`), cosi' il file principale contiene tutto il WAL.
3. Apri il DB di output e fai `ATTACH DATABASE '<filesDir>/msgstore.db' AS src` (fuori da una transazione: `ATTACH` dentro una transazione fallisce).
4. Esegui lo script SQL sotto, in UNA transazione per blocco, nell'ordine dato. Le tabelle sorgente possono mancare o avere colonne diverse tra versioni di WhatsApp: per le tabelle "generiche" (punto 4g) copia solo l'INTERSEZIONE tra le colonne del Lite e quelle della sorgente (`PRAGMA table_info`), e salta la tabella se la sorgente non esiste (`sqlite_master`).

```sql
-- 4a. chiave JID normalizzata e rimappatura duplicati [IMPLEMENTATO IN RootToLiteConverter]
CREATE TEMP TABLE jid_key AS
  SELECT _id AS old_id, COALESCE(raw_string, "user" || '@' || server) AS k FROM src.jid;
CREATE INDEX temp.idx_jid_key_k ON jid_key(k);
CREATE TEMP TABLE jid_remap AS
  SELECT a.old_id AS old_id, (SELECT MIN(b.old_id) FROM jid_key b WHERE b.k = a.k) AS new_id
  FROM jid_key a;
CREATE INDEX temp.idx_jid_remap_old ON jid_remap(old_id);

-- 4b. jid (si copiano solo i rappresentanti: old_id = new_id)
INSERT INTO main.jid (_id, raw_string, server, "user")
  SELECT j._id, k.k, j.server, j."user"
  FROM src.jid j
  JOIN jid_remap r ON r.old_id = j._id AND r.new_id = j._id
  JOIN jid_key k ON k.old_id = j._id;

-- 4c. chat (import_key stabile per il futuro merge; subject copiato com'e', vedi T9)
INSERT OR IGNORE INTO main.chat
  (_id, jid_row_id, import_key, hidden, subject, sort_timestamp,
   display_message_row_id, last_message_row_id, unseen_message_count, group_type)
  SELECT c._id, r.new_id, 'rootjid:' || mj.raw_string, COALESCE(c.hidden, 0), c.subject,
         c.sort_timestamp, c.display_message_row_id, c.last_message_row_id, 0,
         COALESCE(c.group_type, 0)
  FROM src.chat c
  JOIN jid_remap r ON r.old_id = c.jid_row_id
  JOIN main.jid mj ON mj._id = r.new_id;

-- 4d. message (si preserva _id: i media e le tabelle di sistema ci puntano)
INSERT INTO main.message
  (_id, chat_row_id, from_me, sender_jid_row_id, timestamp, message_type, text_data,
   key_id, received_timestamp, receipt_server_timestamp)
  SELECT m._id, m.chat_row_id, m.from_me, COALESCE(r.new_id, 0), m.timestamp,
         COALESCE(m.message_type, 0), m.text_data, m.key_id,
         COALESCE(m.received_timestamp, 0), COALESCE(m.receipt_server_timestamp, 0)
  FROM src.message m
  LEFT JOIN jid_remap r ON r.old_id = m.sender_jid_row_id;

-- 4e. message_media (file_path ancora relativo WhatsApp: lo riscrive F4; sticker: vedi T19)
INSERT OR REPLACE INTO main.message_media (message_row_id, file_path, mime_type, file_size, file_hash)
  SELECT mm.message_row_id, mm.file_path,
         CASE WHEN mm.mime_type IS NULL AND m.message_type = 20 THEN 'image/webp' ELSE mm.mime_type END,
         mm.file_size, mm.file_hash
  FROM src.message_media mm
  JOIN src.message m ON m._id = mm.message_row_id;

-- 4f. durata media (facoltativa: solo se la colonna esiste nella sorgente)
ALTER TABLE main.message_media ADD COLUMN media_duration INTEGER;
UPDATE main.message_media SET media_duration =
  (SELECT s.media_duration FROM src.message_media s WHERE s.message_row_id = main.message_media.message_row_id);
```

4g. Tabelle correlate, copia per intersezione di colonne, con rimappatura di JID o chat dove indicato:

| Tabella | Colonne da rimappare |
|---|---|
| `jid_map` | `lid_row_id`, `jid_row_id` |
| `addon_message_media` | `chat_row_id` rimappato tramite `archive_chat_remap` |
| `message_system` | nessuna |
| `message_system_chat_participant` | `user_jid_row_id` |
| `message_system_value_change` | nessuna |
| `call_log` | `jid_row_id`, `group_jid_row_id` |
| `call_log_participant_v3` | `jid_row_id` |

Se il Lite ha una colonna che la sorgente non ha (es. `is_me_joined`), resta al valore di default dello schema Lite.

Il converter accorpa anche le chat che puntano a JID duplicati e rimappa `chat_row_id` in `addon_message_media`. I riferimenti JID non risolvibili diventano `0` e generano un warning nel manifest. I messaggi il cui `chat_row_id` non esiste piu' (di solito messaggi di sistema residui) non si copiano e generano il warning `Messages without chat skipped: N`; se superano l'1% delle righe `message` la conversione si ferma, perche' il DB e' probabilmente incompleto. Sul Redmi di prova: 197 righe su 1.152.831, tutte di tipo 7 o senza tipo, nessuna contata nel totale Dashboard. Se la conversione fallisce, il converter elimina i DB temporanei e i relativi file SQLite creati; eventuali errori di pulizia sono associati all'errore originale.

5. Contatti: `ATTACH DATABASE '<filesDir>/wa.db' AS wa` sul DB `lite_wa.db` e:

```sql
INSERT OR IGNORE INTO main.wa_contacts (jid, display_name, given_name, number)
  SELECT jid, display_name, given_name, number FROM wa.wa_contacts WHERE jid IS NOT NULL;
```

6. `lite_chat_metadata`: una riga per ogni chat con `import_timestamp = ora dell'export`.
7. Indici: `LiteSchema.createIndexes(db)`; poi `PRAGMA wal_checkpoint(TRUNCATE)`, `VACUUM` e chiusura.
8. Se `COUNT(src.chat)` differisce da `COUNT(main.chat)`, aggiungi un messaggio a `manifest.warnings` (chat unite da jid duplicati).

**Task F2.3 - Export Lite -> archivio (`LiteCoreExporter`).**
Sorgente Lite: `PRAGMA wal_checkpoint(TRUNCATE)` sui DB Lite, poi copia di `lite_msgstore.db` e `lite_wa.db` in una cartella di output temporanea. Restituisce `ArchiveCoreSnapshot` con i conteggi letti dalla copia. Stesso layout del `core`.

**Task F2.4 - Costruttore del volume `core` (`ArchiveCoreBuilder`).**
Mette in uno ZIP (DEFLATED normale, e' piccolo) `manifest.json`, i due DB, `avatars/` (da `filesDir/avatars`, se esiste) e le preferenze. Le preferenze si leggono da `BadgeUnlockStore` e `SenderColorOverrideStore` e si serializzano in JSON. Poi scrive header + payload sul `OutputStream` ricevuto (SAF o file temporaneo).

**Implementato:** il builder scrive `manifest.json`, entrambi i DB, avatar e snapshot separati per badge Root/Lite e colori mittente. Al momento `PlainArchiveStreamFactory` consente solo archivi senza cifratura; F5 aggiungera' il supporto passphrase.

**Test di parita' (manuale o `androidTest`, obbligatorio per chiudere F2):**
1. Su device rootato in Root Mode, annota dalla Dashboard (periodo "sempre"): messaggi totali, messaggi inviati/ricevuti, chat, parole top 5, emoji top 5, conteggio chiamate.
2. Esporta il `core`. Importalo (dopo F3) su emulatore/telefono senza root.
3. Confronta i numeri. Differenze ammesse e da annotare: conteggio media (sticker inclusi in Lite, T19), sezioni nascoste in Lite (chiamate, milestone). Tutto il resto deve coincidere. Se un numero base (messaggi, chat, parole) differisce: BUG di conversione, non ammesso.

`DeviceCoreExportTest` ha confrontato sul device le statistiche Root con quelle del core importato in una cartella isolata (passo T2 di `docs/Archive Export/archive_export_device_tests.md`): metriche uguali. Non sostituisce il confronto a occhio della Dashboard.

**Test automatici implementati:** `RootToLiteConverterTest` copre JID duplicati, rimappatura chat e JID, tabelle correlate, sticker/media, contatti e warning; `LiteCoreExporterTest` verifica checkpoint e copia dei DB Lite; `ArchiveCoreBuilderTest` verifica ZIP, manifest, DB, avatar e preferenze su emulatore; `LiteZipImportRegressionTest` importa uno ZIP sintetico in directory isolate e confronta righe, mittente, metadati, contatti e media prima/dopo il refactor.

**Accettazione F2:** superata. Gate verdi; il refactor `LiteSchema` non cambia l'import Lite; il `core` prodotto si apre con `sqlite3` e contiene le chat attese; confronto di parita' Root/Lite eseguito. Nessuna verifica F2 residua.

### F3 - Import (core + media) e UI di ripristino

**Obiettivo:** ripristinare un archivio su un telefono qualsiasi, anche a pezzi.

**Stato:** implementata e accettata su Samsung. Import core+media via UI/SAF, Media Gallery, riavvio e permessi SAF persistenti verificati con fixture sintetica nel package Debug. La logica di `onTimeout` e' testata; il timeout Android reale non e' stato attivato.

**File:**
- `data/archive/ArchiveImporter.kt` (logica)
- `service/ArchiveImportService.kt` (foreground service `dataSync`, notification id 1004, stesso schema di `LiteImportService`; dichiarazione nel manifest)
- `ui/screen/archive/ArchiveImportScreen.kt` e `ArchiveImportViewModel.kt`
- route in `ui/navigation/AppNavigation.kt` (stesso schema delle altre route Lite) e voci di ingresso: SetupScreen ("Ripristina da archivio") e `AppDrawer`
- stringhe in tutte le locale

**Comportamento implementato:** la schermata apre un picker multiplo e legge solo gli header per raggruppare i file per `archiveId`. Ogni gruppo si importa separatamente. La cifratura viene riconosciuta e rifiutata con un messaggio esplicito; passphrase e decifratura restano in F5.

Il volume `core` viene validato prima dell'installazione: header, manifest, integrita' SQLite, conteggi, percorsi e preferenze. (Fino alla F7; dalla F8 l'import e' additivo con scelta per chat, vedi F8.) L'installazione migra lo schema, ricrea gli indici, sostituisce i DB e le preferenze, unisce gli avatar esistenti e ripristina i file precedenti in caso di errore.

Ogni volume media viene letto in streaming. I file audio/video vengono installati fisicamente; gli altri restano nel relativo ZIP. L'import valida i percorsi, limita le entry a 50000, controlla lo spazio libero con una riserva di 32 MiB e sostituisce i file del volume in modo idempotente. Il risultato indica i volumi media attesi ma non selezionati.

Il servizio foreground inizializza il canale di notifica condiviso se manca e pubblica avanzamento e stato. La percentuale indica i byte letti del singolo volume; scansione iniziale, verifica finale e volumi senza dimensione nota usano avanzamento indeterminato. Il servizio gestisce il timeout foreground di Android 15+, cancella il job, rimuove la notifica e si arresta. Scansione e copia controllano la cancellazione tra file e blocchi. L'estrazione media interrotta rimuove lo staging; un volume gia' in fase d'installazione termina per evitare un'installazione parziale. A import completato aggiorna la modalita' Lite e invalida la cache. La schermata offre l'accesso da Setup e drawer, conferma la sostituzione e avvisa che reset Lite o eliminazione dell'ultima chat rimuovono anche i media archivio. Dopo l'import suggerisce di eliminare i file sorgente selezionati per liberare spazio.

Il reset Lite elimina anche `filesDir/lite_media`. Eliminare una chat non ultima conserva invece i volumi condivisi; eliminare l'ultima chat richiama il reset completo.

**Test automatici:** `ArchiveCoreInstallerTest` verifica conferma prima della sostituzione, rifiuto di un core invalido senza perdita dei dati correnti e import di DB, contatti, preferenze e avatar. `ArchiveMediaInstallerTest` verifica due volumi, import ripetuto, rifiuto di path traversal e cancellazione durante l'estrazione con pulizia dello staging. `ArchiveManifestTest` verifica il calcolo dei volumi media mancanti. `ArchiveImporterEndToEndTest` importa un core e due volumi, verifica volume mancante, dati della Media Gallery, riapertura del DB, conservazione dei media dopo la cancellazione di una chat e pulizia dopo l'eliminazione dell'ultima chat.

**Verificato su device:** i 3 test Android mirati sono passati su Redmi Note 9 Pro (Android 12). L'intera suite non e' stata completata: i test performance richiedono `root_S.db`, `root_M.db` e `root_L.db`, assenti dal device; l'esecuzione e' stata interrotta a 24/27 test. Su Samsung SM-A366B (Android 17), `ArchiveCoreInstallerTest`, `ArchiveMediaInstallerTest` e `ArchiveImporterEndToEndTest` hanno completato `OK (5 tests)` con dati e directory temporanei. `ArchiveManifestTest` passa con il test JVM mirato. Debug e AndroidTest sono stati reinstallati senza disinstallare; al termine app chiusa (`pidof` vuoto, exit 1), `stay_on_while_plugged_in=2`.

**Aggiornamento lifecycle:** su Samsung, `ArchiveMediaInstallerTest` ha completato `OK (3 tests)`; `ArchiveCoreInstallerTest`, `ArchiveImporterEndToEndTest` e `ArchiveImportServiceTest` hanno completato `OK (4 tests)`. Build Debug/Release/AndroidTest e `ktlintCheck` passano. Il force-stop finale restituisce `exit=0`, `pidof` non trova il processo (`exit=1`) e `stay_on_while_plugged_in=2`. Il timeout Android e' gestito nel servizio, ma non e' stato forzato sul device.

**Verifica UI/SAF su Samsung (2026-12-06):** selezionati insieme un core e un volume media dal picker. Import completato nel package Debug. Dopo il riavvio, la Dashboard mostra 2 messaggi e 2 media. Media Gallery mostra 1 immagine renderizzata e 1 audio; la preview immagine si apre. Force-stop: `exit=0`; `pidof` vuoto, `exit=1`. Il test strumentato temporaneo `selectedSafDocumentsRemainPersistedAfterRestart` passa (`OK (1 test)`) e conferma entrambi i permessi read dopo il riavvio. I dati Lite Debug ora sono sintetici; Release non toccata. Fixture e test temporaneo rimossi.

**Test callback timeout:** `ArchiveImportServiceTimeoutTest` passa (`OK (1 test)`) e verifica cancellazione del job, rimozione notifica e arresto servizio. Il timeout Android reale non e' stato attivato: il limite `dataSync` e' di 6 ore.

**Da verificare:** nessun flusso F3 manuale residuo. Il timeout di sistema resta non attivato sul device; la callback e' coperta dal test. I provider OneDrive/MEGA e il trasferimento PC restano nello spike F0/F4.

**Accettazione F3:** completata. UI, picker SAF, Media Gallery, riavvio e persistenza dei permessi verificati su Samsung con fixture sintetica. La callback di timeout e' verificata in test; il timeout OS reale e' registrato come limite non bloccante.

### F4 - Export PC diretto

**Prerequisito:** S1 e' completato. S4 resta parziale finche' non viene completato l'export completo dalla UI. Le prove Windows restano PENDING per decisione del proprietario; non dichiarare Windows verificato. S2 resta escluso; S3 serve solo per F5.

**Obiettivo:** esportare database, contatti, avatar e media in volumi `.chatstat`, inviandoli direttamente al PC via USB/ADB. Non salvare i volumi completi sul telefono.

**Perimetro:** il ricevitore desktop usa una finestra. SAF, cloud, staging locale/SD e condivisione Android restano sospesi. F4 esporta archivi non cifrati; la passphrase appartiene a F5.

**Stato attuale:** il modulo `pc-receiver` offre una finestra Swing, scelta cartella, porta temporanea, codice di sessione e configurazione automatica di `adb reverse`. Il ricevitore ascolta solo su `127.0.0.1`, controlla i metadati e l'header archivio, verifica SHA-256 e rinomina il file solo dopo la verifica. `PcArchiveTransferClient` invia lo stream Android in un solo passaggio: calcola SHA-256 durante la generazione e aggiunge il digest in coda, senza staging del volume sul telefono. Il client confronta il digest restituito dal PC. Un reinvio identico e' idempotente; un volume diverso nello stesso slot viene rifiutato. Test JVM e ktlint passano su macOS. `ArchiveMediaPlanner`, `MediaPacker`, `ArchiveJobStore`, `ArchiveExporter`, il servizio foreground e `ArchiveExportScreen` sono implementati. Misure reali hanno verificato planning, volume media 14 e reinvio idempotente su Redmi e macOS. Export completo dalla UI, import Samsung del volume reale e prove Windows restano da verificare.

Per avviare il prototipo servono Java 17 o superiore e `adb` nel `PATH`:

```shell
./gradlew :pc-receiver:run
```

**Protocollo PC:** inviare `POST /api/v1/volumes` con `Authorization: Bearer <codice>` e gli header `X-ChatStat-Archive-Id`, `X-ChatStat-Volume-Role` e `X-ChatStat-Volume-Index`. Usare un body HTTP chunked con i byte del volume `.chatstat` seguiti dal digest SHA-256 binario da 32 byte. Il ricevitore genera il nome dal `archiveId`, dal ruolo e dall'indice; non accetta path dal client. Verificare che l'header binario corrisponda ai metadati e che il digest finale corrisponda al volume. Scrivere prima in un `.part` nella cartella scelta, poi rinominare. Restituire `X-ChatStat-Sha256` in esadecimale minuscolo, `201` per un nuovo volume, `200` per un reinvio identico, `409` per uno slot in conflitto, `422` per header/hash non validi e `507` se manca spazio. Dopo 10 codici errati, bloccare la sessione. Conservare almeno 32 MiB liberi sul PC.

**Da risolvere prima della ripresa:** il core rigenerato non e' identico byte per byte (orari delle voci ZIP e DB riconvertito), quindi il suo reinvio nello stesso slot riceve `409`. `ArchiveJobStore` deve tenerne conto.

**Controllo preliminare:** prima di generare dati l'app chiama `GET /api/v1/session` con lo stesso `Authorization`. Il ricevitore risponde `200` con `X-ChatStat-Free-Bytes` (spazio accettabile nella cartella scelta), `401` se il codice e' errato e `429` se la sessione e' bloccata. Serve perche' durante un `POST` il rifiuto arriva prima della lettura del body e il client vede solo un errore di scrittura.

**Uso da terminale:** `./gradlew :pc-receiver:installDist`, poi `pc-receiver/build/install/pc-receiver/bin/pc-receiver --headless <cartella>`. Stampa `PORT=` e `CODE=`, configura `adb reverse` e scrive una riga `RECEIVED` per ogni volume verificato.

Il server usa HTTP solo su loopback. L'app Android consente cleartext solo verso `127.0.0.1`; non allargare la regola ad altri host.

**File:**
- `pc-receiver/`: modulo Kotlin/JVM cross-platform con finestra desktop, ricevitore HTTP su loopback e gestione di `adb reverse`.
- `app/src/main/java/it/luigiscialpi/chatstat/data/archive/PcArchiveTransferClient.kt`: client Android per inviare un volume in streaming e verificarne l'hash.
- `data/archive/ArchiveMediaPlanner.kt`: costruisce il piano media.
- `data/archive/MediaPacker.kt`: scrive i volumi.
- `data/archive/ArchiveJobStore.kt`: salva il job in `filesDir/archive_jobs/<archiveId>/`.
- `data/archive/ArchiveExporter.kt`: orchestra snapshot, media e core.
- `service/ArchiveExportService.kt` (notification id 1003, `onTimeout`).
- `ui/screen/archive/ArchiveExportScreen.kt` + `ArchiveExportViewModel.kt`: configurano e avviano l'export.
- `AppDrawer` e `ui/navigation/AppNavigation.kt`: aggiungono l'ingresso e la route.
- `app/src/main/res/xml/network_security_config.xml`: abilita cleartext solo su loopback.

**Flusso previsto:**
1. Selezionare sorgente Root o Lite. In Root, proporre la ri-estrazione dei dati aggiornati.
2. Selezionare le chat e i tipi media da includere. La stima usa il DB, senza scandire il filesystem.
3. Aprire il ricevitore desktop, scegliere la cartella PC e collegare il telefono via USB.
4. Inserire nell'app Android porta e codice temporaneo mostrati dal ricevitore.
5. Generare e inviare i volumi uno alla volta. Il telefono non conserva i volumi completi.
6. Mostrare avanzamento, errori e conferma della verifica SHA-256.

La dimensione volume resta configurabile secondo T14. Il passaggio della passphrase e' rinviato a F5.

**Piano media (`ArchiveMediaPlanner`):**
- Per ogni riga di `message_media` e `addon_message_media` nell'ambito, risolvi il file sorgente con `buildMediaCandidatePaths` (T2) e l'inventario unico `RootMediaInventory.scan(base)`. Costruisci una mappa path -> `RootFileInfo`, risolvi direttamente `/Sent/` e non eseguire `stat` per ogni file.
- Ordina in modo deterministico per `(chat_row_id, message_row_id)`. Scrivi il piano completo in `plan.jsonl` (una riga per file: `messageRowId`, `entryName`, `srcPath`, `size`, `volumeIndex`) usando `VolumePlanner` (F1). Il resume riparte da questo file: il piano non si ricalcola.

**Packing (`MediaPacker`):**
- Un volume alla volta: header (F1) -> `ArchiveStreamFactory.wrapOutput` -> `ZipOutputStream` (T14: DEFLATED livello 0, UTF-8) -> per ogni file: copia dal sorgente (metodo scelto in F0/S1) con buffer da 256 KB; elimina subito la copia temporanea in `cacheDir`.
- In modalita' PC, scrivere lo stream del volume direttamente al ricevitore. Non creare un file `.chatstat` completo in `cacheDir`.
- La conversione e lo snapshot del DB possono ancora richiedere spazio temporaneo sul telefono. Misurare il picco di F2 con il DB reale; l'export PC non elimina questo requisito.
- Un file sorgente mancante/illeggibile NON ferma il job: salta, conta in `warnings`.
- Terminati i media: riscrivi i `file_path` del DB di output con `ArchivePaths.localPathFor(...)` (due passate: prima i media, poi il DB), costruisci il `core` (F2) per ULTIMO e scrivilo come `...-core.chatstat`. Il manifest elenca tutti i volumi.

**Resume e servizio:**
- `ArchiveJobStore` persiste: `archiveId`, ambito, destinazione PC, dimensione volume, flag "cifrato" (MAI la passphrase), volumi completati e confermati (indice, nome file, byte, entry).
- Per PC, non salvare il codice temporaneo o credenziali del ricevitore. Alla ripresa, richiedere una nuova sessione USB/ADB e reinviare il primo volume non confermato.
- Riavvio/timeout: l'utente riapre il wizard, vede "export interrotto: riprendi" e il job riparte dal primo volume non confermato. Il volume incompleto si riscrive da zero.
- `ArchiveExportService.onTimeout` (Android 15): salva lo stato, chiude lo stream corrente, `stopSelf()`.
- Annulla: chiude lo stream. Il ricevitore elimina il `.part` incompleto e mantiene i volumi gia' verificati.

**Accettazione F4:** esportare una chat con 200 file in 3 volumi verso una cartella PC; importare i 3 volumi con F3 su un altro device; riprendere dopo l'interruzione USB senza staging dei volumi sul telefono; verificare hash, retry idempotente e spazio insufficiente sul PC. Eseguire le prove su macOS e Windows. Testare `ArchiveJobStore` e `VolumePlanner`. Dichiarare i limiti non verificati, inclusi Android 15 e volumi da GB.

### F4 - Lavori residui (dopo T7, 2026-12-07)

**Stato (aggiornato 2026-12-09):** R1, R2, R3, R4a-R4e e R6 (a, d, c, b) sono implementati. R7 parzialmente eseguito su Samsung (import T7 completo OK) e Redmi (R3, R1 `core_preparation_ms=50799`, ripresa dopo scollegamento USB in fase media OK). Scollegamento durante core e interruzione manuale sono opzionali. Restano da verificare l'artefatto release macOS e Windows; R5 e' da valutare, R6e e' facoltativo.

**R1 - Fase "Preparazione dati core" (IMPLEMENTATO).**
- Problema visto in T7: dopo l'ultimo volume media passano circa 50-60 secondi prima di "Invio dati core...". La stima viene dagli orari annotati dal proprietario, non da una misura. In quel tempo `ArchiveExporter` converte il DB Root in Lite (`createSnapshot`), riscrive i percorsi media (`rewriteMediaPaths`) e rilegge i conteggi. Schermata e notifica restano su "Invio volume media N" al 100% e l'export sembra bloccato (il proprietario stava per scollegare il cavo).
- Fare: aggiungere `ArchiveExportStage.CORE_PREPARATION` (o un flag equivalente) ed emetterlo da `ArchiveExporter` prima di `createSnapshot`. Non emetterlo se il job riprende con `corePrepared == true`. Aggiornare ogni `when` su `ArchiveExportStage` (`ArchiveExportService`, `ArchiveExportScreen`) e aggiungere la stringa "Preparazione dati core..." in tutte le locale. Registrare in un log, con soli numeri, la durata della preparazione in millisecondi.
- Accettazione: durante la conversione notifica e schermata mostrano la nuova fase, poi passano a "Invio dati core...". I test unitari esistenti passano. La durata misurata va nell'esito misure di F4.

**R2 - Selezione chat con ricerca (IMPLEMENTATO).**
- Problema: `ArchiveExportScreen` usa `state.chats.forEach` dentro una colonna con `verticalScroll`, quindi con 675 chat compone tutte le righe insieme (nessuna lista pigra). Il pulsante "Seleziona tutto" e' un interruttore: se tutte le chat sono gia' selezionate, le deseleziona.
- Fare:
  - Di default la schermata mostra "Tutte le chat (N)" e un pulsante "Seleziona chat..." che apre una schermata dedicata (nuova route in `AppNavigation`) con `LazyColumn`.
  - Barra di ricerca che filtra mentre si scrive (senza distinzione tra maiuscole/minuscole e accenti), filtri Gruppi / Individuali, ordinamento per ultima attivita', numero di messaggi o nome.
  - Azioni separate "Seleziona i risultati filtrati" e "Deseleziona i risultati filtrati": non toccano le chat nascoste dal filtro.
  - Contatore fisso "N di M selezionate". La selezione resta dopo rotazione e dopo il ritorno dalla schermata (stato nel ViewModel).
  - Dati disponibili in `ChatListItem`: nome, gruppo si/no, numero messaggi, ultimo messaggio. La dimensione dei media non c'e': non promettere l'ordinamento per dimensione.
  - Tipi media e dimensione volume vanno in una sezione "Opzioni avanzate" chiusa, con valori sensati (tutti i tipi media; 1 GB, la dimensione misurata).
- Accettazione: 675 chat scorrono senza comporre tutte le righe; il filtro funziona; seleziona/deseleziona i filtrati non cambia la selezione fuori filtro; il contatore e' corretto. Test unitario della logica di filtro e selezione con nomi sintetici (mai nomi reali).

**R3 - Riepilogo prima dell'invio (IMPLEMENTATO).**
- Dopo il planning (16-20 s misurati) e prima del primo volume, mostrare: numero di file, GB totali, numero di volumi, tempo stimato e spazio libero sul PC, con "Continua" e "Annulla".
- La sessione col ricevitore si apre gia' prima del planning (per fallire presto se il PC non e' pronto): il riepilogo sta in mezzo e "Annulla" elimina il job. Non separare "Analizza" e "Invia" in due sessioni senza decisione del proprietario.
- Stima tempo: usare i valori misurati (circa 7 ms per file piu' 30-35 MB/s per il packing, piu' circa 14% per l'invio USB) e dichiararla come stima.

**R4 - Ricevitore PC come eseguibile (IMPLEMENTATO R4a-R4e; accettazione macOS senza Java e Windows da verificare).**
Decisioni del proprietario, da prendere prima di R4d:
- Dove ospitare i file: GitHub Releases. Se il repository principale e' privato serve un repository pubblico dedicato (per esempio `chatstat-receiver`). Nell'app usare un link controllato dal proprietario (una pagina che rimanda alla release), per poter cambiare hosting senza aggiornare l'app.
- Firma: senza firma macOS blocca l'app (apertura con clic destro) e Windows mostra SmartScreen. Firmare e notarizzare costa (Apple Developer Program, circa 99 USD l'anno; per Windows serve un certificato di firma). Se non si firma, l'app deve spiegare come aprirli.
- `adb`: non includere i platform-tools nel pacchetto finche' la licenza non e' verificata. Il ricevitore li cerca e, se mancano, li scarica da Google al primo avvio con il consenso dell'utente.

Voci:
- R4a - Ricerca di `adb` in `pc-receiver/.../AdbReverse.kt` (oggi usa solo `adb` nel `PATH`): prima `PATH`, poi percorsi comuni (macOS: `/opt/homebrew/bin`, `/usr/local/bin`, `~/Library/Android/sdk/platform-tools`; Windows: `%LOCALAPPDATA%\Android\Sdk\platform-tools`; variabili `ANDROID_HOME` e `ANDROID_SDK_ROOT`), poi download con consenso. Test JVM della sola logica di ricerca.
- R4b - Versione di protocollo: il ricevitore la dichiara in un header della risposta di prontezza (per esempio `X-ChatStat-Receiver-Protocol: 1`). `PcArchiveTransferClient` la controlla in `checkReady` e, se non coincide, mostra "Aggiorna il ricevitore" (stringa in tutte le locale). Il ricevitore mostra la propria versione.
- R4c - Finestra del ricevitore (`ReceiverWindow.kt`): stato del telefono (nessuno / non autorizzato / trovato), spazio libero, cartella, porta e codice, elenco dei volumi ricevuti, le istruzioni in 3 passi (stesso testo dell'app) e l'avviso che gli archivi contengono le chat in chiaro.
- R4d - Workflow `.github/workflows/receiver-release.yml`, attivato da un tag `receiver-v*`:
  - Prima `./gradlew :pc-receiver:test`, poi `:pc-receiver:installDist`.
  - Pacchetto con `jlink` (solo i moduli necessari, da ricavare con `jdeps`) e `jpackage --type app-image` da riga di comando: nessun nuovo plugin Gradle e nessuna nuova dipendenza.
  - Job per macOS Apple Silicon, macOS Intel e Windows. Verificare le etichette dei runner disponibili al momento. `jpackage` non compila per un altro sistema.
  - Output: uno zip per piattaforma piu' i file SHA-256, pubblicati nella release. Le note della release indicano la versione di protocollo.
- R4e - Schermata di export dell'app: guida in 3 passi (scarica sul PC, avvia, collega e inserisci il codice), pulsanti "Copia link" e "Condividi" (il download si fa sul PC, non sul telefono), come aprire un'app non firmata, avviso sugli archivi in chiaro. Stringhe in tutte le locale.
- Accettazione macOS: su un Mac senza Java si scarica lo zip dalla release, si apre seguendo la guida, il telefono viene trovato e un export di prova (una chat con pochi file) completa con hash verificato. Windows resta "beta, non verificato" finche' non e' provato su un PC Windows reale con il Redmi (possibili driver USB Xiaomi).

**R5 - Collegamento automatico (dopo R4, da valutare).**
- Il ricevitore trova il telefono con `adb` e apre la schermata di export con porta e codice gia' inseriti, oppure usa una porta in un intervallo noto e l'app lo cerca da sola.
- Rischio da risolvere prima: un punto d'ingresso raggiungibile da `adb` lo e' anche da altre app del telefono. L'invio deve partire solo dal tocco dell'utente su "Avvia", e nessun dato parte senza conferma.

**R6 - Rilievi aperti dalla revisione (IMPLEMENTATI a, d, c, b; e facoltativo).**
- a) `RootMediaInventory.scan` fallisce se `xargs` esce con codice diverso da zero (per esempio 123 se un file sparisce durante la scansione). Accettare quel codice quando l'output non e' vuoto e contare le righe saltate.
- b) Senza RootService NIO il ripiego su `cp` per file costa circa 43 ms a file (S1: 213-226 s per 5.000 file, quindi circa 25 minuti per 35.000 file). Preferire un errore chiaro prima di iniziare, oppure un avviso con la stima.
- c) In `ArchiveExporter` un HTTP 409 sul core e' registrato come completato con `sha256` vuoto. Decidere la politica: almeno registrare che l'hash non e' verificato e avvisare; meglio far restituire al ricevitore l'hash del file esistente, cosi' l'app confronta.
- d) `PcArchiveTransferClient` ha un timeout di lettura di 300 s ma nessun controllo di stallo in scrittura. Aggiungere un watchdog sui byte inviati: nessun avanzamento per N secondi interrompe con un errore chiaro e il volume resta ripetibile.
- e) Facoltativo: creare lo snapshot del core prima dei media (la riscrittura dei percorsi resta dopo), per fallire presto se la conversione non riesce.

**R7 - Prove ancora da fare sul device.**
- [x] Importare su Samsung l'archivio completo di T7 (core + 14 volumi media) e confrontare conteggi e Media Gallery (verificato 2026-12-07).
- [x] Ripresa dopo scollegamento USB durante i media (verificato 2026-12-07 su Redmi).
- [ ] Opzionale: ripresa dopo scollegamento USB durante il core.
- [ ] Opzionale: interruzione manuale (chiusura del ricevitore, app in background durante ricezione).
- [x] Tempo reale della preparazione core (R1): misurato `core_preparation_ms=50799` (~50,8 s) su Redmi.
- [x] App-image macOS locale con runtime incluso, `PATH` senza Java di sistema; build JDK 21, avvio headless e `adb reverse` verificati (2026-12-09).
- [ ] Verifica artefatto release macOS su Mac senza Java (R4).
- [ ] Windows resta PENDING.

**R8 - Placeholder media dopo l'import (IMPLEMENTATO 2026-12-07, verifica su device da fare).**
Visto sul T7 importato con 1 chat selezionata: placeholder in Media Gallery e sticker.
- `ArchiveExporter.rewriteMediaPaths`: azzera ogni `file_path` non prodotto da `ArchivePaths.localPathFor` per questo `archiveId` (vedi 4.6). Prima i media fuori selezione restavano con il path WhatsApp originale. Archivi gia' esportati non cambiano: serve un nuovo export.
- `AnalyticsRepository.resolveMediaFiles` (Lite): `file_path` vuoto saltato; `File(base, "")` era la cartella `lite_media` ed `exists()` rendeva `true`. Ora `isFile`.
- `MessageDao.getTopStickers`: per ogni `file_hash` raccoglie tutti i path distinti non vuoti. Root: sceglie il minore (come il vecchio `MIN`, senza `''`). Lite: il repository passa `isPathAvailable` (stesso controllo di `resolveMediaFiles`); vince il primo path con file presente, gli sticker senza file vengono scartati e il `LIMIT` si applica dopo il filtro. Copre anche i DB gia' importati, dove restano path `Media/...` fuori selezione (prima `MIN` sceglieva proprio quelli: `M` < `l` < `z`). Il DAO non conosce Lite: riceve solo il predicato. Statistiche sticker gia' in cache restano finche' non vengono ricalcolate.
- `StickerImage` (Lite): prima `File(litePath)` con path relativo o `zip://`, quindi mai caricato. Ora `zip://` passa a `ZipFileFetcher` (aggiunto a `StickerImageLoader`), i relativi si risolvono su `filesDir/lite_media`.
- `MediaStatsGallerySheet` (Lite): anteprima video dal file fisico con `VideoFrameDecoder`; `message_thumbnail` non esiste in Lite. Root invariato (`DbVideoThumbnail`).
- Test JVM: `ArchivePathsTest.localPathPrefixesMatchOnlyPathsOfSameArchive`.
- Test Android isolati: path vuoti e selezione sticker disponibili, piu' import dei volumi media (3 test). Passati su Redmi Note 9 Pro e Samsung SM-A366B il 2026-12-07.
- Export Root di 1 chat su Redmi, 2026-12-07: `verify_archive.py` OK, 35 controlli; 214 voci media, 44819 path vuoti e 0 path originali. Avvisi: 197 messaggi senza chat ignorati e 54 media mancanti o illeggibili.
- Import su Samsung, 2026-12-07: dopo reset Lite, core e volume media importati; proprietario conferma foto e anteprime video della chat selezionata visibili. Il core contiene ancora tutte le chat.
- Da verificare su device: sticker reali nella chat selezionata; assenza di placeholder nelle altre chat.

**Ordine di lavoro:** R1, R2, R4a-R4d (macOS), R4e, R3, R6 (a, d, c, b), R5, Windows. R7 si esegue appena R1 e R4 sono pronti.

### F5 - Cifratura con passphrase

**Stato (2026-12-07):** IMPLEMENTATA E ACCETTATA. Scelta S3: JCA puro STREAM AES-256-GCM in `EncryptedArchiveStreamFactory` (`ArchiveStreams.kt`) + `ArchivePassphraseHolder` in-memory. Gate Gradle verdi e test JVM completi in `ArchiveStreamsTest.kt`. Test E2E su device verificato: export cifrato da Redmi (`media-001` 94 MB + `core` 107 MB) e import cifrato su Samsung con passphrase completati (Media Gallery della chat esportata e DB importato verificati).

**Prerequisito:** esito S3. Aggiungi la libreria scelta in `app/build.gradle.kts` (unica dipendenza nuova del piano) e le eventuali regole in `proguard-rules.pro`. (Con JCA puro non serve nessuna dipendenza extra.)

**Obiettivo:** implementare `ArchiveStreamFactory` cifrato.

**Formato del payload cifrato:** streaming AES-256-GCM con segmenti da 1 MiB (Tink `AesGcmHkdfStreaming`, oppure costruzione STREAM JCA: nonce = prefisso casuale da 7 byte + contatore di segmento a 32 bit + flag "ultimo segmento"; il flag "ultimo" e' incluso nell'AAD per rilevare i troncamenti). Chiave: `PBKDF2WithHmacSHA256(passphrase, salt, iterations, 256 bit)` con i parametri dell'header (4.2). Si cifra l'INTERO payload ZIP, cosi' i nomi dei file non sono leggibili.

**Regole:**
- Passphrase solo come `CharArray`, azzerata (`fill('\u0000')`) dopo l'uso (stesso principio dell'azzeramento della chiave AES nel README, sezione 10). Mai nei log, mai su disco, mai in `ArchiveJobStore`.
- Passphrase errata o file corrotto/troncato: eccezione tipizzata `ArchiveDecryptionException`, mostrata come errore UI; nessun crash e nessun file parziale rimasto.
- `iterations` letto dall'header (non hardcoded in lettura).

**Test JVM:** round-trip con passphrase corretta; passphrase errata; payload troncato (deve fallire); un byte modificato nel mezzo (deve fallire); file vuoto; file piu' grande di 3 segmenti; header cifrato letto correttamente prima del payload.

**Accettazione:** gate verdi; i test sopra passano; export/import cifrato end-to-end del `core` e di un volume media.

### F8 - Export parziale e import con unione per chat

**Prerequisito:** F3, F4. Da eseguire PRIMA di F6: F6 riusa la rimappatura id e l'append qui definiti. E' una fase delicata: review del diff prima di chiuderla.

**Stato:** IN CORSO. `RootToLiteConverter` e `LiteCoreExporter` producono snapshot filtrati quando ricevono gli ID selezionati. `ArchiveCoreBuilder` puo' limitare gli avatar ai JID dello snapshot. Da P4 il flusso di export le usa (vedi sotto).

La migrazione `ArchiveMergeSchema`, il pianificatore `ArchiveChatMergePlanner` e i componenti `ArchiveDatabaseMerger`, `ArchiveMessageMerger` e `ArchiveCallMerger` sono isolati dal flusso di import. Il pianificatore propone Salta per account non verificati, anche con messaggi comuni. L'unione transazionale rimappa chat, messaggi, chiamate e riferimenti, conserva i media esistenti e rifiuta ID Root ambigui. Su Redmi e Samsung sono passati 22 test sintetici mirati ciascuno.

Le chiamate con proprietario seguono la decisione della chat: con Salta non entrano nemmeno come globali. Solo un archivio completo puo' importare chiamate senza chat certa, conservandole in `lite_unowned_call_metadata`. Il re-import dello stesso archivio non le duplica; tra export Lite con ID archivio diversi, la deduplica delle chiamate globali richiede un `root_call_id` affidabile.

Collaudo su emulatore: i test del merge passano su Android 9 e 16. Il test end-to-end con un volume di solo audio passa su Android 16; su Android 9 fallisce chiudendo uno ZIP vuoto (`java.util.zip.ZipException: No entries`), anche prima della correzione del merge.

**Avanzamento import additivo (P1, non verificato su device):** `ArchiveAdditiveImporter` lavora su una copia di staging del Lite, applica `ArchiveChatMergePlanner` e `ArchiveDatabaseMerger` in una transazione, unisce contatti (upsert senza NULL), avatar (solo mancanti), badge (unione) e colori mittente (vince il locale), poi usa lo scambio atomico con rollback di `installCoreFiles`. Un'impronta del Lite (`ArchiveLiteFingerprint`) controllata a Lite chiuso, prima di spostare i file, rileva scritture concorrenti (non e' un lock: copre conteggi, id massimi e somme). Anche l'import su Lite vuoto passa da qui, cosi' i messaggi nascono con `root_id_reliable = 1` (un import sostitutivo non li marcherebbe e un merge successivo duplicherebbe).

**Avanzamento dialogo per chat (P2, non verificato su device):** il servizio di import resta in attesa mentre `ArchiveImportChatsDialog` mostra le chat dell'archivio che coincidono con chat presenti (nome, messaggi, intervallo di date, candidati). Le chat senza corrispondenze vengono aggiunte da sole. Salta e' il default; Unisci, Sostituisci e Importa come chat distinta richiedono una scelta esplicita, e Unisci/Sostituisci un bersaglio valido (due chat dell'archivio non possono puntare alla stessa chat esistente). `ArchiveImportDecisions` valida le scelte prima di qualsiasi modifica; Annulla scarta lo staging e lascia il Lite intatto. La vecchia conferma "Sostituire i dati Lite?" e' stata rimossa dall'interfaccia; `replaceExistingLite = true` resta solo come parametro interno. Se il processo muore durante l'attesa, resta una cartella `.chatstat-core-import-*` in `files` (non viene cancellata in automatico perche' un ripristino incompleto usa la stessa cartella).

**Identita' per id chat (P3, non verificato su device):** con due chat sullo stesso JID le statistiche non le fondono piu' e non ne scelgono una a caso. `LinkStat` ha un `chatId` (nullo solo nelle cache precedenti), `getLinkStats` raggruppa per chat, e la lista Media passa il `chatId` della riga a breakdown, domini e galleria. `getChatIdByJid` ritorna null se il JID appartiene a piu' chat; `getLinkTexts` e `getMediaFiles` chiamati solo con il JID (senza `chatId`) ritornano una lista vuota in quel caso. Con `chatId` presente, `jid` resta un filtro sul mittente e non cambia. Il ramo chiamate senza `lite_call_metadata` (Root o Lite mai importato da archivio) non puo' avere JID duplicati, quindi resta invariato. Test: `ChatIdentityByIdTest` (strumentato).

**Export parziale (P4, non verificato su device):** il job di export salva `coreScope` (`all` se sono selezionate tutte le chat, `chats` altrimenti; i job precedenti senza campo restano `all`). Con `chats`, `ArchiveExporter` passa `selectedChatIds` a `RootToLiteConverter`/`LiteCoreExporter`, il manifest riporta `scope = chats` e gli `import_key`, e `ArchiveCoreBuilder` scrive solo gli avatar dei JID presenti nel database dell'archivio e i colori delle chat incluse. La schermata export mostra la nota "Nell'archivio finiscono solo le chat selezionate" (tutte le locale). Header e manifest passano a v2; i v1 restano importabili.

**Pulizia media (P5, non verificata su device):** dopo un import con core, `ArchiveImporter` chiama `ArchiveMediaCleaner` (vedi F8.4) e riporta `freedMediaBytes` nel risultato; il messaggio finale mostra lo spazio liberato. Test strumentato: `ArchiveMediaCleanerTest`. Il filtro delle statistiche chiamate usa `lite_call_metadata` quando disponibile. La sostituzione atomica deve proteggere le modifiche concorrenti al Lite durante la preparazione. Il test reale A seguito da A+B puo' essere eseguito dopo l'applicazione di P3-P5 e dei relativi gate; regge perche' gli archivi Root producono messaggi con id affidabili (T24).

**Problema (T7 importato, 2026-12-07):** selezionando 1 chat su 675, il `core` conteneva comunque tutto il DB (la selezione filtrava solo i media) e l'import sostituiva tutto il Lite. Conseguenze: data di import uguale per tutte le chat; impossibile portare chat da piu' archivi; i media del vecchio archivio (14,2 GB) restavano orfani.

**Decisioni (proprietario, 2026-12-07):** vedi sezione 1, righe "Ambito del `core`", "Import", "Account sorgente". Il `core` contiene solo le chat selezionate e l'import aggiunge dati. La scelta Unisci e' predefinita solo con account coincidenti e verificati. Se l'account non e' verificato, Salta e' il default e l'unione richiede conferma esplicita. Contatti e preferenze sono solo uniti, mai cancellati.

**F8.1 - Identita' account.**
- Root: serve il JID del proprio account. Fonte NON verificata nel codice (candidati: shared_prefs di WhatsApp, chiavi tipo `registration_jid` o `ph`). FERMATI e verifica sul Redmi prima di implementare.
- Verifica Redmi 2026-12-07, sola lettura: entrambe le chiavi esistono e contengono valori numerici diversi. La presenza non prova quale identifichi l'account; non usare nessuna delle due senza verifica aggiuntiva. Nessun valore personale riportato.
- Lo schema Lite attuale impone `chat.jid_row_id` e `chat.import_key` univoci: va migrato prima di ospitare la stessa chat di account diversi. Verificare anche i DAO che cercano chat tramite JID.
- Nel manifest: `accountKey` solo per identita' verificata; altrimenti `null`. Il solo SHA-256 di un numero non garantisce anonimato: valutare la protezione dell'identificativo prima di adottarlo. Sorgente Lite: `accountKey` della chat se noto, altrimenti `null`.
- Nel Lite: nuova tabella `lite_archive (archive_id TEXT PRIMARY KEY, account_key TEXT, created_at_ms INTEGER, core_imported_at INTEGER)` e colonna `account_key` in `lite_chat_metadata` (migrazione in `LiteSchema`). Chat da ZIP WhatsApp e archivi v1: `account_key = NULL`.

**F8.2 - Export filtrato.**
- `RootToLiteConverter.convert` e `LiteCoreExporter` ricevono `selectedChatIds: Set<Long>?` (`null` = tutte). Gli snapshot filtrano chat, messaggi, tabelle correlate, chiamate e JID; i contatti seguono i JID mantenuti. Le chiamate di gruppo seguono il JID del gruppo, non quello del singolo partecipante. Il converter conserva solo i messaggi delle chat Root selezionate anche se piu' chat condividono lo stesso JID.
- Contatti (`wa_contacts`) e avatar: solo JID presenti nel `jid` di output. Nessuna perdita: servono solo a dare nomi alle chat esportate.
- Preferenze: `badge_unlocks` esportato intero. Nei core parziali `sender_colors` contiene solo le chiavi `chatId|jid` delle chat incluse (nota: con sorgente Root gli id chat dell'archivio sono rimappati, quindi i colori Root delle chat selezionate possono non ritrovare la chiave; comportamento preesistente).
- Manifest `formatVersion: 2`: aggiunge `accountKey` e `scope` (`"all"` oppure `"chats"`, con elenco degli `import_key`). L'importer accetta ancora v1 (scope `all`, account `null`).
- Decisione versione (P4): tutti i volumi nuovi scrivono `formatVersion = 2` nell'header e nel manifest (l'installer richiede che coincidano). Le app precedenti rifiutano i v2 con "archivio creato da una versione piu' recente", che e' voluto: un'app v1 sostituirebbe l'intero Lite con un archivio parziale. `accountKey` resta riservato e null finche' l'identita' dell'account non e' verificabile; l'importer non lo usa per unire in automatico. Il percorso di sostituzione completa rifiuta comunque gli archivi con `scope = chats`. Correzione dopo il primo collaudo: ricevitore PC e script `verify_*` erano rimasti alla v1 e rifiutavano i volumi v2; ora seguono le regole di 4.2.1.
- UI export: sotto il contatore, testo "Nell'archivio finiscono solo le chat selezionate" (tutte le locale).

**F8.3 - Import con unione.**
- Nessuna scrittura sul DB vivo: copia `lite_msgstore.db` e `lite_wa.db` nello staging, applica l'unione sulla copia in una transazione, poi sostituzione atomica come oggi (con ripristino in caso di errore).
- Corrispondenza chat: usare `import_key` e `account_key` quando disponibili. Per account non verificati, confrontare i messaggi delle chat candidate per proporre una corrispondenza, senza unire automaticamente. Per messaggi Root, confrontare `key_id`, `from_me` e timestamp; il confronto non deve registrare testo o identificativi personali.
- La sovrapposizione di messaggi non prova l'identita' dell'account: due account dello stesso gruppo possono condividere messaggi. Se l'account non e' verificato, mostrare la candidata e richiedere conferma esplicita per Unisci o Sostituisci; il default e' Salta. Consentire anche l'import come chat distinta, per archivi di account diversi.
- Non usare `key_id` degli ZIP WhatsApp come ID messaggio: contiene il nome del mittente. Il merge degli ZIP WhatsApp resta in F6. L'assenza di messaggi sovrapposti non dimostra che le chat siano diverse.
- Limite noto (2026-12-09): Unisci non deduplica i messaggi senza id affidabile (T24). Estensione proposta in P6b: stessa chiave a contenuto del riconoscimento chat. Da confermare.
- Chat nuova: copia con rimappatura di TUTTI gli id (`chat._id`, `message._id`, `jid._id`) e dei riferimenti (`message_media.message_row_id`, `addon_message_media`, `message_system*`, `chat.last_message_row_id`, `chat.display_message_row_id`, `jid_map`, `call_log*`). `jid` deduplicato per `raw_string`. Logica di rimappatura in una classe pura testabile.
- Unisci: dedup esatto su `(key_id, from_me)` dentro la chat per messaggi con ID Root affidabili. Un ID assente o non affidabile non autorizza la deduplica. Preservare i media esistenti dei messaggi duplicati e aggiungere i media nuovi quando mancano. Aggiornare `sort_timestamp`, `last_message_row_id`, `display_message_row_id`.
- Sostituisci questa chat: cancella messaggi e righe correlate di quella sola chat, poi inserisci. Non toccare `lite_archive_*` (ci pensa F8.4).
- `lite_chat_metadata.import_timestamp` = `max(valore esistente, manifest.createdAtMs)`: e' la data "dati aggiornati al" mostrata in ChatList. Chat non toccate dall'import mantengono la propria data.
- Contatti: upsert, un valore esistente non viene mai sovrascritto da `NULL`. Avatar: aggiungi i mancanti. Preferenze: unione, in conflitto vince il valore locale.
- Invalida la cache `stats_cache_lite`; poi `notifyLiteImportDone()`.

**F8.4 - Pulizia media per riferimento (sostituisce la voce "Garbage collection" della sezione 6).**
- Dopo un import che include il core (anche con Sostituisci), `ArchiveMediaCleaner` controlla ogni riga di `lite_archive` con `core_imported_at` valorizzato: se nessun `file_path` (in `message_media` e `addon_message_media`) contiene il nome `lite_archive_<id>`, elimina la cartella `lite_media/lite_archive_<id>` e poi la riga (cartella prima della riga: se l'eliminazione fallisce la riga resta e si riprova al prossimo import). Il controllo "contiene" e' piu' prudente di "inizia con" `ArchivePaths.localPathPrefixes(id)` e copre sia `lite_archive_<id>/...` sia `zip://lite_archive_<id>/...`.
- Mai cancellati: volumi media importati prima del loro `core` (nessuna riga o `core_imported_at` nullo), cartelle senza riga (import precedenti alla F8, compresi i 14,2 GB orfani del caso T7), l'archivio importato dal job in corso, cartelle che sono link simbolici o non stanno direttamente sotto `lite_media`. Se il Lite non e' leggibile o manca `message_media`, non si cancella nulla. Gli errori di pulizia non fanno fallire l'import (solo log).
- Lo spazio liberato compare nel messaggio finale ("Archivio ripristinato. Liberati X di media non piu' usati."). Non vengono puliti in automatico: la cancellazione di una singola chat (i media restano finche' qualche chat li referenzia; `fullResetLiteMode` cancella tutto) e i 14,2 GB del caso T7, che non hanno riga in `lite_archive`: per quelli serve un'azione esplicita separata.

**Test.** JVM: pianificatore delle corrispondenze (stesso account, account diverso, account `null`, messaggi comuni senza prova dell'account, nessuna sovrapposizione, Applica a tutte), rimappatura id, dedup `(key_id, from_me)` con sovrapposizione parziale/totale/nulla e ID non affidabili. Android: converter filtrato (solo righe e JID della chat scelta; contatti filtrati); import di 2 archivi stesso account = 1 chat senza duplicati e con media conservati; account diversi = 2 chat; Sostituisci e Salta; errore a meta' = Lite invariato; pulizia: archivio non referenziato eliminato, volume media senza core conservato.

**Accettazione F8:** gate verdi; test sopra verdi; su device: export di 1 chat, import su Lite con altre chat: le altre restano intatte con la loro data, la chat esportata ha la data dell'export, la Media Gallery non mostra placeholder; secondo export della stessa chat con messaggi nuovi e import: Unisci aggiunge solo i nuovi; spazio dei media del vecchio archivio liberato quando non piu' referenziato.

**Effetto su F7:** export parziale + Unisci copre gran parte dell'incrementale. F7 si rivaluta dopo F8 (resta utile solo per evitare di reinviare media gia' esportati).

### F6 - Merge di un ZIP WhatsApp in una chat gia' presente

**Prerequisito:** F3 e F8 (riusa rimappatura id e append di F8.3). E' la fase piu' delicata: dopo averla scritta, richiedi una review del diff prima di chiuderla.

**Problema:** oggi un re-import con lo stesso `import_key` cancella e riscrive i messaggi (T7). Sul telefono nuovo l'export parte da una data piu' recente: il fingerprint cambia e nasce un duplicato "Nome (2)". Serve un'operazione di append.

**File:**
- `data/lite/ChatMergeMatcher.kt` (logica pura): normalizzazione nomi, ricerca candidati, calcolo dei messaggi da aggiungere. Testabile con JUnit.
- `data/lite/LiteDbWriter.kt`: NUOVO metodo `appendToChat(...)` (non modificare `writeChat`).
- `data/lite/LiteModeManager.kt`: nuovo ramo del flusso di import che propone il merge.
- UI: dialogo di conferma; voce "Unisci in..." nel menu azioni della chat (ChatList).

**Algoritmo (`ChatMergeMatcher`, puro):**
1. Normalizzazione nome: `trim`, minuscolo, rimozione segni diacritici, rimozione `U+200E`/`U+200F`, spazi multipli ridotti a uno.
2. Candidati: chat dell'archivio il cui nome risolto (`COALESCE(subject, wa_contacts.display_name)`) normalizzato coincide col nome chat estratto dal file ZIP. Zero candidati => import normale. Uno o piu' => dialogo "Unire a '<nome>' (N messaggi, fino al <data>)?" con scelta del candidato, "Nuova chat", "Annulla". Mai merge automatico silenzioso.
3. Da aggiungere: sia `Tmax` = massimo `timestamp` dei messaggi della chat nel DB, troncato al minuto (`Tmax - Tmax % 60000`). Dei messaggi del ZIP (minuto = `timestamp` troncato):
   - minuto < `Tmax`: scartati (gia' presenti);
   - minuto > `Tmax`: aggiunti;
   - minuto == `Tmax`: confronto come MULTI-INSIEME su `(from_me, mittente normalizzato, hash del testo, tipo)`: si aggiunge solo l'eccedenza rispetto ai messaggi gia' presenti in quel minuto.
4. Mittenti (T7, T17): chiedi `ownerName` col picker esistente ("Chi sei tu?") per impostare `from_me`.
   - Chat 1-a-1: guarda i messaggi gia' presenti. Se hanno `sender_jid_row_id = 0` (origine Root) usa 0 anche per i nuovi; se sono valorizzati (origine Lite) usa il JID del mittente come fa `writeChat`. `from_me` sempre dal picker.
   - Gruppi: risolvi ogni nome mittente sul JID esistente cercando in `lite_wa.db.wa_contacts` (`display_name` normalizzato uguale); solo se non trovato crea un `jid` con `raw_string = nome` come fa `getOrInsertJid`. Cosi' la stessa persona non compare due volte.
   - `key_id`: come in `writeChat` (nome mittente), per coerenza.
5. Media del ZIP: pipeline Lite esistente (`LiteMediaManager.extractMediaFromFolder`) in una nuova cartella `lite_chat_<ts>`; la mappa timestamp -> `message_row_id` si costruisce SOLO sui messaggi appena aggiunti, cosi' non si agganciano media a messaggi vecchi.
6. Aggiorna `chat.sort_timestamp`, `last_message_row_id`, `display_message_row_id`; poi `notifyLiteImportDone()`.

**Estensioni decise il 2026-12-09 (= P6b).** Scenario di riferimento: la chat "Matilde" viene esportata da un telefono Root (a) e importata su un telefono Lite (b) con un archivio; poi WhatsApp viene trasferito su (b) e da (b) si esporta il ZIP della chat. Il ZIP deve aggiungersi alla chat gia' presente e non creare "Matilde (2)" (T20: oggi succede).
- Riconoscimento a contenuto (`ChatContentMatcher`, classe pura, riusata da import archivio, import ZIP e dedup): campione deterministico di circa 12 messaggi di testo (lunghezza minima, esclusi i messaggi brevi come "ok"), distribuiti nell'intervallo di tempo in cui le due chat si sovrappongono. Chiave del messaggio: `(minuto del timestamp, from_me, testo normalizzato)`. Se coincide almeno circa l'80% del campione la chat e' candidata, anche con nome o JID diversi, e il dialogo mostra l'evidenza ("11 su 12 messaggi coincidono"). Parametri (12, 80%, lunghezza minima) da tarare con dati reali.
- Con evidenza alta "Unisci" e' preselezionato ma richiede sempre conferma: nessuna unione silenziosa. `from_me` nella chiave evita di scambiare due account che vedono lo stesso gruppo (i loro `from_me` sono opposti). Duplicati reali nello stesso minuto: confronto come multi-insieme, si aggiunge solo l'eccedenza. Limite: fuso orario o ora legale diversi tra export e telefono possono sfasare i minuti (T18), da qui il campione con soglia.
- Ricerca candidati: nome normalizzato (come sopra) OPPURE evidenza a contenuto, con indice temporaneo su `message(timestamp)`. Nessun testo o identificativo nei log.
- Tabella `lite_chat_alias (import_key TEXT PRIMARY KEY, chat_id INTEGER NOT NULL)`: dopo l'unione la `import_key` del ZIP punta alla chat unita, cosi' i ZIP successivi della stessa chat si riconoscono e vengono AGGIUNTI.
- Guardia (T21): un import ZIP che arriva a una chat con dati da archivio (messaggi con `root_id_reliable = 1` o media in `lite_archive_*`) non usa MAI il percorso di sovrascrittura di `insertOrUpdateChat`: passa dall'append di F6 o chiede all'utente.
- Dedup dell'Unisci da archivio per messaggi senza id affidabile (T24): usare la stessa chiave a contenuto al posto di `key_id`. Proposta, da confermare.
- Test: ZIP dopo archivio Root della stessa chat = solo i messaggi nuovi; stesso ZIP importato due volte = 0 nuovi; ZIP successivo riconosciuto tramite alias; la guardia non cancella i messaggi da archivio; chat omonime ma contenuti diversi non vengono unite; due account con lo stesso gruppo non vengono unite per errore.

**Test JVM su `ChatMergeMatcher`:** nessuna sovrapposizione; sovrapposizione completa (0 aggiunti); sovrapposizione parziale; minuto di confine con messaggi identici duplicati (due "ok" nello stesso minuto, uno gia' presente: se ne aggiunge uno); nomi con diacritici e `U+200E`; piu' candidati; chat vuota.

**Accettazione F6:** gate verdi; test sopra verdi; prova manuale: importa un archivio, poi un ZIP con messaggi piu' recenti dello stesso contatto: la chat si estende senza duplicati, il conteggio messaggi cresce del numero atteso, le statistiche si aggiornano.

### F7 - Export incrementale (opzionale)

**Prerequisito:** F4.

**Obiettivo:** dopo nuovi import Lite, esportare solo i media nuovi + un `core` aggiornato.

- Il `core` si riscrive intero (e' piccolo rispetto ai media).
- I nuovi volumi media proseguono la numerazione (`media-006`, ...) con lo stesso `archiveId`; lo stato (`archiveId`, ultimo indice, insieme dei media gia' esportati identificati da `file_path` di origine) vive in `ArchiveJobStore`.
- Il nuovo `core` referenzia sia i vecchi che i nuovi volumi.
- Dettagli da definire quando si arriva qui: dopo F6 i media nuovi vivono in cartelle `lite_chat_<ts>` e non in `lite_archive_*`.


### Follow-up decisi dopo P5 (2026-12-09)

Nati dalle domande del proprietario dopo la consegna di P1-P5. Ordine: prima il test reale F8 (P6), poi P6a, P6b (che e' F6 con le estensioni sopra) e P8. P7 NON va fatta.

**P6 - chiusura F8 (COMPLETATO).** Review, test e prova reale guidata completati. Report in [archive_f8_device_test_report.md](archive_f8_device_test_report.md).

**P6a - Cancellazione completa di una chat Lite (COMPLETATO)** (decisione "Eliminazione chat Lite").
- `deleteChat` diventa una cancellazione completa. In una transazione: `message_media`, `addon_message_media`, `message_system*` (per `message_row_id`), `message`, `call_log*` e `lite_call_metadata` della chat, `lite_chat_metadata`, `lite_chat_alias`, `chat`. Poi i JID di `jid`/`jid_map` non piu' referenziati da nessuna chat, messaggio o chiamata, con le relative righe `wa_contacts`; gli avatar dei JID rimossi (mai `me.jpg`); le chiavi `chatId|jid` dei colori mittente; infine la cache (`notifyLiteChatDeleted`). Riusare l'elenco di tabelle di `ArchiveCoreFilter`.
- Media: cartelle `lite_chat_*` come oggi. Per `lite_archive_*`, dopo la transazione e per ogni archivio toccato, calcolare l'insieme delle voci ancora referenziate (`file_path` di `message_media` e `addon_message_media`). File fisici non referenziati: cancellati. ZIP `media/N.zip` con voci non referenziate: riscritto senza quelle voci in un file temporaneo nella stessa cartella (stessa compressione), poi rinomina atomica; spazio temporaneo pari a un volume. ZIP senza voci referenziate: cancellato. Cartella senza file: cancellata insieme alla riga `lite_archive` (P5 diventa un caso particolare). Una voce usata da piu' messaggi o chat resta finche' e' referenziata.
- Sicurezza: DB prima, file dopo. Se la compattazione fallisce il DB resta coerente e le voci inutilizzate vengono riprovate alla cancellazione o all'import successivo. Stesse guardie di `ArchiveMediaCleaner` (link simbolici, percorso sotto `lite_media`).
- Checklist aggiornata: la cancellazione di una chat non ultima conserva solo le voci `lite_archive_*` ancora referenziate.
- Test strumentati su chat ZIP/archivio, voci condivise, righe residue e volume compattato: completati.

**P6b - Riconoscimento per contenuto, alias, ZIP additivo (COMPLETATO).** E' l'implementazione di F6 con le "Estensioni decise il 2026-12-09". Test e collaudo device completati; non duplicare il lavoro.

**P7 - Merge di chat esistenti da ChatList. RAGIONATA, NON DA FARE per ora.** Decisione del proprietario (2026-12-09): non implementare senza una nuova decisione. Note conservate per quando servira':
- Idea: selezione multipla in ChatList, azione "Unisci chat", scelta della chat di destinazione (conserva JID e nome), anteprima (messaggi unici, duplicati scartati, media), scelta tra "tutto" e "senza allegati". La ricerca globale non deve restituire risultati doppi.
- Solo modalita' Lite: il DB Root e' di WhatsApp e non si scrive.
- Merge fisico e non "virtuale": tutti i DAO ragionano per `chat_row_id` (P3 lo ha reso piu' stretto); un merge solo di visualizzazione obbligherebbe a eliminare i duplicati in ogni query (statistiche, galleria, ricerca). Con merge fisico e duplicati scartati la ricerca globale non puo' dare doppioni.
- Dedup: chiave per id quando affidabile, altrimenti la chiave a contenuto di P6b (multi-insieme per minuto, `from_me`, testo). Messaggi senza testo: tipo, minuto, `from_me` e, se disponibile, `file_hash`. Duplicato con media da una parte sola: si tiene quello con media.
- "Senza allegati": ipotesi = sposta i messaggi e stacca i media (restano come messaggi multimediali nelle statistiche, spariscono dalla galleria, i file si liberano con P6a). Significato NON confermato (alternativa: lasciare fuori i messaggi multimediali).
- Da gestire: chiamate (`lite_call_metadata.chat_id`), alias delle chiavi di import, mittenti (nei 1-a-1 si unificano automaticamente; nei gruppi i JID da ZIP sono nomi e quelli Root sono JID veri: abbinamento per nome, il resto resta separato), avvisi per gruppo + 1-a-1 o JID diversi. Nessun annullamento nella prima versione: anteprima, conferma e consiglio di fare prima un export.
- Dipendenze: P6a e P6b. F6 ha gia' la voce "Unisci in..." per i ZIP: P7 e' un'altra operazione (chat gia' presenti tra loro).

**P8 - Import dal PC in streaming e riduzione del picco di spazio.** Prerequisito: test reale F8 concluso e documentato in `archive_f8_device_test_report.md` (commit `9b72beac`). Decisione del proprietario (2026-12-09): implementare solo l'opzione 3.
1. [ ] Guida SAF: importare il core, poi i media uno alla volta; l'utente elimina ogni sorgente. Picco = totale + un volume. Non implementata in P8.
2. [ ] Cancellazione guidata SAF: chiedere conferma dopo ogni volume riuscito e cancellare solo se il provider concede `FLAG_GRANT_WRITE_URI_PERMISSION` e `FLAG_SUPPORTS_DELETE`. Non implementata; supporto provider non verificato.
3. [x] Streaming PC: implementato. La schermata mostra gli archivi presenti nel ricevitore tramite `GET /api/v1/volumes`; `GET /api/v1/volumes/{archiveId}/{role}/{index}` serve i byte con `Range` sulla stessa sessione di pairing e sullo stesso `adb reverse` loopback. `PcArchiveTransferClient` verifica protocollo, `Content-Range`, dimensione e SHA-256; riprende la lettura dopo interruzioni con richieste `Range` (fino a tre tentativi senza progresso). Il ricevitore persiste l'hash gia' calcolato in ricezione; per file precedenti o metadati non validi ricalcola l'hash una volta. `ArchiveVolumeSource` (SAF o PC) e' usata da `ArchiveImporter`, `ArchiveCoreInstaller` e `ArchiveMediaInstaller`. Il telefono non salva il volume `.chatstat`; staging e controllo spazio restano attivi. Per un core sintetico da 16 MiB, il picco nei file app e' uguale al finale: 16,965,632 byte per un volume da 16,785,565 byte. Se la cartella avatar manca o e' vuota, l'installer riusa lo staging invece di copiarlo una seconda volta. `PROTOCOL_VERSION` passa a 2.
4. Trasferimento via rete locale: fuori scope in v1 (richiede TLS e abbinamento).

Verifiche P8 (2026-12-09): import reale di 2 volumi, media 2,368,731 byte e core 72,996 byte; SHA-256 corrispondenti. Su Lite: `PRAGMA integrity_check=ok`, 1 chat, 59 messaggi, 19 righe `message_media`, 1 contatto. Media ZIP: 15 entry, 2,365,549 byte, CRC OK. Nessun `.chatstat` in `filesDir`; `lite_media` occupa 2,327 KiB. Logcat filtrato: 0 righe.

Import PC completo su Samsung: 28 volumi media e 1 core, 14,317,766,453 byte sorgente. Database integri e conteggi sorgente/destinazione uguali per 675 chat, 1,153,277 messaggi, 44,981 righe media e 3,213 chiamate. Presenti tutti i 6,180 file media fisici e 28 ZIP; verificati CRC e metadati degli ZIP 1, 14 e 28 e SHA-256 di un file fisico per ciascuno. Spazio finale app: 14,155,502 KiB; picco non misurato.

Misura reale del core Root: `msgstore.db` 835,608,576 byte; core `.chatstat` 112,430,840 byte; conversione picco extra 537,112,576 byte; import picco extra 240,640,000 byte. La sorgente SAF era gia' nel cache prima della misura: il picco di import misura staging e installazione, non la copia del volume. Parita' Root/Lite: 22 metriche confrontate, 0 differenze, 262 chat.

Test sintetico media da 32 MiB: picco app-files entro 512 KiB sopra lo ZIP finale. Test core sintetico con avatar da 16 MiB: picco prima 33,742,848 byte; dopo l'ottimizzazione 16,965,632 byte, pari al finale, per un volume da 16,785,565 byte. La misura del picco di import multi-GB e' opzionale e non eseguita.

**Risposte verificate alle domande del 2026-12-08 (riassunto).** Chat con stesso nome: l'abbinamento usa JID e `import_key`, non il nome; con JID diversi nascono chat distinte con lo stesso titolo (per l'import da archivio non c'e' il suffisso "(2)"). Cancellazione chat: oggi non libera i media da archivio (T22, T23). Export per utenti Lite: implementato (`LiteCoreExporter`, sorgenti disponibili nella schermata), non verificato su un telefono Lite reale. Unione in chat esistente: implementata (P1, P2) con il limite T24. Import dal PC: implementato da P8 con streaming e verifica SHA-256.

---

## 6. Fuori scope

- Upload nativo verso Google Drive/Mega/Dropbox (richiederebbe rete, login e modifiche a privacy policy e Data Safety; vedi README, sezione 10).
- Ricevitore PC via USB/ADB se S4 non passa o non viene approvato. In quel caso, il PC resta una destinazione manuale per i volumi salvati su memoria condivisa.
- Ripristino di cache statistiche, indici parole, indice media.
- Riattivazione delle feature solo-Root (chiamate, milestone, trofeo "Risposta lampo") per capability dell'archivio.
- Garbage collection dei volumi `lite_archive_*` non piu' referenziati: spostata in F8.4 (2026-12-07).
- Esportazione delle impostazioni generali (AppPreferencesStore, ads, consensi).
- Chat cancellate o messaggi non presenti nel DB sorgente.
- Compatibilita' con formati di altre app.
- Merge di chat gia' presenti da ChatList (P7): ragionato il 2026-12-09, non pianificato. Note nella sezione "Follow-up".

---

## 7. Checklist di chiusura

La checklist separa i risultati confermati dai controlli ancora aperti. Le prove opzionali non bloccano la chiusura.

- [ ] Correggere l'import di volumi con soli media fisici su Android 9 e ripetere il test end-to-end.
- [ ] Decidere come trattare la possibile duplicazione delle chiamate globali senza `root_call_id` tra export Lite con ID diversi.
- [ ] F0 compilata (S1-S4) con i risultati reali e i limiti ancora aperti.
- [ ] Per ogni OS PC dichiarato supportato, testare export USB/ADB diretto o dichiarare la limitazione.
- [ ] Ricevitore PC distribuito come eseguibile per macOS (e per Windows solo se provato) con istruzioni chiare nell'app e nel ricevitore.
- [x] Schermata di export con fase "Preparazione dati core" e selezione chat con ricerca (lavori residui F4, R1 e R2).
- [ ] Tutte le fasi completate hanno i gate di sezione 0 verdi: `ktlintCheck`, `compileDebugKotlin`, `compileReleaseKotlin`, `testDebugUnitTest`.
- [x] Test di parita' F2 eseguito e documentato: 22 metriche Root/Lite confrontate, 0 differenze, 262 chat.
- [ ] Nessuna stringa hardcoded; tutte le locale `res/values-*` aggiornate.
- [x] Servizi `ArchiveExportService` / `ArchiveImportService` dichiarati nel manifest (`dataSync`).
- [x] La cancellazione di una chat non ultima conserva solo le voci `lite_archive_*` ancora referenziate; l'eliminazione dell'ultima chat richiama il reset Lite e rimuove `lite_media` (test strumentato isolato).
- [ ] Avvisi di cancellazione (T12) presenti.
- [x] F8: export di una sola chat e import additivo verificati su device; nessuna chat Lite persa; media orfani liberati ([archive_f8_device_test_report.md](archive_f8_device_test_report.md)).
- [x] README aggiornato: sezione Archivio ChatStat, privacy, roadmap e Modalita' Lite.
- [x] Il report seguente elenca limiti e prove non eseguite su device reale.
- [x] Test reale F8 guidato: report e conferma del proprietario (P6).
- [x] P6a: cancellazione completa di una chat Lite (righe, JID/contatti, voci media orfane anche nei ZIP condivisi).
- [x] P6b/F6: ZIP additivo, riconoscimento per contenuto, alias e guardia contro la sovrascrittura.
- [x] P8: streaming PC collaudato; staging del core Root misurato; test sintetici media/core superati.
- [ ] Opzionale: misurare il picco di spazio durante un import multi-GB.
- [ ] Opzionale: verificare disconnessione durante il core e interruzione manuale.

### Report di chiusura: stato e limiti

Il report riassume i risultati disponibili e distingue le verifiche non ancora eseguite.

- Export completo Redmi verso PC: 28 volumi media e 1 core; 364 controlli `verify_archive.py` superati.
- Import completo PC verso Samsung: database integri e conteggi sorgente/destinazione uguali per chat, messaggi, media e chiamate. Media verificati a campione, come descritto in P8.
- Merge chiamate: test strumentati su emulatori Android 9 e 16 superati. Non e' stato provato un re-export Lite reale dopo la correzione.
- Android 9: il test end-to-end di un volume contenente solo audio fallisce con `java.util.zip.ZipException: No entries`; lo stesso errore e' presente prima della correzione del merge.
- Chiamate globali: senza `root_call_id` affidabile, export Lite con ID archivio diversi possono duplicarle.
- Ricevitore: bundle macOS locale avviato senza Java di sistema; artefatto release macOS e Windows su PC reale non verificati.
- Prove opzionali non eseguite: disconnessione durante il core, interruzione manuale e misura del picco di import multi-GB. Il tentativo di disconnessione durante il core non e' riuscito perche' l'export era gia' terminato.
- Streaming PC: nessun volume sorgente `.chatstat` presente nei file dell'app dopo l'import completo. Il picco multi-GB resta non misurato.
