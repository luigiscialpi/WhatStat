package it.luigiscialpi.chatstat.perf

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.luigiscialpi.chatstat.data.db.DatabaseProvider
import it.luigiscialpi.chatstat.data.db.dao.MessageDao
import it.luigiscialpi.chatstat.data.db.model.LinkStat
import it.luigiscialpi.chatstat.data.db.model.MediaStat
import it.luigiscialpi.chatstat.data.db.model.MediaTypeStat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.regex.Pattern

@RunWith(AndroidJUnit4::class)
class PhaseFourPerfTest {
    @Test
    fun globalMediaQueriesMatchLegacyOnSmallDatabases() {
        for (schema in arrayOf("root", "lite")) {
            withPerfDatabase(schema, "S") { dao, database ->
                for (includeStickers in listOf(false, true)) {
                    assertEquals(
                        legacyMediaCount(database, includeStickers),
                        dao.getMediaCount(includeStickers = includeStickers),
                    )
                    assertEquals(
                        legacyLinkStats(database, null, includeStickers).toSet(),
                        dao.getLinkStats(includeStickers = includeStickers).toSet(),
                    )
                }
            }
        }
    }

    @Test
    fun recordsPhaseFourBaselineAndParityOnSmallDatabases() {
        for (schema in arrayOf("root", "lite")) {
            withPerfDatabase(schema, "S") { dao, database ->
                assertAddonMediaQueryUsesIndex(database)
                val smallChatId = smallMediaChatId(database)
                val largeChatId = largestChatId(database)

                assertPhaseFourParity(dao, database, smallChatId, largeChatId)

                assertTrue("Expected media count > 0 on $schema S", dao.getMediaCount(includeStickers = false) > 0)
                assertTrue(
                    "Expected media files on small chat #$smallChatId ($schema S)",
                    dao.getMediaFiles(chatId = smallChatId, includeStickers = false).isNotEmpty(),
                )
                assertTrue(
                    "Expected media stats on large chat #$largeChatId ($schema S)",
                    dao.getMediaStats(chatId = largeChatId, includeStickers = false).isNotEmpty(),
                )
                assertTrue(
                    "Expected link stats on $schema S",
                    dao.getLinkStats(includeStickers = false).isNotEmpty(),
                )
                assertTrue(
                    "Expected sender link stats on large chat #$largeChatId ($schema S)",
                    dao.getLinkStatsBySender(chatId = largeChatId, includeStickers = false).isNotEmpty(),
                )

                val wordResults = dao.searchWordFrequency("ciao", isExactMatch = true)
                assertTrue("Expected word search hits on $schema S", wordResults.isNotEmpty())
                val firstJid = wordResults.first().jid
                val messages = dao.searchWordMessages("ciao", senderJid = firstJid, isExactMatch = true)
                assertTrue("Expected message previews for $firstJid on $schema S", messages.isNotEmpty())
            }
        }
    }

