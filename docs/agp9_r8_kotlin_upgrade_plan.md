# Piano tecnico: upgrade AGP 9 + R8 + Kotlin

Data: 2026-12-11
Stato: DRAFT - piano tecnico di migrazione, da eseguire su branch dedicato

## Indice

- [1. Contesto e obiettivo](#1-contesto-e-obiettivo)
- [2. Stato attuale della toolchain](#2-stato-attuale-della-toolchain)
- [3. Matrice di compatibilita e versioni target](#3-matrice-di-compatibilita-e-versioni-target)
- [4. Rischi per gli utenti e impatti operativi](#4-rischi-per-gli-utenti-e-impatti-operativi)
- [5. Piano operativo passo per passo](#5-piano-operativo-passo-per-passo)
- [6. Verifica su build Release prima del rollout](#6-verifica-su-build-release-prima-del-rollout)
- [7. Strategia di rilascio e rollback](#7-strategia-di-rilascio-e-rollback)
- [8. File coinvolti](#8-file-coinvolti)

---

## 1. Contesto e obiettivo

Lo scopo di questo documento e definire la migrazione controllata del build system da Android Gradle Plugin (AGP) `8.9.1` ad AGP `9.0`+ (con relativo allineamento di Gradle, Kotlin, KSP, Hilt, ktlint e regole R8), riducendo al minimo il rischio di regressioni in produzione.

L'upgrade risponde a due esigenze emerse dall'analisi della release `45` (`2.0.1`) su Google Play Console:

- **Avviso memoria e prestazioni R8**: Play Console richiede l'upgrade di AGP alla versione `9.0` o successiva per abilitare le ottimizzazioni R8 di ultima generazione.
- **Sblocco aggiornamento Google Mobile Ads (`play-services-ads`)**: le versioni `24.9.0` e `25.x` di `com.google.android.gms:play-services-ads` sono compilate con metadata Kotlin `2.2.0`/`2.3.0`, risultando incompatibili con l'attuale Kotlin `2.0.21`. Passare ad AGP `9.0`+ (con Kotlin `2.2+`/`2.3+`) sblocca anche l'eventuale aggiornamento dell'SDK ads.

Nota: questa migrazione tocca in modo strutturale toolchain di compilazione, annotation processing (Hilt/Room via KSP) e shrinking bytecode (R8). Non va eseguita insieme a modifiche funzionali alle feature dell'app.

---

## 2. Stato attuale della toolchain

La configurazione corrente del repository, rilevata dai file di build, e riassunta nella tabella seguente.

| Componente | Valore attuale | File di riferimento |
|---|---|---|
| Gradle Wrapper | `8.11.1` (`gradle-8.11.1-bin.zip`) | `gradle/wrapper/gradle-wrapper.properties` |
| AGP (`com.android.application`) | `8.9.1` | `build.gradle.kts` |
| Kotlin (`android`, `jvm`, `compose`, `serialization`) | `2.0.21` | `build.gradle.kts` |
| KSP (`com.google.devtools.ksp`) | `2.0.21-1.0.28` | `build.gradle.kts` |
| Hilt (`com.google.dagger.hilt.android`) | `2.53.1` | `build.gradle.kts`, `app/build.gradle.kts` |
| ktlint Gradle (`org.jlleitschuh.gradle.ktlint`) | `12.1.0` | `build.gradle.kts` |
| Google Services (`com.google.gms.google-services`) | `4.4.4` | `build.gradle.kts` |
| Firebase Crashlytics (`com.google.firebase.crashlytics`) | `3.0.7` | `build.gradle.kts` |
| SDK Android (`compileSdk` / `minSdk` / `targetSdk`) | `36` / `26` / `36` | `app/build.gradle.kts` |
| Java / JVM target | `17` (`kotlinOptions.jvmTarget = "17"`) | `app/build.gradle.kts`, `pc-receiver/build.gradle.kts` |
| R8 Release | `isMinifyEnabled = true`, `isShrinkResources = true`, `proguard-android-optimize.txt` | `app/build.gradle.kts` |
| Modulo secondario | `:pc-receiver` (`org.jetbrains.kotlin.jvm`, `jvmToolchain(17)`) | `settings.gradle.kts`, `pc-receiver/build.gradle.kts` |

Le regole R8 in `app/proguard-rules.pro` applicano gia offuscamento aggressivo (`-repackageclasses ''`, `-allowaccessmodification`, `-overloadaggressively`, `-optimizationpasses 5`).

---

## 3. Matrice di compatibilita e versioni target

AGP `9.0` introduce cambiamenti architetturali non retrocompatibili: rimozione delle vecchie estensioni AGP (`BaseExtension`), integrazione nativa del supporto Kotlin dentro `com.android.application` (built-in Kotlin) e modalita strict sulle regole R8 (`android.r8.strictFullModeForKeepRules`). Per questo motivo i plugin non possono essere aggiornati separatamente.

La tabella seguente indica i requisiti minimi da verificare al momento dell'esecuzione su Maven Central / Google Maven.

| Componente | Versione minima richiesta | Note di migrazione |
|---|---|---|
| JDK locale / CI | `17`+ | Gia allineato a `VERSION_17` |
| Gradle Wrapper | `9.1.0`+ | Richiesto da AGP `9.0` |
| AGP (`com.android.application`) | `9.0.1`+ (o ultima `9.0.x` / `9.1.x` stabile) | Built-in Kotlin attivo di default |
| Plugin `org.jetbrains.kotlin.android` | Rimosso | Confligge con built-in Kotlin di AGP `9.0` |
| Plugin Kotlin (`jvm`, `plugin.compose`, `plugin.serialization`) | `2.2.10`+ (consigliato `2.3.x` allineato a KSP) | `jvm` serve a `:pc-receiver`; `compose` e `serialization` ad `:app` |
| KSP (`com.google.devtools.ksp`) | `2.3.1`+ (es. `2.3.4` / `2.3.6`) | Obbligatorio per Room `2.8.4` e Hilt `2.59+` |
| Hilt (`com.google.dagger.hilt.android`) | `2.59`+ (es. `2.59.2`+) | Hilt <= `2.58` fallisce su AGP `9.0` per rimozione `BaseExtension` |
| `org.jlleitschuh.gradle.ktlint` | `14.1.0`+ (consigliato `14.2.0`+) | Supporta Gradle `9` e built-in Kotlin di AGP `9` |
| `com.google.gms.google-services` | `4.4.4`+ (o `4.5.0`+) | Verificare compatibilita task su Gradle `9` |
| `com.google.firebase.crashlytics` | `3.0.7`+ | Gia alla `3.0.7`; verificare upload mapping su release |
| `com.google.android.gms:play-services-ads` | Opzionale: `25.x` (in commit separato) | Da valutare solo dopo stabilizzazione AGP `9` |

Nota: in `app/build.gradle.kts`, il blocco `android { kotlinOptions { jvmTarget = "17" } }` deve essere migrato al DSL top-level `kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }` con import esplicito `import org.jetbrains.kotlin.gradle.dsl.JvmTarget` in cima al file (per rispettare la regola di progetto sugli import).

---

## 4. Rischi per gli utenti e impatti operativi

Un upgrade di AGP + R8 + Kotlin non cambia direttamente le feature visibili, ma modifica il bytecode finale distribuito agli utenti. I rischi principali riguardano quasi esclusivamente la **build Release** (dove gira R8), mentre i build Debug possono funzionare normalmente mascherando il problema.

### 4.1 Crash in Release da R8 strict (`strictFullModeForKeepRules`)

In AGP `9.0` la proprieta `android.r8.strictFullModeForKeepRules` e attiva di default (`true`). Una regola `-keep class X` non preserva piu implicitamente il costruttore vuoto `<init>()`, e R8 elimina o rinomina in modo piu aggressivo membri non referenziati staticamente.

Nel perimetro reale del progetto, i punti sensibili sono cinque:

1. **Accesso Root (`libsu`)**: `it.luigiscialpi.chatstat.data.root.RootFileSystemRootService` viene istanziato via reflection nel processo root. `app/proguard-rules.pro` ha gia `-keep class ...RootFileSystemRootService { public <init>(); }` e `-keep class com.topjohnwu.superuser.** { *; }`, ma va verificato che nessun metodo interno o ereditato da `RootService` venga strippato in Release. Un errore qui blocca l'estrazione Live DB per tutti gli utenti Root al primo avvio.
2. **Serializzazione cache, Remote Config e Export/Import archivio (`kotlinx.serialization`)**: `app/proguard-rules.pro` protegge esplicitamente solo `domain.model.**` e `data.db.model.**`, mentre esistono classi `@Serializable` anche in:
   - `it.luigiscialpi.chatstat.data.cache.CacheManager` (incluse `private data class`, cache persistita in DataStore `stats_cache_root` e `stats_cache_lite`);
   - `it.luigiscialpi.chatstat.update.UpdateGate` (`ForceUpdateConfigPayload`, `RemoteWarningConfigPayload`, letti da Firebase Remote Config);
   - `it.luigiscialpi.chatstat.data.archive.*` (`ArchivePreferences`, `ArchiveManifest`, `ArchiveJobStore`, `ArchiveMediaPlan`, `PcArchiveTransferClient`).
   Anche se `kotlinx-serialization` include regole R8 nel proprio artifact, l'interazione con `-repackageclasses ''` e `-allowaccessmodification` sotto R8 `9.0` puo rompere serializer o campi `Companion`. Impatto utente: cache inutilizzabile (ricalcolo lento a ogni apertura), `UpdateGate` silente, o fallimento export/import archivi verso PC Receiver / ZIP.
3. **Firebase Crashlytics e WorkManager (`HiltWorker`)**: `App.kt` usa `HiltWorkerFactory` e i worker `MonthlyReminderWorker` e `FeedbackPollingWorker` usano `@HiltWorker`. Se il plugin Crashlytics o Hilt/KSP non genera o mantiene correttamente i componenti, possono verificarsi crash silenziosi in background (niente promemoria mensile o polling risposte feedback) o mancata inizializzazione di Crashlytics in Release.
4. **AdMob e Vico Charts**: regole R8 piu aggressive su `com.google.android.gms.ads.**` o `com.patrykandpatrick.vico.**` possono causare errori di rendering su grafici o annunci (`BottomBannerAd`, `NativeAdCard`, interstitial/rewarded).
5. **Difficolta di diagnosi dei crash**: con `-repackageclasses ''` e R8 aggiornato, se cambia la generazione o l'upload del file `mapping.txt` verso Crashlytics/Play Console, gli stacktrace in produzione risultano illeggibili fino al fix.

### 4.2 Rischi di retrocompatibilita sui dati gia salvati sul telefono

Gli utenti che aggiornano da `versionCode 45` alla nuova release mantengono su dispositivo DataStore (`stats_cache_root`, `stats_cache_lite`, preferenze lingua/tema), `msgstore.db` / `wa.db` estratti e file temporanei di export/import.

- Se il formato o i nomi dei campi serializzati cambiassero per un problema R8 su `CacheManager`, la lettura fallirebbe. Verificare che in caso di errore di deserializzazione `CacheManager` scarti in sicurezza la cache corrotta rigenerandola senza mandare in crash l'app.
- Verificare con upgrade in-place (installando Release pre-upgrade e poi Release post-upgrade sullo stesso dispositivo senza disinstallare) che sessione Root, modalita Lite e stato `ArchiveJobStore` continuino a funzionare.

### 4.3 Rischi da cambio compilatore Kotlin (`2.0.21` -> `2.2+`/`2.3+`) e Compose

- Il salto di versione Kotlin + Compose compiler + KSP `2.3.x` su Room `2.8.4` puo introdurre differenze di inferenza nullability Java/Android, warning trasformati in errori, o variazioni nella ricomposizione Compose.
- **Impatto su `:pc-receiver`**: il modulo desktop usa `org.jetbrains.kotlin.jvm`. Aggiornando Kotlin in root `build.gradle.kts`, anche `:pc-receiver` cambia compilatore e versione `ktlint`: va verificato con `./gradlew :pc-receiver:test` e avvio JAR/app desktop.

### 4.4 Impatto positivo atteso per gli utenti

- Riduzione dell'uso di memoria e migliore ottimizzazione bytecode/risorse in Release grazie al nuovo R8.
- Possibilita di aggiornare in sicurezza `play-services-ads` alla linea `25.x` in una fase successiva.

---

## 5. Piano operativo passo per passo

Eseguire tutte le fasi su un branch dedicato (es. `chore/agp-9-upgrade`), senza mescolare altre modifiche funzionali.

### Fase 0 - Baseline prima di iniziare

1. Verificare stato git pulito prima di creare il branch.
2. Registrare la baseline attuale sulla release `45`:
   - Dimensione APK/AAB release attuale e numero di metodi DEX.
   - Esito di `./gradlew :app:testDebugUnitTest :pc-receiver:test`.
   - Esito di `./gradlew :app:compileDebugKotlin :app:compileReleaseKotlin`.
   - Risolvere o annotare gli errori `ktlintCheck` preesistenti (`MessageDao.kt:17:1`, `ChatSenderPassTest.kt:62`) per non confonderli con quelli introdotti dal nuovo `ktlint` `14.2.0+`.

### Fase 1 - Aggiornamento Gradle Wrapper

1. Aggiornare `distributionUrl` in `gradle/wrapper/gradle-wrapper.properties` a Gradle `9.1.x` (o versione minima richiesta dalla patch AGP `9.0.x` scelta).
2. Verificare che `./gradlew --version` giri su JDK 17+ senza errori di daemon.

### Fase 2 - Aggiornamento plugin in root `build.gradle.kts`

1. Aggiornare `com.android.application` da `8.9.1` a `9.0.1` (o ultima `9.0.x` stabile).
2. Rimuovere `id("org.jetbrains.kotlin.android") version "2.0.21" apply false`.
3. Aggiornare i plugin Kotlin rimanenti (`org.jetbrains.kotlin.jvm`, `org.jetbrains.kotlin.plugin.compose`, `org.jetbrains.kotlin.plugin.serialization`) alla versione Kotlin target (`2.2.10`+ / `2.3.x`).
4. Aggiornare `com.google.devtools.ksp` alla versione allineata a Kotlin e AGP `9.0` (`2.3.1`+).
5. Aggiornare `com.google.dagger.hilt.android` da `2.53.1` a `2.59.2`+ (e allineare la dipendenza runtime/compiler in `app/build.gradle.kts` alla stessa versione).
6. Aggiornare `org.jlleitschuh.gradle.ktlint` da `12.1.0` a `14.2.0`+.
7. Verificare ed eventualmente aggiornare `com.google.gms.google-services` (`4.4.4` -> ultima `4.4.x`/`4.5.x`) e `com.google.firebase.crashlytics` (`3.0.7` -> ultima `3.0.x`).

### Fase 3 - Aggiornamento `app/build.gradle.kts` e modulo `:pc-receiver`

1. In `app/build.gradle.kts`, rimuovere `id("org.jetbrains.kotlin.android")` dal blocco `plugins { ... }`.
2. Rimuovere `kotlinOptions { jvmTarget = "17" }` dal blocco `android { ... }`.
3. Aggiungere `import org.jetbrains.kotlin.gradle.dsl.JvmTarget` in testa a `app/build.gradle.kts` (in ordine lessicografico) e configurare il blocco top-level:
   ```kotlin
   kotlin {
       compilerOptions {
           jvmTarget.set(JvmTarget.JVM_17)
       }
   }
   ```
4. Verificare che le dipendenze Hilt in `app/build.gradle.kts` (`hilt-android` e `hilt-android-compiler`) corrispondano alla versione plugin `2.59.2`+.
5. Eseguire `./gradlew :app:compileDebugKotlin :app:compileReleaseKotlin :pc-receiver:test` e correggere eventuali errori di compilazione o DSL deprecati.

### Fase 4 - Verifica R8 e regole ProGuard (`app/proguard-rules.pro`)

1. Eseguire la build release completa con shrinking attivo (`./gradlew :app:assembleRelease :app:bundleRelease`).
2. Ispezionare eventuali warning R8 o classi/regole mancanti:
   - Controllare che non compaiano `Missing classes` su `RootFileSystemRootService`, `HiltWorker`, `kotlinx.serialization`, `UpdateGate`, `CacheManager` o `archive`.
   - Se emergono crash in Release dovuti a costruttori/membri rimossi da `strictFullModeForKeepRules`, correggere in modo mirato in `app/proguard-rules.pro` (aggiungendo `{ <init>(); }` o `{ *; }` solo sulle classi realmente usate via reflection).
   - Evitare di disattivare globalmente `android.r8.strictFullModeForKeepRules=false` in `gradle.properties`, salvo come diagnostica temporanea per isolare una singola regola mancante.
3. Confrontare dimensione AAB/APK, numero di classi/metodi DEX e leggibilita del `mapping.txt` rispetto alla baseline della Fase 0.

### Fase 5 - (Separata) Valutazione bump `play-services-ads`

Solo dopo aver completato e validato le Fasi 1-4 su Release:

1. Valutare in un commit separato l'upgrade di `com.google.android.gms:play-services-ads` da `24.8.0` a `25.x` (ora compatibile grazie a Kotlin `2.2+`/`2.3+`).
2. Testare separatamente consenso UMP, banner (`BottomBannerAd`), native (`NativeAdCard`), interstitial e rewarded (incluso controllo visivo che il pulsante di chiusura su Android 15/16 non finisca sotto le barre di sistema).

---

## 6. Verifica su build Release prima del rollout

I test in Debug non coprono R8. Prima di caricare su Play Console, eseguire obbligatoriamente i controlli seguenti su **variante Release** (`./bootstrap_project.sh --release` o AAB via `bundletool`) su almeno un device Android 15/16 e, se possibile, su un device Root:

1. **Test automatici**:
   - `./gradlew :app:testDebugUnitTest`
   - `./gradlew :pc-receiver:test`
   - `./gradlew :app:ktlintMainSourceSetCheck :app:ktlintKotlinScriptCheck` (e controllo regole sul nuovo `ktlint` `14.2.0`+)
   - `./gradlew :app:compileDebugKotlin :app:compileReleaseKotlin`
2. **Test di aggiornamento in-place (da `45` alla nuova build Release)**:
   - Installare prima la release `45` (stesso `applicationId = "com.whatstats"` e stessa keystore `release`), popolare cache/sessione, poi installare sopra la nuova build Release.
   - Verificare che sessione Root o Lite venga ripresa senza crash da deserializzazione DataStore (`CacheManager`).
3. **Smoke test funzionali in Release**:
   - **Root flow**: verifica root, estrazione Live DB, apertura `RootFileSystemRootService` (`libsu`), caricamento avatar e media.
   - **Lite flow**: import ZIP e condivisione da WhatsApp (`ACTION_SEND`).
   - **Dashboard, ChatList, ChatDetail, MediaGallery, Radar Parole**: apertura grafici Vico e caricamento immagini/video Coil.
   - **Archive Export / Import**: export locale e invio verso `:pc-receiver` (`kotlinx.serialization` su `ArchiveManifest` / `PcArchiveTransferClient`).
   - **Firebase & Remote Config**: verifica che `UpdateGate` decodifichi i payload JSON remoti e che Crashlytics riceva un test non-fatal/crash deoffuscato correttamente tramite `mapping.txt`.
   - **WorkManager**: verificare pianificazione `MonthlyReminderWorker` / `FeedbackPollingWorker` (`HiltWorkerFactory`).
   - **AdMob + UMP**: consenso UMP, `BottomBannerAd`, `NativeAdCard`, interstitial/rewarded.

---

## 7. Strategia di rilascio e rollback

Per proteggere gli utenti da eventuali edge case R8 non emersi nei test locali:

1. **Test interno / Closed Testing su Play Console**: caricare prima il nuovo AAB su traccia di test interno e verificare l'assenza dell'avviso R8 ("Plug-in Android per Gradle alla versione 9.0 o successiva") e l'esito del Pre-launch report.
2. **Staged rollout in produzione**:
   - Avviare il rollout al **5%** (o **10%**) degli utenti.
   - Monitorare per 24-48 ore **Firebase Crashlytics** (crash-free users e stacktrace deoffuscati) e **Android Vitals** (ANR, crash in background su WorkManager/Service).
   - Procedere a **20% -> 50% -> 100%** solo in assenza di nuovi crash R8/Hilt/serializzazione.
3. **Piano di rollback**:
   - Se emergono crash specifici di R8 in produzione durante lo staged rollout, interrompere subito il rollout su Play Console.
   - Come hotfix rapido di emergenza si puo isolare la regola mancante in `app/proguard-rules.pro` (o verificare temporaneamente con `android.r8.strictFullModeForKeepRules=false`), verificando in Release prima di rilasciare la patch `versionCode + 1`.
   - Se emergessero problemi bloccanti di toolchain non risolvibili rapidamente, il branch dedicato consente un revert pulito allo stato pre-migrazione.

---

## 8. File coinvolti

- `gradle/wrapper/gradle-wrapper.properties` (bump Gradle `8.11.1` -> `9.1.0`+)
- `build.gradle.kts` (bump AGP, Kotlin, KSP, Hilt, ktlint; rimozione `org.jetbrains.kotlin.android`)
- `app/build.gradle.kts` (rimozione `org.jetbrains.kotlin.android`, migrazione `kotlinOptions` -> `kotlin.compilerOptions`, allineamento versioni Hilt e opzionale `play-services-ads`)
- `app/proguard-rules.pro` (verifica/rafforzamento keep rules per `strictFullModeForKeepRules`)
- `gradle.properties` (eventuale diagnostica temporanea R8, da non lasciare sporca a regime)
- `pc-receiver/build.gradle.kts` (verifica compatibilita con nuova versione Kotlin JVM e `ktlint`)
