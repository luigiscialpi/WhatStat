package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import java.io.IOException

internal enum class ArchiveChatAction {
    ADD,
    MERGE,
    REPLACE,
    SKIP,
}

internal data class ArchiveChatDecision(
    val incomingChatId: Long,
    val action: ArchiveChatAction,
    val existingChatId: Long? = null,
    val accountKey: String? = null,
)

internal object ArchiveDatabaseMerger {
    fun merge(
        database: SQLiteDatabase,
        source: ArchiveSource,
        decisions: List<ArchiveChatDecision>,
        createdAtMs: Long,
        archiveId: String = "",
        includeUnownedCalls: Boolean = false,
    ) {
        if (!database.inTransaction()) throw IOException("Archive database merge requires a staging transaction")
        if (createdAtMs < 0) throw IOException("Archive creation timestamp is invalid")
        validateDecisions(database, decisions)
        if (decisions.all { it.action == ArchiveChatAction.SKIP } && !includeUnownedCalls) return
        database.execSQL("CREATE TEMP TABLE archive_accepted_chat (id INTEGER PRIMARY KEY)")
        try {
            database.compileStatement("INSERT INTO archive_accepted_chat (id) VALUES (?)").use { statement ->
                decisions.filter { it.action != ArchiveChatAction.SKIP }.forEach { decision ->
                    statement.bindLong(1, decision.incomingChatId)
                    statement.executeInsert()
                }
            }
            prepareCallOwners(database, includeUnownedCalls)
            copyRequiredJids(database, includeUnownedCalls)
            database.execSQL("CREATE INDEX main.archive_message_merge_identity ON message (chat_row_id, key_id, from_me)")
            try {
                decisions.filter { it.action != ArchiveChatAction.SKIP }.forEach { decision ->
                    val targetChatId =
                        if (decision.action == ArchiveChatAction.ADD) {
                            insertChat(database, decision.incomingChatId)
                        } else {
                            requireNotNull(decision.existingChatId)
                        }
                    if (decision.action == ArchiveChatAction.REPLACE) {
                        deleteChatContents(database, targetChatId)
                        replaceChatDetails(database, decision.incomingChatId, targetChatId)
                    }
                    ArchiveMessageMerger.mergeChat(
                        database,
                        decision.incomingChatId,
                        targetChatId,
                        source,
                        identityIndexPrepared = true,
                    )
                    ArchiveCallMerger.mergeChat(database, decision.incomingChatId, targetChatId, source)
                    updateChat(database, targetChatId, decision, createdAtMs)
                }
                if (includeUnownedCalls) {
                    ArchiveCallMerger.mergeUnownedCalls(database, archiveId, source)
                }
            } finally {
                database.execSQL("DROP INDEX main.archive_message_merge_identity")
            }
        } finally {
            database.execSQL("DROP TABLE IF EXISTS temp.archive_source_call_owner")
            database.execSQL("DROP TABLE IF EXISTS temp.archive_merge_jid")
            database.execSQL("DROP TABLE temp.archive_accepted_chat")
        }
    }

    private fun validateDecisions(
        database: SQLiteDatabase,
        decisions: List<ArchiveChatDecision>,
    ) {
        val sourceIds =
            database.rawQuery("SELECT _id FROM archive_source.chat", null).use { cursor ->
                buildSet {
                    while (cursor.moveToNext()) add(cursor.getLong(0))
                }
            }
        if (decisions.map { it.incomingChatId }.toSet() != sourceIds || decisions.size != sourceIds.size) {
            throw IOException("Archive chat decisions do not cover the source chats")
        }
        val targetIds = mutableSetOf<Long>()
        decisions.forEach { decision ->
            when (decision.action) {
                ArchiveChatAction.ADD, ArchiveChatAction.SKIP -> {
                    if (decision.existingChatId != null) throw IOException("Archive chat decision has an unexpected target")
                }
                ArchiveChatAction.MERGE, ArchiveChatAction.REPLACE -> {
                    val target = decision.existingChatId ?: throw IOException("Archive chat decision has no target")
                    if (!targetIds.add(target) ||
                        scalar(database, "SELECT COUNT(*) FROM main.chat WHERE _id = ?", arrayOf(target.toString())) != 1L
                    ) {
                        throw IOException("Archive chat decision has an invalid or repeated target")
                    }
                }
            }
        }
    }

