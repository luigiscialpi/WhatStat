package it.luigiscialpi.chatstat.perf

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.luigiscialpi.chatstat.data.db.DatabaseProvider
import it.luigiscialpi.chatstat.data.db.dao.MessageDao
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PhaseFourPerfTest {
    @Test
    fun recordsPhaseFourBaselineAndParityOnSmallDatabases() {
        for (schema in arrayOf("root", "lite")) {
            withPerfDatabase(schema, "S") { dao, database ->
                val smallChatId = smallMediaChatId(database)
                val largeChatId = largestChatId(database)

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
    fun measuresPhaseFourMediaAndWordSearchOnLargeDatabases() {
        val arguments = InstrumentationRegistry.getArguments()
        val schemaArgument = arguments.getString("schema")
        val schemas = if (schemaArgument == null) arrayOf("root", "lite") else arrayOf(schemaArgument)
        val runLabelArgument = arguments.getString("runLabel")
        val labelSuffix = if (runLabelArgument == null) "" else "-$runLabelArgument"

        for (schema in schemas) {
            withPerfDatabase(schema, "L") { dao, database ->
                val smallChatId = smallMediaChatId(database)
                val largeChatId = largestChatId(database)
                val label = "$schema-L$labelSuffix"

                // Warmup once before timing runs
                dao.getMediaFiles(chatId = smallChatId, includeStickers = false)
                dao.getMediaStats(chatId = smallChatId, includeStickers = false)
                dao.getMediaCount(includeStickers = false)
                dao.getLinkStats(includeStickers = false)
                dao.getLinkStatsBySender(chatId = smallChatId, includeStickers = false)
                dao.searchWordFrequency("ciao", isExactMatch = false)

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
                    PerfTrace.measure("searchWordSubstrGlobal", runTag) {
                        assertTrue(dao.searchWordFrequency("ciao", isExactMatch = false).isNotEmpty())
                    }
                    PerfTrace.measure("searchWordExactGlobal", runTag) {
                        assertTrue(dao.searchWordFrequency("ciao", isExactMatch = true).isNotEmpty())
                    }
                    PerfTrace.measure("searchWordExactLargeChat", runTag) {
                        assertTrue(dao.searchWordFrequency("ciao", chatId = largeChatId, isExactMatch = true).isNotEmpty())
                    }
                    PerfTrace.measure("searchWordRareGlobal", runTag) {
                        assertEquals(dao.searchWordFrequency("parola00001", isExactMatch = false).size >= 0, true)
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
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            )

        try {
            block(MessageDao(PerfDatabaseProvider(database)), database)
        } finally {
            database.close()
            internalFile.delete()
        }
    }

    private class PerfDatabaseProvider(
        private val database: SQLiteDatabase,
    ) : DatabaseProvider {
        override fun getMsgDb(): SQLiteDatabase = database

        override fun getWaDb(): SQLiteDatabase? = null

        override fun isOpen(): Boolean = database.isOpen
    }
}
