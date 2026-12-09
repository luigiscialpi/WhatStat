package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import it.luigiscialpi.chatstat.data.lite.LiteSchema
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RootToLiteConverter
    @Inject
    constructor() {
        suspend fun convert(
            sourceMsgstoreDb: File,
            sourceWaDb: File?,
            outputDirectory: File,
            exportTimestampMs: Long = System.currentTimeMillis(),
            selectedChatIds: Set<Long>? = null,
        ): ArchiveCoreSnapshot =
            withContext(Dispatchers.IO) {
                requireDatabaseFile(sourceMsgstoreDb, "Root message database")
                sourceWaDb?.let { requireDatabaseFile(it, "Root contacts database") }

                checkpointSource(sourceMsgstoreDb)
                val output = prepareCoreOutputFiles(outputDirectory)
                val outputFiles =
                    listOf(output.msgstoreDb, output.waDb).flatMap { database ->
                        listOf(database, File("${database.path}-wal"), File("${database.path}-shm"), File("${database.path}-journal"))
                    }
                if (outputFiles.any { it.exists() }) {
                    throw IOException("Archive build database or SQLite sidecar already exists")
                }

                try {
                    val warnings = convertMsgstore(sourceMsgstoreDb, output.msgstoreDb, exportTimestampMs, selectedChatIds)
                    convertContacts(sourceWaDb, output.waDb)
                    if (selectedChatIds != null) {
                        ArchiveCoreFilter.filterContacts(output.waDb, output.msgstoreDb)
                    }

                    val counts =
                        SQLiteDatabase.openDatabase(
                            output.msgstoreDb.absolutePath,
                            null,
                            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                        ).use(::readArchiveCounts)

                    ArchiveCoreSnapshot(
                        msgstoreDb = output.msgstoreDb,
                        waDb = output.waDb,
                        counts = counts,
                        warnings = warnings,
                    )
                } catch (e: Exception) {
                    outputFiles.forEach { file ->
                        if (file.exists() && !file.delete()) {
                            e.addSuppressed(IOException("Unable to clean temporary archive database: ${file.name}"))
                        }
                    }
                    throw e
                }
            }

        private fun convertMsgstore(
            source: File,
            destination: File,
            exportTimestampMs: Long,
            selectedChatIds: Set<Long>?,
        ): List<String> {
            val warnings = mutableListOf<String>()
            SQLiteDatabase.openOrCreateDatabase(destination, null).use { database ->
                LiteSchema.create(database)
                LiteSchema.ensureColumnExists(database, "message_media", "media_duration", "INTEGER")
                database.execSQL("ATTACH DATABASE ? AS src", arrayOf(source.absolutePath))
                try {
                    database.beginTransaction()
                    try {
                        createJidRemap(database)
                        copyJids(database)
                        insertChats(database)
                        createChatRemap(database)
                        assertAllChatsHaveJids(database)
                        val messagesWithoutChat = countMessagesWithoutChat(database)
                        copyMessages(database)
                        copyMessageMedia(database)
                        val unmappedJids = copyRelatedTables(database)
                        insertChatMetadata(database, exportTimestampMs)

                        val sourceChatCount = scalarCount(database, "SELECT COUNT(*) FROM src.chat")
                        val outputChatCount = scalarCount(database, "SELECT COUNT(*) FROM main.chat")
                        val mergedChats = sourceChatCount - outputChatCount
                        if (mergedChats > 0) {
                            warnings += "Chats merged after JID remapping: $mergedChats"
                        }
                        if (messagesWithoutChat > 0) {
                            warnings += "Messages without chat skipped: $messagesWithoutChat"
                        }
                        if (unmappedJids > 0) {
                            warnings += "Unmapped JID references replaced with 0: $unmappedJids"
                        }
                        if (selectedChatIds != null) {
                            ArchiveCoreFilter.selectRootChats(database, selectedChatIds, sourceColumns(database, "chat"))
                        }

                        database.setTransactionSuccessful()
                    } finally {
                        database.endTransaction()
                    }
                } finally {
                    database.execSQL("DETACH DATABASE src")
                }

                LiteSchema.createIndexes(database)
                checkpointWal(database)
                database.execSQL("VACUUM")
                if (selectedChatIds != null) {
                    checkpointWal(database)
                }
            }
            return warnings
        }

        private fun checkpointSource(source: File) {
            SQLiteDatabase.openDatabase(
                source.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            ).use(::checkpointWal)
        }

        private fun createJidRemap(database: SQLiteDatabase) {
            requireSourceTable(database, "jid")
            val columns = sourceColumns(database, "jid")
            if ("_id" !in columns || ("raw_string" !in columns && !setOf("user", "server").all { it in columns })) {
                throw IOException("Root jid table is missing required columns")
            }

            val rawString = sourceExpression("j", "raw_string", columns, "NULL")
            val user = sourceExpression("j", "user", columns, "NULL")
            val server = sourceExpression("j", "server", columns, "NULL")
            val normalizedJid =
                "COALESCE(NULLIF($rawString, ''), NULLIF($user, '') || '@' || NULLIF($server, ''), 'jid:' || j.\"_id\")"

            database.execSQL(
                """
                CREATE TEMP TABLE archive_jid_key AS
                SELECT j."_id" AS old_id, $normalizedJid AS normalized
                FROM src."jid" AS j
                """.trimIndent(),
            )
            database.execSQL("CREATE INDEX temp.idx_archive_jid_key ON archive_jid_key (normalized)")
            database.execSQL(
                """
                CREATE TEMP TABLE archive_jid_remap AS
                SELECT source.old_id, (
                    SELECT MIN(candidate.old_id)
                    FROM archive_jid_key AS candidate
                    WHERE candidate.normalized = source.normalized
                ) AS new_id
                FROM archive_jid_key AS source
                """.trimIndent(),
            )
            database.execSQL("CREATE INDEX temp.idx_archive_jid_remap ON archive_jid_remap (old_id)")
        }

        private fun copyJids(database: SQLiteDatabase) {
            val columns = sourceColumns(database, "jid")
            val user = sourceExpression("j", "user", columns, "NULL")
            val server = sourceExpression("j", "server", columns, "'s.whatsapp.net'")

            database.execSQL(
                """
                INSERT INTO main.jid (_id, raw_string, server, "user")
                SELECT j."_id", jid_key.normalized, COALESCE($server, 's.whatsapp.net'), $user
                FROM src."jid" AS j
                JOIN temp.archive_jid_remap AS remap
                    ON remap.old_id = j."_id" AND remap.new_id = j."_id"
                JOIN temp.archive_jid_key AS jid_key ON jid_key.old_id = j."_id"
                """.trimIndent(),
            )
        }

        private fun insertChats(database: SQLiteDatabase) {
            requireSourceTable(database, "chat")
            val columns = sourceColumns(database, "chat")
            if (!setOf("_id", "jid_row_id").all { it in columns }) {
                throw IOException("Root chat table is missing required columns")
            }

            val hidden = sourceExpression("c", "hidden", columns, "0")
            val subject = sourceExpression("c", "subject", columns, "NULL")
            val sortTimestamp = sourceExpression("c", "sort_timestamp", columns, "NULL")
            val displayMessageId = sourceExpression("c", "display_message_row_id", columns, "NULL")
            val lastMessageId = sourceExpression("c", "last_message_row_id", columns, "NULL")
            val unseenCount = sourceExpression("c", "unseen_message_count", columns, "0")
            val groupType =
                sourceExpression(
                    alias = "c",
                    column = "group_type",
                    columns = columns,
                    fallback = "CASE WHEN jid.server = 'g.us' THEN 1 ELSE 0 END",
                )

            database.execSQL(
                """
                INSERT OR IGNORE INTO main.chat (
                    _id, jid_row_id, import_key, hidden, subject, sort_timestamp,
                    display_message_row_id, last_message_row_id, unseen_message_count, group_type
                )
                SELECT
                    c."_id",
                    jid_remap.new_id,
                    'rootjid:' || jid.raw_string,
                    COALESCE($hidden, 0),
                    $subject,
                    $sortTimestamp,
                    $displayMessageId,
                    $lastMessageId,
                    COALESCE($unseenCount, 0),
                    COALESCE($groupType, CASE WHEN jid.server = 'g.us' THEN 1 ELSE 0 END)
                FROM src."chat" AS c
                JOIN temp.archive_jid_remap AS jid_remap ON jid_remap.old_id = c.jid_row_id
                JOIN main.jid AS jid ON jid._id = jid_remap.new_id
                ORDER BY c."_id"
                """.trimIndent(),
            )
        }

        private fun createChatRemap(database: SQLiteDatabase) {
            database.execSQL(
                """
                CREATE TEMP TABLE archive_chat_remap AS
                SELECT
                    c."_id" AS old_id,
                    COALESCE(by_id."_id", by_jid."_id") AS new_id
                FROM src."chat" AS c
                LEFT JOIN temp.archive_jid_remap AS jid_remap ON jid_remap.old_id = c.jid_row_id
                LEFT JOIN main.chat AS by_id ON by_id."_id" = c."_id"
                LEFT JOIN main.chat AS by_jid ON by_jid.jid_row_id = jid_remap.new_id
                """.trimIndent(),
            )
            database.execSQL("CREATE INDEX temp.idx_archive_chat_remap ON archive_chat_remap (old_id)")
        }

        private fun assertAllChatsHaveJids(database: SQLiteDatabase) {
            val invalidChats =
                scalarCount(
                    database,
                    """
                    SELECT COUNT(*)
                    FROM src.chat AS c
                    LEFT JOIN temp.archive_jid_remap AS remap ON remap.old_id = c.jid_row_id
                    WHERE c.jid_row_id IS NULL OR remap.new_id IS NULL
                    """.trimIndent(),
                )
            if (invalidChats > 0) {
                throw IOException("Root chat rows reference missing JIDs: $invalidChats")
            }

            val unmappedChats =
                scalarCount(
                    database,
                    "SELECT COUNT(*) FROM temp.archive_chat_remap WHERE new_id IS NULL",
                )
            if (unmappedChats > 0) {
                throw IOException("Unable to map Root chat rows: $unmappedChats")
            }
        }

        /**
         * Root databases can keep message rows whose chat no longer exists (leftover system messages).
         * They cannot be shown anywhere, so [copyMessages] skips them and the caller reports the count.
         * A large share means a damaged or partial database: the export stops instead.
         */
        private fun countMessagesWithoutChat(database: SQLiteDatabase): Long {
            requireSourceTable(database, "message")
            val columns = sourceColumns(database, "message")
            if (!setOf("_id", "chat_row_id", "from_me", "timestamp").all { it in columns }) {
                throw IOException("Root message table is missing required columns")
            }

            val unmappedMessages =
                scalarCount(
                    database,
                    """
                    SELECT COUNT(*)
                    FROM src.message AS message
                    LEFT JOIN temp.archive_chat_remap AS chat_remap
                        ON chat_remap.old_id = message.chat_row_id
                    WHERE chat_remap.new_id IS NULL
                    """.trimIndent(),
                )
            val totalMessages = scalarCount(database, "SELECT COUNT(*) FROM src.message")
            if (unmappedMessages * 100 > totalMessages * MAX_MESSAGES_WITHOUT_CHAT_PERCENT) {
                throw IOException("Root message rows reference missing chats: $unmappedMessages of $totalMessages")
            }
            return unmappedMessages
        }

        private fun copyMessages(database: SQLiteDatabase) {
            val columns = sourceColumns(database, "message")
            val messageType = sourceExpression("message", "message_type", columns, "0")
            val textData = sourceExpression("message", "text_data", columns, "NULL")
            val keyId = sourceExpression("message", "key_id", columns, "NULL")
            val receivedTimestamp = sourceExpression("message", "received_timestamp", columns, "0")
            val receiptServerTimestamp = sourceExpression("message", "receipt_server_timestamp", columns, "0")
            val senderJidId = sourceExpression("message", "sender_jid_row_id", columns, "0")
            val senderJidJoin =
                if ("sender_jid_row_id" in columns) {
                    "LEFT JOIN temp.archive_jid_remap AS sender_jid ON sender_jid.old_id = message.sender_jid_row_id"
                } else {
                    ""
                }
            val mappedSenderJid =
                if ("sender_jid_row_id" in columns) {
                    "CASE WHEN $senderJidId IS NULL OR $senderJidId = 0 THEN 0 ELSE COALESCE(sender_jid.new_id, 0) END"
                } else {
                    "0"
                }

            database.execSQL(
                """
                INSERT INTO main.message (
                    _id, chat_row_id, from_me, sender_jid_row_id, timestamp, message_type,
                    text_data, key_id, received_timestamp, receipt_server_timestamp
                )
                SELECT
                    message."_id",
                    chat_remap.new_id,
                    message.from_me,
                    $mappedSenderJid,
                    message.timestamp,
                    COALESCE($messageType, 0),
                    $textData,
                    $keyId,
                    COALESCE($receivedTimestamp, 0),
                    COALESCE($receiptServerTimestamp, 0)
                FROM src.message AS message
                JOIN temp.archive_chat_remap AS chat_remap
                    ON chat_remap.old_id = message.chat_row_id
                $senderJidJoin
                """.trimIndent(),
            )
        }

        private fun copyMessageMedia(database: SQLiteDatabase) {
            if (!sourceTableExists(database, "message_media")) return
            val columns = sourceColumns(database, "message_media")
            if ("message_row_id" !in columns) {
                throw IOException("Root message_media table is missing message_row_id")
            }

            val messageColumns = sourceColumns(database, "message")
            val type = sourceExpression("source_message", "message_type", messageColumns, "0")
            val filePath = sourceExpression("media", "file_path", columns, "NULL")
            val mimeType =
                sourceExpression(
                    alias = "media",
                    column = "mime_type",
                    columns = columns,
                    fallback = "NULL",
                )
            val fileSize = sourceExpression("media", "file_size", columns, "0")
            val fileHash = sourceExpression("media", "file_hash", columns, "NULL")
            val mediaDuration = sourceExpression("media", "media_duration", columns, "NULL")

            database.execSQL(
                """
                INSERT OR REPLACE INTO main.message_media (
                    message_row_id, file_path, mime_type, file_size, file_hash, media_duration
                )
                SELECT
                    media.message_row_id,
                    $filePath,
                    CASE
                        WHEN $mimeType IS NULL AND $type = 20 THEN 'image/webp'
                        ELSE $mimeType
                    END,
                    COALESCE($fileSize, 0),
                    $fileHash,
                    $mediaDuration
                FROM src.message_media AS media
                JOIN main.message AS output_message ON output_message._id = media.message_row_id
                LEFT JOIN src.message AS source_message ON source_message._id = media.message_row_id
                """.trimIndent(),
            )
        }

        private fun copyRelatedTables(database: SQLiteDatabase): Long {
            val mappings =
                listOf(
                    RelatedTableMapping("jid_map", jidColumns = setOf("lid_row_id", "jid_row_id")),
                    RelatedTableMapping("addon_message_media", chatColumns = setOf("chat_row_id")),
                    RelatedTableMapping("message_system"),
                    RelatedTableMapping("message_system_chat_participant", jidColumns = setOf("user_jid_row_id")),
                    RelatedTableMapping("message_system_value_change"),
                    RelatedTableMapping("call_log", jidColumns = setOf("jid_row_id", "group_jid_row_id")),
                    RelatedTableMapping("call_log_participant_v3", jidColumns = setOf("jid_row_id")),
                )
            var unmappedJids =
                countUnmappedJids(
                    database,
                    "message",
                    setOf("sender_jid_row_id"),
                )

            mappings.forEach { mapping ->
                if (!sourceTableExists(database, mapping.tableName)) return@forEach
                val sourceColumns = sourceColumns(database, mapping.tableName)
                val destinationColumns = tableColumns(database, "main", mapping.tableName)
                val columns = destinationColumns.filter { it in sourceColumns }
                if (columns.isEmpty()) return@forEach

                val jidColumns = mapping.jidColumns.intersect(columns.toSet())
                unmappedJids += countUnmappedJids(database, mapping.tableName, jidColumns)
                copyRelatedTable(database, mapping, columns, jidColumns)
            }
            return unmappedJids
        }

        private fun copyRelatedTable(
            database: SQLiteDatabase,
            mapping: RelatedTableMapping,
            columns: List<String>,
            jidColumns: Set<String>,
        ) {
            val jidAliases = jidColumns.sorted().mapIndexed { index, column -> column to "jid_ref_$index" }.toMap()
            val joins =
                buildList {
                    jidAliases.forEach { (column, alias) ->
                        add(
                            "LEFT JOIN temp.archive_jid_remap AS $alias " +
                                "ON $alias.old_id = source.${quoteIdentifier(column)}",
                        )
                    }
                    if ("chat_row_id" in mapping.chatColumns && "chat_row_id" in columns) {
                        add(
                            "LEFT JOIN temp.archive_chat_remap AS chat_ref " +
                                "ON chat_ref.old_id = source.\"chat_row_id\"",
                        )
                    }
                }.joinToString("\n")
            val projections =
                columns.map { column ->
                    val sourceColumn = "source.${quoteIdentifier(column)}"
                    when {
                        column in jidAliases -> {
                            val alias = jidAliases.getValue(column)
                            "CASE WHEN $sourceColumn IS NULL THEN NULL " +
                                "WHEN $sourceColumn = 0 THEN 0 ELSE COALESCE($alias.new_id, 0) END"
                        }

                        column == "chat_row_id" && column in mapping.chatColumns ->
                            "CASE WHEN $sourceColumn IS NULL THEN NULL ELSE chat_ref.new_id END"

                        else -> sourceColumn
                    }
                }
            val messageFilter =
                if ("message_row_id" in columns) {
                    "WHERE EXISTS (SELECT 1 FROM main.message AS message WHERE message._id = source.message_row_id)"
                } else {
                    ""
                }

            database.execSQL(
                """
                INSERT OR REPLACE INTO main.${quoteIdentifier(mapping.tableName)} (
                    ${columns.joinToString(", ") { quoteIdentifier(it) }}
                )
                SELECT ${projections.joinToString(", ")}
                FROM src.${quoteIdentifier(mapping.tableName)} AS source
                $joins
                $messageFilter
                """.trimIndent(),
            )
        }

        private fun countUnmappedJids(
            database: SQLiteDatabase,
            tableName: String,
            columns: Set<String>,
        ): Long {
            val existingColumns = columns.intersect(sourceColumns(database, tableName))
            return existingColumns.sumOf { column ->
                scalarCount(
                    database,
                    """
                    SELECT COUNT(*)
                    FROM src.${quoteIdentifier(tableName)} AS source
                    LEFT JOIN temp.archive_jid_remap AS remap
                        ON remap.old_id = source.${quoteIdentifier(column)}
                    WHERE source.${quoteIdentifier(column)} IS NOT NULL
                        AND source.${quoteIdentifier(column)} != 0
                        AND remap.new_id IS NULL
                    """.trimIndent(),
                )
            }
        }

        private fun insertChatMetadata(
            database: SQLiteDatabase,
            exportTimestampMs: Long,
        ) {
            database.execSQL(
                """
                INSERT OR REPLACE INTO main.lite_chat_metadata (chat_id, import_timestamp)
                SELECT DISTINCT new_id, ?
                FROM temp.archive_chat_remap
                WHERE new_id IS NOT NULL
                """.trimIndent(),
                arrayOf(exportTimestampMs),
            )
        }

        private fun convertContacts(
            source: File?,
            destination: File,
        ) {
            SQLiteDatabase.openOrCreateDatabase(destination, null).use { database ->
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS wa_contacts (
                        _id INTEGER PRIMARY KEY,
                        jid TEXT UNIQUE,
                        display_name TEXT,
                        given_name TEXT,
                        number TEXT
                    )
                    """.trimIndent(),
                )
                if (source == null) return@use

                database.execSQL("ATTACH DATABASE ? AS src_wa", arrayOf(source.absolutePath))
                try {
                    if (!attachedTableExists(database, "src_wa", "wa_contacts")) {
                        throw IOException("Root contacts database is missing wa_contacts")
                    }
                    val columns = tableColumns(database, "src_wa", "wa_contacts")
                    if ("jid" !in columns) {
                        throw IOException("Root wa_contacts table is missing jid")
                    }

                    val targetColumns = listOf("jid", "display_name", "given_name", "number")
                    val projections =
                        targetColumns.map { column ->
                            if (column in columns) "source.${quoteIdentifier(column)}" else "NULL"
                        }
                    val orderBy = if ("_id" in columns) "ORDER BY source.\"_id\"" else ""

                    database.beginTransaction()
                    try {
                        database.execSQL(
                            """
                            INSERT OR IGNORE INTO main.wa_contacts (
                                ${targetColumns.joinToString(", ") { quoteIdentifier(it) }}
                            )
                            SELECT ${projections.joinToString(", ")}
                            FROM src_wa.wa_contacts AS source
                            WHERE source.jid IS NOT NULL
                            $orderBy
                            """.trimIndent(),
                        )
                        database.setTransactionSuccessful()
                    } finally {
                        database.endTransaction()
                    }
                } finally {
                    database.execSQL("DETACH DATABASE src_wa")
                }
            }
        }

        private fun requireDatabaseFile(
            file: File,
            description: String,
        ) {
            if (!file.isFile || file.length() == 0L) {
                throw IOException("$description is missing or empty")
            }
        }

        private fun requireSourceTable(
            database: SQLiteDatabase,
            tableName: String,
        ) {
            if (!sourceTableExists(database, tableName)) {
                throw IOException("Root message database is missing table $tableName")
            }
        }

        private fun sourceTableExists(
            database: SQLiteDatabase,
            tableName: String,
        ): Boolean = attachedTableExists(database, "src", tableName)

        private fun attachedTableExists(
            database: SQLiteDatabase,
            schema: String,
            tableName: String,
        ): Boolean =
            database.rawQuery(
                "SELECT 1 FROM $schema.sqlite_master WHERE type = 'table' AND name = ? LIMIT 1",
                arrayOf(tableName),
            ).use { it.moveToFirst() }

        private fun sourceColumns(
            database: SQLiteDatabase,
            tableName: String,
        ): Set<String> = tableColumns(database, "src", tableName)

        private fun tableColumns(
            database: SQLiteDatabase,
            schema: String,
            tableName: String,
        ): Set<String> =
            database.rawQuery("PRAGMA $schema.table_info(${quoteIdentifier(tableName)})", null).use { cursor ->
                buildSet {
                    while (cursor.moveToNext()) {
                        add(cursor.getString(cursor.getColumnIndexOrThrow("name")))
                    }
                }
            }

        private fun sourceExpression(
            alias: String,
            column: String,
            columns: Set<String>,
            fallback: String,
        ): String = if (column in columns) "$alias.${quoteIdentifier(column)}" else fallback

        private fun quoteIdentifier(identifier: String): String = "\"${identifier.replace("\"", "\"\"")}\""

        private data class RelatedTableMapping(
            val tableName: String,
            val jidColumns: Set<String> = emptySet(),
            val chatColumns: Set<String> = emptySet(),
        )

        private companion object {
            const val MAX_MESSAGES_WITHOUT_CHAT_PERCENT = 1L
        }
    }
