package it.luigiscialpi.chatstat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class ArchiveImportDecisionsTest {
    private val conflictA = plan(1L, ArchiveChatDefault.SKIP, candidate(100L))
    private val conflictB = plan(2L, ArchiveChatDefault.SKIP, candidate(100L), candidate(101L))
    private val fresh = plan(3L, ArchiveChatDefault.ADD)
    private val plans = listOf(conflictA, conflictB, fresh)

    @Test
    fun conflictsAreEverythingExceptPlannedAdditions() {
        assertEquals(listOf(1L, 2L), ArchiveImportDecisions.conflicts(plans).map { it.incomingChatId })
    }

    @Test
    fun unansweredConflictsAreSkippedAndFreshChatsAdded() {
        val decisions = ArchiveImportDecisions.resolve(plans, emptyList())

        assertEquals(
            listOf(
                ArchiveChatDecision(1L, ArchiveChatAction.SKIP),
                ArchiveChatDecision(2L, ArchiveChatAction.SKIP),
                ArchiveChatDecision(3L, ArchiveChatAction.ADD),
            ),
            decisions,
        )
    }

    @Test
    fun explicitChoicesMapToMergerActions() {
        val decisions =
            ArchiveImportDecisions.resolve(
                plans,
                listOf(
                    ArchiveImportChatDecision(1L, ArchiveImportChatAction.MERGE, targetChatId = 100L),
                    ArchiveImportChatDecision(2L, ArchiveImportChatAction.ADD),
                ),
            )

        assertEquals(ArchiveChatDecision(1L, ArchiveChatAction.MERGE, existingChatId = 100L), decisions[0])
        assertEquals(ArchiveChatDecision(2L, ArchiveChatAction.ADD), decisions[1])
        assertEquals(ArchiveChatDecision(3L, ArchiveChatAction.ADD), decisions[2])
    }

    @Test
    fun replaceUsesTheChosenCandidate() {
        val decisions =
            ArchiveImportDecisions.resolve(
                plans,
                listOf(ArchiveImportChatDecision(2L, ArchiveImportChatAction.REPLACE, targetChatId = 101L)),
            )

        assertEquals(ArchiveChatDecision(2L, ArchiveChatAction.REPLACE, existingChatId = 101L), decisions[1])
    }

    @Test
    fun mergeWithoutAValidTargetIsRejected() {
        assertThrows(IOException::class.java) {
            ArchiveImportDecisions.resolve(plans, listOf(ArchiveImportChatDecision(1L, ArchiveImportChatAction.MERGE)))
        }
        assertThrows(IOException::class.java) {
            ArchiveImportDecisions.resolve(
                plans,
                listOf(ArchiveImportChatDecision(1L, ArchiveImportChatAction.MERGE, targetChatId = 999L)),
            )
        }
    }

    @Test
    fun sameTargetTwiceIsRejected() {
        assertThrows(IOException::class.java) {
            ArchiveImportDecisions.resolve(
                plans,
                listOf(
                    ArchiveImportChatDecision(1L, ArchiveImportChatAction.MERGE, targetChatId = 100L),
                    ArchiveImportChatDecision(2L, ArchiveImportChatAction.REPLACE, targetChatId = 100L),
                ),
            )
        }
    }

    @Test
    fun choicesForUnknownOrNonConflictingChatsAreRejected() {
        assertThrows(IOException::class.java) {
            ArchiveImportDecisions.resolve(plans, listOf(ArchiveImportChatDecision(3L, ArchiveImportChatAction.SKIP)))
        }
        assertThrows(IOException::class.java) {
            ArchiveImportDecisions.resolve(plans, listOf(ArchiveImportChatDecision(77L, ArchiveImportChatAction.SKIP)))
        }
        assertThrows(IOException::class.java) {
            ArchiveImportDecisions.resolve(
                plans,
                listOf(
                    ArchiveImportChatDecision(1L, ArchiveImportChatAction.SKIP),
                    ArchiveImportChatDecision(1L, ArchiveImportChatAction.ADD),
                ),
            )
        }
    }

    @Test
    fun resolveSelectionSkipsUnselectedAndValidatesAcceptedChats() {
        val decisions =
            ArchiveImportDecisions.resolveSelection(
                plans = plans,
                selection =
                    ArchiveImportSelection(
                        selectedChatIds = setOf(1L, 3L),
                        mediaTypes = ArchiveMediaType.entries.toSet(),
                        conflictDecisions = listOf(ArchiveImportChatDecision(1L, ArchiveImportChatAction.MERGE, targetChatId = 100L)),
                    ),
            )
        assertEquals(
            listOf(
                ArchiveChatDecision(1L, ArchiveChatAction.MERGE, existingChatId = 100L),
                ArchiveChatDecision(2L, ArchiveChatAction.SKIP),
                ArchiveChatDecision(3L, ArchiveChatAction.ADD),
            ),
            decisions,
        )

        assertThrows(IOException::class.java) {
            ArchiveImportDecisions.resolveSelection(
                plans = plans,
                selection =
                    ArchiveImportSelection(
                        selectedChatIds = emptySet(),
                        mediaTypes = emptySet(),
                        conflictDecisions = emptyList(),
                    ),
            )
        }
        assertThrows(IOException::class.java) {
            ArchiveImportDecisions.resolveSelection(
                plans = plans,
                selection =
                    ArchiveImportSelection(
                        selectedChatIds = setOf(1L),
                        mediaTypes = emptySet(),
                        conflictDecisions = listOf(ArchiveImportChatDecision(1L, ArchiveImportChatAction.SKIP)),
                    ),
            )
        }
        assertThrows(IOException::class.java) {
            ArchiveImportDecisions.resolveSelection(
                plans = plans,
                selection =
                    ArchiveImportSelection(
                        selectedChatIds = setOf(3L),
                        mediaTypes = emptySet(),
                        conflictDecisions = listOf(ArchiveImportChatDecision(1L, ArchiveImportChatAction.ADD)),
                    ),
            )
        }
    }

    private fun plan(
        incomingChatId: Long,
        default: ArchiveChatDefault,
        vararg candidates: ArchiveChatCandidate,
    ) = ArchiveChatMergePlan(
        incomingChatId = incomingChatId,
        subject = null,
        candidates = candidates.toList(),
        default = default,
    )

    private fun candidate(chatId: Long) =
        ArchiveChatCandidate(
            chatId = chatId,
            subject = null,
            accountKey = null,
            sharedRootMessages = 0,
            sameJid = true,
        )
}