    private fun prepareCallOwners(
        database: SQLiteDatabase,
        allowUnownedCalls: Boolean,
    ) {
        database.execSQL("CREATE TEMP TABLE archive_source_call_owner (call_id INTEGER PRIMARY KEY, chat_id INTEGER NOT NULL)")
        if (tableExists(database, "archive_source", "lite_call_metadata")) {
            val invalid =
                scalar(
                    database,
                    """
                    SELECT COUNT(*) FROM archive_source.lite_call_metadata AS metadata
                    LEFT JOIN archive_source.call_log AS call ON call._id = metadata.call_id
                    LEFT JOIN archive_source.chat AS chat ON chat._id = metadata.chat_id
                    WHERE call._id IS NULL OR chat._id IS NULL
                    """.trimIndent(),
                )
            if (invalid > 0) throw IOException("Archive call metadata contains invalid references: $invalid")
            database.execSQL(
                "INSERT INTO archive_source_call_owner (call_id, chat_id) " +
                    "SELECT call_id, chat_id FROM archive_source.lite_call_metadata",
            )
        }
        val sourceUnownedFilter =
            if (tableExists(database, "archive_source", "lite_unowned_call_metadata")) {
                "AND NOT EXISTS (SELECT 1 FROM archive_source.lite_unowned_call_metadata AS unowned WHERE unowned.call_id = call._id)"
            } else {
                ""
            }
        database.execSQL(
            """
            INSERT INTO archive_source_call_owner (call_id, chat_id)
            SELECT call._id, MIN(chat._id)
            FROM archive_source.call_log AS call
            JOIN archive_source.chat AS chat ON chat.jid_row_id =
                CASE WHEN call.group_jid_row_id > 0 THEN call.group_jid_row_id ELSE call.jid_row_id END
            WHERE NOT EXISTS (SELECT 1 FROM archive_source_call_owner AS owner WHERE owner.call_id = call._id)
              $sourceUnownedFilter
            GROUP BY call._id HAVING COUNT(*) = 1
            """.trimIndent(),
        )
        val ambiguous =
            scalar(
                database,
                """
                SELECT COUNT(*) FROM archive_source.call_log AS call
                WHERE NOT EXISTS (SELECT 1 FROM archive_source_call_owner AS owner WHERE owner.call_id = call._id)
                  AND EXISTS (SELECT 1 FROM archive_accepted_chat)
                """.trimIndent(),
            )
        if (ambiguous > 0 && !allowUnownedCalls) {
            throw IOException("Archive contains calls with ambiguous chat ownership: $ambiguous")
        }
    }

