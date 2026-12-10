# Migrazione dei vecchi utenti WhatStat verso ChatStat

Data: 2026-12-01 (aggiornato il 2026-12-02)
Stato: piano operativo, da eseguire

> Stato 2026-12-10: documento storico. Nel branch `restore-original-play-app-id`, la build Release torna a `com.whatstats` e il tutorial non mostra piu' la nota di migrazione. Non usare le checklist di questo documento per inviare quella build a Google Play.

## Indice

- [1. Contesto e obiettivo](#1-contesto-e-obiettivo)
- [In breve](#in-breve)
- [2. Come funziona l'avviso remoto](#2-come-funziona-lavviso-remoto)
- [3. Prerequisiti](#3-prerequisiti)
- [4. Il testo dell'avviso (JSON)](#4-il-testo-dellavviso-json)
- [5. Test in debug sul telefono](#5-test-in-debug-sul-telefono)
- [6. Pubblicazione](#6-pubblicazione)
- [7. Misurare i risultati](#7-misurare-i-risultati)
- [8. Promemoria e chiusura](#8-promemoria-e-chiusura)
- [9. Limiti](#9-limiti)
- [10. File di riferimento](#10-file-di-riferimento)
- [11. Nota di benvenuto in ChatStat (brief per un'altra AI)](#11-nota-di-benvenuto-in-chatstat-brief-per-unaltra-ai)
- [12. Registro di esecuzione](#12-registro-di-esecuzione)

## 1. Contesto e obiettivo

La scheda Play Store di WhatStat è stata sospesa per motivi legali. L'app è stata rinominata ChatStat ed è un'app nuova: ha un `applicationId` diverso, quindi per Android e per il Play Store è un'altra app.

| | Vecchia app | Nuova app |
|---|---|---|
| Nome | WhatStat | ChatStat |
| `applicationId` | `com.whatstats` | `it.luigiscialpi.chatstat` |
| Build debug | `com.whatstats.debug` | `it.luigiscialpi.chatstat.debug` |
| Versione | 1.8.0 (versionCode 40, ultima nel repository) | 2.0.0 (versionCode 41) |
| Progetto Firebase | `whatstat-c1a23` | `chatstat-1421d` |

Gli utenti della vecchia app non ricevono ChatStat come aggiornamento. Con la scheda sospesa di solito non si possono nemmeno pubblicare nuove versioni della vecchia app (da verificare in Play Console). Il canale rimasto è l'**avviso remoto** già presente nella vecchia app, che si controlla da Remote Config del **progetto Firebase vecchio** (`whatstat-c1a23`).

Obiettivo: mostrare agli utenti della vecchia app una finestra non bloccante "WhatStat ora si chiama ChatStat", con un pulsante che apre la pagina Play Store di ChatStat. Nel testo dell'avviso si può usare il vecchio nome WhatStat (decisione dell'autore, 2026-12-01).

## In breve

1. Controllare i prerequisiti (sezione 3), in particolare che la pagina di ChatStat sia già in produzione.
2. Provare l'avviso solo sulla build debug del vecchio codice, sul telefono (sezione 5).
3. Pubblicarlo per tutti gli utenti subito, dopo il test e dopo la verifica del link (sezione 6).
4. Controllare i risultati (sezione 7).
5. Dopo qualche settimana, eventuale promemoria e poi chiusura (sezione 8).
6. Facoltativo: aggiungere in ChatStat una nota di benvenuto, nella prima pagina del tutorial, visibile solo a chi ha ancora WhatStat installata, con un blocco di 10 secondi sul pulsante Avanti. In debug è sempre visibile, per poterla provare (sezione 11).

## 2. Come funziona l'avviso remoto

Il codice è già nella vecchia app. `UpdateGate` legge da Remote Config la chiave `remote_warning_config`, che contiene un JSON. Questi sono i campi:

| Campo | Significato |
|---|---|
| `enabled` | Default `false`. Se è `false`, oppure se il JSON non è valido, non compare nulla |
| `show_once_per_version` | Default `true`. Vedi la tabella sotto |
| `title`, `message`, `primary_button`, `secondary_button` | Mappe lingua → testo. Si sceglie `pt_br` se il telefono è in portoghese del Brasile, poi la lingua del telefono, poi `en`. Se `title` e `message` risultano entrambi vuoti non compare nulla. Il secondo pulsante compare solo se ha un testo |
| `primary_action`, `secondary_action` | `dismiss` (default), `open_url`, `open_play_store` |
| `action_url` | Indirizzo aperto dall'azione `open_url` |

Si usa sempre `open_url`. L'azione `open_play_store` apre la scheda del pacchetto `com.whatstats`, che nel codice è scritto fisso, quindi porterebbe alla scheda vecchia.

**Cosa vede l'utente**

- Una finestra di dialogo non bloccante. Si chiude toccando fuori, con il tasto indietro o con il secondo pulsante. L'app resta usabile.
- Il pulsante principale esegue l'azione e poi chiude la finestra.
- La finestra compare al primo controllo dopo che la configurazione è stata scaricata. Il controllo avviene all'avvio, appena Remote Config è pronto, e a ogni ritorno nell'app (`onResume`).

**Quante volte compare** (`show_once_per_version`)

| Valore | Comportamento |
|---|---|
| `true` | L'app registra la versionCode installata nel momento in cui prepara la finestra, non quando l'utente la chiude. Ogni utente la vede una sola volta per versione, anche se non la legge, e poi non ricompare. Chi ha già visto un avviso remoto sulla stessa versione **non vedrà** questo |
| `false` | Ricompare a ogni controllo, cioè a ogni ritorno nell'app, anche rientrando dalla condivisione usata per importare una chat Lite, finché `enabled` resta `true`. Non blocca l'app, ma può infastidire |

**Da non usare mai: `force_update_config`.** Mostra una finestra che non si può chiudere e porta alla scheda Play della vecchia app, sospesa. Deve restare `"enabled": false` (o assente).

**Tempi di arrivo.** In release l'intervallo minimo tra due download della configurazione è il valore di `tracking_config_ttl_minutes`. Oggi è **60 minuti** (verificato dall'autore il 2026-12-02; il README consiglia 10080, cioè 7 giorni, ma in console è 60). Chi apre l'app riceve l'avviso al primo download dopo la pubblicazione, quindi al massimo circa un'ora dopo. Chi non apre l'app non lo riceve finché non la apre. Nelle build debug l'intervallo è 0.

## 3. Prerequisiti

- [ ] **ChatStat è in produzione** e il link funziona: `https://play.google.com/store/apps/details?id=it.luigiscialpi.chatstat`. Non pubblicare l'avviso prima, altrimenti i pulsanti portano a una pagina inesistente.
- [ ] **La versione della vecchia app in produzione contiene `UpdateGate`.** In Play Console, Release, Produzione, controlla il versionCode. Le versioni più vecchie non mostreranno nulla.
- [ ] **`force_update_config`** nel progetto `whatstat-c1a23` è `"enabled": false` oppure non esiste.
- [x] **`tracking_config_ttl_minutes`**: il valore attuale è 60 (2026-12-02), quindi l'avviso arriva a chi apre l'app entro circa un'ora. Se in futuro lo cambi, il nuovo valore viene adottato solo al download successivo.
- [ ] **`remote_warning_config`** esiste già? Se sì, annota il valore attuale. Con `show_once_per_version: true` chi ha già visto un avviso sulla stessa versione non vedrà il nuovo.
- [ ] **Accesso alla console** del progetto `whatstat-c1a23` (non a `chatstat-1421d`: le vecchie app leggono solo dal progetto vecchio).
- [ ] **Il progetto Firebase vecchio non va eliminato**: Remote Config, i feedback (Firestore) e le notifiche della vecchia app vivono lì.
- [ ] **Codice vecchio ricostruibile**: dopo il merge di `chatstat` in `master`, il vecchio pacchetto non esiste più in `master`. Crea un tag sull'ultimo commit con il vecchio codice, per poterlo ricompilare per i test:

  ```bash
  git tag whatstat-legacy-1.8.0 4285c91
  git push origin whatstat-legacy-1.8.0
  ```

## 4. Il testo dell'avviso (JSON)

Dove si imposta: console Firebase, progetto `whatstat-c1a23`, Remote Config, parametro `remote_warning_config` (tipo JSON).

Il testo è in 12 lingue (le stesse dei messaggi remoti dell'app). Le lingue senza testo ripiegano sull'inglese. Le traduzioni sono bozze: fai rivedere almeno `kk`, `hi` e `id` prima della pubblicazione.

Il link contiene un parametro di provenienza (`utm_source=whatstat`, `utm_medium=app`, `utm_campaign=migration`), che serve a contare le installazioni arrivate da qui (sezione 7).

```json
{
  "enabled": true,
  "show_once_per_version": true,
  "title": {
    "it": "WhatStat ora si chiama ChatStat",
    "en": "WhatStat is now ChatStat",
    "es": "WhatStat ahora se llama ChatStat",
    "fr": "WhatStat s'appelle désormais ChatStat",
    "de": "WhatStat heißt jetzt ChatStat",
    "tr": "WhatStat artık ChatStat",
    "pt_br": "O WhatStat agora se chama ChatStat",
    "hi": "WhatStat अब ChatStat है",
    "id": "WhatStat kini bernama ChatStat",
    "kk": "WhatStat енді ChatStat деп аталады",
    "ro": "WhatStat se numește acum ChatStat",
    "ru": "WhatStat теперь называется ChatStat"
  },
  "message": {
    "it": "L'app ha un nuovo nome e una nuova pagina sul Play Store. Installa ChatStat per ricevere gli aggiornamenti futuri. Dati e impostazioni non si trasferiscono: in ChatStat ripartirai da zero con le tue chat.",
    "en": "The app has a new name and a new Play Store page. Install ChatStat to get future updates. Data and settings are not transferred: in ChatStat you will start from scratch with your chats.",
    "es": "La app tiene un nuevo nombre y una nueva página en Google Play. Instala ChatStat para recibir las próximas actualizaciones. Los datos y los ajustes no se transfieren: en ChatStat empezarás de cero con tus chats.",
    "fr": "L'application a un nouveau nom et une nouvelle page sur le Play Store. Installez ChatStat pour recevoir les prochaines mises à jour. Les données et les réglages ne sont pas transférés : dans ChatStat, vous repartirez de zéro avec vos discussions.",
    "de": "Die App hat einen neuen Namen und eine neue Seite im Play Store. Installiere ChatStat, um künftige Updates zu erhalten. Daten und Einstellungen werden nicht übertragen: In ChatStat beginnst du mit deinen Chats von vorn.",
    "tr": "Uygulamanın yeni bir adı ve Play Store'da yeni bir sayfası var. Gelecekteki güncellemeleri almak için ChatStat'i yükleyin. Veriler ve ayarlar aktarılmaz: ChatStat'te sohbetlerinizle sıfırdan başlayacaksınız.",
    "pt_br": "O app tem um novo nome e uma nova página na Play Store. Instale o ChatStat para receber as próximas atualizações. Dados e configurações não são transferidos: no ChatStat você começa do zero com as suas conversas.",
    "hi": "ऐप का नया नाम और Play Store पर नया पेज है। आगे के अपडेट पाने के लिए ChatStat इंस्टॉल करें। डेटा और सेटिंग्स ट्रांसफर नहीं होतीं: ChatStat में आप अपनी चैट के साथ शुरुआत से शुरू करेंगे।",
    "id": "Aplikasi ini punya nama baru dan halaman baru di Play Store. Instal ChatStat untuk menerima pembaruan berikutnya. Data dan pengaturan tidak ikut berpindah: di ChatStat Anda akan memulai dari awal dengan obrolan Anda.",
    "kk": "Қолданбаның жаңа атауы және Play Store-да жаңа беті бар. Келесі жаңартуларды алу үшін ChatStat орнатыңыз. Деректер мен параметрлер көшірілмейді: ChatStat-та чаттарыңызбен басынан бастайсыз.",
    "ro": "Aplicația are un nume nou și o pagină nouă în Play Store. Instalează ChatStat pentru a primi actualizările viitoare. Datele și setările nu se transferă: în ChatStat vei porni de la zero cu conversațiile tale.",
    "ru": "У приложения новое название и новая страница в Play Маркете. Установите ChatStat, чтобы получать будущие обновления. Данные и настройки не переносятся: в ChatStat вы начнёте с нуля со своими чатами."
  },
  "primary_button": {
    "it": "Scarica ChatStat",
    "en": "Get ChatStat",
    "es": "Descargar ChatStat",
    "fr": "Télécharger ChatStat",
    "de": "ChatStat laden",
    "tr": "ChatStat'i indir",
    "pt_br": "Baixar o ChatStat",
    "hi": "ChatStat डाउनलोड करें",
    "id": "Unduh ChatStat",
    "kk": "ChatStat жүктеу",
    "ro": "Descarcă ChatStat",
    "ru": "Скачать ChatStat"
  },
  "secondary_button": {
    "it": "Più tardi",
    "en": "Later",
    "es": "Más tarde",
    "fr": "Plus tard",
    "de": "Später",
    "tr": "Daha sonra",
    "pt_br": "Mais tarde",
    "hi": "बाद में",
    "id": "Nanti",
    "kk": "Кейінірек",
    "ro": "Mai târziu",
    "ru": "Позже"
  },
  "primary_action": "open_url",
  "secondary_action": "dismiss",
  "action_url": "https://play.google.com/store/apps/details?id=it.luigiscialpi.chatstat&referrer=utm_source%3Dwhatstat%26utm_medium%3Dapp%26utm_campaign%3Dmigration"
}
```

Un JSON sbagliato non rompe l'app: viene letto come disattivato e non compare nulla. Per questo conviene sempre provarlo in debug (sezione 5) prima di pubblicarlo.

## 5. Test in debug sul telefono

Il test si fa sul telefono, con la build debug del **vecchio codice**. Quella build, `com.whatstats.debug`, è registrata nel progetto Firebase vecchio e in debug la configurazione si aggiorna a ogni avvio. La build debug del nuovo codice (`it.luigiscialpi.chatstat.debug`) appartiene al progetto nuovo e **non serve** per questo test.

**A. Procurarsi la build debug del vecchio codice**

Se sul telefono c'è già `com.whatstats.debug`, controlla che sia del vecchio codice:

```bash
adb shell pm list packages | grep whatstats
adb shell dumpsys package com.whatstats.debug | grep versionName
```

Deve risultare `versionName=1.8.0`. Altrimenti compilala dal vecchio commit (o dal tag creato nella sezione 3):

```bash
git worktree add ../WhatStat-old 4285c91
cd ../WhatStat-old
./gradlew installDebug
```

**B. Creare la condizione "solo debug"**

1. Console Firebase, progetto `whatstat-c1a23`, Remote Config.
2. Crea una condizione, per esempio `solo_debug`, con la regola *App* e scegli l'app `com.whatstats.debug`. Se la regola non compare, usa la proprietà utente `build_type` uguale a `debug`: funziona, ma può richiedere qualche ora per essere riconosciuta.
3. Tieni questa condizione **in cima** alla lista: Remote Config assegna il primo valore la cui condizione è vera.

**C. Impostare il parametro di test**

1. Crea (o modifica) il parametro `remote_warning_config`, tipo JSON.
2. **Valore predefinito**: `{"enabled": false}`. Vale per tutti gli utenti veri e non mostra nulla.
3. **Valore per la condizione `solo_debug`**: il JSON della sezione 4, con una sola modifica: `"show_once_per_version": false`. Così la finestra ricompare a ogni prova.
4. Se la pagina di ChatStat non è ancora pubblicata, cambia temporaneamente `action_url` con un indirizzo qualsiasi che puoi riconoscere (per esempio la pagina di un'altra tua app).
5. Premi *Pubblica modifiche*.

**D. Provare sul telefono**

1. Chiudi del tutto l'app debug e riaprila.
2. La finestra deve comparire entro pochi secondi, con titolo, testo e pulsanti nella lingua del telefono.
3. Il pulsante *Scarica ChatStat* deve aprire l'indirizzo impostato.
4. Tocca fuori dalla finestra, poi il tasto indietro, poi *Più tardi*: in tutti e tre i casi la finestra si chiude e l'app resta usabile.
5. Cambia la lingua del telefono: una lingua tra le 12 deve mostrare il testo corrispondente, una lingua non prevista (per esempio il giapponese) deve mostrare l'inglese.
6. Per ripetere la prova senza `show_once_per_version: false`, azzera i dati della build debug:

   ```bash
   adb shell pm clear com.whatstats.debug
   ```

**E. Dopo il test**

- Rimetti `action_url` all'indirizzo definitivo.
- Non abilitare ancora il valore per tutti: prosegui con la sezione 6.
- Gli utenti veri non hanno visto nulla in nessun momento del test, perché il valore predefinito era `{"enabled": false}`.

## 6. Pubblicazione

Decisione (2026-12-02): si pubblica per tutti subito, cioè al 100%, senza una fase a percentuale. Si fa dopo il test in debug (sezione 5) e dopo la verifica qui sotto.

**Come si pubblica**

1. Modifica il **valore predefinito** del parametro `remote_warning_config`: il JSON della sezione 4, con `"enabled": true` e `"show_once_per_version": true`.
2. Lascia il valore della condizione `solo_debug`: serve per ripetere le prove sulla build debug.
3. Premi *Pubblica modifiche*.

**Perché non serve una fase graduale**

- Un JSON sbagliato non fa danni: viene letto come disattivato e non compare nulla.
- Con `tracking_config_ttl_minutes` a 60 minuti, una fase ridotta darebbe risposte in poche ore: sarebbe possibile. Ma il test in debug ha già provato lo stesso JSON sullo stesso codice, quindi aggiunge poco.
- Ogni utente vede comunque l'avviso una sola volta e può chiuderlo (sezione 2).

**L'unico rischio reale** è un errore che non si può correggere dopo. Con `show_once_per_version: true` chi ha già visto l'avviso non lo rivede. Se il testo o il link sono sbagliati, quegli utenti restano con quello sbagliato. Per questo la verifica si fa **prima** di pubblicare:

- [ ] La pagina di ChatStat è in produzione e il link definitivo, aperto da un telefono, porta alla scheda giusta.
- [ ] Il JSON pubblicato è lo stesso provato in debug: cambia solo `show_once_per_version`.
- [ ] I testi sono stati riletti almeno in italiano e in inglese.
- [ ] `force_update_config` è disattivato (sezione 3).

**Se trovi un errore dopo la pubblicazione**

- Metti subito `"enabled": false`: chi non ha ancora scaricato la configurazione non vedrà nulla.
- Per far rivedere il testo corretto anche a chi ha già visto quello sbagliato, ripubblica il testo corretto con `"show_once_per_version": false` per un periodo breve, poi rimetti `true` o `"enabled": false`. Lo schema è quello del promemoria (sezione 8).

**Variante prudente (facoltativa).** Se preferisci una prima fase ridotta, aggiungi una condizione *Utenti nel percentile casuale* da 0 a 10%, sotto `solo_debug`, e allargala dopo i controlli della sezione 7. I nomi delle regole possono cambiare leggermente nella console.

## 7. Misurare i risultati

**Nel progetto vecchio (`whatstat-c1a23`)**: l'avviso viene tracciato come overlay. Cerca l'evento `overlay_view` con il parametro `ws_overlay_name` uguale a `remote_warning`. Per vederlo nei report GA4, registra `ws_overlay_name` come dimensione personalizzata di evento. L'evento non viene inviato con `tracking_mode` impostato su `minimal` e può essere campionato da `tracking_sampling_percent`: controlla questi valori se i numeri sembrano troppo bassi.

**Nel progetto nuovo (`chatstat-1421d`)**: guarda i nuovi utenti con sorgente `whatstat`, mezzo `app`, campagna `migration`. Di solito il Play Store passa questi dati all'app al primo avvio e Analytics li mostra tra le sorgenti di acquisizione. Verifica dopo le prime installazioni che siano davvero visibili.

Il tocco sul pulsante principale non viene registrato a parte. L'indicatore che conta è il numero di installazioni arrivate con il parametro di provenienza.

## 8. Promemoria e chiusura

- Con `show_once_per_version: true` l'avviso compare una sola volta. Per chi non l'ha letto non c'è un secondo passaggio, a meno di un promemoria.
- **Promemoria (facoltativo).** Dopo qualche settimana dalla pubblicazione puoi mettere `"show_once_per_version": false` per 3-7 giorni. La finestra ricompare a ogni ritorno nell'app, senza bloccarla. Valuta il fastidio, perché può comparire anche rientrando dalla condivisione per l'importazione Lite.
- **Chiusura.** Alla fine imposta `"enabled": false` (o elimina il parametro).
- **Progetto vecchio.** Non eliminarlo finché la vecchia app resta installata e usata: lì vivono Remote Config, i feedback e le notifiche. La decisione di spegnerlo si prende dopo la chiusura dell'avviso.

## 9. Limiti

- Raggiunge solo chi **riapre la vecchia app**, con rete attiva e con una versione che contiene `UpdateGate`.
- **Dati e impostazioni non si trasferiscono.** Sono due app separate: in ChatStat le chat Lite vanno importate di nuovo e in modalità Root si rifà l'estrazione, concedendo il permesso root anche alla nuova app.
- **Niente notifiche push.** Il servizio notifiche della vecchia app risponde a ogni messaggio mostrando la notifica di risposta ai feedback, quindi non è adatto a questo scopo.
- **Niente `force_update_config`** (sezione 2).
- Se la scheda della vecchia app tornasse disponibile, un ultimo aggiornamento con un avviso più visibile sarebbe possibile, e il nuovo versionCode azzererebbe anche la memoria di `show_once_per_version`.

## 10. File di riferimento

Nel pacchetto vecchio (`com.whatstats`, ultimo commit prima della rinomina: `4285c91`), con gli stessi file sotto `it/luigiscialpi/chatstat/` nella branch `chatstat`:

| File | Cosa contiene |
|---|---|
| `update/UpdateGate.kt` | Lettura di `remote_warning_config` e `force_update_config`, scelta della lingua, azioni |
| `ui/MainViewModel.kt` | `checkRemoteWarning()` e stato della finestra |
| `MainActivity.kt` | Finestra di dialogo e momenti in cui viene controllata (`telemetryReady` e `onResume`) |
| `telemetry/TelemetryRepository.kt` | Download di Remote Config e intervallo (`refreshRemoteConfig`) |

Altri documenti:

- [Firebase Operations Runbook](Firebase/Firebase_Analytics_Forced_Update_Plan.md), sezione 11 (Remote warning runbook).
- [README](../README.md), sezione sulla telemetria e sul Remote Config.

## 11. Nota di benvenuto in ChatStat (brief per un'altra AI)

Questa sezione è scritta per un'altra AI che sviluppa la funzione. Contiene tutto quello che serve: i percorsi sono stati verificati sul commit `3408a7f` della branch `chatstat`. Se qualcosa non corrisponde a quanto scritto qui, **fermarsi e riferire**, senza improvvisare.

### 11.1 Obiettivo e decisione

Chi arriva da WhatStat apre ChatStat e la trova vuota: i dati non si possono trasferire (sezione 9). Serve un breve messaggio che lo spieghi, mostrato (nella build release) **solo al primo avvio** e **solo se la vecchia app WhatStat è ancora installata**. Chi non arriva da WhatStat non lo vede mai. Nella build debug è sempre visibile, così Luigi può provarlo (vedi sotto).

Decisione (2026-12-02): il messaggio è una **nota nella prima pagina del tutorial** (la pagina di benvenuto, `WelcomeTutorialPage`). Il tutorial compare già una volta sola, al primo avvio, quindi non servono nuovi dialoghi né nuove preferenze salvate. È stata scartata la finestra di dialogo in `MainActivity`: si sovrapporrebbe al tutorial e agli altri avvisi (aggiornamento forzato, avviso remoto, risposta ai feedback) e richiederebbe di ricordare che è già stata mostrata.

Non è una pagina nuova: è un blocco aggiunto alla pagina di benvenuto che c'è già. Così `PAGE_COUNT`, `IMPORT_PAGE` e gli indici delle altre pagine non cambiano.

**Quando compare la nota**

| Build | Quando |
|---|---|
| Release | Solo al primo avvio del tutorial e solo se la vecchia app WhatStat è installata |
| Debug | Sempre, anche riaprendo il tutorial dalle impostazioni, anche senza la vecchia app. Serve a Luigi per vedere come appare la pagina |

**Blocco di 10 secondi.** Quando la nota è visibile, il pulsante *Avanti* della pagina di benvenuto resta disattivo per **10 secondi**, con il conto alla rovescia sul pulsante ("Aspetta 10s", "Aspetta 9s", ...) e con lo scorrimento laterale bloccato. È lo stesso schema che la pagina di importazione usa per i suoi 15 secondi: serve a far leggere la nota. Dopo i 10 secondi non si ripete nella stessa sessione del tutorial. Non si crea nessuna stringa nuova: si riusa `tutorial_next_wait`.

**Contenuto della nota.** Dice che ChatStat è la continuazione di WhatStat (la stessa app, migliorata) e che i dati non si trasferiscono. È un riquadro **ben visibile**: bordo colorato, titolo in grassetto e testo di dimensione normale (non piccolo).

Testo in italiano:

- Titolo (grassetto): *«WhatStat ora si chiama ChatStat»*
- Corpo: *«ChatStat è la continuazione di WhatStat: la stessa app, ma migliorata. I dati non si trasferiscono, quindi per ritrovare le statistiche importa di nuovo le chat. Poi potrai disinstallare WhatStat.»*

Il titolo è lo stesso dell'avviso remoto (sezione 4), così avviso e nota sono coerenti.

### 11.2 Regole

1. Lavora su una branch nuova da `chatstat`: `git switch -c feat/migration-note`. Non lavorare su `chatstat` né su `master`.
2. Tocca **solo** i file elencati in 11.3. Niente altro, nemmeno per "sistemare" avvisi o formattazione di altri file.
3. **Non** aggiungere dipendenze (niente Install Referrer, niente librerie nuove).
4. **Non** modificare `MainActivity.kt`, `PAGE_COUNT`, `IMPORT_PAGE` né l'ordine delle pagine del tutorial.
5. **Non** aggiungere eventi di telemetria né preferenze salvate. Il tracciamento `TrackOverlayView("tutorial")` esistente resta com'è.
6. Fai **tre commit**, uno per passo (11.4, 11.5, 11.6). **Non fare `git push`**: lo fa Luigi.
7. Dopo ogni passo esegui il controllo indicato. Se un comando fallisce e non capisci perché, **fermati e riferisci** l'errore completo: non provare correzioni a caso.
8. Usa `./gradlew :app:ktlintFormat` solo per rimettere in ordine la formattazione dei file che hai creato o modificato tu.

### 11.3 Dove si lavora

| File | Cosa serve sapere |
|---|---|
| `app/src/main/AndroidManifest.xml` | Il blocco `<queries>` (righe 18-20) contiene già i pacchetti `com.whatsapp` e `com.whatsapp.w4b`. Servono i due pacchetti della vecchia app |
| `app/src/main/java/it/luigiscialpi/chatstat/migration/LegacyAppDetector.kt` | **File nuovo** (la cartella `migration` non esiste ancora) |
| `app/src/test/java/it/luigiscialpi/chatstat/migration/LegacyAppDetectorTest.kt` | **File nuovo**. I test sono JUnit4 (`org.junit.Test`, `org.junit.Assert`) |
| `app/src/main/res/values*/strings.xml` | 13 file, uno per lingua (elenco in 11.5) |
| `app/src/main/java/it/luigiscialpi/chatstat/ui/screen/tutorial/TutorialOverlay.kt` | `TutorialOverlay(isFirstView, onComplete)` alla riga 82. Il pager chiama `WelcomeTutorialPage()` per la pagina 0 (e nel ramo `else`). Il conto alla rovescia della pagina di importazione (righe 91-105 e 132-134, label alla riga 196) è il modello da imitare. `PAGE_COUNT = 7`, `IMPORT_PAGE = 2` e `COUNTDOWN_SECS = 15` non si toccano |
| `app/src/main/java/it/luigiscialpi/chatstat/ui/navigation/AppNavigation.kt` | Alla riga ~207 chiama `TutorialOverlay(isFirstView = !hasSeenTutorial, ...)`. Ha già `hasSeenTutorial` (riga 130) e `showTutorial` |

Le vecchie app da cercare sono `com.whatstats` (release) e `com.whatstats.debug` (debug). La build debug di ChatStat (`it.luigiscialpi.chatstat.debug`) deve riconoscere anche la vecchia debug, perché è quella usata per le prove.

### 11.4 Passo 1: rilevamento della vecchia app (commit 1)

**a) Manifest.** Nel blocco `<queries>` esistente aggiungi, dopo le righe di WhatsApp:

```xml
<package android:name="com.whatstats" />
<package android:name="com.whatstats.debug" />
```

**b) File nuovo** `app/src/main/java/it/luigiscialpi/chatstat/migration/LegacyAppDetector.kt`:

```kotlin
package it.luigiscialpi.chatstat.migration

import android.content.pm.PackageManager
import android.os.Build

/** Pacchetti della vecchia app WhatStat: release e debug. */
internal val LEGACY_PACKAGE_NAMES = listOf("com.whatstats", "com.whatstats.debug")

/** Vero se almeno uno dei pacchetti della vecchia app risulta installato. Logica pura, testabile. */
internal fun isLegacyAppInstalled(isInstalled: (String) -> Boolean): Boolean = LEGACY_PACKAGE_NAMES.any(isInstalled)

/**
 * Decide se mostrare la nota di migrazione.
 * Debug: sempre (serve per provare la pagina). Release: solo al primo avvio e solo con la vecchia app installata.
 */
internal fun shouldShowMigrationNote(
    isDebugBuild: Boolean,
    isFirstView: Boolean,
    legacyAppInstalled: Boolean,
): Boolean = isDebugBuild || (isFirstView && legacyAppInstalled)

/** Controlla con PackageManager. Funziona perché i pacchetti sono nel blocco <queries> del manifest. */
@Suppress("DEPRECATION")
internal fun PackageManager.isPackageInstalled(packageName: String): Boolean =
    try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            getPackageInfo(packageName, 0)
        }
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }
```

**c) Test.** File nuovo `app/src/test/java/it/luigiscialpi/chatstat/migration/LegacyAppDetectorTest.kt`:

```kotlin
package it.luigiscialpi.chatstat.migration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyAppDetectorTest {
    @Test
    fun falseWhenNoLegacyPackageIsInstalled() {
        assertFalse(isLegacyAppInstalled { false })
    }

    @Test
    fun trueWhenReleasePackageIsInstalled() {
        assertTrue(isLegacyAppInstalled { it == "com.whatstats" })
    }

    @Test
    fun trueWhenDebugPackageIsInstalled() {
        assertTrue(isLegacyAppInstalled { it == "com.whatstats.debug" })
    }

    @Test
    fun checksExactlyTheTwoLegacyPackages() {
        assertEquals(listOf("com.whatstats", "com.whatstats.debug"), LEGACY_PACKAGE_NAMES)
    }

    @Test
    fun releaseFirstViewWithLegacyAppShowsNote() {
        assertTrue(shouldShowMigrationNote(isDebugBuild = false, isFirstView = true, legacyAppInstalled = true))
    }

    @Test
    fun releaseFirstViewWithoutLegacyAppHidesNote() {
        assertFalse(shouldShowMigrationNote(isDebugBuild = false, isFirstView = true, legacyAppInstalled = false))
    }

    @Test
    fun releaseReopenedTutorialHidesNoteEvenWithLegacyApp() {
        assertFalse(shouldShowMigrationNote(isDebugBuild = false, isFirstView = false, legacyAppInstalled = true))
    }

    @Test
    fun debugFirstViewWithoutLegacyAppShowsNote() {
        assertTrue(shouldShowMigrationNote(isDebugBuild = true, isFirstView = true, legacyAppInstalled = false))
    }

    @Test
    fun debugReopenedTutorialWithoutLegacyAppShowsNote() {
        assertTrue(shouldShowMigrationNote(isDebugBuild = true, isFirstView = false, legacyAppInstalled = false))
    }
}
```

**Controllo del passo 1** (devono passare entrambi):

```bash
./gradlew :app:ktlintCheck
./gradlew :app:testDebugUnitTest --tests "it.luigiscialpi.chatstat.migration.LegacyAppDetectorTest"
```

**Commit 1:** `feat(migration): detect the old app and decide when to show the note`

### 11.5 Passo 2: stringhe in tutte le lingue (commit 2)

Le stringhe sono **due**: `tutorial_migration_note_title` (titolo) e `tutorial_migration_note` (corpo). Vanno aggiunte in **tutti e 13** i file `strings.xml`, subito dopo l'elemento `<string name="tutorial_desc_welcome">…</string>`, **nell'ordine titolo, poi corpo**. Copia le righe così come sono: gli apostrofi sono già preceduti da `\` come richiede Android. **Non tradurre di nuovo e non modificare i testi.**

Attenzione: per l'indonesiano esistono **due** cartelle, `values-id` e `values-in`, e vanno aggiornate entrambe con lo stesso testo. L'inglese è nella cartella senza suffisso, `values`.

**Titolo** (`tutorial_migration_note_title`):

| Cartella | Riga da aggiungere |
|---|---|
| `values-it` | `<string name="tutorial_migration_note_title">WhatStat ora si chiama ChatStat</string>` |
| `values` | `<string name="tutorial_migration_note_title">WhatStat is now ChatStat</string>` |
| `values-es` | `<string name="tutorial_migration_note_title">WhatStat ahora se llama ChatStat</string>` |
| `values-fr` | `<string name="tutorial_migration_note_title">WhatStat s\'appelle désormais ChatStat</string>` |
| `values-de` | `<string name="tutorial_migration_note_title">WhatStat heißt jetzt ChatStat</string>` |
| `values-tr` | `<string name="tutorial_migration_note_title">WhatStat artık ChatStat</string>` |
| `values-pt-rBR` | `<string name="tutorial_migration_note_title">O WhatStat agora se chama ChatStat</string>` |
| `values-hi` | `<string name="tutorial_migration_note_title">WhatStat अब ChatStat है</string>` |
| `values-id` | `<string name="tutorial_migration_note_title">WhatStat kini bernama ChatStat</string>` |
| `values-in` | `<string name="tutorial_migration_note_title">WhatStat kini bernama ChatStat</string>` |
| `values-kk` | `<string name="tutorial_migration_note_title">WhatStat енді ChatStat деп аталады</string>` |
| `values-ro` | `<string name="tutorial_migration_note_title">WhatStat se numește acum ChatStat</string>` |
| `values-ru` | `<string name="tutorial_migration_note_title">WhatStat теперь называется ChatStat</string>` |

**Corpo** (`tutorial_migration_note`):

| Cartella | Riga da aggiungere |
|---|---|
| `values-it` | `<string name="tutorial_migration_note">ChatStat è la continuazione di WhatStat: la stessa app, ma migliorata. I dati non si trasferiscono, quindi per ritrovare le statistiche importa di nuovo le chat. Poi potrai disinstallare WhatStat.</string>` |
| `values` | `<string name="tutorial_migration_note">ChatStat is the continuation of WhatStat: the same app, only better. Your data is not transferred, so import your chats again to get your statistics back. You can then uninstall WhatStat.</string>` |
| `values-es` | `<string name="tutorial_migration_note">ChatStat es la continuación de WhatStat: la misma app, pero mejorada. Tus datos no se transfieren, así que importa de nuevo tus chats para recuperar tus estadísticas. Después podrás desinstalar WhatStat.</string>` |
| `values-fr` | `<string name="tutorial_migration_note">ChatStat est la suite de WhatStat : la même application, en mieux. Vos données ne sont pas transférées : importez de nouveau vos discussions pour retrouver vos statistiques. Vous pourrez ensuite désinstaller WhatStat.</string>` |
| `values-de` | `<string name="tutorial_migration_note">ChatStat ist die Fortsetzung von WhatStat: dieselbe App, nur besser. Deine Daten werden nicht übertragen, importiere deshalb deine Chats erneut, um deine Statistiken wiederzubekommen. Danach kannst du WhatStat deinstallieren.</string>` |
| `values-tr` | `<string name="tutorial_migration_note">ChatStat, WhatStat\'in devamıdır: aynı uygulama, ama daha iyisi. Verileriniz aktarılmaz; istatistiklerinize yeniden ulaşmak için sohbetlerinizi tekrar içe aktarın. Ardından WhatStat\'i kaldırabilirsiniz.</string>` |
| `values-pt-rBR` | `<string name="tutorial_migration_note">O ChatStat é a continuação do WhatStat: o mesmo app, só que melhor. Seus dados não são transferidos, então importe suas conversas novamente para recuperar suas estatísticas. Depois você pode desinstalar o WhatStat.</string>` |
| `values-hi` | `<string name="tutorial_migration_note">ChatStat, WhatStat का ही अगला रूप है: वही ऐप, लेकिन और बेहतर। आपका डेटा ट्रांसफर नहीं होता, इसलिए अपने आँकड़े वापस पाने के लिए चैट दोबारा इम्पोर्ट करें। उसके बाद आप WhatStat अनइंस्टॉल कर सकते हैं।</string>` |
| `values-id` | `<string name="tutorial_migration_note">ChatStat adalah kelanjutan dari WhatStat: aplikasi yang sama, tetapi lebih baik. Data Anda tidak ikut berpindah, jadi impor ulang obrolan Anda untuk mendapatkan kembali statistik. Setelah itu Anda dapat mencopot pemasangan WhatStat.</string>` |
| `values-in` | `<string name="tutorial_migration_note">ChatStat adalah kelanjutan dari WhatStat: aplikasi yang sama, tetapi lebih baik. Data Anda tidak ikut berpindah, jadi impor ulang obrolan Anda untuk mendapatkan kembali statistik. Setelah itu Anda dapat mencopot pemasangan WhatStat.</string>` |
| `values-kk` | `<string name="tutorial_migration_note">ChatStat — WhatStat-тың жалғасы: сол қолданба, бірақ жақсартылған. Деректеріңіз көшірілмейді, сондықтан статистиканы қайта алу үшін чаттарды қайта импорттаңыз. Содан кейін WhatStat-ты жоюға болады.</string>` |
| `values-ro` | `<string name="tutorial_migration_note">ChatStat este continuarea lui WhatStat: aceeași aplicație, dar îmbunătățită. Datele tale nu se transferă, așa că importă din nou conversațiile pentru a-ți recupera statisticile. Apoi poți dezinstala WhatStat.</string>` |
| `values-ru` | `<string name="tutorial_migration_note">ChatStat — это продолжение WhatStat: то же приложение, но лучше. Ваши данные не переносятся, поэтому, чтобы вернуть статистику, импортируйте чаты заново. После этого можно удалить WhatStat.</string>` |

Le traduzioni sono bozze scritte da un'AI: Luigi le farà rivedere, soprattutto kazako, hindi e indonesiano. Se un testo cambierà, si cambia solo la riga in queste tabelle e nel file.

**Controllo del passo 2:**

```bash
grep -l 'name="tutorial_migration_note"' app/src/main/res/values*/strings.xml | wc -l
grep -l 'name="tutorial_migration_note_title"' app/src/main/res/values*/strings.xml | wc -l
```

Entrambi devono stampare `13`. Poi `./gradlew :app:ktlintCheck`.

**Commit 2:** `feat(i18n): add the migration note strings in all languages`

### 11.6 Passo 3: la nota e il blocco di 10 secondi (commit 3)

**a) `TutorialOverlay.kt`, costanti.** Subito dopo `private const val COUNTDOWN_SECS = 15` aggiungi:

```kotlin
private const val WELCOME_PAGE = 0
private const val MIGRATION_COUNTDOWN_SECS = 10
```

**b) `TutorialOverlay.kt`, firma.** Aggiungi un parametro con valore predefinito, subito dopo `isFirstView`:

```kotlin
@Composable
fun TutorialOverlay(
    isFirstView: Boolean,
    showMigrationNote: Boolean = false,
    onComplete: () -> Unit,
) {
```

**c) `TutorialOverlay.kt`, conto alla rovescia.** Subito dopo il `LaunchedEffect(pagerState.currentPage) { ... }` dell'importazione (finisce alla riga 105) aggiungi lo stato e un secondo effetto, stesso schema:

```kotlin
var migrationCountdownSecs by remember { mutableIntStateOf(MIGRATION_COUNTDOWN_SECS) }
var migrationCountdownDone by remember { mutableStateOf(false) }

// Stesso schema dell'importazione: parte solo se la nota è visibile, solo sulla pagina di
// benvenuto e una volta sola per sessione del tutorial.
LaunchedEffect(pagerState.currentPage, showMigrationNote) {
    if (showMigrationNote && pagerState.currentPage == WELCOME_PAGE && !migrationCountdownDone) {
        migrationCountdownSecs = MIGRATION_COUNTDOWN_SECS
        while (migrationCountdownSecs > 0) {
            kotlinx.coroutines.delay(1_000L)
            migrationCountdownSecs--
        }
        migrationCountdownDone = true
    }
}
```

**d) `TutorialOverlay.kt`, blocco del pulsante e dello scorrimento.** Le due righe (132-134)

```kotlin
// Swipe locked while countdown is running on the import page.
val isOnImportPage = pagerState.currentPage == IMPORT_PAGE
val isNextLocked = isOnImportPage && !importCountdownDone
```

diventano (`isOnImportPage` non è usato altrove):

```kotlin
// Swipe locked while a countdown is running: import page, or welcome page with the migration note.
val isImportLocked = pagerState.currentPage == IMPORT_PAGE && !importCountdownDone
val isMigrationLocked =
    showMigrationNote && pagerState.currentPage == WELCOME_PAGE && !migrationCountdownDone
val isNextLocked = isImportLocked || isMigrationLocked
val lockSecs = if (isMigrationLocked) migrationCountdownSecs else importCountdownSecs
```

Nel `Text` del pulsante *Avanti* (riga 196) l'unica modifica è usare `lockSecs`:

```kotlin
isNextLocked ->
    stringResource(R.string.tutorial_next_wait, lockSecs)
```

`HorizontalPager(userScrollEnabled = !isNextLocked)` e `Button(enabled = !isNextLocked)` restano identici: usano già `isNextLocked`.

**e) `TutorialOverlay.kt`, pager.** Nel `when (page)` la pagina 0 e il ramo `else` passano il parametro:

```kotlin
0 -> WelcomeTutorialPage(showMigrationNote)
...
else -> WelcomeTutorialPage(showMigrationNote)
```

**f) `TutorialOverlay.kt`, pagina di benvenuto.** La funzione `private fun WelcomeTutorialPage()` diventa `private fun WelcomeTutorialPage(showMigrationNote: Boolean)`. Nella sua `Column`, **dopo** il `Text` con `R.string.tutorial_desc_welcome` e prima della chiusura della `Column`, aggiungi:

```kotlin
if (showMigrationNote) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colorScheme.secondaryContainer,
        border = BorderStroke(2.dp, colorScheme.primary),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(16.dp),
        ) {
            Text(
                text = stringResource(R.string.tutorial_migration_note_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onSecondaryContainer,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.tutorial_migration_note),
                style = MaterialTheme.typography.bodyLarge,
                color = colorScheme.onSecondaryContainer,
                textAlign = TextAlign.Center,
            )
        }
    }
}
```

Con la nota la pagina diventa più alta, e su schermi piccoli o con carattere grande potrebbe non starci. Per questo la `Column` principale di `WelcomeTutorialPage` (righe 225-229) cambia così: scorre in verticale e, con la nota, riduce la spaziatura.

**Attenzione:** lo stesso identico blocco compare anche in `ReadyTutorialPage` (riga ~1047, l'ultima pagina). **Quello non si tocca.** Modifica solo il primo, quello dentro `WelcomeTutorialPage`. Oggi è:

```kotlin
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(24.dp),
            modifier = Modifier.padding(horizontal = 32.dp),
        ) {
```

Diventa:

```kotlin
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (showMigrationNote) 16.dp else 24.dp),
            modifier =
                Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 32.dp, vertical = 16.dp),
        ) {
```

`Surface`, `RoundedCornerShape`, `TextAlign`, `FontWeight`, `Column`, `Arrangement`, `Alignment` e `padding` sono **già importati**. Vanno **aggiunti** in `TutorialOverlay.kt` solo questi tre import (in ordine; se sbagli posizione `ktlintFormat` la sistema):

```kotlin
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
```

**g) `AppNavigation.kt`.** Dove c'è la chiamata `TutorialOverlay(...)` (riga ~207), calcola il valore e passalo. Il calcolo va **sopra** il `Box` (riga 173), subito dopo `val showTutorial by ...` (riga 131). Nella funzione `appNavigation` non c'è un `Context`: aggiungi `val context = LocalContext.current`.

```kotlin
val context = LocalContext.current
val showMigrationNote =
    remember(showTutorial, hasSeenTutorial) {
        shouldShowMigrationNote(
            isDebugBuild = BuildConfig.DEBUG,
            isFirstView = !hasSeenTutorial,
            legacyAppInstalled =
                isLegacyAppInstalled { name ->
                    context.packageManager.isPackageInstalled(name)
                },
        )
    }
```

e nella chiamata:

```kotlin
TutorialOverlay(
    isFirstView = !hasSeenTutorial,
    showMigrationNote = showMigrationNote,
    onComplete = { mainViewModel.completeTutorial() },
)
```

Effetto: in **release** la nota compare solo al primo avvio con la vecchia app installata. In **debug** compare sempre, anche riaprendo il tutorial dal drawer, e anche senza la vecchia app.

Import da aggiungere in `AppNavigation.kt` (in ordine, come gli altri; se sbagli posizione, `ktlintFormat` la sistema):

| Import | Dove va |
|---|---|
| `androidx.compose.runtime.remember` (oggi manca) | dopo `androidx.compose.runtime.getValue` |
| `it.luigiscialpi.chatstat.BuildConfig` | prima di `it.luigiscialpi.chatstat.R` |
| `it.luigiscialpi.chatstat.migration.isLegacyAppInstalled` | dopo `...data.repository.WhatsAppRepository` |
| `it.luigiscialpi.chatstat.migration.isPackageInstalled` | subito dopo il precedente |
| `it.luigiscialpi.chatstat.migration.shouldShowMigrationNote` | subito dopo il precedente |

`androidx.compose.ui.platform.LocalContext` c'è già: non duplicarlo. Se `remember` risulta già importato, non aggiungerlo. In `TutorialOverlay.kt` gli unici import nuovi sono i tre del punto f. Per il conto alla rovescia `mutableIntStateOf`, `mutableStateOf`, `remember`, `LaunchedEffect`, `getValue` e `setValue` ci sono già.

**Controllo del passo 3:**

```bash
./gradlew :app:ktlintCheck :app:testDebugUnitTest :app:assembleDebug
```

Tutti e tre devono finire con `BUILD SUCCESSFUL`.

**Commit 3:** `feat(ui): show a migration note with a 10-second lock on the first tutorial page`

### 11.7 Controlli finali

`git diff --stat chatstat...HEAD` deve mostrare **esattamente 18 file**: 1 manifest, 1 `LegacyAppDetector.kt`, 1 `LegacyAppDetectorTest.kt`, 13 `strings.xml`, `TutorialOverlay.kt` e `AppNavigation.kt`. Se ce ne sono altri, annulla le modifiche in più e riferisci.

### 11.8 Prova manuale (la fa Luigi sul telefono)

La nota è sempre visibile nella build debug, quindi **la pagina si prova anche senza la vecchia app**.

| Scenario (build debug `it.luigiscialpi.chatstat.debug`) | Risultato atteso |
|---|---|
| Si azzera con `adb shell pm clear it.luigiscialpi.chatstat.debug` e si riapre, **senza** la vecchia WhatStat sul telefono | Il tutorial parte, la prima pagina mostra il riquadro bordato sotto la descrizione, con il titolo in grassetto. Il pulsante dice "Aspetta 10s" e scende fino a 1, poi diventa "Avanti". Durante l'attesa il pulsante è disattivo e scorrendo di lato non si cambia pagina. Il pulsante "Salta" non c'è (primo avvio) |
| Tutorial riaperto dal drawer (primo avvio già fatto) | Nota e blocco di 10 secondi ci sono anche qui. "Salta" è visibile e permette di uscire |
| Dopo i 10 secondi: pagina 2, poi di nuovo pagina 1 | Il blocco non si ripete |
| Pagine 2-7 | Invariate. Il conto alla rovescia di 15 secondi nella pagina di importazione funziona come prima, con il suo numero (non quello dei 10 secondi) |
| Cambio della lingua dell'app (almeno italiano, inglese e una tra kazako, hindi, indonesiano) | La nota compare nella lingua scelta |
| Schermo piccolo o carattere grande (Impostazioni > Display > dimensione carattere al massimo) | La pagina scorre in verticale e il testo non è tagliato. Con schermo normale il riquadro è tutto visibile senza scorrere |
| Tema chiaro e scuro | Titolo, testo e bordo sono leggibili e il riquadro si distingue dallo sfondo |

Il comportamento **release** (nota solo al primo avvio e solo con la vecchia app) è coperto dai test JVM di `shouldShowMigrationNote`. Per vederlo sul telefono serve una build release (`./gradlew :app:assembleRelease`, con la firma di Luigi) installata con la vecchia WhatStat presente, poi senza.

### 11.9 Rapporto finale

Al termine l'AI scrive:

1. I tre hash dei commit e i loro messaggi.
2. Le ultime righe dell'output dei comandi del passo 3 (con `BUILD SUCCESSFUL`).
3. L'elenco dei file modificati (`git diff --stat chatstat...HEAD`).
4. Qualunque cosa non corrispondesse a questo brief.
5. Conferma di **non aver eseguito `git push`**.

### 11.10 Testo da incollare all'altra AI

```text
Leggi la sezione 11 di docs/chatstat_user_migration.md e implementala in modo letterale.
Lavora su una branch nuova da chatstat (feat/migration-note) e fai tre commit, uno per
passo. Tocca solo i 18 file indicati, non aggiungere dipendenze, non fare git push.
La nota ha un blocco di 10 secondi sul pulsante Avanti e in debug è sempre visibile:
è voluto, segui il codice del documento.
Non tradurre di nuovo le stringhe: copia quelle delle tabelle (titolo e corpo). Dopo ogni passo esegui il
controllo indicato. Se qualcosa non corrisponde al documento o un comando fallisce,
fermati e riferiscimi l'errore completo, senza provare correzioni a caso.
Quando hai finito, scrivi il rapporto finale descritto in 11.9.
```

## 12. Registro di esecuzione

Da compilare durante la migrazione.

| Data | Azione | Note |
|---|---|---|
| | Prerequisiti controllati | |
| | Test in debug sul telefono | |
| | Verifica del link e del JSON prima di pubblicare | |
| | Pubblicazione per tutti (100%) | |
| | Nota di benvenuto sviluppata e rilasciata (sezione 11) | |
| | Promemoria (se fatto) | |
| | Chiusura (`enabled: false`) | |
