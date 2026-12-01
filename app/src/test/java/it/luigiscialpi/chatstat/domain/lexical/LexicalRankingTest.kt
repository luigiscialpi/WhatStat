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
}
