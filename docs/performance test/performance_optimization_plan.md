# WhatStat / ChatStat - Piano di ottimizzazione prestazioni (DB grandi)

Data: 2026-11-27 (aggiornato 2026-12-10 per report Fase 5; misure Redmi M1-M3 e ottimizzazione avatar aggiornate il 2026-12-04; precedente 2026-12-03 per patch 4.3, C-8 Release e C-9)
Stato: FASI 0-2 COMPLETATE; FASE 3 SOSPESA/NON PRIORITARIA; FASE 4 CORE COMPLETATA (passi 4.0-4.3, C-7/C-8/C-9, Livello D e check finali). 4.5 resta bloccata dalla decisione UI D10; 4.6 non aperta secondo D11. Patch 4.1: A-9 e check manuale debounce su Redmi Note 9 Pro con DB Root reale (`1.145.075` messaggi) passano. Patch 4.2: A-10, C-7, ktlint, compilazioni Debug/Release e test JVM passano. Patch 4.3: B-5, B-6, parita' Android S (`5` test) e indici Root/Lite passano; sistemata ABI R8 in `app/proguard-android-test-target.pro` (`ed0c40ff`) e misurato C-8 Release R8 su Redmi Note 9 Pro (`getMediaFilesSmall` `4` ms, `getMediaStatsSmall` `4` ms, `getLinkStatsBySenderSmall` `14` ms; baseline 4.0 Release era su Samsung SM-A366B). C-9 misurato su Root reale (`1.152.163` messaggi): le soglie end-to-end ed exact match passano; la ricerca substring DAO resta a circa 1,4 s. Fase 0 completata secondo i criteri espliciti; cache fredda controllata non misurata. C-2 confrontato con `origin/master` precedente a entrambe le fasi, non con uno snapshot tra Fase 1 e Fase 2. Patch 1.1-1.6 e 2.1-2.6 implementate. Fase 1: test A/C lessicali, C-3 e C-6 passano; soglie lessicali a 1 e 3 worker raggiunte con il percorso baseline. Il confronto di apertura Dashboard da cache e' nella sezione 8, con i limiti della strumentazione indicati. Fase 2 A-6/A-7, B-1..B-4 e C-2 passano; C-1 verifica i golden legacy S/M dopo la rimozione DAO. D4, D5 e D8 decise; D6 (Fase 3) rimandata fuori da quel merge e rivalutata come sospesa il 2026-12-02. Livello D completato per le voci eseguite su Redmi con DB reale (`1.144.844` messaggi): parita' 0 differenze (`global_stats_v5`, `global_slow_v4`, chat 80, `senderBreakdown` 172 barre), "Per Persona" chiuso come non riprodotto, analisi lessicale e chiusura forzata OK, anomalia Dashboard chiarita (immagini sticker Root pre-esistente fuori ambito), Lite stesso ZIP riuscito; non eseguiti a rischio basso (intervallo personalizzato, grafici/tooltip, rinomina/eliminazione Lite). Build type di misura rimossi dal repo; casi limite coperti da test JVM (`ba50c046`).
Riferimento codice Fasi 0-2 (storico): branch `master`, commit `0e05756` (package `com.whatstats`).
Riferimento codice Fase 4 (corrente): branch `chatstat`, commit `a899f8af` (package `it.luigiscialpi.chatstat`).
Stato Fase 5 (2026-12-10): patch 5.0-5.2 implementate; A-11 e B-7 PASS; C-10 sintetico Root/Lite PASS su Samsung Android 17; C-10 su DB reale non eseguito. C-12 A/B Debug simmetrico su Redmi conferma la regressione delle query media globali a `c420d99e`; dopo approvazione, `getMediaCount` e `getLinkStats` globali ripristinate al piano `all_media`. Misure L post-rollback tornano ai tempi legacy o li migliorano; query `getLinkStats` per chat invariata.
Riferimento codice Fase 5: branch di partenza `perf-all`, commit `c420d99e`; patch 5.0-5.2 integrate in `master` nei commit `8480eb39`, `c063c02c`, `9f87509e`, `0b7ca8cf`.
Task o Jira: da associare.

Obiettivo: DB da circa 1M messaggi. Dashboard, ChatDetailScreen e "Analisi lessicale" sono state misurate su Redmi Note 9 Pro con DB WhatsApp reale. Le misure e i limiti Debug sono in sezione 8. La Fase 4 estende le ottimizzazioni a Radar Parole (`WordSearch`) e Media Gallery / Media & Link (`MediaStats` e query `all_media`). La Fase 5 riguarda le statistiche lente per mittente di ChatDetail, la coerenza dei suoi caricamenti e le misure mancanti.

Il documento e' scritto per un esecutore (AI o persona) che NON conosce il codice. La sezione 6 definisce i test che l'AI esegue dopo ogni fase.

## Indice

0. Regole per chi esegue
1. Obiettivo e perimetro
2. Decisioni
3. Fatti verificati e trappole
4. Baseline misurata
5. Piano di sviluppo (Fasi 0-5)
6. Piano di test
7. Fuori scope
8. Registro risultati
9. Checklist di chiusura

---

## 0. Regole per chi esegue

- Simbolo citato non trovato nel codice: FERMATI e chiedi. Non inventare alternative.
- Numeri di riga approssimativi (`~`). Cerca sempre per nome di simbolo.
- Una fase = una serie di patch piccole. Ogni patch: unified diff `git apply`-ready, provata con `git apply --check` su clone pulito. Consegna in sequenza, incrementale. Mai cumulativa su repo gia' patchata.
- Mai commit senza permesso esplicito. Commit in inglese.
- Solo ASCII. Niente emoji. Import in ordine lessicografico, niente wildcard, niente riferimenti fully-qualified inline. Stringhe utente solo in `strings.xml`.
- Dopo ogni task che tocca Kotlin, in ordine:
  1. `./gradlew ktlintFormat`
  2. `./gradlew ktlintCheck`
  3. `./gradlew :app:compileDebugKotlin :app:compileReleaseKotlin`
  4. `./gradlew :app:testDebugUnitTest`
- Niente query pesanti sul main thread.
- Output numerici INVARIATI. Non cambiare semantica mentre ottimizzi (sezione 2, D1).
- Mai modificare oracolo, golden o test per far passare un test (sezione 6.7).
- Mai marcare PASS un test non eseguito (sezione 6.7).
- Non toccare: `import` Lite (`LiteDbWriter.writeChat`), formato file indice `.gz`, chiavi DataStore (salvo Fase 3).

---

## 1. Obiettivo e perimetro

Ridurre i tempi di lettura. Nessun numero mostrato cambia.

