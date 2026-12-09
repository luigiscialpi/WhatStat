package it.luigiscialpi.chatstat.data.archive

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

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

class ArchiveDecryptionException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

object EncryptedArchiveStreamFactory : ArchiveStreamFactory {
    private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val AES_ALGORITHM = "AES"
    private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val KEY_SIZE_BITS = 256
    private const val TAG_SIZE_BITS = 128
    private const val TAG_SIZE_BYTES = TAG_SIZE_BITS / 8
    private const val NONCE_PREFIX_SIZE = 7
    private const val NONCE_SIZE = 12
    private const val SEGMENT_SIZE = 1024 * 1024
    private const val LAST_FLAG_FALSE: Byte = 0
    private const val LAST_FLAG_TRUE: Byte = 1

    private val random = SecureRandom()

    override fun wrapOutput(
        output: OutputStream,
        header: ArchiveHeader,
        passphrase: CharArray?,
    ): OutputStream {
        if (!header.encrypted) {
            if (passphrase != null) {
                throw InvalidArchiveFile("Unencrypted archive cannot take a passphrase")
            }
            return output
        }
        val key = deriveAesKey(header, passphrase)
        val noncePrefix = ByteArray(NONCE_PREFIX_SIZE).also(random::nextBytes)
        output.write(noncePrefix)
        return EncryptedSegmentOutputStream(output, key, noncePrefix)
    }

    override fun wrapInput(
        input: InputStream,
        header: ArchiveHeader,
        passphrase: CharArray?,
    ): InputStream {
        if (!header.encrypted) {
            if (passphrase != null) {
                throw InvalidArchiveFile("Unencrypted archive cannot take a passphrase")
            }
            return input
        }
        val key = deriveAesKey(header, passphrase)
        val noncePrefix = ByteArray(NONCE_PREFIX_SIZE)
        try {
            DataInputStream(input).readFully(noncePrefix)
        } catch (e: EOFException) {
            throw ArchiveDecryptionException("Truncated encrypted archive header payload", e)
        }
        return EncryptedSegmentInputStream(input, key, noncePrefix)
    }

    private fun deriveAesKey(
        header: ArchiveHeader,
        passphrase: CharArray?,
    ): SecretKeySpec {
        if (passphrase == null || passphrase.isEmpty()) {
            throw ArchiveDecryptionException("Archive passphrase is required")
        }
        val salt = header.salt ?: throw InvalidArchiveFile("Encrypted archive is missing salt")
        val iterations = header.iterations ?: throw InvalidArchiveFile("Encrypted archive is missing KDF iterations")
        val spec = PBEKeySpec(passphrase, salt, iterations, KEY_SIZE_BITS)
        val rawKey =
            try {
                SecretKeyFactory.getInstance(PBKDF2_ALGORITHM).generateSecret(spec).encoded
            } catch (e: GeneralSecurityException) {
                throw ArchiveDecryptionException("Unable to derive archive decryption key", e)
            } finally {
                spec.clearPassword()
            }
        return try {
            SecretKeySpec(rawKey, AES_ALGORITHM)
        } finally {
            rawKey.fill(0)
        }
    }

    private fun buildNonce(
        prefix: ByteArray,
        segmentIndex: Int,
        isLast: Boolean,
    ): ByteArray =
        ByteBuffer
            .allocate(NONCE_SIZE)
            .put(prefix)
            .putInt(segmentIndex)
            .put(if (isLast) LAST_FLAG_TRUE else LAST_FLAG_FALSE)
            .array()

    private class EncryptedSegmentOutputStream(
        private val out: OutputStream,
        private val key: SecretKeySpec,
        private val noncePrefix: ByteArray,
    ) : OutputStream() {
        private val dataOut = DataOutputStream(out)
        private val buffer = ByteArray(SEGMENT_SIZE)
        private var buffered = 0
        private var segmentIndex = 0
        private var closed = false

        override fun write(b: Int) {
            ensureOpen()
            if (buffered == SEGMENT_SIZE) {
                flushSegment(isLast = false)
            }
            buffer[buffered++] = b.toByte()
        }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) {
            ensureOpen()
            if (off < 0 || len < 0 || off + len > b.size) {
                throw IndexOutOfBoundsException()
            }
            var cursor = off
            var remaining = len
            while (remaining > 0) {
                if (buffered == SEGMENT_SIZE) {
                    flushSegment(isLast = false)
                }
                val chunk = minOf(remaining, SEGMENT_SIZE - buffered)
                System.arraycopy(b, cursor, buffer, buffered, chunk)
                buffered += chunk
                cursor += chunk
                remaining -= chunk
            }
        }

