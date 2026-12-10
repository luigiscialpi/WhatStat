package it.luigiscialpi.chatstat.data.lite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException

class ImportErrorDetailTest {
    @Test
    fun plainExceptionShowsOnlyItsAlreadyLocalizedMessage() {
        assertEquals("Aucun fichier .txt trouve", importErrorDetail(Exception("Aucun fichier .txt trouve")))
    }

    @Test
    fun otherExceptionsShowClassAndMessage() {
        assertEquals(
            "SecurityException: permission denied",
            importErrorDetail(SecurityException("permission denied")),
        )
        assertEquals(
            "FileNotFoundException: /data/x (No space left on device)",
            importErrorDetail(FileNotFoundException("/data/x (No space left on device)")),
        )
    }

    @Test
    fun missingOrBlankMessageFallsBackToTheClassName() {
        assertEquals("IllegalStateException", importErrorDetail(IllegalStateException()))
        assertEquals("IllegalStateException", importErrorDetail(IllegalStateException("   \n ")))
        assertEquals("Exception", importErrorDetail(Exception()))
    }

    @Test
    fun whitespaceIsCollapsedToOneLine() {
        assertEquals(
            "IOException: first second third",
            importErrorDetail(IOException("first\n  second\t third")),
        )
    }

    @Test
    fun longDetailsAreTruncatedWithEllipsis() {
        val detail = importErrorDetail(IllegalArgumentException("x".repeat(500)), maxLength = 40)

        assertEquals(40, detail.length)
        assertTrue(detail.endsWith("..."))
        assertTrue(detail.startsWith("IllegalArgumentException: x"))
    }

    @Test
    fun shortDetailsAreNotTruncated() {
        val detail = importErrorDetail(IllegalArgumentException("short"), maxLength = 40)

        assertEquals("IllegalArgumentException: short", detail)
        assertFalse(detail.endsWith("..."))
    }
}
