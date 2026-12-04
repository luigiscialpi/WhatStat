# Prompt per la chat col Redmi: misura in-app del probe media (printf -> echo)

Solo misura. Non ottimizzare altro, non committare nulla. Se qualcosa non torna, fermati e riporta.

## Contesto

La bottom sheet media di una chat piccola (chat 73: raw=235, found=193) impiega circa 6 s per il probe `AnalyticsRepository.checkExistingMediaPaths` (`media.index source=probe`, 5.845-6.050 ms nelle misure M2). Ipotesi: nel ciclo shell `printf` e' un processo esterno e costa un fork per ogni file trovato. Prova isolata (`adb shell su`, schermo spento, 235 path reali): 1,3-2,0 s con `printf`, 0,07-0,08 s con `echo` builtin. In-app il tempo e' 3-4 volte quello isolato: la causa non e' chiara. Questa misura dice se la patch di una riga basta.

La patch `0001-perf-media-use-builtin-echo-in-media-probe-loop.patch` cambia solo quella riga (base `perf-all` `5e4d3310`). Applicabile anche sopra la strumentazione `PerfLog` gia' presente nel tuo workspace.

## Regole

- Condizioni uguali per tutti i run: WhatsApp fermato (`adb shell am force-stop com.whatsapp`), Wi-Fi e dati spenti, batteria sopra il 50%, risparmio energetico spento, schermo acceso. Annota batteria e temperatura a inizio e fine di ogni blocco.
- Il DB non esce dal telefono. Nei report niente nomi di file: solo conteggi.
- Comandi root da adb con le virgolette esterne: `adb shell "su -c '...'"`.
- Prima: verifica che la strumentazione ci sia (`grep -rn "source=probe" app/src/main`). Se manca, fermati e chiedi: non reinventarla.

## Blocco A: baseline (build attuale, con `printf`)

Per ogni run (3 run):
1. `adb shell am force-stop it.luigiscialpi.chatstat.debug` e `adb shell am force-stop com.whatsapp`
2. Togli l'indice media su disco, cosi' il percorso usato e' il probe: `adb shell "su -c 'rm -f /data/data/it.luigiscialpi.chatstat.debug/cache/root_media_index.gz'"`
3. `adb logcat -c`
4. Apri l'app (NON fare `pm clear`: la sessione Root e i dati restano), apri la bottom sheet media della chat 73 come in M2.
5. `adb logcat -d -v time -s ChatStatPerf:I > probe_A_runN.log`

Righe attese: `media.index source=none`, `media.index source=probe raw=235 found=193 ms=...`, `media.files chat=73 ... raw=235 kept=193 sql_ms=... index_ms=... total_ms=...`, `media.gallery_vm files=193 ms=...`.

## Blocco B: con la patch

1. `git apply --check <patch>` e poi `git apply <patch>`. Non committare.
2. `./gradlew :app:compileDebugKotlin ktlintCheck :app:installDebug`
3. Stessi 5 passi del blocco A, 3 run, file `probe_B_runN.log`.

## Controlli di correttezza (ogni run del blocco B)

- `raw`, `found` e `kept` devono essere identici al blocco A (235 / 193 / 193) e la galleria deve mostrare le stesse 193 immagini.
- Se `found` cambia, FERMATI. Riporta quanti path del probe mancano e quanti contengono backslash o caratteri non ASCII (solo conteggi). Non riportare nomi di file.

## Criterio di lettura (non e' un obiettivo: riporta i numeri)

- `source=probe ms` mediana B sotto 1.000 ms: il fork di `printf` era il collo di bottiglia.
- Tra 1.000 e 3.000 ms: miglioramento parziale, c'e' altro.
- Vicino ai 5.800 ms del blocco A: nessun effetto. Non cambiare altro, riporta e basta.

## Se B resta lento: un solo test diagnostico

Ripeti la prova isolata (stesso ciclo su 235 path reali di `WhatsApp Images`) con lo schermo ACCESO, con `printf` e con `echo`, 3 volte ciascuno. La prova di prima era a schermo spento: serve a capire se la differenza isolato/in-app e' lo stato dello schermo. Riporta i quattro tempi.

## Facoltativo, a fine misure (5 minuti): avatar e "Cancella sessione"

Dopo il commit f4c8cc91 gli avatar sono copiati con `cp` e hanno una label SELinux senza categorie. Verifica che l'app riesca a cancellarli:
1. `adb shell run-as it.luigiscialpi.chatstat.debug ls files/avatars | wc -l` (atteso circa 570).
2. Nell'app: "Cancella sessione".
3. Di nuovo il comando del punto 1. Atteso: cartella vuota o assente.
4. Se restano file: `adb shell "su -c 'ls -lZ /data/data/it.luigiscialpi.chatstat.debug/files/avatars | head -3'"`, la riga della cartella e le righe di logcat con `avc`.
5. Ripeti poi "Avvia analisi" per ripristinare lo stato.

## Report

Un file markdown: dispositivo, build, commit + patch applicata, condizioni (batteria, temperatura). Tabella A contro B (run 1-3, mediana) con `source=probe ms`, `index_ms`, `total_ms`, `media.gallery_vm ms`, `raw/found/kept`. Poi il blocco facoltativo, se fatto. In coda i log grezzi, non riformattati. Distingui "misurato" da "ipotesi". A fine misure `git apply -R` della sola patch del probe, lasciando la strumentazione.
