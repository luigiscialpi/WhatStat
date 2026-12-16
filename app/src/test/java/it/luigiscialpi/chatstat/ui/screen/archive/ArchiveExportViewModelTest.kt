package it.luigiscialpi.chatstat.ui.screen.archive

import org.junit.Assert.assertEquals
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
}
