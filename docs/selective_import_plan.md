# Piano di Sviluppo - Import Selettivo Archivio ChatStat (rev. 2)

> Base di verifica: repo `luigiscialpi/WhatStat`, commit `8f55c04b` (`feat(archive): allow cancelling phone export and import with full cleanup`).
> Questa revisione sostituisce la rev. 1 dopo il confronto con il codice. Le sezioni 3 e 4 elencano le decisioni prese e il perimetro della v1.
> Regole di lavoro: nessun commit/push automatico. Ogni patch si prepara come diff/`git format-patch`, con il messaggio di commit proposto in questo documento (inglese, stile `feat(archive): ...`).

---

## 0. Cosa cambia rispetto alla rev. 1

| # | Rev. 1 | Rev. 2 | Motivo (verificato nel codice) |
|---|--------|--------|--------------------------------|
| 1 | `allowedEntriesByVolume: Map<Int, Set<String>>` ricavata da `parseLocalPath` | Un solo `Set<String>` globale. `volumeIndex` e' opzionale nel parser | `ArchivePaths.localPathFor` per i media fisici (mp4, 3gp, mov, m4v, opus, aac, mp3, m4a, wav) produce `lite_archive_<id>/files/<entry>`: il volume non c'e' nel path. Gli entry name sono unici su tutto l'archivio (`allocateEntryName` usa un set globale) |
| 2 | "Saltare i volumi non necessari" in generale | Un volume si salta solo se il set ammesso e' vuoto (caso "solo messaggi") | `VolumePlanner` riempie i volumi in ordine chat/messaggio, quindi mescolano tipi. Il volume e' letto in sequenza (`ZipInputStream` sopra lo stream decifrato): il filtro per entry risparmia scrittura su disco, non download ne' decifratura |
| 3 | Fase 2.2: filtrare il core in modalita' sostituzione (`replaceExistingLite = true`) | Rimossa. Resta solo un guard | `ArchiveImportViewModel.importGroup` passa sempre `replaceExistingLite = false`: la modalita' non e' raggiungibile da UI. "Sostituisci" nel piano e' l'azione per chat `REPLACE` (additiva), cosa diversa |
| 4 | UI di selezione agganciata al resolver dei conflitti | Nuovo resolver e nuovo stato `AwaitingImportSelection`, sempre invocato in modalita' personalizzata | `ArchiveAdditiveImporter.resolveDecisions` esce subito se `conflicts.isEmpty()`; `ArchiveImportDecisions.resolve` lancia eccezione se riceve scelte per chat senza conflitto |
| 5 | SKIP = "chat non importata" | Con selezione parziale, anche contatti, avatar e chiamate senza chat sono limitati alle chat accettate | Oggi `mergeContacts`, `buildMergedAvatarDirectory` e `includeUnownedCalls` ignorano gli SKIP |
| 6 | Selezione anche per import di soli volumi media (`core == null`) | Rinviata. Bottone nascosto se `core == null` | Richiede il merge dello ZIP di volume (vedi punto 7). Completare in seguito = reimportare l'archivio con `Unisci` (P6) |
| 7 | "Non installare ZIP vuoto" | Solo con filtro attivo; `ZipOutputStream` creato in modo lazy; guard (P2) poi merge con rollback (P6) per ZIP gia' esistente | `installStagedFiles` sostituisce `media/<idx>.zip` con `Os.rename`: un secondo import filtrato dello stesso volume perderebbe le entry del primo |
| 8 | `ArchiveImportSelectionTest` in `src/test` | Logica pura in `src/test`, parti SQLite in `src/androidTest` | Tutti i test che aprono database archivio sono `androidTest` |
| 9 | `allSelected` come campo del modello | Derivato (`selectedChatIds == tutte` e `mediaTypes == tutti`) | Evita stati incoerenti |
| 10 | Chip media, ricerca chat e Tutte/Nessuna da scrivere | Riuso di `normalizeChatSearchText`, `applyChatSelection`, `mediaTypeLabel` e stringhe `archive_export_media_*` | Gia' presenti nel flusso export (`ArchiveChatFilter.kt`, `ArchiveExportSections.kt`) |
| 11 | Azzerare `file_path` degli esclusi (confermato) | Confermato, con motivazione esplicita | `AnalyticsRepository.isLiteMediaAvailable` per i path `zip://` controlla solo che lo ZIP esista, non l'entry: un path lasciato "pendente" verso uno ZIP parziale risulterebbe disponibile e darebbe miniature rotte. E' anche la convenzione di `ArchiveExporter.rewriteMediaPaths` |

---

## 1. Obiettivo

Durante il ripristino di un archivio `.chatstat` (da telefono e da PC) l'utente sceglie tra:

