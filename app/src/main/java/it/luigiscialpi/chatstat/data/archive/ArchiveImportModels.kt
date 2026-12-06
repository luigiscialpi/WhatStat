package it.luigiscialpi.chatstat.data.archive

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.util.UUID

data class ArchiveVolumeDocument(
    val uri: Uri,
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
)

data class ArchiveImportResult(
    val archiveId: UUID,
    val coreImported: Boolean,
    val importedMediaVolumeIndices: List<Int>,
    val missingMediaVolumeIndices: List<Int>,
    val liteModeReady: Boolean,
)

class ArchiveReplacementConfirmationRequired :
    IOException("Replacing existing Lite data requires confirmation")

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

    data class AwaitingReplacementConfirmation(
        val group: ArchiveImportGroup,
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

    fun publish(state: ArchiveImportJobState) {
        mutableState.value = state
    }

    fun reset() {
        mutableState.value = ArchiveImportJobState.Idle
    }
}