    @Test
    fun measuresPhaseFourMediaQueriesOnLargeDatabases() {
        val arguments = InstrumentationRegistry.getArguments()
        val schemaArgument = arguments.getString("schema")
        val schemas = if (schemaArgument == null) arrayOf("root", "lite") else arrayOf(schemaArgument)
        val runLabelArgument = arguments.getString("runLabel")
        val labelSuffix = if (runLabelArgument == null) "" else "-$runLabelArgument"

        for (schema in schemas) {
            withPerfDatabase(schema, "L") { dao, database ->
                assertAddonMediaQueryUsesIndex(database)
                val smallChatId = smallMediaChatId(database)
                val largeChatId = largestChatId(database)
                val label = "$schema-L$labelSuffix"

                // Warmup once before timing runs
                dao.getMediaFiles(chatId = smallChatId, includeStickers = false)
                dao.getMediaStats(chatId = smallChatId, includeStickers = false)
                dao.getMediaCount(includeStickers = false)
                dao.getLinkStats(includeStickers = false)
                dao.getLinkStatsBySender(chatId = smallChatId, includeStickers = false)
                repeat(3) { iteration ->
                    val runTag = "$label-r${iteration + 1}"
                    PerfTrace.measure("getMediaFilesSmall", runTag) {
                        assertTrue(dao.getMediaFiles(chatId = smallChatId, includeStickers = false).isNotEmpty())
                    }
                    PerfTrace.measure("getMediaFilesLarge", runTag) {
                        assertTrue(dao.getMediaFiles(chatId = largeChatId, includeStickers = false).isNotEmpty())
                    }
                    PerfTrace.measure("getMediaStatsSmall", runTag) {
                        assertTrue(dao.getMediaStats(chatId = smallChatId, includeStickers = false).isNotEmpty())
                    }
                    PerfTrace.measure("getMediaStatsLarge", runTag) {
                        assertTrue(dao.getMediaStats(chatId = largeChatId, includeStickers = false).isNotEmpty())
                    }
                    PerfTrace.measure("getMediaCountGlobal", runTag) {
                        assertTrue(dao.getMediaCount(includeStickers = false) > 0)
                    }
                    PerfTrace.measure("getLinkStatsGlobal", runTag) {
                        assertTrue(dao.getLinkStats(includeStickers = false).isNotEmpty())
                    }
                    PerfTrace.measure("getLinkStatsBySenderSmall", runTag) {
                        assertTrue(dao.getLinkStatsBySender(chatId = smallChatId, includeStickers = false).isNotEmpty())
                    }
                    PerfTrace.measure("getLinkStatsBySenderLarge", runTag) {
                        assertTrue(dao.getLinkStatsBySender(chatId = largeChatId, includeStickers = false).isNotEmpty())
                    }
                }
            }
        }
    }

    private fun smallMediaChatId(database: SQLiteDatabase): Long =
        database.rawQuery(
            """
            SELECT m.chat_row_id, COUNT(*) AS total
            FROM message m
            WHERE m.message_type IN (1, 2, 3, 9, 20)
            GROUP BY m.chat_row_id
            HAVING total >= 5
            ORDER BY total ASC, m.chat_row_id ASC
            LIMIT 1
            """.trimIndent(),
            null,
        ).use { cursor ->
            assertTrue("No small media chat found", cursor.moveToFirst())
            cursor.getLong(0)
        }