- **Importa tutto**: comportamento attuale, invariato (stessi passi, stessi test di regressione).
- **Scegli cosa importare**:
  - quali **chat** importare (tutte o un sottoinsieme). Per le chat gia' presenti sul dispositivo restano le azioni `Salta`, `Unisci`, `Sostituisci`, `Chat distinta`;
  - quali **tipi di media** includere (`Immagini`, `Video`, `Audio`, `Altri file`; nessuno = solo messaggi).

---

## 2. Fatti verificati nel codice (base del piano)

1. Il formato `.chatstat` non va modificato (`ArchiveHeader`, `ArchiveManifest`, `pc-receiver`). `ArchiveExporter.rewriteMediaPaths` scrive nel core i path di `ArchivePaths.localPathFor` per `message_media` e `addon_message_media`, e azzera quelli non impacchettati (`file_path = ''`).
2. `ArchiveImporter.importGroup` prepara e valida il core prima dei media e lo committa dopo (`commitPreparedCore` / `commitPrepared`). Il rollback (`rollbackMediaFiles`) lavora su `installedMediaFiles`.
3. `message_media` non ha `chat_row_id` (join via `message`); `addon_message_media` si'. Chiavi di riga: `message_row_id` (PK) per `message_media`, `_id` per `addon_message_media`.
4. `ArchiveMediaType` esiste gia' (`ArchiveMediaPlan.kt`), come `ArchiveMediaPlanBuilder.mediaType(MediaStat)` (mime prima, poi estensione). `ArchiveMediaPlanner` lo usa per il filtro in export.
5. `decodeLiteZipMediaUri` (`ArchiveMediaPath.kt`) decodifica gia' i path `zip://...|entry` con `URLDecoder`: e' l'inverso corretto di `encodeZipEntryName` (`%25`, `%2B`) e va riusato, non reimplementato.
6. `ArchiveMessageMerger.copyMedia` aggiorna `file_path` esistente solo se vuoto (`COALESCE(file_path,'') = ''`) e solo con valori sorgente non vuoti. Quindi, in `Unisci`, azzerare un path nello staging sorgente non cancella mai un path valido gia' presente sul dispositivo.
7. `ArchiveDatabaseMerger.validateDecisions` richiede una decisione per ogni chat sorgente: le chat escluse devono ricevere `SKIP`, non essere omesse.
8. `ArchiveChatMergePlanner` propone `MERGE` solo con `exactAccountMatches.size == 1`; `accountKey` oggi e' sempre `null`: in pratica per chat gia' presenti il default e' `SKIP` e `Unisci` va scelto a mano.
9. Il servizio (`ArchiveImportService`) gira in foreground e gia' sospende il job in `ArchiveImportStatus.awaitDecisions`; lo stesso schema vale per PC e telefono.
10. `values-id` e `values-in` sono due cartelle con contenuto identico (778 righe): le `strings.xml` da aggiornare sono 13.

---

## 3. Decisioni di design

**D1 - Filtro media = `Set<String>` globale di entry name.** `ArchiveMediaFilter(allowedEntryNames: Set<String>, estimatedBytes: Long)`. `ArchivePaths.parseLocalPath` restituisce `volumeIndex` solo per i path `zip://`; per i fisici `null`.

**D2 - Percorso rapido.** "Importa tutto" non crea filtro (`allowedEntryNames = null`) e non invoca nessun resolver nuovo. Nessuna modifica al comportamento esistente.

**D3 - Azzeramento `file_path`.** Nello staging del core (copia `prepared.msgstoreDb`), per le sole chat accettate, si azzera `file_path` delle righe con prefisso dell'archivio il cui tipo non e' in `mediaTypes`. Le righe senza prefisso dell'archivio non si toccano. Il set ammesso si ricava solo dalle righe rimaste: un'entry e' estratta se almeno una riga che la usa e' rimasta.

**D4 - Completare in seguito.** Si reimporta lo stesso archivio scegliendo `Unisci` per le chat: il merge riempie solo i `file_path` vuoti (fatto 6). Richiede il merge dello ZIP di volume (P6). Fino a P6, un import filtrato su un volume il cui `media/<idx>.zip` esiste gia' fallisce subito con errore chiaro (guard), non perde dati.

**D5 - Selezione parziale.** "Parziale" = in modalita' personalizzata almeno una chat dell'archivio ha azione finale `SKIP`. In questo caso:
- `mergeContacts` importa solo i contatti i cui `jid` compaiono nelle chat accettate (jid della chat + mittenti dei suoi messaggi);
- gli avatar nello staging (`prepared.stagedAvatars`) vengono potati ai soli jid ammessi (e al file del proprietario);
- `includeUnownedCalls = false`;
- badge e override colori mittente restano globali (dati utente, non di chat): documentarlo.
In modalita' personalizzata senza chat escluse (solo filtro media) il comportamento dei dati non-media resta quello completo.

