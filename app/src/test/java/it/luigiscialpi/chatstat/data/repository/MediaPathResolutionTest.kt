package it.luigiscialpi.chatstat.data.repository

import it.luigiscialpi.chatstat.data.root.buildMediaCandidatePaths
import it.luigiscialpi.chatstat.ui.component.RootFileFetcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaPathResolutionTest {
    @Test
    fun resolveWhatsAppBasePathPrefersDirectMediaPath() {
        val candidates =
            listOf(
                "/data/media/0/Android/media/com.whatsapp/WhatsApp",
                "/sdcard/Android/media/com.whatsapp/WhatsApp",
                "/data/media/0/WhatsApp",
                "/sdcard/WhatsApp",
            )
        val selected =
            resolveWhatsAppBasePath(candidates) { candidate ->
                candidate == "/data/media/0/Android/media/com.whatsapp/WhatsApp" ||
                    candidate == "/sdcard/Android/media/com.whatsapp/WhatsApp"
            }

        assertEquals("/data/media/0/Android/media/com.whatsapp/WhatsApp", selected)
    }

    @Test
    fun resolveWhatsAppBasePathFallsBackToSdcardLegacy() {
        val selected = resolveWhatsAppBasePath(listOf("/data/media/0/WhatsApp")) { false }

        assertEquals("/sdcard/WhatsApp", selected)
    }

    @Test
    fun buildMediaCandidatePathsAddsSentVariantWhenMissing() {
        val (direct, sent) =
            buildMediaCandidatePaths(
                statPath = "Media/WhatsApp Images/IMG-20261201-WA0001.jpg",
                base = "/data/media/0/Android/media/com.whatsapp/WhatsApp",
            )

        assertEquals(
            "/data/media/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/IMG-20261201-WA0001.jpg",
            direct,
        )
        assertEquals(
            "/data/media/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/Sent/IMG-20261201-WA0001.jpg",
            sent,
        )
    }

    @Test
    fun buildMediaCandidatePathsSkipsDuplicateSentVariant() {
        val (direct, sent) =
            buildMediaCandidatePaths(
                statPath = "Media/WhatsApp Images/Sent/IMG-20261201-WA0001.jpg",
                base = "/data/media/0/WhatsApp",
            )

        assertEquals("/data/media/0/WhatsApp/Media/WhatsApp Images/Sent/IMG-20261201-WA0001.jpg", direct)
        assertNull(sent)
    }

    @Test
    fun toDirectRootPathMapsSdcardAndEmulatedZero() {
        assertEquals(
            "/data/media/0/Android/media/com.whatsapp/WhatsApp/Media/a.jpg",
            RootFileFetcher.toDirectRootPath("/sdcard/Android/media/com.whatsapp/WhatsApp/Media/a.jpg"),
        )
        assertEquals(
            "/data/media/0/WhatsApp/Media/a.jpg",
            RootFileFetcher.toDirectRootPath("/storage/emulated/0/WhatsApp/Media/a.jpg"),
        )
        assertEquals(
            "/data/media/0/WhatsApp/Media/a.jpg",
            RootFileFetcher.toDirectRootPath("/data/media/0/WhatsApp/Media/a.jpg"),
        )
    }
}
