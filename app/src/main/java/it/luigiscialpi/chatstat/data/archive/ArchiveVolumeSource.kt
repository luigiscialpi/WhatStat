package it.luigiscialpi.chatstat.data.archive

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.Closeable
import java.io.FilterInputStream
import java.io.InputStream

sealed interface ArchiveVolumeSource {
    data class Saf(
        val uri: Uri,
    ) : ArchiveVolumeSource

    data class Pc(
        val port: Int,
        val pairingCode: String,
        val volume: PcArchiveVolumeInfo,
    ) : ArchiveVolumeSource
}

internal class ArchiveVolumeInput(
    val stream: InputStream,
    private val session: PcArchiveTransferClient.Session? = null,
) : Closeable {
    override fun close() {
        try {
            stream.close()
        } finally {
            session?.close()
        }
    }
}

internal class NonClosingInputStream(
    input: InputStream,
) : FilterInputStream(input) {
    override fun close() = Unit
}

internal suspend fun drainArchivePayload(input: InputStream) {
    val coroutineContext = currentCoroutineContext()
    val buffer = ByteArray(256 * 1024)
    while (true) {
        coroutineContext.ensureActive()
        if (input.read(buffer) < 0) return
    }
}

internal suspend fun ArchiveVolumeSource.openInput(
    context: Context,
    transferClient: PcArchiveTransferClient,
): ArchiveVolumeInput? =
    when (this) {
        is ArchiveVolumeSource.Saf ->
            context.contentResolver.openInputStream(uri)?.let(::ArchiveVolumeInput)
        is ArchiveVolumeSource.Pc -> {
            val session = transferClient.openSession(port, pairingCode)
            try {
                ArchiveVolumeInput(session.openVolumeStream(volume), session)
            } catch (e: Exception) {
                session.close()
                throw e
            }
        }
    }
