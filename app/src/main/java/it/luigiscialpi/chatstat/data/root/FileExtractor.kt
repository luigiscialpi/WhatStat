package it.luigiscialpi.chatstat.data.root

import android.content.Context
import android.net.Uri
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.io.SuFile
import com.topjohnwu.superuser.io.SuFileInputStream
import dagger.hilt.android.qualifiers.ApplicationContext
import it.luigiscialpi.chatstat.util.DebugLogManager
import it.luigiscialpi.chatstat.util.PerfLog
import it.luigiscialpi.chatstat.util.SecurityUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Estrae i file protetti di WhatsApp nella directory privata dell'app.
 * Richiede accesso root per copiare file da /data/data/com.whatsapp/.
 */
@Singleton
class FileExtractor
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val rootManager: RootManager,
    ) {
        private val workDir: File = context.filesDir

        companion object {
            // Percorsi dei file WhatsApp sul dispositivo rootato
            const val KEY_PATH = "/data/data/com.whatsapp/files/key"
            const val KEY_PATH_ALT = "/data/user/0/com.whatsapp/files/key"
            const val CRYPT14_PATH = "/sdcard/WhatsApp/Databases/msgstore.db.crypt14"
            const val CRYPT15_PATH = "/sdcard/WhatsApp/Databases/msgstore.db.crypt15"
            const val WA_DB_PATH = "/data/data/com.whatsapp/databases/wa.db"
            const val WA_DB_PATH_ALT = "/data/data/com.whatsapp/databases/contacts.db"

            // Percorsi alternativi (Android 11+ con scoped storage)
            const val CRYPT14_PATH_ALT = "/sdcard/Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db.crypt14"
            const val CRYPT15_PATH_ALT = "/sdcard/Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db.crypt15"

            // Nomi dei file nella directory privata
            const val KEY_DEST = "whatsapp.key"
            const val CRYPT14_DEST = "msgstore.db.crypt14"
            const val WA_DB_DEST = "wa.db"

            // Per import manuale (db già decifrato)
            const val DB_DECRYPTED_DEST = "msgstore.db"

            // Percorsi avatar WhatsApp
            const val AVATAR_DIR_PATH = "/data/data/com.whatsapp/files/Avatars"
            const val AVATAR_DIR_PATH_ALT = "/data/user/0/com.whatsapp/files/Avatars"
            const val AVATAR_DIR_DEST = "avatars"
        }

        /**
         * Estrae tutti i file necessari nella directory privata dell'app.
         * Usa su <userId> per accedere ai work profile.
         */
        suspend fun extractAll(): Result<ExtractedFiles> =
            withContext(Dispatchers.IO) {
                runCatching {
                    val keyInfo = findKeyFile()
                    val keyDest = File(workDir, KEY_DEST)
                    copyWithUserId(keyInfo.first, keyInfo.second, keyDest)

                    val crypt14Dest = File(workDir, CRYPT14_DEST)
                    copyWithSuFile(findCryptFile(), crypt14Dest)

                    val waDbInfo = findWaDbFile()
                    val waDbDest = File(workDir, WA_DB_DEST)
                    copyWithUserId(waDbInfo.first, waDbInfo.second, waDbDest)

                    // Estrai avatar directory
                    extractAvatarDir()

                    ExtractedFiles(
                        keyFile = keyDest,
                        crypt14File = crypt14Dest,
                        waDbFile = waDbDest,
                    )
                }
            }

        /**
         * Estrae la directory degli avatar nella directory privata dell'app.
         * Itera su tutti gli userId in /data/user (stessa strategia di findWaDbFile).
         */
        private suspend fun extractAvatarDir(): File? =
            withContext(Dispatchers.IO) {
                val avatarDestDir = File(workDir, AVATAR_DIR_DEST)
                if (avatarDestDir.exists() && (avatarDestDir.listFiles()?.isNotEmpty() == true)) {
                    PerfLog.log("extract.avatars skipped=true")
                    return@withContext avatarDestDir
                }

                val dataUser = SuFile("/data/user")
                dataUser.listFiles()?.forEach { userDir ->
                    val sourceDir = SuFile(userDir, "com.whatsapp/files/Avatars")
                    android.util.Log.d("ChatStat", "Controllo avatar: ${sourceDir.absolutePath} exists=${sourceDir.exists()}")
                    if (sourceDir.exists() && sourceDir.isDirectory) {
                        avatarDestDir.mkdirs()
                        val perfStart = PerfLog.now()
                        val files = sourceDir.listFiles()
                        val count = copyAvatarsBulk(sourceDir, avatarDestDir) ?: copyAvatarsPerFile(files, avatarDestDir)
                        PerfLog.log("extract.avatars count=$count listed=${files?.size ?: 0} ms=${PerfLog.since(perfStart)}")
                        android.util.Log.d("ChatStat", "Avatars extracted: $count file(s) → ${avatarDestDir.absolutePath}")
                        // Copia anche me.jpg (foto profilo dell'utente corrente)
                        val meFile = SuFile(userDir, "com.whatsapp/files/me.jpg")
                        if (meFile.exists() && meFile.isFile) {
                            val meDest = File(avatarDestDir, "me.jpg")
                            try {
                                SuFileInputStream.open(meFile).use { input ->
                                    FileOutputStream(meDest).use { output ->
                                        input.copyTo(output)
                                    }
                                }
                                android.util.Log.d("ChatStat", "me.jpg extracted")
                            } catch (e: Exception) {
                                android.util.Log.w("ChatStat", "me.jpg copy failed: ${e.message}")
                            }
                        }
                        return@withContext avatarDestDir
                    }
                }
                android.util.Log.w("ChatStat", "Avatars directory non trovata in nessun profilo utente")
                null
            }

        /**
         * Copia tutti gli avatar con un solo comando root (un cp invece di un'apertura per file,
         * ~41 ms l'una), poi li rinomina da .j a .jpg. I file .j sono JPEG con estensione troncata.
         * Ritorna il numero di file rinominati, o null se il comando root fallisce (si usa il fallback per file).
         */
        private fun copyAvatarsBulk(
            sourceDir: File,
            destDir: File,
        ): Int? {
            val src = shellQuote(sourceDir.absolutePath)
            val dst = shellQuote(destDir.absolutePath)
            // chown con uid:gid della cartella di destinazione: i file copiati da root devono appartenere all'app
            val copied =
                Shell.cmd(
                    "cp $src/*.j $dst/ && chown \"\$(stat -c %u:%g $dst)\" $dst/*.j && chmod 644 $dst/*.j",
                ).exec().isSuccess
            val copiedFiles = destDir.listFiles()?.filter { it.isFile && it.name.endsWith(".j") }.orEmpty()
            if (!copied) {
                copiedFiles.forEach { it.delete() }
                return null
            }
            return copiedFiles.count { it.renameTo(File(destDir, it.name.removeSuffix(".j") + ".jpg")) }
        }

        private fun copyAvatarsPerFile(
            files: Array<out File>?,
            destDir: File,
        ): Int {
            var count = 0
            files?.forEach { file ->
                if (file.isFile && file.name.endsWith(".j")) {
                    val destFile = File(destDir, file.name.removeSuffix(".j") + ".jpg")
                    try {
                        SuFileInputStream.open(file).use { input ->
                            FileOutputStream(destFile).use { output ->
                                input.copyTo(output)
                            }
                        }
                        count++
                    } catch (e: Exception) {
                        android.util.Log.w("ChatStat", "copyTo failed for ${file.name}: ${e.message}")
                    }
                }
            }
            return count
        }

        private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

        /**
         * Ritorna la directory degli avatar.
         */
        fun getAvatarDir(): File = File(workDir, AVATAR_DIR_DEST)

        /**
         * Trova l'userId di WhatsApp e il percorso del file key.
         * @return Pair(userId, path)
         */
        private fun findKeyFile(): Pair<Int, String> {
            // Diagnostica
            android.util.Log.d("FileExtractor", "=== DIAGNOSTICA ===")
            val lsData = Shell.cmd("ls /data/data/").exec()
            android.util.Log.d("FileExtractor", "/data/data: ${lsData.out.take(5)}")

            val pmUsers = Shell.cmd("pm list users").exec()
            android.util.Log.d("FileExtractor", "pm list users: success=${pmUsers.isSuccess}, out=${pmUsers.out}, err=${pmUsers.err}")

            val userIds = mutableListOf<Int>()
            for (line in pmUsers.out) {
                val match = Regex("""\{(\d+):""").find(line)
                if (match != null) {
                    match.groupValues.getOrNull(1)?.toIntOrNull()?.let { if (it != 0) userIds.add(it) }
                }
            }

            android.util.Log.d("FileExtractor", "User IDs trovati: $userIds")

            // Prova direttamente user 999 (XSpace)
            android.util.Log.d("FileExtractor", "Provo user 999...")
            val test999 = Shell.cmd("su 999 -c \"ls /data/user/999/com.whatsapp/files/key\"").exec()
            android.util.Log.d("FileExtractor", "su 999 key: ${test999.out}, err: ${test999.err}")

            if (test999.isSuccess && test999.out.any { it.contains("key") }) {
                return Pair(999, "/data/user/999/com.whatsapp/files/key")
            }

            // Prova ogni userId
            for (userId in userIds) {
                val path = "/data/user/$userId/com.whatsapp/files/key"
                val check = Shell.cmd("su $userId -c \"ls '$path' 2>/dev/null\"").exec()
                android.util.Log.d("FileExtractor", "su $userId -c: ${check.out}")
                if (check.isSuccess && check.out.any { it.contains("key") }) {
                    return Pair(userId, path)
                }
            }

            // Prova user 0
            val keyPath = "/data/user/0/com.whatsapp/files/key"
            if (SuFile(keyPath).exists()) {
                return Pair(0, keyPath)
            }

            throw IOException("File key non trovato in nessun profilo utente. Prova il metodo manuale.")
        }

        /**
         * Trova l'userId di WhatsApp e il percorso del database contatti.
         */
        private fun findWaDbFile(): Pair<Int, String> {
            // Prova SuFile direttamente come ha funzionato per key
            val dataUser = SuFile("/data/user")
            dataUser.listFiles()?.forEach { userDir ->
                val dbDir = SuFile(userDir, "com.whatsapp/databases")
                android.util.Log.d("ChatStat", "Controllo: ${dbDir.absolutePath} exists=${dbDir.exists()}")
                if (dbDir.exists()) {
                    val files = dbDir.listFiles()
                    android.util.Log.d("ChatStat", "Files in databases: ${files?.map { it.name }}")

                    // Prova tutti i file .db che trova
                    files?.forEach { f ->
                        android.util.Log.d("ChatStat", "  → ${f.name} (${f.length()} bytes)")
                    }

                    val waDb = SuFile(dbDir, "wa.db")
                    if (waDb.exists()) return Pair(0, waDb.absolutePath)

                    val contacts = SuFile(dbDir, "contacts.db")
                    if (contacts.exists()) return Pair(0, contacts.absolutePath)
                }
            }

            throw IOException("wa.db non trovato. Controlla logcat tag ChatStat.")
        }

        /**
         * Copia file usando su <userId>.
         */
        private fun copyWithUserId(
            userId: Int,
            sourcePath: String,
            dest: File,
        ) {
            dest.parentFile?.mkdirs()
            try {
                if (userId == 0) {
                    copyWithSuFile(sourcePath, dest)
                    return
                }
                // Usa su <userId> per impersonare l'utente
                val result = Shell.cmd("su $userId -c \"cat '$sourcePath'\" > '${dest.absolutePath}'").exec()
                if (!result.isSuccess || dest.length() == 0L) {
                    throw IOException("Copia fallita per user $userId: ${result.err}")
                }
                dest.setReadable(true, false)
                dest.setWritable(true, false)
            } catch (e: Exception) {
                throw IOException("Impossibile copiare $sourcePath: ${e.message}")
            }
        }

        /**
         * Copia file usando SuFile (accesso standard).
         */
        private fun copyWithSuFile(
            sourcePath: String,
            dest: File,
        ) {
            dest.parentFile?.mkdirs()
            try {
                val perfStart = PerfLog.now()
                SuFileInputStream.open(SuFile(sourcePath)).use { input ->
                    FileOutputStream(dest).use { output ->
                        input.copyTo(output)
                    }
                }
                PerfLog.log("extract.copy file=${dest.name} bytes=${dest.length()} ms=${PerfLog.since(perfStart)}")
                dest.setReadable(true, false)
                dest.setWritable(true, false)
            } catch (e: Exception) {
                throw IOException("Impossibile copiare $sourcePath: ${e.message}")
            }
        }

        /**
         * Cerca il file crypt14.
         */
        private fun findCryptFile(): String {
            val paths =
                listOf(
                    "/sdcard/WhatsApp/Databases/msgstore.db.crypt14",
                    "/sdcard/Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db.crypt14",
                    "/storage/emulated/0/WhatsApp/Databases/msgstore.db.crypt14",
                )
            var mostRecentPath: String? = null
            var maxLastModified = -1L

            for (path in paths) {
                val f = SuFile(path)
                if (f.exists()) {
                    val lastMod = f.lastModified()
                    if (lastMod > maxLastModified) {
                        maxLastModified = lastMod
                        mostRecentPath = path
                    }
                }
            }

            if (mostRecentPath != null) {
                return mostRecentPath
            }

            throw IOException("Database cifrato non trovato.")
        }

        /**
         * Calcola la signature (lunghezza + timestamp) del file crypt14 sorgente sul dispositivo.
         * Usa SuFile per accedere ai percorsi che richiedono root.
         * @return signature hex string, oppure null se il file non è trovato/leggibile
         */
        fun calculateSourceCrypt14Hash(): String? {
            return try {
                val path = findCryptFile()
                val f = SuFile(path)
                "${f.length()}_${f.lastModified()}"
            } catch (e: Exception) {
                android.util.Log.w("ChatStat", "Failed to hash source crypt14: ${e.message}")
                null
            }
        }

        /**
         * Verifica la versione del formato di cifratura leggendo l'header del file.
         */
        suspend fun detectCryptVersion(file: File): Int =
            withContext(Dispatchers.IO) {
                if (!file.exists() || file.length() < 15) return@withContext -1
                file.inputStream().use { stream ->
                    val header = ByteArray(15)
                    stream.read(header)
                    return@withContext when {
                        header.contains(14.toByte()) -> 14
                        header.contains(15.toByte()) -> 15
                        else -> -1
                    }
                }
            }

        /**
         * Copia il database live di WhatsApp direttamente dalla directory protetta.
         * Evita la decifratura del crypt14 e include il WAL (messaggi recenti).
         * Ordine di copia: WAL prima del DB principale, per coerenza transazionale.
         * @return Result<LiveExtractedFiles> con i percorsi nella filesDir dell'app
         */
        suspend fun extractLiveDb(): Result<LiveExtractedFiles> =
            withContext(Dispatchers.IO) {
                runCatching {
                    val perfStart = PerfLog.now()
                    // Cerca la directory databases iterando su /data/user/* (stesso pattern di findWaDbFile)
                    val dataUser = SuFile("/data/user")
                    var sourceDatabasesDir: SuFile? = null

                    dataUser.listFiles()?.forEach { userDir ->
                        val dbDir = SuFile(userDir, "com.whatsapp/databases")
                        val msgstoreCandidate = SuFile(dbDir, "msgstore.db")
                        if (msgstoreCandidate.exists() && sourceDatabasesDir == null) {
                            sourceDatabasesDir = dbDir
                        }
                    }

                    val dbDir =
                        sourceDatabasesDir
                            ?: throw IOException("Directory databases di WhatsApp non trovata.")
                    PerfLog.log("extract.discover ms=${PerfLog.since(perfStart)}")

                    // 1. Copia WAL e SHM PRIMA del file principale (ordine critico per coerenza)
                    val walSource = SuFile(dbDir, "msgstore.db-wal")
                    val shmSource = SuFile(dbDir, "msgstore.db-shm")
                    val walDest = File(workDir, "msgstore.db-wal")
                    val shmDest = File(workDir, "msgstore.db-shm")

                    if (walSource.exists()) {
                        try {
                            copyWithSuFile(walSource.absolutePath, walDest)
                        } catch (e: Exception) {
                            // WAL opzionale: se manca (checkpoint recente), il DB e' gia' completo
                            android.util.Log.w("ChatStat", "msgstore.db-wal non copiato: ${e.message}")
                        }
                    }
                    if (shmSource.exists()) {
                        try {
                            copyWithSuFile(shmSource.absolutePath, shmDest)
                        } catch (e: Exception) {
                            android.util.Log.w("ChatStat", "msgstore.db-shm non copiato: ${e.message}")
                        }
                    }

                    // 2. Copia il file principale msgstore.db
                    val msgstoreSource = SuFile(dbDir, "msgstore.db")
                    val msgstoreDest = File(workDir, "msgstore.db")
                    copyWithSuFile(msgstoreSource.absolutePath, msgstoreDest)

                    // 3. Copia wa.db con il relativo WAL e SHM (opzionali)
                    val waDbSource = SuFile(dbDir, "wa.db")
                    val waDbDest = File(workDir, WA_DB_DEST)
                    if (waDbSource.exists()) {
                        val waWalSource = SuFile(dbDir, "wa.db-wal")
                        val waShmSource = SuFile(dbDir, "wa.db-shm")
                        if (waWalSource.exists()) {
                            try {
                                copyWithSuFile(waWalSource.absolutePath, File(workDir, "wa.db-wal"))
                            } catch (e: Exception) {
                                android.util.Log.w("ChatStat", "wa.db-wal non copiato: ${e.message}")
                            }
                        }
                        if (waShmSource.exists()) {
                            try {
                                copyWithSuFile(waShmSource.absolutePath, File(workDir, "wa.db-shm"))
                            } catch (e: Exception) {
                                android.util.Log.w("ChatStat", "wa.db-shm non copiato: ${e.message}")
                            }
                        }
                        copyWithSuFile(waDbSource.absolutePath, waDbDest)
                    }

                    // 4. Estrai avatar (riuso del metodo esistente)
                    val perfAvatars = PerfLog.now()
                    extractAvatarDir()
                    PerfLog.log("extract.avatars_total ms=${PerfLog.since(perfAvatars)}")
                    PerfLog.log("extract.live_total ms=${PerfLog.since(perfStart)}")

                    LiveExtractedFiles(
                        msgstoreDb = msgstoreDest,
                        waDbFile = waDbDest,
                    )
                }
            }

        /**
         * Calcola la signature del database sorgente di WhatsApp per rilevare aggiornamenti.
         * Usa SOLO size + lastModified del file principale msgstore.db, ignorando il WAL.
         *
         * Razionale: il WAL cresce ad ogni singolo messaggio in arrivo, il che causerebbe
         * notifiche di "nuovo DB disponibile" continue. Il file principale msgstore.db
         * cambia solo quando WhatsApp esegue un checkpoint (tipicamente durante il
         * backup giornaliero automatico). Questo allinea la notifica ai "veri" backup.
         *
         * Nota: l'estrazione (extractLiveDb) copia comunque il WAL per avere dati completi.
         * La separazione e' intenzionale: "quando segnalare" vs "cosa estrarre".
         *
         * Tenta prima il DB live (root), poi ricade sul crypt14 come fallback.
         * @return stringa con la dimensione del DB, oppure null se nessuna sorgente e' accessibile
         */
        fun calculateSourceDbSignature(): String? {
            return try {
                val dataUser = SuFile("/data/user")
                dataUser.listFiles()?.forEach { userDir ->
                    val dbDir = SuFile(userDir, "com.whatsapp/databases")
                    val msgstoreDb = SuFile(dbDir, "msgstore.db")
                    if (msgstoreDb.exists()) {
                        return "${msgstoreDb.length()}"
                    }
                }
                // Fallback: usa la signature del crypt14 nella sdcard
                val cryptPath = findCryptFile()
                val f = SuFile(cryptPath)
                "${f.length()}_${f.lastModified()}"
            } catch (e: Exception) {
                DebugLogManager.log("calculateSourceDbSignature failed: ${e.message}")
                null
            }
        }

        /**
         * Elimina tutti i file estratti dalla directory privata.
         * Include WAL e SHM copiati dal flusso Live DB.
         */
        suspend fun cleanup() =
            withContext(Dispatchers.IO) {
                listOf(
                    KEY_DEST,
                    CRYPT14_DEST,
                    WA_DB_DEST,
                    "msgstore.db",
                    "msgstore.db-wal",
                    "msgstore.db-shm",
                    "wa.db-wal",
                    "wa.db-shm",
                ).forEach { name ->
                    SecurityUtils.secureDelete(File(workDir, name))
                }
            }

        suspend fun copyFromUri(
            uri: Uri,
            destFileName: String,
        ) = withContext(Dispatchers.IO) {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val destFile = File(workDir, destFileName)
                FileOutputStream(destFile).use { output ->
                    input.copyTo(output)
                }
            } ?: throw IOException("Impossibile aprire l'URI: $uri")
        }

        /**
         * Estrae selettivamente il contenuto dello ZIP esportato (solo testo, video e audio)
         * e copia l'intero ZIP sorgente per la lettura on-the-fly delle immagini.
         */
        suspend fun extractFullChatFolder(zipUri: Uri): Result<File> =
            withContext(Dispatchers.IO) {
                runCatching {
                    val mediaRoot = File(context.filesDir, "lite_media")
                    if (!mediaRoot.exists()) mediaRoot.mkdirs()

                    val destFolder = File(mediaRoot, "lite_chat_${System.currentTimeMillis()}")
                    destFolder.mkdirs()

                    // 1. Copia lo ZIP intero come sorgente per immagini/docs
                    val sourceZip = File(destFolder, "source.zip")
                    context.contentResolver.openInputStream(zipUri)?.use { input ->
                        FileOutputStream(sourceZip).use { output ->
                            input.copyTo(output)
                        }
                    } ?: throw IOException("Impossibile aprire l'URI: $zipUri")

                    // 2. Estrazione selettiva (solo video, audio, txt)
                    val mediaExtensions =
                        setOf(
                            "mp4",
                            "3gp",
                            "mov",
                            "m4v",
                            "opus",
                            "aac",
                            "mp3",
                            "m4a",
                            "wav",
                        )

                    // 2. Estrazione selettiva con ZipFile (random access: salta entry non richieste)
                    java.util.zip.ZipFile(sourceZip).use { zip ->
                        for (entry in zip.entries()) {
                            if (entry.isDirectory) continue
                            val ext = entry.name.substringAfterLast(".", "").lowercase()
                            val isTxt = ext == "txt"
                            val isMediaToExtract = ext in mediaExtensions

                            if (isTxt || isMediaToExtract) {
                                val outFile = File(destFolder, entry.name)
                                outFile.parentFile?.mkdirs()
                                zip.getInputStream(entry).use { entryStream ->
                                    FileOutputStream(outFile).use { fos ->
                                        entryStream.copyTo(fos)
                                    }
                                }
                            }
                        }
                    }

                    android.util.Log.d("ChatStat", "ZIP copiato ed estratto in: ${destFolder.absolutePath}")
                    destFolder
                }
            }

        /**
         * Rimuove le entry video/audio già estratte su disco da source.zip,
         * eliminando la duplicazione. Va chiamato DOPO la scansione media
         * (che legge le entry dallo ZIP per costruire la lista media items).
         */
        suspend fun slimSourceZip(folder: File) =
            withContext(Dispatchers.IO) {
                val sourceZip = File(folder, "source.zip")
                if (!sourceZip.exists()) return@withContext

                val mediaExtensions =
                    setOf("mp4", "3gp", "mov", "m4v", "opus", "aac", "mp3", "m4a", "wav")

                // Raccogli i nomi delle entry video/audio presenti nello ZIP
                val entriesToRemove = mutableSetOf<String>()
                java.util.zip.ZipFile(sourceZip).use { zip ->
                    for (entry in zip.entries()) {
                        if (entry.isDirectory) continue
                        val ext = entry.name.substringAfterLast(".", "").lowercase()
                        if (ext in mediaExtensions) {
                            entriesToRemove.add(entry.name)
                        }
                    }
                }

                if (entriesToRemove.isEmpty()) return@withContext

                val tempZip = File(folder, "source_slim.zip")
                try {
                    java.util.zip.ZipFile(sourceZip).use { zipIn ->
                        java.util.zip.ZipOutputStream(FileOutputStream(tempZip)).use { zipOut ->
                            for (entry in zipIn.entries()) {
                                if (entry.name in entriesToRemove) continue
                                zipOut.putNextEntry(java.util.zip.ZipEntry(entry.name))
                                zipIn.getInputStream(entry).use { it.copyTo(zipOut) }
                                zipOut.closeEntry()
                            }
                        }
                    }
                    sourceZip.delete()
                    tempZip.renameTo(sourceZip)
                    android.util.Log.d("ChatStat", "source.zip snellito: rimosse ${entriesToRemove.size} entry video/audio")
                } catch (e: Exception) {
                    tempZip.delete()
                    android.util.Log.e("ChatStat", "Slim ZIP fallito, mantenuto originale: ${e.message}", e)
                }
            }
    }

data class ExtractedFiles(
    val keyFile: File,
    val crypt14File: File,
    val waDbFile: File,
)

/**
 * File estratti tramite copia diretta del DB live (flusso Live-first).
 * Non richiedono decifratura: sono gia' in chiaro e includono il WAL.
 */
data class LiveExtractedFiles(
    val msgstoreDb: File,
    val waDbFile: File,
)

class CryptVersionException(message: String) : Exception(message)
