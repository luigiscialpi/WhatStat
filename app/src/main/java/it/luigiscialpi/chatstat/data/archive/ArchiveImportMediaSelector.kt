package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.util.UUID

/**
 * Filtra i media nello staging del core per le sole chat accettate:
 * - azzera `file_path` per i tipi esclusi;
 * - raccoglie le entry ammesse da estrarre dai volumi media.
 */
internal object ArchiveImportMediaSelector {
    fun apply(
        msgstoreDb: File,
        archiveId: UUID,
        acceptedChatIds: Set<Long>,
        allowedMediaTypes: Set<ArchiveMediaType>,
    ): ArchiveMediaFilter {
        if (acceptedChatIds.isEmpty()) return ArchiveMediaFilter(emptySet(), 0L)

        val prefixes = ArchivePaths.localPathPrefixes(archiveId)
        val distinctEntryBytes = mutableMapOf<String, Long>()

        SQLiteDatabase.openDatabase(
            msgstoreDb.absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        ).use { database ->
            database.beginTransaction()
            try {
                database.execSQL("CREATE TEMP TABLE accepted_chats (id INTEGER PRIMARY KEY)")
                database.compileStatement("INSERT OR IGNORE INTO accepted_chats (id) VALUES (?)").use { stmt ->
                    acceptedChatIds.forEach { chatId ->
                        stmt.bindLong(1, chatId)
                        stmt.executeInsert()
                    }
                }

                if (tableExists(database, "message_media")) {
                    val toClear = mutableListOf<Long>()
                    database.rawQuery(
                        "SELECT mm.message_row_id, mm.file_path, mm.mime_type, COALESCE(mm.file_size, 0) " +
                            "FROM message_media AS mm " +
                            "JOIN message AS m ON m._id = mm.message_row_id " +
                            "WHERE m.chat_row_id IN (SELECT id FROM accepted_chats) " +
                            "AND mm.file_path IS NOT NULL AND mm.file_path != ''",
                        null,
                    ).use { cursor ->
                        while (cursor.moveToNext()) {
                            val rowId = cursor.getLong(0)
                            val filePath = cursor.getString(1)
                            if (prefixes.none { filePath.startsWith(it) }) continue
                            val type = classifyMediaType(cursor.getString(2), filePath)
                            if (type in allowedMediaTypes) {
                                ArchivePaths.parseLocalPath(archiveId, filePath)?.let { target ->
                                    val size = cursor.getLong(3).coerceAtLeast(0L)
                                    val prev = distinctEntryBytes[target.entryName]
                                    if (prev == null || size > prev) {
                                        distinctEntryBytes[target.entryName] = size
                                    }
                                }
                            } else {
                                toClear += rowId
                            }
                        }
                    }
                    if (toClear.isNotEmpty()) {
                        database.compileStatement("UPDATE message_media SET file_path = '' WHERE message_row_id = ?").use { stmt ->
                            toClear.forEach { rowId ->
                                stmt.bindLong(1, rowId)
                                stmt.executeUpdateDelete()
                            }
                        }
                    }
                }

                if (tableExists(database, "addon_message_media")) {
                    val idColumn = if (hasIdColumn(database, "addon_message_media")) "_id" else "rowid"
                    val toClear = mutableListOf<Long>()
                    database.rawQuery(
                        "SELECT $idColumn, file_path, mime_type, COALESCE(file_size, 0) " +
                            "FROM addon_message_media " +
                            "WHERE chat_row_id IN (SELECT id FROM accepted_chats) " +
                            "AND file_path IS NOT NULL AND file_path != ''",
                        null,
                    ).use { cursor ->
                        while (cursor.moveToNext()) {
                            val rowId = cursor.getLong(0)
                            val filePath = cursor.getString(1)
                            if (prefixes.none { filePath.startsWith(it) }) continue
                            val type = classifyMediaType(cursor.getString(2), filePath)
                            if (type in allowedMediaTypes) {
                                ArchivePaths.parseLocalPath(archiveId, filePath)?.let { target ->
                                    val size = cursor.getLong(3).coerceAtLeast(0L)
                                    val prev = distinctEntryBytes[target.entryName]
                                    if (prev == null || size > prev) {
                                        distinctEntryBytes[target.entryName] = size
                                    }
                                }
                            } else {
                                toClear += rowId
                            }
                        }
                    }
                    if (toClear.isNotEmpty()) {
                        database.compileStatement("UPDATE addon_message_media SET file_path = '' WHERE $idColumn = ?").use { stmt ->
                            toClear.forEach { rowId ->
                                stmt.bindLong(1, rowId)
                                stmt.executeUpdateDelete()
                            }
                        }
                    }
                }

                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
        }

        return ArchiveMediaFilter(
            allowedEntryNames = distinctEntryBytes.keys,
            estimatedBytes = distinctEntryBytes.values.sum(),
        )
    }

    private fun tableExists(
        database: SQLiteDatabase,
        tableName: String,
    ): Boolean =
        database.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf(tableName),
        ).use { it.moveToFirst() }

    private fun hasIdColumn(
        database: SQLiteDatabase,
        tableName: String,
    ): Boolean =
        database.rawQuery("PRAGMA table_info($tableName)", null).use { cursor ->
            while (cursor.moveToNext()) {
                if (cursor.getString(1) == "_id") return@use true
            }
            false
        }
}
