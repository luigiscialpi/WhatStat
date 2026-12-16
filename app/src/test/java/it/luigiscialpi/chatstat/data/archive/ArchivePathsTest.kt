package it.luigiscialpi.chatstat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test
    fun parsesLocalPathsRoundtripAndRejectsInvalidOrForeignPaths() {
        val archiveId = UUID.fromString(ARCHIVE_ID)
        val otherArchiveId = UUID.fromString(OTHER_ARCHIVE_ID)
        val zipEntries =
            listOf(
                "Media/WhatsApp Images/photo 1.jpg",
                "Media/WhatsApp Images/a+b%.jpg",
                "Media/WhatsApp Images/a%2Bb%25.jpg",
                "Media/WhatsApp Documents/fòò bar.pdf",
            )
        zipEntries.forEach { entry ->
            val localPath = ArchivePaths.localPathFor(archiveId, 3, entry)
            assertEquals(
                ArchivePaths.ArchiveLocalMediaTarget(volumeIndex = 3, entryName = entry),
                ArchivePaths.parseLocalPath(archiveId, localPath),
            )
            assertNull(ArchivePaths.parseLocalPath(otherArchiveId, localPath))
        }

        val physicalEntry = "Media/WhatsApp Video/clip a+b%.mp4"
        val physicalPath = ArchivePaths.localPathFor(archiveId, 2, physicalEntry)
        assertEquals(
            ArchivePaths.ArchiveLocalMediaTarget(volumeIndex = null, entryName = physicalEntry),
            ArchivePaths.parseLocalPath(archiveId, physicalPath),
        )
        assertNull(ArchivePaths.parseLocalPath(otherArchiveId, physicalPath))

        assertNull(ArchivePaths.parseLocalPath(archiveId, ""))
        assertNull(ArchivePaths.parseLocalPath(archiveId, "/sdcard/photo.jpg"))
        assertNull(ArchivePaths.parseLocalPath(archiveId, "lite_archive_$ARCHIVE_ID/files/../outside.mp4"))
        assertNull(ArchivePaths.parseLocalPath(archiveId, "zip://lite_archive_$ARCHIVE_ID/media/0.zip|a.jpg"))
    }

    companion object {
        private const val ARCHIVE_ID = "123e4567-e89b-12d3-a456-426614174000"
        private const val OTHER_ARCHIVE_ID = "123e4567-e89b-12d3-a456-426614174001"
    }
}
