package it.luigiscialpi.chatstat.data.archive

import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID

class ArchiveStreamsTest {
    @Test
    fun plainFactoryPassesUnencryptedStreamsThrough() {
        val header =
            ArchiveHeader(
                role = ArchiveVolumeRole.CORE,
                volumeIndex = 0,
                archiveId = UUID.randomUUID(),
            )
        val output = ByteArrayOutputStream()
        val input = ByteArrayInputStream(byteArrayOf())

        assertSame(output, PlainArchiveStreamFactory.wrapOutput(output, header, null))
        assertSame(input, PlainArchiveStreamFactory.wrapInput(input, header, null))
    }

    @Test
    fun plainFactoryRejectsPassphrasesAndEncryptedHeaders() {
        val clearHeader =
            ArchiveHeader(
                role = ArchiveVolumeRole.CORE,
                volumeIndex = 0,
                archiveId = UUID.randomUUID(),
            )
        val encryptedHeader =
            ArchiveHeader(
                role = ArchiveVolumeRole.CORE,
                volumeIndex = 0,
                archiveId = UUID.randomUUID(),
                encrypted = true,
                kdfId = ArchiveHeader.PBKDF2_HMAC_SHA256,
                iterations = ArchiveHeader.MIN_PBKDF2_ITERATIONS,
                salt = ByteArray(ArchiveHeader.SALT_SIZE_BYTES),
            )

        assertThrows(ArchiveEncryptionUnavailableException::class.java) {
            PlainArchiveStreamFactory.wrapOutput(ByteArrayOutputStream(), clearHeader, charArrayOf('x'))
        }
        assertThrows(ArchiveEncryptionUnavailableException::class.java) {
            PlainArchiveStreamFactory.wrapInput(ByteArrayInputStream(byteArrayOf()), encryptedHeader, null)
        }
    }
}
