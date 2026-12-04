# Brief: misure su Redmi Note 9 Pro (Avvia analisi Root, galleria media, query Media)

Destinatario: la chat che ha la codebase e il Redmi via adb.
Solo misure. Nessun cambio di comportamento, nessuna ottimizzazione, nessun commit.

## Regole

- Base: branch `perf-all`, commit `c420d99e`. Patch di strumentazione: `0001-test-perf-add-debug-timing-logs-for-setup-indexes-media.patch` (7 file, solo log, attivi solo nei build Debug, tag logcat `ChatStatPerf`).
- Applica con `git apply --check` e poi `git apply`. NON committarla. A fine misure: `git apply -R`.
- La patch non e' stata compilata con l'SDK Android (solo sintassi Kotlin 2.0.21 e ktlint 1.0.1 puliti): prima di tutto `./gradlew :app:compileDebugKotlin ktlintCheck`. Se non compila, ferma e riporta l'errore, non correggere a modo tuo.
- Il DB non deve uscire dal telefono. I log non contengono testi, nomi o JID: solo conteggi, `chat=<id>`, nomi dei file di sistema.
- Stesso telefono e stesse condizioni per tutte le misure: WhatsApp fermato (`adb shell am force-stop com.whatsapp`), Wi-Fi e dati spenti, batteria sopra il 50%, risparmio energetico spento, schermo acceso. Annota batteria e temperatura a inizio e fine di ogni blocco.
- Ogni misura: 3 run validi, riporta ogni run e la mediana. Se un run e' anomalo non scartarlo: segnalalo.
- Build: `./gradlew :app:installDebug`. Pacchetto: `it.luigiscialpi.chatstat.debug`. Tempi in Debug: quelli Kotlin (`parse_ms`) sono sovrastimati rispetto a Release; copia file e creazione indici dipendono da I/O e SQLite nativo, quindi sono confrontabili.
- Prima di ogni blocco: `adb logcat -G 16M`, `adb logcat -c`. Dopo: `adb logcat -d -v time -s ChatStatPerf:I ChatStat:D > <blocco>_runN.log`.

## M1. Avvia analisi, tab Root (i 4 step)

Domanda: dove vanno i circa 60 s? Righe attese: `setup.root`, `setup.extract`, `extract.discover`, `extract.copy file=... bytes=... ms=...` (uno per file), `extract.avatars` (o `skipped=true`), `extract.avatars_total`, `extract.live_total`, `setup.db_open`, `db.open_files`, `db.index name=... ms=...` (10 righe), `db.indexes_total`, `db.open_total`, `setup.signature_cache`, `setup.total`.

Per ogni run (sequenza uguale):
1. `adb shell am force-stop com.whatsapp` e `adb shell am force-stop it.luigiscialpi.chatstat.debug`
2. `adb shell pm clear it.luigiscialpi.chatstat.debug` (azzera DB copiato, cache e indice media)
3. `adb shell su -c 'sync; echo 3 > /proc/sys/vm/drop_caches'` (cache fredda)
4. `adb logcat -c`, poi nell'app: tab Root, "Avvia analisi", aspetta che i 4 step finiscano.
5. Salva il log.

- Finiti i 4 step l'app di norma apre da sola la Dashboard: i suoi tempi non fanno parte di M1, non servono qui.
- Run 0: scartato. Serve a concedere il permesso root. Se il prompt riappare a ogni run, riporta `setup.root` a parte.
- Poi 3 run validi a cache fredda, piu' 1 run "caldo" (senza il passo 3) per vedere l'effetto sulla copia.
- Riporta per ogni run: ms di ogni step; per ogni file copiato bytes, ms e MB/s; avatar (count, listed, ms); ms di ciascuno dei 10 indici; `db.indexes_total`. Controllo: `setup.total` dovrebbe essere ~ la somma di root + extract + db_open + signature_cache. Se non lo e', segnalalo.
- M1b (contrasto): senza `pm clear`, `force-stop` dell'app e riapertura. `db.indexes_total` dovrebbe essere ~0 (indici gia' presenti).

## M2. Apertura della bottom sheet media

Domanda: quanto pesa il SQL e quanto il controllo dei file? Righe: `media.files chat=... raw=... kept=... sql_ms=... index_ms=... total_ms=...`, `media.index source=memory|disk|probe|find ...`, `media.index save_ms=...`, `media.gallery_vm files=... ms=...`.

