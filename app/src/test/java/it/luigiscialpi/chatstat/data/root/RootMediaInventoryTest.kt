package it.luigiscialpi.chatstat.data.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RootMediaInventoryTest {
    @Test
    fun parsesInventoryLinesAndRejectsInvalidValues() {
        assertEquals(
            "/data/media/0/Media/image.jpg" to RootFileInfo(42L, 1_700_000_000_000L),
            parseInventoryLine("42 1700000000 /data/media/0/Media/image.jpg"),
        )
        assertEquals(
            "/data/media/0/Media/a file's.jpg" to RootFileInfo(42L, 1_700_000_000_000L),
            parseInventoryLine("42 1700000000 /data/media/0/Media/a file's.jpg"),
        )
        listOf(
            "x 1700000000 /data/media/0/Media/image.jpg",
            "42 -1 /data/media/0/Media/image.jpg",
            "42 1700000000 Media/image.jpg",
            "",
        ).forEach { assertNull(parseInventoryLine(it)) }
    }

    @Test
    fun resolvesDirectSentAndMissingPaths() {
        val directInfo = RootFileInfo(10L, 20L)
        val sentInfo = RootFileInfo(30L, 40L)
        val directPath = "/whatsapp/Media/Images/direct.jpg"
        val sentPath = "/whatsapp/Media/Images/Sent/sent.jpg"

        assertEquals(
            directPath to directInfo,
            resolveFromInventory("Media/Images/direct.jpg", "/whatsapp", mapOf(directPath to directInfo)),
        )
        assertEquals(
            sentPath to sentInfo,
            resolveFromInventory("Media/Images/sent.jpg", "/whatsapp", mapOf(sentPath to sentInfo)),
        )
        assertNull(resolveFromInventory("Media/Images/missing.jpg", "/whatsapp", emptyMap()))
    }

    @Test
    fun acceptsXargsPartialExitOnlyWhenOutputHasData() {
        assertTrue(isAcceptableInventoryExit(exitCode = 0, outputHasData = true))
        assertTrue(isAcceptableInventoryExit(exitCode = 1, outputHasData = true))
        assertTrue(isAcceptableInventoryExit(exitCode = 123, outputHasData = true))
        assertFalse(isAcceptableInventoryExit(exitCode = 1, outputHasData = false))
        assertFalse(isAcceptableInventoryExit(exitCode = 123, outputHasData = false))
        assertFalse(isAcceptableInventoryExit(exitCode = 2, outputHasData = true))
    }

    @Test
    fun countsSkippedInvalidLinesWhenParsingInventory() {
        val result =
            parseInventoryLines(
                sequenceOf(
                    "42 1700000000 /data/media/0/Media/image.jpg",
                    "stat: cannot stat '/data/media/0/Media/gone.jpg': No such file",
                    "",
                    "100 1700000001 /data/media/0/Media/video.mp4",
                ),
            )

        assertEquals(2, result.files.size)
        assertEquals(1, result.skippedLines)
    }
}
