package it.luigiscialpi.chatstat.data.archive

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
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

    @Test
    fun encryptedStreamRoundTripsWithCorrectPassphraseAndHeaderIterations() {
        val header = encryptedHeader(iterations = 650_000)
        val payload = "ChatStat encrypted payload".toByteArray(Charsets.UTF_8)
        val archiveBytes = writeArchive(header, payload, "correct-horse-battery".toCharArray())

        val input = ByteArrayInputStream(archiveBytes)
        val readHeader = ArchiveHeader.readFrom(input)
        assertTrue(readHeader.encrypted)
        assertEquals(650_000, readHeader.iterations)

        val decrypted =
            EncryptedArchiveStreamFactory
                .wrapInput(input, readHeader, "correct-horse-battery".toCharArray())
                .use { it.readBytes() }
        assertArrayEquals(payload, decrypted)
    }

    @Test
    fun encryptedStreamRejectsWrongPassphrase() {
        val header = encryptedHeader()
        val archiveBytes = writeArchive(header, "secret".toByteArray(), "right-pass".toCharArray())

        val input = ByteArrayInputStream(archiveBytes)
        val readHeader = ArchiveHeader.readFrom(input)
        assertThrows(ArchiveDecryptionException::class.java) {
            EncryptedArchiveStreamFactory
                .wrapInput(input, readHeader, "wrong-pass".toCharArray())
                .use { it.readBytes() }
        }
    }

    @Test
    fun encryptedStreamRejectsTruncatedPayload() {
        val header = encryptedHeader()
        val archiveBytes = writeArchive(header, ByteArray(1024) { it.toByte() }, "pass123".toCharArray())
        val truncated = archiveBytes.copyOf(archiveBytes.size - 10)

        val input = ByteArrayInputStream(truncated)
        val readHeader = ArchiveHeader.readFrom(input)
        assertThrows(ArchiveDecryptionException::class.java) {
            EncryptedArchiveStreamFactory
                .wrapInput(input, readHeader, "pass123".toCharArray())
                .use { it.readBytes() }
        }
    }

    @Test
    fun encryptedStreamRejectsModifiedByteInMiddle() {
        val header = encryptedHeader()
        val archiveBytes = writeArchive(header, ByteArray(4096) { it.toByte() }, "pass123".toCharArray())
        val tampered = archiveBytes.copyOf()
        val targetIndex = tampered.size / 2
        tampered[targetIndex] = (tampered[targetIndex].toInt() xor 0xFF).toByte()

        val input = ByteArrayInputStream(tampered)
        val readHeader = ArchiveHeader.readFrom(input)
        assertThrows(ArchiveDecryptionException::class.java) {
            EncryptedArchiveStreamFactory
                .wrapInput(input, readHeader, "pass123".toCharArray())
                .use { it.readBytes() }
        }
    }

    @Test
    fun encryptedStreamRoundTripsEmptyPayload() {
        val header = encryptedHeader()
        val archiveBytes = writeArchive(header, ByteArray(0), "empty-pass".toCharArray())

        val input = ByteArrayInputStream(archiveBytes)
        val readHeader = ArchiveHeader.readFrom(input)
        val decrypted =
            EncryptedArchiveStreamFactory
                .wrapInput(input, readHeader, "empty-pass".toCharArray())
                .use { it.readBytes() }
        assertArrayEquals(ByteArray(0), decrypted)
    }

    @Test
    fun encryptedStreamRoundTripsMultiSegmentPayloadOverThreeMegabytes() {
        val header = encryptedHeader()
        val largePayload = ByteArray(3 * 1024 * 1024 + 512 * 1024) { index -> (index * 31).toByte() }
        val archiveBytes = writeArchive(header, largePayload, "multi-segment-pass".toCharArray())

        val input = ByteArrayInputStream(archiveBytes)
        val readHeader = ArchiveHeader.readFrom(input)
        val decrypted =
            EncryptedArchiveStreamFactory
                .wrapInput(input, readHeader, "multi-segment-pass".toCharArray())
                .use { it.readBytes() }
        assertArrayEquals(largePayload, decrypted)
    }

    @Test
    fun passphraseHolderTakesOnceAndWipesOnClear() {
        ArchivePassphraseHolder.clear()
        val original = "secret-pass".toCharArray()
        ArchivePassphraseHolder.putExport("job-1", original)
        original.fill('\u0000')

        val taken = ArchivePassphraseHolder.takeExport("job-1")!!
        assertArrayEquals("secret-pass".toCharArray(), taken)
        assertNull(ArchivePassphraseHolder.takeExport("job-1"))

        ArchivePassphraseHolder.putImport("job-2", "import-pass".toCharArray())
        ArchivePassphraseHolder.clear()
        assertNull(ArchivePassphraseHolder.takeImport("job-2"))
    }

    private fun encryptedHeader(iterations: Int = ArchiveHeader.MIN_PBKDF2_ITERATIONS): ArchiveHeader =
        ArchiveHeader(
            role = ArchiveVolumeRole.MEDIA,
            volumeIndex = 1,
            archiveId = UUID.randomUUID(),
            encrypted = true,
            kdfId = ArchiveHeader.PBKDF2_HMAC_SHA256,
            iterations = iterations,
            salt = ByteArray(ArchiveHeader.SALT_SIZE_BYTES) { index -> (index + 1).toByte() },
        )

    private fun writeArchive(
        header: ArchiveHeader,
        payload: ByteArray,
        passphrase: CharArray,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        header.writeTo(out)
        EncryptedArchiveStreamFactory.wrapOutput(out, header, passphrase).use { encryptedOut ->
            encryptedOut.write(payload)
        }
        return out.toByteArray()
    }
}
