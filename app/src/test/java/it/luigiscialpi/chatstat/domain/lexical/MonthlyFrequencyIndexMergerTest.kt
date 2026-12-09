package it.luigiscialpi.chatstat.domain.lexical

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class MonthlyFrequencyIndexMergerTest {
    @Test
    fun copiesOnlyMonthsChangedByDeltaAndPreservesExistingIndex() {
        val january = linkedMapOf("ciao" to 3, "mondo" to 2)
        val february = linkedMapOf("ciao" to 1)
        val existing = linkedMapOf("2026-01" to january, "2026-02" to february)
        val delta = mapOf("2026-01" to mapOf("ciao" to 4, "nuovo" to 1), "2026-03" to mapOf("emoji" to 2))

        val merged = MonthlyFrequencyIndexMerger.merge(existing, delta)

        assertEquals(
            mapOf(
                "2026-01" to mapOf("ciao" to 7, "mondo" to 2, "nuovo" to 1),
                "2026-02" to mapOf("ciao" to 1),
                "2026-03" to mapOf("emoji" to 2),
            ),
            merged,
        )
        assertNotSame(january, merged["2026-01"])
        assertSame(february, merged["2026-02"])
        assertEquals(mapOf("ciao" to 3, "mondo" to 2), january)
    }

    @Test
    fun returnsExistingIndexWhenDeltaIsEmpty() {
        val existing = mapOf("2026-01" to mapOf("ciao" to 3))

        assertSame(existing, MonthlyFrequencyIndexMerger.merge(existing, emptyMap()))
    }
}
