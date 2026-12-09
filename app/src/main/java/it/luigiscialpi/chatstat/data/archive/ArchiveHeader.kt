package it.luigiscialpi.chatstat.data.archive

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

class ArchiveHeader(
    val role: ArchiveVolumeRole,
    val volumeIndex: Int,
    val archiveId: UUID,
    val encrypted: Boolean = false,
    val formatVersion: Int = CURRENT_FORMAT_VERSION,
    val kdfId: Int? = null,
    val iterations: Int? = null,
    salt: ByteArray? = null,
) {
    private val saltBytes = salt?.copyOf()

    val salt: ByteArray?
        get() = saltBytes?.copyOf()

    init {
        require(formatVersion in 1..MAX_FORMAT_VERSION)
        require(volumeIndex >= 0)
        require(
            when (role) {
                ArchiveVolumeRole.CORE -> volumeIndex == 0
                ArchiveVolumeRole.MEDIA -> volumeIndex > 0
            },
        )

        if (encrypted) {
            require(kdfId == PBKDF2_HMAC_SHA256)
            require(iterations != null && iterations >= MIN_PBKDF2_ITERATIONS)
            require(saltBytes?.size == SALT_SIZE_BYTES)
        } else {
            require(kdfId == null && iterations == null && saltBytes == null)
        }
    }

    fun writeTo(output: OutputStream) {
        if (formatVersion !in MIN_SUPPORTED_FORMAT_VERSION..CURRENT_FORMAT_VERSION) {
            throw UnsupportedArchiveVersion(formatVersion)
        }

        val data = DataOutputStream(output)
        data.write(MAGIC)
        data.writeShort(formatVersion)
        data.writeShort(if (encrypted) ENCRYPTED_FLAG else 0)
        data.writeByte(role.code)
        data.writeInt(volumeIndex)
        data.writeLong(archiveId.mostSignificantBits)
        data.writeLong(archiveId.leastSignificantBits)

        if (encrypted) {
            data.writeByte(kdfId!!)
            data.writeInt(iterations!!)
            data.write(saltBytes!!)
        }
    }

    companion object {
        /** v2: il manifest dichiara `scope` (all/chats), `importKeys` e `accountKey`. Le v1 restano leggibili. */
        const val CURRENT_FORMAT_VERSION = 2
        const val MIN_SUPPORTED_FORMAT_VERSION = 1
        const val PBKDF2_HMAC_SHA256 = 1
        const val MIN_PBKDF2_ITERATIONS = 600_000
        const val SALT_SIZE_BYTES = 16

        private const val MAX_FORMAT_VERSION = 0xFFFF
        private const val ENCRYPTED_FLAG = 1
        private val MAGIC = "CHATSTAT".toByteArray(Charsets.US_ASCII)

        fun readFrom(input: InputStream): ArchiveHeader {
            val data = DataInputStream(input)

            try {
                val magic = ByteArray(MAGIC.size)
                data.readFully(magic)
                if (!magic.contentEquals(MAGIC)) {
                    throw InvalidArchiveFile("Invalid ChatStat archive magic")
                }

                val version = data.readUnsignedShort()
                if (version !in MIN_SUPPORTED_FORMAT_VERSION..CURRENT_FORMAT_VERSION) {
                    throw UnsupportedArchiveVersion(version)
                }

                val flags = data.readUnsignedShort()
                if (flags and ENCRYPTED_FLAG.inv() != 0) {
                    throw InvalidArchiveFile("Unsupported ChatStat archive flags")
                }

                val roleCode = data.readUnsignedByte()
                val role =
                    ArchiveVolumeRole.values().firstOrNull { it.code == roleCode }
                        ?: throw InvalidArchiveFile("Unknown ChatStat archive volume role")
                val volumeIndex = data.readInt()
                val archiveId = UUID(data.readLong(), data.readLong())
                val encrypted = flags and ENCRYPTED_FLAG != 0

                val kdfId = if (encrypted) data.readUnsignedByte() else null
                val iterations = if (encrypted) data.readInt() else null
                val salt = if (encrypted) ByteArray(SALT_SIZE_BYTES).also(data::readFully) else null

                return try {
                    ArchiveHeader(
                        role = role,
                        volumeIndex = volumeIndex,
                        archiveId = archiveId,
                        encrypted = encrypted,
                        formatVersion = version,
                        kdfId = kdfId,
                        iterations = iterations,
                        salt = salt,
                    )
                } catch (e: IllegalArgumentException) {
                    throw InvalidArchiveFile("Invalid ChatStat archive header", e)
                }
            } catch (e: EOFException) {
                throw InvalidArchiveFile("Truncated ChatStat archive header", e)
            }
        }
    }
}

class InvalidArchiveFile(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

class UnsupportedArchiveVersion(
    val version: Int,
) : IOException("Unsupported ChatStat archive version: $version")
