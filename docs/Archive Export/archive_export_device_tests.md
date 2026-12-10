# Archivio ChatStat - Test su device (core su PC, lettura media)

Per chi esegue: sei un'AI locale con un telefono collegato via USB (Redmi Note 9 Pro, Android 12, root) e un PC con il repository. Esegui i passi in ordine. Non saltare, non improvvisare, non correggere il codice.

I passi segnati `[PROPRIETARIO]` richiedono la persona: chiedi e aspetta la risposta.

## 1. Regole di sicurezza (valgono sempre)

- Prima di ogni comando distruttivo (`pm clear`, `connectedDebugAndroidTest`, `uninstallAll`, `uninstall...`), chiedi un `ok` esplicito. `connectedDebugAndroidTest` puo' cancellare i dati dell'app.
- MAI `adb uninstall`, salvo richiesta esplicita del proprietario.
- MAI toccare l'app release `it.luigiscialpi.chatstat` ne' `com.whatsapp`. I test usano solo l'app debug `it.luigiscialpi.chatstat.debug`.
- MAI `adb shell su`. I test usano root dall'app.
- MAI stampare, copiare o riassumere testi di messaggi, nomi di contatti, numeri di telefono o nomi di file media. Nei report solo numeri.
- MAI copiare il logcat completo. Se serve: `adb logcat -d -s ChatStatDevice`.
- MAI eseguire tutta la suite `androidTest`: solo i comandi scritti qui.
- MAI `git commit`, `push`, `reset`, `checkout`, `stash`.
- Se un comando fallisce o l'output non e' quello atteso: FERMATI, riporta comando e prime 30 righe di errore. Se contengono dati personali, oscurali.
- Se compare `INSTALL_FAILED_UPDATE_INCOMPATIBLE`: FERMATI. Non disinstallare.

## 2. Prerequisiti

- `[PROPRIETARIO]` Patch gia' applicate al branch `archive-export`, una alla volta e in ordine (file `.patch` nella radice del repository, oppure usa il percorso completo):
  ```
  git apply --check 0001-f4-receiver-preflight-headless.patch && git apply 0001-f4-receiver-preflight-headless.patch
  git apply --check 0002-f4-core-export-to-pc.patch && git apply 0002-f4-core-export-to-pc.patch
  git apply --check 0003-f4-device-tests.patch && git apply 0003-f4-device-tests.patch
  ```
- `[PROPRIETARIO]` Debug USB attivo e autorizzato. Su MIUI attiva anche "Installa tramite USB" e conferma le richieste sul telefono.
- Nel PC: `adb` nel PATH, JDK 17 o superiore, Android SDK, Python 3.
- Comandi in sintassi bash/zsh (macOS, Linux). Con Git Bash su Windows: `export MSYS_NO_PATHCONV=1`, usa `python` al posto di `python3`.
- Lancia tutto dalla radice del repository.

Controllo:

```
ls app/src/androidTest/java/it/luigiscialpi/chatstat/device tools/archive/verify_core.py
adb devices
mkdir -p "$HOME/chatstat-test/ricevuti"
```

`adb devices` deve mostrare un solo dispositivo con stato `device`. Se sono piu' di uno: `export ANDROID_SERIAL=<seriale del Redmi>`.

Le variabili di shell possono perdersi tra un comando e l'altro: ogni blocco sotto le ridefinisce. Esegui ogni blocco intero.

## 3. Controlli di build

Uno alla volta. Al primo fallimento fermati.

```
./gradlew ktlintFormat
git status --short
./gradlew ktlintCheck
./gradlew :app:compileDebugKotlin :app:compileReleaseKotlin
./gradlew :app:testDebugUnitTest :pc-receiver:test
./gradlew :app:compileDebugAndroidTestKotlin
```

Se `ktlintFormat` modifica file rispetto alle patch, annota quali nel report.

## 4. Installazione

