package it.luigiscialpi.chatstat.domain.lexical

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class EmojiExtractorTest {
    @Test
    fun matchesLegacyForEveryCodePointInBmpAndPlaneOne() {
        for (codePoint in 0x0000..0x1FFFF) {
            val input = String(Character.toChars(codePoint))
            assertEquals(
                "U+${codePoint.toString(16)}",
                LegacyLexicalReference.extractEmojis(input),
                EmojiExtractor.extractEmojis(input),
            )
        }
    }

    @Test
    fun matchesLegacyForEmojiSequencesAndMalformedSurrogates() {
        val inputs =
            listOf(
                "",
                "plain text",
                "#\uFE0F\u20E3",
                "1\uFE0F\u20E3",
                "1x",
                "5\uFE0Ftext",
                "\uD83D\uDC4B\uD83C\uDFFB",
                "\uD83D\uDC69\u200D\uD83D\uDCBB",
                "\uD83C\uDDE6\uD83C\uDDE8",
                "\uD83C\uDDE6\uD83C\uDDE8\uD83C\uDDEA",
                "\uD83D\uDC4B\u200D",
                "\uD83D\uDC4B\uFE0F\uFE0F",
                "\uD800",
                "\uDC00",
                "\uD83D\u200D",
                "A\uD83D\uDE00B\uD83C\uDFFFC",
            )

        inputs.forEach { input ->
            assertEquals(
                input.toCharArray().joinToString("") { it.code.toString(16) },
                LegacyLexicalReference.extractEmojis(input),
                EmojiExtractor.extractEmojis(input),
            )
        }
    }

    @Test
    fun matchesLegacyForDeterministicFuzz() {
        val codePoints =
            intArrayOf(
                0x0023,
                0x002A,
                0x0030,
                0x0031,
                0x0039,
                0x0041,
                0x0307,
                0x200D,
                0x2600,
                0x2700,
                0xFE0E,
                0xFE0F,
                0x1F0A0,
                0x1F1E6,
                0x1F1FF,
                0x1F300,
                0x1F3FB,
                0x1F3FF,
                0x1F600,
                0x1F64F,
                0x1F900,
                0x1FAFF,
                0xD800,
                0xDFFF,
            )
        val random = Random(42)

        repeat(10_000) {
            val input =
                buildString {
                    repeat(random.nextInt(1, 16)) {
                        appendCodePoint(codePoints[random.nextInt(codePoints.size)])
                    }
                }
            assertEquals(
                "fuzz=$it",
                LegacyLexicalReference.extractEmojis(input),
                EmojiExtractor.extractEmojis(input),
            )
        }
    }

    @Test
    fun stripSkinToneMatchesLegacyFrequencyNormalization() {
        val inputs =
            listOf(
                "\uD83D\uDC4B\uD83C\uDFFB",
                "\uD83D\uDC69\u200D\uD83D\uDCBB",
                "\uD83C\uDDE6\uD83C\uDDE8",
                "\uD83D\uDE00",
                "\uD83D\uDC4B\uD83C\uDFFF",
            )

        inputs.forEach { input ->
            LegacyLexicalReference.extractEmojis(input).forEach { emoji ->
                val expected = LegacyLexicalReference.buildEmojiFrequencyMap(listOf(emoji)).keys.single()
                assertEquals(expected, EmojiExtractor.stripSkinTone(emoji))
            }
        }
    }
}
