package it.luigiscialpi.chatstat.ui.screen.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArchiveImportSizeTest {
    @Test
    fun sumsKnownVolumeSizes() {
        assertEquals(3072L, totalArchiveSourceBytes(listOf(1024L, 2048L)))
    }

    @Test
    fun returnsUnknownWhenAnySizeIsMissingOrInvalid() {
        assertNull(totalArchiveSourceBytes(listOf(1024L, null)))
        assertNull(totalArchiveSourceBytes(listOf(1024L, -1L)))
        assertNull(totalArchiveSourceBytes(listOf(Long.MAX_VALUE, 1L)))
        assertNull(totalArchiveSourceBytes(emptyList()))
    }
}
