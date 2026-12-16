package it.luigiscialpi.chatstat.ui.screen.archive

import it.luigiscialpi.chatstat.data.archive.ArchiveImportCandidate
import it.luigiscialpi.chatstat.data.archive.ArchiveImportChatAction
import it.luigiscialpi.chatstat.data.archive.ArchiveImportChatConflict
import it.luigiscialpi.chatstat.data.archive.ArchiveImportChatEntry
import it.luigiscialpi.chatstat.data.archive.ArchiveImportMediaStat
import it.luigiscialpi.chatstat.data.archive.ArchiveImportSelectionPrompt
import it.luigiscialpi.chatstat.data.archive.ArchiveMediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ArchiveImportSelectionStateTest {
    private val freshA =
        ArchiveImportChatEntry(
            incomingChatId = 1L,
            title = "Alice",
            messageCount = 10L,
            firstTimestampMs = null,
            lastTimestampMs = null,
            mediaStats = mapOf(ArchiveMediaType.IMAGE to ArchiveImportMediaStat(2, 500L)),
            conflict = null,
        )
    private val freshB =
        ArchiveImportChatEntry(
            incomingChatId = 2L,
            title = "Bob",
            messageCount = 5L,
            firstTimestampMs = null,
            lastTimestampMs = null,
            mediaStats = mapOf(ArchiveMediaType.VIDEO to ArchiveImportMediaStat(1, 1_200L)),
            conflict = null,
        )
    private val conflictC =
        ArchiveImportChatEntry(
            incomingChatId = 3L,
            title = "Charlie",
            messageCount = 8L,
            firstTimestampMs = null,
            lastTimestampMs = null,
            mediaStats = mapOf(ArchiveMediaType.AUDIO to ArchiveImportMediaStat(3, 300L)),
            conflict =
                ArchiveImportChatConflict(
                    incomingChatId = 3L,
                    title = "Charlie",
                    messageCount = 8L,
                    firstTimestampMs = null,
                    lastTimestampMs = null,
                    candidates = listOf(ArchiveImportCandidate(100L, "Charlie", 4L, false, true)),
                    defaultAction = ArchiveImportChatAction.SKIP,
                    defaultTargetChatId = 100L,
                ),
        )
    private val prompt =
        ArchiveImportSelectionPrompt(
            archiveId = UUID.randomUUID(),
            chats = listOf(freshA, freshB, conflictC),
            hasMediaVolumes = true,
        )

    @Test
    fun initialStateSelectsFreshChatsAndAllMediaTypes() {
        val state = ArchiveImportSelectionState.create(prompt)

        assertEquals(setOf(1L, 2L), state.selectedChatIds)
        assertEquals(ArchiveMediaType.entries.toSet(), state.mediaTypes)
        assertTrue(state.canStart)
        assertEquals(1_700L, state.estimatedMediaBytes)
    }

    @Test
    fun visibleSelectionRespectsSearchQuery() {
        val initial = ArchiveImportSelectionState.create(prompt)
        val filtered = initial.copy(searchQuery = "ali").setVisibleSelected(false)

        assertEquals(setOf(2L), filtered.selectedChatIds)
        assertEquals(1_200L, filtered.estimatedMediaBytes)
    }

    @Test
    fun conflictRequiresExplicitActionBeforeStart() {
        val state = ArchiveImportSelectionState.create(prompt).toggleChat(3L)
        assertFalse(state.canStart)

        val resolved =
            state.setConflictChoice(
                3L,
                ArchiveImportChatChoice(ArchiveImportChatAction.MERGE, targetChatId = 100L),
            )
        assertTrue(resolved.canStart)
        assertEquals(setOf(1L, 2L, 3L), resolved.toSelection().selectedChatIds)
        assertEquals(1, resolved.toSelection().conflictDecisions.size)
    }

    @Test
    fun repeatedConflictTargetsDisableStart() {
        val secondConflict =
            conflictC.copy(
                incomingChatId = 4L,
                conflict = conflictC.conflict!!.copy(incomingChatId = 4L),
            )
        val multiPrompt = prompt.copy(chats = listOf(freshA, conflictC, secondConflict))
        val state =
            ArchiveImportSelectionState.create(multiPrompt)
                .toggleChat(3L)
                .toggleChat(4L)
                .setConflictChoice(3L, ArchiveImportChatChoice(ArchiveImportChatAction.MERGE, 100L))
                .setConflictChoice(4L, ArchiveImportChatChoice(ArchiveImportChatAction.REPLACE, 100L))

        assertTrue(state.hasRepeatedTarget)
        assertFalse(state.canStart)
    }
}
