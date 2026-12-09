package it.luigiscialpi.chatstat.perf

import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.luigiscialpi.chatstat.data.cache.CacheManager
import it.luigiscialpi.chatstat.data.db.ActiveDatabaseProvider
import it.luigiscialpi.chatstat.data.db.DatabaseProvider
import it.luigiscialpi.chatstat.data.db.WhatsAppDatabase
import it.luigiscialpi.chatstat.data.db.dao.ChatDao
import it.luigiscialpi.chatstat.data.db.dao.ContactDao
import it.luigiscialpi.chatstat.data.db.dao.MessageDao
import it.luigiscialpi.chatstat.data.db.model.DayCount
import it.luigiscialpi.chatstat.data.db.model.DayOfMonthCount
import it.luigiscialpi.chatstat.data.db.model.EmojiStat
import it.luigiscialpi.chatstat.data.db.model.HourlyCount
import it.luigiscialpi.chatstat.data.db.model.MonthOfYearCount
import it.luigiscialpi.chatstat.data.db.model.MonthlyCount
import it.luigiscialpi.chatstat.data.db.model.SenderStat
import it.luigiscialpi.chatstat.data.db.model.TimeRange
import it.luigiscialpi.chatstat.data.db.model.UserEmojiStat
import it.luigiscialpi.chatstat.data.db.model.YearTrendCount
import it.luigiscialpi.chatstat.data.lite.LiteDatabase
import it.luigiscialpi.chatstat.data.lite.LiteDbWriter
import it.luigiscialpi.chatstat.data.lite.LiteMediaManager
import it.luigiscialpi.chatstat.data.lite.LiteModeManager
import it.luigiscialpi.chatstat.data.lite.TextChatParser
import it.luigiscialpi.chatstat.data.repository.AnalyticsRepository
import it.luigiscialpi.chatstat.data.root.FileExtractor
import it.luigiscialpi.chatstat.data.root.RootManager
import it.luigiscialpi.chatstat.domain.activity.ActivityAggregates
import it.luigiscialpi.chatstat.domain.activity.ActivitySenderCount
import it.luigiscialpi.chatstat.domain.lexical.EmojiExtractor
import it.luigiscialpi.chatstat.domain.lexical.LexicalRanking
import it.luigiscialpi.chatstat.telemetry.InstallationIdRepository
import it.luigiscialpi.chatstat.telemetry.TelemetryPrefsStore
import it.luigiscialpi.chatstat.telemetry.TelemetryRepository
import it.luigiscialpi.chatstat.ui.state.FilterStateHolder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.LinkedHashMap
import java.util.concurrent.CancellationException

@RunWith(AndroidJUnit4::class)
class MessageDaoPerfTest {
    @Test
    fun measuresCurrentDaoMethodsOnMediumAndLargeDatabases() {
        val arguments = InstrumentationRegistry.getArguments()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val externalPerfDir = requireNotNull(context.getExternalFilesDir("perf"))
        val internalPerfDir = File(context.cacheDir, "perf").apply { mkdirs() }
        val schemaArgument = arguments.getString("schema")
        val datasetArgument = arguments.getString("dataset")
        val schemas = if (schemaArgument == null) arrayOf("root", "lite") else arrayOf(schemaArgument)
        val datasets = if (datasetArgument == null) arrayOf("M", "L") else arrayOf(datasetArgument)
        val lexicalOnly = arguments.getString("lexicalOnly") == "true"
        val workerLimitArgument = arguments.getString("workerLimit")
        val lexicalWorkerLimit = if (workerLimitArgument == null) null else Integer.parseInt(workerLimitArgument)
        val runLabel = arguments.getString("runLabel")

        for (schema in schemas) {
            for (dataset in datasets) {
                measureDatabase(
                    externalFile = File(externalPerfDir, "${schema}_$dataset.db"),
                    internalFile = File(internalPerfDir, "${schema}_$dataset.db"),
                    schema = schema,
                    dataset = dataset,
                    lexicalOnly = lexicalOnly,
                    lexicalWorkerLimit = lexicalWorkerLimit,
                    runLabel = runLabel,
                )
            }
        }
    }

