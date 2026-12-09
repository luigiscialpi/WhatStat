package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import java.io.IOException

internal object ArchiveMessageMerger {
    fun mergeChat(
        database: SQLiteDatabase,
        incomingChatId: Long,
        targetChatId: Long,
        source: ArchiveSource,
        identityIndexPrepared: Boolean = false,
    ) {
        if (!database.inTransaction()) throw IOException("Archive message merge requires a staging transaction")
        if (scalar(database, "SELECT COUNT(*) FROM main.chat WHERE _id = ?", arrayOf(targetChatId.toString())) != 1L ||
            scalar(database, "SELECT COUNT(*) FROM archive_source.chat WHERE _id = ?", arrayOf(incomingChatId.toString())) != 1L
        ) {
            throw IOException("Archive message merge references a missing chat")
        }
        val sourceHasProvenance =
            database.rawQuery("PRAGMA archive_source.table_info(message)", null).use { cursor ->
                var found = false
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) == "root_id_reliable") found = true
                }
                found
            }
        val reliable =
            when {
                source == ArchiveSource.ROOT -> "1"
                sourceHasProvenance -> "COALESCE(source.root_id_reliable, 0)"
                else -> "0"
            }
        requireJids(database, incomingChatId)
        val offset =
            scalar(
                database,
                "SELECT MAX(COALESCE((SELECT MAX(_id) FROM main.message), 0), " +
                    "COALESCE((SELECT seq FROM main.sqlite_sequence WHERE name = 'message'), 0))",
            )
        val invalidIds =
            scalar(
                database,
                "SELECT COUNT(*) FROM archive_source.message WHERE chat_row_id = ? AND (_id <= 0 OR _id > ?)",
                arrayOf(incomingChatId.toString(), (Long.MAX_VALUE - offset).toString()),
            )
        if (invalidIds > 0) throw IOException("Archive message IDs cannot be remapped safely")
        val ambiguousSourceIds =
            scalar(
                database,
                """
                SELECT COUNT(*) FROM (
                    SELECT source.key_id, source.from_me FROM archive_source.message AS source
                    WHERE source.chat_row_id = ? AND source.key_id IS NOT NULL AND source.key_id != '' AND $reliable = 1
                    GROUP BY source.key_id, source.from_me HAVING COUNT(*) > 1
                )
                """.trimIndent(),
                arrayOf(incomingChatId.toString()),
            )
        if (ambiguousSourceIds > 0) throw IOException("Archive contains ambiguous Root message IDs: $ambiguousSourceIds")

        database.execSQL("CREATE TEMP TABLE archive_message_merge_map (old_id INTEGER PRIMARY KEY, new_id INTEGER NOT NULL)")
        var indexCreated = false
        try {
            database.execSQL(
                """
                CREATE TEMP TABLE archive_source_merge_identity AS
                SELECT source.key_id, source.from_me FROM archive_source.message AS source
                WHERE source.chat_row_id = ? AND source.key_id IS NOT NULL AND source.key_id != '' AND $reliable = 1
                """.trimIndent(),
                arrayOf(incomingChatId),
            )
            database.execSQL("CREATE INDEX temp.archive_source_merge_identity_key ON archive_source_merge_identity (key_id, from_me)")
            database.execSQL(
                """
                INSERT INTO archive_message_merge_map (old_id, new_id)
                SELECT source._id, ? + source._id
                FROM archive_source.message AS source
                WHERE source.chat_row_id = ?
                """.trimIndent(),
                arrayOf(offset, incomingChatId),
            )
            database.execSQL("CREATE INDEX temp.archive_message_merge_map_new ON archive_message_merge_map (new_id)")
            if (!identityIndexPrepared) {
                database.execSQL("CREATE INDEX main.archive_message_merge_identity ON message (chat_row_id, key_id, from_me)")
                indexCreated = true
            }
            val ambiguousExistingIds =
                scalar(
                    database,
                    """
                    SELECT COUNT(*) FROM (
                        SELECT existing.key_id, existing.from_me FROM main.message AS existing
                        WHERE existing.chat_row_id = ? AND existing.root_id_reliable = 1
                          AND existing.key_id IS NOT NULL AND existing.key_id != ''
                          AND EXISTS (
                              SELECT 1 FROM archive_source_merge_identity AS source
                              WHERE source.key_id = existing.key_id AND source.from_me = existing.from_me
                          )
                        GROUP BY existing.key_id, existing.from_me HAVING COUNT(*) > 1
                    )
                    """.trimIndent(),
                    arrayOf(targetChatId.toString()),
                )
            if (ambiguousExistingIds > 0) throw IOException("Existing chat contains ambiguous Root message IDs: $ambiguousExistingIds")
            database.execSQL(
                """
                UPDATE archive_message_merge_map
                SET new_id = (
                    SELECT MIN(existing._id)
                    FROM archive_source.message AS source
                    JOIN main.message AS existing
                        ON existing.chat_row_id = ?
                        AND existing.key_id = source.key_id
                        AND existing.from_me = source.from_me
                        AND existing.root_id_reliable = 1
                    WHERE source._id = archive_message_merge_map.old_id
                      AND source.key_id IS NOT NULL AND source.key_id != ''
                      AND $reliable = 1
                )
                WHERE EXISTS (
                    SELECT 1
                    FROM archive_source.message AS source
                    JOIN main.message AS existing
                        ON existing.chat_row_id = ?
                        AND existing.key_id = source.key_id
                        AND existing.from_me = source.from_me
                        AND existing.root_id_reliable = 1
                    WHERE source._id = archive_message_merge_map.old_id
                      AND source.key_id IS NOT NULL AND source.key_id != ''
                      AND $reliable = 1
                )
                """.trimIndent(),
                arrayOf(targetChatId, targetChatId),
            )
            if (indexCreated) {
                database.execSQL("DROP INDEX main.archive_message_merge_identity")
                indexCreated = false
            }
            copyMessages(database, targetChatId, reliable)
            copyMedia(database, targetChatId)
            copySystemRows(database)
        } finally {
            if (indexCreated) database.execSQL("DROP INDEX main.archive_message_merge_identity")
            database.execSQL("DROP TABLE IF EXISTS temp.archive_source_merge_identity")
            database.execSQL("DROP TABLE temp.archive_message_merge_map")
        }
    }

    private fun requireJids(
        database: SQLiteDatabase,
        incomingChatId: Long,
    ) {
        val missing =
            scalar(
                database,
                """
                SELECT COUNT(*) FROM archive_source.message AS source
                LEFT JOIN archive_source.jid AS source_jid ON source_jid._id = source.sender_jid_row_id
                LEFT JOIN main.jid AS target_jid ON target_jid.raw_string = source_jid.raw_string
                WHERE source.chat_row_id = ? AND source.sender_jid_row_id > 0 AND target_jid._id IS NULL
                """.trimIndent(),
                arrayOf(incomingChatId.toString()),
            )
        if (missing > 0) throw IOException("Archive message references unmapped senders: $missing")
    }

    private fun copyMessages(
        database: SQLiteDatabase,
        targetChatId: Long,
        reliable: String,
    ) {
        database.execSQL(
            """
            INSERT INTO main.message (
                _id, chat_row_id, from_me, sender_jid_row_id, timestamp, message_type,
                text_data, key_id, received_timestamp, receipt_server_timestamp, root_id_reliable
            )
            SELECT map.new_id, ?, source.from_me, COALESCE(target_jid._id, 0), source.timestamp,
                source.message_type, source.text_data, source.key_id,
                source.received_timestamp, source.receipt_server_timestamp, $reliable
            FROM archive_source.message AS source
            JOIN archive_message_merge_map AS map ON map.old_id = source._id
            LEFT JOIN archive_source.jid AS source_jid ON source_jid._id = source.sender_jid_row_id
            LEFT JOIN main.jid AS target_jid ON target_jid.raw_string = source_jid.raw_string
            WHERE NOT EXISTS (SELECT 1 FROM main.message AS existing WHERE existing._id = map.new_id)
            """.trimIndent(),
            arrayOf(targetChatId),
        )
    }

    private fun copyMedia(
        database: SQLiteDatabase,
        targetChatId: Long,
    ) {
        database.execSQL(
            """
            INSERT OR IGNORE INTO main.message_media
                (message_row_id, file_path, mime_type, file_size, file_hash, media_duration)
            SELECT map.new_id, media.file_path, media.mime_type, media.file_size, media.file_hash, media.media_duration
            FROM archive_source.message_media AS media
            JOIN archive_message_merge_map AS map ON map.old_id = media.message_row_id
            """.trimIndent(),
        )
        database.execSQL(
            """
            UPDATE main.message_media
            SET (file_path, mime_type, file_size, file_hash, media_duration) = (
                SELECT media.file_path,
                    COALESCE(NULLIF(message_media.mime_type, ''), media.mime_type),
                    CASE WHEN COALESCE(message_media.file_size, 0) <= 0 THEN media.file_size ELSE message_media.file_size END,
                    COALESCE(NULLIF(message_media.file_hash, ''), media.file_hash),
                    COALESCE(message_media.media_duration, media.media_duration)
                FROM archive_source.message_media AS media
                JOIN archive_message_merge_map AS map ON map.old_id = media.message_row_id
                WHERE map.new_id = message_media.message_row_id AND COALESCE(media.file_path, '') != ''
                LIMIT 1
            )
            WHERE message_row_id IN (SELECT new_id FROM archive_message_merge_map)
              AND COALESCE(file_path, '') = '' AND EXISTS (
                SELECT 1 FROM archive_source.message_media AS media
                JOIN archive_message_merge_map AS map ON map.old_id = media.message_row_id
                WHERE map.new_id = message_media.message_row_id AND COALESCE(media.file_path, '') != ''
            )
            """.trimIndent(),
        )
        database.execSQL(
            """
            INSERT INTO main.addon_message_media
                (message_row_id, addon_message_index, chat_row_id, file_path, mime_type, file_size)
            SELECT map.new_id, media.addon_message_index, ?, media.file_path, media.mime_type, media.file_size
            FROM archive_source.addon_message_media AS media
            JOIN archive_message_merge_map AS map ON map.old_id = media.message_row_id
            WHERE NOT EXISTS (
                SELECT 1 FROM main.addon_message_media AS existing
                WHERE existing.message_row_id = map.new_id AND existing.addon_message_index = media.addon_message_index
            )
            """.trimIndent(),
            arrayOf(targetChatId),
        )
        database.execSQL(
            """
            UPDATE main.addon_message_media
            SET (file_path, mime_type, file_size) = (
                SELECT media.file_path,
                    COALESCE(NULLIF(addon_message_media.mime_type, ''), media.mime_type),
                    CASE WHEN COALESCE(addon_message_media.file_size, 0) <= 0 THEN media.file_size ELSE addon_message_media.file_size END
                FROM archive_source.addon_message_media AS media
                JOIN archive_message_merge_map AS map ON map.old_id = media.message_row_id
                WHERE map.new_id = addon_message_media.message_row_id
                  AND media.addon_message_index = addon_message_media.addon_message_index
                  AND COALESCE(media.file_path, '') != ''
                LIMIT 1
            )
            WHERE message_row_id IN (SELECT new_id FROM archive_message_merge_map)
              AND COALESCE(file_path, '') = '' AND EXISTS (
                SELECT 1 FROM archive_source.addon_message_media AS media
                JOIN archive_message_merge_map AS map ON map.old_id = media.message_row_id
                WHERE map.new_id = addon_message_media.message_row_id
                  AND media.addon_message_index = addon_message_media.addon_message_index
                  AND COALESCE(media.file_path, '') != ''
            )
            """.trimIndent(),
        )
    }

    private fun copySystemRows(database: SQLiteDatabase) {
        database.execSQL(
            """
            INSERT OR IGNORE INTO main.message_system (message_row_id, action_type, is_me_joined)
            SELECT map.new_id, system.action_type, system.is_me_joined
            FROM archive_source.message_system AS system
            JOIN archive_message_merge_map AS map ON map.old_id = system.message_row_id
            """.trimIndent(),
        )
        database.execSQL(
            """
            INSERT OR IGNORE INTO main.message_system_value_change (message_row_id, old_data, new_data)
            SELECT map.new_id, system.old_data, system.new_data
            FROM archive_source.message_system_value_change AS system
            JOIN archive_message_merge_map AS map ON map.old_id = system.message_row_id
            """.trimIndent(),
        )
        val unmapped =
            scalar(
                database,
                """
                SELECT COUNT(*) FROM archive_source.message_system_chat_participant AS participant
                JOIN archive_message_merge_map AS map ON map.old_id = participant.message_row_id
                LEFT JOIN archive_source.jid AS source_jid ON source_jid._id = participant.user_jid_row_id
                LEFT JOIN main.jid AS target_jid ON target_jid.raw_string = source_jid.raw_string
                WHERE participant.user_jid_row_id > 0 AND target_jid._id IS NULL
                """.trimIndent(),
            )
        if (unmapped > 0) throw IOException("Archive message references unmapped participants: $unmapped")
        database.execSQL(
            """
            INSERT INTO main.message_system_chat_participant (message_row_id, user_jid_row_id)
            SELECT map.new_id, CASE WHEN participant.user_jid_row_id IS NULL THEN NULL ELSE COALESCE(target_jid._id, 0) END
            FROM archive_source.message_system_chat_participant AS participant
            JOIN archive_message_merge_map AS map ON map.old_id = participant.message_row_id
            LEFT JOIN archive_source.jid AS source_jid ON source_jid._id = participant.user_jid_row_id
            LEFT JOIN main.jid AS target_jid ON target_jid.raw_string = source_jid.raw_string
            WHERE NOT EXISTS (
                SELECT 1 FROM main.message_system_chat_participant AS existing
                WHERE existing.message_row_id = map.new_id AND existing.user_jid_row_id IS
                    CASE WHEN participant.user_jid_row_id IS NULL THEN NULL ELSE COALESCE(target_jid._id, 0) END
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
