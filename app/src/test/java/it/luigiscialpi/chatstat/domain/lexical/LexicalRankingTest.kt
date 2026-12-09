package it.luigiscialpi.chatstat.domain.lexical

import org.junit.Assert.assertEquals
import org.junit.Test

class LexicalRankingTest {
    @Test
    fun breaksFrequencyTiesByKeyRegardlessOfInsertionOrder() {
        val first = linkedMapOf("beta" to 4, "alfa" to 4, "gamma" to 7)
        val second = linkedMapOf("gamma" to 7, "alfa" to 4, "beta" to 4)

        assertEquals(
            listOf("gamma" to 7, "alfa" to 4, "beta" to 4),
            LexicalRanking.orderedEntries(first).map { it.key to it.value },
        )
        assertEquals(
            listOf("gamma" to 7, "alfa" to 4, "beta" to 4),
            LexicalRanking.orderedEntries(second).map { it.key to it.value },
        )
    }

    @Test
    fun topMatchingEntriesMatchesFilteringOrderedEntries() {
        val frequencies =
            linkedMapOf(
                "beta" to 4,
                "alfalfa" to 2,
                "alfa" to 4,
                "gamma" to 7,
                "alpine" to 4,
                "alphabet" to 1,
            )

        listOf("a", "al", "z").forEach { prefix ->
            val expected = LexicalRanking.orderedEntries(frequencies).filter { it.key.startsWith(prefix) }.take(10)
            assertEquals(expected, LexicalRanking.topMatchingEntries(frequencies, prefix))
        }
    }

    @Test
    fun topMatchingEntriesHonorsLimitAfterRankingMatches() {
        val frequencies = (1..20).associate { "word%02d".format(it) to it }

        assertEquals(
            listOf("word20", "word19", "word18"),
            LexicalRanking.topMatchingEntries(frequencies, "word", limit = 3).map { it.key },
        )
    }
}
