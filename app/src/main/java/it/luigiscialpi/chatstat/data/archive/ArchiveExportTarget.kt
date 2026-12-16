package it.luigiscialpi.chatstat.data.archive

import java.io.OutputStream
import java.util.UUID

/** Where the export volumes are written. */
interface ArchiveExportTarget {
    /** True when the volumes stay on this phone. */
    val onPhone: Boolean
        get() = false

    /** True when the destination uses the same disk as the app storage. */
    val sharesInternalStorage: Boolean
        get() = false

    /** @return bytes the destination can still accept */
    suspend fun availableBytes(): Long

    suspend fun sendVolume(
        header: ArchiveHeader,
        onProgress: (Long) -> Unit = {},
        writeVolume: suspend (OutputStream) -> Unit,
    ): PcArchiveTransferResult

    /** False when a volume recorded as written is no longer there. */
    suspend fun hasVolume(
        fileName: String,
        bytes: Long,
    ): Boolean = true

    /** Removes a volume already written at the destination, e.g. on cancellation. */
    suspend fun deleteVolume(fileName: String) = Unit
}

fun archiveVolumeFileName(
    archiveId: UUID,
    role: ArchiveVolumeRole,
    volumeIndex: Int,
): String =
    when (role) {
        ArchiveVolumeRole.CORE -> "chatstat-$archiveId-core.chatstat"
        ArchiveVolumeRole.MEDIA -> "chatstat-$archiveId-media-${volumeIndex.toString().padStart(3, '0')}.chatstat"
    }

/** Streams the volumes to the desktop receiver over USB. */
class PcArchiveExportTarget(
    private val session: PcArchiveTransferClient.Session,
) : ArchiveExportTarget {
    override suspend fun availableBytes(): Long = session.checkReady()

    override suspend fun sendVolume(
        header: ArchiveHeader,
        onProgress: (Long) -> Unit,
        writeVolume: suspend (OutputStream) -> Unit,
    ): PcArchiveTransferResult = session.sendVolume(header, onProgress, writeVolume)
}