    private fun assertPhaseFourParity(
        dao: MessageDao,
        database: SQLiteDatabase,
        smallChatId: Long,
        largeChatId: Long,
    ) {
        val durationExpr =
            if (hasColumn(database, "message_media", "media_duration")) {
                "media_duration"
            } else {
                "NULL AS media_duration"
            }
        val legacyMediaFiles =
            """
            WITH all_media AS (
                SELECT message_row_id, file_path, mime_type, $durationExpr FROM message_media
                UNION ALL
                SELECT message_row_id, file_path, mime_type, NULL FROM addon_message_media
            )
            SELECT mm.file_path, CASE
                WHEN mm.mime_type IS NOT NULL THEN mm.mime_type
                WHEN m.message_type = 1 THEN 'image/jpeg'
                WHEN m.message_type = 2 THEN 'audio/ogg'
                WHEN m.message_type IN (3, 13) THEN 'video/mp4'
                ELSE 'application/octet-stream'
            END AS mime_type, m.timestamp, mm.message_row_id, mm.media_duration
            FROM message m JOIN all_media mm ON m._id = mm.message_row_id
            WHERE m.chat_row_id = ? AND m.message_type != 7 AND m.message_type != 20
              AND (mm.mime_type LIKE 'image/%' OR mm.mime_type LIKE 'video/%' OR mm.mime_type LIKE 'audio/%'
                   OR (mm.mime_type IS NULL AND m.message_type IN (1, 2, 3, 13)))
            ORDER BY m.timestamp DESC
            """.trimIndent()

        for (chatId in listOf(smallChatId, largeChatId)) {
            for (includeStickers in listOf(false, true)) {
                val expectedFiles =
                    database.rawQuery(
                        legacyMediaFiles.replace(
                            "AND m.message_type != 20",
                            if (includeStickers) "" else "AND m.message_type != 20",
                        ).replace(
                            "OR (mm.mime_type IS NULL AND m.message_type IN (1, 2, 3, 13)))",
                            "OR (mm.mime_type IS NULL AND m.message_type IN (1, 2, 3, 13))" +
                                (if (includeStickers) " OR m.message_type = 20" else "") + ")",
                        ),
                        arrayOf(chatId.toString()),
                    ).use { cursor ->
                        buildList {
                            while (cursor.moveToNext()) {
                                add(
                                    MediaStat(
                                        filePath = cursor.getString(0) ?: "",
                                        mimeType = cursor.getString(1) ?: "",
                                        timestamp = cursor.getLong(2),
                                        messageRowId = cursor.getLong(3),
                                        mediaDuration = if (cursor.isNull(4)) 0L else cursor.getLong(4),
                                    ),
                                )
                            }
                        }
                    }
                val actualFiles = dao.getMediaFiles(chatId = chatId, includeStickers = includeStickers)
                val mediaOrdering =
                    compareBy<MediaStat> { it.filePath }
                        .thenBy { it.mimeType }
                        .thenBy { it.timestamp }
                        .thenBy { it.messageRowId }
                        .thenBy { it.mediaDuration }
                assertEquals(expectedFiles.sortedWith(mediaOrdering), actualFiles.sortedWith(mediaOrdering))

                val expectedStats = legacyMediaStats(database, chatId, includeStickers)
                assertEquals(
                    expectedStats.sortedBy { it.mimeType },
                    dao.getMediaStats(chatId, includeStickers = includeStickers).sortedBy { it.mimeType },
                )
                assertEquals(
                    legacyMediaCount(database, includeStickers),
                    dao.getMediaCount(includeStickers = includeStickers),
                )

                assertEquals(
                    legacyLinkStats(database, null, includeStickers).toSet(),
                    dao.getLinkStats(includeStickers = includeStickers).toSet(),
                )
                for (senderChatId in listOf(smallChatId, largeChatId)) {
                    assertEquals(
                        legacyLinkStatsBySender(database, senderChatId, includeStickers).toSet(),
                        dao.getLinkStatsBySender(senderChatId, includeStickers = includeStickers).toSet(),
                    )
                }
            }
        }
    }