        override fun flush() {
            out.flush()
        }

        override fun close() {
            if (closed) return
            closed = true
            try {
                flushSegment(isLast = true)
                out.flush()
            } finally {
                buffer.fill(0)
            }
        }

        private fun flushSegment(isLast: Boolean) {
            val nonce = buildNonce(noncePrefix, segmentIndex, isLast)
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_SIZE_BITS, nonce))
            cipher.updateAAD(nonce)
            val ciphertext = cipher.doFinal(buffer, 0, buffered)
            dataOut.writeByte(if (isLast) LAST_FLAG_TRUE.toInt() else LAST_FLAG_FALSE.toInt())
            dataOut.writeInt(ciphertext.size)
            dataOut.write(ciphertext)
            buffered = 0
            segmentIndex++
        }

        private fun ensureOpen() {
            if (closed) throw IOException("Encrypted archive stream is closed")
        }
    }

    private class EncryptedSegmentInputStream(
        private val input: InputStream,
        private val key: SecretKeySpec,
        private val noncePrefix: ByteArray,
    ) : InputStream() {
        private val dataIn = DataInputStream(input)
        private var plaintext = ByteArray(0)
        private var offset = 0
        private var segmentIndex = 0
        private var finished = false

        override fun read(): Int {
            if (!ensureNextPlaintext()) return -1
            return plaintext[offset++].toInt() and 0xFF
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            if (off < 0 || len < 0 || off + len > b.size) {
                throw IndexOutOfBoundsException()
            }
            if (len == 0) return 0
            if (!ensureNextPlaintext()) return -1
            val available = plaintext.size - offset
            val toCopy = minOf(len, available)
            System.arraycopy(plaintext, offset, b, off, toCopy)
            offset += toCopy
            return toCopy
        }

        override fun close() {
            plaintext.fill(0)
            input.close()
        }

        private fun ensureNextPlaintext(): Boolean {
            while (offset >= plaintext.size) {
                if (finished) return false
                readNextSegment()
            }
            return true
        }

        private fun readNextSegment() {
            val flagByte = input.read()
            if (flagByte < 0) {
                throw ArchiveDecryptionException("Truncated encrypted archive")
            }
            val isLast =
                when (flagByte.toByte()) {
                    LAST_FLAG_FALSE -> false
                    LAST_FLAG_TRUE -> true
                    else -> throw ArchiveDecryptionException("Corrupted encrypted segment flag")
                }
            val ciphertextLength =
                try {
                    dataIn.readInt()
                } catch (e: EOFException) {
                    throw ArchiveDecryptionException("Truncated encrypted segment length", e)
                }
            if (ciphertextLength < TAG_SIZE_BYTES || ciphertextLength > SEGMENT_SIZE + TAG_SIZE_BYTES) {
                throw ArchiveDecryptionException("Invalid encrypted segment size")
            }
            val ciphertext = ByteArray(ciphertextLength)
            try {
                dataIn.readFully(ciphertext)
            } catch (e: EOFException) {
                throw ArchiveDecryptionException("Truncated encrypted segment payload", e)
            }

            val nonce = buildNonce(noncePrefix, segmentIndex, isLast)
            plaintext.fill(0)
            plaintext =
                try {
                    val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
                    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_SIZE_BITS, nonce))
                    cipher.updateAAD(nonce)
                    cipher.doFinal(ciphertext)
                } catch (e: GeneralSecurityException) {
                    throw ArchiveDecryptionException("Wrong passphrase or corrupted archive", e)
                }
            offset = 0
            segmentIndex++

            if (isLast) {
                finished = true
                if (input.read() != -1) {
                    throw ArchiveDecryptionException("Unexpected trailing data after encrypted archive")
                }
            }
        }
    }
}
