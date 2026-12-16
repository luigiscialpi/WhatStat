package it.luigiscialpi.chatstat.data.archive

import it.luigiscialpi.chatstat.data.db.model.MediaStat
import org.junit.Assert.assertEquals
import org.junit.Test

class ArchiveMediaClassifierTest {
    @Test
    fun prefersMimeTypeOverExtension() {
        assertEquals(
            ArchiveMediaType.IMAGE,
            classifyMediaType("image/jpeg", "Media/file.bin"),
        )
        assertEquals(
            ArchiveMediaType.VIDEO,
            classifyMediaType("video/mp4", "Media/file.jpg"),
        )
        assertEquals(
            ArchiveMediaType.AUDIO,
            classifyMediaType("audio/ogg", "Media/file.dat"),
        )
    }

    @Test
    fun fallsBackToExtensionCaseInsensitively() {
        assertEquals(ArchiveMediaType.IMAGE, classifyMediaType(null, "WhatsApp Stickers/sticker.WEBP"))
        assertEquals(ArchiveMediaType.VIDEO, classifyMediaType("", "WhatsApp Video/clip.MKV"))
        assertEquals(ArchiveMediaType.VIDEO, classifyMediaType(null, "clip.avi"))
        assertEquals(ArchiveMediaType.VIDEO, classifyMediaType(null, "clip.webm"))
        assertEquals(ArchiveMediaType.AUDIO, classifyMediaType("", "WhatsApp Audio/voice.OGG"))
        assertEquals(ArchiveMediaType.OTHER, classifyMediaType(null, "WhatsApp Documents/report.pdf"))
        assertEquals(ArchiveMediaType.OTHER, classifyMediaType("", "no_extension"))
    }

    @Test
    fun matchesArchiveMediaPlanBuilderMediaType() {
        val sample =
            listOf(
                MediaStat(filePath = "a.jpg", mimeType = "image/jpeg", timestamp = 1L),
                MediaStat(filePath = "b.mp4", mimeType = "", timestamp = 2L),
                MediaStat(filePath = "c.opus", mimeType = "audio/ogg", timestamp = 3L),
                MediaStat(filePath = "d.pdf", mimeType = "application/pdf", timestamp = 4L),
            )
        sample.forEach { media ->
            assertEquals(
                classifyMediaType(media.mimeType, media.filePath),
                ArchiveMediaPlanBuilder.mediaType(media),
            )
        }
    }
}
