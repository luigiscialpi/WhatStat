package it.luigiscialpi.chatstat.data.archive

import it.luigiscialpi.chatstat.data.db.model.MediaTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveExportSummaryTest {
    @Test
    fun buildSummaryCountsVolumesBytesAndFreeSpace() {
        val plan =
            ArchiveMediaPlan(
                entries =
                    listOf(
                        testEntry(index = 1, sizeBytes = 500L * 1024L * 1024L, volumeIndex = 1),
                        testEntry(index = 2, sizeBytes = 600L * 1024L * 1024L, volumeIndex = 2),
                    ),
                missingMediaCount = 0,
            )

        val summary = buildArchiveExportSummary(plan = plan, receiverFreeBytes = 20L * 1024L * 1024L * 1024L)

        assertEquals(2, summary.fileCount)
        assertEquals(1100L * 1024L * 1024L, summary.totalBytes)
        assertEquals(2, summary.mediaVolumeCount)
        assertEquals(3, summary.totalVolumeCount)
        assertEquals(20L * 1024L * 1024L * 1024L, summary.receiverFreeBytes)
        assertTrue(summary.estimatedDurationMs > 0L)
    }

    @Test
    fun buildSummaryHandlesEmptyMediaPlanAsCoreOnly() {
        val plan = ArchiveMediaPlan(entries = emptyList(), missingMediaCount = 0)

        val summary = buildArchiveExportSummary(plan = plan, receiverFreeBytes = -10L)

        assertEquals(0, summary.fileCount)
        assertEquals(0L, summary.totalBytes)
        assertEquals(0, summary.mediaVolumeCount)
        assertEquals(1, summary.totalVolumeCount)
        assertEquals(0L, summary.estimatedDurationMs)
        assertEquals(0L, summary.receiverFreeBytes)
    }

    @Test
    fun durationEstimateFollowsMeasuredPackingAndUsbOverhead() {
        val fileCount = 34_827
        val totalBytes = 14_174_720_708L

        val estimatedMs = estimateArchiveExportDurationMs(fileCount = fileCount, totalBytes = totalBytes)

        assertTrue(estimatedMs in 700_000L..850_000L)
    }

    private fun testEntry(
        index: Int,
        sizeBytes: Long,
        volumeIndex: Int,
    ): ArchiveMediaPlanEntry =
        ArchiveMediaPlanEntry(
            entryName = "Media/WhatsApp Images/IMG-$index.jpg",
            sourcePath = "/sdcard/Media/IMG-$index.jpg",
            sizeBytes = sizeBytes,
            sourceSizeBytes = sizeBytes,
            sourceModifiedAtMs = 1_700_000_000_000L,
            modifiedAtMs = 1_700_000_000_000L,
            volumeIndex = volumeIndex,
            references =
                listOf(
                    ArchiveMediaReference(
                        messageRowId = index.toLong(),
                        mediaRowId = index.toLong(),
                        chatRowId = 1L,
                        mediaTable = MediaTable.MESSAGE_MEDIA,
                    ),
                ),
        )
}
