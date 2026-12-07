# Ricevitore PC: come pubblicare gli eseguibili

Il workflow `.github/workflows/receiver-release.yml` costruisce il ricevitore con un Java ridotto incluso, quindi l'utente non installa Java.

## Prova senza pubblicare

1. Su GitHub apri Actions, scegli "Build PC Receiver" e premi "Run workflow".
2. A fine lavoro scarica gli artifact `receiver-macos-arm64`, `receiver-macos-x64` e `receiver-windows-x64`.
3. Scompatta e apri l'app. Controlla che la finestra mostri lo stato del telefono.

## Pubblicare una release

```
git tag receiver-v1.0.0
git push origin receiver-v1.0.0
```

Il tag deve avere la forma `receiver-vX.Y.Z`. Il workflow esegue i test, costruisce i tre pacchetti e crea una release con gli zip e i file `.sha256`. Se i dati finiscono in un repository diverso da quello dell'app, copia il workflow in quel repository.

## Cose da sapere

- Gli eseguibili non sono firmati. macOS blocca la prima apertura: clic destro sull'app, poi Apri. Windows mostra SmartScreen: "Ulteriori informazioni", poi "Esegui comunque". L'app deve spiegare questi passaggi (lavori residui F4, R4e).
- Windows non e' verificato su un PC reale: va presentato come beta.
- Le etichette dei runner macOS (`macos-14`, `macos-15-intel`) cambiano nel tempo. Se un lavoro fallisce subito per etichetta sconosciuta, aggiorna la matrice.
- Se cambia il protocollo, alza `PROTOCOL_VERSION` nel ricevitore e nell'app: vecchio ricevitore e app nuova si rifiutano con un messaggio chiaro.
- `adb` non e' incluso: la finestra del ricevitore lo cerca e spiega dove scaricarlo.