Parti da un M1 completato e dalla Dashboard caricata. Scenari, ciascuno x3 dove e' ripetibile:
1. Chat piccola (<= 300 media): prima apertura, nessun indice -> atteso `source=probe`.
2. Stessa sheet richiusa e riaperta -> sotto le 300 righe l'indice non viene salvato: attesi `source=none` e poi `source=probe` di nuovo, con ms simili.
3. Chat grande (> 300 media): prima apertura -> attesi `source=none` (due volte) e poi `source=find` con `save_ms`; riapertura -> `source=memory`. Da qui in poi anche la chat piccola trova l'indice in memoria: se vuoi ripetere il punto 1, riparti dal punto 5.
4. `force-stop` dell'app, riapri la stessa sheet -> `source=disk` (annota `entries` e ms del caricamento).
5. Per ripetere i punti 1 e 3 da zero: `adb shell rm /data/data/it.luigiscialpi.chatstat.debug/cache/root_media_index.gz` via `su -c`, oppure "Elimina cache" dal drawer.
- Facoltativo, per il tempo percepito: `adb shell screenrecord --time-limit 30 /sdcard/m2.mp4` e conta il tempo dal tap alle prime miniature. Il video resta sul tuo computer, non va condiviso.

## M3. Schermata Media: query link e domini

Domanda: sono davvero queste le query lente? Righe: `media.link_stats chat=null|<id> rows=... sql_ms=...`, `media.link_stats_by_sender chat=<id> rows=... sql_ms=...`, `media.top_domains chat=<id|null> texts=... sql_ms=... parse_ms=...`.

- Chat da misurare: chat 80 (la grande, ~429.000 messaggi) e la vista globale.
- Per ricalcolare ogni volta: drawer "Elimina cache" prima di ogni run (altrimenti ALL_TIME esce dalla cache e non c'e' niente da misurare). Attenzione: cancella anche gli indici lessicali e l'indice file media, quindi fai M3 dopo M2 oppure rifai M2 da zero.
- Variante A, "caldo": subito dopo il caricamento della Dashboard e di chat 80, senza drop_caches. 3 run.
- Variante B, "freddo": prima di ogni run `su -c 'sync; echo 3 > /proc/sys/vm/drop_caches'`. 3 run.
- Serve a dire se la Dashboard "scalda" il file per le query media (ipotesi non misurata) e quanto pesa la regex Kotlin di `getTopDomains` rispetto alla query.

## M4. Piani di esecuzione sul DB reale (facoltativo)

Solo se `adb shell su -c 'which sqlite3'` trova il binario. Sulla copia privata `files/msgstore.db` dell'app (app chiusa): `EXPLAIN QUERY PLAN` di `getMediaFiles` (chat 80 e una chat piccola) e di `getLinkStatsBySender` (chat 80), con le query copiate VERBATIM da `MessageDao.kt` (sostituisci i parametri e le condizioni composte). Obiettivo: vedere se il piano reale usa `idx_message_cover_chat` e `idx_addon_media_row` come sul DB sintetico (B-5). Se non c'e' `sqlite3`: annota "NON ESEGUITO" e non copiare il DB fuori dal telefono.

## M5. Gia' nel piano (non ripeterle qui)

Le misure 5.0(c) log di `getActivityAggregates`, 5.0(d) A/B media a `d3d7ca2b` e `c420d99e` (C-12) e 5.0(e) ablazione di `getSlowChatStats` sono nel brief 5.0 della sezione 5 del piano (patch `0001-docs-add-phase-5-chatdetail-sender-stats-plan.patch`, non ancora applicata dal proprietario). Questa patch di strumentazione e quella del piano toccano file diversi (verificato: piano, poi strumentazione, su clone pulito di `perf-all`).

## Come riportare

Un file markdown con: dispositivo, Android, build, commit + patch, dimensione di `msgstore.db`, numero di messaggi, spazio libero. Poi una tabella per blocco (M1..M4) con run 1-3, mediana e `NON ESEGUITO` dove serve. In coda i log grezzi. Distingui sempre "misurato" da "ipotesi". Non proporre ottimizzazioni: quelle si decidono dopo, con i numeri.
