package it.luigiscialpi.chatstat.data.archive

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import kotlin.math.roundToLong

enum class ArchiveExportStage {
    PLANNING,
    AWAITING_CONFIRMATION,
    MEDIA,
    CORE_PREPARATION,
    CORE,
    COMPLETE,
}

data class ArchiveExportSummary(
    val fileCount: Int,
    val totalBytes: Long,
    val mediaVolumeCount: Int,
    val totalVolumeCount: Int,
    val estimatedDurationMs: Long,
    val receiverFreeBytes: Long,
    /** Only for exports to the phone. */
    val phoneSpace: PhoneExportSpace? = null,
)

private const val FILE_OVERHEAD_MS = 7L
private const val PACKING_BYTES_PER_SECOND = 32L * 1024L * 1024L
private const val USB_OVERHEAD_MULTIPLIER = 1.14

fun estimateArchiveExportDurationMs(
    fileCount: Int,
    totalBytes: Long,
    overUsb: Boolean = true,
): Long {
    val safeFiles = fileCount.coerceAtLeast(0).toLong()
    val safeBytes = totalBytes.coerceAtLeast(0L)
    val packingMs = safeFiles * FILE_OVERHEAD_MS + (safeBytes * 1000L) / PACKING_BYTES_PER_SECOND
    return if (overUsb) (packingMs * USB_OVERHEAD_MULTIPLIER).roundToLong() else packingMs
}

fun buildArchiveExportSummary(
    plan: ArchiveMediaPlan,
    receiverFreeBytes: Long,
    phoneSpace: PhoneExportSpace? = null,
): ArchiveExportSummary {
    val totalBytes = plan.totalBytes
    val mediaVolumes = plan.volumeCount
    return ArchiveExportSummary(
        fileCount = plan.entries.size,
        totalBytes = totalBytes,
        mediaVolumeCount = mediaVolumes,
        totalVolumeCount = mediaVolumes + 1,
        estimatedDurationMs =
            estimateArchiveExportDurationMs(plan.entries.size, totalBytes, overUsb = phoneSpace == null),
        receiverFreeBytes = receiverFreeBytes.coerceAtLeast(0L),
        phoneSpace = phoneSpace,
    )
}

data class ArchiveExportProgress(
    val stage: ArchiveExportStage,
    val percent: Float? = null,
    val volumeIndex: Int? = null,
    val totalVolumes: Int? = null,
    val toPhone: Boolean = false,
)

data class ArchiveFullExportResult(
    val archiveId: UUID,
    val manifest: ArchiveManifest,
    val volumes: List<ArchiveCompletedVolume>,
    val toPhone: Boolean = false,
)

sealed interface ArchiveExportJobState {
    data object Idle : ArchiveExportJobState

    data class Running(
        val archiveId: UUID,
        val progress: ArchiveExportProgress,
    ) : ArchiveExportJobState

    data class AwaitingConfirmation(
        val archiveId: UUID,
        val summary: ArchiveExportSummary,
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