    private fun legacyMediaStats(
        database: SQLiteDatabase,
        chatId: Long,
        includeStickers: Boolean,
    ): List<MediaTypeStat> {
        val stickerFilter = if (includeStickers) "" else "AND m.message_type != 20"
        val sql =
            """
            WITH all_media AS (
                SELECT message_row_id, mime_type, file_size FROM message_media
                UNION ALL
                SELECT message_row_id, mime_type, file_size FROM addon_message_media
            )
            SELECT CASE
                WHEN mm.mime_type IS NOT NULL THEN mm.mime_type
                WHEN m.message_type = 1 THEN 'image/jpeg'
                WHEN m.message_type = 2 THEN 'audio/ogg'
                WHEN m.message_type IN (3, 13) THEN 'video/mp4'
                ELSE 'unknown'
            END AS mime_type, COUNT(*), COALESCE(SUM(mm.file_size), 0)
            FROM message m JOIN all_media mm ON m._id = mm.message_row_id
            WHERE m.chat_row_id = ? AND m.message_type != 7 $stickerFilter
            GROUP BY CASE
                WHEN mm.mime_type IS NOT NULL THEN mm.mime_type
                WHEN m.message_type = 1 THEN 'image/jpeg'
                WHEN m.message_type = 2 THEN 'audio/ogg'
                WHEN m.message_type IN (3, 13) THEN 'video/mp4'
                ELSE 'unknown'
            END
            ORDER BY COUNT(*) DESC
            """.trimIndent()
        return database.rawQuery(sql, arrayOf(chatId.toString())).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(MediaTypeStat(cursor.getString(0), cursor.getInt(1), cursor.getLong(2)))
            }
        }
    }

    private fun legacyMediaCount(
        database: SQLiteDatabase,
        includeStickers: Boolean,
    ): Int {
        val stickerFilter = if (includeStickers) "" else "AND m.message_type != 20"
        val sql =
            """
            WITH all_media AS (
                SELECT message_row_id FROM message_media
                UNION ALL
                SELECT message_row_id FROM addon_message_media
            )
            SELECT COUNT(*) FROM message m JOIN all_media mm ON m._id = mm.message_row_id
            WHERE m.message_type != 7 $stickerFilter
            """.trimIndent()
        return database.rawQuery(sql, null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    private fun legacyLinkStats(
        database: SQLiteDatabase,
        chatId: Long?,
        includeStickers: Boolean,
    ): List<LinkStat> {
        val conditions = mutableListOf("m.message_type != 7")
        val args = mutableListOf<String>()
        if (chatId != null) {
            conditions.add("m.chat_row_id = ?")
            args.add(chatId.toString())
        }
        val stickerFilter = if (includeStickers) "" else "AND m.message_type != 20"
        val stickerCase = if (includeStickers) "OR m.message_type = 20" else ""
        val sql =
            """
            WITH all_media AS (
                SELECT message_row_id, mime_type FROM message_media
                UNION ALL
                SELECT message_row_id, mime_type FROM addon_message_media
            )
            SELECT j.raw_string, j.raw_string,
                COUNT(DISTINCT CASE WHEN m.text_data LIKE 'http%' OR m.text_data LIKE 'https%' THEN m._id END) AS total_links,
                COUNT(DISTINCT CASE WHEN mm.mime_type LIKE 'image/%' OR mm.mime_type LIKE 'video/%'
                    OR mm.mime_type LIKE 'audio/%' OR (mm.mime_type IS NULL AND m.message_type IN (1, 2, 3, 13))
                    $stickerCase THEN m._id END) AS media_count,
                c._id AS chat_id
            FROM message m
            JOIN chat c ON m.chat_row_id = c._id
            JOIN jid j ON c.jid_row_id = j._id
            LEFT JOIN all_media mm ON m._id = mm.message_row_id $stickerFilter
            WHERE ${conditions.joinToString(" AND ")}
            GROUP BY c._id HAVING COUNT(DISTINCT CASE
                WHEN m.text_data LIKE 'http%' OR m.text_data LIKE 'https%' THEN m._id END) > 0
                OR COUNT(DISTINCT CASE WHEN mm.mime_type LIKE 'image/%' OR mm.mime_type LIKE 'video/%'
                    OR mm.mime_type LIKE 'audio/%' OR (mm.mime_type IS NULL AND m.message_type IN (1, 2, 3, 13))
                    $stickerCase THEN m._id END) > 0
            ORDER BY total_links + media_count DESC LIMIT 20
            """.trimIndent()
        return database.rawQuery(sql, args.toTypedArray()).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        LinkStat(
                            cursor.getString(0),
                            cursor.getString(1),
                            cursor.getInt(2),
                            cursor.getInt(3),
                            chatId = cursor.getLong(4),
                        ),
                    )
                }
            }
        }
    }

    private fun legacyLinkStatsBySender(
        database: SQLiteDatabase,
        chatId: Long,
        includeStickers: Boolean,
    ): List<LinkStat> {
        val stickerFilter = if (includeStickers) "" else "AND m.message_type != 20"
        val stickerCase = if (includeStickers) "OR m.message_type = 20" else ""
        val senderExpression =
            "CASE WHEN m.from_me = 1 THEN 'me@s.whatsapp.net' " +
                "WHEN sender_jid.raw_string IS NOT NULL THEN sender_jid.raw_string " +
                "ELSE COALESCE(chat_jid.raw_string, 'other@s.whatsapp.net') END"
        val mediaExpression =
            "mm.mime_type LIKE 'image/%' OR mm.mime_type LIKE 'video/%' OR mm.mime_type LIKE 'audio/%' " +
                "OR (mm.mime_type IS NULL AND m.message_type IN (1, 2, 3, 13)) $stickerCase"
        val sql =
            """
            WITH all_media AS (
                SELECT message_row_id, mime_type FROM message_media
                UNION ALL
                SELECT message_row_id, mime_type FROM addon_message_media
            )
            SELECT
                $senderExpression AS sender_jid,
                CASE
                    WHEN m.from_me = 1 THEN 'Tu'
                    WHEN sender_jid.raw_string IS NOT NULL THEN sender_jid.raw_string
                    ELSE chat_jid.raw_string
                END AS sender_name,
                COUNT(DISTINCT CASE WHEN m.text_data LIKE 'http%' OR m.text_data LIKE 'https%' THEN m._id END) AS total_links,
                COUNT(DISTINCT CASE WHEN $mediaExpression THEN m._id END) AS media_count
            FROM message m
            LEFT JOIN jid sender_jid ON m.sender_jid_row_id = sender_jid._id AND m.sender_jid_row_id > 0
            LEFT JOIN chat c ON m.chat_row_id = c._id
            LEFT JOIN jid chat_jid ON c.jid_row_id = chat_jid._id
            LEFT JOIN all_media mm ON m._id = mm.message_row_id $stickerFilter
            WHERE m.chat_row_id = ? AND m.message_type != 7
            GROUP BY m.from_me, $senderExpression
            HAVING total_links > 0 OR media_count > 0
            ORDER BY total_links + media_count DESC
            """.trimIndent()
        return database.rawQuery(sql, arrayOf(chatId.toString())).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(LinkStat(cursor.getString(0), cursor.getString(1), cursor.getInt(2), cursor.getInt(3)))
                }
            }
        }
    }

    private fun hasColumn(
        database: SQLiteDatabase,
        tableName: String,
        columnName: String,
    ): Boolean =
        database.rawQuery("PRAGMA table_info($tableName)", null).use { cursor ->
            val nameIndex = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (cursor.getString(nameIndex) == columnName) return@use true
            }
            false
        }

    private fun largestChatId(database: SQLiteDatabase): Long =
        database.rawQuery(
            """
            SELECT m.chat_row_id, COUNT(*) AS total
            FROM message m
            JOIN chat c ON m.chat_row_id = c._id
            JOIN jid j ON c.jid_row_id = j._id
            WHERE m.message_type NOT IN (7, 15, 90)
            GROUP BY m.chat_row_id
            ORDER BY total DESC
            LIMIT 1
            """.trimIndent(),
            null,
        ).use { cursor ->
            assertTrue("No nonempty chats", cursor.moveToFirst())
            cursor.getLong(0)
        }

    private fun withPerfDatabase(
        schema: String,
        dataset: String,
        block: (MessageDao, SQLiteDatabase) -> Unit,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val externalFile = File(requireNotNull(context.getExternalFilesDir("perf")), "${schema}_$dataset.db")
        val internalFile = File(context.cacheDir, "perf/${schema}_$dataset-p4.db")
        assertTrue("Missing ${externalFile.name}; push it to ${externalFile.parent}", externalFile.isFile)
        internalFile.parentFile?.mkdirs()
        externalFile.copyTo(internalFile, overwrite = true)

        val database =
            SQLiteDatabase.openDatabase(
                internalFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            )

        try {
            database.execSQL("CREATE INDEX IF NOT EXISTS idx_addon_media_row ON addon_message_media (message_row_id)")
            block(MessageDao(PerfDatabaseProvider(database)), database)
        } finally {
            database.close()
            internalFile.delete()
            File(internalFile.path + "-wal").delete()
            File(internalFile.path + "-shm").delete()
        }
    }

    private fun assertAddonMediaQueryUsesIndex(database: SQLiteDatabase) {
        val details =
            database.rawQuery(
                "EXPLAIN QUERY PLAN SELECT m._id FROM message m JOIN addon_message_media mm " +
                    "ON m._id = mm.message_row_id WHERE m.chat_row_id = 1 ORDER BY m.timestamp DESC",
                null,
            ).use { cursor ->
                buildString {
                    while (cursor.moveToNext()) append(cursor.getString(3)).append('\n')
                }
            }
        assertTrue("Expected idx_addon_media_row in plan:\n$details", Pattern.compile("idx_addon_media_row").matcher(details).find())
    }

    private class PerfDatabaseProvider(
        private val database: SQLiteDatabase,
    ) : DatabaseProvider {
        override fun getMsgDb(): SQLiteDatabase = database

        override fun getWaDb(): SQLiteDatabase? = null

        override fun isOpen(): Boolean = database.isOpen
    }
}
