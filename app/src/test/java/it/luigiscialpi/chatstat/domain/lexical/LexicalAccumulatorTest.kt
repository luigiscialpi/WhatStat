package it.luigiscialpi.chatstat.domain.lexical

import it.luigiscialpi.chatstat.data.db.dao.MessageDao
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.Calendar
import java.util.TimeZone
import kotlin.random.Random

class LexicalAccumulatorTest {
    @Test
    fun stopWordsRemainSharedWithMessageDao() {
        assertEquals(MessageDao.STOP_WORDS, LexicalTokenizer.STOP_WORDS)
    }

    @Test
    fun matchesLegacyAcrossCodePointsAndSixContexts() {
        val batch = ArrayList<String>(512)
        var batchIndex = 0

        fun verifyBatch() {
            if (batch.isEmpty()) return
            val actual = LexicalAccumulator()
            batch.forEach { actual.add(it, 0L) }
            assertEquals("batch=$batchIndex", LegacyLexicalReference.buildWordFrequencyMap(batch), actual.globalWordCounts())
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
    }

    @Test
    fun matchesLegacyForThreeHundredThousandFuzzStrings() {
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
            val actual = LexicalAccumulator()
            texts.forEach { actual.add(it, 0L) }
            assertEquals("batch=$generated", LegacyLexicalReference.buildWordFrequencyMap(texts), actual.globalWordCounts())
            assertEquals("emoji batch=$generated", LegacyLexicalReference.buildEmojiFrequencyMap(texts), actual.globalEmojiCounts())
            generated += batchSize
        }
    }

    @Test
    fun mergingPartsMatchesSinglePass() {
        val timeZone = TimeZone.getTimeZone("Europe/Rome")
        val texts =
            List(2_000) { index ->
                val text =
                    when (index % 4) {
                        0 -> "Ciaooo www.example.com/ciao \uD83D\uDE00"
                        1 -> "\u0130stanbul aaaaah \uD83D\uDC4B\uD83C\uDFFB"
                        2 -> "the quick brown fox \uD83C\uDDE6\uD83C\uDDE8"
                        else -> "\u00E8\u00E9\u00F1\u00F6\u00FC 1\uFE0F\u20E3"
                    }
                text to Instant.parse("2024-01-01T00:00:00Z").toEpochMilli() + index * 86_400_000L
            }
        val expected = LexicalAccumulator(timeZone)
        texts.forEach { (text, timestamp) -> expected.add(text, timestamp) }
        val legacyTexts = texts.map { it.first }
        val legacyMonthly =
            texts.groupBy { (_, timestamp) -> expected.monthFor(timestamp) }
        assertEquals(LegacyLexicalReference.buildWordFrequencyMap(legacyTexts), expected.globalWordCounts())
        assertEquals(LegacyLexicalReference.buildEmojiFrequencyMap(legacyTexts), expected.globalEmojiCounts())
        assertEquals(
            legacyMonthly.mapValues { (_, entries) -> LegacyLexicalReference.buildWordFrequencyMap(entries.map { it.first }) },
            expected.monthlyWordCounts(),
        )
        assertEquals(
            legacyMonthly.mapValues { (_, entries) -> LegacyLexicalReference.buildEmojiFrequencyMap(entries.map { it.first }) },
            expected.monthlyEmojiCounts(),
        )
        val partials = List(7) { LexicalAccumulator(timeZone) }
        texts.forEachIndexed { index, (text, timestamp) -> partials[index % partials.size].add(text, timestamp) }
        val merged = LexicalAccumulator(timeZone)
        partials.forEach(merged::merge)

        assertEquals(expected.globalWordCounts(), merged.globalWordCounts())
        assertEquals(expected.monthlyWordCounts(), merged.monthlyWordCounts())
        assertEquals(expected.globalEmojiCounts(), merged.globalEmojiCounts())
        assertEquals(expected.monthlyEmojiCounts(), merged.monthlyEmojiCounts())
        assertEquals(expected.maxTimestamp, merged.maxTimestamp)
        assertFalse(expected.globalEmojiCounts().isEmpty())
        assertTrue(expected.monthlyEmojiCounts().isNotEmpty())
    }

    @Test
    fun monthCacheMatchesCalendarAcrossZonesAndBoundaries() {
        val zones =
            listOf(
                "Europe/Rome",
                "America/New_York",
                "Asia/Kolkata",
                "Asia/Kathmandu",
                "Australia/Lord_Howe",
                "UTC",
            ).map(ZoneId::of)
        val anchors =
            listOf(
                "1969-12-31T23:59:00Z",
                "1970-01-01T00:00:00Z",
                "2023-12-31T23:59:00Z",
                "2024-01-01T00:00:00Z",
                "2024-03-31T00:59:00Z",
                "2024-03-31T01:59:00Z",
                "2024-10-27T00:30:00Z",
                "2024-10-27T01:30:00Z",
            ).map { Instant.parse(it).toEpochMilli() }

        zones.forEach { zone ->
            val timeZone = TimeZone.getTimeZone(zone)
            val accumulator = LexicalAccumulator(timeZone)
            val timestamps =
                buildList {
                    anchors.forEach { anchor ->
                        add(anchor - 7 * 60_000L)
                        add(anchor)
                        add(anchor + 7 * 60_000L)
                    }
                    val start = Instant.parse("2024-03-29T00:00:00Z").toEpochMilli()
                    val end = Instant.parse("2024-04-02T00:00:00Z").toEpochMilli()
                    var timestamp = start
                    while (timestamp <= end) {
                        add(timestamp)
                        timestamp += 7 * 60_000L
                    }
                }

            timestamps.forEach { timestamp ->
                val calendar = Calendar.getInstance(timeZone).apply { timeInMillis = timestamp }
                val expected = "${calendar.get(Calendar.YEAR)}-${String.format("%02d", calendar.get(Calendar.MONTH) + 1)}"
                assertEquals("zone=$zone ts=$timestamp", expected, accumulator.monthFor(timestamp))
            }
        }
    }

    @Test
    fun emptyAndBlankOnlyInputsProduceEmptyMaps() {
        val empty = LexicalAccumulator(TimeZone.getTimeZone("UTC"))
        assertTrue(empty.globalWordCounts().isEmpty())
        assertTrue(empty.globalEmojiCounts().isEmpty())
        assertTrue(empty.monthlyWordCounts().isEmpty())
        assertTrue(empty.monthlyEmojiCounts().isEmpty())

        val blankOnly = LexicalAccumulator(TimeZone.getTimeZone("UTC"))
        blankOnly.add("", 1_700_000_000_000L)
        blankOnly.add("   \n\t  ", 1_700_000_001_000L)
        assertTrue(blankOnly.globalWordCounts().isEmpty())
        assertTrue(blankOnly.globalEmojiCounts().isEmpty())
        assertTrue(blankOnly.monthlyWordCounts().isEmpty())
        assertTrue(blankOnly.monthlyEmojiCounts().isEmpty())
    }
}