```
./gradlew :app:installDebug :app:installDebugAndroidTest
adb shell pm list instrumentation | grep chatstat
```

Atteso: una riga con `it.luigiscialpi.chatstat.debug.test/androidx.test.runner.AndroidJUnitRunner`.

`[PROPRIETARIO]` Apri l'app ChatStat DEBUG (non quella del Play Store), scegli la modalita' Root, concedi root in Magisk, aspetta che la Dashboard mostri i numeri. Poi rispondi "fatto".

```
adb shell am force-stop it.luigiscialpi.chatstat.debug; echo "exit=$?"
adb shell pidof it.luigiscialpi.chatstat.debug; echo "exit=$?"
```

Atteso: primo `exit=0`; secondo nessun output e `exit=1`. Se `pidof` stampa un numero l'app e' ancora aperta: ripeti il force-stop e ricontrolla; se resta aperta FERMATI (un'app aperta tiene occupato il DB e T2 fallisce).

Schermo acceso (facoltativo, NON bloccante):

```
adb shell settings get global stay_on_while_plugged_in
```

Valore 2, 3, 6 o 7 = ok. Valore 0: `[PROPRIETARIO]` attiva nelle Opzioni sviluppatore la voce "Resta attivo" / "Stay awake" (schermo acceso durante la ricarica) e spegnila alla fine. NON usare `svc power stayon`: sul Redmi esce con codice 137 (processo ucciso). Se anche `settings get` fallisce, annotalo nel report e vai avanti: il proprietario tiene lo schermo acceso a mano.

Tieni il telefono collegato e in carica fino alla fine. Non aprire l'app durante i test.

## 5. Come leggere i risultati

- `am instrument` esce con codice 0 anche se un test fallisce. Guarda il testo: `OK (N tests)` = passato, `FAILURES!!!` o `Process crashed` = fallito.
- `OK` senza le righe di report indicate nel test significa che il test e' stato SALTATO (parametro mancante). Non e' un successo.
- I test lunghi possono durare diversi minuti senza stampare nulla. Non interromperli.

## T1 - Test strumentati dell'archivio gia' esistenti

```
R=it.luigiscialpi.chatstat.debug.test/androidx.test.runner.AndroidJUnitRunner
P=it.luigiscialpi.chatstat.data.archive
adb shell am instrument -w -e class $P.ArchiveCoreBuilderTest,$P.ArchiveCoreInstallerTest,$P.ArchiveMediaInstallerTest,$P.LiteCoreExporterTest,$P.RootToLiteConverterTest $R | tee "$HOME/chatstat-test/t1.log"
```

Atteso: `OK (10 tests)`.

## T2 - Parita' Root / Lite sui dati veri

Converte il DB Root, crea il core, lo importa in una cartella isolata dell'app e confronta le statistiche. Non modifica i dati Lite dell'app.

```
R=it.luigiscialpi.chatstat.debug.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e chatstatDevice true -e class it.luigiscialpi.chatstat.device.DeviceCoreExportTest#convertsImportsAndMatchesRootStatistics $R | tee "$HOME/chatstat-test/t2.log"
```

Atteso: righe con tempi e spazio, tabella `metrica | root | lite importato | esito`, `OK (1 test)`.

- `OK` = numeri uguali. `INFO` = differenza prevista. `DIFF` = possibile bug di conversione.
- Con `DIFF` il test fallisce: e' un risultato utile. Riporta TUTTA la tabella e continua con T3.
- Parole, emoji e ore sono confrontate tramite impronta (hash): non si vedono i contenuti.
- Se fallisce con `Root message rows reference missing chats: N`: NON e' un errore del test. Riporta il messaggio, esegui T2a e non correggere il convertitore.

## T2a - Diagnosi: messaggi senza chat

Solo se T2 o T3 falliscono con `Root message rows reference missing chats`. E' sola lettura: non modifica nulla e stampa solo numeri.

```
R=it.luigiscialpi.chatstat.debug.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e chatstatDevice true -e class it.luigiscialpi.chatstat.device.DeviceRootDiagnosticTest#describesMessagesWithoutChat $R | tee "$HOME/chatstat-test/t2a.log"
```

Atteso: `OK (1 test)` e circa 15-25 righe. Riportale tutte, senza commenti. La decisione su come trattare quei messaggi spetta al proprietario.

## T3 - Invio del core al PC

```
./gradlew :pc-receiver:installDist
W="$HOME/chatstat-test"
nohup pc-receiver/build/install/pc-receiver/bin/pc-receiver --headless "$W/ricevuti" > "$W/receiver.log" 2>&1 &
sleep 5
cat "$W/receiver.log"
adb reverse --list
```

Atteso: nel log `PORT=...` e `CODE=...`; `adb reverse --list` mostra la stessa porta.

```
W="$HOME/chatstat-test"
R=it.luigiscialpi.chatstat.debug.test/androidx.test.runner.AndroidJUnitRunner
PORT=$(sed -n 's/^PORT=//p' "$W/receiver.log")
CODE=$(sed -n 's/^CODE=//p' "$W/receiver.log")
adb shell am instrument -w -e chatstatDevice true -e chatstatPort $PORT -e chatstatCode $CODE -e class it.luigiscialpi.chatstat.device.DeviceCoreExportTest#sendsRootCoreToPcReceiver $R | tee "$W/t3.log"
grep -E "^(RECEIVED|ERROR)" "$W/receiver.log"
```

Atteso: nel test `archiveId`, `byte inviati`, `sha256`, `duplicato: false`, `OK (1 test)`; nel ricevitore una riga `RECEIVED`.

Se fallisce con `reference missing chats` (stesso errore di T2): non riprovare e non fermare il ricevitore. Salta la verifica del file, esegui T2a, poi T4 e T5: non dipendono dal convertitore.

Verifica del file ricevuto (su Linux usa `sha256sum` al posto di `shasum -a 256`):

```
W="$HOME/chatstat-test"
for f in "$W"/ricevuti/*.chatstat; do python3 tools/archive/verify_core.py "$f"; shasum -a 256 "$f"; done | tee "$W/t3-verify.log"
ls -a "$W/ricevuti"
```

Atteso: `RISULTATO: OK`; hash uguale a `sha256` del test; nessun file `.part`.

## T4 - Codice sbagliato

Il ricevitore di T3 deve essere ancora attivo.

```
W="$HOME/chatstat-test"
R=it.luigiscialpi.chatstat.debug.test/androidx.test.runner.AndroidJUnitRunner
PORT=$(sed -n 's/^PORT=//p' "$W/receiver.log")
CODE=$(sed -n 's/^CODE=//p' "$W/receiver.log")
adb shell am instrument -w -e chatstatDevice true -e chatstatPort $PORT -e chatstatCode $CODE -e class it.luigiscialpi.chatstat.device.DeviceCoreExportTest#wrongPairingCodeIsReportedAsHttp401 $R | tee "$W/t4.log"
ls "$W/ricevuti"
```

Il test usa di proposito un codice diverso da quello vero. Atteso: `OK (1 test)`, nessun file nuovo.

Chiudi il ricevitore:

```
pkill -f '[c]hatstat.receiver.MainKt'
sleep 2
adb reverse --list
```

Atteso: la porta non compare piu'. Senza `pkill` (Git Bash): chiudi il processo `java` del ricevitore ed esegui `adb reverse --remove tcp:<porta>`.

## T5 - Lettura media con root: `cp`, RootService NIO e `tar` (F0/S1)

Legge 5000 file veri di WhatsApp, in sola lettura, con tre metodi: un `cp` per file (come `RootFileFetcher`), stream diretto `libsu:nio` via `RootService` e un solo `tar` in streaming. Ogni metodo gira a cache vuota ("fredda") e piena ("calda"); il tempo di connessione RootService viene riportato a parte.

Esegui DUE giri. Per il secondo cambia `t5a` in `t5b`.
Se `adb devices` mostra piu' telefoni, imposta `ANDROID_SERIAL` sul seriale del Redmi.

```
W="$HOME/chatstat-test"
R=it.luigiscialpi.chatstat.debug.test/androidx.test.runner.AndroidJUnitRunner
nohup adb shell am instrument -w -e chatstatBenchmark true -e chatstatFiles 5000 -e class it.luigiscialpi.chatstat.device.DeviceRootReadBenchmarkTest $R > "$W/t5a.log" 2>&1 &
```

Controlla ogni minuto con `cat "$HOME/chatstat-test/t5a.log"` finche' compare `OK (1 test)` o `FAILURES!!!`.

Atteso: `file nel campione: 5000`, tempo bind RootService, sei righe di tabella, `OK (1 test)`.

- Se la colonna cache dice `NON svuotata`, scrivilo: quel numero non e' a freddo.
- Se il test dice che non trova file, `[PROPRIETARIO]` indica la cartella `Media` di WhatsApp e aggiungi `-e chatstatMediaDir '<percorso>'`.
- Se `tar` riporta errori o conta meno file, riporta la riga `tar: uscita ...`.

## Test F4: planning e media

Selezionare il seriale mostrato da `adb devices` e riutilizzarlo nei comandi seguenti.

```shell
SERIAL="<seriale mostrato da adb devices>"
```

### DevicePlanningProbeTest

Misura esistenza e costo dei path, confronto `printf`/`echo`, `stat` per 500 file e inventario completo `find | xargs stat`.

Gate: `-e chatstatPlanning true`.

```shell
R=it.luigiscialpi.chatstat.debug.test/androidx.test.runner.AndroidJUnitRunner
adb -s "$SERIAL" shell am force-stop it.luigiscialpi.chatstat.debug
adb -s "$SERIAL" shell am instrument -w -e chatstatPlanning true -e timeout_msec 900000 -e class it.luigiscialpi.chatstat.device.DevicePlanningProbeTest $R
```

Durata attesa: circa 10-30 secondi. Richiede app Debug Root chiusa durante il test e un solo Redmi in `adb devices`. Non scrive il piano e non stampa nomi o path.

### DevicePlanningTest

Misura il piano reale e la classificazione dei media mancanti.

Gate: `-e chatstatPlanning true`.

```shell
R=it.luigiscialpi.chatstat.debug.test/androidx.test.runner.AndroidJUnitRunner
adb -s "$SERIAL" shell am instrument -w -e chatstatPlanning true -e timeout_msec 900000 -e class it.luigiscialpi.chatstat.device.DevicePlanningTest#plansAllRootMediaWithoutPersistingPlan $R
adb -s "$SERIAL" shell am instrument -w -e chatstatPlanning true -e timeout_msec 900000 -e class it.luigiscialpi.chatstat.device.DevicePlanningTest#diagnosesMissingRootMedia $R
adb -s "$SERIAL" shell am instrument -w -e chatstatPlanning true -e timeout_msec 900000 -e class it.luigiscialpi.chatstat.device.DevicePlanningTest#diagnosesOtherWhatsAppBases $R
```

Misura: totale righe, vuote, non sicure, assenti, presenti, file distinti e righe condivise. Poi controlla le altre basi candidate. Durata attesa: 15-180 secondi. Richiede sessione Root pronta e `msgstore.db` in `filesDir`. Non scrive il piano e non stampa nomi, path, testo o contatti.

### DevicePackProbeTest

Imballa i volumi 1 e 14 verso uno sink che scarta i byte. Misura secondi, byte, MB/s, file impacchettati, saltati e file/s. Non usa rete.

Gate: `-e chatstatPack true`.

```shell
R=it.luigiscialpi.chatstat.debug.test/androidx.test.runner.AndroidJUnitRunner
adb -s "$SERIAL" shell am force-stop it.luigiscialpi.chatstat.debug
adb -s "$SERIAL" shell am instrument -w -e chatstatPack true -e timeout_msec 900000 -e class it.luigiscialpi.chatstat.device.DevicePackProbeTest $R
```

Durata attesa: circa 1-2 minuti. Richiede sessione Root pronta. Non invia dati al PC.

### DevicePackSendTest

Invia una volta il volume scelto al ricevitore Mac e lo reinvia identico. Misura tempo, byte, hash, byte ricevuti, reinvio duplicato e numero di file impacchettati.

Gate: `-e chatstatPackSend true`, argomenti `-e chatstatPort <porta>`, `-e chatstatCode <codice>` e `-e chatstatVolume <N>`.

```shell
R=it.luigiscialpi.chatstat.debug.test/androidx.test.runner.AndroidJUnitRunner
./gradlew :pc-receiver:installDist
pc-receiver/build/install/pc-receiver/bin/pc-receiver --headless <cartella-da-almeno-3-GiB>
adb -s "$SERIAL" reverse --list
adb -s "$SERIAL" shell am force-stop it.luigiscialpi.chatstat.debug
adb -s "$SERIAL" shell am instrument -w -e chatstatPackSend true -e chatstatPort <porta> -e chatstatCode <codice> -e chatstatVolume 14 -e timeout_msec 900000 -e class it.luigiscialpi.chatstat.device.DevicePackSendTest $R
```

Durata attesa: circa 1-3 minuti per volume. Richiede ricevitore headless sul Mac, `adb reverse`, sessione Root pronta e almeno 3 GiB liberi sul Mac. Non stampa nomi, path o contenuti.

## T6 - Prove manuali

`[PROPRIETARIO]` Aiuta solo se richiesto.

1. Import su un secondo telefono o emulatore SENZA root: installa l'app debug, "Ripristina da archivio", scegli il file ricevuto in T3. Confronta la Dashboard con quella Root (periodo "sempre"): messaggi, inviati, ricevuti, chat, parole top 5, emoji top 5.
2. Finestra del ricevitore: `./gradlew :pc-receiver:run`, scegli una cartella, ripeti il comando di invio di T3 usando porta e codice mostrati nella finestra.
3. Disconnessione: durante l'invio (ricevitore di T3 attivo) stacca il cavo. Atteso: riga `ERROR` in `receiver.log`, nessun `.chatstat` incompleto e nessun file `.part` nella cartella del PC. Il comando di test sul PC si interrompe: dopo aver ricollegato, l'esito sul telefono si legge con `adb logcat -d -s TestRunner`. Per riprovare riavvia il ricevitore.
4. Windows: ripeti T3 e il punto 2 (`pc-receiver\build\install\pc-receiver\bin\pc-receiver.bat`).

Se il DB e' piccolo, l'invio dura pochi secondi e il punto 3 puo' non essere riproducibile: scrivilo.

## T7 - Export completo dalla UI (lo fa il proprietario)

Prerequisiti: app Debug, telefono in carica, debug USB autorizzato, ricevitore sul Mac con almeno 20 GiB liberi e nessuna disinstallazione. Non usare app release o dati WhatsApp.

Passi:

1. Aprire ChatStat Debug. Confermare che la Dashboard Root o Lite contiene i dati attesi.
2. Aprire il menu app e scegliere "Esporta verso PC".
3. Avviare il ricevitore sul Mac, scegliere una cartella vuota e annotare porta e codice mostrati.
4. Nella schermata "Export ChatStat archive", verificare i requisiti USB/ricevitore/tempo.
5. Selezionare sorgente, periodo, tipi media, chat e dimensione volume. `Start export` / "Avvia esportazione" resta disabilitato finche' sorgente, almeno una chat e almeno un tipo media non sono selezionati.
6. Inserire porta e codice PC, poi premere `Start export`.
7. Osservare "Preparing media plan..." / "Preparazione piano media...", poi "Sending media volume N..." / "Invio volume media N..." e infine "Sending core data..." / "Invio dati core...".

Tempi attesi: planning inferiore a 1 minuto; packing e invio media 9-13 minuti per archivi simili; core non misurato. Errori mostrati nella schermata sono DA VERIFICARE nei casi di disconnessione o cancellazione manuale. Nessun pulsante di pausa o annullamento e' presente nella UI trovata: l'interruzione manuale e la ripresa DA VERIFICARE.

Ripresa: nella schermata, la sezione "Interrupted exports" / "Esportazioni interrotte" elenca i job con core e media completati. Inserire nuova porta e codice, premere "Resume" / "Riprendi". `Delete job` / "Elimina job" cancella il job.

A fine export eseguire sul Mac:

```shell
python3 tools/archive/verify_archive.py CARTELLA
```

Non usare `--quick`. La verifica CRC di 14 GB richiede alcuni minuti. Risultato atteso: `RISULTATO: OK`.

Esito 2026-12-09: 29 volumi (28 media, 1 core), 14317766453 byte; `verify_archive.py` ha superato 364 controlli. Nessun `.part`. Il tentativo di scollegamento durante il core non e' riuscito: export completato prima della disconnessione.

## T8 - Import PC in streaming (P8)

Prerequisiti: gate build/unit verdi; F8 reale concluso; Redmi Root (`d511899c`) e Samsung Lite (`RFCY81GL5CW`) collegati. Usare solo `it.luigiscialpi.chatstat.debug`. Non toccare release o WhatsApp.

Esito import completo 2026-12-09: 28 volumi media e 1 core, 14317766453 byte sorgente. SQLite sorgente e destinazione: `integrity_check=ok`, 675 chat, 1153277 messaggi, 44981 righe media e 3213 chiamate; 2502 chiamate con chat e 711 senza chat certa. Presenti 28 ZIP media e tutti i 6180 file media fisici attesi. ZIP 1, 14 e 28: metadati delle entry e CRC verificati; un file fisico per volume confrontato con SHA-256. Nessun errore `ArchiveImportService` rilevato. Spazio app finale: 14155502 KiB; picco non campionato.

1. Chiedi e attendi un `ok` esplicito prima del test strumentato, che puo' cancellare i dati Debug:

   ```shell
   ./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=it.luigiscialpi.chatstat.data.archive.ArchiveMediaInstallerTest
   ```

   Atteso: 6 test verdi. Il test P8 usa media sintetici da 32 MiB e verifica che il picco nei file app resti entro 512 KiB sopra lo ZIP finale, senza salvare il `.chatstat` sorgente.

   Misura sintetica del core, sempre dopo ok esplicito:

   ```shell
   ./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=it.luigiscialpi.chatstat.data.archive.ArchiveCoreInstallerTest
   ```

   Report: solo byte del volume, picco e file finali. Usa un avatar sintetico da 16 MiB; non legge dati WhatsApp.

2. Installa Debug e prepara il ricevitore:

   ```shell
   ./gradlew :app:installDebug
   ./gradlew :pc-receiver:installDist
   ```

3. Sul Redmi esporta un archivio verso una cartella PC. Avvia il ricevitore con `ANDROID_SERIAL=d511899c`, poi esegui l'export dalla UI Debug.
4. Ferma e riavvia il ricevitore sulla stessa cartella con `ANDROID_SERIAL=RFCY81GL5CW`. Questo rimappa `adb reverse` sul Samsung.
5. Sul Samsung apri "Ripristina da archivio", inserisci porta e codice, cerca gli archivi sul PC e importa il gruppo. Procedi un passo alla volta; attendi "fatto" tra i passi.
6. Verifica spazio, database e media del solo pacchetto Debug. Usa `adb -s RFCY81GL5CW exec-out run-as it.luigiscialpi.chatstat.debug cat files/...` e controlla su PC con `sqlite3`, `zipfile` e `shasum`. Includi `-wal` e `-shm` nei controlli SQLite. Filtra `adb logcat -d` sui tag pertinenti.

Nei log/report stampa solo ID numerici, conteggi, dimensioni, SHA-256 e ultime 4 cifre dei JID. Non stampare nomi, numeri o testi.

## T9 - Misura staging core Root

Prerequisito: i file `files/msgstore.db` e `files/wa.db` esistono nel pacchetto Debug sul Redmi. Se mancano, fermati: connected test puo' cancellare i dati dell'app. Chiedi un `ok` esplicito prima del comando.

```shell
ANDROID_SERIAL=d511899c ./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=it.luigiscialpi.chatstat.device.DeviceCoreExportTest#convertsImportsAndMatchesRootStatistics -Pandroid.testInstrumentationRunnerArguments.chatstatDevice=true
```

Il test usa una copia gia' estratta dal pacchetto Debug; non apre o modifica WhatsApp. Report solo byte e conteggi. Misura conversione e import core, poi confronta 22 metriche aggregate.

Esito 2026-12-09: `msgstore.db` 835608576 byte; core 112430840 byte; conversione picco extra 537112576 byte; import picco extra 240640000 byte; 22 metriche, 0 differenze, 262 chat. Il volume core era gia' nel cache prima di misurare import.

Dopo il test reinstalla Debug. La cache Root potrebbe essere stata cancellata; ripristinala dal flusso Root di ChatStat Debug prima di altri export.

## 6. Chiusura

```
adb pull /sdcard/Android/data/it.luigiscialpi.chatstat.debug/files/device-tests "$HOME/chatstat-test/device-reports"
adb reverse --list
```

Se `adb pull` fallisce va bene: i numeri sono gia' nei file `t*.log`.

**Nota `adb push` e picker SAF:** su Android `adb push` non attiva automaticamente `MediaStore`, quindi i file `.chatstat` copiati via ADB in `/sdcard/Download/...` possono non comparire nel picker SAF (`Download`). Dopo `adb push`, eseguire lo scan esplicito su ciascun file (oppure navigare dal menu laterale del picker nella memoria interna del telefono):

```
adb shell 'for f in /sdcard/Download/<cartella>/*.chatstat; do am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file://$f" >/dev/null; done'
```

`[PROPRIETARIO]` Se hai attivato "Resta attivo" a mano, spegnilo.

`[PROPRIETARIO]` I file `.chatstat` in `$HOME/chatstat-test/ricevuti` contengono le chat IN CHIARO. Decidi quando cancellarli. L'app debug sul telefono conserva una copia dei DB: non disinstallarla da solo.

## 7. Report da consegnare

Salvalo in `$HOME/chatstat-test/report.md` (fuori dal repository).

```
# Report test archivio - <data>
- Repository: <git log --oneline -1> + patch 0001-0003
- Telefono: <modello>, Android <versione>, Magisk <versione>
- PC: <sistema>, <adb --version>, <java -version>
- Build: ktlintFormat (file modificati: ...), ktlintCheck, compile, unit test, androidTest: OK/FALLITO
- T1: <riga finale>
- T2: <tempi, spazio, tabella completa, riga finale>
- T2a: <tutte le righe, se eseguito>
- T3: <righe del test, riga RECEIVED, RISULTATO, hash uguale si/no>
- T4: <riga finale, porta rimossa si/no>
- T5: <tabella giro 1, tabella giro 2>
- T6: <cosa e' stato provato dal proprietario>
- T7: <tempi planning/media/core, pause/resume, verifica archivio, risultato>
- Non eseguito e perche': <...>
- Anomalie: <...>
```

Riporta solo quello che hai visto. Non scrivere "verificato" per cose non eseguite.
