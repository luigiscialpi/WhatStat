package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import android.util.Log
import it.luigiscialpi.chatstat.data.lite.LiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class ArchiveMediaCleanupResult(
    val freedBytes: Long = 0L,
    val removedArchiveIds: List<UUID> = emptyList(),
) {
    companion object {
        val NONE = ArchiveMediaCleanupResult()
    }
}

/**
 * Elimina le cartelle `lite_media/lite_archive_<id>` che nessun messaggio Lite referenzia piu'.
 *
 * Regole conservative:
 * - solo archivi registrati in `lite_archive` con `core_imported_at` valorizzato; i volumi media
 *   importati prima del loro core (nessuna riga o `core_imported_at` nullo) non si toccano;
 * - cartelle senza riga (import precedenti alla F8) non si toccano;
 * - un archivio e' "referenziato" se un qualunque `file_path` di `message_media` o
 *   `addon_message_media` contiene il nome della sua cartella;
 * - l'archivio importato dal job in corso e' escluso;
 * - se il Lite non e' leggibile o manca una tabella media, non si cancella nulla;
 * - la cartella si elimina prima della riga: se l'eliminazione fallisce la riga resta e si riprova.
 */
internal class ArchiveMediaCleaner(
    private val liteDatabase: LiteDatabase,
) {
    suspend fun cleanup(excludeArchiveId: UUID? = null): ArchiveMediaCleanupResult =
        withContext(Dispatchers.IO) {
            val liteFile = File(liteDatabase.filesDir, LITE_MSGSTORE)
            if (!liteFile.isFile || liteFile.length() == 0L) return@withContext ArchiveMediaCleanupResult.NONE
            val database = liteDatabase.getOrCreate()
            val mediaTables = MEDIA_TABLES.filter { tableExists(database, it) }
            // Senza la tabella principale dei media non si puo' dimostrare che nulla e' referenziato.
            if (MESSAGE_MEDIA !in mediaTables || !tableExists(database, "lite_archive")) {
                return@withContext ArchiveMediaCleanupResult.NONE
            }

            val mediaRoot = File(liteDatabase.filesDir, "lite_media")
            val canonicalRoot = mediaRoot.canonicalFile
            var freedBytes = 0L
            val removed = mutableListOf<UUID>()
            importedArchiveIds(database).filter { it != excludeArchiveId }.forEach { archiveId ->
                val folderName = ArchivePaths.archiveFolderName(archiveId)
                if (isReferenced(database, mediaTables, folderName)) return@forEach

                val folder = File(mediaRoot, folderName)
                if (folder.exists() || Files.isSymbolicLink(folder.toPath())) {
                    val freed = deleteFolder(folder, canonicalRoot) ?: return@forEach
                    freedBytes += freed
                }
                database.execSQL(
                    "DELETE FROM lite_archive WHERE archive_id = ? AND core_imported_at IS NOT NULL",
                    arrayOf(archiveId.toString()),
                )
                removed += archiveId
            }
            ArchiveMediaCleanupResult(freedBytes, removed)
        }

    /**
     * Compatta o elimina gli archivi `lite_archive_<id>` toccati dalla cancellazione di una chat.
     *
     * Per ogni archivio toccato, mantiene solo i file fisici e le entry ZIP ancora referenziate da
     * `message_media` o `addon_message_media`. Gli ZIP rimasti vuoti e le cartelle senza file
     * vengono eliminati insieme alla riga `lite_archive`.
     */
    suspend fun cleanupTouchedArchives(touchedArchiveFolders: Set<String>): ArchiveMediaCleanupResult =
        withContext(Dispatchers.IO) {
            if (touchedArchiveFolders.isEmpty()) return@withContext ArchiveMediaCleanupResult.NONE
            val liteFile = File(liteDatabase.filesDir, LITE_MSGSTORE)
            if (!liteFile.isFile || liteFile.length() == 0L) return@withContext ArchiveMediaCleanupResult.NONE
            val database = liteDatabase.getOrCreate()
            val mediaTables = MEDIA_TABLES.filter { tableExists(database, it) }
            if (MESSAGE_MEDIA !in mediaTables) return@withContext ArchiveMediaCleanupResult.NONE

            val mediaRoot = File(liteDatabase.filesDir, "lite_media")
            val canonicalRoot = mediaRoot.canonicalFile
            var freedBytes = 0L
            val removed = mutableListOf<UUID>()

            touchedArchiveFolders.forEach { folderName ->
                val archiveId = parseArchiveId(folderName) ?: return@forEach
                val archiveFolder = File(mediaRoot, folderName)
                runCatching {
                    compactOrDeleteArchive(
                        database = database,
                        mediaTables = mediaTables,
                        archiveId = archiveId,
                        folderName = folderName,
                        archiveFolder = archiveFolder,
                        canonicalRoot = canonicalRoot,
                    )
                }.onSuccess { (freed, archiveRemoved) ->
                    freedBytes += freed
                    if (archiveRemoved) removed += archiveId
                }.onFailure { error ->
                    Log.w(TAG, "archive_compaction_failed", error)
                }
            }
            ArchiveMediaCleanupResult(freedBytes, removed)
        }

    private fun compactOrDeleteArchive(
        database: SQLiteDatabase,
        mediaTables: List<String>,
        archiveId: UUID,
        folderName: String,
        archiveFolder: File,
        canonicalRoot: File,
    ): Pair<Long, Boolean> {
        if (!archiveFolder.exists() && !Files.isSymbolicLink(archiveFolder.toPath())) {
            if (!isReferenced(database, mediaTables, folderName) && tableExists(database, LITE_ARCHIVE)) {
                database.execSQL(
                    "DELETE FROM lite_archive WHERE archive_id = ? AND core_imported_at IS NOT NULL",
                    arrayOf(archiveId.toString()),
                )
            }
            return 0L to true
        }
        if (Files.isSymbolicLink(archiveFolder.toPath()) || !archiveFolder.isDirectory) {
            Log.w(TAG, "media_cleanup_skipped_not_a_plain_directory")
            return 0L to false
        }
        val canonicalArchive = archiveFolder.canonicalFile
        if (canonicalArchive.parentFile != canonicalRoot) {
            Log.w(TAG, "media_cleanup_skipped_outside_media_root")
            return 0L to false
        }

        val refs = collectArchiveReferences(database, mediaTables, folderName)
        var freedBytes = 0L
        freedBytes += deleteUnreferencedPhysicalFiles(archiveFolder, canonicalArchive, refs.physicalPaths)
        freedBytes += compactMediaZips(archiveFolder, canonicalArchive, refs.zipEntriesByRelativeZip)

        if (!hasAnyRegularFile(archiveFolder)) {
            if (!archiveFolder.deleteRecursively() && archiveFolder.exists()) {
                Log.w(TAG, "media_cleanup_delete_failed")
                return freedBytes to false
            }
            if (tableExists(database, LITE_ARCHIVE)) {
                database.execSQL(
                    "DELETE FROM lite_archive WHERE archive_id = ?",
                    arrayOf(archiveId.toString()),
                )
            }
            return freedBytes to true
        }
        return freedBytes to false
    }

    private fun collectArchiveReferences(
        database: SQLiteDatabase,
        mediaTables: List<String>,
        folderName: String,
    ): ArchiveReferences {
        val physicalPrefix = "$folderName/"
        val zipPrefix = "zip://$folderName/"
        val physicalPaths = mutableSetOf<String>()
        val zipEntries = mutableMapOf<String, MutableSet<String>>()

        mediaTables.forEach { table ->
            database.rawQuery(
                "SELECT file_path FROM $table WHERE file_path IS NOT NULL AND instr(file_path, ?) > 0",
                arrayOf(folderName),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val filePath = cursor.getString(0) ?: continue
                    when {
                        filePath.startsWith(physicalPrefix) -> {
                            physicalPaths += filePath.removePrefix(physicalPrefix)
                        }
                        filePath.startsWith(zipPrefix) -> {
                            val afterFolder = filePath.removePrefix(zipPrefix)
                            val pipeIdx = afterFolder.indexOf('|')
                            if (pipeIdx > 0) {
                                val zipRel = afterFolder.substring(0, pipeIdx)
                                val rawEntry = afterFolder.substring(pipeIdx + 1)
                                val decodedEntry =
                                    runCatching { URLDecoder.decode(rawEntry, "UTF-8") }.getOrDefault(rawEntry)
                                zipEntries.getOrPut(zipRel) { mutableSetOf() }.apply {
                                    add(decodedEntry)
                                    add(rawEntry)
                                }
                            }
                        }
                    }
                }
            }
        }
        return ArchiveReferences(physicalPaths, zipEntries)
    }

    private fun deleteUnreferencedPhysicalFiles(
        archiveFolder: File,
        canonicalArchive: File,
        referencedPhysicalPaths: Set<String>,
    ): Long {
        val filesDir = File(archiveFolder, "files")
        if (!filesDir.exists() || Files.isSymbolicLink(filesDir.toPath()) || !filesDir.isDirectory) return 0L
        if (filesDir.canonicalFile.parentFile != canonicalArchive) return 0L

        var freed = 0L
        filesDir.walk(FileWalkDirection.BOTTOM_UP).forEach { entry ->
            if (Files.isSymbolicLink(entry.toPath())) return@forEach
            if (entry.isFile) {
                val relPath = entry.relativeTo(archiveFolder).invariantSeparatorsPath
                if (relPath !in referencedPhysicalPaths) {
                    val size = entry.length()
                    if (entry.delete()) freed += size
                }
            } else if (entry.isDirectory && entry.listFiles()?.isEmpty() == true) {
                entry.delete()
            }
        }
        return freed
    }

    private fun compactMediaZips(
        archiveFolder: File,
        canonicalArchive: File,
        zipEntriesByRelativeZip: Map<String, Set<String>>,
    ): Long {
        val mediaDir = File(archiveFolder, "media")
        if (!mediaDir.exists() || Files.isSymbolicLink(mediaDir.toPath()) || !mediaDir.isDirectory) return 0L
        if (mediaDir.canonicalFile.parentFile != canonicalArchive) return 0L

        var freed = 0L
        val zipFiles = mediaDir.listFiles().orEmpty()
        zipFiles.forEach { file ->
            if (Files.isSymbolicLink(file.toPath()) || !file.isFile) return@forEach
            if (!file.name.endsWith(".zip", ignoreCase = true) || file.name.startsWith(".")) return@forEach

            val zipRel = file.relativeTo(archiveFolder).invariantSeparatorsPath
            val keepEntries = zipEntriesByRelativeZip[zipRel].orEmpty()
            if (keepEntries.isEmpty()) {
                val size = file.length()
                if (file.delete()) freed += size
            } else {
                freed += compactZipFile(file, keepEntries)
            }
        }
        if (mediaDir.listFiles()?.isEmpty() == true) {
            mediaDir.delete()
        }
        return freed
    }

    private fun compactZipFile(
        zipFile: File,
        keepEntries: Set<String>,
    ): Long {
        val hasUnreferenced =
            ZipFile(zipFile).use { sourceZip ->
                val entries = sourceZip.entries()
                var found = false
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (!entry.isDirectory && entry.name !in keepEntries) {
                        found = true
                        break
                    }
                }
                found
            }
        if (!hasUnreferenced) return 0L

        val originalSize = zipFile.length()
        val tempZip = File(zipFile.parentFile, ".${zipFile.name}.${UUID.randomUUID()}.tmp")
        try {
            ZipFile(zipFile).use { sourceZip ->
                ZipOutputStream(FileOutputStream(tempZip), Charsets.UTF_8).use { out ->
                    val entries = sourceZip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (entry.isDirectory || entry.name !in keepEntries) continue
                        val outEntry =
                            ZipEntry(entry.name).apply {
                                if (entry.time >= 0L) time = entry.time
                                if (entry.method == ZipEntry.STORED && entry.size >= 0L && entry.crc >= 0L) {
                                    method = ZipEntry.STORED
                                    size = entry.size
                                    compressedSize = entry.size
                                    crc = entry.crc
                                } else {
                                    method = ZipEntry.DEFLATED
                                }
                            }
                        out.putNextEntry(outEntry)
                        sourceZip.getInputStream(entry).use { input ->
                            input.copyTo(out, BUFFER_SIZE)
                        }
                        out.closeEntry()
                    }
                }
            }
            val compactedSize = tempZip.length()
            moveReplacing(tempZip, zipFile)
            return (originalSize - compactedSize).coerceAtLeast(0L)
        } catch (e: Exception) {
            tempZip.delete()
            throw e
        }
    }

    private fun moveReplacing(
        source: File,
        target: File,
    ) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    private fun hasAnyRegularFile(folder: File): Boolean = folder.walkTopDown().any { !Files.isSymbolicLink(it.toPath()) && it.isFile }

    private fun parseArchiveId(folderName: String): UUID? {
        if (!folderName.startsWith(ARCHIVE_FOLDER_PREFIX)) return null
        return runCatching { UUID.fromString(folderName.removePrefix(ARCHIVE_FOLDER_PREFIX)) }.getOrNull()
    }

    private data class ArchiveReferences(
        val physicalPaths: Set<String>,
        val zipEntriesByRelativeZip: Map<String, Set<String>>,
    )

    /** Ritorna i byte liberati, oppure null se la cartella non e' stata eliminata del tutto. */
    private fun deleteFolder(
        folder: File,
        canonicalRoot: File,
    ): Long? {
        if (Files.isSymbolicLink(folder.toPath()) || !folder.isDirectory) {
            Log.w(TAG, "media_cleanup_skipped_not_a_plain_directory")
            return null
        }
        if (folder.canonicalFile.parentFile != canonicalRoot) {
            Log.w(TAG, "media_cleanup_skipped_outside_media_root")
            return null
        }
        val size = folder.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        if (!folder.deleteRecursively() && folder.exists()) {
            Log.w(TAG, "media_cleanup_delete_failed")
            return null
        }
        return size
    }

    private fun importedArchiveIds(database: SQLiteDatabase): List<UUID> =
        database.rawQuery(
            "SELECT archive_id FROM lite_archive WHERE core_imported_at IS NOT NULL ORDER BY created_at_ms",
            null,
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    runCatching { UUID.fromString(cursor.getString(0)) }.getOrNull()?.let(::add)
                }
            }
        }

    private fun isReferenced(
        database: SQLiteDatabase,
        tables: List<String>,
        folderName: String,
    ): Boolean =
        tables.any { table ->
            database.rawQuery(
                "SELECT 1 FROM $table WHERE file_path IS NOT NULL AND instr(file_path, ?) > 0 LIMIT 1",
                arrayOf(folderName),
            ).use { it.moveToFirst() }
        }

    private fun tableExists(
        database: SQLiteDatabase,
        name: String,
    ): Boolean =
        database.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf(name),
        ).use { it.moveToFirst() }

    private companion object {
        const val TAG = "ArchiveMediaCleaner"
        const val ARCHIVE_FOLDER_PREFIX = "lite_archive_"
        const val BUFFER_SIZE = 64 * 1024
        const val LITE_ARCHIVE = "lite_archive"
        const val LITE_MSGSTORE = "lite_msgstore.db"
        const val MESSAGE_MEDIA = "message_media"
        val MEDIA_TABLES = listOf(MESSAGE_MEDIA, "addon_message_media")
    }
}
