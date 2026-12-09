package it.luigiscialpi.chatstat.data.lite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatContentMatcherTest {
    private val baseMinute = 28_000_000L * 60_000L

    @Test
    fun `deterministic sample excludes short messages and caps at 12`() {
        val messages =
            buildList {
                add(ContentSampleMessage(baseMinute, true, "ok"))
                add(ContentSampleMessage(baseMinute + 60_000L, false, "ciao"))
                for (i in 0 until 30) {
                    add(
                        ContentSampleMessage(
                            timestampMillis = baseMinute + i * 60_000L,
                            fromMe = i % 2 == 0,
                            text = "Messaggio abbastanza lungo numero $i",
                        ),
                    )
                }
            }

        val sample1 = ChatContentMatcher.selectDeterministicSample(messages)
        val sample2 = ChatContentMatcher.selectDeterministicSample(messages)

        assertEquals(12, sample1.size)
        assertEquals(sample1, sample2)
        assertTrue(sample1.none { it.normalizedText == "ok" || it.normalizedText == "ciao" })
    }

    @Test
    fun `match succeeds at 80 percent threshold and fails below`() {
        val existing =
            (0 until 12).map { i ->
                ContentSampleMessage(
                    timestampMillis = baseMinute + i * 60_000L,
                    fromMe = i % 2 == 0,
                    text = "Contenuto di test numero $i",
                )
            }
        val sample = ChatContentMatcher.selectDeterministicSample(existing)

        val tenOfTwelve = existing.dropLast(2)
        val match10 = ChatContentMatcher.match(sample, tenOfTwelve)
        assertEquals(10, match10.matchedCount)
        assertEquals(12, match10.sampleSize)
        assertTrue(match10.isMatch)

        val nineOfTwelve = existing.dropLast(3)
        val match9 = ChatContentMatcher.match(sample, nineOfTwelve)
        assertEquals(9, match9.matchedCount)
        assertFalse(match9.isMatch)
    }

    @Test
    fun `opposite fromMe flags do not match same group from another account`() {
        val accountA =
            (0 until 12).map { i ->
                ContentSampleMessage(
                    timestampMillis = baseMinute + i * 60_000L,
                    fromMe = true,
                    text = "Messaggio nel gruppo condiviso $i",
                )
            }
        val accountB =
            accountA.map { it.copy(fromMe = false) }

        val sampleA = ChatContentMatcher.selectDeterministicSample(accountA)
        val result = ChatContentMatcher.match(sampleA, accountB)

        assertEquals(0, result.matchedCount)
        assertFalse(result.isMatch)
    }

    @Test
    fun `match respects multiset counts for repeated messages`() {
        val sample =
            listOf(
                ContentKey(100L, true, "messaggio ripetuto uno"),
                ContentKey(100L, true, "messaggio ripetuto uno"),
                ContentKey(101L, false, "messaggio diverso due"),
                ContentKey(102L, true, "messaggio diverso tre"),
            )
        val existingOnlyOneCopy =
            listOf(
                ContentSampleMessage(100L * 60_000L, true, "messaggio ripetuto uno"),
                ContentSampleMessage(101L * 60_000L, false, "messaggio diverso due"),
                ContentSampleMessage(102L * 60_000L, true, "messaggio diverso tre"),
            )

        val result = ChatContentMatcher.match(sample, existingOnlyOneCopy)
        assertEquals(3, result.matchedCount)
        assertFalse(result.isMatch)
    }
}
