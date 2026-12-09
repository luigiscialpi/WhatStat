package it.luigiscialpi.chatstat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ArchivePathsTest {
    @Test
    fun classifiesPhysicalAudioAndVideoExtensionsCaseInsensitively() {
        assertTrue(ArchivePaths.isPhysicalMedia("Media/WhatsApp Video/clip.MP4"))
        assertTrue(ArchivePaths.isPhysicalMedia("Media/WhatsApp Audio/voice.OPUS"))
        assertFalse(ArchivePaths.isPhysicalMedia("Media/WhatsApp Images/photo.jpg"))
        assertFalse(ArchivePaths.isPhysicalMedia("Media/WhatsApp Documents/file.pdf"))
    }

    @Test
    fun buildsPathsForZipAndPhysicalMedia() {
        assertEquals(
            "zip://lite_archive_$ARCHIVE_ID/media/3.zip|Media/WhatsApp Images/photo 1.jpg",
            ArchivePaths.localPathFor(
                archiveId = UUID.fromString(ARCHIVE_ID),
                volumeIndex = 3,
                entryName = "Media/WhatsApp Images/photo 1.jpg",
            ),
        )
        assertEquals(
            "lite_archive_$ARCHIVE_ID/files/Media/WhatsApp Video/clip.mp4",
            ArchivePaths.localPathFor(
                archiveId = UUID.fromString(ARCHIVE_ID),
                volumeIndex = 3,
                entryName = "Media/WhatsApp Video/clip.mp4",
            ),
        )
    }

    @Test
    fun escapesZipEntryCharactersDecodedByZipFileFetcher() {
        assertEquals(
            "zip://lite_archive_$ARCHIVE_ID/media/1.zip|Media/WhatsApp Images/a%2Bb%25.jpg",
            ArchivePaths.localPathFor(
                archiveId = UUID.fromString(ARCHIVE_ID),
                volumeIndex = 1,
                entryName = "Media/WhatsApp Images/a+b%.jpg",
            ),
        )
    }

    @Test
    fun localPathPrefixesMatchOnlyPathsOfSameArchive() {
        val archiveId = UUID.fromString(ARCHIVE_ID)
        val prefixes = ArchivePaths.localPathPrefixes(archiveId)
        val otherPrefixes = ArchivePaths.localPathPrefixes(UUID.fromString(OTHER_ARCHIVE_ID))
        listOf("Media/WhatsApp Images/photo.jpg", "Media/WhatsApp Video/clip.mp4").forEach { entry ->
            val path = ArchivePaths.localPathFor(archiveId, 2, entry)
            assertTrue(prefixes.any { path.startsWith(it) })
            assertFalse(otherPrefixes.any { path.startsWith(it) })
        }
        assertFalse(prefixes.any { "Media/WhatsApp Images/photo.jpg".startsWith(it) })
    }

    @Test
    fun rejectsTraversalAndDelimiterInEntryNames() {
        assertThrows(IllegalArgumentException::class.java) {
            ArchivePaths.localPathFor(
                archiveId = UUID.fromString(ARCHIVE_ID),
                volumeIndex = 1,
                entryName = "../outside.jpg",
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ArchivePaths.localPathFor(
                archiveId = UUID.fromString(ARCHIVE_ID),
                volumeIndex = 1,
                entryName = "Media/photo|other.jpg",
            )
        }
    }

    companion object {
        private const val ARCHIVE_ID = "123e4567-e89b-12d3-a456-426614174000"
        private const val OTHER_ARCHIVE_ID = "123e4567-e89b-12d3-a456-426614174001"
    }
}
