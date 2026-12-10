# Ricevitore PC: come pubblicare gli eseguibili

Il workflow `.github/workflows/receiver-release.yml` costruisce il ricevitore con un Java ridotto incluso, quindi l'utente non installa Java.
Le build del ricevitore usano `--configure-on-demand` per evitare la configurazione della firma dell'app Android.
I pacchetti Windows/macOS e la finestra del ricevitore usano l'icona principale di WhatStat.

## Prova senza pubblicare

1. Su GitHub apri Actions, scegli "Build PC Receiver" e premi "Run workflow".
2. A fine lavoro scarica gli artifact `receiver-macos-arm64`, `receiver-macos-x64` e `receiver-windows-x64`.
3. Scompatta e apri l'app. Controlla che la finestra mostri lo stato del telefono.

## Pubblicare una release

Nel repository WhatStat, esegui `./bootstrap_project.sh` e scegli "Pubblica PC Receiver".
Lo script propone la prossima patch dai tag `receiver-vX.Y.Z` locali e remoti. Premi Invio per accettarla o inserisci una versione diversa, poi conferma con `SI`: lo script crea e invia il tag dal commit corrente.
Prima, esegui commit e push delle modifiche e verifica che il workflow manuale sia riuscito.

In alternativa:

```
git tag receiver-v1.0.0
git push origin receiver-v1.0.0
```

Il tag deve avere la forma `receiver-vX.Y.Z`. Il workflow esegue i test, costruisce i tre pacchetti e crea la release `vX.Y.Z` con gli zip e i file `.sha256` nel repository pubblico `luigiscialpi/ChatStat-Receiver` (variabile `RELEASE_REPO` del workflow). Serve il secret `RECEIVER_RELEASE_TOKEN`: un token fine-grained con permesso Contents (lettura e scrittura) limitato a quel solo repository. Ha una scadenza (massimo 1 anno): rinnovalo prima, altrimenti la pubblicazione fallisce. Link stabile per l'app: `https://github.com/luigiscialpi/ChatStat-Receiver/releases/latest`.

## Cose da sapere

- Smoke test locale del 2026-12-09: app-image macOS con runtime incluso avviato senza Java di sistema (`PATH` limitato ad ADB); porta e `adb reverse` verificati. Non sostituisce la prova dell'artefatto release pubblicato.
- Le app macOS hanno solo una firma ad-hoc, senza notarizzazione. La pagina della release spiega "Apri comunque" e l'alternativa `xattr` per file attendibili; l'app Android mostra un avviso generico e rimanda alla pagina. Windows non e' firmato e mostra SmartScreen.
- 2026-12-09: smoke test locale dell'app-image macOS con runtime incluso, `PATH` senza Java di sistema e `adb reverse` attivo. L'artefatto pubblicato non e' ancora stato verificato su un Mac senza Java.
- Windows non e' verificato su un PC reale: va presentato come beta.
- Le etichette dei runner macOS (`macos-15`, `macos-15-intel`) cambiano nel tempo. Se un lavoro fallisce subito per etichetta sconosciuta, aggiorna la matrice.
- Se cambia il protocollo, alza `PROTOCOL_VERSION` nel ricevitore e nell'app: vecchio ricevitore e app nuova si rifiutano con un messaggio chiaro.
- `adb` non e' incluso: se non viene trovato, la finestra mostra istruzioni specifiche per Windows/macOS e il link ufficiale.
