package it.luigiscialpi.chatstat.perf

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.luigiscialpi.chatstat.data.db.DatabaseProvider
import it.luigiscialpi.chatstat.data.db.dao.MessageDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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

    /**
     * C-10: getChatSenderStats contro le tre query legacy (variante OVER (ORDER BY timestamp, _id)).
     * Richiede SQLite >= 3.25 (Android 11+). Confronta la chat piu' grande, alcune chat e chatId.
     */
    @Test
    fun matchesLegacySenderQueries() {
        val arguments = InstrumentationRegistry.getArguments()
        val schemaArgument = arguments.getString("schema")
        val schemas = if (schemaArgument == null) arrayOf("root", "lite") else arrayOf(schemaArgument)
        val dataset = arguments.getString("dataset") ?: "S"
        val chatArgument = arguments.getString("chatId")

        for (schema in schemas) {
            withPerfDatabase(schema, dataset) { dao, database ->
                val chats = sampleChatIds(database) + largestChatId(database) + listOfNotNull(chatArgument?.toLong())
                for (chatId in chats.distinct()) {
                    for ((start, end) in timeFilters(database, chatId)) {
                        val actual = dao.getChatSenderStats(chatId, start, end)
                        assertEquals(
                            "$schema-$dataset chat=$chatId start=$start end=$end",
                            legacyStats(database, chatId, start, end),
                            LegacyStats(
                                senders = actual.senders.map { Triple(it.jid, it.displayName, it.count) },
                                starters = actual.starters.map { it.jid to it.count },
                                averageResponseTimeMs = actual.averageResponseTimeMs,
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun sampleChatIds(database: SQLiteDatabase): List<Long> =
        database.rawQuery("SELECT _id FROM chat ORDER BY _id", null).use { cursor ->
            val ids = mutableListOf<Long>()
            while (cursor.moveToNext()) ids.add(cursor.getLong(0))
            // Prime chat (gruppi), alcune 1-a-1 e le ultime (1 messaggio e vuota nei DB sintetici).
            ids.take(3) + ids.drop(39).take(3) + ids.takeLast(2)
        }

    private fun timeFilters(
        database: SQLiteDatabase,
        chatId: Long,
    ): List<Pair<Long?, Long?>> {
        val all = listOf<Pair<Long?, Long?>>(null to null)
        return database.rawQuery(
            "SELECT MIN(timestamp), MAX(timestamp) FROM message WHERE chat_row_id = ? AND timestamp > 0",
            arrayOf(chatId.toString()),
        ).use { cursor ->
            if (!cursor.moveToFirst() || cursor.isNull(0)) return@use all
            val low = cursor.getLong(0)
            val high = cursor.getLong(1)
            val third = (high - low) / 3
            all +
                listOf<Pair<Long?, Long?>>(
                    low + third to null,
                    null to high - third,
                    low + third to high - third,
                )
        }
    }

    private fun legacyStats(
        database: SQLiteDatabase,
        chatId: Long,
        start: Long?,
        end: Long?,
    ): LegacyStats {
        val args = mutableListOf(chatId.toString())
        var joinedFilter = ""
        var bareFilter = ""
        if (start != null) {
            joinedFilter += " AND m.timestamp >= ?"
            bareFilter += " AND timestamp >= ?"
            args.add(start.toString())
        }
        if (end != null) {
            joinedFilter += " AND m.timestamp <= ?"
            bareFilter += " AND timestamp <= ?"
            args.add(end.toString())
        }
        val queryArgs = args.toTypedArray()

        val sendersSql =
            """
                SELECT
                    CASE
                        WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
                        WHEN real_jid.raw_string IS NOT NULL THEN real_jid.raw_string
                        WHEN sender_jid.raw_string IS NOT NULL THEN sender_jid.raw_string
                        ELSE COALESCE(chat_jid.raw_string, 'unknown')
                    END AS canonical_jid,
                    CASE
                        WHEN m.from_me = 1 THEN 'Tu'
                        WHEN real_jid.raw_string IS NOT NULL THEN real_jid.raw_string
                        WHEN sender_jid.raw_string IS NOT NULL THEN sender_jid.raw_string
                        ELSE COALESCE(chat_jid.raw_string, 'Sconosciuto')
                    END AS sender_name,
                    COUNT(*) AS msg_count
                FROM message m
                LEFT JOIN jid sender_jid ON m.sender_jid_row_id = sender_jid._id AND m.sender_jid_row_id > 0
                LEFT JOIN jid_map jm ON jm.lid_row_id = sender_jid._id
                LEFT JOIN jid real_jid ON real_jid._id = jm.jid_row_id
                LEFT JOIN chat c ON m.chat_row_id = c._id
                LEFT JOIN jid chat_jid ON c.jid_row_id = chat_jid._id
                WHERE m.chat_row_id = ? AND m.message_type NOT IN (7, 15, 90)$joinedFilter
                GROUP BY canonical_jid
                ORDER BY msg_count DESC
            """.trimIndent()
        val startersSql =
            """
                SELECT
                    CASE
                        WHEN from_me = 1 THEN 'me@s.whatsapp.net'
                        WHEN real_jid IS NOT NULL THEN real_jid
                        WHEN sender_jid IS NOT NULL THEN sender_jid
                        ELSE COALESCE(chat_jid, 'unknown')
                    END AS starter_jid,
                    COUNT(*) AS starter_count
                FROM (
                    SELECT
                        m.from_me,
                        CASE WHEN m.sender_jid_row_id > 0 THEN sj.raw_string ELSE NULL END AS sender_jid,
                        CASE WHEN m.sender_jid_row_id > 0 THEN rj.raw_string ELSE NULL END AS real_jid,
                        cj.raw_string AS chat_jid,
                        m.timestamp,
                        LAG(m.timestamp) OVER (ORDER BY m.timestamp, m._id) AS prev_timestamp
                    FROM message m
                    LEFT JOIN jid sj ON m.sender_jid_row_id = sj._id AND m.sender_jid_row_id > 0
                    LEFT JOIN jid_map jm ON jm.lid_row_id = sj._id
                    LEFT JOIN jid rj ON rj._id = jm.jid_row_id
                    LEFT JOIN chat c ON m.chat_row_id = c._id
                    LEFT JOIN jid cj ON c.jid_row_id = cj._id
                    WHERE m.chat_row_id = ? AND m.message_type NOT IN (7, 15, 90) $bareFilter
                )
                WHERE prev_timestamp IS NULL
                   OR (timestamp - prev_timestamp) > 10800000
                GROUP BY starter_jid
                ORDER BY starter_count DESC
            """.trimIndent()
        val responseSql =
            """
                SELECT AVG(response_time) FROM (
                    SELECT
                        timestamp - LAG(timestamp) OVER (ORDER BY timestamp, _id) AS response_time,
                        from_me,
                        LAG(from_me) OVER (ORDER BY timestamp, _id) AS prev_from_me
                    FROM message
                    WHERE chat_row_id = ? AND message_type NOT IN (7, 15, 90)$bareFilter
                )
                WHERE prev_from_me IS NOT NULL AND from_me != prev_from_me
                  AND response_time > 0 AND response_time < 86400000
            """.trimIndent()

        val senders =
            database.rawQuery(sendersSql, queryArgs).use { cursor ->
                val rows = mutableListOf<Triple<String, String, Int>>()
                while (cursor.moveToNext()) {
                    val jid = cursor.getString(0)
                    // Il nome del gruppo "me" viene da una riga arbitraria: il repository mostra sempre "Tu".
                    val name = if (jid == "me@s.whatsapp.net") "Tu" else cursor.getString(1)
                    rows.add(Triple(jid, name, cursor.getInt(2)))
                }
                rows
            }
        val starters =
            database.rawQuery(startersSql, queryArgs).use { cursor ->
                val rows = mutableListOf<Pair<String, Int>>()
                while (cursor.moveToNext()) rows.add(cursor.getString(0) to cursor.getInt(1))
                rows
            }
        val average = database.rawQuery(responseSql, queryArgs).use { if (it.moveToFirst()) it.getLong(0) else 0L }
        return LegacyStats(senders, starters, average)
    }

    private fun measureQueries(
        dao: MessageDao,
        chatId: Long,
        tag: String,
    ) {
        PerfTrace.measure("getMessageCountBySender", tag) { dao.getMessageCountBySender(chatId) }
        PerfTrace.measure("getConversationStartersBySender", tag) { dao.getConversationStartersBySender(chatId) }
        PerfTrace.measure("getAverageResponseTime", tag) { dao.getAverageResponseTime(chatId) }
        PerfTrace.measure("getChatSenderStats", tag) { dao.getChatSenderStats(chatId) }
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

    private data class LegacyStats(
        val senders: List<Triple<String, String, Int>>,
        val starters: List<Pair<String, Int>>,
        val averageResponseTimeMs: Long,
    )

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
