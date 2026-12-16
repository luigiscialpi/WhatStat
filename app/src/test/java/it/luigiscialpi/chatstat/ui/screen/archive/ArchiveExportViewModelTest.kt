package it.luigiscialpi.chatstat.ui.screen.archive

import it.luigiscialpi.chatstat.data.archive.ArchiveSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveExportViewModelTest {
    @Test
    fun initialSelectionPreselectsOnlyRequestedChat() {
        assertEquals(
            setOf(42L),
            initialExportChatSelection(
                chatIds = listOf(17L, 42L, 81L),
                preselectedChatId = 42L,
                selectAllWhenUnspecified = false,
            ),
        )
    }

    @Test
    fun initialSelectionDoesNotSelectOtherChatsWhenRequestedChatIsMissing() {
        assertEquals(
            emptySet<Long>(),
            initialExportChatSelection(
                chatIds = listOf(17L, 42L),
                preselectedChatId = 99L,
                selectAllWhenUnspecified = false,
            ),
        )
    }

    @Test
    fun initialSelectionKeepsSelectingAllForRegularExport() {
        assertEquals(
            setOf(17L, 42L),
            initialExportChatSelection(
                chatIds = listOf(17L, 42L),
                preselectedChatId = null,
                selectAllWhenUnspecified = true,
            ),
        )
    }

    @Test
    fun exportSelectionAllowsCoreOnlyWhenSourceAndChatsAreSelected() {
        assertTrue(hasRequiredArchiveExportSelection(ArchiveSource.LITE, setOf(42L)))
    }

    @Test
    fun exportSelectionStillRequiresSourceAndAtLeastOneChat() {
        assertFalse(hasRequiredArchiveExportSelection(null, setOf(42L)))
        assertFalse(hasRequiredArchiveExportSelection(ArchiveSource.LITE, emptySet()))
    }
}
