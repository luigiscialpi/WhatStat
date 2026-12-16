package it.luigiscialpi.chatstat.ui.screen.archive

import it.luigiscialpi.chatstat.data.archive.ArchiveImportChatAction
import it.luigiscialpi.chatstat.data.archive.ArchiveImportChatDecision
import it.luigiscialpi.chatstat.data.archive.ArchiveImportChatEntry
import it.luigiscialpi.chatstat.data.archive.ArchiveImportMediaStat
import it.luigiscialpi.chatstat.data.archive.ArchiveImportSelection
import it.luigiscialpi.chatstat.data.archive.ArchiveImportSelectionPrompt
import it.luigiscialpi.chatstat.data.archive.ArchiveMediaType

internal data class ArchiveImportSelectionState(
    val prompt: ArchiveImportSelectionPrompt,
    val selectedChatIds: Set<Long>,
    val mediaTypes: Set<ArchiveMediaType>,
    val conflictChoices: Map<Long, ArchiveImportChatChoice>,
    val searchQuery: String = "",
) {
    val visibleChats: List<ArchiveImportChatEntry>
        get() {
            val needle = normalizeChatSearchText(searchQuery)
            if (needle.isEmpty()) return prompt.chats
            return prompt.chats.filter { entry ->
                normalizeChatSearchText(entry.title.orEmpty()).contains(needle)
            }
        }

    val mediaCountsForSelectedChats: Map<ArchiveMediaType, ArchiveImportMediaStat>
        get() {
            val totals = mutableMapOf<ArchiveMediaType, Pair<Int, Long>>()
            prompt.chats
                .asSequence()
                .filter { it.incomingChatId in selectedChatIds }
                .forEach { entry ->
                    entry.mediaStats.forEach { (type, stat) ->
                        val prev = totals[type] ?: (0 to 0L)
                        totals[type] = (prev.first + stat.count) to (prev.second + stat.bytes)
                    }
                }
            return ArchiveMediaType.entries.associateWith { type ->
                val pair = totals[type] ?: (0 to 0L)
                ArchiveImportMediaStat(pair.first, pair.second)
            }
        }

    val estimatedMediaBytes: Long
        get() =
            mediaCountsForSelectedChats
                .filterKeys { it in mediaTypes }
                .values
                .sumOf { it.bytes }

    val acceptedChatCount: Int
        get() = acceptedChatIds().size

    val hasRepeatedTarget: Boolean
        get() {
            val targets =
                prompt.chats
                    .asSequence()
                    .filter { it.incomingChatId in selectedChatIds && it.conflict != null }
                    .mapNotNull { entry ->
                        val choice = conflictChoices[entry.incomingChatId] ?: return@mapNotNull null
                        if (choice.action == ArchiveImportChatAction.MERGE ||
                            choice.action == ArchiveImportChatAction.REPLACE
                        ) {
                            choice.targetChatId
                        } else {
                            null
                        }
                    }.toList()
            return targets.size != targets.toSet().size
        }

    val canStart: Boolean
        get() {
            if (selectedChatIds.isEmpty() || hasRepeatedTarget) return false
            val allSelectedConflictsValid =
                prompt.chats
                    .filter { it.incomingChatId in selectedChatIds && it.conflict != null }
                    .all { entry ->
                        val choice = conflictChoices[entry.incomingChatId] ?: return@all false
                        when (choice.action) {
                            ArchiveImportChatAction.SKIP,
                            ArchiveImportChatAction.ADD,
                            -> true
                            ArchiveImportChatAction.MERGE,
                            ArchiveImportChatAction.REPLACE,
                            -> choice.targetChatId != null
                        }
                    }
            return allSelectedConflictsValid && acceptedChatIds().isNotEmpty()
        }

    fun toggleChat(chatId: Long): ArchiveImportSelectionState {
        val nextSelected =
            if (chatId in selectedChatIds) {
                selectedChatIds - chatId
            } else {
                selectedChatIds + chatId
            }
        return copy(selectedChatIds = nextSelected)
    }

    fun setVisibleSelected(selected: Boolean): ArchiveImportSelectionState =
        copy(
            selectedChatIds =
                applyChatSelection(
                    current = selectedChatIds,
                    chatIds = visibleChats.map { it.incomingChatId },
                    selected = selected,
                ),
        )

    fun toggleMediaType(type: ArchiveMediaType): ArchiveImportSelectionState {
        val nextTypes =
            if (type in mediaTypes) {
                mediaTypes - type
            } else {
                mediaTypes + type
            }
        return copy(mediaTypes = nextTypes)
    }

    fun setConflictChoice(
        chatId: Long,
        choice: ArchiveImportChatChoice,
    ): ArchiveImportSelectionState =
        copy(conflictChoices = conflictChoices + (chatId to choice))

    fun toSelection(): ArchiveImportSelection {
        val acceptedIds = acceptedChatIds()
        val conflictDecisions =
            prompt.chats
                .asSequence()
                .filter { it.incomingChatId in acceptedIds && it.conflict != null }
                .map { entry ->
                    val choice = requireNotNull(conflictChoices[entry.incomingChatId])
                    val needsTarget =
                        choice.action == ArchiveImportChatAction.MERGE ||
                            choice.action == ArchiveImportChatAction.REPLACE
                    ArchiveImportChatDecision(
                        incomingChatId = entry.incomingChatId,
                        action = choice.action,
                        targetChatId = choice.targetChatId.takeIf { needsTarget },
                    )
                }.toList()
        return ArchiveImportSelection(
            selectedChatIds = acceptedIds,
            mediaTypes = mediaTypes,
            conflictDecisions = conflictDecisions,
        )
    }

    private fun acceptedChatIds(): Set<Long> =
        prompt.chats
            .asSequence()
            .filter { it.incomingChatId in selectedChatIds }
            .filter { entry ->
                if (entry.conflict == null) {
                    true
                } else {
                    val choice = conflictChoices[entry.incomingChatId]
                    choice != null && choice.action != ArchiveImportChatAction.SKIP
                }
            }.map { it.incomingChatId }
            .toSet()

    companion object {
        fun create(prompt: ArchiveImportSelectionPrompt): ArchiveImportSelectionState =
            ArchiveImportSelectionState(
                prompt = prompt,
                selectedChatIds =
                    prompt.chats
                        .asSequence()
                        .filter { it.conflict == null }
                        .map { it.incomingChatId }
                        .toSet(),
                mediaTypes = ArchiveMediaType.entries.toSet(),
                conflictChoices = emptyMap(),
            )
    }
}
