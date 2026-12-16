package it.luigiscialpi.chatstat.data.archive

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.util.UUID

data class ArchiveVolumeDocument(
    val source: ArchiveVolumeSource,
    val displayName: String,
    val header: ArchiveHeader,
    val sizeBytes: Long?,
)

data class ArchiveImportGroup(
    val archiveId: UUID,
    val volumes: List<ArchiveVolumeDocument>,
) {
    val core: ArchiveVolumeDocument?
        get() = volumes.singleOrNull { it.header.role == ArchiveVolumeRole.CORE }

    val mediaVolumes: List<ArchiveVolumeDocument>
        get() = volumes.filter { it.header.role == ArchiveVolumeRole.MEDIA }.sortedBy { it.header.volumeIndex }
}

enum class ArchiveImportStage {
    SCANNING,
    MEDIA,
    CORE,
    COMPLETE,
}

data class ArchiveImportProgress(
    val percent: Float?,
    val stage: ArchiveImportStage,
    val currentVolumeIndex: Int? = null,
    val totalVolumes: Int = 0,
    val fromPhone: Boolean = false,
)

data class ArchiveImportResult(
    val archiveId: UUID,
    val coreImported: Boolean,
    val importedMediaVolumeIndices: List<Int>,
    val missingMediaVolumeIndices: List<Int>,
    val liteModeReady: Boolean,
    /** Spazio liberato eliminando media di archivi non piu' referenziati (0 se nessuno). */
    val freedMediaBytes: Long = 0L,
    val skippedMediaVolumeIndices: List<Int> = emptyList(),
    val mediaFilteredByUser: Boolean = false,
)

class ArchiveReplacementConfirmationRequired :
    IOException("Replacing existing Lite data requires confirmation")

class ArchiveImportCancelledException :
    IOException("Archive import was cancelled before any data was changed")

/** Azione scelta dall'utente per una chat dell'archivio che coincide con chat gia' presenti. */
enum class ArchiveImportChatAction {
    SKIP,
    MERGE,
    REPLACE,
    ADD,
}

data class ArchiveImportCandidate(
    val chatId: Long,
    val title: String?,
    val messageCount: Long,
    val hasSharedMessages: Boolean,
    val sameJid: Boolean,
)

data class ArchiveImportChatConflict(
    val incomingChatId: Long,
    val title: String?,
    val messageCount: Long,
    val firstTimestampMs: Long?,
    val lastTimestampMs: Long?,
    val candidates: List<ArchiveImportCandidate>,
    val defaultAction: ArchiveImportChatAction,
    val defaultTargetChatId: Long?,
)

data class ArchiveImportPrompt(
    val archiveId: UUID,
    val newChatCount: Int,
    val conflicts: List<ArchiveImportChatConflict>,
)

data class ArchiveImportChatDecision(
    val incomingChatId: Long,
    val action: ArchiveImportChatAction,
    val targetChatId: Long? = null,
)

/** Chiede all'utente cosa fare con le chat in conflitto; null significa annulla. */
typealias ArchiveChatDecisionResolver = suspend (ArchiveImportPrompt) -> List<ArchiveImportChatDecision>?

class ArchiveInsufficientStorageException(
    val requiredBytes: Long,
    val availableBytes: Long,
) : IOException("Not enough free space to import archive")

sealed interface ArchiveImportJobState {
    data object Idle : ArchiveImportJobState

    data class Running(
        val archiveId: UUID,
        val progress: ArchiveImportProgress,
    ) : ArchiveImportJobState

    data class AwaitingChatDecisions(
        val prompt: ArchiveImportPrompt,
    ) : ArchiveImportJobState

    data class AwaitingImportSelection(
        val prompt: ArchiveImportSelectionPrompt,
    ) : ArchiveImportJobState

    data class AwaitingOwnerSelection(
        val prompt: ArchiveImportOwnerSelectionPrompt,
    ) : ArchiveImportJobState