**D6 - Modalita' sostituzione.** `replaceExistingLite = true` con selezione personalizzata non e' supportata: `require(...)` in `importGroup`.

**D7 - Risultato.** `ArchiveImportResult` distingue i volumi saltati per scelta (`skippedMediaVolumeIndices`) dai volumi davvero mancanti. `missingMediaVolumeIndices` esclude i saltati.

**D8 - Spazio disco.** `ArchiveStorageGuard.requireSpace` usa `min(volume.sizeBytes, estimatedBytes)` con filtro attivo. Il controllo per chunk in `copyEntry` resta.

---

## 4. Perimetro v1

**Dentro:** selezione chat + tipi media in modalita' additiva, da telefono e da PC; rollback completo; dialog di selezione; stringhe in 13 file; test; documentazione; (P6) merge ZIP per completare in seguito.

**Fuori (esplicito):** selezione per import di soli volumi media (`core == null`); modalita' sostituzione; filtri per intervallo di date o per mittente; modifiche al formato archivio o al `pc-receiver`; stima per volume del download (non calcolabile per i media fisici senza cambiare formato).

---

## 5. Piano di patch

Ogni patch compila da sola, e' revertibile e non cambia il comportamento di "Importa tutto". Ordine consigliato P1 -> P7. Dopo ogni patch:

```bash
./gradlew ktlintCheck :app:compileDebugKotlin :app:compileReleaseKotlin
./gradlew :app:testDebugUnitTest            # o --tests "*NomeTest"
./gradlew :app:connectedDebugAndroidTest    # solo se la patch tocca androidTest
```

Convenzioni da `AGENTS.md`: import in ordine lessicografico e senza wildcard, niente nomi fully-qualified inline, nessuna stringa hardcoded in Kotlin/Compose, file piccoli e separati (`ArchiveAdditiveImporter.kt` e' gia' 543 righe: la logica nuova va in file nuovi), niente query pesanti sul main thread.

---

### P1 - Fondamenta pure: classificatore media e parser dei path

**File**
- NUOVO `data/archive/ArchiveMediaClassifier.kt`
- `data/archive/ArchiveMediaPlan.kt`
- `data/archive/ArchivePaths.kt`

**Attivita**
1. `internal fun classifyMediaType(mimeType: String?, pathOrEntryName: String): ArchiveMediaType`. Sposta qui `IMAGE_EXTENSIONS`, `VIDEO_EXTENSIONS`, `AUDIO_EXTENSIONS`. Regola identica all'attuale: mime `image/`, `video/`, `audio/` prima, poi estensione (minuscola, sull'ultimo segmento), altrimenti `OTHER`. `mimeType == null` equivale a stringa vuota.
2. `ArchiveMediaPlanBuilder.mediaType(media)` diventa `classifyMediaType(media.mimeType, media.filePath)`. Nessun cambio di comportamento (`ArchiveMediaPlanBuilderTest` resta verde).
3. In `ArchivePaths`:
   ```kotlin
   data class ArchiveLocalMediaTarget(val volumeIndex: Int?, val entryName: String)
   fun parseLocalPath(archiveId: UUID, localPath: String): ArchiveLocalMediaTarget?
   ```
   - `zip://lite_archive_<id>/media/<n>.zip|<entry>`: usa `decodeLiteZipMediaUri`, verifica che `archivePath == "lite_archive_<id>/media/<n>.zip"` con `n > 0` e ricava `volumeIndex = n`.
   - `lite_archive_<id>/files/<entry>`: `entryName` letto cosi' com'e' (nessuna decodifica: `localPathFor` non codifica i fisici), `volumeIndex = null`.
   - Qualsiasi altro path, altro `archiveId`, entry non valida (stesse regole di `validateEntryName`, ma restituendo `null` invece di lanciare) -> `null`.
   - Invariante: per ogni entry valida `parseLocalPath(id, localPathFor(id, v, e))` ha `entryName == e` e `volumeIndex == v` solo se non fisica, `null` altrimenti.

**Test (`src/test`)**
- `ArchivePathsTest`: roundtrip per entry con spazio, `%`, `+`, `%2B` letterale, `a+b%.jpg`, caratteri non ASCII, sottocartelle; fisico vs zip; `archiveId` diverso -> `null`; path di altre forme (`""`, assoluti, `..`) -> `null`.
- NUOVO `ArchiveMediaClassifierTest`: mime vince su estensione; mime `null`/vuoto -> estensione; estensioni maiuscole; `.webp` sticker -> `IMAGE`; `.mkv`/`.avi`/`.webm` -> `VIDEO`; `.ogg` -> `AUDIO`; sconosciuto -> `OTHER`; parita' con `mediaType(MediaStat)` su un campione.