    private fun copyRequiredJids(
        database: SQLiteDatabase,
        includeUnownedCalls: Boolean,
    ) {
        database.execSQL("CREATE TEMP TABLE archive_merge_jid (id INTEGER PRIMARY KEY)")
        val selections =
            listOf(
                "SELECT chat.jid_row_id AS id FROM archive_source.chat AS chat " +
                    "JOIN archive_accepted_chat AS accepted ON accepted.id = chat._id",
                "SELECT message.sender_jid_row_id AS id FROM archive_source.message AS message " +
                    "JOIN archive_accepted_chat AS accepted ON accepted.id = message.chat_row_id",
                "SELECT participant.user_jid_row_id AS id FROM archive_source.message_system_chat_participant AS participant " +
                    "JOIN archive_source.message AS message ON message._id = participant.message_row_id " +
                    "JOIN archive_accepted_chat AS accepted ON accepted.id = message.chat_row_id",
                "SELECT call.jid_row_id AS id FROM archive_source.call_log AS call " +
                    "JOIN archive_source_call_owner AS owner ON owner.call_id = call._id " +
                    "JOIN archive_accepted_chat AS accepted ON accepted.id = owner.chat_id",
                "SELECT call.group_jid_row_id AS id FROM archive_source.call_log AS call " +
                    "JOIN archive_source_call_owner AS owner ON owner.call_id = call._id " +
                    "JOIN archive_accepted_chat AS accepted ON accepted.id = owner.chat_id",
                "SELECT participant.jid_row_id AS id FROM archive_source.call_log_participant_v3 AS participant " +
                    "JOIN archive_source_call_owner AS owner ON owner.call_id = participant.call_log_row_id " +
                    "JOIN archive_accepted_chat AS accepted ON accepted.id = owner.chat_id",
                if (includeUnownedCalls) {
                    "SELECT call.jid_row_id AS id FROM archive_source.call_log AS call"
                } else {
                    null
                },
                if (includeUnownedCalls) {
                    "SELECT call.group_jid_row_id AS id FROM archive_source.call_log AS call"
                } else {
                    null
                },
                if (includeUnownedCalls) {
                    "SELECT participant.jid_row_id AS id FROM archive_source.call_log_participant_v3 AS participant " +
                        "JOIN archive_source.call_log AS call ON call._id = participant.call_log_row_id"
                } else {
                    null
                },
            )
                .filterNotNull()
        selections.forEach { selection ->
            database.execSQL("INSERT OR IGNORE INTO archive_merge_jid (id) SELECT id FROM ($selection) WHERE id > 0")
        }
        do {
            val added =
                database.compileStatement(
                    """
                    INSERT OR IGNORE INTO archive_merge_jid (id)
                    SELECT lid_row_id FROM archive_source.jid_map
                    WHERE lid_row_id > 0 AND jid_row_id IN (SELECT id FROM archive_merge_jid)
                    UNION
                    SELECT jid_row_id FROM archive_source.jid_map
                    WHERE jid_row_id > 0 AND lid_row_id IN (SELECT id FROM archive_merge_jid)
                    """.trimIndent(),
                ).use { it.executeUpdateDelete() }
        } while (added > 0)
        val missing =
            scalar(
                database,
                "SELECT COUNT(*) FROM archive_merge_jid AS ids " +
                    "WHERE NOT EXISTS (SELECT 1 FROM archive_source.jid AS jid WHERE jid._id = ids.id)",
            )
        if (missing > 0) throw IOException("Archive references missing JIDs: $missing")
        database.execSQL(
            """
            INSERT OR IGNORE INTO main.jid (raw_string, server, "user")
            SELECT jid.raw_string, jid.server, jid."user"
            FROM archive_source.jid AS jid JOIN archive_merge_jid AS ids ON ids.id = jid._id
            """.trimIndent(),
        )
        database.execSQL(
            """
            INSERT INTO main.jid_map (lid_row_id, jid_row_id)
            SELECT CASE WHEN mapping.lid_row_id = 0 THEN 0 ELSE target_lid._id END,
                CASE WHEN mapping.jid_row_id = 0 THEN 0 ELSE target_jid._id END
            FROM archive_source.jid_map AS mapping
            JOIN archive_merge_jid AS ids ON ids.id = mapping.lid_row_id OR ids.id = mapping.jid_row_id
            LEFT JOIN archive_source.jid AS source_lid ON source_lid._id = mapping.lid_row_id
            LEFT JOIN archive_source.jid AS source_jid ON source_jid._id = mapping.jid_row_id
            LEFT JOIN main.jid AS target_lid ON target_lid.raw_string = source_lid.raw_string
            LEFT JOIN main.jid AS target_jid ON target_jid.raw_string = source_jid.raw_string
            WHERE NOT EXISTS (
                SELECT 1 FROM main.jid_map AS existing
                WHERE existing.lid_row_id IS CASE WHEN mapping.lid_row_id = 0 THEN 0 ELSE target_lid._id END
                  AND existing.jid_row_id IS CASE WHEN mapping.jid_row_id = 0 THEN 0 ELSE target_jid._id END
            )
            GROUP BY mapping._id
            """.trimIndent(),
        )
    }

    private fun insertChat(
        database: SQLiteDatabase,
        incomingChatId: Long,
    ): Long =
        database.compileStatement(
            """
            INSERT INTO main.chat (jid_row_id, import_key, hidden, subject, sort_timestamp, unseen_message_count, group_type)
            SELECT target_jid._id, chat.import_key, chat.hidden, chat.subject, chat.sort_timestamp,
                chat.unseen_message_count, chat.group_type
            FROM archive_source.chat AS chat
            LEFT JOIN archive_source.jid AS source_jid ON source_jid._id = chat.jid_row_id
            LEFT JOIN main.jid AS target_jid ON target_jid.raw_string = source_jid.raw_string
            WHERE chat._id = ?
            """.trimIndent(),
        ).use { statement ->
            statement.bindLong(1, incomingChatId)
            statement.executeInsert()
        }.also {
            if (it <= 0) throw IOException("Unable to add archive chat")
        }

