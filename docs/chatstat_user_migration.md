# Migrazione dei vecchi utenti WhatStat verso ChatStat

Data: 2026-12-01
Stato: piano operativo, da eseguire

## Indice

- [1. Contesto e obiettivo](#1-contesto-e-obiettivo)
- [In breve](#in-breve)
- [2. Come funziona l'avviso remoto](#2-come-funziona-lavviso-remoto)
- [3. Prerequisiti](#3-prerequisiti)
- [4. Il testo dell'avviso (JSON)](#4-il-testo-dellavviso-json)
- [5. Test in debug sul telefono](#5-test-in-debug-sul-telefono)
- [6. Pubblicazione graduale](#6-pubblicazione-graduale)
- [7. Misurare i risultati](#7-misurare-i-risultati)
- [8. Promemoria e chiusura](#8-promemoria-e-chiusura)
- [9. Limiti](#9-limiti)
- [10. File di riferimento](#10-file-di-riferimento)
- [11. Registro di esecuzione](#11-registro-di-esecuzione)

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
3. Pubblicarlo per il 10% degli utenti (sezione 6) e controllare i risultati (sezione 7).
4. Estendere a tutti, in due passi (sezione 6).
5. Dopo qualche settimana, eventuale promemoria e poi chiusura (sezione 8).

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

**Tempi di arrivo.** In release l'intervallo minimo tra due download della configurazione è il valore di `tracking_config_ttl_minutes` (il README consiglia 10080, cioè 7 giorni). Ogni utente riceve l'avviso al primo download dopo la pubblicazione, quindi con un ritardo fino a quell'intervallo. Nelle build debug l'intervallo è 0.

## 3. Prerequisiti

- [ ] **ChatStat è in produzione** e il link funziona: `https://play.google.com/store/apps/details?id=it.luigiscialpi.chatstat`. Non pubblicare l'avviso prima, altrimenti i pulsanti portano a una pagina inesistente.
- [ ] **La versione della vecchia app in produzione contiene `UpdateGate`.** In Play Console, Release, Produzione, controlla il versionCode. Le versioni più vecchie non mostreranno nulla.
- [ ] **`force_update_config`** nel progetto `whatstat-c1a23` è `"enabled": false` oppure non esiste.
- [ ] **`tracking_config_ttl_minutes`**: annota il valore attuale. Se è 10080, l'avviso può arrivare con una settimana di ritardo. Abbassarlo non accelera chi ha già scaricato la configurazione: il nuovo valore viene adottato al prossimo download.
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

## 6. Pubblicazione graduale

Si usa una seconda condizione, *Utenti nel percentile casuale*, per mostrare l'avviso prima a una parte degli utenti. I nomi esatti delle regole possono cambiare leggermente nella console.

Ordine delle condizioni, dall'alto: `solo_debug`, poi la condizione percentuale.

| Passo | Condizione | `show_once_per_version` |
|---|---|---|
| 1 | Percentile da 0 a 10% | `true` |
| 2 | Dopo 2-3 giorni, se i controlli della sezione 7 sono a posto: da 0 a 50% | `true` |
| 3 | Dopo altri 2-3 giorni: nessuna condizione, valore predefinito con `"enabled": true` | `true` |

Ricorda che ogni utente riceve la nuova configurazione al primo download dopo la pubblicazione (sezione 2), quindi i tempi dei passi vanno letti con questo ritardo.

## 7. Misurare i risultati

**Nel progetto vecchio (`whatstat-c1a23`)**: l'avviso viene tracciato come overlay. Cerca l'evento `overlay_view` con il parametro `ws_overlay_name` uguale a `remote_warning`. Per vederlo nei report GA4, registra `ws_overlay_name` come dimensione personalizzata di evento. L'evento non viene inviato con `tracking_mode` impostato su `minimal` e può essere campionato da `tracking_sampling_percent`: controlla questi valori se i numeri sembrano troppo bassi.

**Nel progetto nuovo (`chatstat-1421d`)**: guarda i nuovi utenti con sorgente `whatstat`, mezzo `app`, campagna `migration`. Di solito il Play Store passa questi dati all'app al primo avvio e Analytics li mostra tra le sorgenti di acquisizione. Verifica dopo le prime installazioni che siano davvero visibili.

Il tocco sul pulsante principale non viene registrato a parte. L'indicatore che conta è il numero di installazioni arrivate con il parametro di provenienza.

## 8. Promemoria e chiusura

- Con `show_once_per_version: true` l'avviso compare una sola volta. Per chi non l'ha letto non c'è un secondo passaggio, a meno di un promemoria.
- **Promemoria (facoltativo).** Dopo qualche settimana dal 100% puoi mettere `"show_once_per_version": false` per 3-7 giorni. La finestra ricompare a ogni ritorno nell'app, senza bloccarla. Valuta il fastidio, perché può comparire anche rientrando dalla condivisione per l'importazione Lite.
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

## 11. Registro di esecuzione

Da compilare durante la migrazione.

| Data | Azione | Percentuale | Note |
|---|---|---|---|
| | Prerequisiti controllati | | |
| | Test in debug sul telefono | | |
| | Pubblicazione passo 1 | 10% | |
| | Pubblicazione passo 2 | 50% | |
| | Pubblicazione passo 3 | 100% | |
| | Promemoria (se fatto) | | |
| | Chiusura (`enabled: false`) | | |
