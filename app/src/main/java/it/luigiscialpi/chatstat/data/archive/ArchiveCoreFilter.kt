package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.io.IOException

internal object ArchiveCoreFilter {
    internal val MESSAGE_CHILD_TABLES =
        listOf(
            "message_media",
            "addon_message_media",
            "message_system",
            "message_system_chat_participant",
            "message_system_value_change",
        )

    fun selectLiteChats(
        database: SQLiteDatabase,
        chatIds: Set<Long>,
    ) {
        createSelectedChats(database, chatIds)
        validateSelection(database, "main.chat", "_id")
        database.execSQL("CREATE TEMP TABLE archive_keep_chat AS SELECT id FROM archive_selected_chat")
        database.execSQL(
            "CREATE TEMP TABLE archive_keep_message AS " +
                "SELECT m._id AS id FROM main.message AS m JOIN archive_keep_chat AS c ON c.id = m.chat_row_id",
        )
        prune(database)
    }

    fun selectRootChats(
        database: SQLiteDatabase,
        chatIds: Set<Long>,
        sourceChatColumns: Set<String>,
    ) {
        createSelectedChats(database, chatIds)
        validateSelection(database, "src.chat", "_id")
        database.execSQL(
            "CREATE TEMP TABLE archive_keep_chat AS SELECT DISTINCT remap.new_id AS id " +
                "FROM archive_chat_remap AS remap JOIN archive_selected_chat AS selected ON selected.id = remap.old_id " +
                "WHERE remap.new_id IS NOT NULL",
        )
        database.execSQL(
            "CREATE TEMP TABLE archive_keep_message AS SELECT output._id AS id FROM main.message AS output " +
                "JOIN src.message AS source ON source._id = output._id " +
                "JOIN archive_selected_chat AS selected ON selected.id = source.chat_row_id",
        )
        listOf("hidden", "subject", "unseen_message_count", "group_type").filter { it in sourceChatColumns }.forEach { column ->
            database.execSQL(
                "UPDATE main.chat SET $column = (SELECT source.$column FROM src.chat AS source " +
                    "JOIN archive_selected_chat AS selected ON selected.id = source._id " +
                    "JOIN archive_chat_remap AS remap ON remap.old_id = source._id " +
                    "WHERE remap.new_id = chat._id ORDER BY source._id LIMIT 1) " +
                    "WHERE _id IN (SELECT id FROM archive_keep_chat)",
            )
        }
        prune(database)
    }

    fun filterContacts(
        contactsFile: File,
        msgstoreFile: File,
    ) {
        SQLiteDatabase.openDatabase(
            contactsFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        ).use { database ->
            database.execSQL("ATTACH DATABASE ? AS archive_messages", arrayOf(msgstoreFile.absolutePath))
            try {
                database.execSQL(
                    "DELETE FROM main.wa_contacts WHERE NOT EXISTS " +
                        "(SELECT 1 FROM archive_messages.jid WHERE jid.raw_string = wa_contacts.jid)",
                )
            } finally {
                database.execSQL("DETACH DATABASE archive_messages")
            }
            checkpointWal(database)
            database.execSQL("VACUUM")
            checkpointWal(database)
        }
    }

    private fun createSelectedChats(
        database: SQLiteDatabase,
        chatIds: Set<Long>,
    ) {
        if (chatIds.isEmpty()) throw IOException("Archive chat selection is empty")
        database.execSQL("CREATE TEMP TABLE archive_selected_chat (id INTEGER PRIMARY KEY)")
        database.compileStatement("INSERT INTO archive_selected_chat (id) VALUES (?)").use { statement ->
            chatIds.forEach { id ->
                statement.bindLong(1, id)
                statement.executeInsert()
            }
        }
    }

    private fun validateSelection(
        database: SQLiteDatabase,
        chatTable: String,
        idColumn: String,
    ) {
        val missing =
            database.rawQuery(
                "SELECT COUNT(*) FROM archive_selected_chat AS selected " +
                    "WHERE NOT EXISTS (SELECT 1 FROM $chatTable AS chat WHERE chat.$idColumn = selected.id)",
                null,
            ).use { cursor ->
                check(cursor.moveToFirst())
                cursor.getLong(0)
            }
        if (missing > 0) throw IOException("Archive chat selection contains missing chats: $missing")
    }