    private fun deleteChatContents(
        database: SQLiteDatabase,
        chatId: Long,
    ) {
        listOf("message_media", "addon_message_media", "message_system", "message_system_chat_participant", "message_system_value_change")
            .forEach { table ->
                database.execSQL(
                    "DELETE FROM $table WHERE message_row_id IN (SELECT _id FROM message WHERE chat_row_id = ?)",
                    arrayOf(chatId),
                )
            }
        database.execSQL("DELETE FROM message WHERE chat_row_id = ?", arrayOf(chatId))
        database.execSQL(
            "DELETE FROM call_log_participant_v3 WHERE call_log_row_id IN " +
                "(SELECT call_id FROM lite_call_metadata WHERE chat_id = ?)",
            arrayOf(chatId),
        )
        database.execSQL(
            "DELETE FROM call_log WHERE _id IN (SELECT call_id FROM lite_call_metadata WHERE chat_id = ?)",
            arrayOf(chatId),
        )
        database.execSQL("DELETE FROM lite_call_metadata WHERE chat_id = ?", arrayOf(chatId))
    }

    private fun replaceChatDetails(
        database: SQLiteDatabase,
        incomingChatId: Long,
        targetChatId: Long,
    ) {
        database.execSQL(
            """
            UPDATE main.chat SET (jid_row_id, import_key, hidden, subject, sort_timestamp, unseen_message_count, group_type) = (
                SELECT target_jid._id, source.import_key, source.hidden, source.subject, source.sort_timestamp,
                    source.unseen_message_count, source.group_type
                FROM archive_source.chat AS source
                LEFT JOIN archive_source.jid AS source_jid ON source_jid._id = source.jid_row_id
                LEFT JOIN main.jid AS target_jid ON target_jid.raw_string = source_jid.raw_string
                WHERE source._id = ?
            ) WHERE _id = ?
            """.trimIndent(),
            arrayOf(incomingChatId, targetChatId),
        )
    }

    private fun updateChat(
        database: SQLiteDatabase,
        chatId: Long,
        decision: ArchiveChatDecision,
        createdAtMs: Long,
    ) {
        val accountKey = decision.accountKey?.takeIf { it.isNotBlank() }
        database.execSQL(
            """
            UPDATE chat SET
                last_message_row_id = (SELECT _id FROM message WHERE chat_row_id = chat._id ORDER BY timestamp DESC, _id DESC LIMIT 1),
                display_message_row_id = (SELECT _id FROM message WHERE chat_row_id = chat._id ORDER BY timestamp DESC, _id DESC LIMIT 1),
                sort_timestamp = MAX(COALESCE(sort_timestamp, 0), COALESCE((SELECT MAX(timestamp) FROM message WHERE chat_row_id = chat._id), 0))
            WHERE _id = ?
            """.trimIndent(),
            arrayOf(chatId),
        )
        database.execSQL(
            "INSERT OR IGNORE INTO lite_chat_metadata (chat_id, import_timestamp, account_key) VALUES (?, ?, ?)",
            arrayOf(chatId, createdAtMs, accountKey),
        )
        if (decision.action == ArchiveChatAction.MERGE) {
            database.execSQL(
                """
                UPDATE lite_chat_metadata SET
                    import_timestamp = MAX(import_timestamp, ?),
                    account_key = CASE WHEN account_key IS NOT NULL AND account_key = ? THEN account_key ELSE NULL END
                WHERE chat_id = ?
                """.trimIndent(),
                arrayOf(createdAtMs, accountKey, chatId),
            )
        } else {
            database.execSQL(
                "UPDATE lite_chat_metadata SET import_timestamp = MAX(import_timestamp, ?), account_key = ? WHERE chat_id = ?",
                arrayOf(createdAtMs, accountKey, chatId),
            )
        }
    }

    private fun tableExists(
        database: SQLiteDatabase,
        schema: String,
        table: String,
    ): Boolean =
        database.rawQuery(
            "SELECT 1 FROM $schema.sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf(table),
        ).use { it.moveToFirst() }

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
