package it.luigiscialpi.chatstat.data.archive

import android.os.StatFs
import java.io.File

internal class ArchiveStorageGuard(
    private val filesDir: File,
) {
    fun requireSpace(requiredBytes: Long) {
        val availableBytes = StatFs(filesDir.absolutePath).availableBytes
        val requiredWithReserve =
            if (requiredBytes > Long.MAX_VALUE - RESERVE_BYTES) {
                Long.MAX_VALUE
            } else {
                requiredBytes + RESERVE_BYTES
            }

        if (availableBytes < requiredWithReserve) {
            throw ArchiveInsufficientStorageException(requiredWithReserve, availableBytes)
        }
    }

    fun requireChunkSpace(chunkBytes: Int) {
        requireSpace(chunkBytes.toLong())
    }

    private companion object {
        const val RESERVE_BYTES = 32L * 1024L * 1024L
    }
}