    @Test
    fun usesCoveringActivityIndexesOnSmallDatabases() {
        for (schema in arrayOf("root", "lite")) {
            withPerformanceDatabaseAndDatabase(schema, "S", addCoveringActivityIndexes = true) { _, database ->
                val globalPlan =
                    queryPlan(
                        database,
                        "SELECT timestamp, from_me, sender_jid_row_id, chat_row_id FROM message " +
                            "WHERE message_type NOT IN (7, 15, 90) ORDER BY timestamp",
                    )
                val chatPlan =
                    queryPlan(
                        database,
                        "SELECT timestamp, from_me, sender_jid_row_id, chat_row_id FROM message " +
                            "WHERE message_type NOT IN (7, 15, 90) AND chat_row_id = ? ORDER BY timestamp",
                        arrayOf("1"),
                    )

                assertTrue(
                    "Global activity query must use its covering index: $globalPlan",
                    containsLiteral(globalPlan, "USING COVERING INDEX idx_message_cover_global"),
                )
                assertTrue(
                    "Chat activity query must use its covering index: $chatPlan",
                    containsLiteral(chatPlan, "USING COVERING INDEX idx_message_cover_chat"),
                )
            }
        }
    }

    @Test
    fun measuresAggregatedActivityOnMediumAndLargeDatabases() {
        for (schema in arrayOf("root", "lite")) {
            for (dataset in arrayOf("M", "L")) {
                withPerformanceDatabaseAndDatabase(schema, dataset, addCoveringActivityIndexes = true) { dao, database ->
                    val chatId = largestChatId(database)
                    dao.getActivityAggregates(null, null, null)
                    dao.getActivityAggregates(chatId, null, null)

                    repeat(3) { iteration ->
                        val label = "$schema-$dataset-${iteration + 1}"
                        PerfTrace.measure("aggregatedActivityGlobal", label) {
                            assertTrue(dao.getActivityAggregates(null, null, null).hourly.isNotEmpty())
                        }
                        PerfTrace.measure("aggregatedActivityChat", label) {
                            assertTrue(dao.getActivityAggregates(chatId, null, null).hourly.isNotEmpty())
                        }
                    }
                }
            }
        }
    }

    @Test
    fun measuresRepositoryEndToEndOnLargeRootDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val externalPerfDir = requireNotNull(context.getExternalFilesDir("perf"))
        val externalFile = File(externalPerfDir, "root_L.db")
        assertTrue("Missing ${externalFile.name}; push it to ${externalFile.parent}", externalFile.isFile)

        val internalFile = File(context.cacheDir, "perf/root_L-c2.db")
        internalFile.parentFile?.mkdirs()
        externalFile.copyTo(internalFile, overwrite = true)

        val telemetryPrefsStore = TelemetryPrefsStore(context)
        val installationIdRepository = InstallationIdRepository(context, telemetryPrefsStore)
        val telemetryRepository = TelemetryRepository(context, telemetryPrefsStore, installationIdRepository)
        val liteDatabase = LiteDatabase(context, telemetryRepository)
        val whatsAppDatabase = WhatsAppDatabase(context, telemetryRepository)
        val activeDatabaseProvider = ActiveDatabaseProvider(whatsAppDatabase, liteDatabase, context)
        activeDatabaseProvider.isLiteMode = false
        whatsAppDatabase.open(internalFile, File(internalFile.parentFile, "wa.db"))
        whatsAppDatabase.getMsgDb().execSQL(
            "CREATE TABLE IF NOT EXISTS addon_message_media " +
                "(message_row_id INTEGER PRIMARY KEY, chat_row_id INTEGER, file_path TEXT, " +
                "mime_type TEXT, file_size INTEGER)",
        )

        val messageDao = MessageDao(activeDatabaseProvider)
        val chatDao = ChatDao(activeDatabaseProvider)
        val contactDao = ContactDao(activeDatabaseProvider)
        val cacheManager = CacheManager(context, activeDatabaseProvider)
        val liteModeManager =
            LiteModeManager(
                context,
                FileExtractor(context, RootManager()),
                TextChatParser(),
                LiteMediaManager(),
                LiteDbWriter(liteDatabase),
                liteDatabase,
                telemetryRepository,
            )
        val analyticsRepository =
            AnalyticsRepository(
                messageDao,
                chatDao,
                contactDao,
                cacheManager,
                liteDatabase,
                activeDatabaseProvider,
                liteModeManager,
                FilterStateHolder(),
                context,
                telemetryRepository,
            )

