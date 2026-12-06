package it.luigiscialpi.chatstat.data.archive

import it.luigiscialpi.chatstat.data.db.model.MediaStat
import it.luigiscialpi.chatstat.data.db.model.MediaTable
import org.junit.Assert.assertEquals
import org.junit.Test

class ArchiveMediaPlanBuilderTest {
    @Test
    fun deduplicatesSourcesAndDisambiguatesEntryNames() {
        val plan =
            ArchiveMediaPlanBuilder.build(
                candidates =
                    listOf(
                        candidate("/media/a.jpg", "Media/a.jpg", chatId = 2L, messageId = 20L, size = 3L),
                        candidate("/media/a.jpg", "Media/a.jpg", chatId = 1L, messageId = 10L, size = 3L),
                        candidate("/media/b.jpg", "Media/a.jpg", chatId = 3L, messageId = 30L, size = 4L),
                    ),
                maxVolumeBytes = 10L,
                missingMediaCount = 2,
            )

        assertEquals(2, plan.entries.size)
        assertEquals(2, plan.entries.first().references.size)
        assertEquals(1L, plan.entries.first().references.first().chatRowId)
        assertEquals("Media/a-3-30-1.jpg", plan.entries.last().entryName)
        assertEquals(2, plan.missingMediaCount)
    }

    @Test
    fun splitsVolumesByBytesWithoutReorderingEntries() {
        val plan =
            ArchiveMediaPlanBuilder.build(
                candidates =
                    listOf(
                        candidate("/media/a.jpg", "Media/a.jpg", chatId = 1L, messageId = 1L, size = 4L),
                        candidate("/media/b.jpg", "Media/b.jpg", chatId = 1L, messageId = 2L, size = 3L),
                    ),
                maxVolumeBytes = 5L,
                missingMediaCount = 0,
            )

        assertEquals(listOf(1, 2), plan.entries.map { it.volumeIndex })
        assertEquals(2, plan.volumeCount)
    }

    @Test
    fun skipsInvalidNamesAndCountsThemAsMissing() {
        val plan =
            ArchiveMediaPlanBuilder.build(
                candidates =
                    listOf(
                        candidate("/media/unsafe.jpg", "Media/../unsafe.jpg", chatId = 1L, messageId = 1L, size = 4L),
                    ),
                maxVolumeBytes = 5L,
                missingMediaCount = 3,
            )

        assertEquals(emptyList<ArchiveMediaPlanEntry>(), plan.entries)
        assertEquals(4, plan.missingMediaCount)
    }

    private fun candidate(
        sourcePath: String,
        entryName: String,
        chatId: Long,
        messageId: Long,
        size: Long,
    ) = ArchiveMediaCandidate(
        media =
            MediaStat(
                filePath = sourcePath,
                mimeType = "image/jpeg",
                timestamp = messageId,
                messageRowId = messageId,
                mediaRowId = messageId,
                chatRowId = chatId,
                mediaTable = MediaTable.MESSAGE_MEDIA,
                fileSizeBytes = size,
                originalFilePath = entryName,
            ),
        entryName = entryName,
        sourceSizeBytes = size,
        sourceModifiedAtMs = 0L,
        sizeBytes = size,
    )
}
