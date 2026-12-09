package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import java.io.IOException

internal object ArchiveCallMerger {
    fun mergeUnownedCalls(
        database: SQLiteDatabase,
        archiveId: String,
        source: ArchiveSource,
    ) {
        val sourceHasUnownedMetadata =
            database.rawQuery(
                "SELECT 1 FROM archive_source.sqlite_master WHERE type = 'table' AND name = 'lite_unowned_call_metadata'",
                null,
            ).use { it.moveToFirst() }
        val rootId =
            when {
                source == ArchiveSource.ROOT -> "call._id"
                sourceHasUnownedMetadata -> "(SELECT root_call_id FROM archive_source.lite_unowned_call_metadata WHERE call_id = call._id)"
                else -> "NULL"
            }
        val rootDedupFilter =
            if (source == ArchiveSource.ROOT || sourceHasUnownedMetadata) {
                """
                AND NOT EXISTS (
                    SELECT 1 FROM main.lite_unowned_call_metadata AS metadata WHERE metadata.root_call_id = $rootId
                )
                AND NOT EXISTS (
                    SELECT 1 FROM main.lite_call_metadata AS metadata WHERE metadata.root_call_id = $rootId
                )
                """.trimIndent()
            } else {
                ""
            }
        val unownedCalls =
            "FROM archive_source.call_log AS call " +
                "WHERE NOT EXISTS (SELECT 1 FROM archive_source_call_owner AS owner WHERE owner.call_id = call._id)"
        val offset = scalar(database, "SELECT COALESCE(MAX(_id), 0) FROM main.call_log")
        val maxSourceId = scalar(database, "SELECT COALESCE(MAX(call._id), 0) $unownedCalls")
        if (maxSourceId > Long.MAX_VALUE - offset) throw IOException("Archive call IDs cannot be remapped safely")
        database.execSQL(
            "CREATE TEMP TABLE archive_call_merge_map (old_id INTEGER PRIMARY KEY, new_id INTEGER NOT NULL, root_id INTEGER)",
        )
        try {
            database.execSQL(
                """
                INSERT INTO archive_call_merge_map (old_id, new_id, root_id)
                SELECT call._id, ? + call._id, $rootId
                $unownedCalls
                AND NOT EXISTS (
                    SELECT 1 FROM main.lite_unowned_call_metadata AS metadata
                    WHERE metadata.archive_id = ? AND metadata.source_call_id = call._id
                )
                $rootDedupFilter
                """.trimIndent(),
                arrayOf(offset, archiveId),
            )
            copyCalls(database)
            copyParticipants(database)
            database.execSQL(
                """
                INSERT INTO main.lite_unowned_call_metadata (call_id, archive_id, source_call_id, root_call_id)
                SELECT new_id, ?, old_id, root_id FROM archive_call_merge_map
                """.trimIndent(),
                arrayOf(archiveId),
            )
        } finally {
            database.execSQL("DROP TABLE temp.archive_call_merge_map")
        }
    }

