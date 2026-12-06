package it.luigiscialpi.chatstat.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID

class ArchiveStreamsTest {
    @Test
    fun reportsReadProgressWithoutClaimingImportCompletion() {
        val updates = mutableListOf<Float>()
        val input = ArchiveProgressInputStream(ByteArrayInputStream(ByteArray(100)), 100, updates::add)

        assertEquals(25, input.read(ByteArray(25)))
        assertEquals(0, input.read())
        assertEquals(24L, input.skip(24))
        assertEquals(50, input.read(ByteArray(50)))
        assertEquals(-1, input.read())
        assertEquals(listOf(0.25f, 0.26f, 0.5f, 0.99f), updates)
    }

    @Test
    fun doesNotReportPercentageWhenSizeIsUnknownOrZero() {
        for (size in listOf(null, 0L)) {
            val updates = mutableListOf<Float>()
            val input = ArchiveProgressInputStream(ByteArrayInputStream(ByteArray(10)), size, updates::add)
            input.read(ByteArray(10))
            assertEquals(emptyList<Float>(), updates)
        }
    }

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
