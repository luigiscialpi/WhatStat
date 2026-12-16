package it.luigiscialpi.chatstat.data.archive

import java.util.UUID

data class ArchiveImportMediaStat(
    val count: Int,
    val bytes: Long,
)

data class ArchiveImportChatEntry(
    val incomingChatId: Long,
    val title: String?,
    val messageCount: Long,
    val firstTimestampMs: Long?,
    val lastTimestampMs: Long?,
    val mediaStats: Map<ArchiveMediaType, ArchiveImportMediaStat>,
    val conflict: ArchiveImportChatConflict?,
)

data class ArchiveImportSelectionPrompt(
    val archiveId: UUID,
    val chats: List<ArchiveImportChatEntry>,
    val hasMediaVolumes: Boolean,
)

data class ArchiveImportSelection(
    val selectedChatIds: Set<Long>,
    val mediaTypes: Set<ArchiveMediaType>,
    val conflictDecisions: List<ArchiveImportChatDecision>,
)

data class ArchiveImportIdentityOption(
    val jid: String,
    val displayName: String,
)

data class ArchiveImportOwnerSelectionPrompt(
    val archiveId: UUID,
    val identities: List<ArchiveImportIdentityOption>,
)

data class ArchiveImportOwnerSelection(
    val jid: String?,
    val archiveAuthorName: String,
)

internal data class ArchiveMediaFilter(
    val allowedEntryNames: Set<String>,
    val estimatedBytes: Long,
)

typealias ArchiveImportSelectionResolver = suspend (ArchiveImportSelectionPrompt) -> ArchiveImportSelection?
typealias ArchiveImportOwnerSelectionResolver = suspend (ArchiveImportOwnerSelectionPrompt) -> ArchiveImportOwnerSelection?
