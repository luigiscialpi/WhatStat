package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import android.util.Log
import it.luigiscialpi.chatstat.data.lite.LiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.util.UUID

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
        const val LITE_MSGSTORE = "lite_msgstore.db"
        const val MESSAGE_MEDIA = "message_media"
        val MEDIA_TABLES = listOf(MESSAGE_MEDIA, "addon_message_media")
    }
}
