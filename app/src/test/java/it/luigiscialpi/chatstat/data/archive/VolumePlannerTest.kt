package it.luigiscialpi.chatstat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class VolumePlannerTest {
    @Test
    fun splitsVolumesAtByteLimit() {
        val files =
            listOf(
                PlannedFile("a.jpg", 4),
                PlannedFile("b.jpg", 6),
                PlannedFile("c.jpg", 5),
            )

        assertEquals(listOf(listOf(0, 1), listOf(2)), VolumePlanner.plan(files, maxBytes = 10))
    }

    @Test
    fun splitsVolumesAtEntryLimit() {
        val files = List(3) { PlannedFile("$it.jpg", 1) }

        assertEquals(
            listOf(listOf(0, 1), listOf(2)),
            VolumePlanner.plan(files, maxBytes = 100, maxEntries = 2),
        )
    }

    @Test
    fun keepsOversizedFileAlone() {
        val files =
            listOf(
                PlannedFile("small.jpg", 2),
                PlannedFile("large.mp4", 11),
                PlannedFile("empty.jpg", 0),
            )

        assertEquals(
            listOf(listOf(0), listOf(1), listOf(2)),
            VolumePlanner.plan(files, maxBytes = 10),
        )
    }

    @Test
    fun emptyInputProducesNoVolumesAndPreservesAllOtherIndexes() {
        assertEquals(emptyList<List<Int>>(), VolumePlanner.plan(emptyList(), maxBytes = 10))

        val files = List(4) { PlannedFile("$it.jpg", it.toLong()) }
        val flattened = VolumePlanner.plan(files, maxBytes = 3, maxEntries = 2).flatten()

        assertEquals(listOf(0, 1, 2, 3), flattened)
    }

    @Test
    fun rejectsInvalidLimitsAndFileSizes() {
        assertThrows(IllegalArgumentException::class.java) {
            VolumePlanner.plan(emptyList(), maxBytes = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VolumePlanner.plan(emptyList(), maxBytes = 1, maxEntries = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VolumePlanner.plan(listOf(PlannedFile("invalid.jpg", -1)), maxBytes = 1)
        }
    }
}
