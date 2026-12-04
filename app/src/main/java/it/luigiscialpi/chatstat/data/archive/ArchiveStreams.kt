package it.luigiscialpi.chatstat.data.archive

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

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
