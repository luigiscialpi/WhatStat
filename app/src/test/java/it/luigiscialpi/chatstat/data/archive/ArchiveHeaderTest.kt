package it.luigiscialpi.chatstat.data.archive

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

class ArchiveHeaderTest {
    @Test
    fun clearHeaderRoundTripsAndLeavesPayloadUnread() {
        val header =
            ArchiveHeader(
                role = ArchiveVolumeRole.CORE,
                volumeIndex = 0,
                archiveId = UUID.fromString(ARCHIVE_ID),
            )
        val output = ByteArrayOutputStream()
        header.writeTo(output)
        output.write(PAYLOAD)

        val input = ByteArrayInputStream(output.toByteArray())
        val restored = ArchiveHeader.readFrom(input)

        assertEquals(ArchiveVolumeRole.CORE, restored.role)
        assertEquals(0, restored.volumeIndex)
        assertEquals(UUID.fromString(ARCHIVE_ID), restored.archiveId)
        assertEquals(false, restored.encrypted)
        assertArrayEquals(PAYLOAD, input.readBytes())
    }

    @Test
    fun encryptedHeaderRoundTripsMetadata() {
        val salt = ByteArray(ArchiveHeader.SALT_SIZE_BYTES) { it.toByte() }
        val header =
            ArchiveHeader(
                role = ArchiveVolumeRole.MEDIA,
                volumeIndex = 3,
                archiveId = UUID.fromString(ARCHIVE_ID),
                encrypted = true,
                kdfId = ArchiveHeader.PBKDF2_HMAC_SHA256,
                iterations = ArchiveHeader.MIN_PBKDF2_ITERATIONS,
                salt = salt,
            )
        val output = ByteArrayOutputStream()

        header.writeTo(output)
        val restored = ArchiveHeader.readFrom(ByteArrayInputStream(output.toByteArray()))

        assertEquals(ArchiveVolumeRole.MEDIA, restored.role)
        assertEquals(3, restored.volumeIndex)
        assertEquals(true, restored.encrypted)
        assertEquals(ArchiveHeader.PBKDF2_HMAC_SHA256, restored.kdfId)
        assertEquals(ArchiveHeader.MIN_PBKDF2_ITERATIONS, restored.iterations)
        assertArrayEquals(salt, restored.salt)
    }

    @Test
    fun rejectsInvalidMagic() {
        val bytes =
            ByteArrayOutputStream().apply {
                ArchiveHeader(
                    role = ArchiveVolumeRole.CORE,
                    volumeIndex = 0,
                    archiveId = UUID.fromString(ARCHIVE_ID),
                ).writeTo(this)
            }.toByteArray()
        bytes[0] = 'X'.code.toByte()

        assertThrows(InvalidArchiveFile::class.java) {
            ArchiveHeader.readFrom(ByteArrayInputStream(bytes))
        }
    }

    @Test
    fun rejectsFutureFormatVersion() {
        val bytes =
            ByteArrayOutputStream().apply {
                ArchiveHeader(
                    role = ArchiveVolumeRole.CORE,
                    volumeIndex = 0,
                    archiveId = UUID.fromString(ARCHIVE_ID),
                ).writeTo(this)
            }.toByteArray()
        bytes[9] = (ArchiveHeader.CURRENT_FORMAT_VERSION + 1).toByte()

        val error =
            assertThrows(UnsupportedArchiveVersion::class.java) {
                ArchiveHeader.readFrom(ByteArrayInputStream(bytes))
            }

        assertEquals(ArchiveHeader.CURRENT_FORMAT_VERSION + 1, error.version)
    }

    @Test
    fun newHeadersUseFormatV2AndV1HeadersStayReadable() {
        assertEquals(2, ArchiveHeader.CURRENT_FORMAT_VERSION)
        val v1 =
            ByteArrayOutputStream().apply {
                ArchiveHeader(
                    role = ArchiveVolumeRole.CORE,
                    volumeIndex = 0,
                    archiveId = UUID.fromString(ARCHIVE_ID),
                    formatVersion = 1,
                ).writeTo(this)
            }.toByteArray()

        assertEquals(1, ArchiveHeader.readFrom(ByteArrayInputStream(v1)).formatVersion)
        v1[9] = 0
        assertThrows(UnsupportedArchiveVersion::class.java) {
            ArchiveHeader.readFrom(ByteArrayInputStream(v1))
        }
    }

    @Test
    fun clearHeaderPrefixLayoutIsFrozenForThePcReceiver() {
        // The PC receiver parses these first 33 bytes without sharing code with the app. Changing this
        // layout needs a new PcArchiveTransferClient.PROTOCOL_VERSION (see docs/Archive Export/archive_export_plan.md 4.2.1).
        val archiveId = UUID.fromString(ARCHIVE_ID)
        val bytes =
            ByteArrayOutputStream().apply {
                ArchiveHeader(
                    role = ArchiveVolumeRole.MEDIA,
                    volumeIndex = 3,
                    archiveId = archiveId,
                ).writeTo(this)
            }.toByteArray()

        assertEquals(33, bytes.size)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val magic = ByteArray(8).also(buffer::get)
        assertEquals("CHATSTAT", String(magic, Charsets.US_ASCII))
        assertEquals(ArchiveHeader.CURRENT_FORMAT_VERSION, buffer.short.toInt() and 0xFFFF)
        assertEquals(0, buffer.short.toInt())
        assertEquals(1, buffer.get().toInt())
        assertEquals(3, buffer.int)
        assertEquals(archiveId, UUID(buffer.long, buffer.long))
    }

    @Test
    fun rejectsTruncatedHeader() {
        assertThrows(InvalidArchiveFile::class.java) {
            ArchiveHeader.readFrom(ByteArrayInputStream(byteArrayOf(0x43, 0x48)))
        }
    }

    companion object {
        private const val ARCHIVE_ID = "123e4567-e89b-12d3-a456-426614174000"
        private val PAYLOAD = byteArrayOf(1, 2, 3, 4)
    }
}
