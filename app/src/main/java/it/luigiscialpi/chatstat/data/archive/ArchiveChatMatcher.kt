package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object ArchiveChatMatcher {
    suspend fun countMatchingRootMessagesUpToFive(
        database: SQLiteDatabase,
        existingChatId: Long,
        incomingChatId: Long,
        requireReliableExisting: Boolean = false,
    ): Int =
        withContext(Dispatchers.IO) {
            val existingProvenance = if (requireReliableExisting) "AND root_id_reliable = 1" else ""
            database.rawQuery(
                """
                SELECT COUNT(*) FROM (
                    SELECT DISTINCT incoming.key_id, incoming.from_me, incoming.timestamp
                    FROM archive_source.message AS incoming
                    JOIN (
                        SELECT DISTINCT key_id, from_me, timestamp
                        FROM main.message
                        WHERE chat_row_id = ? AND key_id IS NOT NULL AND key_id != ''
                        $existingProvenance
                    ) AS existing
                        ON existing.key_id = incoming.key_id
                        AND existing.from_me = incoming.from_me
                        AND existing.timestamp = incoming.timestamp
                    WHERE incoming.chat_row_id = ?
                      AND incoming.key_id IS NOT NULL AND incoming.key_id != ''
                    LIMIT 5
                )
                """.trimIndent(),
                arrayOf(existingChatId.toString(), incomingChatId.toString()),
            ).use { cursor ->
                check(cursor.moveToFirst())
                cursor.getInt(0)
            }
        }
}
