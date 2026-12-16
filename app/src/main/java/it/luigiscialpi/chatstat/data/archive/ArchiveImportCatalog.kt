package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import java.util.UUID

/** Costruisce il catalogo di tutte le chat e statistiche media dallo staging del core. */
internal object ArchiveImportCatalog {
    fun buildPrompt(
        plan: ArchiveAdditivePlan,
        archiveId: UUID,
        hasMediaVolumes: Boolean,
        conflicts: List<ArchiveImportChatConflict>,
    ): ArchiveImportSelectionPrompt {
        val contactNames = readContactNames(plan.prepared.waDb)
        val conflictsById = conflicts.associateBy { it.incomingChatId }
        val prefixes = ArchivePaths.localPathPrefixes(archiveId)

        return SQLiteDatabase.openDatabase(
            plan.prepared.msgstoreDb.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        ).use { database ->
            val labels = readChatLabels(database, "main")
            val messageStats = readMessageStats(database, "main")
            val mediaStatsByChat = readMediaStats(database, prefixes)
            val entries =
                plan.chats.map { chatPlan ->
                    val stats = messageStats[chatPlan.incomingChatId]
                    val conflict = conflictsById[chatPlan.incomingChatId]
                    ArchiveImportChatEntry(
                        incomingChatId = chatPlan.incomingChatId,
                        title =
                            conflict?.title
                                ?: resolveArchiveChatTitle(labels[chatPlan.incomingChatId], contactNames),
                        messageCount = stats?.count ?: 0L,
                        firstTimestampMs = stats?.firstTimestampMs,
                        lastTimestampMs = stats?.lastTimestampMs,
                        mediaStats = mediaStatsByChat[chatPlan.incomingChatId].orEmpty(),
                        conflict = conflict,
                    )
                }
            ArchiveImportSelectionPrompt(
                archiveId = archiveId,
                chats = entries,
                hasMediaVolumes = hasMediaVolumes,
            )
        }
    }

    private fun readMediaStats(
        database: SQLiteDatabase,
        prefixes: List<String>,
    ): Map<Long, Map<ArchiveMediaType, ArchiveImportMediaStat>> {
        val counts = mutableMapOf<Long, MutableMap<ArchiveMediaType, Int>>()
        val distinctBytes = mutableMapOf<Long, MutableMap<ArchiveMediaType, MutableMap<String, Long>>>()

        fun accumulate(
            chatId: Long,
            filePath: String,
            mimeType: String?,
            fileSize: Long,
        ) {
            if (prefixes.none { filePath.startsWith(it) }) return
            val type = classifyMediaType(mimeType, filePath)
            val chatCounts = counts.getOrPut(chatId) { mutableMapOf() }
            chatCounts[type] = (chatCounts[type] ?: 0) + 1
            val chatBytes =
                distinctBytes
                    .getOrPut(chatId) { mutableMapOf() }
                    .getOrPut(type) { mutableMapOf() }
            val safeSize = fileSize.coerceAtLeast(0L)
            val current = chatBytes[filePath]
            if (current == null || safeSize > current) {
                chatBytes[filePath] = safeSize
            }
        }

        if (tableExists(database, "message_media")) {
            database.rawQuery(
                "SELECT m.chat_row_id, mm.file_path, mm.mime_type, COALESCE(mm.file_size, 0) " +
                    "FROM message_media AS mm " +
                    "JOIN message AS m ON m._id = mm.message_row_id " +
                    "WHERE mm.file_path IS NOT NULL AND mm.file_path != ''",
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    accumulate(cursor.getLong(0), cursor.getString(1), cursor.getString(2), cursor.getLong(3))
                }
            }
        }
        if (tableExists(database, "addon_message_media")) {
            database.rawQuery(
                "SELECT chat_row_id, file_path, mime_type, COALESCE(file_size, 0) " +
                    "FROM addon_message_media " +
                    "WHERE file_path IS NOT NULL AND file_path != ''",
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    accumulate(cursor.getLong(0), cursor.getString(1), cursor.getString(2), cursor.getLong(3))
                }
            }
        }

        return counts.mapValues { (chatId, typeCounts) ->
            val typeBytes = distinctBytes[chatId].orEmpty()
            typeCounts.mapValues { (type, count) ->
                ArchiveImportMediaStat(
                    count = count,
                    bytes = typeBytes[type]?.values?.sum() ?: 0L,
                )
            }
        }
    }

    private fun tableExists(
        database: SQLiteDatabase,
        tableName: String,
    ): Boolean =
        database.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf(tableName),
        ).use { it.moveToFirst() }
}