**Commit proposto**
```
refactor(archive): extract media type classifier and local path parser
```

---

### P2 - Filtro per entry in `ArchiveMediaInstaller`

**File**
- `data/archive/ArchiveMediaInstaller.kt`

**Attivita**
1. `importVolumeTracked(volume, passphrase, allowedEntryNames: Set<String>? = null, expectedBytes: Long? = null, onProgress)`. Con `null` il comportamento resta identico (compreso l'eventuale ZIP vuoto per volumi di soli file fisici).
2. Nel loop, il filtro va **dopo** `normalizedEntryName`, `validateEntryPath`, contatore entry e `seenEntries` (volumi malformati o con duplicati restano rifiutati anche se l'entry e' esclusa) e dopo il caso `isDirectory`:
   ```kotlin
   if (allowedEntryNames != null && entryName !in allowedEntryNames) {
       archiveZip.closeEntry()
       continue
   }
   ```
3. Con filtro attivo: `ZipOutputStream` creato in modo lazy alla prima entry non fisica scritta; se nessuna entry e' stata scritta, `stagedZip` non viene installato (niente `media/<idx>.zip` vuoto). `installStagedFiles` accetta `stagedZip: File?`.
4. Guard (rimosso in P6): con filtro attivo, se `media/<idx>.zip` esiste gia' per quell'archivio, lancia `IOException` all'inizio, prima di leggere il flusso.
5. Spazio: `requireSpace` con `expectedBytes` (D8).

**Test (`src/androidTest`, `ArchiveMediaInstallerTest`)**
- filtro attivo: file fisico escluso non su disco; entry zip esclusa non in `media/<idx>.zip`; entry ammesse presenti con `lastModified` preservato.
- nessuna entry zip ammessa -> nessun `media/<idx>.zip`; `installed` contiene solo i file fisici nuovi.
- entry esclusa con nome duplicato o path non valido -> `InvalidArchiveFile`.
- filtro `null` -> output identico a prima (regressione).
- guard: filtro + ZIP gia' presente -> `IOException`, nessun file modificato.

**Commit proposto**
```
feat(archive): filter media entries during volume extraction
```

---

### P3 - Selezione nel core additivo (nessuna UI)

**File**
- NUOVO `data/archive/ArchiveImportSelectionModels.kt`
- NUOVO `data/archive/ArchiveChatLabels.kt` (estrazione di `readChatLabels`, `readMessageStats`, `readContactNames`, `chatTitle` oggi `private` in `ArchiveAdditiveImporter`, per riuso senza duplicare)
- NUOVO `data/archive/ArchiveImportCatalog.kt`
- NUOVO `data/archive/ArchiveImportMediaSelector.kt`
- NUOVO `data/archive/ArchiveImportScope.kt` (potatura contatti/avatar/chiamate, D5)
- `data/archive/ArchiveImportDecisions.kt`
- `data/archive/ArchiveAdditiveImporter.kt`

**Modelli**
```kotlin
data class ArchiveImportMediaStat(val count: Int, val bytes: Long)

data class ArchiveImportChatEntry(
    val incomingChatId: Long,
    val title: String?,
    val messageCount: Long,
    val firstTimestampMs: Long?,
    val lastTimestampMs: Long?,
    val mediaStats: Map<ArchiveMediaType, ArchiveImportMediaStat>,
    val conflict: ArchiveImportChatConflict?,   // null = chat nuova
)

data class ArchiveImportSelectionPrompt(
    val archiveId: UUID,
    val chats: List<ArchiveImportChatEntry>,
    val hasMediaVolumes: Boolean,
)

data class ArchiveImportSelection(
    val selectedChatIds: Set<Long>,
    val mediaTypes: Set<ArchiveMediaType>,
    val conflictDecisions: List<ArchiveImportChatDecision>,
)

typealias ArchiveImportSelectionResolver =
    suspend (ArchiveImportSelectionPrompt) -> ArchiveImportSelection?   // null = annulla
```
`ArchiveImportPrompt` e `ArchiveChatDecisionResolver` restano invariati (percorso rapido).

**`ArchiveImportCatalog`**
- Legge dallo staging (`prepared.msgstoreDb`, `prepared.waDb`) titoli, conteggi e intervallo date di tutte le chat, e unisce i `ArchiveImportChatConflict` gia' calcolati da `describeConflicts`.
- Statistiche media per chat e tipo: righe di `message_media` (join `message`) e `addon_message_media` con prefisso `ArchivePaths.localPathPrefixes(archiveId)`, classificate con `classifyMediaType(mime, path)`. `count` = righe; `bytes` = somma di `file_size` su `file_path` distinti (le entry condivise non si contano due volte).
- Esegue su `Dispatchers.IO`; usa gli indici esistenti `idx_message_media_row`, `idx_addon_media_row`.

**`ArchiveImportDecisions.resolveSelection(plans, selection)`**
- Valida: `selectedChatIds` sottoinsieme delle chat sorgente; `conflictDecisions` solo per chat in conflitto e selezionate; nessun target ripetuto (riusa `requireTarget`); almeno una chat con azione finale diversa da `SKIP`, altrimenti `IOException`.
- Costruzione: `resolve(plans, scelteDelleSoleChatSelezionate)` e poi ogni chat non selezionata -> `ArchiveChatDecision(id, SKIP)` senza target. Le non in conflitto e selezionate restano `ADD`.

**`ArchiveImportMediaSelector.apply(...)`**
- Una transazione sullo staging `msgstore`: per le righe delle chat accettate con prefisso archivio, calcola tipo; se escluso -> `file_path = ''` (D3); se incluso -> `parseLocalPath` e aggiunge l'entry al set.
- Restituisce `ArchiveMediaFilter(allowedEntryNames, estimatedBytes)`; `estimatedBytes` = somma `file_size` delle entry ammesse (distinte).
- Righe con prefisso di altri archivi o path non parsabili: non toccate e non ammesse.

**`ArchiveAdditiveImporter`**
- `prepareWithDecisions(volume, passphrase, resolver, selectionResolver: ArchiveImportSelectionResolver? = null, onProgress)`.
  - `selectionResolver == null` -> flusso attuale, invariato.
  - `selectionResolver != null` -> **sempre** costruisce il prompt completo (anche senza conflitti), chiama il resolver, `null` -> `ArchiveImportCancelledException` con scarto dello staging; poi `resolveSelection`, `ArchiveImportMediaSelector.apply`, e (se parziale, D5) `ArchiveImportScope`.
- `PreparedAdditiveImport` guadagna `mediaFilter: ArchiveMediaFilter?` e `scope: ArchiveImportScope?`.
- `commit`: `mergeContacts(plan, allowedJids)`; avatar potati prima di `buildMergedAvatarDirectory`; `includeUnownedCalls = manifest.scope == ArchiveScope.ALL && scope?.restrictsToAcceptedChats != true`.
- Avatar: prima di implementare, verifica il naming reale dei file in `avatars/` (`LiteDbWriter.deleteRemovedAvatars` usa `<jid>.jpg`; confermare cosa contiene `<jid>`). Se non e' mappabile con certezza al `jid`, non potare gli avatar e documentarlo (vedi R2).

**Test**
- `src/test` (pure): `ArchiveImportDecisionsTest` -> `resolveSelection` (non selezionata = SKIP; selezionata senza conflitto = ADD; conflitto con Unisci/Sostituisci/Chat distinta; scelta per chat non selezionata -> errore; nessuna chat accettata -> errore; target ripetuto -> errore). `ArchiveImportSelectionStateTest` verra' in P5.
- `src/androidTest`: NUOVO `ArchiveImportSelectionTest` (catalogo: conteggi e byte per tipo, entry condivise contate una volta; selector: righe azzerate/ammesse, prefisso altro archivio ignorato, `addon_message_media` inclusa, path con `%`/`+`); `ArchiveAdditiveImporterTest` (resolver chiamato anche senza conflitti; annullo -> Lite invariato e staging pulito; contatti/avatar/chiamate senza chat esclusi con selezione parziale; invariati con sola selezione media).

**Commit proposto**
```
feat(archive): add selective core import with chat and media type filters
```

---

### P4 - Orchestrazione: importer, stato, servizio, ViewModel

**File**
- `data/archive/ArchiveImporter.kt`
- `data/archive/ArchiveImportModels.kt`
- `data/archive/ArchiveManifest.kt` (solo `missingMediaVolumeIndices`)
- `service/ArchiveImportService.kt`
- `ui/screen/archive/ArchiveImportViewModel.kt`

**Attivita**
1. `importGroup(group, replaceExistingLite, passphrase, resolveChatDecisions, selectionResolver: ArchiveImportSelectionResolver? = null, onProgress)`. Con `selectionResolver != null`: `require(!replaceExistingLite)` e `require(group.core != null)` (D6, perimetro v1).
2. Nel loop media: `val filter = preparedAdditive?.mediaFilter`. Se `filter != null && filter.allowedEntryNames.isEmpty()` -> il volume non viene aperto (zero download da PC), indice in `skippedMediaIndices`. Altrimenti `importVolumeTracked(volume, passphrase, filter?.allowedEntryNames, filter?.estimatedBytes)`.
3. Il commit del core resta alla fine, dopo i media; rollback e `finally` invariati (`installedMediaFiles` contiene solo cio' che e' stato davvero installato).
4. `ArchiveImportResult`: `skippedMediaVolumeIndices: List<Int> = emptyList()`, `mediaFilteredByUser: Boolean = false`; `missingMediaVolumeIndices = manifest?.missingMediaVolumeIndices(importedMediaIndices + skippedMediaIndices)`.
5. `ArchiveImportStatus`: `awaitSelection(prompt)`, `submitSelection(selection)`, `cancelSelection()`, nuovo stato `ArchiveImportJobState.AwaitingImportSelection(prompt)`. `reset()` e `cancelDecisions()` devono sbloccare anche l'attesa di selezione (nessun `Deferred` orfano).
6. Servizio: `EXTRA_CHOOSE_SELECTION` (boolean); se vero passa `selectionResolver` che pubblica la notifica di attesa e chiama `awaitSelection`. Gestione `ArchiveImportCancelledException` gia' presente.
7. ViewModel: `importGroup(group, passphrase, chooseSelection = false)`, `submitImportSelection(selection)`, `cancelImportSelection()`. Il passaggio a `Running(stage = CORE)` dopo l'invio ricalca `submitChatDecisions`.

**Test (`src/androidTest`, `ArchiveImporterEndToEndTest`)**
- Selettivo: 2 chat, scelta di 1 + sole immagini: 1 sola chat nel Lite, `photo.jpg` presente, `voice.opus` assente su disco, `file_path` vuoto per le righe audio della chat inclusa, contatti della chat esclusa assenti.
- "Solo messaggi": nessun volume media aperto (usa una `ArchiveVolumeSource` di test che conta `openInput`), `skippedMediaVolumeIndices` valorizzato, `missingMediaVolumeIndices` vuoto.
- Annullo nel dialog di selezione: Lite invariato, nessun file in `lite_media`.
- Annullo durante i media con filtro attivo: rollback completo, nessun residuo.
- Regressione: percorso rapido senza `selectionResolver` identico a prima (test esistenti verdi senza modifiche).
- Servizio: `ArchiveImportServiceTimeoutTest` resta verde; aggiungi un caso di attesa selezione se il test lo permette.

**Commit proposto**
```
feat(archive): wire selective import through importer, service and view model
```

---

### P5 - UI: bottone secondario, dialog di selezione, stringhe

**File**
- `ui/screen/archive/ArchiveImportScreen.kt`
- NUOVO `ui/screen/archive/ArchiveImportSelectionDialog.kt`
- NUOVO `ui/screen/archive/ArchiveImportSelectionState.kt` (stato puro, testabile)
- `ui/screen/archive/ArchiveImportChatsDialog.kt` (estrazione dei composable di scelta azione/target e di `initialChoice`, per riuso senza duplicare)
- `ui/screen/archive/ArchiveExportSections.kt` (estrarre `mediaTypeLabel` da `private` a `internal`, o spostarla in un file condiviso)
- `res/values*/strings.xml` (tutti i 13 file; `values-id` identico a `values-in`)

**Flusso**
1. `ArchiveImportGroupCard`:
   - bottone primario "Importa tutto" = flusso attuale (chiede input solo per passphrase e conflitti). Se si cambia l'etichetta oggi in uso, aggiornarla in tutti i 13 file;
   - bottone secondario "Scegli cosa importare..." visibile solo se `group.core != null` e `enabled`. `onImport(chooseSelection: Boolean)`; la richiesta passphrase per archivi cifrati resta identica per entrambi i bottoni.
2. In `ArchiveImportScreen`, sullo stato `AwaitingImportSelection` mostra `ArchiveImportSelectionDialog` (dialog a tutto schermo con `usePlatformDefaultWidth = false`; la lista chat e' una `LazyColumn`, gli archivi possono avere migliaia di chat).
3. Dialog:
   - **Tipi di media**: 4 `FilterChip` (`Immagini`, `Video`, `Audio`, `Altri file`), etichette dal `mediaTypeLabel` dell'export. Ogni chip mostra il conteggio sulle chat selezionate (es. `Video (14)`). Chip a 0 disabilitato. Nessun chip attivo = solo messaggi. Sezione nascosta se `hasMediaVolumes == false`. Nota "stima sull'intero archivio" (vedi R4).
   - **Chat**: campo di ricerca (`normalizeChatSearchText`), `Tutte` / `Nessuna` (`applyChatSelection` sulle chat visibili), righe con checkbox, titolo, numero messaggi, intervallo date. `filterArchiveChats` e' legato a `ChatListItem`: o si generalizza con un'interfaccia minima o si scrive un filtro dedicato per `ArchiveImportChatEntry`.
   - **Chat gia' presenti** (`conflict != null`): badge "Gia' presente" e selettore azione (`Salta`, `Unisci`, `Sostituisci`, `Chat distinta`) espandibile alla spunta, con i target candidati come nel dialog esistente.
   - Riepilogo: numero di chat e stima media (`estimatedBytes`) in formato leggibile.
   - Bottoni: `Annulla` (-> `cancelImportSelection`, nessuna modifica) e `Avvia importazione`.
4. Regole di stato (in `ArchiveImportSelectionState`, pura):
   - selezione iniziale: tutte le chat nuove spuntate, tutti i tipi media attivi, chat in conflitto non spuntate;
   - spuntare una chat in conflitto non pre-seleziona un'azione: `Unisci`, `Sostituisci` e `Chat distinta` restano scelte esplicite, come nel dialog attuale;
   - `Avvia importazione` abilitato solo se almeno una chat e' spuntata e ogni chat in conflitto spuntata ha un'azione valida (target incluso per `Unisci`/`Sostituisci`, nessun target ripetuto);
   - `toSelection()` produce `ArchiveImportSelection`; le chat con azione `Salta` equivalgono a non selezionate.
5. Accessibilita': `contentDescription` su checkbox e chip, ordine di focus coerente, ruolo `Role.Checkbox`.

**Stringhe nuove** (prefisso `archive_import_select_`): bottone secondario, titolo dialog, titolo sezione media, hint "solo messaggi", titolo sezione chat, hint ricerca, `Tutte`, `Nessuna`, badge "Gia' presente", riepilogo (usa `plurals` per il numero di chat), `Avvia importazione`, `Annulla`, hint "seleziona almeno una chat", nota stima, messaggio risultato "volumi media ignorati per scelta" (collegato a D7). Tradurre in tutte le lingue; `values-id` copia di `values-in`.

**Test**
- `src/test`: `ArchiveImportSelectionStateTest` (selezione iniziale, Tutte/Nessuna con filtro attivo, conteggi dinamici per tipo sulle chat selezionate, `canStart`, conflitti senza azione, target ripetuto, `toSelection()`).
- Verifica manuale: schermate in tema chiaro/scuro, font grandi, lista con 2000+ chat senza jank.

**Commit proposto**
```
feat(archive): add selective import dialog with chat and media type choices
```

---

### P6 - Merge dello ZIP di volume (completare in seguito)

**File**
- `data/archive/ArchiveMediaInstaller.kt`
- `data/archive/ArchiveImporter.kt`
- (se necessario) `data/archive/ArchiveMediaCleaner.kt`

**Attivita**
1. Rimuovi il guard di P2. Con filtro attivo e `media/<idx>.zip` gia' esistente: costruisci nello staging uno ZIP unione (prima le entry esistenti non presenti tra quelle nuove, poi le nuove; stesso livello 0 e `time` preservato) e sostituiscilo con `Os.rename`.
2. Prima della sostituzione sposta l'ZIP originale in un backup (`<archiveRoot>/.chatstat-backup-<uuid>/media/<idx>.zip`).
3. L'installer restituisce un risultato esplicito (file creati + file sostituiti con relativo backup). `importVolumeTracked` mantiene la firma `List<File>` per i chiamanti/test esistenti, delegando al nuovo metodo.
4. `ArchiveImporter`: in rollback ripristina i backup (rename inverso) ed elimina i file creati; a commit eseguito elimina i backup. Entrambi nel blocco `withContext(NonCancellable)`.
5. Residui dopo un crash: verifica come vengono gestite oggi le cartelle `.chatstat-import-*` e tratta `.chatstat-backup-*` allo stesso modo (o aggiungi la pulizia in `ArchiveMediaCleaner`).

**Test (`src/androidTest`)**
- merge: le entry vecchie restano leggibili, quelle nuove si aggiungono, un'entry presente in entrambe usa la nuova.
- rollback: ZIP originale ripristinato byte-identico; nessun backup residuo.
- commit: nessun backup residuo.
- end-to-end "completare in seguito": import selettivo solo immagini, poi reimport dello stesso archivio con `Unisci` e solo video -> i `file_path` dei video si riempiono, quelli delle immagini restano invariati, ZIP contiene entrambe le serie, i video fisici sono presenti.

**Commit proposto**
```
feat(archive): merge media volume ZIPs when completing a selective import
```

---

### P7 - Documentazione e verifica su dispositivo

**File**
- `README.md`, sezione 18, paragrafo "Archivio ChatStat: export e ripristino" (bullet "Ripristina da archivio")
- `docs/Archive Export/archive_export_plan.md` (nuova sezione "Import selettivo")
- `docs/Archive Export/archive_export_device_tests.md` (nuovi casi)

**Contenuto**
- "Importa tutto" vs "Scegli cosa importare"; media tipi disponibili; cosa significa "solo messaggi".
- Limiti v1: nessuna selezione per import di soli volumi media; conteggi riferiti all'intero archivio; badge e colori mittente restano globali; avatar (se non potati, R2); come completare in seguito (reimport con `Unisci`).
- Comportamento con selezione parziale su contatti, avatar e chiamate senza chat (D5).
- Annullo: dal dialog (nessuna modifica) e durante i media (rollback completo).

**Casi di test su dispositivo fisico** (`./bootstrap_project.sh`)
1. Telefono, archivio senza conflitti: personalizza 1 chat su N + solo immagini.
2. Telefono, archivio con chat gia' presenti: `Unisci`, `Sostituisci`, `Chat distinta`, `Salta`.
3. PC, "solo messaggi": nel log del ricevitore non compaiono `GET` dei volumi media.
4. PC, filtro per tipo: il download dei volumi continua a essere completo (atteso: risparmio solo su disco).
5. Annullo nel dialog; annullo da notifica durante i media.
6. Archivio cifrato con passphrase, percorso personalizzato.
7. Completare in seguito: reimport con `Unisci` (richiede P6).
8. Spazio quasi pieno: il controllo usa la stima filtrata.
9. Percorso rapido "Importa tutto": nessuna regressione.

**Commit proposto**
```
docs(archive): document selective import and add device test cases
```

---

## 6. Rischi e punti aperti

- **R1 - P6 e' la parte piu' delicata** (sostituzione di un file esistente con rollback). Tenerla in una patch separata e con test end-to-end dedicato. Se slitta, la v1 resta consistente grazie al guard di P2.
- **R2 - Naming degli avatar.** `LiteDbWriter.deleteRemovedAvatars` usa `<jid>.jpg`, ma non e' verificato che `<jid>` coincida con `jid.raw_string` o con la forma `numero@...` negli archivi. Verificarlo in P3; in caso di dubbio non potare gli avatar e documentarlo.
- **R3 - Costo del catalogo su archivi grandi.** Una scansione delle righe media in Kotlin (classificazione mime/estensione) su centinaia di migliaia di righe: iterare con cursore, su IO, in fase `CORE` con progresso indeterminato. Se serve, pre-aggregare in SQL per `chat_row_id` e `mime_type` e classificare solo le coppie distinte.
- **R4 - Conteggi riferiti all'intero archivio.** Se l'utente seleziona solo alcuni volumi media, i conteggi sovrastimano. Nota in UI; `hasMediaVolumes` nasconde la sezione se non ci sono volumi media selezionati.
- **R5 - Attesa utente nel servizio foreground e sessione PC.** Lo schema e' lo stesso di `awaitDecisions`. Verificare su dispositivo (caso 3 e 4) che il ricevitore PC resti disponibile mentre l'utente sceglie e che `onTimeout` gestisca correttamente l'attesa.
- **R6 - Stessa entry con tipi diversi in righe diverse** (rara): la regola e' per riga; l'entry viene estratta se resta almeno una riga che la usa, le altre righe sono azzerate (D3).
- **R7 - Chat in conflitto con account non verificato.** Il default resta `Salta`; il dialog non deve far sembrare `Unisci` un'azione automatica.

---

## 7. Riepilogo patch e commit

| Patch | Contenuto | Commit proposto |
|-------|-----------|-----------------|
| P1 | classificatore media + `parseLocalPath` | `refactor(archive): extract media type classifier and local path parser` |
| P2 | filtro per entry nell'installer | `feat(archive): filter media entries during volume extraction` |
| P3 | selezione nel core additivo | `feat(archive): add selective core import with chat and media type filters` |
| P4 | importer, stato, servizio, ViewModel | `feat(archive): wire selective import through importer, service and view model` |
| P5 | UI + stringhe (13 file) | `feat(archive): add selective import dialog with chat and media type choices` |
| P6 | merge ZIP e completamento in seguito | `feat(archive): merge media volume ZIPs when completing a selective import` |
| P7 | README + docs + casi di test | `docs(archive): document selective import and add device test cases` |

## 8. Checklist finale prima di chiudere

- [ ] `./gradlew ktlintCheck`
- [ ] `./gradlew :app:compileDebugKotlin :app:compileReleaseKotlin`
- [ ] `./gradlew :app:testDebugUnitTest`
- [ ] `./gradlew :app:connectedDebugAndroidTest` (almeno i test `Archive*`)
- [ ] 13 `strings.xml` aggiornati; `values-id` uguale a `values-in`
- [ ] Nessuna stringa hardcoded, nessun import wildcard, nessun nome fully-qualified inline
- [ ] README sez. 18 e `docs/Archive Export/*` aggiornati
- [ ] Casi di test su dispositivo fisico eseguiti (telefono e PC)
- [ ] Percorso "Importa tutto" verificato senza regressioni