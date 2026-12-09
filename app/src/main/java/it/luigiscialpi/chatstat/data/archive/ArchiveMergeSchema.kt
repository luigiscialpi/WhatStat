package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import it.luigiscialpi.chatstat.data.lite.LiteSchema
import java.io.IOException

internal object ArchiveMergeSchema {
    fun migrate(database: SQLiteDatabase) {
        if (database.inTransaction()) throw IOException("Archive schema migration requires its own transaction")
        val foreignKeysEnabled =
            database.rawQuery("PRAGMA foreign_keys", null).use { cursor ->
                check(cursor.moveToFirst())
                cursor.getInt(0) != 0
            }
        database.execSQL("PRAGMA foreign_keys = OFF")
        try {
            database.beginTransaction()
            try {
                validateChatSchema(database)
                if (isMigrated(database)) {
                    validateMigratedChatIndexes(database)
                } else {
                    rebuildChatTable(database)
                }
                LiteSchema.ensureColumnExists(database, "lite_chat_metadata", "account_key", "TEXT")
                LiteSchema.ensureColumnExists(database, "message", "root_id_reliable", "INTEGER NOT NULL DEFAULT 0")
                LiteSchema.ensureColumnExists(database, "message_media", "media_duration", "INTEGER")
                val hadCallMetadata = tableExists(database, "lite_call_metadata")
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS lite_archive (
                        archive_id TEXT PRIMARY KEY,
                        account_key TEXT,
                        created_at_ms INTEGER NOT NULL,
                        core_imported_at INTEGER
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS lite_call_metadata (
                        call_id INTEGER PRIMARY KEY,
                        chat_id INTEGER NOT NULL,
                        root_call_id INTEGER
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS lite_unowned_call_metadata (
                        call_id INTEGER PRIMARY KEY,
                        archive_id TEXT NOT NULL,
                        source_call_id INTEGER NOT NULL,
                        root_call_id INTEGER,
                        UNIQUE (archive_id, source_call_id)
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS lite_chat_alias (
                        import_key TEXT PRIMARY KEY,
                        chat_id INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                database.execSQL("CREATE INDEX IF NOT EXISTS idx_lite_chat_alias_chat_id ON lite_chat_alias (chat_id)")
                if (!hadCallMetadata) {
                    database.execSQL(
                        """
                        INSERT INTO lite_call_metadata (call_id, chat_id)
                        SELECT call._id, MIN(chat._id)
                        FROM call_log AS call
                        JOIN chat ON chat.jid_row_id =
                            CASE WHEN call.group_jid_row_id > 0 THEN call.group_jid_row_id ELSE call.jid_row_id END
                        GROUP BY call._id HAVING COUNT(*) = 1
                        """.trimIndent(),
                    )
                }
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
        } finally {
            if (foreignKeysEnabled) database.execSQL("PRAGMA foreign_keys = ON")
        }
    }

    private fun isMigrated(database: SQLiteDatabase): Boolean = tableExists(database, "lite_archive")

    private fun tableExists(
        database: SQLiteDatabase,
        name: String,
    ): Boolean =
        database.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf(name),
        ).use { it.moveToFirst() }

    private fun validateChatSchema(database: SQLiteDatabase) {
        val columns =
            database.rawQuery("PRAGMA table_info(chat)", null).use { cursor ->
                buildSet {
                    while (cursor.moveToNext()) add(cursor.getString(1))
                }
            }
        if (columns != CHAT_COLUMNS) throw IOException("Unsupported Lite chat schema for archive merge")

        val unexpectedIndex =
            database.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'index' AND tbl_name = 'chat' " +
                    "AND sql IS NOT NULL AND name NOT IN ('idx_chat_import_key', 'idx_chat_jid') LIMIT 1",
                null,
            ).use { it.moveToFirst() }
        val hasTriggers =
            database.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'trigger' AND tbl_name = 'chat' LIMIT 1",
                null,
            ).use { it.moveToFirst() }
        if (unexpectedIndex || hasTriggers) throw IOException("Unsupported Lite chat indexes or triggers for archive merge")
    }

    private fun validateMigratedChatIndexes(database: SQLiteDatabase) {
        val hasUniqueIndex =
            database.rawQuery("PRAGMA index_list(chat)", null).use { cursor ->
                var found = false
                while (cursor.moveToNext()) {
                    if (cursor.getInt(2) != 0) found = true
                }
                found
            }
        if (hasUniqueIndex) throw IOException("Migrated Lite chat schema still has unique indexes")
    }

    private fun rebuildChatTable(database: SQLiteDatabase) {
        val previousSequence =
            database.rawQuery("SELECT seq FROM sqlite_sequence WHERE name = 'chat'", null).use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else null
            }
        database.execSQL(
            """
            CREATE TABLE archive_migrated_chat (
                _id INTEGER PRIMARY KEY AUTOINCREMENT,
                jid_row_id INTEGER,
                import_key TEXT,
                hidden INTEGER DEFAULT 0,
                subject TEXT,
                sort_timestamp INTEGER,
                display_message_row_id INTEGER,
                last_message_row_id INTEGER,
                unseen_message_count INTEGER DEFAULT 0,
                group_type INTEGER DEFAULT 0
            )
            """.trimIndent(),
        )
        val columns = CHAT_COLUMNS.joinToString(", ")
        database.execSQL("INSERT INTO archive_migrated_chat ($columns) SELECT $columns FROM chat")
        database.execSQL("DROP TABLE chat")
        database.execSQL("ALTER TABLE archive_migrated_chat RENAME TO chat")
        database.execSQL("CREATE INDEX idx_chat_import_key ON chat (import_key)")
        database.execSQL("CREATE INDEX idx_chat_jid ON chat (jid_row_id)")
        if (previousSequence != null) {
            database.execSQL(
                "UPDATE sqlite_sequence SET seq = MAX(seq, ?) WHERE name = 'chat'",
                arrayOf(previousSequence),
            )
            database.execSQL(
                "INSERT INTO sqlite_sequence (name, seq) SELECT 'chat', ? " +
                    "WHERE NOT EXISTS (SELECT 1 FROM sqlite_sequence WHERE name = 'chat')",
                arrayOf(previousSequence),
            )
        }
    }

    private val CHAT_COLUMNS =
        linkedSetOf(
            "_id",
            "jid_row_id",
            "import_key",
            "hidden",
            "subject",
            "sort_timestamp",
            "display_message_row_id",
            "last_message_row_id",
            "unseen_message_count",
            "group_type",
        )
}
