package it.luigiscialpi.chatstat.domain.lexical

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.LinkedHashMap

class SenderEmojiAccumulatorTest {
    @Test
    fun matchesLegacyGroupingAndPreservesSenderAndEmojiOrder() {
        val rows =
            listOf(
                "sender-b" to "solo testo",
                "sender-a" to "ciao \uD83D\uDE00\uD83D\uDE00",
                "sender-b" to "\uD83D\uDC4D",
                "sender-a" to "\uD83D\uDC4D",
                "sender-empty" to "   ",
                "sender-c" to "nessuna emoji",
                "sender-c" to "\uD83C\uDF0D \uD83C\uDF0D",
            )
        val legacyTexts = LinkedHashMap<String, MutableList<String>>()
        val accumulator = SenderEmojiAccumulator()

        rows.forEach { (sender, text) ->
            if (!text.isBlank()) legacyTexts.getOrPut(sender) { mutableListOf() }.add(text)
            accumulator.add(sender, text)
        }

        val expected =
            legacyTexts.mapNotNull { (sender, texts) ->
                val frequencies = LegacyLexicalReference.buildEmojiFrequencyMap(texts)
                val totalCount = frequencies.values.sum()
                if (totalCount == 0) {
                    null
                } else {
                    SenderEmojiSummary(sender, totalCount, frequencies)
                }
            }
        val actual = accumulator.summaries()

        assertEquals(expected, actual)
        assertEquals(expected.map { it.sender }, actual.map { it.sender })
        expected.zip(actual).forEach { (expectedSender, actualSender) ->
            assertEquals(expectedSender.emojiFrequencies.keys.toList(), actualSender.emojiFrequencies.keys.toList())
        }
    }

    @Test
    fun keepsOnlyAggregatesForFiveHundredThousandGeneratedTexts() {
        val runtime = Runtime.getRuntime()
        val accumulator = SenderEmojiAccumulator()
        val samples =
            listOf(
                "ciao \uD83D\uDE00",
                "\uD83D\uDC4D\uD83D\uDC4D",
                "testo \uD83D\uDE42",
                "\uD83D\uDC69\u200D\uD83D\uDCBB",
                "\uD83C\uDFF3\uFE0F\u200D\uD83C\uDF08",
            )

        repeat(500_000) { index ->
            accumulator.add("sender-${index % 10}", samples[index % samples.size])
        }

        System.gc()
        val usedHeapBytes = runtime.totalMemory() - runtime.freeMemory()
        val summaries = accumulator.summaries()

        println("A-5 retainedHeapBytes=$usedHeapBytes")
        assertTrue("Expected only ten senders", summaries.size == 10)
        val expectedEmojiCount =
            500_000 / samples.size * samples.sumOf { EmojiExtractor.extractEmojis(it).size }
        assertEquals(expectedEmojiCount, summaries.sumOf { it.totalCount })
        assertTrue("Expected aggregate heap below 64 MB, was $usedHeapBytes", usedHeapBytes <= 64L * 1024 * 1024)
    }
}