    private fun prune(database: SQLiteDatabase) {
        val hasCallMetadata =
            database.rawQuery(
                "SELECT 1 FROM main.sqlite_master WHERE type = 'table' AND name = 'lite_call_metadata'",
                null,
            ).use { it.moveToFirst() }
        val hasUnownedCallMetadata =
            database.rawQuery(
                "SELECT 1 FROM main.sqlite_master WHERE type = 'table' AND name = 'lite_unowned_call_metadata'",
                null,
            ).use { it.moveToFirst() }
        if (hasCallMetadata) {
            val unownedFilter =
                if (hasUnownedCallMetadata) {
                    "AND NOT EXISTS (SELECT 1 FROM lite_unowned_call_metadata AS unowned WHERE unowned.call_id = call._id)"
                } else {
                    ""
                }
            val ambiguous =
                database.rawQuery(
                    """
                    SELECT COUNT(*) FROM call_log AS call
                    WHERE NOT EXISTS (SELECT 1 FROM lite_call_metadata AS metadata WHERE metadata.call_id = call._id)
                      $unownedFilter
                      AND (SELECT COUNT(*) FROM chat WHERE chat.jid_row_id =
                        CASE WHEN call.group_jid_row_id > 0 THEN call.group_jid_row_id ELSE call.jid_row_id END) > 1
                      AND EXISTS (
                        SELECT 1 FROM chat JOIN archive_keep_chat AS keep ON keep.id = chat._id
                        WHERE chat.jid_row_id =
                            CASE WHEN call.group_jid_row_id > 0 THEN call.group_jid_row_id ELSE call.jid_row_id END
                      )
                    """.trimIndent(),
                    null,
                ).use { cursor ->
                    check(cursor.moveToFirst())
                    cursor.getLong(0)
                }
            if (ambiguous > 0) throw IOException("Selected chats have calls with ambiguous ownership: $ambiguous")
        }
        database.execSQL("CREATE INDEX temp.idx_archive_keep_chat ON archive_keep_chat (id)")
        database.execSQL("CREATE INDEX temp.idx_archive_keep_message ON archive_keep_message (id)")
        database.execSQL("CREATE INDEX IF NOT EXISTS idx_archive_filter_message_chat ON message (chat_row_id, timestamp)")
        MESSAGE_CHILD_TABLES.forEach { table ->
            database.execSQL(
                "DELETE FROM $table WHERE NOT EXISTS " +
                    "(SELECT 1 FROM archive_keep_message AS keep WHERE keep.id = $table.message_row_id)",
            )
        }
        database.execSQL("DELETE FROM message WHERE _id NOT IN (SELECT id FROM archive_keep_message)")
        database.execSQL("DELETE FROM lite_chat_metadata WHERE chat_id NOT IN (SELECT id FROM archive_keep_chat)")
        val hasAliasTable =
            database.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'lite_chat_alias'",
                null,
            ).use { it.moveToFirst() }
        if (hasAliasTable) {
            database.execSQL("DELETE FROM lite_chat_alias WHERE chat_id NOT IN (SELECT id FROM archive_keep_chat)")
        }
        database.execSQL("DELETE FROM chat WHERE _id NOT IN (SELECT id FROM archive_keep_chat)")
        database.execSQL(
            """
            UPDATE chat SET
                last_message_row_id = (
                    SELECT _id FROM message WHERE chat_row_id = chat._id ORDER BY timestamp DESC, _id DESC LIMIT 1
                ),
                display_message_row_id = (
                    SELECT _id FROM message WHERE chat_row_id = chat._id ORDER BY timestamp DESC, _id DESC LIMIT 1
                ),
                sort_timestamp = COALESCE(
                    (SELECT MAX(timestamp) FROM message WHERE chat_row_id = chat._id),
                    sort_timestamp
                )
            """.trimIndent(),
        )
        val assignedCallFilter =
            if (hasCallMetadata) {
                val unownedFilter =
                    if (hasUnownedCallMetadata) {
                        "AND NOT EXISTS (SELECT 1 FROM lite_unowned_call_metadata WHERE call_id = call_log._id) "
                    } else {
                        ""
                    }
                "NOT EXISTS (SELECT 1 FROM lite_call_metadata WHERE call_id = call_log._id) $unownedFilter AND "
            } else {
                ""
            }
        val otherChatFilter =
            if (hasCallMetadata) {
                val unownedFilter =
                    if (hasUnownedCallMetadata) {
                        "EXISTS (SELECT 1 FROM lite_unowned_call_metadata WHERE call_id = call_log._id) OR "
                    } else {
                        ""
                    }
                unownedFilter +
                    "EXISTS (SELECT 1 FROM lite_call_metadata WHERE call_id = call_log._id AND chat_id NOT IN " +
                    "(SELECT id FROM archive_keep_chat)) OR "
            } else {
                ""
            }
        database.execSQL(
            "DELETE FROM call_log WHERE $otherChatFilter ($assignedCallFilter NOT EXISTS " +
                "(SELECT 1 FROM chat WHERE chat.jid_row_id = " +
                "CASE WHEN call_log.group_jid_row_id > 0 THEN call_log.group_jid_row_id ELSE call_log.jid_row_id END))",
        )
        database.execSQL(
            "DELETE FROM call_log_participant_v3 WHERE call_log_row_id NOT IN (SELECT _id FROM call_log)",
        )
        if (hasCallMetadata) {
            database.execSQL("DELETE FROM lite_call_metadata WHERE call_id NOT IN (SELECT _id FROM call_log)")
        }
        if (hasUnownedCallMetadata) {
            database.execSQL("DELETE FROM lite_unowned_call_metadata WHERE call_id NOT IN (SELECT _id FROM call_log)")
        }
        pruneJids(database)
        database.execSQL("DROP INDEX idx_archive_filter_message_chat")
    }

    internal fun pruneJids(database: SQLiteDatabase): Set<String> {
        database.execSQL("DROP TABLE IF EXISTS temp.archive_keep_jid")
        database.execSQL("CREATE TEMP TABLE archive_keep_jid (id INTEGER PRIMARY KEY)")
        listOf(
            "SELECT jid_row_id AS value FROM chat",
            "SELECT sender_jid_row_id AS value FROM message",
            "SELECT user_jid_row_id AS value FROM message_system_chat_participant",
            "SELECT jid_row_id AS value FROM call_log",
            "SELECT group_jid_row_id AS value FROM call_log",
            "SELECT jid_row_id AS value FROM call_log_participant_v3",
        ).forEach { query ->
            database.execSQL("INSERT OR IGNORE INTO archive_keep_jid (id) SELECT value FROM ($query) WHERE value > 0")
        }
        do {
            val added =
                database.compileStatement(
                    """
                    INSERT OR IGNORE INTO archive_keep_jid (id)
                    SELECT lid_row_id FROM jid_map
                    WHERE lid_row_id > 0 AND jid_row_id IN (SELECT id FROM archive_keep_jid)
                    UNION
                    SELECT jid_row_id FROM jid_map
                    WHERE jid_row_id > 0 AND lid_row_id IN (SELECT id FROM archive_keep_jid)
                    """.trimIndent(),
                ).use { it.executeUpdateDelete() }
        } while (added > 0)
        database.execSQL(
            "DELETE FROM jid_map WHERE NOT EXISTS (SELECT 1 FROM archive_keep_jid AS keep " +
                "WHERE keep.id = jid_map.lid_row_id OR keep.id = jid_map.jid_row_id)",
        )
        val removedJids =
            database.rawQuery(
                "SELECT raw_string FROM jid WHERE _id NOT IN (SELECT id FROM archive_keep_jid)",
                null,
            ).use { cursor ->
                buildSet {
                    while (cursor.moveToNext()) {
                        cursor.getString(0)?.takeIf { it.isNotBlank() }?.let(::add)
                    }
                }
            }
        database.execSQL("DELETE FROM jid WHERE _id NOT IN (SELECT id FROM archive_keep_jid)")
        database.execSQL("DROP TABLE IF EXISTS temp.archive_keep_jid")
        return removedJids
    }
}
