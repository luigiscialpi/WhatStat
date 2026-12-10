package it.luigiscialpi.chatstat.perf

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.luigiscialpi.chatstat.data.db.DatabaseProvider
import it.luigiscialpi.chatstat.data.db.dao.MessageDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Fase 5, passo 5.0. Runner arguments (all optional):
 * - schema: root | lite (default: both)
 * - dataset: DB suffix, file ${schema}_${dataset}.db (default: L)
 * - chatId: chat to measure (default: the largest one)
 */
@RunWith(AndroidJUnit4::class)
class PhaseFivePerfTest {
    @Test
    fun measuresSlowChatQueriesOneAtATime() {
        forEachSelectedDatabase { dao, chatId, label ->
            measureQueries(dao, chatId, "$label-warmup")
            repeat(3) { iteration -> measureQueries(dao, chatId, "$label-r${iteration + 1}") }
        }
    }

    /**
     * Ablation of getSlowChatStats (5.0e). This replicates its parallel DAO work for ALL_TIME with an
     * empty cache; it does not call AnalyticsRepository, so name resolution and DataStore are excluded.
     */
    @Test
    fun measuresSlowChatStatsAblation() {
        forEachSelectedDatabase { dao, chatId, label ->
            runParallelParts(dao, chatId, withSenderQueries = true, withSenderEmojis = true)
            repeat(3) { iteration ->
                for (configuration in ABLATIONS) {
                    PerfTrace.measure("slowParts-${configuration.name}", "$label-r${iteration + 1}") {
                        runParallelParts(dao, chatId, configuration.senderQueries, configuration.senderEmojis)
                    }
                }
            }
        }
    }

    private fun measureQueries(
        dao: MessageDao,
        chatId: Long,
        tag: String,
    ) {
        PerfTrace.measure("getMessageCountBySender", tag) { dao.getMessageCountBySender(chatId) }
        PerfTrace.measure("getConversationStartersBySender", tag) { dao.getConversationStartersBySender(chatId) }
        PerfTrace.measure("getAverageResponseTime", tag) { dao.getAverageResponseTime(chatId) }
        PerfTrace.measure("getEmojiStatsBySender", tag) { dao.getEmojiStatsBySender(chatId) }
        PerfTrace.measure("getLongestMessage", tag) { dao.getLongestMessage(chatId) }
        PerfTrace.measure("getMessageCountForChat", tag) { dao.getMessageCountForChat(chatId) }
        PerfTrace.measure("getAverageMessageLength", tag) { dao.getAverageMessageLength(chatId) }
    }

    private fun runParallelParts(
        dao: MessageDao,
        chatId: Long,
        withSenderQueries: Boolean,
        withSenderEmojis: Boolean,
    ) {
        runBlocking(Dispatchers.IO) {
            val words = async { dao.buildLexicalDeltaStream(chatId = chatId) }
            val stickers = async { dao.getTopStickers(chatId = chatId, limit = 50) }
            val longest = async { dao.getLongestMessage(chatId) }
            val senders = async { if (withSenderQueries) dao.getMessageCountBySender(chatId) else emptyList() }
            val starters = async { if (withSenderQueries) dao.getConversationStartersBySender(chatId) else emptyList() }
            val response = async { if (withSenderQueries) dao.getAverageResponseTime(chatId) else 0L }
            val emojis = async { if (withSenderEmojis) dao.getEmojiStatsBySender(chatId) else emptyList() }
            words.await()
            stickers.await()
            longest.await()
            senders.await()
            starters.await()
            response.await()
            emojis.await()
        }
    }

    private fun forEachSelectedDatabase(block: (MessageDao, Long, String) -> Unit) {
        val arguments = InstrumentationRegistry.getArguments()
        val schemaArgument = arguments.getString("schema")
        val schemas = if (schemaArgument == null) arrayOf("root", "lite") else arrayOf(schemaArgument)
        val dataset = arguments.getString("dataset") ?: "L"
        val chatArgument = arguments.getString("chatId")

        for (schema in schemas) {
            withPerfDatabase(schema, dataset) { dao, database ->
                val chatId = chatArgument?.toLong() ?: largestChatId(database)
                block(dao, chatId, "$schema-$dataset-chat$chatId")
            }
        }
    }

    private fun largestChatId(database: SQLiteDatabase): Long =
        database.rawQuery(
            "SELECT chat_row_id FROM message GROUP BY chat_row_id ORDER BY COUNT(*) DESC, chat_row_id LIMIT 1",
            null,
        ).use { cursor ->
            assertTrue("Empty message table", cursor.moveToFirst())
            cursor.getLong(0)
        }

    private fun withPerfDatabase(
        schema: String,
        dataset: String,
        block: (MessageDao, SQLiteDatabase) -> Unit,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val externalFile = File(requireNotNull(context.getExternalFilesDir("perf")), "${schema}_$dataset.db")
        val internalFile = File(context.cacheDir, "perf/${schema}_$dataset-p5.db")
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
            database.execSQL(
                "CREATE INDEX IF NOT EXISTS idx_message_cover_chat " +
                    "ON message (chat_row_id, timestamp, message_type, from_me, sender_jid_row_id)",
            )
            block(MessageDao(PerfDatabaseProvider(database)), database)
        } finally {
            database.close()
            internalFile.delete()
            File(internalFile.path + "-wal").delete()
            File(internalFile.path + "-shm").delete()
        }
    }

    private class PerfDatabaseProvider(
        private val database: SQLiteDatabase,
    ) : DatabaseProvider {
        override fun getMsgDb(): SQLiteDatabase = database

        override fun getWaDb(): SQLiteDatabase? = null

        override fun isOpen(): Boolean = database.isOpen
    }

    private class Ablation(
        val name: String,
        val senderQueries: Boolean,
        val senderEmojis: Boolean,
    )

    private companion object {
        val ABLATIONS =
            listOf(
                Ablation("full", senderQueries = true, senderEmojis = true),
                Ablation("noSenderQueries", senderQueries = false, senderEmojis = true),
                Ablation("noSenderEmojis", senderQueries = true, senderEmojis = false),
                Ablation("neither", senderQueries = false, senderEmojis = false),
            )
    }
}
