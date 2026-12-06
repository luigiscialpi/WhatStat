package it.luigiscialpi.chatstat.data.archive

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

internal class ArchiveProgressInputStream(
    input: InputStream,
    private val sizeBytes: Long?,
    private val onProgress: (Float) -> Unit,
) : FilterInputStream(input) {
    private var bytesRead = 0L
    private var lastPercent = 0

    override fun read(): Int {
        val result = `in`.read()
        if (result >= 0) reportRead(1)
        return result
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val result = `in`.read(buffer, offset, length)
        if (result > 0) reportRead(result.toLong())
        return result
    }

    override fun skip(count: Long): Long {
        val result = `in`.skip(count)
        if (result > 0) reportRead(result)
        return result
    }

    private fun reportRead(count: Long) {
        val size = sizeBytes?.takeIf { it > 0 } ?: return
        bytesRead += count
        val percent = (bytesRead.toDouble() * 100 / size).toInt().coerceIn(0, 99)
        if (percent > lastPercent) {
            lastPercent = percent
            onProgress(percent / 100f)
        }
    }
}

interface ArchiveStreamFactory {
    fun wrapOutput(
        output: OutputStream,
        header: ArchiveHeader,
        passphrase: CharArray?,
    ): OutputStream

    fun wrapInput(
        input: InputStream,
        header: ArchiveHeader,
        passphrase: CharArray?,
    ): InputStream
}

object PlainArchiveStreamFactory : ArchiveStreamFactory {
    override fun wrapOutput(
        output: OutputStream,
        header: ArchiveHeader,
        passphrase: CharArray?,
    ): OutputStream {
        ensureUnencrypted(header, passphrase)
        return output
    }

    override fun wrapInput(
        input: InputStream,
        header: ArchiveHeader,
        passphrase: CharArray?,
    ): InputStream {
        ensureUnencrypted(header, passphrase)
        return input
    }

    private fun ensureUnencrypted(
        header: ArchiveHeader,
        passphrase: CharArray?,
    ) {
        if (header.encrypted || passphrase != null) {
            throw ArchiveEncryptionUnavailableException()
        }
    }
}

class ArchiveEncryptionUnavailableException :
    IOException("Archive encryption is not available")