Dentro (Fasi 1-2):
- Analisi lessicale (parole ed emoji), globale e per chat.
- Query delle distribuzioni (oraria, settimanale, giorno del mese, mese dell'anno, anno, trend mensile).
- Memoria usata durante l'analisi.
- Progress e cancellazione dell'analisi.

Dentro (Fase 4):
- Radar Parole (`WordSearchScreen` / `WordSearchViewModel` / `MessageDao.searchWordFrequency`, `searchWordMessages`, `AnalyticsRepository.getWordSuggestions`).
- Media Gallery e Media & Link (`MediaStatsViewModel`, `MediaGallerySheet`, `MessageDao.getMediaFiles`, `getMediaStats`, `getMediaCount`, `getLinkStats`, `getLinkStatsBySender`, opzionale `getTopDomains`).

Dentro (Fase 5):
- Statistiche lente per mittente di `ChatDetail` (`MessageDao.getMessageCountBySender`, `getConversationStartersBySender`, `getAverageResponseTime`, usate solo da `AnalyticsRepository.getSlowChatStats`).
- Coerenza dei caricamenti di `ChatDetailViewModel.loadChatStats`.
- Misure mancanti: A/B sullo stesso device per le query media globali della Fase 4, suddivisione dei tempi di `getActivityAggregates` e ablazione di `getSlowChatStats` (cosa e' davvero sul percorso critico).

Fuori: scrittura dell'import Lite. Gia' ottimizzata: transazione unica, prepared statement, indici creati dopo l'insert.

---

## 2. Decisioni

| ID | Argomento | Decisione | Stato |
|---|---|---|---|
| D1 | Semantica | Tutti gli output identici al codice attuale. Prova: sezione 6. | Decisa |
| D2 | File indice `.gz` e chiavi cache | Invariati in Fase 1, 2 e 4. Nessun bump di versione. | Decisa |
| D3 | Soglie di accettazione | Relative alla baseline misurata nello stesso ambiente. Mai assolute. | Decisa |
| D4 | Worker paralleli lessicale | 3. Il pool WAL di Android ha tipicamente 4 connessioni: ne resta 1 per la UI. Verificare su device che il valore regga. | Decisa |
| D5 | Parimerito nelle top-N parole/emoji | Conteggio decrescente, poi parola crescente. Oggi l'ordine dipende dall'ordine di inserzione nella mappa e con il parallelismo cambierebbe. Cambia l'ordine visibile dei parimerito rispetto a oggi: e' voluto. | Decisa |
| D6 | Pre-aggregazione (Fase 3) | Proposta: file SQLite separato `stats_agg_<ns>.db`, non tabelle dentro `msgstore.db`. Rivalutata il 2026-12-02: costi su disco, complessita' di migrazione/invalidazione e copertura solo parziale dei colli di bottiglia residui superano il beneficio attuale. | Sospesa (non prioritaria) |
| D7 | Librerie di test | Niente Robolectric, niente MockK. Logica pura in classi senza dipendenze Android, testate in JVM. | Proposta |
| D8 | Test a livello repository | `AnalyticsRepository` viene costruito esplicitamente nel test Android con dipendenze reali; niente `hilt-android-testing`. | Decisa |
| D9 | Rimozione `searchWordDirect` (Fase 4) | Rimuovere la prima chiamata `analyticsRepository.searchWordDirect` in `WordSearchViewModel.search()`. Il risultato finale resta identico (`searchWord` sovrascriveva comunque `_results`); scompare solo la lista intermedia con JID/numeri non risolti e si elimina il `catch` che inghiottiva `CancellationException`. | Decisa |
| D10 | Anteprima messaggi `WordSearch` (Fase 4) | Non aggiungere `LIMIT` SQL o paginazione DB in `searchWordMessages` senza approvazione del proprietario: `WordMessageSheet` mostra il totale `messages.size`, i rimanenti su "Carica altri" e il toggle di ordinamento. | Rimandata (serve decisione UI) |
| D11 | FTS / indici sottostringa `WordSearch` (Fase 4) | Non introdurre tabelle FTS o trigram nella prima iterazione della Fase 4. La ricerca default usa sottostringhe (`LIKE '%x%'`, es. `casa` trova anche `casale` e `incasato`), non coperte da FTS3/4 standard, e FTS5 trigram richiede SQLite >= 3.34 (non garantito su Android API 26-33). Valutare solo dopo misure reali C-9 sul telefono post 4.1-4.2. | Decisa |
| D12 | Streaming `getTopDomains` (Fase 4) | Opzionale e a bassa priorita' (patch 4.4): salva picco di memoria caricando i testi link in streaming, non migliora il tempo SQL. Richiede scelta sul calcolo di `onProgress` senza `texts.size`. | Proposta |
| D13 | Ordine nel passaggio unico per mittente (Fase 5) | Le righe si leggono con `ORDER BY timestamp, _id`. Le query legacy usano `OVER (ORDER BY timestamp)`: con `timestamp` uguale l'ordine e' indefinito, quindi `_id` non cambia un comportamento definito. L'oracolo usa la variante legacy `OVER (ORDER BY timestamp, _id)`. Ordine delle liste in uscita: conteggio decrescente, poi jid DECRESCENTE (e' l'ordine dei parimerito del legacy `GROUP BY ... ORDER BY count DESC` su SQLite 3.53, verificato su 3.200 confronti). Se C-10 mostra un ordine diverso sul SQLite di Android: FERMATI e chiedi (decisione di prodotto, come D5). | Proposta |
| D14 | `NULL` nel passaggio unico (Fase 5) | Replicare la semantica SQL di `LAG`: `timestamp` o `from_me` `NULL` non generano risposte e la riga successiva vede un "precedente" `NULL`. Nessun filtro `timestamp > 0` (le query legacy non lo applicano). | Proposta |
| D15 | Window function (Fase 5) | Il nuovo codice delle statistiche per mittente non usa `LAG` ne' `OVER`: funziona anche con SQLite < 3.25 (Android 8-10, 3.7.4). | Proposta |
| D16 | Caricamenti `ChatDetail` (Fase 5) | Un solo caricamento attivo per volta: `loadChatStats()` cancella il precedente. Un job annullato non scrive stato UI ne' errori. | Proposta |
| D17 | PRAGMA e pre-aggregazione (Fase 5) | Nessun PRAGMA sul DB Root e nessuna riapertura della Fase 3 senza misura A/B su device e ok del proprietario (patch 5.6-5.7). D6 resta sospesa. | Proposta |

---

## 3. Fatti verificati e trappole

Verificati leggendo il codice. Nota sul rename: nelle sottosezioni 3.1-3.4 i percorsi storici si riferiscono a `com/whatstats/`; sul codice attuale (branch `chatstat`, sottosezioni 3.5-3.6 e Fase 4) i file stanno sotto `app/src/main/java/it/luigiscialpi/chatstat/`.

### 3.1 Analisi lessicale

1. `data/db/dao/MessageDao.kt`, `buildLexicalDeltaStream` (~2525). Per ogni messaggio: `Calendar` + `String.format` per il mese, regex URL (`replaceAll`), regex di pulizia, `split`. Per ogni parola: regex di normalizzazione. Due update di mappa (globale e mensile) con boxing. Un solo thread.
2. Stessa tokenizzazione copiata in 5 punti: `getGlobalWordsAndEmojis` (~286), `getTopWords` (~694), `getWordsAndEmojis` (~829), `buildLexicalDeltaStream` (~2525), `buildWordFrequencyMap` (~2620).
3. `extractEmojis`, `stripSkinTone`, `isEmoji` sono `private` in `MessageDao`. `buildEmojiFrequencyMap` usa `android.util.Log`. Non testabili in JVM.
4. `getEmojiStatsBySender` (~908): carica TUTTI i testi della chat in `MutableMap<String, MutableList<String>>`. `getSlowChatStats` (`data/repository/AnalyticsRepository.kt` ~778) lo chiama oltre all'indice per-chat. Risultato: seconda scansione dei testi e rischio OutOfMemory.
5. `getSlowGlobalStats` (`AnalyticsRepository.kt` ~441-445): progress 5, 10, poi 80. Nessun aggiornamento durante la scansione. L'utente vede la barra ferma.
6. Il ciclo del cursore non e' sospendibile. Non c'e' nessun controllo di cancellazione dentro la scansione. Da verificare con test C-4.
7. Indice mensile: `CacheManager.loadMonthlyWordIndexFromDisk` (~953) carica tutto in mappe annidate. `buildOrUpdateGlobalWordIndex` (`AnalyticsRepository.kt` ~1708-1710) ne fa una copia con `toMutableMap()`. RAM misurata: ~128 MB per 1,4M righe (JVM desktop).
8. Ordinamento top-N: `sortedByDescending` sulla mappa. A parita' di conteggio vale l'ordine di inserzione (primo incontrato nella scansione).

### 3.2 Distribuzioni Dashboard e ChatDetail

1. Prima della patch 2.5, le distribuzioni globali e per chat usavano query DAO separate. Ogni query scandiva `message` con `LEFT JOIN jid`, `JOIN chat`, `JOIN jid` e `strftime(..., datetime(ts / 1000, 'unixepoch', 'localtime'))`. La patch 2.5 rimuove tali metodi; i golden S/M conservano output di riferimento.
2. Chiamate in parallelo da `getQuickGlobalStats` (`AnalyticsRepository.kt` ~217-387) e `getQuickChatStats` (~539-716). Il pool WAL di Android limita il parallelismo reale (tipicamente 4 connessioni).
3. Cache solo per `ALL_TIME` (`AnalyticsRepository.kt` ~226, ~548, ~737). Ogni altro filtro ricalcola tutto.
4. Ordine legacy del breakdown: `sortedByDescending { count }`, stabile. La base era l'ordine SQL di `GROUP BY bucket, jid`, quindi jid crescente in collation BINARY (byte UTF-8). I golden conservano questo ordine. La UI mostra i primi 3 (`ui/component/InteractiveChart.kt` ~317). L'ordine dei parimerito si vede.
5. Chiave mittente: `from_me = 1` -> `me@s.whatsapp.net`. `sender_jid_row_id > 0` -> `jid.raw_string` di quel mittente (NULL -> `"unknown"`). Altrimenti jid della chat.
6. `JOIN chat` e `JOIN jid` sono INNER: i messaggi orfani (chat o jid mancante) sono esclusi dalle distribuzioni. `getTotalMessageCount` non li esclude.
7. Filtro tipi: `message_type NOT IN (7, 15, 90)`.
8. `timestamp` non e' NOT NULL nello schema Root. Le distribuzioni NON filtrano `timestamp` 0 o NULL. `getActiveDates` filtra `timestamp > 0`.
9. Streak: `getActiveDates` usa giorni UTC (`timestamp / 86400000`). Le distribuzioni usano ora locale. NON unificare.
10. Ora locale: SQLite `'localtime'` = fuso corrente del device, con DST. Convenzione `dayOfWeek`: 0 = domenica, 6 = sabato. In Kotlin: `DayOfWeek.value % 7`.
11. Campi che dipendono dall'ora corrente (da escludere dai confronti golden): `milestonePredictionState`, `averageMessagesPerDay` in `ALL_TIME`.

### 3.3 Altre letture

1. `getMessageCountForChat` (~91) e `getMessageCountByChat` (~146) contano le parole in SQL: `LENGTH(text_data) - LENGTH(REPLACE(text_data, ' ', '')) + 1` su ogni testo. Un testo vuoto vale 1 parola. Costo misurato: ~1,1 s su 1M messaggi sintetici (secondario).
2. `getAverageMessageLength` e `getLongestMessage` (`ORDER BY LENGTH(text_data) DESC`) scandiscono i testi della chat.
3. Root DB: `WhatsAppDatabase.open` (`data/db/WhatsAppDatabase.kt` ~52, ~63) applica solo WAL e `createIndexes`. Nessun PRAGMA. Lite: PRAGMA sulla connessione primaria (`data/lite/LiteDatabase.kt` ~29-32). Un PRAGMA per-connessione non si propaga alle connessioni secondarie del pool. Da verificare su device.
4. Schema reale `message`: 23 colonne (`docs/DBs Structures/DB_Messages.md` ~446). Il DB sintetico dei benchmark ne ha 10. Il guadagno da indice coprente sul DB reale dovrebbe essere maggiore. Non misurato.
5. `jid_map.lid_row_id` e' PRIMARY KEY nello schema Root (`DB_Messages.md` ~364). I `LEFT JOIN jid_map` non sono un problema in Root.

### 3.4 Infrastruttura di test e ambiente

1. Dipendenze test: solo `junit:junit:4.13.2` e `kotlinx-coroutines-test:1.9.0`. Nessun `testOptions`: `android.util.Log` lancia eccezione nei test JVM.
2. Non esiste `app/src/androidTest`. Esistono `src/debug`, `src/main`, `src/test`.
3. Gli engine puri stanno in `domain/` con test in `app/src/test/java/com/whatstats/domain/...`. Stesso schema per il nuovo codice.
4. `.gitignore` esclude `*.db`. I DB sintetici si generano. Non si committano.
5. Sandbox cloud usato per scrivere questo piano: `ANDROID_HOME` assente. Il wrapper Gradle non scarica la distribuzione. I livelli A e C non erano eseguibili li'.

### 3.5 Radar Parole (WordSearch)

Verificati sul codice attuale (`it/luigiscialpi/chatstat/`):

1. **Doppia scansione in `WordSearchViewModel.search`** (`ui/screen/wordsearch/WordSearchViewModel.kt` ~311-362): chiama `analyticsRepository.searchWordDirect(...)` (che invoca `messageDao.searchWordFrequency` con `limit` di default 20 e senza risolvere i nomi o `@lid`) dentro `try { ... } catch (e2: Exception) { }`, imposta `_results`, poi chiama `analyticsRepository.searchWord(...)` (che invoca di nuovo `messageDao.searchWordFrequency` con `limit` 50 in Lite / 20 in Root e risolve nomi e `@lid`). Effetti: ogni ricerca scandisce `message` due volte, mostra un flash intermedio con numeri grezzi al posto dei nomi e il `catch (e2: Exception)` inghiotte `CancellationException` se l'utente annulla durante la prima chiamata. `searchWordDirect` non ha altri chiamanti.
2. **Regex compilata per ogni riga** (`data/db/dao/MessageDao.kt`, `countOccurrences` ~1204-1235): in modalita' `isExactMatch = true`, compila `Pattern.compile("(?<!\\p{L})" + Pattern.quote(searchWord) + "(?!\\p{L})", flags)` su ogni messaggio restituito dal cursore sia in `searchWordFrequency` (~1367, ~1376) sia in `searchWordMessages` (~1509, ~1517 tramite `textContains`). In modalita' `isExactMatch = false`, esegue `searchWord.lowercase()` per ogni riga. Inoltre `searchWordMessages` chiama `countOccurrences` per contare tutte le occorrenze quando gli basta sapere `> 0`.
3. **Suggerimenti ordinati prima di filtrare** (`data/repository/AnalyticsRepository.kt`, `getWordSuggestions` ~1807-1831): quando l'indice lessicale `.gz` esiste su disco/RAM, chiama `LexicalRanking.orderedEntries(index.wordFrequencies)` ordinando l'intera mappa del vocabolario a ogni tasto prima di `.filter { it.key.startsWith(normalizedQuery) }.take(10)`.
4. **`DEBOUNCE_MS` dichiarato ma inutilizzato** (`WordSearchViewModel.kt` ~117, ~213-228): `DEBOUNCE_MS = 300L` e' definito nel companion object, ma `onSearchQueryChange` lancia subito `getWordSuggestions` (che senza indice `.gz` esegue `getWordSuggestionsFromDb` con `LIKE '%prefix%' LIMIT 500` a ogni tasto). Trappola: se si aggiunge `delay(DEBOUNCE_MS)` in `onSearchQueryChange`, `startSearch()` (~230) deve annullare `suggestionsJob?.cancel()` (e cosi' `cancelSearch()`), perche' il click su un chip suggerimento (`WordSearchScreen.kt` ~321-322) chiama `onSearchQueryChange(suggestion)` seguito subito da `startSearch()`: senza cancel, il job debounced riapparirebbe dopo 300 ms sovrascrivendo `_suggestions = emptyList()`.
5. **Anteprima messaggi e N+1 gruppi senza `subject`** (`MessageDao.kt` `searchWordMessages` ~1413-1545; `AnalyticsRepository.kt` `getWordMessages` ~1031-1082; `WordSearchScreen.kt` `WordMessageSheet` ~572-725): `searchWordMessages` materializza in RAM tutti i messaggi corrispondenti (`List<WordMessageResult>`), anche se `WordMessageSheet` ne mostra 50 alla volta (`displayedCount = 50`). Tuttavia la sheet visualizza il totale `messages.size`, i rimanenti in "Carica altri" e l'ordinamento crescente/decrescente, quindi aggiungere un `LIMIT` SQL cambia la UI (D10). Inoltre in `getWordMessages` (~1073-1076), per i gruppi senza `subject` (`chatDisplayName.endsWith("@g.us")`), `contactDao.resolveContactName` viene chiamato dentro `raw.map` per ogni messaggio (N+1 query).
6. **Indice testo e `LIKE '%x%'`** (`data/db/RootIndexes.kt` ~48): `idx_message_chat_text ON message (chat_row_id, message_type) WHERE text_data IS NOT NULL` esiste solo in Root (assente in `LiteDatabase.kt`) e non contiene `text_data`. In ricerca globale `searchWordFrequency` esegue `SCAN message`; in ricerca per chat usa `idx_message_chat_text`. Il tokenizer lessicale della Fase 1 non si applica perche' la ricerca default cerca sottostringhe arbitrarie (D11).

### 3.6 Media Gallery, Media Stats e Link Stats

Verificati sul codice attuale (`MessageDao.kt`, `AnalyticsRepository.kt`, `RootIndexes.kt`, `LiteDatabase.kt`, `DB_Messages.md`) e su SQLite 3.53.4:

1. **Cinque query usano la CTE `all_media` in `MessageDao.kt`**:
   - `getMediaFiles` (~2325, `JOIN all_media`): alimenta `MediaGallerySheet` tramite `MediaStatsViewModel.loadMediaGalleryForContact` (`MediaStatsViewModel.kt` ~483).
   - `getMediaStats` (~745, `JOIN all_media`): alimenta `getQuickChatStats` -> `ChatDetailScreen` (misurato a 1.106-1.735 ms su Redmi chat 80 in sezione 8).
   - `getMediaCount` (~969, `JOIN all_media`): alimenta `getQuickGlobalStats` -> `DashboardScreen` (misurato a 196-2.532 ms su Redmi in sezione 8).
   - `getLinkStats` (~1639, `LEFT JOIN all_media`): alimenta l'apertura globale di `MediaStatsScreen`.
   - `getLinkStatsBySender` (~1711, `LEFT JOIN all_media`): alimenta l'apertura di `MediaStatsScreen` per chat e il breakdown dei gruppi.
2. **Piano di esecuzione attuale (`EXPLAIN QUERY PLAN`)**: la CTE `WITH all_media AS (SELECT ... FROM message_media UNION ALL SELECT ... FROM addon_message_media)` forza SQLite a eseguire `CO-ROUTINE all_media` o `MATERIALIZE all_media` con `SCAN message_media`, `SCAN addon_message_media` e `AUTOMATIC COVERING INDEX (message_row_id=?)` anche per chat piccole (`chat_row_id = ?`). Su DB reale WhatsApp `message_media` ha 52 colonne con BLOB (`media_key`, `first_scan_sidecar`) e `addon_message_media` 25 colonne (`DB_Messages.md` ~3, ~651).
3. **Trappola indice mancante su `addon_message_media`**: `RootIndexes.kt` (~34) e `LiteDatabase.kt` (~316) indicizzano `message_media (message_row_id)` (`idx_message_media_row`), ma ne' `RootIndexes`, ne' `LiteDatabase`, ne' WhatsApp (`DB_Messages.md`) creano un indice su `addon_message_media (message_row_id)`. Riscrivendo `getMediaFiles` o `getMediaStats` come `UNION ALL` senza questo indice, il ramo `addon_message_media` fa comunque `SCAN mm` e `USE TEMP B-TREE FOR ORDER BY`. Aggiungendo `idx_addon_media_row ON addon_message_media (message_row_id)` (protetto da try/catch per-indice in `RootIndexes.createAll` come da patch 2.6), `getMediaFiles` con filtro chat/jid usa `MERGE (UNION ALL)` guidato da `idx_message_cover_chat` su entrambi i rami senza `TEMP B-TREE`.
4. **Trappola `ORDER BY` nei composti `UNION ALL`**: in SQLite l'`ORDER BY` finale di un `UNION ALL` ordina l'output composto e non ammette prefissi di tabella (`m.timestamp`). Servono alias espliciti nella `SELECT` (es. `m.timestamp AS timestamp` e `ORDER BY timestamp DESC`).
5. **Trappola `LEFT JOIN all_media` in `getLinkStats` e `getLinkStatsBySender`**: non puo' essere riscritta come semplice `UNION ALL` (raddoppierebbe i messaggi solo testo/link) ne' con un `LEFT JOIN` su `addon_message_media` che testi `amm.mime_type IS NULL` (senza riga corrispondente in `addon_message_media`, `amm.mime_type` e' sempre `NULL`). Inoltre nella query attuale un messaggio con `message_type IN (1, 2, 3, 13)` e nessuna riga in `message_media`/`addon_message_media` viene conteggiato come media (`mm.mime_type IS NULL`), mentre se ha solo righe con `mime_type = 'application/pdf'` viene escluso. Sostituendo `LEFT JOIN all_media` con predicati `EXISTS`/`NOT EXISTS` e `SUM(CASE ... THEN 1 ELSE 0 END)` su `message m` (i `JOIN` verso `chat` e `jid` sono 1:1 su chiave primaria), la semantica resta identica per ogni combinazione di righe e spariscono sia `MATERIALIZE all_media` sia `USE TEMP B-TREE FOR count(DISTINCT)`.
6. **`getTopDomains` e `getLinkTexts`**: `AnalyticsRepository.getTopDomains` (~1230-1289) carica tutta la lista `List<Pair<String, Long>>` da `messageDao.getLinkTexts` (~2176-2242) prima di applicare `urlPattern`. Lo streaming riduce i picchi RAM ma non migliora i tempi SQL; `onProgress` usa `texts.size` (D12).
7. **Thumbnail video e durate gia' efficienti**: `MessageDao.getMessageThumbnail` (~2496) interroga `message_thumbnail` per chiave primaria (`message_row_id PRIMARY KEY`); `getMediaFiles` (~2365) legge `message_media.media_duration` direttamente nella query della galleria (`addon_message_media` non ha `media_duration`, quindi restituisce `NULL`).
8. **Gap dell'harness attuale (`tools/perf/gen_synthetic_db.py`)**: lo script crea `message_media` e `addon_message_media` vuote nello schema `lite`; nello schema `root` crea `message_media` vuota e NON crea `addon_message_media` (`MessageDaoPerfTest.kt` ~157 la crea a mano per C-2). Nessun oracolo o test copre oggi `WordSearch` o `MediaStats`.

### 3.7 Statistiche per mittente di ChatDetail e caricamenti (Fase 5)

Verificati sul branch `perf-all` (partenza `c420d99e`), sul codice e con esperimenti su SQLite 3.53 (desktop). Le misure su device sono quelle della sezione 8.

1. **`loadChatStats()` non cancella il caricamento precedente** (`ui/screen/chatdetail/ChatDetailViewModel.kt` ~191): lancia un nuovo `viewModelScope.launch` a ogni chiamata e non salva il `Job`. Chiamanti: `init` (Root), collector `liteCacheVersion` e `liteRenameVersion` (Lite), `syncFilterState` (~418), `setTimeRange` (~428), `setCustomDateRange` (~437). `DashboardViewModel.loadStats` e `MediaStatsViewModel` cancellano il job precedente. Effetto (dedotto dal codice, non riprodotto): cambi rapidi di filtro avviano caricamenti pesanti sovrapposti e uno vecchio puo' terminare per ultimo. I cicli sul cursore non controllano la cancellazione, quindi un job annullato continua finche' la query corrente non ritorna.
   - Trappola: il corpo ha due `catch (e: Exception)` (slow stats ~288, esterno ~294) e blocchi `finally` che azzerano `_isLoading`, `_isLoadingSlow` e i progress. Aggiungendo solo `cancel()`, il job annullato scriverebbe `_error` e azzererebbe i flag mentre il job nuovo e' in corso.
   - Lo stesso schema c'e' in `DashboardViewModel.loadStats` (~163): `catch (CancellationException)` ignora, ma il `finally` del job vecchio azzera `_isLoading` dopo la partenza del nuovo (difetto gia' presente, non introdotto dalla Fase 4).
2. **Consumatori**: `getMessageCountBySender`, `getConversationStartersBySender` e `getAverageResponseTime` sono chiamati solo da `AnalyticsRepository.getSlowChatStats` (~803-805). `getConversationStarters(chatId)` non ha chiamanti (codice morto).
3. **Costo misurato** (Redmi Note 9 Pro, chat 80 con 429.218 messaggi, build `benchrelease` del 2026-12-01 con la Fase 1 gia' applicata, sezione 8): `getConversationStartersBySender` 6,5-11,9 s, `getMessageCountBySender` 4,9-5,5 s, `getAverageResponseTime` 4,2-4,5 s, `getLongestMessage` 3,7 s. `getSlowChatStats` impiega 15,1-16,5 s. **Il percorso critico NON sono queste query**: il rebuild lessicale dura 12,7-14,6 s e `MessageDao.getEmojiStatsBySender` 15,0-16,4 s (nelle run 2 e 3 coincide con il tempo totale, 16,46 s). Le query per mittente e `getLongestMessage` girano sotto di loro, in parallelo (3 worker lessicali + 5 query su un pool WAL di ~4 connessioni, D4). Quindi eliminarle riduce il lavoro totale e la contesa, ma NON garantisce un tempo totale piu' basso: va misurato con 5.0(e). Le misure per query includono la contesa.
   - **3b. `getEmojiStatsBySender`** (`MessageDao.kt` ~506, chiamata da `getSlowChatStats` ~807 a ogni calcolo, anche con l'indice lessicale aggiornato): scansione completa dei testi della chat (`message_type = 0`) con `LEFT JOIN jid` per riga e parsing delle emoji in Kotlin (`SenderEmojiAccumulator`). E' una seconda lettura degli stessi testi del rebuild lessicale. Non si sa come si divida tra SQL, JOIN e parsing: nessuna modifica prima di 5.0(b).
4. **Android 8-10**: `LAG() OVER` richiede SQLite >= 3.25. Versioni Android (tabella ufficiale `developer.android.com/reference/android/database/sqlite/package-summary`): API 26 = 3.18, 27 = 3.19, 28 = 3.22, 29 = 3.22 (non elencata, vale la regola della pagina), 30 = 3.28. `getSlowChatStats` lancia le parti in `async` dentro `coroutineScope`: l'eccezione di una query annulla le altre e `loadChatStats` la inghiotte con `Log.w("ChatStat", "Slow stats failed")` (~288). Effetto dedotto, NON provato su device: su Android 8-10 parole, emoji, sticker, mittenti, starter e tempo di risposta di `ChatDetail` restano vuoti senza errore visibile. `forEachReplyStatsRow` evita le window function proprio per questo (commento nel codice).
5. **Semantica legacy da replicare** (D1, D13-D14), dalle tre query attuali:
   - Filtri: `chat_row_id = ?`, `message_type NOT IN (7, 15, 90)`, opzionali `timestamp >= ?` e `timestamp <= ?`. Nessun `timestamp > 0`.
   - Chiave mittente: `from_me = 1` -> `me@s.whatsapp.net`; altrimenti, con `sender_jid_row_id > 0` e riga `jid` esistente: jid reale da `jid_map` (se c'e'), altrimenti `jid.raw_string` del mittente; altrimenti jid della chat (`unknown` se manca). Il jid reale si cerca solo se la riga `jid` del mittente esiste.
   - Nome nei mittenti: `Tu` per `from_me = 1`; negli altri casi lo stesso valore del jid ma con `Sconosciuto` al posto di `unknown`. Negli starter il nome e' il jid.
   - Starter: primo messaggio, oppure `timestamp - precedente > 10800000` (3 ore, STRETTAMENTE maggiore). Con precedente `NULL` conta come starter.
   - Tempo di risposta: cambio di `from_me` rispetto al precedente, differenza `> 0` e `< 86400000` (strette), media `AVG` (double) letta con `getLong` (troncamento verso zero); nessuna risposta -> 0.
   - Ordine delle liste: `ORDER BY count DESC` dopo `GROUP BY` sul jid canonico (D13).
6. **`jid_map`**: in Root `lid_row_id` e' PRIMARY KEY (3.3.5): un lid ha al massimo un jid e il `LEFT JOIN` non moltiplica le righe. In Lite `jid_map` e' una tabella stub (`LiteDatabase.createSchema`) senza scrittori in `data/lite/`: sempre vuota.
7. **Piano della nuova SELECT** (SQLite 3.53, DB sintetico da 600.000 messaggi, chat da 77.917): `SEARCH message USING COVERING INDEX idx_message_cover_chat (chat_row_id=?)`. `ORDER BY timestamp` non richiede sort (28 ms); `ORDER BY timestamp, _id` aggiunge `USE TEMP B-TREE FOR LAST TERM OF ORDER BY`, un ordinamento parziale dei soli parimerito (42 ms). Con filtro temporale il range usa il prefisso dell'indice. L'indice contiene gia' `from_me` e `sender_jid_row_id`: nessun accesso alla tabella.
8. **Esperimento preliminare** (desktop, eseguito in fase di pianificazione, non dall'esecutore): sulla stessa chat le tre query legacy sommano 174 ms; un solo passaggio (Python, interprete lento) 60 ms, con risultati identici. Rapporto ~2,9x, solo indicativo per Android. La specifica di 5.2 e' stata confrontata con le query legacy (variante `OVER (ORDER BY timestamp, _id)`) su 3.200 confronti (200 seed x 4 chat x 4 filtri temporali) con dati avversari: parimerito di `timestamp`, `timestamp` e `from_me` `NULL`, `sender_jid_row_id` `NULL`/0/negativo/inesistente, `@lid` mappato su jid mancante, chat senza jid. Esito: 0 differenze, liste ORDINATE incluse. Verificato solo su SQLite 3.53: l'ordine dei parimerito va riconfermato su Android (C-10).
9. **Query satellite della Dashboard: non accorpare all'aggregatore.** DB sintetico da 600.000 messaggi (desktop): `getOldestTimestamp` 0,1 ms (legge il primo elemento di `idx_message_cover_global`), `getTotalMessageCount` 35 ms (covering `idx_message_type_ts`), `getMostActiveChat` 49 ms, `getChatList` 69 ms (poi in cache), `getActiveDates` 104 ms (la piu' pesante; su device 1,2-2,0 s). Girano in parallelo a `getActivityAggregates` (~14,4 s): toglierle non accorcia l'attesa.
10. **`getActivityAggregates`**: ~14,4 s su 1,14M messaggi, circa 12 us per riga, anche con gli indici coprenti. Non si sa come si divida tra SQL, ciclo sul cursore e `ActivityAggregator`. Nessuna ottimizzazione prima di 5.0(c).
11. **Revisione di `perf-all` (patch 4.3)**: in C-8 manca una baseline sullo stesso device per `getMediaCountGlobal` e `getLinkStatsGlobal`. Vecchio sul Samsung: 163 ms e 3.871 ms; nuovo sul Redmi: 524 ms e 6.996-7.082 ms. Su desktop (SQLite 3.53) il rapporto e' 1,05x per `getMediaCount` e 8,8x per `getLinkStats` globale. Il piano di `getLinkStats` globale e' `SEARCH m USING INDEX idx_message_cover_chat` (non covering: legge `text_data` di ogni messaggio) con 4 sottoquery correlate per riga. Equivalenza semantica verificata (B-6 su 3 DB aggiuntivi e tabella di verita' su 2.696 messaggi con tutte le combinazioni di righe `message_media`/`addon_message_media`): non e' in dubbio la correttezza, solo il guadagno sul telefono.
12. **Galleria**: `MediaGallerySheet` usa `currentFiles.asReversed()` per l'ordine crescente. Funziona perche' `MessageDao.getMediaFiles` ordina `timestamp DESC` e `MediaStatsViewModel` e `AnalyticsRepository.getMediaFiles` non riordinano. Con `timestamp` uguali l'ordine dei pari si inverte (solo estetico).

---

## 4. Baseline misurata

Preliminare. Da rifare su device in Fase 0.

Ambiente: SQLite 3.53.1, JVM desktop, 2 core, fuso Europe/Rome. DB sintetico da 1M messaggi, 200 chat, tabella da 10 colonne.

| Misura | Attuale | Alternativa | Note |
|---|---|---|---|
| 5 distribuzioni globali | 5,51 s (1,07-1,12 s ciascuna) | 1 passata su indice coprente: 0,11 s | Solo motore SQL. Esclusi cursor e aggregazione Kotlin. |
| Query oraria, isolamento | 3 JOIN + localtime: 1,07 s. Solo localtime: 0,85 s. Solo JOIN: 0,69 s. Nessuno dei due: 0,54 s | - | Il costo grosso e' la scansione ripetuta 5 volte. |
| Lessicale, 850K testi | 6,95 s | 1,49 s (4,7x). Con 2 thread 0,89 s (7,8x) | Tokenizer a mano, risultati identici. |
| Equivalenza tokenizer | - | 0 differenze su 134.898 code point x 6 contesti (809.388 stringhe) e 300.000 stringhe casuali | JVM desktop. |
| Parole con `REPLACE` | 1,21 s | 0,08 s senza | Su 1M messaggi. |
| Creazione 5 indici su `message` | 1,92 s | Indice coprente in piu': 0,31 s | Una tantum. |
| Indice mensile 1,42M righe | Scrittura 0,46 s. File 6,4 MB. Lettura 0,64 s. ~128 MB RAM | - | Rischio memoria su Android. |

Limiti: Android e' piu' lento in assoluto. I rapporti sono indicativi. Le 5 query nell'app girano in parallelo: il tempo reale sta sotto la somma. Gli script non sono ancora nel repo: nascono in Fase 0 sotto `tools/perf/`.

---

## 5. Piano di sviluppo

Ordine obbligatorio: Fasi 0-2 completate su `master`. La Fase 3 e' sospesa (vedi rivalutazione sotto). La Fase 4 si applica sul branch corrente `chatstat` (package `it.luigiscialpi.chatstat`) partendo dal passo 4.0. La Fase 5 si applica sul branch `perf-all` (partenza `c420d99e`) partendo dal passo 5.0.

### Fase 0 - Harness e baseline

Solo aggiunte. Nessuna modifica di comportamento.

| Passo | Cosa |
|---|---|
| 0.1 | `tools/perf/gen_synthetic_db.py`: generatore di DB sintetici (spec in 6.4). |
| 0.2 | `tools/perf/legacy_sql_oracle.py`: esegue le query SQL attuali, copiate verbatim da `MessageDao`. Intestazione con hash del commit. Salva JSON. |
| 0.3 | `app/src/test/java/com/whatstats/domain/lexical/LegacyLexicalReference.kt`: copia congelata della tokenizzazione attuale (con `extractEmojis`, senza `android.util.Log`). Commento in testa: NON MODIFICARE. |
| 0.4 | `app/src/androidTest/java/com/whatstats/perf/`: test strumentali che misurano i metodi attuali su dataset M e L. DAO costruiti a mano con un `DatabaseProvider` finto (interfaccia di 3 metodi). |
| 0.5 | Helper `PerfTrace` in `androidTest`: stdout `WhatStatPerf: <metodo> <dataset> <ms>`. Nessun codice Kotlin nell'app. |
| 0.6 | Golden: output delle API attuali sul dataset S, salvati in `app/src/androidTest/assets/golden/S/`. Esclusi i campi di 3.2.11. |
| 0.7 | `adb push` selezionato. Il test copia i DB da `getExternalFilesDir("perf")` a `cacheDir/perf`. Decisione utente: 2026-11-27. |
| 0.8 | Baseline su almeno un device. Scrivere i numeri nella sezione 8. |

Fatto quando: baseline in sezione 8 per S, M, L. Golden S salvati. Tutti i test dei livelli A e B passano sul codice attuale.

### Fase 1 - Lessicale e streaming

Nessun cambio di schema. Nessun cambio di cache (D2).

| Patch | Cosa | Test |
|---|---|---|
| 1.1 | Estrai `EmojiExtractor` (`domain/lexical/`, puro) da `MessageDao`. Comportamento identico. | A-1 |
| 1.2 | Crea `LexicalTokenizer` e `LexicalAccumulator` (`domain/lexical/`, puri). Sostituisci le 5 copie. Regole esatte sotto. | A-2, A-3, A-4, C-1, C-3 |
| 1.3 | Progress reale in `buildLexicalDeltaStream`: callback `onProgress`, righe lette / `getGlobalTextMessageCount` (o `getChatTextMessageCount`), mappato su 10-80. Aggiorna al massimo ogni 1% o 2000 righe. Controllo di cancellazione ogni ~2000 righe. Nessun indice parziale se cancellato. | C-4, C-5 |
| 1.4 | Parallelismo: partizioni per `_id` (da `MIN(_id)` e `MAX(_id)`), max 3 worker (D4), merge delle mappe. Sotto 50.000 righe resta sequenziale (soglia proposta, da misurare). | A-4, A-8, C-1, C-2 |
| 1.5 | `getEmojiStatsBySender` in streaming: accumulatore puro `SenderEmojiAccumulator`, nessuna lista di testi. Usa `LinkedHashMap` per mantenere l'ordine di inserzione. | A-5, C-1 |
| 1.6 | Opzionale: evitare la copia `toMutableMap()` dell'indice mensile (`AnalyticsRepository.kt` ~1708). Verificare che la cache in memoria resti coerente. | A-4, C-6 |
| 1.7 | Opzionale, bassa priorita': parole per messaggio fuori da `getMessageCountForChat`. Il valore deve restare identico: `numero di ' ' + 1` per ogni testo (anche vuoto), diviso per `from_me`. | C-1 |

Regole esatte del tokenizer (patch 1.2). Equivalgono al codice attuale:

1. URL: rimuovi con la regex attuale (invariata) SOLO se il testo contiene `/` o `www.` (senza distinguere maiuscole). Senza questi, nessuna alternativa della regex puo' corrispondere.
2. Minuscolo con la semantica di `String.lowercase()` (`Locale.ROOT`). Caso speciale: U+0130 diventa `i` + U+0307. U+0307 non e' ammesso: separa la parola.
3. Caratteri ammessi: `a-z` e le lettere accentate elencate in `WORD_CLEANER` (`MessageDao.kt` ~65). In pratica U+00E0-U+00FD escluso U+00F7. Tutto il resto separa le parole, spazi inclusi.
4. Parola = sequenza massimale di caratteri ammessi.
5. Scarta se lunghezza <= 2 (PRIMA della normalizzazione) o se e' in `STOP_WORDS` (confronto sulla parola PRIMA della normalizzazione).
6. Normalizzazione: ogni sequenza di 3 o piu' caratteri uguali diventa 2 caratteri.
7. Mese `YYYY-MM` nel fuso di default. Cache del mese per bucket da 15 minuti (`ts / 900000`): esatto per ogni fuso reale, perche' gli offset sono multipli di 15 minuti. Va provato in A-4 con fusi a 30 e 45 minuti.
8. Emoji: estrai solo se il testo contiene un carattere >= U+2600. Il codice attuale non puo' trovare emoji sotto quella soglia. Le sequenze keycap contengono U+FE0F: passano il controllo.
9. Contatori `IntArray(1)` nelle mappe. Una sola ricerca hash per parola.

Fatto quando: A-1..A-5 e A-8 passano. C-1 e C-3 passano su S. Tempo lessicale su L secondo 6.6.

### Fase 2 - Una passata per Dashboard e ChatDetail

| Patch | Cosa | Test |
|---|---|---|
| 2.1 | Due indici coprenti, in `WhatsAppDatabase.createIndexes` e `LiteDatabase.ensureIndexes`: `idx_message_cover_global ON message (timestamp, message_type, chat_row_id, from_me, sender_jid_row_id)` e `idx_message_cover_chat ON message (chat_row_id, timestamp, message_type, from_me, sender_jid_row_id)`. NON rimuovere indici esistenti in questa fase. | B-3, B-4 |
| 2.2 | `ActivityAggregator` (`domain/activity/`, puro, `java.time`). Input: righe `(timestamp, fromMe, senderJidRowId, chatRowId)` in ordine di timestamp. `ZoneId` iniettabile (default `systemDefault`). Conversione locale incrementale con `ZoneRules` (l'offset cambia solo alle transizioni). Output: le 5 distribuzioni + trend mensile per chat. | A-6, A-7 |
| 2.3 | Query unica globale e per chat che legge le righe dall'indice coprente. Nomi dei mittenti risolti DOPO la passata, con una mappa `id -> raw_string`. Nessun JOIN per riga. Regole di invarianza sotto. | B-2, C-1 |
| 2.4 | `getQuickGlobalStats` e `getQuickChatStats` usano l'aggregatore. Le vecchie funzioni DAO restano finche' C-1 non passa su S e M. | C-1, C-2 |
| 2.5 | Patch finale della fase: rimuovi funzioni DAO e parser legacy, wrapper repository senza chiamanti. Verifica C-1 contro golden S/M registrati dal codice legacy; gli asset M conservano distribuzioni globali e la chat 1, piu' grande nei dataset. | C-1 |

Invarianti di 2.3 (vedi 3.2):
- Filtro `message_type NOT IN (7, 15, 90)`.
- Esclusi i messaggi orfani (chat o jid mancante).
- Chiave mittente come in 3.2.5.
- Breakdown: conteggio decrescente. A parita': jid crescente per ORDINE DEI CODE POINT. Equivale ai byte UTF-8 della collation BINARY. NON usare `String.compareTo`: ordina per UTF-16 e differisce per i caratteri supplementari (es. emoji nei nomi Lite).
- Liste ordinate per bucket crescente.
- `timestamp` 0 e NULL trattati come oggi: 0 diventa 1970-01-01 in ora locale. Verificare cosa fa il codice attuale con NULL e replicarlo.
- Streak invariato (3.2.9).
- Cache: nessuna modifica. Resta solo `ALL_TIME`.

Fatto quando: A-6, A-7, B-2, B-3, C-1 passano. Query legacy rimosse solo dopo aver congelato i golden S/M. Tempo su L secondo 6.6.

### Fase 3 - Pre-aggregazione persistente

Stato: **SOSPESA / NON PRIORITARIA** (rivalutazione 2026-12-02 dopo chiusura Fasi 0-2 su DB reale 1,14M messaggi e pianificazione Fase 4). NON implementare senza riapertura esplicita.

Idea: tabelle riassuntive in un file SQLite separato (D6) per leggere Dashboard, ChatDetail e filtri temporali in millisecondi.

Tabelle proposte nel design originale:
- `agg_activity(bucket_utc_15m, chat_id, sender_key, cnt)`
- `agg_word(month, chat_id, sender_key, word, cnt)`
- `agg_emoji(month, chat_id, sender_key, emoji, cnt)`
- `agg_meta(last_processed_ts, text_count, db_signature, schema_version)`

Rivalutazione 2026-12-02 (numeri reali da sezione 8 su Redmi Note 9 Pro, 1.144.844 messaggi):
- **Cosa risolverebbe ancora:** (1) eliminerebbe il picco RAM di ~128 MB dovuto al caricamento di `word_index_monthly.gz` in memoria; (2) renderebbe incrementali sul delta i refresh Root di `getQuickGlobalStats` dopo un nuovo backup (oggi 13,7 s `benchrelease`, 16,1 s Debug); (3) velocizzerebbe i filtri temporali di `ChatDetail` su chat enormi (oggi ~5 s per filtro 1 anno su 429k messaggi) e il primo `getSlowChatStats` (se pre-aggregato per chat e mittente).
- **Perche' non conviene svilupparla ora:**
  1. I percorsi piu' frequenti sono gia' coperti: apertura `ALL_TIME` da cache in ~10-21 ms repository / ~966 ms avvio freddo; Dashboard senza cache scesa da 52 s a 11,6-13,7 s; filtri Dashboard gia' a 0,8-1,4 s (Debug); lessicale globale da 157-322 s a 10,7-17,4 s; `getQuickChatStats` su 429k messaggi a 3,3 s (destinata a scendere ancora eliminando `all_media` da `getMediaStats` nella patch 4.3, oggi 1,1-1,7 s).
  2. Gran parte del tempo residuo di `getSlowChatStats` (15,7 s `benchrelease` su 429k messaggi) dipende da query SQL che Fase 3 non elimina: `getConversationStartersBySender` (6,5-11,9 s), `getMessageCountBySender` (4,9-5,5 s), `getAverageResponseTime` (4,2-4,5 s) e `getLongestMessage` (3,7 s).
  3. Esplosione di cardinalita' e spazio su disco: `word_index_monthly.gz` senza `chat_id` ne' `sender_key` contiene gia' 1,42M righe; moltiplicato per `(month, chat_id, sender_key)` in `agg_word`, produrrebbe milioni di righe SQLite + B-tree su dispositivi gia' stretti di spazio (il Redmi di prova aveva 2,7 GB liberi al 98% di utilizzo, dopo +47-122 MiB per gli indici su `msgstore.db`). Inoltre migliaia/milioni di `UPSERT` SQLite rallenterebbero il primo build rispetto alle mappe in memoria.
  4. Costo alto di manutenzione e bug surface: doppio DB, migrazione `.gz`, invalidazione sincronizzata su 7 percorsi (`clearCache`, `clearRootCache`, `clearLiteCache`, `notifyLiteImportDone`, `notifyLiteChatDeleted`, `notifyLiteChatRenamed`, `fullReset`), gestione cancellazioni/modifiche in Root (un delta `ts > lastTs` non intercetta messaggi eliminati), cancellazione a meta' costruzione.
- **Condizioni per riaprire:** solo se emergono `OutOfMemoryError` su `word_index_monthly.gz` (comunque mitigabili senza DB separato, es. shard annuali o lettura in streaming) oppure se i refresh Root o i filtri ChatDetail diventano prioritari; in quel caso valutare una Fase 3 ridotta al solo `agg_activity` (tabella leggera senza vocabolario).

### Fase 4 - Radar Parole e Media/Link

#### 4.0 Brief operativo per l'esecutore (AI)

Contesto e regole specifiche per questa fase:
- Branch corrente: `chatstat`, package `it.luigiscialpi.chatstat` (sorgenti sotto `app/src/main/java/it/luigiscialpi/chatstat/`, test JVM sotto `app/src/test/java/it/luigiscialpi/chatstat/`, androidTest sotto `app/src/androidTest/java/it/luigiscialpi/chatstat/`). NON cercare file sotto `com/whatstats/`.
- Prima di modificare qualsiasi file Kotlin/SQL: completa la patch 4.0 (estensione generatore sintetico senza alterare le righe `message`/`chat`/`jid` dei golden S/M di Fase 2, creazione oracolo Python `tools/perf/phase4_oracle.py`, rilevazione baseline).
- Ordine di esecuzione obbligatorio: `4.0` -> `4.1` -> `4.2` -> `4.3`. Esegui poi le misure sul dispositivo (`C-7`, `C-8`, `C-9`).
- Stop espliciti (NON implementare senza ok del proprietario): `4.5` (`LIMIT` su `searchWordMessages`, cambia la UI della bottom sheet) e `4.6` (FTS / indice sottostringhe per `LIKE '%x%'`, da valutare solo dopo i tempi reali `C-9` sul telefono).
- Dopo ogni patch Kotlin esegui: `./gradlew ktlintFormat`, `./gradlew ktlintCheck`, `./gradlew :app:compileDebugKotlin :app:compileReleaseKotlin`, `./gradlew :app:testDebugUnitTest`. Esegui Livello B su Python e Livello C via `adb` se il device e' collegato, registrando tutti i numeri in sezione 8.

| Patch | Cosa | Test |
|---|---|---|
| 4.0 | Estendi `tools/perf/gen_synthetic_db.py`: crea `addon_message_media` anche in schema `root`; popola `message_media` (~15-20% dei messaggi o media types `1,2,3,9,20`, inclusi `image/*`, `video/*`, `audio/*`, `application/pdf`, alcuni `mime_type IS NULL`, `media_duration`, `file_size`) e `addon_message_media` (0, 1 o >1 righe per messaggio, anche con `mime_type` misti) usando un `random.Random` separato DOPO l'inserimento di `message`/`chat`/`jid` per non alterare i golden S/M di Fase 2. Aggiungi `tools/perf/phase4_oracle.py` con le query legacy e i casi di parita' Fase 4. Registra la baseline (Python B-5/B-6 + device C-8/C-9 se disponibile). | B-5, B-6 (baseline), C-1/C-2 (non regressione golden S/M) |
| 4.1 | `WordSearchViewModel.kt` + `AnalyticsRepository.kt` + `LexicalRanking.kt`: (a) rimuovi la chiamata a `searchWordDirect` in `WordSearchViewModel.search()`, lasciando solo `analyticsRepository.searchWord(...)` (rimuovi `searchWordDirect` se senza chiamanti, D9); (b) applica `delay(DEBOUNCE_MS)` in `onSearchQueryChange` prima di `getWordSuggestions` e chiama `suggestionsJob?.cancel()` dentro `startSearch()` e `cancelSearch()`; (c) in `AnalyticsRepository.getWordSuggestions`, filtra `startsWith(normalizedQuery)` PRIMA di ordinare tramite helper puro `LexicalRanking.topMatchingEntries` (stesso tie-break D5). | A-9, check manuale/unit debounce |
| 4.2 | `domain/wordsearch/WordSearchMatcher.kt` (nuovo, puro JVM) + `MessageDao.kt` + `AnalyticsRepository.kt`: precompila `Pattern` (con `(?<!\p{L})` + `Pattern.quote(term)` + `(?!\p{L})` e stessi flag) e `term.lowercase()` una sola volta per termine prima del loop cursore in `searchWordFrequency` e `searchWordMessages` (in `searchWordMessages` usa `matcher.find()` senza contare tutte le occorrenze). In `AnalyticsRepository.getWordMessages` risolvi in batch/mappa locale gli eventuali JID `@g.us` di gruppi senza `subject` invece di chiamare `contactDao.resolveContactName` dentro `raw.map`. | A-10, C-7 |
| 4.3 | `RootIndexes.kt` + `LiteDatabase.kt` + `MessageDao.kt`: (a) aggiungi `idx_addon_media_row ON addon_message_media (message_row_id)` in `RootIndexes.INDEXES` (protetto dal try/catch di `createAll`) e in `LiteDatabase.createSchema` (se `hasChatRows`) + `ensureIndexes()`; (b) rimuovi la CTE `WITH all_media` da tutte e 5 le query in `MessageDao.kt` (`getMediaFiles`, `getMediaStats`, `getMediaCount` riscritte come due rami `UNION ALL` / somma di due `COUNT(*)`; `getLinkStats` e `getLinkStatsBySender` riscritte con `EXISTS`/`NOT EXISTS` e `SUM(CASE ... THEN 1 ELSE 0 END)` mantenendo identica semantica per `message_type IN (1,2,3,13)`, `mime_type IS NULL`, `application/pdf` e `includeStickers`); estrai helper privato condiviso per filtri/proiezioni `getMediaFiles` e usa `ORDER BY timestamp DESC` (alias esplicito senza prefisso `m.`). | B-5, B-6, C-8 |
| 4.4 | Opzionale (bassa priorita', D12): trasforma `MessageDao.getLinkTexts` in `forEachLinkText(..., onRow)` in streaming dentro `AnalyticsRepository.getTopDomains` con `ensureActive()`, definendo come emettere `onProgress` senza `texts.size`. | A/C parity `getTopDomains` |
| 4.5 | Opzionale, **BLOCCATA** dietro decisione UI (D10): paginazione SQL / limite anteprima in `MessageDao.searchWordMessages` e `WordMessageSheet`. Non eseguire senza ok esplicito del proprietario. | - |
| 4.6 | Condizionale, **SOLO DOPO MISURE C-9 SU TELEFONO REALE** (D11): se `searchWordFrequency` con singolo scan e regex precompilata resta troppo lenta su 1,14M messaggi reali, preparare design separato per accelerare `LIKE '%x%'` (FTS5 trigram se SQLite >= 3.34 / fallback, o pre-filtro FTS limitato a `isExactMatch = true`). | C-9 |

Fatto quando: A-9, A-10, B-5, B-6 passano; C-7, C-8, C-9 eseguiti su device (o annotati `NON ESEGUITO` con comando se senza adb); golden S/M Fase 2 invariati; soglie Fase 4 in 6.6 raggiunte; Livello D compilato dal proprietario.

### Fase 5 - Statistiche lente per mittente di ChatDetail e coerenza dei caricamenti

Stato: **PIANIFICATA** (2026-12-03). Nessuna patch eseguita. Origine: revisione di `perf-all` fino a `c420d99e` e misure della sezione 8. Le evidenze sono in 3.7.

#### 5.0 Brief operativo per l'esecutore (AI)

Contesto e regole specifiche per questa fase:
- Branch di lavoro: `perf-all`, partenza `c420d99e` (o suo discendente). Package `it.luigiscialpi.chatstat`: sorgenti sotto `app/src/main/java/it/luigiscialpi/chatstat/`, test JVM sotto `app/src/test/java/it/luigiscialpi/chatstat/`, androidTest sotto `app/src/androidTest/java/it/luigiscialpi/chatstat/`. NON cercare file sotto `com/whatstats/`.
- Ordine di esecuzione obbligatorio: `5.0` -> `5.1` -> `5.2`. Poi le misure su device (C-10, C-11, C-12). Le patch 5.2 e 5.1 non dipendono dall'esito di 5.0(e): 5.2 serve comunque per Android 8-10.
- Stop espliciti (NON implementare senza ok del proprietario): da `5.3` a `5.7`.
- Non fare: cambiare numeri o UI (D1), toccare formato `.gz` o chiavi cache (D2), rimuovere indici, accorpare `getActiveDates`, `getOldestTimestamp` o `getMostActiveChat` all'aggregatore (3.7.9), usare `LAG`/`OVER` nel nuovo codice (D15).
- Le tre query legacy NON si cancellano finche' C-10 non passa. Dopo il PASS si rimuovono dal DAO; restano copiate nell'oracolo Python e nel test androidTest.
- Dopo ogni patch Kotlin esegui: `./gradlew ktlintFormat`, `./gradlew ktlintCheck`, `./gradlew :app:compileDebugKotlin :app:compileReleaseKotlin`, `./gradlew :app:testDebugUnitTest`. Livello B in Python; Livello C via `adb` se il device e' collegato, altrimenti `NON ESEGUITO` con il comando. Registra i numeri in sezione 8.

| Patch | Cosa | Test |
|---|---|---|
| 5.0 | Solo strumentazione e baseline, nessun cambio di comportamento. (a) `tools/perf/phase5_oracle.py`: intestazione con hash `c420d99e`; copia VERBATIM da `MessageDao.kt` le tre query legacy (`getMessageCountBySender`, `getConversationStartersBySender`, `getAverageResponseTime`) con i filtri `startTime`/`endTime` opzionali; per ciascuna aggiungi la variante con `OVER (ORDER BY timestamp, _id)` (D13). Costruisci una chat avversaria in una COPIA temporanea del DB (non modificare `gen_synthetic_db.py` ne' i golden S/M): parimerito di `timestamp`, `timestamp` `NULL` e 0, `from_me` `NULL`, `sender_jid_row_id` `NULL`/0/negativo/inesistente, jid con `raw_string` `NULL`, `@lid` mappato su jid mancante, chat senza jid, scarti di 10800000 e 10800001 ms e di 86399999 e 86400000 ms, messaggi di tipo 7/15/90, chat vuota, chat con 1 messaggio. Registra i tempi legacy su M e L (baseline B-7). (b) `PhaseFivePerfTest.kt` in `app/src/androidTest/java/it/luigiscialpi/chatstat/perf/` (stesso schema di `PhaseFourPerfTest`): misura UNA ALLA VOLTA, senza analisi lessicale in parallelo, `getMessageCountBySender`, `getConversationStartersBySender`, `getAverageResponseTime`, `getEmojiStatsBySender`, `getLongestMessage`, `getMessageCountForChat` e `getAverageMessageLength` sulla chat piu' grande di `root_L` e `lite_L` (warmup + 3 run); sul telefono con DB reale, stesse misure sulla chat 80 se presente. (c) Log temporanei in `MessageDao.getActivityAggregates` dietro `BuildConfig.DEBUG`, tag `ChatStatPerf`: ms fino al primo `moveToNext`, ms del ciclo sul cursore, ms dentro `ActivityAggregator`. (d) A/B sullo STESSO device (Redmi) di `getMediaCountGlobal` e `getLinkStatsGlobal`: commit `d3d7ca2b` (query legacy `all_media`, test `PhaseFourPerfTest#measuresPhaseFourMediaAndWordSearchOnLargeDatabases`) contro `c420d99e` (`#measuresPhaseFourMediaQueriesOnLargeDatabases`), stesso build, 3 run (3.7.11). (e) Ablazione di `getSlowChatStats` sul Redmi, chat 80, cache lessicale e slow azzerate a ogni run, 3 run per configurazione: (i) invariato; (ii) senza le tre query per mittente; (iii) senza `getEmojiStatsBySender`; (iv) senza entrambe. Si ottiene con uno stub TEMPORANEO nel test (le parti escluse restituiscono liste vuote), MAI nel codice di produzione ne' in un commit. Serve a capire cosa sposta davvero il tempo totale (3.7.3). | B-7 (baseline), C-10 (baseline), C-12 |
| 5.1 | `ChatDetailViewModel.kt`. (a) Aggiungi `private var statsJob: Job? = null` (import `kotlinx.coroutines.Job`). In `loadChatStats()` chiama `statsJob?.cancel()` e assegna il nuovo `viewModelScope.launch { ... }` a `statsJob`. NON cambiare i chiamanti (`init`, collector Lite, `syncFilterState`, `setTimeRange`, `setCustomDateRange`). (b) TRAPPOLA 1: i due `catch (e: Exception)` (slow stats ~288, esterno ~294) inghiottirebbero `CancellationException`. Aggiungi PRIMA di ciascuno `catch (e: CancellationException) { throw e }` (usa l'import gia' presente in `DashboardViewModel`). (c) TRAPPOLA 2: un job annullato non deve toccare `_isLoading`, `_isLoadingSlow`, `_loadingProgress`, `_loadingProgressSlow` ne' `_error` (appartengono al job nuovo): nei `finally` e negli altri punti che li azzerano proteggi con `if (isActive)`. (d) Solo commento, in `MediaStatsGallerySheet.kt` sopra `sortedAll`: `currentFiles` arriva ordinata `timestamp DESC` da `MessageDao.getMediaFiles` (3.7.12). (e) NON toccare `DashboardViewModel` (stesso difetto nel `finally`, 3.7.1): proporlo al proprietario in una patch separata. | Livello D (cambio rapido filtro). Nessun test JVM: D7 esclude Robolectric/MockK. |
| 5.2 | Un solo passaggio al posto delle tre query. Valore atteso: (1) funziona su Android 8-10 (3.7.4); (2) meno lavoro DB totale (~14-17 s cumulati sulla chat 80); (3) un tempo totale piu' basso SOLO se 5.0(e) mostra che la contesa conta, non e' garantito (3.7.3). (a) `MessageDao.kt`: nuovo `forEachChatSenderRow(chatId: Long, startTime: Long?, endTime: Long?, onRow: (fromMe: Int?, senderJidRowId: Long?, timestamp: Long?) -> Unit)` con `SELECT from_me, sender_jid_row_id, timestamp FROM message WHERE chat_row_id = ? AND message_type NOT IN (7, 15, 90) [AND timestamp >= ?] [AND timestamp <= ?] ORDER BY timestamp, _id`. Leggi le tre colonne con `cursor.isNull(i)` -> `null` (D14). Nessuna window function, nessuna JOIN. Piano atteso in 3.7.7. Solo da `Dispatchers.IO`. (b) Nuovo `domain/chatstats/ChatSenderPassAccumulator.kt` (puro, nessuna dipendenza Android). Stato: `prevTimestamp: Long? = null`, `prevFromMe: Int? = null`, `sumResponse: Long = 0`, `nResponse: Long = 0`, mappe `counts` e `starters` per chiave. Chiave: `ME` se `fromMe == 1`; altrimenti `senderJidRowId` se non null e > 0; altrimenti `0` (mittente sconosciuto = jid della chat). Per ogni riga, in ordine: `counts[key]++`; se `prevTimestamp == null || (timestamp != null && timestamp - prevTimestamp > 10_800_000)` allora `starters[key]++`; se `prevFromMe != null && fromMe != null && fromMe != prevFromMe && timestamp != null && prevTimestamp != null` e `d = timestamp - prevTimestamp` con `d > 0 && d < 86_400_000` allora `sumResponse += d; nResponse++`; poi `prevTimestamp = timestamp; prevFromMe = fromMe` ANCHE se sono `null` (replica `LAG`). Tempo medio: `if (nResponse == 0L) 0L else (sumResponse.toDouble() / nResponse).toLong()` (replica `AVG` + `getLong`). (c) Nello stesso package, funzione pura `resolveChatSenders(...)` (mappe in ingresso, nessun accesso DB) che trasforma le chiavi in `SenderStat(jid, displayName, count)` secondo 3.7.5 e unisce le chiavi con lo stesso jid canonico sommando i conteggi (e' il `GROUP BY` legacy). Ordine in uscita: conteggio decrescente, poi jid decrescente (D13). Negli starter `displayName` = jid. (d) Dopo il passaggio, in `AnalyticsRepository` (o helper nel DAO) carica con query SEPARATE, non per riga: il jid della chat (`SELECT j.raw_string FROM chat c LEFT JOIN jid j ON j._id = c.jid_row_id WHERE c._id = ?`), le righe `jid` dei soli `sender_jid_row_id > 0` incontrati e `jid_map` per quei lid (blocchi da 500 id al massimo: mai oltre 999 variabili), piu' i `raw_string` dei jid reali mappati. (e) `AnalyticsRepository.getSlowChatStats`: sostituisci i tre `async` (~803-805) con UN `async` che esegue passaggio e risoluzione e restituisce `rawSenders`, `rawStarters` e `avgResp`; lascia invariati i punti di `reportProgress`, la risoluzione nomi con `contactDao` e il formato di `SlowChatStats` (cache DataStore invariata, D2). (f) Solo dopo che C-10 passa: rimuovi dal DAO le tre query legacy e `getConversationStarters(chatId)` (codice morto). | A-11, B-7, C-10, C-11 |
| 5.3 | **BLOCCATA**, condizionale a 5.0(b) e 5.0(e). `getEmojiStatsBySender` (3.7.3b): se l'ablazione mostra che e' sul percorso critico, prima suddividere il tempo (SQL, JOIN, parsing) e poi scegliere tra: chiave `sender_jid_row_id` senza `LEFT JOIN` per riga con risoluzione dei jid dopo; passaggio unico dei testi condiviso con il rebuild lessicale (attenzione a D2: il formato dell'indice `.gz` non cambia). Non implementare senza ok. | A/C parita' |
| 5.4 | Mitigazione applicata dopo C-12 e approvazione: ripristinate le query globali legacy `all_media` per `getMediaCount` e `getLinkStats`; invariata la query `getLinkStats` filtrata per chat. Il design di una nuova query 5.4 resta rinviato finche' le misure post-rollback non mostrano un bisogno residuo. | C-12 |
| 5.5 | **BLOCCATA**, condizionale a 5.2 e alla misura 5.0(b). Una sola scansione dei testi della chat per `getMessageCountForChat` (parole), `getAverageMessageLength` e `getLongestMessage`. Solo se risultano sul percorso critico dopo 5.2. Attenzione: sono divise tra `getQuickChatStats` e `getSlowChatStats`. | A/C parita' |
| 5.6 | **BLOCCATA**. PRAGMA sul DB Root (`cache_size`, `mmap_size`, `temp_store`). Un PRAGMA per-connessione non si propaga alle connessioni del pool (3.3.3). Solo con test A/B su device e ok del proprietario (D17). | C (A/B) |
| 5.7 | **BLOCCATA**. Ottimizzazione di `getActivityAggregates`: aprire solo dopo i numeri di 5.0(c) (3.7.10). | C-2 |

Fatto quando: A-11 e B-7 passano; C-10 con 0 differenze (liste ORDINATE incluse); C-11 eseguito o annotato `NON ESEGUITO` con comando; C-12 registrato; soglie Fase 5 in 6.6 raggiunte; Livello D compilato dal proprietario; numeri in sezione 8.

---

## 6. Piano di test

Li esegue l'AI dopo ogni fase.

### 6.1 Principi

- Oracolo = comportamento del codice attuale. Non l'intuizione.
- Si confrontano mappe complete, non solo top-N.
- Caso limite non coperto = bug aperto.
- Nessun test dipende dall'ora corrente.

### 6.2 Oracolo

| Area | Oracolo |
|---|---|
| Tokenizzazione, emoji | `LegacyLexicalReference` (patch 0.3). Congelato. |
| Distribuzioni | Funzioni DAO attuali, tenute in vita fino alla patch 2.5. Poi i golden (6.4). |
| Ora locale | CSV prodotto da SQLite `'localtime'` (B-1). |
| Output a livello DAO | Golden S registrati in Fase 0. |
| Radar Parole (Fase 4) | `countOccurrences` legacy + `LexicalRanking.orderedEntries` filtrato + `phase4_oracle.py`. |
| Media & Link (Fase 4) | Query CTE `all_media` legacy congelate in `tools/perf/phase4_oracle.py` prima della patch 4.3. |
| Statistiche per mittente `ChatDetail` (Fase 5) | Le tre query legacy (variante `OVER (ORDER BY timestamp, _id)`) congelate in `tools/perf/phase5_oracle.py` e riferimento naive nel test JVM (A-11). Mai la nuova implementazione. |

### 6.3 Livelli

| Livello | Cosa verifica | Requisiti | Comando | Dove gira |
|---|---|---|---|---|
| A | Logica pura in JVM | Android SDK + Gradle | `./gradlew :app:testDebugUnitTest` | Mac, CI, AI con SDK |
| B | Query SQL, piani, tempi | Python 3 | `python3 tools/perf/<script>.py` | Ovunque, anche senza SDK |
| C | Parita' e tempi su device | Device o emulatore con adb | `./gradlew :app:connectedDebugAndroidTest` | Dove c'e' adb |
| D | Controllo manuale UI | Device | Checklist 6.5 | Luigi |

### 6.4 Dataset sintetici

Generatore: `tools/perf/gen_synthetic_db.py --schema {lite,root} --messages N --seed S --out FILE`.

| Nome | Messaggi | Uso |
|---|---|---|
| S | 50.000 | Golden e parita' |
| M | 300.000 | Parita' e tempi intermedi |
| L | 1.000.000 | Tempi |

Seed fisso: 1. Stesso seed = stesso DB.

Schema:
- `root`: colonne come `docs/DBs Structures/DB_Messages.md` (23 colonne in `message`) + `chat`, `jid`, `jid_map` (`lid_row_id` PRIMARY KEY), `message_media`, `addon_message_media` (da aggiungere in patch 4.0), `call_log`.
- `lite`: come `LiteDatabase.createSchema` (include gia' `message_media` e `addon_message_media`).
- Popolamento media (patch 4.0): generato con un `random.Random` dedicato DOPO l'inserimento di `message`/`chat`/`jid`, in modo da non alterare i golden S/M di Fase 2. Copre `message_media` (~15-20% dei messaggi o tipi `1,2,3,9,20`, inclusi `image/*`, `video/*`, `audio/*`, `application/pdf`, `NULL` e `media_duration`) e `addon_message_media` (messaggi con 0, 1 o >1 righe e `mime_type` misti).

Distribuzione:
- 200 chat. Pesi di Zipf con esponente 0,9. Poche chat enormi.
- 20% gruppi: ricevuti con `sender_jid_row_id` tra 2 e 30. 1-a-1: `sender_jid_row_id = 0`.
- `from_me` al 45%.
- 10 anni di timestamp, in ordine crescente con rumore piccolo.
- 85% testo (`message_type = 0`). Il resto: 1, 2, 3, 9, 20. Piu' tipi di sistema 7, 15, 90.
- Testi da 1 a 18 parole. 70% da 45 parole comuni, 30% da un vocabolario di 20.000. Presenti: maiuscole, accentate, ripetizioni (`daiii`, `aaaaaaah`), punteggiatura.
- 10% con emoji: skin tone, ZWJ, bandiere, keycap, emoji singole.
- 5% con URL `https://...`. 1% con `www.`. 1% con `10/12`.

Casi forzati (sempre presenti, anche in S):
- `timestamp = 0`. In schema `root` anche NULL.
- Timestamp futuro.
- Messaggi a cavallo delle transizioni DST Europe/Rome: 2024-03-31 01:59 e 03:01 locali; 2024-10-27 02:30 locale (ambiguo).
- Messaggi a cavallo di mezzanotte locale, fine mese, fine anno.
- Testo vuoto `''`.
- Chat vuota. Chat con un solo messaggio.
- Messaggi orfani (chat o jid mancante).
- Mittente `@lid`.
- Mittente con emoji nel nome (schema `lite`).
- Caratteri speciali: U+0130, U+212A, U+212B, spazi unicode.

Golden: output delle API attuali su S, serializzati con `toString()` dei data class. Ordinare prima mappe e set senza ordine. Escludere i campi di 3.2.11.

### 6.5 Catalogo test

Livello A (JVM, `app/src/test/java/it/luigiscialpi/chatstat/domain/...`; storico Fasi 1-2 era `com/whatstats/`):

| ID | Fase | Cosa | Oracolo |
|---|---|---|---|
| A-1 | 1 | `EmojiExtractor` identico al codice attuale su tutti i code point BMP, piano 1 e fuzz | `LegacyLexicalReference` |
| A-2 | 1 | `LexicalTokenizer`: ogni code point (BMP + piano 1 + campione dei piani alti) in 6 contesti. Almeno 800.000 stringhe. Mappe complete identiche. | `LegacyLexicalReference` |
| A-3 | 1 | Fuzz: 300.000 stringhe casuali, seed 42, pool di caratteri "cattivi" (maiuscole, U+0130, spazi unicode, ZWJ, keycap, URL, `www.`, ripetizioni, stop word) | `LegacyLexicalReference` |
| A-4 | 1 | Merge di k parti == passata unica. Mese dalla cache == mese da `Calendar` su confini di mese, anno e DST, in piu' `ZoneId` | `LegacyLexicalReference` |
| A-5 | 1 | `SenderEmojiAccumulator`: stesso output e stesso ordine del codice attuale. Passa 500.000 testi generati al volo e misura l'heap usato dopo GC (misura approssimata) | `getEmojiStatsBySender` attuale |
| A-6 | 2 | `ActivityAggregator` contro CSV `localtime` per Europe/Rome, America/New_York, Asia/Kolkata, Asia/Kathmandu, Australia/Lord_Howe, UTC. Include bordi DST e offset da 30 e 45 minuti | CSV da B-1 |
| A-7 | 2 | Semantica: chiave mittente, filtro tipi, orfani, `dayOfWeek` 0 = domenica, ordine del breakdown per code point, `timestamp` 0 | Funzioni DAO attuali |
| A-8 | 1 | Tie-break top-N (D5): conteggio decrescente, poi parola crescente. Risultato indipendente dal numero di worker | Test stesso |
| A-9 | 4 | Suggerimenti prefisso (`LexicalRanking.topMatchingEntries`): risultato e ordine (conteggio desc, parola asc, `take(10)`) identici al filtro dopo `orderedEntries` su vocabolari sintetici con parimerito e prefissi assenti | `LexicalRanking.orderedEntries` filtrato |
| A-10 | 4 | `WordSearchMatcher`: conteggio e match booleano (`isCaseSensitive` x `isExactMatch` x termini con spazi/metacaratteri regex/accenti/U+0130/emoji) identici a `countOccurrences` legacy | `countOccurrences` legacy |
| A-11 | 5 | `ChatSenderPassAccumulator` + `resolveChatSenders`: liste ORDINATE (conteggio desc, jid desc), nomi, starter e tempo medio troncato identici a un riferimento naive scritto nel test che emula `LAG` su una lista ordinata per `(timestamp, _id)`. Fuzz con seed 42 (almeno 2.000 chat casuali) + casi fissi: chat vuota, 1 messaggio, scarti di 10.800.000/10.800.001 ms e 86.399.999/86.400.000 ms, `timestamp` e `from_me` `NULL`, `timestamp` 0, parimerito, `@lid` mappato su jid mancante, chat senza jid | Riferimento naive nel test |

Livello B (Python, `tools/perf/`):

| ID | Fase | Cosa |
|---|---|---|
| B-1 | 2 | Genera i CSV `localtime` con SQLite per la lista di fusi. Controllo incrociato con `zoneinfo` di Python. Salva in `app/src/test/resources/golden/`. |
| B-2 | 2 | La nuova SELECT a righe, aggregata con il riferimento Python, produce le stesse distribuzioni delle query attuali su S e M, per ogni fuso. Include i casi forzati. |
| B-3 | 2 | `EXPLAIN QUERY PLAN`: le nuove query usano `COVERING INDEX`. Le query invariate restano invariate. |
| B-4 | 2 | Tempi delle query attuali e nuove su M e L. Tabella baseline e dopo. |
| B-5 | 4 | `EXPLAIN QUERY PLAN` (`tools/perf/phase4_oracle.py`): con `idx_addon_media_row`, `getMediaFiles` (chat, jid, chat+jid) usa `MERGE (UNION ALL)` su `idx_message_cover_chat` senza `SCAN message_media`, `SCAN addon_message_media` o `TEMP B-TREE FOR ORDER BY`; `getMediaStats`, `getMediaCount`, `getLinkStats`, `getLinkStatsBySender` non eseguono `CO-ROUTINE all_media` / `MATERIALIZE all_media` / `AUTOMATIC COVERING INDEX`. |
| B-6 | 4 | Parita' SQL in Python: le 5 query media/link riscritte danno righe identiche alle query `all_media` originali su dataset sintetico `root` e `lite` con casi edge (0/1/>1 righe `addon_message_media`, `mime_type` `NULL` e `application/pdf`, `message_type` `1,2,3,9,13,20`, `includeStickers` false/true). Tempi prima/dopo su M/L e chat piccola vs grande. |
| B-7 | 5 | `tools/perf/phase5_oracle.py`: (1) parita': le tre query legacy (variante con `_id`) contro un riferimento Python con la logica di 5.2, su `root_S`, `lite_S`, `root_M` e sulla chat avversaria, con e senza filtro temporale, liste ORDINATE; (2) `EXPLAIN QUERY PLAN` della nuova SELECT: `COVERING INDEX idx_message_cover_chat`, nessun `SCAN message`; (3) tempi legacy contro passaggio unico su M e L. |

Livello C (device, `app/src/androidTest/java/it/luigiscialpi/chatstat/perf/`):

| ID | Fase | Cosa |
|---|---|---|
| C-1 | 1, 2 | Parita': DAO e aggregatore contro i golden S, in schema `root` e `lite`. Anche su M contro le vecchie funzioni DAO. |
| C-2 | 1, 2 | Tempi su L: lessicale globale (ricostruzione completa), `getQuickGlobalStats` senza cache, `getQuickChatStats` sulla chat piu' grande. 3 esecuzioni. |
| C-3 | 1 | A-2 e A-3 sul device. Il minuscolo di Android usa ICU: puo' differire dalla JVM. |
| C-4 | 1 | Cancellazione durante la scansione: la scansione si ferma, nessun file indice parziale (il `.tmp` non viene rinominato). Riportare il tempo di arresto. |
| C-5 | 1 | Progress: monotono non decrescente, arriva a 100, almeno 20 aggiornamenti su L. |
| C-6 | 1 | Compatibilita' file indice: file `.gz` scritto dal codice vecchio letto dal nuovo, e viceversa. Delta merge corretto. |
| C-7 | 4 | Parita' `WordSearch` su S (`root` e `lite`): `searchWordFrequency`, `searchWordMessages` e `AnalyticsRepository.getWordMessages` (inclusi gruppi senza `subject`, `isCaseSensitive`, `isExactMatch`, `onlyQuestions`, `multiWordMode` 0/1/2) prima e dopo 4.1-4.2. |
| C-8 | 4 | Parita', `EXPLAIN QUERY PLAN` su SQLite Android e tempi di `getMediaFiles` (chat piccola vs grande), `getMediaStats`, `getMediaCount`, `getLinkStats`, `getLinkStatsBySender` su `root`/`lite` S e L (3 esecuzioni prima/dopo). Verifica anche `RootIndexes` / `LiteDatabase` con `idx_addon_media_row`. |
| C-9 | 4 | Tempi su L e su telefono reale di `WordSearchViewModel.search` / `searchWordFrequency` (`isExactMatch = false` e `true`) prima e dopo 4.1-4.2 (3 esecuzioni), per decidere se aprire la patch 4.6 (FTS). |
| C-10 | 5 | Parita' di `getSlowChatStats` (`senderBreakdown`, `conversationStarterBreakdown`, `averageResponseTimeMs`, `iStartedConversations`, `theyStartedConversations`) tra le query legacy (SQL incorporato nel test) e il nuovo codice, su S (`root` e `lite`) e sul DB reale (chat 80, un gruppo, una chat con mittenti `@lid`), liste ORDINATE. Tempi delle tre parti isolate e di `getSlowChatStats` completo (3 esecuzioni). Conferma sul SQLite di Android l'ordine dei parimerito (D13). |
| C-11 | 5 | Device o emulatore con Android 8-10 (API 26-29, SQLite < 3.25): con il nuovo codice la sezione slow di `ChatDetail` ha parole, emoji, mittenti e starter. Registrare anche l'esito di `c420d99e` per confermare il difetto 3.7.4. Senza dispositivo: `NON ESEGUITO`. |
| C-12 | 5 | A/B sullo STESSO device e stesso build (5.0 punto d): `getMediaCountGlobal` e `getLinkStatsGlobal` a `d3d7ca2b` e a `c420d99e`, 3 esecuzioni dopo warmup. |

Livello D (manuale, Luigi):
- Dashboard: 6 grafici, tooltip, dettaglio esteso. Valori uguali a prima.
- ChatDetail: nuvola parole, emoji, "Per Persona", sticker.
- Filtri: 30 giorni, 6 mesi, anno, intervallo personalizzato.
- Lite: importa una nuova chat. Dashboard si aggiorna.
- Lite: elimina chat. Rinomina chat.
- Analisi lessicale: barra di avanzamento si muove. Cancellazione funziona.
- Cambio fuso orario del device: la cache `ALL_TIME` resta con il vecchio fuso. Comportamento gia' presente, non e' una regressione.
- Radar Parole (Fase 4): digitazione rapida (debounce 300 ms fluido, nessun riapparire suggerimenti dopo click su chip o avvio ricerca), nessuna lista intermedia coi numeri al posto dei nomi, modalita' "parola esatta" e anteprima messaggi invariate.
- Media Gallery / Media & Link (Fase 4): apertura schermata Media globale e per chat, breakdown gruppi, apertura galleria su chat piccola e grande, anteprime video e durate invariate.
- ChatDetail (Fase 5): "Per Persona", starter delle conversazioni e tempo medio di risposta uguali a prima su una chat 1-a-1, un gruppo e una chat con mittenti `@lid`; ordine dei parimerito invariato.
- ChatDetail (Fase 5): cambio rapido di filtro (30 giorni, 6 mesi, anno, di seguito): alla fine i dati sono quelli dell'ultimo filtro, nessun messaggio di errore, indicatori di caricamento coerenti.

### 6.6 Criteri di accettazione

Relativi (D3). Stesso device, stessa build. Build Release per i tempi. Eseguire 3 volte; riportare prima e mediana. Chiamare la prima misura "cache fredda" solo se il protocollo la garantisce e verifica. Le query eseguite dopo la scansione lessicale non sono a cache fredda. Registrare lo stato della cache.

| Fase | Misura | Soglia |
|---|---|---|
| 1 | Lessicale su L, ricostruzione completa, 1 worker | <= baseline / 3 |
| 1 | Lessicale su L, 3 worker | <= baseline / 4 |
| 1 | Heap usato in A-5 (approssimato) | <= 64 MB per 500.000 testi |
| 2 | `getQuickGlobalStats` su L, senza cache | <= baseline / 3 |
| 2 | `getQuickChatStats` sulla chat piu' grande di L | <= baseline / 3 |
| 1, 2 | Apertura da cache | <= baseline + 10% |
| 1, 2 | Differenze nei test di parita' | 0 |
| 4 | `WordSearch` end-to-end (`search()` su L, eliminata doppia scansione) | <= baseline / 1,8 (atteso ~2x) |
| 4 | `searchWordFrequency` con `isExactMatch = true` su parola comune (L) | <= baseline / 1,5 |
| 4 | `getMediaFiles` su chat piccola in L (con `message_media` + `addon_message_media` popolati) | <= baseline / 5 (o <= 10 ms) |
| 4 | `getMediaStats` e `getLinkStatsBySender` su chat piccola in L | <= baseline / 3 |
| 4 | Differenze nei test di parita' (A-9, A-10, B-6, C-7, C-8) | 0 |
| 5 | Mittenti + starter + tempo di risposta, isolati (somma delle tre), sulla chat piu' grande di L e sulla chat 80 reale | <= baseline / 2 (soglia proposta: il prototipo desktop dava ~2,9x; confermarla dopo la baseline 5.0) |
| 5 | `getSlowChatStats` completo (`ALL_TIME`, senza cache) sulla chat 80 reale | <= baseline (mediana di 3); il miglioramento atteso dipende dall'ablazione 5.0(e) (3.7.3) |
| 5 | Differenze nei test di parita' (A-11, B-7, C-10), liste ordinate incluse | 0 |
| 5 | Android 8-10 (C-11): sezione slow di `ChatDetail` con dati | si (con `c420d99e` no, 3.7.4) |

Riferimento desktop (sezione 4): lessicale 4,7x con 1 thread, 7,8x con 2. Distribuzioni: 52x sul solo motore SQL. Le soglie sopra sono volutamente piu' basse.

Se una soglia non e' raggiunta: NON abbassarla. Riporta i numeri e fermati.

### 6.7 Protocollo per l'AI

1. Prima di modificare: esegui i test sul codice attuale. Registra la baseline. Devono passare.
2. Dopo ogni patch: `ktlintFormat`, `ktlintCheck`, compilazione debug e release, livello A.
3. Dopo ogni fase: livello B. Livello C se c'e' adb.
4. Test fallito: correggi il CODICE. Mai oracolo, golden o test. Se pensi che il comportamento vecchio sia un bug: FERMATI e chiedi. E' una decisione di prodotto.
5. Livello non eseguibile (es. niente SDK, niente adb): scrivi `NON ESEGUITO`, il motivo, e il comando per chi puo' eseguirlo. Mai dedurre PASS.
6. Non lasciare DB, CSV temporanei o log nel repo.
7. Mai commit senza permesso esplicito.
8. Chiudi ogni fase con il report (template sotto) in sezione 8.

Template report:

| Test | Livello | Comando | Esito | Evidenza |
|---|---|---|---|---|
| A-2 | A | `./gradlew :app:testDebugUnitTest --tests '...'` | PASS, FAIL o NON ESEGUITO | Conteggi, differenze, motivo |

### 6.8 AndroidTest su Release minificata

Lo scopo e' misurare il DAO ottimizzato senza inserire runner o stdlib completa nell'app.
La configurazione e' opt-in: `-PreleaseAndroidTest=true` seleziona `testBuildType = "release"`
e aggiunge [app/proguard-android-test-target.pro](../app/proguard-android-test-target.pro).
Senza proprieta', AndroidTest resta Debug e Release conserva le regole ordinarie.

AGP esclude dall'APK test le dipendenze condivise con il target, prima di R8.
Aggiungere nuovamente stdlib o tracing ad `androidTestImplementation` non risolve questa esclusione.
Il mapping riscrive i riferimenti, ma non ricrea classi rimosse e non ripristina interfacce ottimizzate.
Questo spiega sia `NoClassDefFoundError` sia `IncompatibleClassChangeError`.
AGP 8.9.1 conserva gia' il codice test e ne disabilita l'ottimizzazione: non servono ulteriori `-dont*`.

Le regole aggiunte conservano solo l'ABI necessaria al runner e all'harness:
`Intrinsics`, lazy/Function0/Lambda, `Trace`, specifici metodi dei facade Kotlin,
`DatabaseProvider` e gli entry point DAO con relativi bridge `$default`.
Le classi facade restano raggiungibili anche quando i metodi statici sono ereditati.
I corpi dei metodi DAO mantengono `allowoptimization`; nomi DAO/provider mantengono `allowobfuscation`.
Le dipendenze restano invariate. Nessuna regola `-keep class kotlin.**`.

**Limite della misura:** e' il build type Release, non un benchmark non minificato.
Conserva shrinking del codice, resource shrinking, ottimizzazioni R8, offuscamento/repackaging e rimozione log applicativi.
R8 non puo' eliminare/modificare l'ABI mantenuta; i relativi helper Kotlin non vengono ottimizzati.
Il provider finto richiede un'interfaccia stabile, invece della specializzazione possibile nella Release ordinaria.
L'APK strumentabile NON e' identico all'APK di distribuzione. Confrontare baseline e patch con questa stessa configurazione.
Non pubblicare questo APK come Release ordinaria. Un nuovo runner o nuovi accessi Kotlin richiedono riverifica dell'ABI.

#### Build e installazione

Nota per Fase 4 (branch `chatstat`): l'applicationId corrente e' `it.luigiscialpi.chatstat` (non `com.whatstats`), quindi i comandi seguenti usano `/sdcard/Android/data/it.luigiscialpi.chatstat/files/perf`, package runner `it.luigiscialpi.chatstat.test/androidx.test.runner.AndroidJUnitRunner` e classi sotto `it.luigiscialpi.chatstat.perf.*`. I comandi sotto conservano i riferimenti storici delle Fasi 0-2.

Usare un device dedicato. Target e app pubblicata condividono `com.whatstats`.
Non disinstallare un'app esistente per aggirare errori di firma: si perdono dati.
Le firme dei due APK devono coincidere. AGP usa la configurazione Release anche per AndroidTest Release.

Eseguire dalla root. Ogni comando Gradle esclude esplicitamente l'upload mapping:

```bash
./gradlew :app:assembleRelease :app:assembleReleaseAndroidTest \
  -PreleaseAndroidTest=true -x :app:uploadCrashlyticsMappingFileRelease

# Selezionare un solo trasporto da adb devices -l.
export ANDROID_SERIAL="SERIALE_ADB"
APP_APK=app/build/outputs/apk/release/app-release.apk
TEST_APK=app/build/outputs/apk/androidTest/release/app-release-androidTest.apk
adb install -r "$APP_APK"
adb install -r "$TEST_APK"

# Generare S fuori dal repository; ripetere con root/lite e M/L quando necessario.
PERF_DIR="$(mktemp -d)"
python3 tools/perf/gen_synthetic_db.py --schema root --messages 50000 \
  --seed 1 --out "$PERF_DIR/root_S.db"
adb shell mkdir -p /sdcard/Android/data/com.whatstats/files/perf
adb push "$PERF_DIR/root_S.db" /sdcard/Android/data/com.whatstats/files/perf/root_S.db

# Eseguire senza reinstallazione/disinstallazione automatica dei pacchetti.
adb shell am instrument -w -r \
  -e class 'com.whatstats.perf.MessageDaoPerfTest#measuresRootSmallDatabaseForBaseline' \
  com.whatstats.test/androidx.test.runner.AndroidJUnitRunner
```

Il successo richiede `OK (1 test)` e `INSTRUMENTATION_CODE: -1`, non soltanto exit code della shell.
Per M/L, selezionare `measuresRootMediumAndLargeDatabasesForBaseline` e caricare i relativi DB.
Per entrambe le modalita', selezionare `measuresCurrentDaoMethodsOnMediumAndLargeDatabases` con tutti e quattro i DB.
I nomi dei file restano `root_M.db`, `root_L.db`, `lite_M.db`, `lite_L.db`.
Ripetere le misure come in 6.6; una verifica S non completa la baseline.

Il task Gradle resta disponibile:

```bash
./gradlew :app:connectedReleaseAndroidTest -PreleaseAndroidTest=true \
  -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true \
  -Pandroid.testInstrumentationRunnerArguments.class=com.whatstats.perf.MessageDaoPerfTest#measuresRootSmallDatabaseForBaseline \
  -x :app:uploadCrashlyticsMappingFileRelease
```

Nota: senza `leaveApksInstalledAfterRun`, UTP disinstalla i pacchetti al termine, eliminando anche i DB caricati.
La procedura `adb install -r` + `adb push` + `am instrument` evita questa dipendenza dal ciclo UTP.
Per ricostruire o ripetere un test, usare sempre APK target/test della stessa build e proprieta'.

#### Contenuto APK e class loading

Usare `apkanalyzer` dai cmdline-tools dell'SDK. I comandi seguenti assumono le variabili del blocco precedente.
Verificare manifest e definizioni DEX, non soltanto la presenza di dipendenze Gradle:

```bash
APKANALYZER="$HOME/Library/Android/sdk/cmdline-tools/latest/bin/apkanalyzer"
"$APKANALYZER" manifest print "$TEST_APK"
"$APKANALYZER" dex packages --defined-only "$APP_APK" \
  | grep -E '^C.*(kotlin.LazyKt|kotlin.jvm.internal.Intrinsics|androidx.tracing.Trace)$'
"$APKANALYZER" dex packages --defined-only "$TEST_APK" \
  | grep -E '^C.*(com.whatstats.perf|kotlin.LazyKt|kotlin.jvm.internal.Intrinsics|androidx.tracing.Trace)'
grep '^com.whatstats.data.db.dao.MessageDao -> ' app/build/outputs/mapping/release/mapping.txt
"$APKANALYZER" dex code --class com.whatstats.perf.MessageDaoPerfTest "$TEST_APK"
"$APKANALYZER" dex code --class kotlin.jvm.functions.Function0 "$APP_APK"
"$APKANALYZER" dex code --class kotlin.LazyKt__LazyJVMKt "$APP_APK"

# Verificare anche la risoluzione runtime; questo test non richiede DB.
adb shell am instrument -w -r \
  -e class com.whatstats.perf.SharedRuntimeClassLoadingTest \
  com.whatstats.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -v brief -s WhatStatClassLoading:I WhatStatPerf:I System.out:I
```

Risultati attesi: manifest test punta a `com.whatstats`; classi condivise definite nel target, non nel test.
Il test APK contiene harness/runner, non una seconda copia di `MessageDao`.
Il bytecode test chiama il DAO offuscato indicato dal mapping; non fissare il nome tra build.
`Function0` resta un'interfaccia. `LazyKt__LazyJVMKt` conserva `lazy(Function0)`.
Lo smoke test verifica identita' delle classi risolte dai loader target/test e forma delle interfacce.
Il log mostra `target=com.whatstats debuggable=false`, percorso APK, DAO offuscato e loader condiviso.
Incrociare il loader con le definizioni DEX: il loader Android contiene entrambi gli APK.
Nessuna classe `androidx.test.*` deve essere definita nell'APK target.

---

## 7. Fuori scope

- Scrittura dell'import Lite.
- Cambi alla semantica di qualunque statistica.
- Rimozione di indici esistenti (serve prima `EXPLAIN QUERY PLAN` sul DB reale).
- Log Chiamate, Highlights e Badge. (Radar Parole e Media Gallery / Media & Link entrano in Fase 4.)
- Modifiche UI, salvo la barra di avanzamento della patch 1.3 e la rimozione della lista intermedia non risolta in 4.1 (`searchWordDirect`); la limitazione dell'anteprima messaggi (`4.5`) resta fuori fino a approvazione prodotto.
- Fase 5: nessuna modifica UI. Fuori scope anche: pre-aggregazione (Fase 3), accorpamento di `getActiveDates`/`getOldestTimestamp`/`getMostActiveChat` nell'aggregatore (3.7.9) e ottimizzazione di `getActivityAggregates` prima di 5.0(c).

---

## 8. Registro risultati

Da riempire durante l'esecuzione.

Baseline per device:

Device: Samsung SM-A366B, Android 17. Date: 2026-11-27. Tutti i tempi sono millisecondi.

Build Debug. Le misure lessicali riportano `buildLexicalDeltaStream`. Le query riportano la somma dei 5 metodi globali e dei 6 metodi per chat, inclusa la chat piu' grande.

| Dataset | Esecuzioni | Lessicale: prima / mediana | Globali: prima / mediana | Chat: prima / mediana |
|---|---:|---:|---:|---:|
| Root S | 3 | 7696 / 7696 | 854 / 850 | 203 / 204 |
| Root M | 3 | 49888 / 47031 | 6233 / 6152 | 1204 / 1130 |
| Root L | 3 | 161518 / 161518 | 24733 / 24374 | 4107 / 3903 |
| Lite M | 1 | 48626 / NON ESEGUITO | 6464 / NON ESEGUITO | 1209 / NON ESEGUITO |
| Lite L | 1 | 156082 / NON ESEGUITO | 23512 / NON ESEGUITO | 3994 / NON ESEGUITO |

Limiti Debug: misure preliminari. I metodi SQL partono dopo la scansione lessicale, quindi la cache SQLite e' gia' calda. La prima esecuzione non rappresenta una cache fredda. Lite M/L hanno una sola esecuzione.

Build Release strumentabile, stessa configurazione opt-in di 6.8. Ogni valore e' il tempo totale dei 5 metodi DAO globali o dei 6 metodi DAO per la chat piu' grande. Tre esecuzioni per riga. Tempi in millisecondi; `prima / mediana`.

| Dataset | Lessicale: prima / mediana | Globali: prima / mediana | Chat: prima / mediana |
|---|---:|---:|---:|
| Root S, 50.000 | 3773 / 3773 | 704 / 705 | 170 / 172 |
| Root M, 300.000 | 22325 / 22325 | 5387 / 5433 | 972 / 991 |
| Root L, 1.000.000 | 76683 / 76822 | 20031 / 19980 | 3310 / 3306 |
| Lite M, 300.000 | 21950 / 21950 | 5201 / 5224 | 957 / 957 |
| Lite L, 1.000.000 | 76146 / 76146 | 19037 / 19052 | 3273 / 3253 |

Ambiente: Samsung SM-A366B, Android 17, 2026-11-27, APK Release opt-in con R8. Dataset seed 1. Root S e Lite S riproducono i golden salvati. Root S: `measuresRootSmallDatabaseForBaseline`; M/L Root e Lite: `measuresCurrentDaoMethodsOnMediumAndLargeDatabases`. Tutti i run riportano `OK (1 test)` e `INSTRUMENTATION_CODE: -1`.

Copertura baseline: le dimensioni S, M e L sono misurate su Root. Lite M/L hanno misure aggiuntive; Lite S ha i golden, ma non una misura tempi separata.

Limiti Release: la prima misura non e' una cache fredda controllata. La scansione lessicale precede le query, quindi le query SQL beneficiano delle pagine gia' lette. Questa tabella misura i metodi DAO in sequenza: non misura il tempo end-to-end di `getQuickGlobalStats` o `getQuickChatStats`. Il confronto repository con `origin/master` precedente a entrambe le fasi e' riportato sotto. I log dei tre run sono in `tools/perf/logs/whatstat-release-rootS-run{1,2,3}.log` e `tools/perf/logs/whatstat-release-pass{1,2,3}.log`.

Report Fase 0:

| Passo | Esito | Evidenza |
|---|---|---|
| 0.1 | PASS | Generatore verificato su S e L, schemi root e lite. Seed deterministico. |
| 0.2 | PASS | 11 query confrontate con `MessageDao`; output JSON validato su S root e lite. |
| 0.3 | PASS | Riferimento lessicale congelato; stop words e regex confrontate con il DAO. Compilazione Kotlin OK. |
| 0.4 | PASS | Test strumentali Debug su M e L, schemi root e lite. Tutti passano. |
| 0.5 | PASS | `PerfTrace` ha prodotto i tempi Debug riportati sopra. Ora vive solo in `androidTest`. |
| 0.6 | PASS | Golden S root e lite generati sul device. 1205 righe per file. |
| 0.7 | PASS | Trasporto scelto e documentato sopra. |
| 0.8 | PASS | Baseline Release DAO su Root S/M/L e Lite M/L, tre run ciascuno. Copertura S/M/L soddisfatta. Cache fredda non garantita; confronto C-2 con `origin/master` riportato sotto. |

Verifica configurazione Release strumentabile, 2026-11-27, Samsung SM-A366B / Android 17:

| Verifica | Esito | Evidenza |
|---|---|---|
| Build APK target/test | PASS | `assembleRelease assembleReleaseAndroidTest -PreleaseAndroidTest=true`, upload mapping escluso. R8 e resource shrinking eseguiti. |
| Root S, 50.000 righe, seed 1 | PASS | Tre run di `measuresRootSmallDatabaseForBaseline` via `am instrument`; golden esatto. Il run seed 42 precedente e' escluso: non corrisponde ai golden. |
| ABI condivisa | PASS | `SharedRuntimeClassLoadingTest`: loader coerenti, interfacce mantenute, `target=com.whatstats debuggable=false dao=rh0`. |
| Golden S root/lite | PASS | `generatesSmallDatasetGoldens`, seed 1; output confrontato byte per byte con i golden versionati. |
| Isolamento APK | PASS | 58 classi con nome `kotlin.*` nel target, nessuna classe `androidx.test.*`; DAO offuscato. Non rappresenta l'intera stdlib. Certificati APK coincidenti. |
| Compatibilita' ordinaria | PASS | Senza proprieta' esistono ancora solo i task AndroidTest Debug; lo smoke test passa anche in Debug. `ktlintCheck`, compilazione Kotlin Debug/Release e `testDebugUnitTest` passano (test JVM up-to-date). |
| Dataset M/L Release | PASS | Tre run su Root e Lite M/L. Mediane e limiti registrati sopra. |
| Cache fredda controllata | NON ESEGUITO | La baseline registra lo stato della cache, ma non garantisce una cache fredda. I tempi restano validi come misure osservate, non come cold-start. |
| C-2 end-to-end pre-Fase 2 | PARZIALE | Confronto con `origin/master` precedente alle Fasi 1 e 2 eseguito il 2026-11-30. Non e' disponibile uno snapshot finale della Fase 1; il confronto non isola l'effetto della Fase 2. |

Report Fase 1, patch 1.1-1.6:

| Test | Livello | Comando | Esito | Evidenza |
|---|---|---|---|---|
| A-1, estrazione emoji | A | `./gradlew :app:testDebugUnitTest --tests 'com.whatstats.domain.lexical.EmojiExtractorTest' -x :app:uploadCrashlyticsMappingFileRelease` | PASS | 131.072 code point BMP/piano 1, 10.000 sequenze fuzz seed 42, casi ZWJ/keycap/flag/surrogati; output identico al riferimento congelato. |
| A-2, A-3, tokenizer | A | `./gradlew :app:testDebugUnitTest --tests 'com.whatstats.domain.lexical.LexicalAccumulatorTest' -x :app:uploadCrashlyticsMappingFileRelease` | PASS | 846.432 stringhe in sei contesti, 300.000 stringhe fuzz seed 42, output parole ed emoji identico al riferimento congelato. |
| A-4, merge e mese | A | stesso comando di A-2/A-3 | PASS | 7 accumulatori uniti; conteggi globali/mensili parole ed emoji confrontati col riferimento. Sei fusi orari verificati su bordi mensili e DST. |
| A-5, aggregazione emoji per mittente | A | `./gradlew :app:testDebugUnitTest --tests 'com.whatstats.domain.lexical.SenderEmojiAccumulatorTest' -x :app:uploadCrashlyticsMappingFileRelease` | PASS | Output e ordine confrontati con `LegacyLexicalReference`; 500.000 testi generati senza conservarli. Heap dopo GC: 18.757.568 byte su soglia 67.108.864 byte. |
| A-4, merge indice mensile | A | `./gradlew :app:testDebugUnitTest --tests 'com.whatstats.domain.lexical.MonthlyFrequencyIndexMergerTest' -x :app:uploadCrashlyticsMappingFileRelease` | PASS | Somme corrette; mappa base intatta; le mappe dei mesi non modificati sono riusate. Delta vuoto non copia l'indice. |
| A-8, parimerito top-N | A | incluso in `:app:testDebugUnitTest` | PASS | `LexicalRankingTest`: frequenza decrescente, chiave crescente; ordine uguale con mappe inserite in ordini diversi. |
| Formattazione, compilazione, suite JVM | A | `./gradlew ktlintCheck :app:compileDebugKotlin :app:compileReleaseKotlin :app:testDebugUnitTest -x :app:uploadCrashlyticsMappingFileRelease` | PASS | ktlint, compilazione Debug/Release e `testDebugUnitTest` completati. |
| Golden attivita' legacy S/M root/lite | C | `am instrument -w -r -e class com.whatstats.perf.MessageDaoPerfTest#matchesLegacyActivityDistributionsOnSmallAndMediumDatabases com.whatstats.test/androidx.test.runner.AndroidJUnitRunner` | PASS | Golden S completi e golden M globali + chat 1 (piu' grande nei dataset) generati prima della rimozione DAO. C-1 li confronta col nuovo aggregatore; nessuna query legacy resta nel test. |
| Class loading Release | C | `am instrument -w -r -e class com.whatstats.perf.SharedRuntimeClassLoadingTest com.whatstats.test/androidx.test.runner.AndroidJUnitRunner` | PASS | `OK (1 test)`, `INSTRUMENTATION_CODE: -1`. |
| C-1, soglia e merge | C | `am instrument -w -r -e class com.whatstats.perf.MessageDaoPerfTest#keepsSubThresholdDatabaseEquivalentAcrossWorkerLimits com.whatstats.test/androidx.test.runner.AndroidJUnitRunner` | PASS | Build finale. Root S contiene 42.410 testi: sotto 50.000 resta sequenziale e il delta coincide. |
| C-1, parita' worker | C | `am instrument -w -r -e class com.whatstats.perf.MessageDaoPerfTest#producesSameLexicalDeltaAcrossWorkerCountsOnMediumDatabase com.whatstats.test/androidx.test.runner.AndroidJUnitRunner` | PASS | Build finale. Root M: delta globali e mensili identici con 1, 2 e 3 worker. |
| C-1, emoji mittente | C | `am instrument -w -r -e class com.whatstats.perf.MessageDaoPerfTest#matchesLegacySenderEmojiAggregationOnSmallDatabases com.whatstats.test/androidx.test.runner.AndroidJUnitRunner` | PASS | Samsung SM-A366B / Android 17, Release R8 opt-in. Output globale e per due chat coincide col riferimento legacy su Root S e Lite S. |
| C-4, cancellazione | C | `am instrument -w -r -e class com.whatstats.perf.MessageDaoPerfTest#stopsLexicalScanWhenCancelled com.whatstats.test/androidx.test.runner.AndroidJUnitRunner` | PASS | Build finale, Root L. `CancellationException` a 4.000 righe. Arresto in 505 ms. Nessun delta restituito. |
| C-5, progress | C | `am instrument -w -r -e class com.whatstats.perf.MessageDaoPerfTest#reportsMonotonicLexicalProgressOnLargeDatabase com.whatstats.test/androidx.test.runner.AndroidJUnitRunner` | PASS | Build finale, Root L. Progress monotono da 0 a 100, almeno 20 aggiornamenti. Tempo test: 16.782 ms, inclusi copia e apertura DB. |
| C-3, tokenizer su Android | C | `adb -s adb-RFCY81GL5CW-cBK1vR._adb-tls-connect._tcp shell am instrument -w -r -e class com.whatstats.perf.PhaseOneCompatibilityTest#matchesLegacyTokenizerOnAndroidAcrossCodePointsAndFuzz com.whatstats.debug.test/androidx.test.runner.AndroidJUnitRunner` | PASS | Samsung SM-A366B / Android 17, Debug. Mappe parole identiche al riferimento su 846.432 input code-point/context e 300.000 stringhe fuzz. Durata: 662.471 ms. |
| C-6, compatibilita' indice mensile | C | `adb -s adb-RFCY81GL5CW-cBK1vR._adb-tls-connect._tcp shell am instrument -w -r -e class com.whatstats.perf.PhaseOneCompatibilityTest#readsLegacyMonthlyIndexAndWritesLegacyCompatibleFormat com.whatstats.debug.test/androidx.test.runner.AndroidJUnitRunner` | PASS | Samsung SM-A366B / Android 17, Debug. Il reader corrente legge il formato legacy; il writer corrente produce un file letto dal reader legacy e dal reader corrente. |
| Formattazione e compilazioni dopo 1.6 | A/C | `./gradlew ktlintFormat ktlintCheck :app:compileDebugKotlin :app:compileReleaseKotlin :app:testDebugUnitTest --tests 'com.whatstats.domain.lexical.MonthlyFrequencyIndexMergerTest' :app:compileReleaseAndroidTestKotlin -PreleaseAndroidTest=true -x :app:uploadCrashlyticsMappingFileRelease` | PASS | ktlint, compilazioni Debug/Release, test merger e compilazione AndroidTest Release. Eseguito il 2026-11-28. |
| Controllo lessicale A/B Root L, 1 worker | C | `./tools/perf/run_lexical_control.sh` | PASS, 6 run | Samsung SM-A366B / Android 17, Release R8. Test `measuresCurrentDaoMethodsOnMediumAndLargeDatabases` e `measuresLexicalWorkerCountsOnLargeDatabase`, alternati A1/B1, A2/B2, A3/B3. Sei test: `OK (1 test)`, `INSTRUMENTATION_CODE: -1`; termica 0 per ogni run. Valori e temperature nella tabella sotto. |
| C-2 end-to-end dopo la sola Fase 1 | C | non eseguito | NON ESEGUITO | Non e' disponibile uno snapshot finale Phase 1. Il confronto con `origin/master` e' riportato sotto e misura entrambe le fasi insieme. |

Report Fase 2, patch 2.1-2.4, Samsung SM-A366B / Android 17, Release R8:

Decisione del proprietario (2026-11-30): mantenere entrambi gli indici coprenti. I risultati e i costi della scelta sono riportati in sezione 8.

| Test | Livello | Comando | Esito | Evidenza |
|---|---|---|---|---|
| A-6/A-7, aggregatore attivita' | A | `./gradlew ktlintCheck :app:compileDebugKotlin :app:compileReleaseKotlin :app:compileReleaseAndroidTestKotlin :app:testDebugUnitTest --tests 'com.whatstats.domain.activity.ActivityAggregatorTest' --rerun-tasks -PreleaseAndroidTest=true -x :app:uploadCrashlyticsMappingFileRelease` | PASS | `BUILD SUCCESSFUL`; verifica sei fusi orari, bordi DST, regole mittente, orfani, ordinamento e timestamp zero. |
| B-1, oracolo timezone | B | `python3 tools/perf/activity_timezone_oracle.py --out /private/tmp/whatstat_activity_timezone_check.csv` + `cmp` col golden | PASS | Output SQLite uguale al golden versionato. |
| B-2/C-1, parita' distribuzioni | C | `am instrument -w -r -e class com.whatstats.perf.MessageDaoPerfTest#matchesLegacyActivityDistributionsOnSmallAndMediumDatabases com.whatstats.test/androidx.test.runner.AndroidJUnitRunner` | PASS | `OK (1 test)`, `INSTRUMENTATION_CODE: -1`; Root/Lite S e M coincidono con i golden legacy per distribuzioni globali e chat campione. |
| B-3, indici coprenti | C | `am instrument -w -r -e class com.whatstats.perf.MessageDaoPerfTest#usesCoveringActivityIndexesOnSmallDatabases com.whatstats.test/androidx.test.runner.AndroidJUnitRunner` | PASS | `OK (1 test)`, `INSTRUMENTATION_CODE: -1`; Root S e Lite S usano entrambi gli indici coprenti attesi. |
| B-4, tempi DAO legacy/aggregato | C | Test storico `measuresLegacyAndAggregatedActivityOnMediumAndLargeDatabases`, eseguito prima della patch 2.5 | PASS | `OK (1 test)`, `INSTRUMENTATION_CODE: -1`; quattro dataset, tre run per metrica. I tempi sotto restano evidenza storica; la misura legacy non e' piu' eseguibile dopo la rimozione. Il test corrente misura solo l'aggregatore. Misura calda dopo warmup; non e' C-2 end-to-end. |
| B-4, test corrente aggregato | C | `am instrument -w -r -e class com.whatstats.perf.MessageDaoPerfTest#measuresAggregatedActivityOnMediumAndLargeDatabases com.whatstats.test/androidx.test.runner.AndroidJUnitRunner` | PASS | Samsung SM-A366B / Android 17, Release R8. Quattro dataset M/L Root/Lite, warmup e tre run global/chat; `OK (1 test)`. |
| C-2, repository end-to-end | C | `am instrument -w -r -e class com.whatstats.perf.MessageDaoPerfTest#measuresRepositoryEndToEndOnLargeRootDatabase com.whatstats.test/androidx.test.runner.AndroidJUnitRunner` | PASS | `OK (1 test)`, `INSTRUMENTATION_CODE: -1`; Samsung SM-A366B / Android 17, APK Release R8. Tre run su Root L con cache azzerata prima di ogni metrica. |
| Lint e compilazioni | A/C | `./gradlew ktlintCheck :app:compileDebugKotlin :app:compileReleaseKotlin :app:compileReleaseAndroidTestKotlin -PreleaseAndroidTest=true -x :app:uploadCrashlyticsMappingFileRelease` | PASS | `BUILD SUCCESSFUL`, 2026-11-28. |
| Patch 2.6, robustezza indici (`RootIndexesTest`) | C | `./gradlew :app:installDebug :app:installDebugAndroidTest` + `adb shell am instrument -w -e class com.whatstats.data.db.RootIndexesTest com.whatstats.debug.test/androidx.test.runner.AndroidJUnitRunner` | PASS | Redmi Note 9 Pro / Android 12, Debug. `OK (2 tests)`: 10 indici su schema completo, `idx_call_log_jid` unico fallito senza `call_log` con entrambi i coprenti creati. |

Tempi B-4 in millisecondi. Le tre misure sono riportate nell'ordine effettivo; la mediana e' tra parentesi.

| Dataset | Globale legacy | Globale aggregato | Chat legacy | Chat aggregata |
|---|---:|---:|---:|---:|
| Root M | 14.071, 7.108, 12.794 (12.794) | 1.735, 2.756, 2.469 (2.469) | 1.529, 835, 916 (916) | 81, 80, 80 (80) |
| Root L | 44.520, 28.968, 46.022 (44.520) | 6.834, 7.001, 13.811 (7.001) | 2.203, 5.099, 5.011 (5.011) | 320, 301, 630 (320) |
| Lite M | 13.607, 7.503, 13.365 (13.365) | 1.451, 2.399, 1.948 (1.948) | 753, 1.350, 995 (995) | 113, 83, 82 (83) |
| Lite L | 45.862, 48.008, 46.222 (46.222) | 12.576, 19.196, 7.570 (12.576) | 4.875, 3.620, 6.047 (4.875) | 303, 1.247, 710 (710) |

Il primo B-4 non ha conservato i tempi: R8 rimuove `Log.i` in Release. `PerfTrace` ora scrive su stdout; il rerun ha salvato i valori in `tools/perf/logs/phase2-b4-activity-perftrace-live.log`. L'instrumentation completa e' in `tools/perf/logs/phase2-b4-activity-timings-rerun.log`. La cache SQLite non e' fredda: il test esegue warmup prima dei tre run e alterna l'ordine legacy/aggregato.

Tempi C-2 Root L in millisecondi. Ogni riga e' un run end-to-end. Cache Root azzerata prima di ogni metrica; lessicale globale e per chat usano un rebuild completo.

| Metrica | Run 1 | Run 2 | Run 3 | Mediana |
|---|---:|---:|---:|---:|
| Lessicale globale `getSlowGlobalStats` | 7135 | 6741 | 6812 | 6812 |
| `getQuickGlobalStats` senza cache | 4642 | 4429 | 4570 | 4570 |
| `getQuickChatStats` chat piu' grande | 360 | 355 | 337 | 355 |
| Lessicale chat `getSlowChatStats` | 1784 | 1881 | 1981 | 1881 |

Soglie C-2 usate in questa verifica storica: lessicale globale <= 25607 ms e `getQuickGlobalStats` <= 6660 ms, entrambe superate. `getQuickChatStats` <= 1102 ms, superata. Le soglie derivano dai tempi DAO e non da una baseline repository equivalente; il confronto repository omogeneo e' riportato sotto. Termica Android al termine: 0; temperatura AP corrente 30,1 C, skin 26,5 C. Log: `tools/perf/logs/phase2-c2-repository-rootL.log`.

Confronto repository con `origin/master`, 2026-11-30. Samsung SM-A366B / Android 17, Release R8, Root L sintetico seed 1, SHA-256 `25b37f00d57fe4cdd01e0d18d0d949d146ca13dc08cd9083ecfd1edc8fab147a`. Baseline: commit `dcbf19d4c00a566c06658a131988b83fdaf4ac69`, precedente alle Fasi 1 e 2. Stesso harness, tre run per versione e stessa app isolata `com.whatstats.benchmark`; i dati dell'app principale non sono stati modificati. Valori in millisecondi, nell'ordine di esecuzione.

| Metrica | Master: run 1, 2, 3 (mediana) | Attuale: run 1, 2, 3 (mediana) |
|---|---:|---:|
| Lessicale globale, ricostruzione completa | 156799, 167552, 143662 (156799) | 8950, 10677, 15730 (10677) |
| Dashboard, senza cache | 52388, 56374, 50479 (52388) | 15138, 11595, 4453 (11595) |
| Chat piu' grande, senza cache | 4959, 11307, 5733 (5733) | 353, 819, 367 (367) |
| Lettura repository Dashboard da cache | 25, 18, 17 (18) | 28, 19, 21 (21) |
| Lettura repository chat da cache | 11, 9, 11 (11) | 11, 10, 9 (10) |

Il confronto end-to-end include entrambe le fasi. Sulle mediane, il lessicale globale e' circa 14,7 volte piu' veloce, la Dashboard senza cache 4,5 volte e la chat senza cache 15,6 volte. Le mediane Dashboard/chat senza cache rispettano la soglia `baseline / 3`; i run sono variabili. I valori cache misurano il repository nello stesso processo dopo popolamento e verifica della presenza in DataStore, non apertura della schermata o avvio a processo freddo. La differenza Dashboard di 18 contro 21 ms e' compatibile con il rumore di misura e non dimostra una regressione. La cache SQLite non e' stata resa fredda; le versioni sono state eseguite in sequenza, senza alternanza. Entrambi i test: `OK (1 test)`; termica Android al termine 0. I risultati non isolano la sola Fase 2.

Confronto apertura Dashboard da cache, 2026-11-30. Samsung SM-A366B / Android 17, Release R8, Root L sintetico sopra. Baseline `dcbf19d4c00a566c06658a131988b83fdaf4ac69`; attuale `4df5878e`. Dieci coppie alternate baseline/attuale. Ogni avvio segue `force-stop` e verifica che il processo non sia presente. Cache dati prepopolata per entrambe le app; ogni run conferma un cache hit e 974.683 messaggi. Timer: dall'istante prima di `am start` sul device fino al primo `drawWithContent` della Dashboard con statistiche caricate. Dopo il disegno, il controllo verifica che l'app sia in primo piano.

| Versione | Run 1-10, ms | Mediana | Massimo |
|---|---|---:|---:|
| Baseline | 979, 911, 937, 989, 1590, 976, 970, 932, 972, 1008 | 974 | 1590 |
| Attuale | 967, 1006, 945, 901, 1344, 966, 1026, 951, 997, 899 | 966,5 | 1344 |

La mediana attuale e' inferiore di 7,5 ms. Rientra nel limite 6.6 `974 * 1,10 = 1071,4 ms` per questa misura: criterio cache della Fase 1 soddisfatto, con i limiti sotto. Nessuna modifica al codice di produzione. Stato termico Android 0 in tutti i run; AP corrente 35,0-41,1 C, skin corrente 31,6-34,3 C. Una serie precedente e' stata interrotta perche' il controllo del focus non era valido; i suoi valori sono esclusi.

Limiti: il marker segnala il primo disegno Compose, non la presentazione fisica dei pixel sul display. Il timer usa l'orologio del device e include avvio, ripristino DB e disegno. La cache del sistema operativo non e' stata azzerata. Le build di misura contengono marker temporanei e disabilitano entrambe il controllo della firma del DB WhatsApp reale, per non accedere ai dati personali. I due APK per il controllo manuale non contengono queste modifiche. Log e sorgenti dell'harness sono conservati nella cartella della sessione.

Misura costo indici, 2026-11-30. Samsung e Root L sopra, versione attuale Release R8. Tre coppie alternate senza/con i due indici coprenti; ogni apertura usa una nuova copia del DB sintetico. La copia contiene gia' gli altri otto indici standard e non contiene i due indici coprenti. Le build temporanee differiscono solo per la creazione dei due indici. Il timer include `WhatsAppDatabase.open()`, WAL, controlli degli indici e telemetria; esclude copia iniziale e checkpoint finale. Il test verifica gli otto indici standard e l'assenza o presenza dei due coprenti.

| Indici coprenti | Apertura, run 1-3 (ms) | Mediana (ms) | Dimensione dopo checkpoint |
|---|---|---:|---:|
| Senza | 65,587; 50,951; 49,621 | 50,951 | 207.638.528 byte |
| Con | 3438,238; 3214,830; 3509,201 | 3438,238 | 248.688.640 byte |

Le mediane differiscono di 3387,287 ms; il file DB cresce di 41.050.112 byte, circa 39,15 MiB (+19,77%). Il picco temporaneo di WAL non e' misurato. Il DB e' una copia nuova, ma la cache del sistema operativo non e' controllata. Sei test `OK (1 test)`; stato termico Android 0 dopo ogni run. I valori riguardano la creazione degli indici, non la riapertura di un DB gia' indicizzato.

Confronto aggregatore con e senza indici coprenti, 2026-11-30. Samsung SM-A366B / Android 17, Root L sintetico con SHA-256 indicato sopra, codice attuale Release R8 con keep rules AndroidTest. Due copie dello stesso DB: una senza i due indici, l'altra con entrambi. Gli altri otto indici restano invariati. Ogni scenario esegue un warmup per variante e cinque coppie alternate senza/con indici. Il timer misura `MessageDao.getActivityAggregates`, inclusi query, lettura cursore e aggregazione. Il test confronta l'intero risultato tra varianti a ogni coppia.

Il filtro seleziona dal `01/01/2024 00:00:00 UTC` al `31/12/2024 23:59:59.999 UTC`, estremi inclusi. La chat piu' grande ha `chat_row_id = 1`. I conteggi dell'aggregatore sono 974.682 globali e 129.638 per chat su tutto il periodo; 13.009 e 1.720 nel periodo filtrato.

| Scenario | Senza indici: run 1-5 (ms) | Mediana senza (ms) | Con indici: run 1-5 (ms) | Mediana con (ms) |
|---|---|---:|---|---:|
| Globale, tutto | 30550,26; 31271,70; 32143,67; 30975,97; 31023,54 | 31023,54 | 4879,64; 4833,14; 4748,25; 4882,27; 4837,69 | 4837,69 |
| Chat, tutto | 1461,99; 1503,75; 1516,77; 1470,05; 1457,67 | 1470,05 | 333,66; 337,40; 312,60; 336,22; 332,58 | 333,66 |
| Globale, filtro 2024 | 362,22; 371,88; 378,89; 357,27; 381,89 | 371,88 | 41,83; 38,93; 39,39; 35,60; 45,13 | 39,39 |
| Chat, filtro 2024 | 270,33; 277,16; 268,95; 271,81; 269,99 | 270,33 | 8,00; 5,42; 5,96; 5,80; 5,74 | 5,80 |

Con gli indici le mediane sono rispettivamente 6,41x, 4,41x, 9,44x e 46,64x piu' veloci. SQLite usa gli indici coprenti nei quattro piani; senza coprenti usa una scansione globale o l'indice `idx_message_chat_type_from` e un ordinamento temporaneo. La variante senza indici precede sempre quella con indici nella coppia; la cache del sistema operativo non e' controllata. Lo stato termico Android e' 0 prima, tra e dopo ogni coppia; al termine AP 38,8 C e skin 34,7 C. Un wake lock mantiene attiva la CPU durante il test. Esito: `OK (1 test)`. I log e il test sono nella cartella della sessione.

Decisione del proprietario (2026-11-30): mantenere entrambi gli indici coprenti. Su Root L, la mediana dell'aggregatore globale su tutto il periodo passa da 31.024 ms senza indici a 4.838 ms con indici. La creazione degli indici aggiunge 3.387 ms (circa 3,4 s) alla prima apertura e 41.050.112 byte (39,15 MiB, circa 39 MiB) al database. Gli indici restano nel codice.

Controllo manuale Livello D: **PARZIALE**. Il 2026-11-30 sono state installate sul Redmi Note 9 Pro con Android 12 due build Debug: baseline `dcbf19d4c00a566c06658a131988b83fdaf4ac69` e attuale `a31ba009` dal branch `perf-test`. I package sono `com.whatstats.benchbaseline` e `com.whatstats.benchcurrent`. I package `com.whatstats` e `com.whatstats.debug` sono rimasti installati e invariati.

WhatsApp e' stato force-stoppato; Wi-Fi e dati mobili erano disattivati durante entrambe le estrazioni. Il permesso root e' stato concesso a entrambe le app. Il DB e' rimasto nelle directory private del Redmi; non e' stato trasferito fuori dal telefono. Le build usano il progetto Firebase fittizio `whatstat-leveld-offline`, non dichiarano il permesso `INTERNET` e disattivano raccolta Analytics, Crashlytics e auto-init FCM.

Entrambe le app hanno estratto lo stesso DB. La Dashboard mostra 1.144.790 messaggi, 265 chat, 606 contatti e 40.627 media. Il file `msgstore.db`, dopo la creazione degli indici, misura 784.920.576 byte nella baseline e 833.978.368 byte nell'attuale. Dopo i test restano 2,7 GB liberi su `/data` (98% usato).

Ripristino `com.whatstats.benchcurrent`, 2026-11-30: reinstallata la build Debug `benchcurrent`. L'accesso Root e l'estrazione sono terminati; la Dashboard si e' aperta. `msgstore.db` resta sul Redmi e misura 834.056.192 byte. La Dashboard mostra 1.144.806 messaggi e 40.627 media. Rispetto allo snapshot Attuale usato nelle misure precedenti (1.144.790 messaggi, 833.978.368 byte), il nuovo snapshot contiene 16 messaggi in piu' e misura 77.824 byte in piu'. La causa della differenza non e' stata isolata. I benchmark precedenti restano riferiti allo snapshot precedente: il nuovo DB non dimostra parita' con la baseline. Nessun dato del DB e' stato trasferito fuori dal telefono. La build installata non dichiara `android.permission.INTERNET` e non puo' inviare telemetria o report Crashlytics via rete. I package `com.whatstats`, `com.whatstats.debug` e `com.whatstats.benchbaseline` risultano ancora installati.

Tutti i tempi sono singoli run Debug e sono confrontabili solo tra queste due build. Il timer misura l'intervallo dal caricamento del ViewModel ai dati pronti; non include avvio del processo o primo disegno. La baseline e' stata eseguita prima; la cache del sistema operativo non e' stata azzerata. Lo stato termico non e' stato registrato.

| Controllo | Baseline Debug | Attuale Debug | Confronto / esito |
|---|---|---|---|
| Dashboard, primo calcolo con cache app vuota | 32.570 ms | 16.082 ms | Singolo run; ordine non alternato |
| Dashboard, ricaricamento dopo il primo calcolo | 508 ms | 555 ms | Attuale +47 ms; dati pronti nel ViewModel |
| ChatDetail, chat piu' grande | 158.993 ms | 24.808 ms | Chat da 429.211 messaggi; conteggi uguali |
| Analisi lessicale globale, cache vuota | 321.841 ms | 28.365 ms | Conteggi delle liste uguali |
| Messaggi / chat / contatti / media | 1.144.790 / 265 / 606 / 40.627 | 1.144.790 / 265 / 606 / 40.627 | Uguali |
| Media messaggi al giorno | 254,5 | 254,5 | Valori UI uguali; raw 254,45897 e 254,45885 |
| Ora piu' attiva / giorno / streak Dashboard | 22 / 0 / 4.212 | 22 / 0 / 4.212 | Uguali |
| Top 20 parole: frequenze | 20 conteggi | 20 conteggi | Vettori uguali; testi omessi |
| Top 20 emoji: conteggi | 20 conteggi | 20 conteggi | Vettori uguali; simboli omessi |
| Top 20 sticker: conteggi | 20 conteggi | 20 conteggi | Vettori uguali; etichette omesse |
| Distribuzioni Dashboard: ore, giorni, mesi e anni | Vettori uguali | Vettori uguali | Conteggi riportati sotto |
| ChatDetail: messaggi / inviati / ricevuti | 429.211 / 43.263 / 385.948 | 429.211 / 43.263 / 385.948 | Uguali |
| ChatDetail: parole inviate/ricevute, emoji inviate/ricevute, media, audio, video | 267.116 / 2.426.305 / 4.470 / 39.478 / 8.923 / 460 / 373 | 267.116 / 2.426.305 / 4.470 / 39.478 / 8.923 / 460 / 373 | Uguali |
| ChatDetail: graduatorie e distribuzioni | Vettori uguali | Vettori uguali | Parole, emoji, sticker e grafici; etichette omesse |
| Dimensione `msgstore.db` dopo gli indici | 784.920.576 byte (748,56 MiB) | 833.978.368 byte (795,34 MiB) | Attuale +49.057.792 byte |
| Spazio libero dopo i test | 2,7 GB | 2,7 GB | `/data`, 98% usato |
| Filtri Dashboard | ESEGUITO | ESEGUITO | Tempi e conteggi sotto; misure Debug |
| Filtri ChatDetail, chat piu' grande | PARZIALE | PARZIALE | 30 giorni, 6 mesi e Anno provati; intervallo personalizzato non riportato; dettagli sotto |
| Lite: import dello stesso ZIP | ESEGUITO | ESEGUITO | Conferma utente: prova con lo stesso ZIP riuscita |
| Grafici, tooltip e dettaglio esteso | NON ESEGUITO | NON ESEGUITO | Rischio basso (parita' `senderBreakdown`: 0 differenze su 172 barre); saltato per scelta del proprietario |
| ChatDetail: modalita' Per Persona | OK | OK (NON RIPRODOTTO) | Verificato ok; vuoto iniziale non riprodotto su nessuna delle due build, nessuna modifica al codice |
| Sticker Root: immagini visibili | NON VISIBILI | NON VISIBILI | Unico problema Dashboard: sticker contati correttamente ma immagini non visibili in Root (pre-esistente in tutte le build, in corso di diagnosi, fuori da questo lavoro) |
| Lite: rinomina ed eliminazione chat | NON ESEGUITO | NON ESEGUITO | Rischio basso; saltato per scelta del proprietario |
| Analisi lessicale: progresso e cancellazione | - | OK | `benchcurrent` ~25 s, percentuale sale, app fluida cambiando schermata, risultati e notifica OK; chiusura forzata a meta': fatta, ok. Nota pre-esistente (UI invariata): tornando in Dashboard riappare "Avvia analisi" mentre l'analisi continua e a fine analisi i risultati arrivano dalla cache; manca pulsante Annulla |

### Filtri periodo

I filtri Dashboard sono stati provati in entrambe le build. Il riepilogo disponibile riporta un valore per filtro e build; ripetizioni e stato termico non sono documentati. Questi tempi Debug non verificano le soglie Release.

| Filtro Dashboard | Baseline Debug | Attuale Debug | Messaggi / media, uguali nelle due build |
|---|---:|---:|---:|
| 30 giorni | 3.622 ms | 834 ms | 7.473 / 509 |
| 6 mesi | 3.513 ms | 859 ms | 44.856 / 2.318 |
| Anno | 5.046 ms | 1.070 ms | 93.382 / 4.503 |
| Personalizzato 01/01/2024-31/12/2024 | 6.039 ms | 1.449 ms | 118.816 / 4.691 |

Per ChatDetail, i filtri sono stati provati sulla chat piu' grande, con 429.211 messaggi. Baseline ha valori per Tutto, 30 giorni, 6 mesi e Anno; Attuale ha valori per 30 giorni, 6 mesi e Anno. L'utente ha misurato i filtri Attuale da 30 giorni e 6 mesi rispettivamente in circa 1.480 e 2.330 ms. Il filtro personalizzato non e' stato riportato. I tempi annuali restano stime manuali.

| Filtro ChatDetail | Baseline Debug | Attuale Debug | Conteggio / esito |
|---|---:|---:|---|
| Tutto, da cache | 745 ms | Non misurato con la stessa condizione di cache | 429.211 messaggi |
| 30 giorni | 6.319 ms | Circa 1.480 ms | 2.986 messaggi Baseline; conteggio Attuale non riportato |
| 6 mesi | 10.698 ms | Circa 2.330 ms | 42.223 messaggi Baseline; conteggio Attuale non riportato |
| Anno | Circa 18 s | Circa 5 s | Completato in entrambe; conteggi coincidenti, conferma manuale dell'utente |
| Intervallo personalizzato | NON ESEGUITO | NON ESEGUITO | Non riportato |

Il controllo `Tutto` da cache e' separato dalla misura ChatDetail principale; il report non documenta condizioni di cache identiche, quindi i tempi non sono direttamente confrontabili. I nuovi tempi 30 giorni e 6 mesi sono singole misure riferite dall'utente; conteggi Attuale, metodo di cronometraggio, cache e stato termico non sono stati forniti. I tempi annuali sono approssimativi; l'utente conferma conteggi coincidenti, senza valori specifici.

Il test con lo stesso ZIP e' riuscito. In Root, la modalita' "Tutti" dell'Attuale mostra parole, emoji e conteggi sticker; il filtro era `Tutto`. Nel primo test "Per Persona" non restituiva risultati per nessuna delle tre categorie. Al controllo successivo, la ricerca sticker ha restituito conteggi; parole ed emoji per-persona non sono state riconfermate. L'utente segnala un problema anche in Dashboard, senza indicare sezione o risultato preciso. La Dashboard mostra analisi lessicale aggregata, senza modalita' "Per Persona"; le viste sticker Dashboard e ChatDetail usano entrambe `InteractiveStickerCloud`. Le immagini sticker non sono visibili in Root su Baseline, Attuale o Release ufficiale: il problema di visualizzazione e' distinto dai conteggi. La causa del problema UI non e' stata verificata. Non sono stati forniti nomi, contatti o testi.

Un precedente run automatizzato sulla baseline non aveva prodotto risultati entro 240 s; al controllo il processo era ancora attivo e usava il 106% di CPU. Il successivo test manuale dell'utente ha completato in circa 18 s sulla baseline e 5 s sull'Attuale. La causa della differenza tra i run non e' stata isolata.

Il caso piu' lento misurato e' il filtro annuale di ChatDetail sulla build baseline, non l'apertura Dashboard. `getSlowChatStats` avvia piu' statistiche sul periodo selezionato. `getWordsAndEmojis` legge `text_data` e tokenizza parole ed emoji in Kotlin; `getEmojiStatsBySender` legge di nuovo i testi per mittente. I risultati non isolano quale query domini. Riferimenti: `app/src/main/java/com/whatstats/data/repository/AnalyticsRepository.kt` e `app/src/main/java/com/whatstats/data/db/dao/MessageDao.kt`.

Conteggi dei vettori globali. I valori sono in ordine di output; la build Attuale restituisce gli stessi vettori. Non sono stati registrati testi, simboli emoji o etichette personali.

```text
Dashboard ore: 21997,5257,2083,380,356,428,862,4018,16675,33153,48855,51857,59130,72658,88607,64047,63971,68719,68933,81056,94524,103135,120805,73284
Dashboard giorni settimana: 194564,155076,148176,147118,148883,157800,193173
Dashboard giorni mese: 41187,35470,35680,38255,38080,39694,41827,40328,36780,39945,37546,38143,39679,37839,36416,36187,37443,35790,34489,37371,36562,37183,36944,36308,35245,37741,35879,36955,34699,34634,24491
Dashboard mesi: 88625,103562,92450,81212,84025,96638,97667,127242,101944,89308,90264,91853
Dashboard anni: 22840,108561,69241,64976,81889,93969,104300,95754,84068,118107,119127,97476,84482
Lessicale frequenze parole: 30055,19759,16925,15736,14714,14398,14184,13784,12168,11162,11000,10658,10200,9695,9103,8594,8438,8437,8423,8326
Lessicale conteggi emoji: 35399,23113,13904,13602,13073,12033,7308,5159,4923,4125,4015,3614,3534,3387,3363,3227,3169,3148,3133,2868
Lessicale conteggi sticker: 1094,232,114,103,82,74,72,65,61,48,47,43,39,37,36,35,33,32,27,27
```

Confronto parita' su snapshot condiviso, 2026-12-01, Redmi Note 9 Pro, build Debug `benchbaseline` e `benchcurrent` (`stats_cache_root.preferences_pb`). Zero differenze su tutti i campi, vettori ed etichette confrontati (60 voci `global_slow_v4` e 150 voci lessicali chat 80 identiche anche per testo/simbolo e posizione).

| Controllo | Baseline / Attuale | Esito |
|---|---|---|
| Dashboard: messaggi / chat / contatti / media | 1.144.844 / 265 / 606 / 40.629 | PASS (0 diff) |
| Dashboard: ora / giorno / streak | 22 / 0 / 4.213 | PASS (0 diff) |
| Dashboard: distribuzioni ore, giorni, mesi, anni | 24 / 7 / 31 / 12 / 13 bucket | PASS (0 diff) |
| Dashboard: top 20 parole / emoji / sticker (`global_slow_v4`) | 60 etichette + conteggi | PASS (0 diff) |
| ChatDetail (chat 80): totali / inviati / ricevuti | 429.218 / 43.263 / 385.955 | PASS (0 diff) |
| ChatDetail (chat 80): parole inv/ric, emoji inv/ric | 267.116 / 2.426.330, 4.470 / 39.478 | PASS (0 diff) |
| ChatDetail (chat 80): media / audio / video, responseMs, starters | 8.924 / 460 / 373, 1.001.489, 735 / 5.354 | PASS (0 diff) |
| ChatDetail (chat 80): distribuzioni + top 50 parole/emoji/sticker | 236 righe + 150 etichette | PASS (0 diff) |
| `senderBreakdown` distribuzioni (`global_stats_v5` + `chat_quick_80_v4`) | 10 distribuzioni, 172 barre | PASS (0 diff: insieme, conteggi, ordine) |
| Casi limite: periodo senza messaggi e chat solo media | Test JVM (`ActivityAggregatorTest`, `LexicalAccumulatorTest`) | PASS (coperti da test JVM; query su DB reale non eseguita: nessuno strumento sul Redmi) |

Il tempo di apertura iniziale degli indici e' stato misurato una volta sulla build Attuale, usando una copia privata del DB sul Redmi. Il test ha rimosso gli 8 indici standard e i 2 coprenti, compattato la copia con `VACUUM` e misurato il primo `WhatsAppDatabase.open()`. Il tempo e' 12.889 ms (12,9 s); il file passa da 681.451.520 a 809.062.400 byte, con una crescita di 127.610.880 byte (121,70 MiB). La copia temporanea e' stata rimossa dal telefono dopo il test.

### Chiamate repository e DAO sul Redmi

Le misure del 2026-11-30 usano il Redmi Note 9 Pro, Android 12, build Debug isolata `com.whatstats.benchcurrent` e DB WhatsApp reale. Il file sorgente misura 833.978.368 byte; contiene 1.144.790 messaggi e 265 chat. La chat piu' grande contiene 429.211 messaggi. Il DB e le copie temporanee sono rimasti nella directory privata dell'app; nessun database e' stato trasferito fuori dal telefono. Le copie temporanee sono state rimosse al termine dei test.

La build di misura non dichiara `INTERNET` e usa il progetto Firebase fittizio gia' descritto sopra. Lo stato termico Android e' rimasto 0. `dumpsys thermalservice` non ha fornito temperature AP/skin: l'HAL non era pronto e non risultavano letture cached.

Ogni run ha svuotato le cache Root e lessicale necessarie alla misura; lo snapshot iniziale della cache Root e' stato ripristinato alla fine. `getSlowGlobalStats` non e' stato eseguito, per mantenere il calcolo Dashboard senza lessicale. La cache lessicale e' stata svuotata a ogni run di `getSlowChatStats`, che ha quindi ricostruito l'indice. I metodi repository e DAO possono lavorare in parallelo: le durate annidate o concorrenti si sovrappongono e non vanno sommate.

La tabella riassume i tempi totali delle tre chiamate. I valori sono in millisecondi.

| Metodo | Run 1 | Run 2 | Run 3 | Mediana |
|---|---:|---:|---:|---:|
| `getQuickGlobalStats`, senza lessicale | 15.127,572 | 14.527,873 | 14.541,780 | 14.541,780 |
| `getQuickChatStats`, chat piu' grande | 3.633,898 | 3.408,828 | 3.502,072 | 3.502,072 |
| `getSlowChatStats`, chat piu' grande | 15.100,853 | 16.478,396 | 16.458,190 | 16.458,190 |

### Misure `benchrelease` non debuggable sul Redmi

Misure del 2026-12-01 su Redmi Note 9 Pro, Android 12, build `benchrelease` (`com.whatstats.benchrelease`, build non piu' nel repo, vedi sottosezione), snapshot condiviso `1.144.844` messaggi, chat piu' grande `chat_row_id = 80` con `429.218` messaggi.

**Nota di configurazione:** non e' una vera release (`isDebuggable = false`, `isMinifyEnabled = false`, `isShrinkResources = false`, firma debug, `INTERNET` rimosso, telemetria Firebase spenta).

**Strumentazione temporanea (non committata, salvata fuori dal repo):** trigger `bench_run` in `MainActivity.onCreate` su `Dispatchers.IO`, `clearRootCache(resetWordIndexes = true)` prima di ogni run, misura con `SystemClock.elapsedRealtimeNanos()` su `WhatStatBench`. Differenza rispetto alle misure Debug precedenti: include `getSlowGlobalStats` nella stessa sequenza e non ripristina lo snapshot cache iniziale al termine. `dumpsys thermalservice` non espone temperature AP/skin su questo HAL.

| Metodo | Run 1 (ms) | Run 2 (ms) | Run 3 (ms) | Mediana `benchrelease` | Mediana Debug |
|---|---:|---:|---:|---:|---:|
| `getQuickGlobalStats` | 13.952,234 | 13.517,669 | 13.734,928 | 13.734,928 (13,7 s) | 14.541,780 (14,5 s) |
| `getQuickChatStats` (chat 80) | 3.291,609 | 3.049,279 | 3.276,459 | 3.276,459 (3,3 s) | 3.502,072 (3,5 s) |
| `getSlowChatStats` (chat 80) | 15.891,842 | 15.692,077 | 15.313,467 | 15.692,077 (15,7 s) | 16.458,190 (16,5 s) |
| `getSlowGlobalStats` (cache vuota) | 17.611,725 | 17.384,040 | 16.157,983 | 17.384,040 (17,4 s) | 28.365 (28,4 s, singolo run) |

### Build di misura (non nel repo)

I build type `benchcurrent` e `benchrelease` sono stati rimossi dal repo dopo le misure. Per ricrearli localmente:
- **`benchcurrent`** in `app/build.gradle.kts`: `initWith(getByName("debug"))`, `applicationIdSuffix = ".benchcurrent"`, `signingConfig = signingConfigs.getByName("debug")`, `manifestPlaceholders["CRASHLYTICS_COLLECTION_ENABLED"] = "false"`.
- **`benchrelease`** in `app/build.gradle.kts`: `initWith(getByName("release"))`, `isDebuggable = false`, `isMinifyEnabled = false`, `isShrinkResources = false`, `applicationIdSuffix = ".benchrelease"`, `signingConfig = signingConfigs.getByName("debug")`, `manifestPlaceholders["CRASHLYTICS_COLLECTION_ENABLED"] = "false"`.
- **Manifest** (`app/src/<buildType>/AndroidManifest.xml`): `<uses-permission android:name="android.permission.INTERNET" tools:node="remove" />` e `<meta-data>` per disattivare `firebase_analytics_collection_enabled` (`false`), `firebase_analytics_collection_deactivated` (`true`), `firebase_crashlytics_collection_enabled` (`false`) e `firebase_messaging_auto_init_enabled` (`false`).
- **Firebase finto** (`app/src/<buildType>/google-services.json`): progetto fittizio `whatstat-leveld-offline` con `package_name` uguale a `com.whatstats.<buildType>`.

Le tabelle seguenti elencano le singole chiamate misurate, ordinate per durata del Run 1. Le colonne riportano i tre run, in millisecondi.

| Chiamata in `getQuickGlobalStats` | Run 1 | Run 2 | Run 3 |
|---|---:|---:|---:|
| `MessageDao.getActivityAggregates` | 14.806,773 | 14.427,283 | 14.449,942 |
| `MessageDao.getMediaCount` | 2.532,411 | 196,929 | 305,921 |
| `AnalyticsRepository.calculateLongestStreak` | 1.978,117 | 1.220,308 | 1.267,666 |
| `MessageDao.getActiveDates` | 1.972,767 | 1.214,464 | 1.267,309 |
| `ChatDao.getMostActiveChat` | 917,114 | 390,236 | 455,274 |
| `MessageDao.getTotalMessageCount` | 680,627 | 426,698 | 350,621 |
| `CacheManager.saveGlobalStats` | 162,893 | 67,946 | 50,912 |
| `ChatDao.getChatCount` | 102,223 | 0,442 | 0,912 |
| `ContactDao.resolveContactNames` | 55,679 | 12,172 | 13,763 |
| `ContactDao.getContactCount` | 14,890 | 0,588 | 0,809 |
| `CacheManager.getGlobalStats` | 2,478 | 0,345 | 1,468 |
| `ContactDao.resolveContactName` | 0,967 | 0,572 | 0,745 |
| `TelemetryRepository.setUserProperties` | 0,259 | 0,154 | 0,138 |

`MessageDao.getActivityAggregates` domina il calcolo Dashboard: 14,427-14,807 ms. La sezione seguente misura questo aggregatore con e senza gli indici coprenti.

| Chiamata in `getQuickChatStats` | Run 1 | Run 2 | Run 3 |
|---|---:|---:|---:|
| `MessageDao.getActivityAggregates` | 3.601,217 | 3.379,580 | 3.476,472 |
| `MessageDao.getMediaStats` | 1.735,027 | 1.106,682 | 1.227,503 |
| `MessageDao.getMessageCountForChat` | 1.612,741 | 1.341,495 | 1.411,612 |
| `MessageDao.getAverageMessageLength` | 1.581,050 | 617,590 | 704,937 |
| `CacheManager.saveChatQuickStats` | 15,543 | 17,953 | 13,807 |
| `MessageDao.getLastMessageTimestamp` | 7,621 | 1,603 | 1,605 |
| `MessageDao.getFirstMessageTimestamp` | 6,429 | 1,554 | 1,798 |
| `ContactDao.resolveContactNames` | 2,244 | 1,422 | 1,290 |
| `ChatDao.getChatBasicInfo` | 1,263 | 1,421 | 1,226 |
| `CacheManager.getChatQuickStats` | 0,437 | 1,119 | 0,889 |

`getSlowChatStats` avvia in parallelo le statistiche lessicali e le altre query. Le durate del wrapper, del repository e del DAO si sovrappongono.

| Chiamata lessicale in `getSlowChatStats` | Run 1 | Run 2 | Run 3 |
|---|---:|---:|---:|
| `getSlowChatStats.wordsAndEmojis` | 15.062,463 | 13.314,448 | 13.173,226 |
| `AnalyticsRepository.getEmojiStatsBySender` | 15.056,544 | 16.463,550 | 16.436,421 |
| `MessageDao.getEmojiStatsBySender` | 15.050,036 | 16.460,866 | 16.433,441 |
| `AnalyticsRepository.buildOrUpdateChatWordIndex` | 14.783,814 | 13.011,844 | 12.883,803 |
| `MessageDao.buildLexicalDeltaStream` | 14.607,131 | 12.855,053 | 12.729,513 |
| `MessageDao.getChatTextMessageCount` | 77,879 | 122,443 | 112,216 |

| Altra chiamata in `getSlowChatStats` | Run 1 | Run 2 | Run 3 |
|---|---:|---:|---:|
| `MessageDao.getConversationStartersBySender` | 6.534,754 | 10.844,026 | 11.931,013 |
| `MessageDao.getMessageCountBySender` | 4.930,623 | 5.462,423 | 5.335,384 |
| `MessageDao.getAverageResponseTime` | 4.541,660 | 4.228,840 | 4.154,233 |
| `MessageDao.getLongestMessage` | 3.744,377 | 3.646,780 | 3.830,176 |
| `MessageDao.getTopStickers` | 32,456 | 198,032 | 30,822 |
| `CacheManager.saveChatSlowStats` | 10,547 | 7,444 | 7,448 |
| `CacheManager.getChatSlowStats` | 2,711 | 0,413 | 1,649 |
| `ChatDao.getChatBasicInfo` | 2,672 | 0,670 | 2,227 |
| `ContactDao.resolveContactNames.emojiSenders` | 1,405 | 1,348 | 1,449 |
| `ContactDao.resolveContactNames.senders` | 0,911 | 0,677 | 0,604 |
| `ContactDao.resolveContactNames.starters` | 0,584 | 0,471 | 0,455 |
| `ContactDao.resolveLidToRealJid` | 0,409 | 0,314 | 0,376 |

La query non lessicale piu' lenta e' `MessageDao.getConversationStartersBySender`, con un massimo di 11.931 ms. Il rebuild lessicale resta la parte principale di `getSlowChatStats`.

### Costo dei due indici coprenti sul DB reale

Ogni ripetizione ha usato una copia fresca del DB nella directory privata dell'app. Prima del timer sono stati mantenuti gli otto indici standard, rimossi solo `idx_message_cover_global` e `idx_message_cover_chat`, poi eseguito `VACUUM`. Il timer comprende la creazione dei soli due indici coprenti.

| Run | Creazione, ms | Dimensione dopo `VACUUM`, byte | Dimensione con i due indici, byte | Delta, byte | Stato termico prima/dopo |
|---|---:|---:|---:|---:|---:|
| 1 | 3.190,704 | 760.008.704 | 809.062.400 | 49.053.696 | 0 / 0 |
| 2 | 3.001,516 | 760.008.704 | 809.062.400 | 49.053.696 | 0 / 0 |
| 3 | 2.959,055 | 760.008.704 | 809.062.400 | 49.053.696 | 0 / 0 |

La mediana di creazione e' 3.001,516 ms; il delta e' 46,78 MiB. La copia si compattava a 760.008.704 byte prima della creazione: la sua dimensione non coincide con il DB sorgente da 833.978.368 byte. Questa misura isola i due indici coprenti e non sostituisce la precedente misura di apertura iniziale con tutti gli indici.

### Aggregatore A/B con e senza indici coprenti

Il test ha usato due copie della stessa sorgente. La variante senza indici conserva gli otto indici standard; quella con indici conserva anche i due coprenti. Per ogni scenario sono stati eseguiti un warmup e cinque coppie alternate, prima senza e poi con gli indici. Il timer misura `MessageDao.getActivityAggregates`, inclusi query, cursore e aggregazione. Il test confronta l'intero risultato di ogni coppia.

Il filtro 2024 copre dal `01/01/2024 00:00:00 UTC` al `31/12/2024 23:59:59.999 UTC`, estremi inclusi. I conteggi restano uguali tra le varianti: 1.144.790 messaggi globali e 429.211 nella chat piu' grande su tutto il periodo; 119.120 e 55.021 nel filtro 2024. Tutti i 20 confronti hanno avuto risultati identici. Lo stato termico prima e dopo ogni query e' rimasto 0.

La tabella riporta ogni coppia in millisecondi, nel formato senza/con indici.

| Coppia | Globale, tutto | Chat piu' grande, tutto | Globale, 2024 | Chat piu' grande, 2024 |
|---|---:|---:|---:|---:|
| 1 | 53.657,708 / 14.226,665 | 11.576,118 / 3.194,305 | 2.969,976 / 576,036 | 1.283,585 / 272,599 |
| 2 | 53.991,481 / 14.132,737 | 11.597,675 / 3.213,526 | 2.938,262 / 562,389 | 1.296,606 / 269,928 |
| 3 | 53.940,984 / 14.177,943 | 11.533,708 / 3.189,582 | 2.943,077 / 564,115 | 1.289,831 / 269,327 |
| 4 | 53.979,592 / 14.135,208 | 11.603,447 / 3.205,514 | 2.935,617 / 577,348 | 1.291,118 / 270,341 |
| 5 | 54.014,611 / 14.197,114 | 11.647,354 / 3.211,916 | 2.912,545 / 563,978 | 1.299,015 / 268,653 |

Le mediane mostrano il rapporto tra le due varianti per ciascuno scenario.

| Scenario | Senza indici, mediana | Con indici, mediana | Velocita' relativa |
|---|---:|---:|---:|
| Globale, tutto | 53.979,592 ms | 14.177,943 ms | 3,81x |
| Chat piu' grande, tutto | 11.597,675 ms | 3.205,514 ms | 3,62x |
| Globale, 2024 | 2.938,262 ms | 564,115 ms | 5,21x |
| Chat piu' grande, 2024 | 1.291,118 ms | 269,928 ms | 4,78x |

La cache del sistema operativo non e' stata controllata. Le query sono state riscaldate prima delle coppie misurate. Queste misure non completano il controllo manuale del Livello D, che resta parziale.

Per la prova Lite usare lo stesso ZIP in entrambe le app. Il comando dell'app "Elimina Dati" rimuove anche i dati Root: non usarlo per svuotare solo la cache lessicale. Se compare un nuovo backup WhatsApp, non sostituire il DB importato durante questo confronto.

Controllo A/B eseguito sulla build corrente. Il file Root L ha SHA-256 `25b37f00d57fe4cdd01e0d18d0d949d146ca13dc08cd9083ecfd1edc8fab147a`. Ogni run ha usato lo stesso Samsung, la stessa sessione, termica Android 0, display ON e launcher in primo piano. Non risultavano finestre overlay.

| Run | Modo | Lessicale (ms) | Termica | AP HAL corrente (C) | Skin HAL corrente (C) | AP cached (C) | Skin cached (C) |
|---|---|---:|---:|---:|---:|---:|---:|
| A1 | A | 18.789 | 0 | 24,8 | 24,6 | 45,0 | 37,9 |
| B1 | B | 17.824 | 0 | 26,6 | 25,1 | 45,0 | 37,9 |
| A2 | A | 18.031 | 0 | 26,8 | 25,2 | 45,0 | 37,9 |
| B2 | B | 17.930 | 0 | 26,9 | 25,4 | 45,0 | 37,9 |
| A3 | A | 18.075 | 0 | 27,5 | 25,6 | 45,0 | 37,9 |
| B3 | B | 17.774 | 0 | 27,8 | 25,7 | 45,0 | 37,9 |

Mediana A: 18.075 ms. Mediana B: 17.824 ms. Differenza: 251 ms (1,4%). Le misure A/B sono simili e restano tra 17,8 e 18,8 secondi. La scansione a 51.759 ms non si riproduce; la regressione non e' confermata. Il precedente dato Root L dopo 1.2 era 17.477 ms: A e B risultano rispettivamente +3,4% e +2,0%.

Modo A copia Root L in cache e apre il DB `READONLY`, senza WAL. La misura invoca `buildLexicalDeltaStream(workerLimit = 1)` senza `rowCountHint`: il timer include la query interna `COUNT(*)`, `MIN(_id)`, `MAX(_id)` e la scansione. I controlli di conteggio del test avvengono prima del timer.

Modo B copia lo stesso file, apre `READWRITE`, abilita WAL e calcola `getGlobalTextMessageCount()` prima del timer. Passa il conteggio come `rowCountHint`, quindi il timer misura la scansione senza il conteggio e senza `MIN(_id)` / `MAX(_id)`. Entrambi copiano lo stesso DB; cambia la modalita' di apertura e il lavoro incluso nel timer.

Il launcher era in primo piano e nessun overlay era visibile a ogni precheck. Un controllo processi prima della serie mostrava `com.adguard.android` e `com.example.netspeedoverlay` attivi in background. Non ho interrotto AdGuard VPN. Quindi posso attestare assenza di altre app in primo piano, non di tutti i servizi in background.

Su indicazione utente del 2026-11-28, mantenere questa serie con la nota. Nessun rerun rigoroso richiesto.

Log completi, ignorati da Git: `tools/perf/logs/whatstat-lexical-control-A{1,2,3}.log`, `tools/perf/logs/whatstat-lexical-control-B{1,2,3}.log` e `tools/perf/logs/whatstat-lexical-control-perftrace.log`. I tentativi senza misura restano nei file `*-precheck*.log` e `*-failed-abi.log`.

Misure Release dopo 1.2, Samsung SM-A366B / Android 17, seed 1. Il DAO esegue una scansione sequenziale. Ogni cella riporta prima misura / mediana, in millisecondi.

| Dataset | Lessicale | Globali, somma 5 DAO | Chat, somma 6 DAO |
|---|---:|---:|---:|
| Root M, 300.000 | 4804 / 4804 | 5381 / 5418 | 969 / 990 |
| Root L, 1.000.000 | 17452 / 17477 | 20395 / 20301 | 3361 / 3361 |

Confronto indicativo con la baseline Release della stessa configurazione: Root M lessicale 22.325 ms, Root L 76.822 ms. Le scansioni misurate dopo 1.2 risultano rispettivamente 4,65x e 4,40x piu' veloci. Il tempo totale delle query globali e per chat resta vicino alla baseline. La cache non e' stata svuotata o misurata: non considerare questi dati una conferma finale delle soglie 6.6. Run: `tools/perf/logs/whatstat-release-tokenizer-rootML-run{1,2,3}-instrument.log`; i tempi `WhatStatPerf` restano nel logcat del device.

Lite: un run combinato M/L e' passato, ma non e' stato ripetuto. E' seguito a tre benchmark CPU; il report termico successivo mostrava AP cached a 45 C e scocca a 37,9 C, con stato termico corrente 0. Tempi Lite esclusi dal confronto. Non dimostrano throttling attivo.

Misure Release della patch 1.4, Samsung SM-A366B / Android 17, Root L da 1.000.000 testi. DB copiato in cache, aperto READWRITE con WAL. Conteggio esatto letto prima del timer; tre run alternati per valore worker. Cache non controllata. Ogni cella riporta prima misura / mediana, in millisecondi.

| Worker | Lessicale, prima / mediana |
|---:|---:|
| 1 | 51.759 / 51.759 |
| 2 | 38.563 / 29.534 |
| 3 | 23.718 / 23.718 |

Riferimento Fase 0 Root L: 76.822 ms. Le soglie 6.6 richiedono al massimo 25.607 ms con 1 worker e 19.206 ms con 3. Il controllo sequenziale e il run a 3 worker non passano. Tre worker sono 2,18x piu' veloci del singolo worker in questa serie, ma non raggiungono la soglia assoluta. Stato termico Android al termine: 0; temperatura corrente AP 24,2 C, skin 25,4 C. Le soglie restano invariate.

Benchmark: `am instrument -w -r -e class com.whatstats.perf.MessageDaoPerfTest#measuresLexicalWorkerCountsOnLargeDatabase com.whatstats.test/androidx.test.runner.AndroidJUnitRunner`. Totale strumentazione: 302.046 ms. C-4, C-5 e parita' worker confermati sul build finale.

Nuova verifica soglie lessicali, 2026-11-30, Samsung SM-A366B / Android 17, Release R8. Root L, seed 1. Il percorso usa `measuresCurrentDaoMethodsOnMediumAndLargeDatabases`, DB copiato in cache, apertura READONLY, senza WAL e senza `rowCountHint`; timer include conteggi e limiti. Stessa configurazione del controllo A, quindi confrontabile con la baseline Release.

| Worker | Run 1 | Run 2 | Run 3 | Mediana | Soglia | Esito |
|---:|---:|---:|---:|---:|---:|---|
| 1 | 18.789 | 18.031 | 18.075 | 18.075 | 25.607 | PASS |
| 3 | 6.909 | 6.756 | 6.793 | 6.793 | 19.206 | PASS |

Comandi 3 worker, con `runLabel` `closure-A3-r1`, `closure-A3-r2`, `closure-A3-r3`: `adb -s adb-RFCY81GL5CW-cBK1vR._adb-tls-connect._tcp shell am instrument -w -r -e class com.whatstats.perf.MessageDaoPerfTest#measuresCurrentDaoMethodsOnMediumAndLargeDatabases -e schema root -e dataset L -e lexicalOnly true -e workerLimit 3 -e runLabel <run> com.whatstats.test/androidx.test.runner.AndroidJUnitRunner`. Ogni run: `OK (1 test)`, `INSTRUMENTATION_CODE: -1`.

La precedente serie a 3 worker, 23.718 ms, usava invece WAL e `rowCountHint`; resta registrata come esito storico, ma non e' il confronto finale. Il nuovo test baseline-matched supera la soglia in tutti e tre i run. La serie a 1 worker in modalita' WAL/`rowCountHint` del 2026-11-30 ha dato 31.801, 34.711 e 40.942 ms: non e' confrontabile con questa baseline perche' usa un percorso diverso. Non sostituisce la serie A, che misura la chiamata completa.

Checkpoint: patch 1.1-1.6 implementate. Test A/C lessicali, C-3 e C-6 passano. Entrambe le soglie lessicali sono raggiunte con il percorso baseline-matched. Il confronto Dashboard da cache e' riportato sopra, con i limiti della misura. Livello D non eseguito.

Report per fase: aggiungere una tabella (template in 6.7) per ogni fase chiusa.

### Baseline Fase 4 (passo 4.0), 2026-12-02

**Desktop Python (SQLite 3.53.4), `root_L.db` e `lite_L.db` (1.000.000 messaggi, seed 1):**
- `B-5` (`EXPLAIN QUERY PLAN`): PASS su `root_S`, `lite_S`, `root_L`, `lite_L`. Con `idx_addon_media_row`, `getMediaFiles` (`chat`, `jid`, `chat+jid small`) usa `MERGE (UNION ALL)` su `idx_message_cover_chat` senza `TEMP B-TREE FOR ORDER BY`.
- `B-6` (parita' SQL Python): PASS su `root_S` e `lite_S`, `68` casi verificati (`0` differenze).
- Non regressione Fase 2: `legacy_sql_oracle.py` su `root_S` prima/dopo estensione `gen_synthetic_db.py` = `0` differenze.

Tempi desktop `root_L.db` (mediana su 3 run, ms):

| Metrica | Legacy (ms) | Riscritta (ms) | Rapporto |
|---|---:|---:|---:|
| `getMediaFiles_small_chat` (112 righe) | 76,60 | 0,82 | 93,4x |
| `getMediaFiles_large_chat` (13.761 righe) | 100,94 | 39,30 | 2,57x |
| `getMediaStats_small_chat` | 47,39 | 0,78 | 60,8x |
| `getMediaStats_large_chat` | 66,87 | 40,75 | 1,64x |
| `getMediaCount_global` | 52,64 | 50,36 | 1,05x |
| `getLinkStats_global` (20 righe) | 1.562,81 | 177,84 | 8,79x |
| `getLinkStatsBySender_small_chat` | 50,61 | 2,28 | 22,2x |
| `getLinkStatsBySender_large_chat` | 227,44 | 82,07 | 2,77x |
| `searchWordFrequency` SQL `LIKE '%ciao%'` | 852,21 | - | - |

**Device Samsung SM-A366B (Android 17, APK Release R8 opt-in `-PreleaseAndroidTest=true`), `PhaseFourPerfTest`:**
- `recordsPhaseFourBaselineAndParityOnSmallDatabases` (`root_S`, `lite_S`): PASS (`7,482 s`).
- `measuresPhaseFourMediaAndWordSearchOnLargeDatabases`, `root_L` (3 run, ms, `r1, r2, r3 (mediana)`):

| Metrica | `root_L` run 1, 2, 3 (mediana) | `lite_L` run 1 (ms) |
|---|---:|---:|
| `getMediaFilesSmall` | 130, 154, 189 (154) | 3.579 |
| `getMediaFilesLarge` | 210, 230, 348 (230) | 1.019.556 |
| `getMediaStatsSmall` | 104, 440, 137 (137) | 131 |
| `getMediaStatsLarge` | 167, 765, 204 (204) | 844 |
| `getMediaCountGlobal` | 163, 163, 178 (163) | 1.516 |
| `getLinkStatsGlobal` | 3.710, 9.536, 3.871 (3.871) | 9.985 |
| `getLinkStatsBySenderSmall` | 121, 121, 126 (121) | 136 |
| `getLinkStatsBySenderLarge` | 573, 1.932, 693 (693) | 2.362 |
| `searchWordSubstrGlobal` (`ciao`) | 5.865, 14.333, 5.308 (5.865) | 13.209 |
| `searchWordExactGlobal` (`ciao`) | 87.471, 107.708, 51.004 (87.471) | NON ESEGUITO |
| `searchWordExactLargeChat` (`ciao`) | 16.860, 6.908, 6.359 (6.908) | NON ESEGUITO |
| `searchWordRareGlobal` (`parola00001`) | 2.030, 1.219, 1.157 (1.219) | NON ESEGUITO |

Nota `lite_L`: serie interrotta dopo `getMediaFilesLarge` = `1.019.556 ms` (~17 min) sul primo run; `lite_L` r2/r3 non eseguiti. Su `root_L`, `searchWordExactGlobal` compila `Pattern` per riga e impiega `87,5 s` mediani per una singola chiamata (~175 s con la doppia scansione attuale di `WordSearchViewModel`).

### Patch 4.2: A-10 e C-7, 2026-12-02

- `A-10`: PASS. `WordSearchMatcherTest` confronta conteggio e match booleano con l'implementazione legacy per maiuscole, esatto, spazi, metacaratteri regex, accenti, U+0130 ed emoji.
- `C-7`: PASS su Redmi Note 9 Pro USB, Debug. `WordSearchParityTest` (`2` test) confronta `searchWordFrequency` e `searchWordMessages` con l'oracolo legacy sui fixture root/lite S per tutte le combinazioni di `isCaseSensitive`, `isExactMatch`, `onlyQuestions` e `multiWordMode` 0/1/2.
- Il fixture root/lite S crea un gruppo senza `subject`; `resolveWordMessageChatNames`, usato da `AnalyticsRepository.getWordMessages`, restituisce lo stesso nome del resolver precedente e passa il JID di gruppo una sola volta al resolver batch.
- `AnalyticsRepository.getWordMessages` eseguito anche sul DB Root reale Redmi (`1.145.075` messaggi): parita' col DAO su un gruppo reale per le stesse opzioni. Il DB reale non contiene gruppi con `subject` nullo e testo; quel caso resta coperto dal fixture S.
- `ktlintCheck`, `:app:compileDebugKotlin`, `:app:compileReleaseKotlin`, `:app:compileDebugAndroidTestKotlin` e `:app:testDebugUnitTest`: PASS.
- `C-9`: eseguito il 2026-12-03 sul Redmi con DB Root reale; confronti prima/dopo e decisione D11 nella sezione seguente.

### Patch 4.3, C-8 e C-9, 2026-12-03

**Patch 4.3:** aggiunto `idx_addon_media_row` in Root e Lite. Riscritte le cinque query DAO media/link senza CTE `all_media`. `B-5` passa su Root/Lite S e L; `B-6` passa su Root/Lite S (`68` casi, zero differenze). La parita' Android su S passa per Root e Lite; `RootIndexesTest` (2 test) e `LiteDatabaseIndexTest` (1 test) passano sul Redmi.

**C-8, Redmi Note 9 Pro USB, Android, build Debug, Root/Lite L (1.000.000 messaggi):** tre run dopo un warmup. I piani Android usano `idx_addon_media_row`. Tempi in ms, `run 1, run 2, run 3 (mediana)`:

| Metrica | Root L | Lite L |
|---|---:|---:|
| `getMediaFilesSmall` | 6, 4, 5 (5) | 6, 4, 4 (4) |
| `getMediaFilesLarge` | 210, 172, 170 (172) | 216, 168, 166 (168) |
| `getMediaStatsSmall` | 4, 6, 4 (4) | 4, 4, 4 (4) |
| `getMediaStatsLarge` | 144, 141, 141 (141) | 178, 174, 174 (174) |
| `getMediaCountGlobal` | 524, 524, 524 (524) | 515, 520, 521 (520) |
| `getLinkStatsGlobal` | 6.996, 6.999, 6.843 (6.996) | 7.733, 7.509, 7.626 (7.626) |
| `getLinkStatsBySenderSmall` | 15, 14, 15 (15) | 14, 16, 15 (15) |
| `getLinkStatsBySenderLarge` | 1.032, 1.030, 1.020 (1.030) | 1.002, 1.006, 1.006 (1.006) |

La serie sopra misura il codice nuovo in Debug (il primo tentativo Release falliva su Redmi per regole ABI mancanti in `app/proguard-android-test-target.pro`, poi risolte nel commit `ed0c40ff`).

**C-8 Release, Redmi Note 9 Pro USB, Android 12 (API 31), build Release R8 `-PreleaseAndroidTest=true`, Root/Lite L (1.000.000 messaggi, seed 1):**
- Verifica classe/parita'/indici pre-run (`SharedRuntimeClassLoadingTest`, `RootIndexesTest` 2 test, `LiteDatabaseIndexTest` 1 test, `PhaseFourPerfTest#recordsPhaseFourBaselineAndParityOnSmallDatabases` su `root_S`/`lite_S`): `OK (5 tests)`, `6,991 s`, `INSTRUMENTATION_CODE: -1`.
- Benchmark `PhaseFourPerfTest#measuresPhaseFourMediaQueriesOnLargeDatabases` (`runLabel=c8-release`, warmup + 3 run): `OK (1 test)`, `76,097 s`, `INSTRUMENTATION_CODE: -1`. Tempi in ms, `run 1, run 2, run 3 (mediana)`:

| Metrica | Root L Release | Lite L Release |
|---|---:|---:|
| `getMediaFilesSmall` | 5, 4, 4 (4) | 4, 4, 4 (4) |
| `getMediaFilesLarge` | 220, 173, 167 (173) | 163, 160, 158 (160) |
| `getMediaStatsSmall` | 4, 4, 4 (4) | 4, 5, 4 (4) |
| `getMediaStatsLarge` | 147, 143, 140 (143) | 174, 175, 174 (174) |
| `getMediaCountGlobal` | 521, 524, 524 (524) | 523, 524, 525 (524) |
| `getLinkStatsGlobal` | 7.062, 7.092, 7.082 (7.082) | 7.633, 7.632, 7.762 (7.633) |
| `getLinkStatsBySenderSmall` | 14, 14, 15 (14) | 13, 14, 14 (14) |
| `getLinkStatsBySenderLarge` | 1.039, 1.041, 1.040 (1.040) | 1.013, 1.019, 1.009 (1.013) |

Soglie 6.6 Release:
- `getMediaFilesSmall`: `4` ms su Root L e Lite L (soglia assoluta `<= 10 ms` PASS).
- `getMediaStatsSmall` (`4` ms) e `getLinkStatsBySenderSmall` (`14` ms): migliorano di `34,3x` / `32,8x` e `8,6x` / `9,7x` rispetto ai valori della baseline 4.0 Release su Samsung SM-A366B (`137`/`131` ms e `121`/`136` ms), ma manca una baseline 4.0 Release sullo stesso Redmi Note 9 Pro (limite rispetto al criterio "stesso device" di 6.6).

**C-9, Redmi Note 9 Pro USB, DB Root reale, Debug:** `1.152.163` messaggi. Tre run misurati dopo un warmup. I valori precedenti sono la baseline sullo stesso Redmi al commit `d3d7ca2`, prima delle patch 4.1-4.2. Tempi in ms, `run 1, run 2, run 3 (mediana)`:

| Metrica | Baseline pre 4.1-4.2 | Dopo 4.2 | Esito |
|---|---:|---:|---|
| `searchWordFrequency`, substring | mediana 1.394 | 1.414, 1.404, 1.407 (1.407) | circa invariato |
| `WordSearchViewModel.search`, substring | mediana 2.818 | 1.473, 1.459, 1.459 (1.459) | 1,93x piu' veloce; soglia 1,8x passata |
| `searchWordFrequency`, exact | mediana 6.646 | 1.417, 1.418, 1.416 (1.417) | 4,69x piu' veloce; soglia 1,5x passata |
| `WordSearchViewModel.search`, exact | mediana 13.326 | 1.467, 1.470, 1.464 (1.467) | 9,09x piu' veloce |

La ricerca substring DAO resta a circa 1,4 s su 1,15M messaggi. C-9 non mostra regressioni, ma non migliora questa query. Raccomandazione D11: non aprire 4.6 in questa patch; valutare un design FTS separato solo se il proprietario considera 1,4 s troppo lento per la ricerca substring predefinita. 4.5 resta bloccata dalla decisione UI D10.

**Livello D manuale, 2026-12-03, dopo `ad91a8f9`:** il proprietario ha verificato Radar Parole e Media Gallery / Media & Link. Esito: tutto OK. La verifica include il fix che accede ai media Root via `/data/media/0` per evitare FUSE.

### Misure Redmi M1-M3 e ottimizzazione avatar, 2026-12-04

Redmi Note 9 Pro, build Debug, base `c420d99e` piu' patch di strumentazione `PerfLog` (tag logcat `ChatStatPerf`, solo Debug, non committata), DB Root reale `1.145.405` messaggi, `msgstore.db` `707.080.192` byte. Tre run per misura. `drop_caches` negato (`Permission denied`): nessuna misura a freddo verificata; M3 freddo e M4 (`sqlite3` assente) NON ESEGUITI. Report completo con log grezzi: `docs/risultati_misure_redmi.md`.

**M1, Avvia analisi Root (`pm clear` prima di ogni run), mediane in ms:**

| Voce | Prima | Dopo patch avatar |
|---|---:|---:|
| `extract.avatars_total` (570 file) | 23.701 | 963 |
| `extract.copy` `msgstore.db` (707 MB) | 8.705 | 9.644 |
| `db.indexes_total` (7 indici da 1,5-2,2 s) | 12.577 | 12.752 |
| `setup.extract` | 33.252 | 11.127 |
| `setup.total` | 46.109 | 24.324 |

- Prima: avatar 51% del totale, indici 27%, copia DB 19%; `setup.root`, `setup.signature_cache`, copie WAL/SHM e `wa.db` insieme sotto il 3%. Gli avatar costavano 41-43 ms a file (un `SuFileInputStream` per file).
- Dopo, run singoli: avatar 1.151, 963, 533 ms; `setup.total` 26.391, 24.324, 21.504 ms. Variabilita' alta su copia DB (7.503-10.164 ms) e indici (12.298-14.619 ms) tra run.
- Il "run caldo" del report non e' caldo: ha fatto `pm clear` come gli altri e non c'e' `drop_caches`. Le quattro serie sono repliche equivalenti.
- Patch avatar: `FileExtractor.copyAvatarsBulk` (un `cp` root, `chown` uid:gid della cartella, `chmod 644`, rinomina `.j` -> `.jpg`), fallback `copyAvatarsPerFile`. Verificato sul Redmi: `570` file `.jpg`, `0` `.j`, proprietario `u0_a2305` (uid dell'app), leggibili con `run-as` e con `runcon untrusted_app` + categorie dell'app, nessun `avc: denied`. I file nuovi hanno label `app_data_file:s0` senza categorie, diversa dalla cartella (`c1,c265,c512,c768`); la lettura funziona.
- La copia si salta se `filesDir/avatars/` e' non vuota: il guadagno vale solo alla prima analisi o dopo cancellazione dati. Analisi successive: copia DB piu' indici (stima ~22 s, non misurata).

**M2, bottom sheet media, prima del fix probe (ms):**

| Scenario | SQL | Indice file | Totale |
|---|---:|---:|---:|
| Chat 80 (8.841 righe, 7.525 trovati), prima apertura, `find` | 378-394 | 623-2.816 (+109 salvataggio) | 1.202-3.439 (mediana 1.480) |
| Chat 80, riapertura da memoria | 364-385 | 0 | 436-461 |
| Chat 80, dopo `force-stop`, da disco (35.010 voci) | 386-388 | 102-108 | 569-583 |
| Chat 73 (235 righe, 193 trovati), probe, nessun indice | 6-18 | 5.845-6.050 | 5.882-6.071 (mediana 5.981) |

- Chat piccola: il probe e' il 99,8% del tempo, circa 25 ms per riga. Il run 1 di `find` (2,8 s) e' circa 4,5 volte il run 3 (0,6 s): effetto cache della directory (ipotesi).
- Prima del fix, `AnalyticsRepository.checkExistingMediaPaths` usava `printf` (`/system/bin/printf`, processo esterno) nel ciclo shell; `[` e' builtin. Misura isolata via `adb shell su`, 235 path reali di `WhatsApp Images`, telefono a schermo spento: con `printf` 1,3-2,0 s, con `echo` builtin 0,07-0,08 s. Soglia `MEDIA_PROBE_THRESHOLD = 300`: prima del fix, a ~25 ms per riga il probe pareggiava il `find` completo (0,6-2,8 s) tra 25 e 110 righe; la stima non vale dopo il fix.
- Fix `printf` -> `echo` implementato in `6b736cca`. Misura in-app su Redmi, chat 73, Debug, tre run per variante: mediana probe da 5.808 a 45 ms, `total_ms` da 5.846 a 75 ms e `media.gallery_vm` da 5.929 a 162 ms. Conteggi invariati: 235 righe, 193 trovati e mantenuti. La verifica manuale della galleria e' passata; l'identita' dei file non e' stata verificata automaticamente. La misura ha usato una patch temporanea equivalente prima del commit. Report completo: `docs/performance test/risultati_probe_media_redmi.md`.

**M3, schermata Media, cache statistiche azzerata prima di ogni run, DB senza `drop_caches` (ms, mediane):**

| Query | SQL | Kotlin (`parse_ms`) |
|---|---:|---:|
| `getLinkStatsBySender`, chat 80 (12 righe) | 5.474 | - |
| `getTopDomains`, chat 80 (6.792 testi) | 1.045 | 313 (primo run 1.022) |
| `getLinkStats`, globale (20 righe) | 4.173 | - |
| `getTopDomains`, globale (11.957 testi) | 2.659 | 531 (primo run 1.760) |

- `MediaStatsViewModel.loadStats` esegue le query in serie: prima apertura senza cache circa 7 s (chat 80) e 7,5-8,5 s (globale).
- `getLinkStatsBySender` chat 80 costa `5,5 s` sul DB reale contro `1,03 s` sul sintetico Root L (C-8, stesso Redmi). Causa ignota: serve `EXPLAIN QUERY PLAN` sul DB reale (M4, `sqlite3` assente). Ipotesi non misurata: righe larghe di `message_media` sul DB reale.
- La regex Kotlin di `getTopDomains` pesa 0,3-0,5 s a regime (primo run piu' lento per JIT Debug): non e' il collo di bottiglia.
- Misure extra via `adb`, telefono a schermo spento: `cp -r` di tutti i 570 avatar `0,30 s`; `dd` 1 MiB di `msgstore.db` `3,0 s` (223 MB/s, cache non controllata, solo lettura) contro `72-89 MB/s` della copia in-app.

Dubbi del report: `ro.build.version.release=12` ma il fingerprint dice Android 10; log raw M1 run 1-3 riformattati (`db.index nome=ms`); M1b non ha emesso `db.indexes_total`.

### Fase 5 - Patch 5.0-5.2 (2026-12-10, base `master` `968009e2`)

Ambiente durante l'implementazione: senza Android SDK, Maven e adb. Le verifiche Android non furono eseguite allora.
La logica Kotlin fu compilata con il Kotlin 2.0.21 incluso in Gradle; `MessageDao` e `PhaseFivePerfTest` con stub di `android.database` collegati a SQLite 3.53.1 desktop. Non sostituisce i livelli A e C.
Aggiornamento verifiche 2026-12-10: `ktlintCheck`, compilazioni Debug/Release, test JVM e installazione/test Debug su device PASS. I risultati device seguono sotto.

| Test | Livello | Comando | Esito | Evidenza |
|---|---|---|---|---|
| B-7 | B | `python3 tools/perf/phase5_oracle.py root_S.db lite_S.db root_M.db` | PASS | 0 differenze su 200 DB avversari e su S/M; `COVERING INDEX idx_message_cover_chat`. Run locale aggiuntivo: root_S/lite_S, 29 confronti ciascuno, 0 differenze |
| B-7 tempi (Python, solo indicativi) | B | come sopra | - | chat da 66.769 messaggi: legacy 193 ms, passaggio unico 45 ms |
| A-11 | A | `./gradlew :app:testDebugUnitTest` | PASS via Gradle | 5 test, 2.000 chat casuali |
| C-10 sintetico | C | `PhaseFivePerfTest#matchesLegacySenderQueries`, dataset S | PASS | Samsung SM-A366B, Android 17/API 37; Root/Lite S, nessuna differenza sui campioni e filtri temporali |
| C-10 reale | C | stesso test con `-e schema root -e dataset R -e chatId 80` | NON ESEGUITO | Ultimo conteggio documentato chat 80: 429.218 messaggi (misurato 2026-12-01); DB live non letto |
| C-11 | C | vedi sotto | NON ESEGUITO | serve Android 8-10 |
| C-12 e 5.0(d) | C | metodi `PhaseFourPerfTest` indicati sotto | PASS A/B | Redmi Note 9 Pro, Android 12/API 31, Debug; root_L/lite_L, 1.000.000 messaggi per DB; mediane sotto |
| 5.0(b) | C | `PhaseFivePerfTest#measuresSlowChatQueriesOneAtATime`, dataset S | SMOKE PASS | Samsung; Root/Lite S da 50.000 messaggi, non sostituisce misure L/DB reale |
| 5.0(c) | C | log `ChatStatPerf` aprendo Dashboard senza cache | NON ESEGUITO | misura di `getActivityAggregates` ancora mancante |
| 5.0(e) | C | `PhaseFivePerfTest#measuresSlowChatStatsAblation`, dataset S | SMOKE PASS | Samsung; Root/Lite S, non sostituisce ablation su Redmi/chat 80 |
| 5.1 cambio rapido filtro | D | checklist 6.5 | NON ESEGUITO su device | harness JVM temporaneo: il codice precedente lascia i dati del filtro sbagliato, il nuovo no |

Mediane C-12, millisecondi (run 1/2/3; mediana):

| Schema | Query | `d3d7ca2b` legacy | `c420d99e` ottimizzata | Rapporto |
|---|---|---:|---:|---:|
| Root | `getMediaCountGlobal` | 233/232/237; **233** | 525/526/524; **525** | 2,25x piu' lenta |
| Root | `getLinkStatsGlobal` | 4466/4475/4520; **4475** | 7125/7002/7012; **7012** | 1,57x piu' lenta |
| Lite | `getMediaCountGlobal` | 221/225/226; **225** | 520/518/535; **520** | 2,31x piu' lenta |
| Lite | `getLinkStatsGlobal` | 3850/3810/3804; **3810** | 8436/8634/7926; **8436** | 2,21x piu' lenta |

Conferma C-12 simmetrica: stesso test media-only temporaneo su entrambe le revisioni, stesso dataset Root/Lite L (seed 1), indice `idx_addon_media_row` creato in entrambe le copie, warmup e 3 run; ordine `c420d99e` poi `d3d7ca2b`, Debug sullo stesso Redmi. Mediane in millisecondi:

| Schema | Query | `d3d7ca2b` legacy | `c420d99e` ottimizzata | Rapporto |
|---|---|---:|---:|---:|
| Root | `getMediaCountGlobal` | 604/246/241; **246** | 834/557/545; **557** | 2,26x |
| Root | `getLinkStatsGlobal` | 4733/4727/4555; **4727** | 10091/7215/7016; **7215** | 1,53x |
| Lite | `getMediaCountGlobal` | 380/253/217; **253** | 538/641/546; **546** | 2,16x |
| Lite | `getLinkStatsGlobal` | 5698/4537/4764; **4764** | 8495/8314/8842; **8495** | 1,78x |

Entrambi i test: `OK (1 test)`; cache del dispositivo non azzerata. Una prima prova con test privo dell'indice si e' interrotta: esclusa dal confronto.

Mitigazione post-C-12: ripristinate le due query globali `all_media`; mantenuta l'aggregazione per `chat_id` per non perdere l'identita' delle chat con JID duplicato. `getLinkStats(chatId != null)` e le query media per chat non cambiano. Parita' globale su Root/Lite S (50.000 messaggi), sticker inclusi/esclusi: PASS. `ktlintCheck`, compilazioni Debug/Release e test JVM: PASS. Misura post-rollback L sul Redmi, 3 run per schema, `OK (1 test)` in 47,583 s:

| Schema | Query | Legacy C-12 | Post-rollback | Delta |
|---|---|---:|---:|---:|
| Root | `getMediaCountGlobal` | 246 ms | 234 ms | 5% piu' veloce |
| Root | `getLinkStatsGlobal` | 4727 ms | 3348 ms | 29% piu' veloce |
| Lite | `getMediaCountGlobal` | 253 ms | 221 ms | 13% piu' veloce |
| Lite | `getLinkStatsGlobal` | 4764 ms | 3794 ms | 20% piu' veloce |

Post-rollback: Redmi Note 9 Pro, Debug, warmup + 3 run; cache dispositivo non azzerata.
Il test generale `recordsPhaseFourBaselineAndParityOnSmallDatabases` resta non valido come verifica complessiva: fallisce prima di arrivare alle query globali, per campi aggiunti a `MediaStat` non aggiornati nel suo expected. Il test mirato globale sopra passa.

Comandi (APK app e test installati, DB in `/sdcard/Android/data/it.luigiscialpi.chatstat/files/perf/`):

```bash
RUNNER=it.luigiscialpi.chatstat.test/androidx.test.runner.AndroidJUnitRunner
CLASS=it.luigiscialpi.chatstat.perf.PhaseFivePerfTest
# C-10 (Android 11+). Per il DB reale: copia come root_R.db e aggiungi -e schema root -e dataset R -e chatId 80
adb shell am instrument -w -r -e class "$CLASS#matchesLegacySenderQueries" -e dataset S $RUNNER
# 5.0(b) e 5.0(e)
adb shell am instrument -w -r -e class "$CLASS#measuresSlowChatQueriesOneAtATime" $RUNNER
adb shell am instrument -w -r -e class "$CLASS#measuresSlowChatStatsAblation" $RUNNER
adb logcat -d -s ChatStatPerf:D System.out:I | grep ChatStatPerf
# 5.0(d) / C-12: stesso build, a d3d7ca2b e a c420d99e
#   PhaseFourPerfTest#measuresPhaseFourMediaAndWordSearchOnLargeDatabases (d3d7ca2b)
#   PhaseFourPerfTest#measuresPhaseFourMediaQueriesOnLargeDatabases (c420d99e)
# C-11: su Android 8-10 aprire una chat e controllare parole, emoji, mittenti e starter.
```

Note:

- 5.0(c): `adb logcat -s ChatStatPerf` su build Debug, aprendo la Dashboard senza cache. I log vanno rimossi dopo la misura.
- 5.0(e): il test replica il lavoro DAO parallelo di `getSlowChatStats`, non chiama il repository (esclusi nomi contatti, filtro path sticker, DataStore).
- C-12: entrambi i test hanno `OK (1 test)`. Il metodo legacy include anche WordSearch e ha impiegato `1.990,551 s`; il test c420 solo media ha impiegato `78,86 s`. Il lavoro WordSearch e' fuori misura C-12; le mediane riportano solo le due query globali richieste.
- C-12: la regressione su entrambi gli schemi soddisfa la condizione 5.4. La conferma media-only simmetrica elimina la differenza WordSearch tra i test originali; cache del dispositivo e ordine delle revisioni restano possibili fattori. Il rollback mirato e' approvato e applicato; la misura L post-rollback torna ai tempi legacy o li migliora.
- B-7: la chat avversaria e' un DB minimale dedicato, non una copia di un DB sintetico, perche' gli schemi dell'app vietano `timestamp` e `from_me` `NULL`.
- 3.7.6 superata: dopo F8 `ArchiveDatabaseMerger` scrive `jid_map` anche in Lite. Se un lid avesse due righe, le query legacy contavano due volte i suoi messaggi; il passaggio unico li conta una volta (prima riga per `jid_row_id`). Da confermare dal proprietario.
- Patch di rimozione delle query legacy: da applicare solo dopo C-10 PASS su device.
- Il target di Release strumentabile potrebbe richiedere altre regole in `proguard-android-test-target.pro` (6.8): non verificato.

---

## 9. Checklist di chiusura

- [x] Patch 1.1 completata.
- [x] Patch 1.2 completata.
- [x] Patch 1.3 completata.
- [x] Patch 1.4 completata.
- [x] Patch 1.5 completata.
- [x] Patch 1.6 completata.
- [x] Fase 0: baseline registrata per S, M, L. Golden S salvati.
- [x] Fase 0: tutti i test A e B passano sul codice attuale.
- [x] Fase 1: A-1..A-5, A-8 passano.
- [x] Fase 1: C-1, C-3, C-4, C-5, C-6 passano.
- [x] Fase 1: soglie 6.6 raggiunte, con numeri nella sezione 8. Apertura Dashboard da cache entro +10% fino al primo disegno, con i limiti riportati.
- [x] Fase 2: A-6, A-7, B-1..B-4 passano.
- [x] Fase 2: indici coprenti mantenuti per decisione del proprietario; benefici e costi registrati in sezione 8.
- [x] Fase 2: C-1 e C-2 passano. Soglie C-2 raggiunte rispetto a `origin/master`.
- [x] Fase 2: patch 2.5 rimuove query/parser legacy e wrapper repository inutilizzati. C-1 confronta golden legacy S/M su Root e Lite.
- [x] Fase 2: patch 2.6 robustezza indici (`RootIndexes` con try/catch per indice e `RootIndexesTest`).
- [x] Decisione D6 chiusa dal proprietario: rimandata fuori da questo merge (D4, D5 e D8 gia' decise).
- [x] Passo 0.7 deciso e documentato.
- [x] Livello D completato per le voci eseguite (Attuale, Redmi, DB reale): analisi lessicale (percentuale sale, app fluida cambiando schermata, ~25 s, risultati e notifica ok, chiusura forzata a meta' fatta/ok, nota UI pre-esistente su "Avvia analisi" / assenza Annulla); Per Persona ok (vuoto iniziale non riprodotto); Dashboard unico problema sticker contati ma immagini non visibili in Root (pre-esistente, fuori lavoro); parita' snapshot `1.144.844` (`global_stats_v5`, `global_slow_v4`, chat 80, `senderBreakdown` 0 diff su 172 barre); Lite stesso ZIP riuscito. Non eseguiti a rischio basso: ChatDetail intervallo personalizzato, grafici/tooltip, Lite rinomina/eliminazione.
- [x] `ktlintCheck` e compilazione debug/release puliti dopo la patch 2.5.
- [x] README sezione 3 (cache e prestazioni) aggiornata se cambia qualcosa di visibile.
- [x] Build type di misura rimossi dal repo (decisione del proprietario, 2026-12-01).
- [x] Periodo senza messaggi e chat solo media: coperti dai test JVM del commit `ba50c046`; query su DB reale non eseguita (nessuno strumento sul Redmi).
- [x] Rivalutazione Fase 3 completata (2026-12-02): sospesa come non prioritaria (D6).
- [x] Fase 4, passo 4.0: esteso `tools/perf/gen_synthetic_db.py` (`message_media` + `addon_message_media` con RNG isolato), creato `tools/perf/phase4_oracle.py`, baseline registrata e golden S/M Fase 2 verificati invariati.
- [x] Fase 4, patch 4.1 implementata: doppia scansione rimossa, debounce 300 ms, cancellazione job pendenti e ranking suggerimenti per prefisso; A-9 passa. Check manuale su Redmi Note 9 Pro con DB Root reale (`1.145.075` messaggi): nessun chip immediato, suggerimenti dopo il debounce, chip avvia la ricerca senza riapparire.
- [x] Fase 4, patch 4.2: precompilazione `WordSearchMatcher` + batch `@g.us`; A-10 e C-7 passano (dettagli sopra).
- [x] Fase 4, patch 4.3: indice `idx_addon_media_row`, riscrittura 5 query `all_media`, `B-5`, `B-6`, parita' Android S (`RootIndexesTest`, `LiteDatabaseIndexTest`, `PhaseFourPerfTest`) e `C-8` Debug/Release R8 su Redmi Note 9 Pro (`getMediaFilesSmall` `4` ms `<= 10 ms`; limite: baseline 4.0 Release era su Samsung SM-A366B).
- [x] Fase 4, C-9 su telefono reale: misure prima/dopo registrate e soglie `WordSearchViewModel.search` / exact passano. Raccomandazione D11: lasciare 4.6 fuori dalla patch; 4.5 resta bloccata da D10.
- [x] Fase 4, Livello D manuale: Radar Parole e Media Gallery / Media & Link verificati dal proprietario dopo `ad91a8f9`, tutto OK. Check finali 2026-12-03: `ktlintCheck`, `:app:compileDebugKotlin`, `:app:compileReleaseKotlin`, `:app:testDebugUnitTest` e `:app:assembleRelease` senza `-PreleaseAndroidTest=true` passano.
- [x] Nessun commit fatto senza autorizzazione esplicita.
- [ ] Fase 5, passo 5.0: `phase5_oracle.py`, `PhaseFivePerfTest`, log `ChatStatPerf` e misure complete registrate in sezione 8. C-12 A/B eseguito; restano 5.0(b/e) su L/Redmi e 5.0(c).
- [ ] Fase 5, patch 5.1: `loadChatStats` con cancellazione del job precedente, `CancellationException` rilanciata e stato UI protetto con `isActive`; Livello D del cambio rapido di filtro.
- [ ] Fase 5, patch 5.2: passaggio unico per mittenti, starter e tempo di risposta; A-11, B-7 e C-10 con 0 differenze (liste ordinate incluse); query legacy e `getConversationStarters(chatId)` rimosse dopo il PASS.
- [ ] Fase 5, C-11: Android 8-10 eseguito oppure `NON ESEGUITO` con comando.
- [ ] Fase 5: decisione del proprietario su 5.3 e 5.5-5.7. Mitigazione mirata 5.4 applicata e misurata; nessun redesign 5.4 necessario per ora.