    data class Completed(
        val result: ArchiveImportResult,
    ) : ArchiveImportJobState

    data class Failed(
        val error: Exception,
    ) : ArchiveImportJobState
}

object ArchiveImportStatus {
    private val mutableState = MutableStateFlow<ArchiveImportJobState>(ArchiveImportJobState.Idle)
    val state: StateFlow<ArchiveImportJobState> = mutableState.asStateFlow()
    private val lock = Any()
    private var pendingDecisions: CompletableDeferred<List<ArchiveImportChatDecision>?>? = null
    private var pendingSelection: CompletableDeferred<ArchiveImportSelection?>? = null
    private var pendingOwnerSelection: CompletableDeferred<ArchiveImportOwnerSelection?>? = null

    fun publish(state: ArchiveImportJobState) {
        mutableState.value = state
    }

    fun reset() {
        cancelDecisions()
        cancelSelection()
        cancelOwnerSelection()
        mutableState.value = ArchiveImportJobState.Idle
    }

    /** Pubblica la richiesta di scelta e sospende finche' l'interfaccia risponde (null = annulla). */
    suspend fun awaitDecisions(prompt: ArchiveImportPrompt): List<ArchiveImportChatDecision>? {
        val deferred = CompletableDeferred<List<ArchiveImportChatDecision>?>()
        synchronized(lock) { pendingDecisions = deferred }
        publish(ArchiveImportJobState.AwaitingChatDecisions(prompt))
        try {
            return deferred.await()
        } finally {
            synchronized(lock) {
                if (pendingDecisions === deferred) pendingDecisions = null
            }
        }
    }

    suspend fun awaitSelection(prompt: ArchiveImportSelectionPrompt): ArchiveImportSelection? {
        val deferred = CompletableDeferred<ArchiveImportSelection?>()
        synchronized(lock) { pendingSelection = deferred }
        publish(ArchiveImportJobState.AwaitingImportSelection(prompt))
        try {
            return deferred.await()
        } finally {
            synchronized(lock) {
                if (pendingSelection === deferred) pendingSelection = null
            }
        }
    }

    suspend fun awaitOwnerSelection(prompt: ArchiveImportOwnerSelectionPrompt): ArchiveImportOwnerSelection? {
        val deferred = CompletableDeferred<ArchiveImportOwnerSelection?>()
        synchronized(lock) { pendingOwnerSelection = deferred }
        publish(ArchiveImportJobState.AwaitingOwnerSelection(prompt))
        try {
            return deferred.await()
        } finally {
            synchronized(lock) {
                if (pendingOwnerSelection === deferred) pendingOwnerSelection = null
            }
        }
    }

    fun submitDecisions(decisions: List<ArchiveImportChatDecision>): Boolean = completePending(decisions)

    fun cancelDecisions(): Boolean = completePending(null)

    fun submitSelection(selection: ArchiveImportSelection): Boolean = completePendingSelection(selection)

    fun cancelSelection(): Boolean = completePendingSelection(null)

    fun submitOwnerSelection(selection: ArchiveImportOwnerSelection): Boolean = completePendingOwnerSelection(selection)

    fun cancelOwnerSelection(): Boolean = completePendingOwnerSelection(null)

    private fun completePending(decisions: List<ArchiveImportChatDecision>?): Boolean {
        val deferred = synchronized(lock) { pendingDecisions } ?: return false
        return deferred.complete(decisions)
    }

    private fun completePendingSelection(selection: ArchiveImportSelection?): Boolean {
        val deferred = synchronized(lock) { pendingSelection } ?: return false
        return deferred.complete(selection)
    }

    private fun completePendingOwnerSelection(selection: ArchiveImportOwnerSelection?): Boolean {
        val deferred = synchronized(lock) { pendingOwnerSelection } ?: return false
        return deferred.complete(selection)
    }
}
