package it.luigiscialpi.chatstat.data.archive

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

enum class ArchiveExportStage {
    PLANNING,
    MEDIA,
    CORE_PREPARATION,
    CORE,
    COMPLETE,
}

data class ArchiveExportProgress(
    val stage: ArchiveExportStage,
    val percent: Float? = null,
    val volumeIndex: Int? = null,
    val totalVolumes: Int? = null,
)

data class ArchiveFullExportResult(
    val archiveId: UUID,
    val manifest: ArchiveManifest,
    val volumes: List<ArchiveCompletedVolume>,
)

sealed interface ArchiveExportJobState {
    data object Idle : ArchiveExportJobState

    data class Running(
        val archiveId: UUID,
        val progress: ArchiveExportProgress,
    ) : ArchiveExportJobState

    data class Interrupted(
        val archiveId: UUID,
    ) : ArchiveExportJobState

    data class Completed(
        val result: ArchiveFullExportResult,
    ) : ArchiveExportJobState

    data class Failed(
        val error: Exception,
    ) : ArchiveExportJobState
}

object ArchiveExportStatus {
    private val mutableState = MutableStateFlow<ArchiveExportJobState>(ArchiveExportJobState.Idle)
    val state: StateFlow<ArchiveExportJobState> = mutableState.asStateFlow()

    fun publish(state: ArchiveExportJobState) {
        mutableState.value = state
    }

    fun reset() {
        mutableState.value = ArchiveExportJobState.Idle
    }
}