        try {
            val largestChatId =
                whatsAppDatabase.getMsgDb().rawQuery(
                    "SELECT chat_row_id FROM message " +
                        "WHERE chat_row_id IS NOT NULL " +
                        "GROUP BY chat_row_id ORDER BY COUNT(*) DESC LIMIT 1",
                    null,
                ).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getLong(0) else 0L
                }
            assertTrue("Large dataset must contain a chat", largestChatId > 0L)

            repeat(3) { iteration ->
                val label = "root-L-${iteration + 1}"
                runBlocking {
                    cacheManager.clearRootCache(resetWordIndexes = true)
                    var start = SystemClock.elapsedRealtime()
                    analyticsRepository.getSlowGlobalStats(
                        startTime = null,
                        endTime = null,
                        onProgress = {},
                    )
                    println("ChatStatPerf: c2LexicalGlobal $label ${SystemClock.elapsedRealtime() - start}")

                    cacheManager.clearRootCache(resetWordIndexes = false)
                    start = SystemClock.elapsedRealtime()
                    analyticsRepository.getQuickGlobalStats(
                        timeRange = TimeRange.ALL_TIME,
                        customRange = null,
                        forceRefresh = true,
                        onProgress = {},
                    )
                    println("ChatStatPerf: c2QuickGlobal $label ${SystemClock.elapsedRealtime() - start}")

                    cacheManager.clearRootCache(resetWordIndexes = false)
                    start = SystemClock.elapsedRealtime()
                    analyticsRepository.getQuickChatStats(
                        chatId = largestChatId,
                        startTime = null,
                        endTime = null,
                        onProgress = {},
                    )
                    println("ChatStatPerf: c2QuickChat $label ${SystemClock.elapsedRealtime() - start}")

                    cacheManager.clearRootCache(resetWordIndexes = true)
                    start = SystemClock.elapsedRealtime()
                    analyticsRepository.getSlowChatStats(
                        chatId = largestChatId,
                        startTime = null,
                        endTime = null,
                        onProgress = {},
                    )
                    println("ChatStatPerf: c2LexicalChat $label ${SystemClock.elapsedRealtime() - start}")
                }
            }
        } finally {
            whatsAppDatabase.close()
            internalFile.delete()
        }
    }

    @Test
    fun measuresRootSmallDatabaseForBaseline() {
        measureSelectedDatabase("root", "S")
    }

    @Test
    fun measuresRootMediumAndLargeDatabasesForBaseline() {
        measureSelectedDatabase("root", "M")
        measureSelectedDatabase("root", "L")
    }

    @Test
    fun reportsMonotonicLexicalProgressOnLargeDatabase() {
        withPerformanceDatabase("root", "L") { dao ->
            val progress = mutableListOf<Int>()
            val delta =
                dao.buildLexicalDeltaStream(
                    onProgress = { value -> progress.add(value) },
                    rowCountHint = dao.getGlobalTextMessageCount(),
                )

            assertTrue("Expected at least 20 progress updates", progress.size >= 20)
            assertEquals(0, progress[0])
            assertEquals(100, progress[progress.size - 1])
            var monotonic = true
            for (index in 1 until progress.size) {
                if (progress[index] < progress[index - 1]) monotonic = false
            }
            assertTrue(
                "Progress must not move backwards",
                monotonic,
            )
            assertTrue("Lexical result must be complete", delta.words.size > 0)
        }
    }

    @Test
    fun stopsLexicalScanWhenCancelled() {
        withPerformanceDatabase("root", "L") { dao ->
            var stoppedAtRows = 0
            val rowCount = dao.getGlobalTextMessageCount()
            val startTime = SystemClock.elapsedRealtime()

            assertThrows(CancellationException::class.java) {
                dao.buildLexicalDeltaStream(
                    checkCancellation = { rowsRead ->
                        if (rowsRead >= 4_000) {
                            stoppedAtRows = rowsRead
                            throw CancellationException("Cancelled by instrumentation test")
                        }
                    },
                    rowCountHint = rowCount,
                )
            }

            val elapsedMs = SystemClock.elapsedRealtime() - startTime
            assertTrue("Cancellation must stop after the requested threshold", stoppedAtRows >= 4_000)
            android.util.Log.i("ChatStatPerf", "Cancellation root-L rows=$stoppedAtRows elapsedMs=$elapsedMs")
        }
    }

    @Test
    fun keepsSubThresholdDatabaseEquivalentAcrossWorkerLimits() {
        withPerformanceDatabase("root", "S") { dao ->
            val rowCount = dao.getGlobalTextMessageCount()
            assertTrue("Small dataset must stay below the parallel threshold", rowCount < 50_000)
            val sequential = dao.buildLexicalDeltaStream(rowCountHint = rowCount, workerLimit = 1)
            val auto = dao.buildLexicalDeltaStream(rowCountHint = rowCount, workerLimit = 3)

            assertEquals(sequential, auto)
        }
    }

    @Test
    fun producesSameLexicalDeltaAcrossWorkerCountsOnMediumDatabase() {
        withPerformanceDatabase("root", "M") { dao ->
            val rowCount = dao.getGlobalTextMessageCount()
            assertTrue("Medium dataset must exceed the parallel threshold", rowCount >= 50_000)
            val sequential = dao.buildLexicalDeltaStream(rowCountHint = rowCount, workerLimit = 1)
            val twoWorkers = dao.buildLexicalDeltaStream(rowCountHint = rowCount, workerLimit = 2)
            val threeWorkers = dao.buildLexicalDeltaStream(rowCountHint = rowCount, workerLimit = 3)

            assertEquals(sequential, twoWorkers)
            assertEquals(sequential, threeWorkers)
        }
    }

    @Test
    fun matchesLegacySenderEmojiAggregationOnSmallDatabases() {
        listOf("root", "lite").forEach { schema ->
            withPerformanceDatabaseAndDatabase(schema, "S") { dao, database ->
                val chatIds =
                    database.rawQuery(
                        "SELECT chat_row_id FROM message WHERE chat_row_id IS NOT NULL GROUP BY chat_row_id ORDER BY COUNT(*) DESC LIMIT 2",
                        null,
                    ).use { cursor ->
                        buildList {
                            while (cursor.moveToNext()) add(cursor.getLong(0))
                        }
                    }

                assertEquals(
                    legacySenderEmojiStats(database, null),
                    dao.getEmojiStatsBySender(null, null, null),
                )
                chatIds.forEach { chatId ->
                    assertEquals(
                        "Sender emoji stats differ for $schema chat $chatId",
                        legacySenderEmojiStats(database, chatId),
                        dao.getEmojiStatsBySender(chatId, null, null),
                    )
                }
            }
        }
    }

    @Test
    fun matchesLegacyActivityDistributionsOnSmallAndMediumDatabases() {
        for (schema in arrayOf("root", "lite")) {
            for (dataset in arrayOf("S", "M")) {
                withPerformanceDatabaseAndDatabase(schema, dataset) { dao, database ->
                    val chatIds =
                        database.rawQuery(
                            "SELECT _id FROM chat WHERE _id IN " +
                                "(SELECT chat_row_id FROM message GROUP BY chat_row_id ORDER BY COUNT(*) DESC LIMIT 1) " +
                                "UNION SELECT _id FROM chat WHERE _id = 1",
                            null,
                        ).use { cursor ->
                            buildList {
                                while (cursor.moveToNext()) add(cursor.getLong(0))
                            }
                        }
                    val reader =
                        BufferedReader(
                            InputStreamReader(
                                InstrumentationRegistry.getInstrumentation().context.assets
                                    .open("golden/$dataset/$schema.txt"),
                                "UTF-8",
                            ),
                        )
                    val expectedFullBuilder = StringBuilder()
                    try {
                        var line = reader.readLine()
                        while (line != null) {
                            expectedFullBuilder.append(line).append('\n')
                            line = reader.readLine()
                        }
                    } finally {
                        reader.close()
                    }
                    val expectedFull = expectedFullBuilder.toString()
                    val expected = filterGoldenOutput(expectedFull, chatIds)
                    val actual = activityGoldenOutput(dao, chatIds)
                    assertEquals("$schema $dataset activity golden", expected, actual)
                }
            }
        }
    }

    @Test
    fun measuresLexicalWorkerCountsOnLargeDatabase() {
        withPerformanceDatabase("root", "L") { dao ->
            val rowCount = dao.getGlobalTextMessageCount()
            assertTrue("Large dataset must exceed the parallel threshold", rowCount >= 50_000)
            val arguments = InstrumentationRegistry.getArguments()
            val workerLimitArgument = arguments.getString("workerLimit")
            val workerLimits =
                if (workerLimitArgument == null) {
                    intArrayOf(1, 2, 3, 3, 2, 1, 1, 2, 3)
                } else {
                    intArrayOf(Integer.parseInt(workerLimitArgument))
                }
            val runLabelArgument = arguments.getString("runLabel")
            val runLabel = if (runLabelArgument == null) "" else "-$runLabelArgument"
            for (workerLimit in workerLimits) {
                val label = "root-L-workers-$workerLimit$runLabel"
                val delta =
                    PerfTrace.measure("buildLexicalDeltaStream", label) {
                        dao.buildLexicalDeltaStream(rowCountHint = rowCount, workerLimit = workerLimit)
                    }
                assertTrue("Lexical result must be complete", delta.words.isNotEmpty())
            }
        }
    }

    private fun measureDatabase(
        externalFile: File,
        internalFile: File,
        schema: String,
        dataset: String,
        lexicalOnly: Boolean = false,
        lexicalWorkerLimit: Int? = null,
        runLabel: String? = null,
    ) {
        assertTrue(
            "Missing ${externalFile.name}; push it to ${externalFile.parent}",
            externalFile.isFile,
        )
        externalFile.copyTo(internalFile, overwrite = true)
        val database =
            SQLiteDatabase.openDatabase(
                internalFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            )

        try {
            val dao = MessageDao(TestDatabaseProvider(database))
            val labelSuffix = if (runLabel == null) "" else "-$runLabel"
            val label = "$schema-$dataset$labelSuffix"
            assertTrue("Empty dataset: $label", dao.getTotalMessageCount() > 0)
            assertTrue("No text messages: $label", dao.getGlobalTextMessageCount() > 0)

            val delta =
                PerfTrace.measure("buildLexicalDeltaStream", label) {
                    if (lexicalWorkerLimit == null) {
                        dao.buildLexicalDeltaStream()
                    } else {
                        dao.buildLexicalDeltaStream(workerLimit = lexicalWorkerLimit)
                    }
                }
            assertTrue("Lexical result must be complete: $label", delta.words.isNotEmpty())
            if (lexicalOnly) return

            val chatId = largestChatId(database)
            assertTrue(
                PerfTrace.measure("getActivityAggregatesGlobal", label) {
                    dao.getActivityAggregates(null, null, null).hourly.isNotEmpty()
                },
            )
            assertTrue(
                PerfTrace.measure("getActivityAggregatesChat", label) {
                    dao.getActivityAggregates(chatId, null, null).hourly.isNotEmpty()
                },
            )
        } finally {
            database.close()
            internalFile.delete()
        }
    }

    private fun measureSelectedDatabase(
        schema: String,
        dataset: String,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val externalPerfDir = requireNotNull(context.getExternalFilesDir("perf"))
        val internalPerfDir = File(context.cacheDir, "perf").apply { mkdirs() }
        measureDatabase(
            externalFile = File(externalPerfDir, "${schema}_$dataset.db"),
            internalFile = File(internalPerfDir, "${schema}_$dataset.db"),
            schema = schema,
            dataset = dataset,
        )
    }

    private fun withPerformanceDatabase(
        schema: String,
        dataset: String,
        block: (MessageDao) -> Unit,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val externalPerfDir = requireNotNull(context.getExternalFilesDir("perf"))
        val internalFile = File(context.cacheDir, "perf/${schema}_$dataset.db")
        val externalFile = File(externalPerfDir, "${schema}_$dataset.db")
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
            assertTrue("WAL must be enabled for parallel read measurements", database.enableWriteAheadLogging())
            block(MessageDao(TestDatabaseProvider(database)))
        } finally {
            database.close()
            internalFile.delete()
            File("${internalFile.absolutePath}-wal").delete()
            File("${internalFile.absolutePath}-shm").delete()
        }
    }

    private fun withPerformanceDatabaseAndDatabase(
        schema: String,
        dataset: String,
        addCoveringActivityIndexes: Boolean = false,
        block: (MessageDao, SQLiteDatabase) -> Unit,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val externalFile = File(requireNotNull(context.getExternalFilesDir("perf")), "${schema}_$dataset.db")
        val internalFile = File(context.cacheDir, "perf/${schema}_$dataset.db")
        assertTrue("Missing ${externalFile.name}; push it to ${externalFile.parent}", externalFile.isFile)
        internalFile.parentFile?.mkdirs()
        externalFile.copyTo(internalFile, overwrite = true)
        val database =
            SQLiteDatabase.openDatabase(
                internalFile.absolutePath,
                null,
                (if (addCoveringActivityIndexes) SQLiteDatabase.OPEN_READWRITE else SQLiteDatabase.OPEN_READONLY) or
                    SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            )

        try {
            if (addCoveringActivityIndexes) createCoveringActivityIndexes(database)
            block(MessageDao(TestDatabaseProvider(database)), database)
        } finally {
            database.close()
            internalFile.delete()
        }
    }

    private fun createCoveringActivityIndexes(database: SQLiteDatabase) {
        database.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_message_cover_global " +
                "ON message (timestamp, message_type, chat_row_id, from_me, sender_jid_row_id)",
        )
        database.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_message_cover_chat " +
                "ON message (chat_row_id, timestamp, message_type, from_me, sender_jid_row_id)",
        )
    }

    private fun queryPlan(
        database: SQLiteDatabase,
        query: String,
        args: Array<String>? = null,
    ): String {
        val plan = StringBuilder()
        database.rawQuery("EXPLAIN QUERY PLAN $query", args).use { cursor ->
            while (cursor.moveToNext()) {
                if (plan.length > 0) plan.append(" | ")
                plan.append(cursor.getString(3))
            }
        }
        return plan.toString()
    }

    private fun containsLiteral(
        value: String,
        literal: String,
    ): Boolean {
        var start = 0
        while (start <= value.length - literal.length) {
            var offset = 0
            while (offset < literal.length && value[start + offset] == literal[offset]) offset++
            if (offset == literal.length) return true
            start++
        }
        return false
    }

    private fun legacySenderEmojiStats(
        database: SQLiteDatabase,
        chatId: Long?,
    ): List<UserEmojiStat> {
        val chatFilter = if (chatId == null) "" else " AND m.chat_row_id = ?"
        val args = if (chatId == null) null else arrayOf(chatId.toString())
        val textsBySender = LinkedHashMap<String, MutableList<String>>()
        val query =
            "SELECT CASE WHEN m.from_me = 1 THEN 'me@s.whatsapp.net' ELSE COALESCE(j.raw_string, 'unknown') END, " +
                "m.text_data FROM message m LEFT JOIN jid j ON m.sender_jid_row_id = j._id " +
                "WHERE m.message_type = 0 AND m.text_data IS NOT NULL$chatFilter"
        database.rawQuery(
            query,
            args,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val text: String? = cursor.getString(1)
                var hasNonWhitespace = false
                if (text != null) {
                    for (character in text) {
                        if (!Character.isWhitespace(character)) {
                            hasNonWhitespace = true
                            break
                        }
                    }
                }
                if (text != null && hasNonWhitespace) {
                    textsBySender.getOrPut(cursor.getString(0)) { mutableListOf() }.add(text)
                }
            }
        }

        return textsBySender.mapNotNull { (sender, texts) ->
            val frequencies = LinkedHashMap<String, Int>()
            texts.forEach { text ->
                EmojiExtractor.extractEmojis(text).forEach { emoji ->
                    val base = EmojiExtractor.stripSkinTone(emoji)
                    frequencies[base] = (frequencies[base] ?: 0) + 1
                }
            }
            var totalCount = 0
            for (frequency in frequencies.values) {
                totalCount += frequency
            }
            if (totalCount == 0) {
                null
            } else {
                val topEmoji = mutableListOf<EmojiStat>()
                var index = 0
                for (entry in LexicalRanking.orderedEntries(frequencies)) {
                    if (index == 5) break
                    topEmoji.add(EmojiStat(entry.key, entry.value))
                    index++
                }
                UserEmojiStat(
                    jid = sender,
                    displayName = null,
                    totalEmojiCount = totalCount,
                    topEmoji = topEmoji,
                )
            }
        }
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

    private fun activityGoldenOutput(
        dao: MessageDao,
        chatIds: List<Long>,
    ): String {
        return toAscii(
            buildString {
                appendActivityAggregates("global", dao.getActivityAggregates(null, null, null), includeMonthlyTrend = false)
                chatIds.forEach { chatId ->
                    appendActivityAggregates(
                        "chat.$chatId",
                        dao.getActivityAggregates(chatId, null, null),
                        includeMonthlyTrend = true,
                    )
                }
            },
        )
    }

    private fun StringBuilder.appendActivityAggregates(
        label: String,
        activity: ActivityAggregates,
        includeMonthlyTrend: Boolean,
    ) {
        appendLine(
            "$label.hourly=${activity.hourly.map {
                    bucket ->
                HourlyCount(bucket.bucket, bucket.count, bucket.senderBreakdown.toSenderStats())
            }}",
        )
        appendLine(
            "$label.weekly=${activity.weekly.map {
                    bucket ->
                DayCount(bucket.bucket, bucket.count, bucket.senderBreakdown.toSenderStats())
            }}",
        )
        appendLine(
            "$label.day_of_month=${activity.dayOfMonth.map {
                    bucket ->
                DayOfMonthCount(bucket.bucket, bucket.count, bucket.senderBreakdown.toSenderStats())
            }}",
        )
        appendLine(
            "$label.month_of_year=${activity.monthOfYear.map {
                    bucket ->
                MonthOfYearCount(bucket.bucket, bucket.count, bucket.senderBreakdown.toSenderStats())
            }}",
        )
        appendLine(
            "$label.year_trend=${activity.yearTrend.map {
                    bucket ->
                YearTrendCount(bucket.bucket, bucket.count, bucket.senderBreakdown.toSenderStats())
            }}",
        )
        if (includeMonthlyTrend) {
            appendLine(
                "$label.monthly_trend=" +
                    activity.monthlyTrend.map { bucket ->
                        MonthlyCount(bucket.month, bucket.count, bucket.senderBreakdown.toSenderStats())
                    },
            )
        }
    }

    private fun List<ActivitySenderCount>.toSenderStats(): List<SenderStat> =
        map { sender -> SenderStat(jid = sender.jid, displayName = "", count = sender.count) }

    private fun filterGoldenOutput(
        output: String,
        chatIds: List<Long>,
    ): String {
        val compact = StringBuilder()
        var lineStart = 0
        while (lineStart < output.length) {
            var lineEnd = lineStart
            while (lineEnd < output.length && output[lineEnd] != '\n') lineEnd++
            var includeLine = hasPrefixAt(output, "global.", lineStart)
            for (chatId in chatIds) {
                if (hasPrefixAt(output, "chat.$chatId.", lineStart)) includeLine = true
            }
            if (includeLine) compact.append(output, lineStart, lineEnd).append('\n')
            lineStart = lineEnd + 1
        }
        return compact.toString()
    }

    private fun hasPrefixAt(
        value: String,
        prefix: String,
        start: Int,
    ): Boolean {
        if (start + prefix.length > value.length) return false
        var index = 0
        while (index < prefix.length) {
            if (value[start + index] != prefix[index]) return false
            index++
        }
        return true
    }

    private fun toAscii(value: String): String =
        buildString {
            value.forEach { character ->
                if (character.code <= 0x7F) {
                    append(character)
                } else {
                    append("\\u")
                    append(character.code.toString(16).padStart(4, '0'))
                }
            }
        }

    private class TestDatabaseProvider(
        private val database: SQLiteDatabase,
    ) : DatabaseProvider {
        override fun getMsgDb(): SQLiteDatabase = database

        override fun getWaDb(): SQLiteDatabase? = null

        override fun isOpen(): Boolean = database.isOpen
    }
}
