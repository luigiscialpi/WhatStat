package it.luigiscialpi.chatstat.perf

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.luigiscialpi.chatstat.data.cache.CacheManager
import it.luigiscialpi.chatstat.data.cache.MonthlyWordIndexData
import it.luigiscialpi.chatstat.data.db.ActiveDatabaseProvider
import it.luigiscialpi.chatstat.data.db.WhatsAppDatabase
import it.luigiscialpi.chatstat.data.lite.LiteDatabase
import it.luigiscialpi.chatstat.domain.lexical.LexicalTokenizer
import it.luigiscialpi.chatstat.telemetry.InstallationIdRepository
import it.luigiscialpi.chatstat.telemetry.TelemetryPrefsStore
import it.luigiscialpi.chatstat.telemetry.TelemetryRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.regex.Pattern
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class PhaseOneCompatibilityTest {
    @Test
    fun matchesLegacyTokenizerOnAndroidAcrossCodePointsAndFuzz() {
        val batch = ArrayList<String>(510)
        var batchIndex = 0

        fun verifyBatch() {
            if (batch.isEmpty()) return
            assertEquals(
                "Code-point batch $batchIndex",
                legacyWordFrequencies(batch),
                tokenizerWordFrequencies(batch),
            )
            batch.clear()
            batchIndex++
        }

        fun appendCodePoint(codePoint: Int) {
            val character =
                if (codePoint <= 0xFFFF) {
                    codePoint.toChar().toString()
                } else {
                    String(Character.toChars(codePoint))
                }
            listOf(
                character,
                "xy$character",
                "$character uv",
                "$character!abc",
                "a${character}b",
                "www.$character/path",
            ).forEach { input ->
                batch.add(input)
                if (batch.size >= 510) verifyBatch()
            }
        }

        for (codePoint in 0x0000..0x1FFFF) appendCodePoint(codePoint)
        var sampleCount = 0
        var codePoint = 0x20000
        while (sampleCount < 10_000) {
            appendCodePoint(codePoint)
            sampleCount++
            codePoint += 97
        }
        verifyBatch()

        val codePoints =
            intArrayOf(
                0x0020,
                0x0023,
                0x002A,
                0x002E,
                0x002F,
                0x0030,
                0x0041,
                0x0061,
                0x006D,
                0x0077,
                0x0130,
                0x0307,
                0x00A0,
                0x200D,
                0x20E3,
                0xFE0F,
                0x1F1E6,
                0x1F3FB,
                0x1F600,
                0x1F680,
            )
        val fragments =
            listOf(
                "https://example.com/percorso",
                "www.example.org/path",
                "www.example.me/file",
                "ciaooo aaaaaah",
                "the and of in",
                "10/12 \u0130stanbul",
            )
        val random = Random(42)
        var generated = 0

        while (generated < 300_000) {
            val batchSize = minOf(500, 300_000 - generated)
            val texts =
                List(batchSize) {
                    buildString {
                        if (random.nextBoolean()) append(fragments[random.nextInt(fragments.size)])
                        repeat(random.nextInt(0, 18)) {
                            appendCodePoint(codePoints[random.nextInt(codePoints.size)])
                        }
                    }
                }
            assertEquals(
                "Fuzz batch $generated",
                legacyWordFrequencies(texts),
                tokenizerWordFrequencies(texts),
            )
            generated += batchSize
        }
    }

    @Test
    fun readsLegacyMonthlyIndexAndWritesLegacyCompatibleFormat() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue("Could not create target files directory", context.filesDir.mkdirs() || context.filesDir.isDirectory)
        val monthlyFile = File(context.filesDir, "root_word_index_monthly.gz")
        val temporaryFile = File(context.filesDir, "root_word_index_monthly.tmp")
        val legacyData =
            MonthlyWordIndexData(
                monthlyWords = mapOf("2024-01" to mapOf("ciao" to 4)),
                monthlyEmojis = mapOf("2024-01" to mapOf("\uD83D\uDE00" to 3)),
                lastProcessedTimestamp = 1_704_067_200_000L,
            )
        val currentData =
            MonthlyWordIndexData(
                monthlyWords = mapOf("2024-02" to mapOf("mondo" to 2)),
                monthlyEmojis = mapOf("2024-02" to mapOf("\uD83D\uDE42" to 5)),
                lastProcessedTimestamp = 1_706_745_600_000L,
            )

        try {
            writeLegacyMonthlyIndex(monthlyFile, legacyData)
            assertEquals(legacyData, createCacheManager(context).loadMonthlyWordIndexFromDisk())

            createCacheManager(context).saveMonthlyWordIndexToDisk(currentData)
            assertTrue("Current writer did not create the index file", monthlyFile.isFile)
            assertEquals(currentData, readLegacyMonthlyIndex(monthlyFile))
            assertEquals(currentData, createCacheManager(context).loadMonthlyWordIndexFromDisk())
        } finally {
            monthlyFile.delete()
            temporaryFile.delete()
        }
    }

    private fun tokenizerWordFrequencies(texts: List<String>): Map<String, Int> {
        val frequencies = mutableMapOf<String, Int>()
        texts.forEach { text ->
            LexicalTokenizer.forEachWord(text) { word ->
                frequencies[word] = (frequencies[word] ?: 0) + 1
            }
        }
        return frequencies
    }

    private fun legacyWordFrequencies(texts: List<String>): Map<String, Int> {
        val frequencies = mutableMapOf<String, Int>()
        texts.forEach { text ->
            val withoutUrls =
                if ('/' in text || text.contains("www.", ignoreCase = true)) {
                    URL_PATTERN.matcher(text).replaceAll(" ")
                } else {
                    text
                }
            withoutUrls.lowercase()
                .replace(WORD_CLEANER, " ")
                .split(WORD_SPLITTER)
                .filter { it.length > 2 && it !in LexicalTokenizer.STOP_WORDS }
                .forEach { word ->
                    val normalized = word.replace(WORD_NORMALIZER, "$1$1")
                    if (normalized.isNotBlank()) {
                        frequencies[normalized] = (frequencies[normalized] ?: 0) + 1
                    }
                }
        }
        return frequencies
    }

    private fun createCacheManager(context: Context): CacheManager {
        val telemetryPrefsStore = TelemetryPrefsStore(context)
        val installationIdRepository = InstallationIdRepository(context, telemetryPrefsStore)
        val telemetryRepository = TelemetryRepository(context, telemetryPrefsStore, installationIdRepository)
        val activeDatabaseProvider =
            ActiveDatabaseProvider(
                WhatsAppDatabase(context, telemetryRepository),
                LiteDatabase(context, telemetryRepository),
                context,
            )
        activeDatabaseProvider.isLiteMode = false
        return CacheManager(context, activeDatabaseProvider)
    }

    private fun writeLegacyMonthlyIndex(
        file: File,
        data: MonthlyWordIndexData,
    ) {
        GZIPOutputStream(file.outputStream().buffered()).bufferedWriter().use { writer ->
            writer.write("LAST_TS\t${data.lastProcessedTimestamp}")
            writer.newLine()
            data.monthlyWords.forEach { (month, frequencies) ->
                frequencies.forEach { (word, count) ->
                    writer.write("$month\tW\t$word\t$count")
                    writer.newLine()
                }
            }
            data.monthlyEmojis.forEach { (month, frequencies) ->
                frequencies.forEach { (emoji, count) ->
                    writer.write("$month\tE\t$emoji\t$count")
                    writer.newLine()
                }
            }
        }
    }

    private fun readLegacyMonthlyIndex(file: File): MonthlyWordIndexData {
        val words = mutableMapOf<String, MutableMap<String, Int>>()
        val emojis = mutableMapOf<String, MutableMap<String, Int>>()
        var lastTimestamp = 0L
        GZIPInputStream(file.inputStream().buffered()).bufferedReader().useLines { lines ->
            lines.forEach { line ->
                val parts = line.split('\t', ignoreCase = false, limit = 4)
                when {
                    parts.size >= 2 && parts[0] == "LAST_TS" -> lastTimestamp = parts[1].toLong()
                    parts.size == 4 && parts[1] == "W" ->
                        words.getOrPut(parts[0]) { mutableMapOf() }[parts[2]] = parts[3].toInt()
                    parts.size == 4 && parts[1] == "E" ->
                        emojis.getOrPut(parts[0]) { mutableMapOf() }[parts[2]] = parts[3].toInt()
                }
            }
        }
        return MonthlyWordIndexData(words, emojis, lastTimestamp)
    }

    companion object {
        private val WORD_NORMALIZER = Regex("(.)\\1{2,}")
        private val WORD_SPLITTER = Regex("\\s+")
        private val WORD_CLEANER =
            Regex(
                "[^a-z\\u00e0\\u00e1\\u00e2\\u00e3\\u00e4\\u00e5\\u00e6\\u00e7\\u00e8\\u00e9\\u00ea\\u00eb" +
                    "\\u00ec\\u00ed\\u00ee\\u00ef\\u00f0\\u00f1\\u00f2\\u00f3\\u00f4\\u00f5\\u00f6\\u00f8\\u00f9" +
                    "\\u00fa\\u00fb\\u00fc\\u00fd\\s]",
            )
        private val URL_PATTERN =
            Pattern.compile(
                "(https?://\\S+|www\\.\\S+|\\S+\\.(com|it|org|net|me)/\\S+)",
                Pattern.CASE_INSENSITIVE,
            )
    }
}