    fun mergeChat(
        database: SQLiteDatabase,
        incomingChatId: Long,
        targetChatId: Long,
        source: ArchiveSource,
    ) {
        if (!database.inTransaction()) throw IOException("Archive call merge requires a staging transaction")
        val sourceHasMetadata =
            database.rawQuery(
                "SELECT 1 FROM archive_source.sqlite_master WHERE type = 'table' AND name = 'lite_call_metadata'",
                null,
            ).use { it.moveToFirst() }
        val rootId =
            when {
                source == ArchiveSource.ROOT -> "call._id"
                sourceHasMetadata -> "(SELECT root_call_id FROM archive_source.lite_call_metadata WHERE call_id = call._id)"
                else -> "NULL"
            }
        val offset = scalar(database, "SELECT MAX(COALESCE(MAX(_id), 0), 0) FROM main.call_log")
        val invalid =
            scalar(
                database,
                """
                SELECT COUNT(*) FROM archive_source.call_log AS call
                JOIN archive_source_call_owner AS owner ON owner.call_id = call._id
                WHERE owner.chat_id = ? AND (call._id <= 0 OR call._id > ?)
                """.trimIndent(),
                arrayOf(incomingChatId.toString(), (Long.MAX_VALUE - offset).toString()),
            )
        if (invalid > 0) throw IOException("Archive call IDs cannot be remapped safely")
        database.execSQL(
            "CREATE TEMP TABLE archive_call_merge_map (old_id INTEGER PRIMARY KEY, new_id INTEGER NOT NULL, root_id INTEGER)",
        )
        try {
            database.execSQL(
                """
                INSERT INTO archive_call_merge_map (old_id, new_id, root_id)
                SELECT call._id, ? + call._id, $rootId
                FROM archive_source.call_log AS call
                JOIN archive_source_call_owner AS owner ON owner.call_id = call._id
                WHERE owner.chat_id = ?
                """.trimIndent(),
                arrayOf(offset, incomingChatId),
            )
            val ambiguousSource =
                scalar(
                    database,
                    "SELECT COUNT(*) FROM (SELECT root_id FROM archive_call_merge_map " +
                        "WHERE root_id > 0 GROUP BY root_id HAVING COUNT(*) > 1)",
                )
            if (ambiguousSource > 0) throw IOException("Archive contains ambiguous Root call IDs: $ambiguousSource")
            val ambiguous =
                scalar(
                    database,
                    """
                    SELECT COUNT(*) FROM (
                        SELECT metadata.root_call_id FROM main.lite_call_metadata AS metadata
                        JOIN archive_call_merge_map AS map ON map.root_id = metadata.root_call_id
                        WHERE metadata.chat_id = ? AND map.root_id > 0
                        GROUP BY metadata.root_call_id HAVING COUNT(*) > 1
                    )
                    """.trimIndent(),
                    arrayOf(targetChatId.toString()),
                )
            if (ambiguous > 0) throw IOException("Existing chat contains ambiguous Root call IDs: $ambiguous")
            database.execSQL(
                """
                UPDATE archive_call_merge_map
                SET new_id = (
                    SELECT metadata.call_id FROM main.lite_call_metadata AS metadata
                    WHERE metadata.chat_id = ? AND metadata.root_call_id = archive_call_merge_map.root_id
                )
                WHERE root_id > 0 AND EXISTS (
                    SELECT 1 FROM main.lite_call_metadata AS metadata
                    WHERE metadata.chat_id = ? AND metadata.root_call_id = archive_call_merge_map.root_id
                )
                """.trimIndent(),
                arrayOf(targetChatId, targetChatId),
            )
            database.execSQL(
                """
                UPDATE archive_call_merge_map
                SET new_id = (
                    SELECT metadata.call_id FROM main.lite_unowned_call_metadata AS metadata
                    WHERE metadata.root_call_id = archive_call_merge_map.root_id
                )
                WHERE root_id > 0 AND EXISTS (
                    SELECT 1 FROM main.lite_unowned_call_metadata AS metadata
                    WHERE metadata.root_call_id = archive_call_merge_map.root_id
                )
                """.trimIndent(),
            )
            copyCalls(database)
            copyParticipants(database)
            database.execSQL(
                """
                INSERT OR IGNORE INTO main.lite_call_metadata (call_id, chat_id, root_call_id)
                SELECT new_id, ?, CASE WHEN root_id > 0 THEN root_id ELSE NULL END FROM archive_call_merge_map
                """.trimIndent(),
                arrayOf(targetChatId),
            )
            database.execSQL(
                "DELETE FROM main.lite_unowned_call_metadata WHERE call_id IN " +
                    "(SELECT new_id FROM archive_call_merge_map)",
            )
        } finally {
            database.execSQL("DROP TABLE temp.archive_call_merge_map")
        }
    }

    private fun copyCalls(database: SQLiteDatabase) {
        database.execSQL(
            """
            INSERT INTO main.call_log
                (_id, jid_row_id, from_me, timestamp, video_call, duration, call_result, group_jid_row_id)
            SELECT map.new_id,
                CASE WHEN call.jid_row_id IS NULL THEN NULL WHEN call.jid_row_id = 0 THEN 0 ELSE target_jid._id END,
                call.from_me, call.timestamp, call.video_call, call.duration, call.call_result,
                CASE WHEN call.group_jid_row_id IS NULL THEN NULL WHEN call.group_jid_row_id = 0 THEN 0 ELSE target_group._id END
            FROM archive_source.call_log AS call
            JOIN archive_call_merge_map AS map ON map.old_id = call._id
            LEFT JOIN archive_source.jid AS source_jid ON source_jid._id = call.jid_row_id
            LEFT JOIN archive_source.jid AS source_group ON source_group._id = call.group_jid_row_id
            LEFT JOIN main.jid AS target_jid ON target_jid.raw_string = source_jid.raw_string
            LEFT JOIN main.jid AS target_group ON target_group.raw_string = source_group.raw_string
            WHERE NOT EXISTS (SELECT 1 FROM main.call_log AS existing WHERE existing._id = map.new_id)
            """.trimIndent(),
        )
    }

    private fun copyParticipants(database: SQLiteDatabase) {
        database.execSQL(
            """
            INSERT INTO main.call_log_participant_v3 (call_log_row_id, jid_row_id, call_result)
            SELECT map.new_id,
                CASE WHEN participant.jid_row_id IS NULL THEN NULL WHEN participant.jid_row_id = 0 THEN 0 ELSE target_jid._id END,
                participant.call_result
            FROM archive_source.call_log_participant_v3 AS participant
            JOIN archive_call_merge_map AS map ON map.old_id = participant.call_log_row_id
            LEFT JOIN archive_source.jid AS source_jid ON source_jid._id = participant.jid_row_id
            LEFT JOIN main.jid AS target_jid ON target_jid.raw_string = source_jid.raw_string
            WHERE NOT EXISTS (
                SELECT 1 FROM main.call_log_participant_v3 AS existing
                WHERE existing.call_log_row_id = map.new_id
                  AND existing.jid_row_id IS
                    CASE WHEN participant.jid_row_id IS NULL THEN NULL WHEN participant.jid_row_id = 0 THEN 0 ELSE target_jid._id END
                  AND existing.call_result IS participant.call_result
            )
            """.trimIndent(),
        )
    }

    private fun scalar(
        database: SQLiteDatabase,
        query: String,
        args: Array<String>? = null,
    ): Long =
        database.rawQuery(query, args).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getLong(0)
        }
}
