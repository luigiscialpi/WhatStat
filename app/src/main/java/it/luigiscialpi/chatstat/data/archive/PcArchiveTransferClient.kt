package it.luigiscialpi.chatstat.data.archive

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject

private const val MINIMUM_ARCHIVE_HEADER_BYTES = 33L
private val SHA256_PATTERN = Regex("[0-9a-f]{64}")
private val PC_ARCHIVE_JSON = Json { ignoreUnknownKeys = true }

class PcReceiverRejectedException(
    val statusCode: Int,
    val existingSha256: String? = null,
) : IOException("PC receiver returned HTTP $statusCode")

class PcWriteStallException(
    val timeoutMillis: Long,
) : IOException("PC receiver stopped accepting data for ${timeoutMillis / 1000L}s")

class PcArchiveChecksumException :
    IOException("PC archive volume SHA-256 verification failed")

class PcArchiveConnectionException(
    cause: IOException,
) : IOException("Unable to communicate with the PC receiver", cause)

/** The receiver is too old or too new for this app: the user must install the matching receiver. */
class PcReceiverProtocolException(
    val receiverProtocol: Int?,
) : IOException("PC receiver protocol $receiverProtocol is not supported (expected ${PcArchiveTransferClient.PROTOCOL_VERSION})")

@Serializable
data class PcArchiveVolumeInfo(
    val archiveId: String,
    val role: ArchiveVolumeRole,
    val volumeIndex: Int,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
) {
    internal fun validate(): PcArchiveVolumeInfo {
        val parsedArchiveId =
            try {
                UUID.fromString(archiveId)
            } catch (e: IllegalArgumentException) {
                throw InvalidArchiveFile("PC receiver returned an invalid archive ID", e)
            }
        val expectedFileName =
            when (role) {
                ArchiveVolumeRole.CORE ->
                    if (volumeIndex == 0) {
                        "chatstat-$parsedArchiveId-core.chatstat"
                    } else {
                        throw InvalidArchiveFile("PC receiver returned an invalid core volume index")
                    }
                ArchiveVolumeRole.MEDIA ->
                    if (volumeIndex > 0) {
                        "chatstat-$parsedArchiveId-media-${volumeIndex.toString().padStart(3, '0')}.chatstat"
                    } else {
                        throw InvalidArchiveFile("PC receiver returned an invalid media volume index")
                    }
            }
        if (fileName != expectedFileName ||
            sizeBytes < MINIMUM_ARCHIVE_HEADER_BYTES ||
            !sha256.matches(SHA256_PATTERN)
        ) {
            throw InvalidArchiveFile("PC receiver returned invalid volume metadata")
        }
        return this
    }

    internal val parsedArchiveId: UUID
        get() = UUID.fromString(archiveId)
}

@Serializable
private data class PcArchiveVolumeListResponse(
    val volumes: List<PcArchiveVolumeInfo>,
)

class PcArchiveTransferClient
    internal constructor(
        private val writeStallTimeoutMillis: Long,
    ) {
        @Inject
        constructor() : this(WRITE_STALL_TIMEOUT_MILLIS)

        fun openSession(
            port: Int,
            pairingCode: String,
        ): Session {
            require(port in MIN_PORT..MAX_PORT) { "Port must be between $MIN_PORT and $MAX_PORT" }
            require(pairingCode.matches(PAIRING_CODE_PATTERN)) { "Pairing code must contain eight digits" }
            return Session(port, pairingCode, writeStallTimeoutMillis)
        }

        class Session internal constructor(
            private val port: Int,
            private val pairingCode: String,
            private val writeStallTimeoutMillis: Long = WRITE_STALL_TIMEOUT_MILLIS,
        ) : AutoCloseable {
            private val activeConnection = AtomicReference<HttpURLConnection?>()

            @Volatile
            private var closed = false

            /**
             * Checks reachability and pairing code before any expensive work.
             * A rejected code cannot be reported reliably while sending a volume: the receiver
             * answers before reading the body and the write on this side fails first.
             *
             * @return bytes the receiver can still accept in its destination folder
             */
            suspend fun checkReady(): Long =
                withContext(Dispatchers.IO) {
                    if (closed) throw IOException("Transfer session is closed")

                    val connection = openReadinessConnection()
                    if (!activeConnection.compareAndSet(null, connection)) {
                        connection.disconnect()
                        throw IOException("A transfer is already active in this session")
                    }

                    try {
                        if (closed) throw IOException("Transfer session is closed")
                        val responseCode = connection.responseCode
                        if (responseCode != STATUS_OK) throw PcReceiverRejectedException(responseCode)

                        val receiverProtocol = connection.getHeaderField(PcArchiveTransferClient.PROTOCOL_HEADER)?.toIntOrNull()
                        if (receiverProtocol != PcArchiveTransferClient.PROTOCOL_VERSION) {
                            throw PcReceiverProtocolException(receiverProtocol)
                        }

                        connection.getHeaderField(PcArchiveTransferClient.FREE_BYTES_HEADER)?.toLongOrNull()?.takeIf { it >= 0L }
                            ?: throw IOException("PC receiver omitted its free space")
                    } finally {
                        activeConnection.compareAndSet(connection, null)
                        connection.disconnect()
                    }
                }

            suspend fun listVolumes(): List<PcArchiveVolumeInfo> =
                withContext(Dispatchers.IO) {
                    if (closed) throw IOException("Transfer session is closed")
                    val connection = openReadConnection(PcArchiveTransferClient.ENDPOINT)
                    try {
                        val responseCode = connection.responseCode
                        if (responseCode != STATUS_OK) throw PcReceiverRejectedException(responseCode)
                        requireReceiverProtocol(connection)
                        val response =
                            connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                                PC_ARCHIVE_JSON.decodeFromString<PcArchiveVolumeListResponse>(reader.readText())
                            }
                        val volumes = response.volumes.map(PcArchiveVolumeInfo::validate)
                        val keys = volumes.map { Triple(it.archiveId, it.role, it.volumeIndex) }
                        if (keys.distinct().size != keys.size) {
                            throw InvalidArchiveFile("PC receiver returned duplicate archive volumes")
                        }
                        volumes.sortedWith(
                            compareBy(
                                PcArchiveVolumeInfo::archiveId,
                                { it.role.code },
                                PcArchiveVolumeInfo::volumeIndex,
                            ),
                        )
                    } finally {
                        releaseConnection(connection)
                    }
                }

            suspend fun readVolumeHeader(volume: PcArchiveVolumeInfo): ArchiveHeader =
                withContext(Dispatchers.IO) {
                    volume.validate()
                    val connection = openRangeConnection(volume, startOffset = 0L)
                    try {
                        val response = ByteArrayOutputStream()
                        val buffer = ByteArray(HEADER_READ_BYTES)
                        val expectedBytes = minOf(volume.sizeBytes, HEADER_READ_BYTES.toLong()).toInt()
                        connection.inputStream.use { input ->
                            while (response.size() < expectedBytes) {
                                val bytesRead =
                                    input.read(
                                        buffer,
                                        0,
                                        minOf(buffer.size, expectedBytes - response.size()),
                                    )
                                if (bytesRead < 0) break
                                response.write(buffer, 0, bytesRead)
                            }
                        }
                        val header = ByteArrayInputStream(response.toByteArray()).use(ArchiveHeader::readFrom)
                        if (header.archiveId.toString() != volume.archiveId ||
                            header.role != volume.role ||
                            header.volumeIndex != volume.volumeIndex
                        ) {
                            throw InvalidArchiveFile("PC volume metadata does not match its archive header")
                        }
                        header
                    } finally {
                        releaseConnection(connection)
                    }
                }

            fun openVolumeStream(volume: PcArchiveVolumeInfo): InputStream {
                if (closed) throw IOException("Transfer session is closed")
                volume.validate()
                return RangeDownloadInputStream(volume)
            }

            suspend fun sendVolume(
                header: ArchiveHeader,
                onProgress: (Long) -> Unit = {},
                writeVolume: suspend (OutputStream) -> Unit,
            ): PcArchiveTransferResult =
                withContext(Dispatchers.IO) {
                    if (closed) throw IOException("Transfer session is closed")

                    val connection = openConnection(header)
                    if (!activeConnection.compareAndSet(null, connection)) {
                        connection.disconnect()
                        throw IllegalStateException("A volume transfer is already active")
                    }
                    if (closed) {
                        activeConnection.compareAndSet(connection, null)
                        connection.disconnect()
                        throw IOException("Transfer session is closed")
                    }

                    val stalled = AtomicBoolean(false)
                    val watchdog =
                        Executors.newSingleThreadScheduledExecutor { runnable ->
                            Thread(runnable, "chatstat-write-watchdog").apply { isDaemon = true }
                        }
                    try {
                        val digest = newSha256Digest()
                        lateinit var progressOutput: ProgressOutputStream
                        val checksum =
                            connection.outputStream.use { networkOutput ->
                                progressOutput = ProgressOutputStream(networkOutput, onProgress)
                                val stallTimeoutNanos = TimeUnit.MILLISECONDS.toNanos(writeStallTimeoutMillis)
                                val checkPeriodMillis = (writeStallTimeoutMillis / 4L).coerceIn(25L, 5_000L)
                                watchdog.scheduleAtFixedRate(
                                    {
                                        if (System.nanoTime() - progressOutput.lastWriteNanos.get() >= stallTimeoutNanos &&
                                            stalled.compareAndSet(false, true)
                                        ) {
                                            connection.disconnect()
                                        }
                                    },
                                    checkPeriodMillis,
                                    checkPeriodMillis,
                                    TimeUnit.MILLISECONDS,
                                )
                                val digestOutput = DigestOutputStream(progressOutput, digest)
                                writeVolume(digestOutput)
                                digestOutput.flush()
                                progressOutput.reportFinalProgress()
                                val hash = digest.digest()
                                networkOutput.write(hash)
                                networkOutput.flush()
                                hash
                            }
                        watchdog.shutdownNow()

                        val responseCode = connection.responseCode
                        if (responseCode != STATUS_CREATED && responseCode != STATUS_OK) {
                            val existingSha256 =
                                connection
                                    .getHeaderField(SHA256_HEADER)
                                    ?.lowercase(Locale.ROOT)
                                    ?.takeIf { it.length == 64 }
                            throw PcReceiverRejectedException(responseCode, existingSha256)
                        }

                        val expectedSha256 = checksum.toHexString()
                        val actualSha256 =
                            connection
                                .getHeaderField(SHA256_HEADER)
                                ?.lowercase(Locale.ROOT)
                                ?: throw IOException("PC receiver omitted SHA-256 response")
                        if (actualSha256 != expectedSha256) {
                            throw IOException("PC receiver SHA-256 mismatch")
                        }

                        PcArchiveTransferResult(
                            archiveId = header.archiveId,
                            role = header.role,
                            volumeIndex = header.volumeIndex,
                            bytesSent = progressOutput.bytesWritten,
                            sha256 = expectedSha256,
                            duplicate = responseCode == STATUS_OK,
                        )
                    } catch (e: IOException) {
                        if (stalled.get()) {
                            throw PcWriteStallException(writeStallTimeoutMillis)
                        }
                        throw e
                    } finally {
                        watchdog.shutdownNow()
                        activeConnection.compareAndSet(connection, null)
                        connection.disconnect()
                    }
                }

            override fun close() {
                closed = true
                activeConnection.get()?.disconnect()
            }

            private fun openReadinessConnection(): HttpURLConnection {
                val connection =
                    URL("http://$LOOPBACK_ADDRESS:$port${PcArchiveTransferClient.SESSION_ENDPOINT}")
                        .openConnection(Proxy.NO_PROXY) as HttpURLConnection
                connection.requestMethod = "GET"
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
                connection.readTimeout = CONNECT_TIMEOUT_MILLIS
                connection.setRequestProperty(AUTHORIZATION_HEADER, "$BEARER_PREFIX$pairingCode")
                return connection
            }

            private fun openReadConnection(path: String): HttpURLConnection {
                val connection = openRequest(path)
                return acquireConnection(connection)
            }

            private fun openRangeConnection(
                volume: PcArchiveVolumeInfo,
                startOffset: Long,
            ): HttpURLConnection {
                val connection = openRequest(volumePath(volume), startOffset)
                acquireConnection(connection)
                try {
                    val responseCode = connection.responseCode
                    if (responseCode != STATUS_PARTIAL_CONTENT) {
                        throw PcReceiverRejectedException(responseCode)
                    }
                    requireReceiverProtocol(connection)

                    val receivedSha256 =
                        connection.getHeaderField(SHA256_HEADER)
                            ?.lowercase(Locale.ROOT)
                    if (receivedSha256 != volume.sha256) {
                        throw PcArchiveChecksumException()
                    }

                    val contentRange = connection.getHeaderField(CONTENT_RANGE_HEADER)
                    val range = CONTENT_RANGE_PATTERN.matchEntire(contentRange.orEmpty())
                    val expectedEnd = volume.sizeBytes - 1L
                    if (range == null ||
                        range.groupValues[1].toLongOrNull() != startOffset ||
                        range.groupValues[2].toLongOrNull() != expectedEnd ||
                        range.groupValues[3].toLongOrNull() != volume.sizeBytes
                    ) {
                        throw IOException("PC receiver returned an invalid byte range")
                    }
                    if (connection.contentLengthLong != volume.sizeBytes - startOffset) {
                        throw IOException("PC receiver returned an invalid volume size")
                    }
                    return connection
                } catch (e: Exception) {
                    releaseConnection(connection)
                    throw e
                }
            }

            private fun openRequest(
                path: String,
                rangeStart: Long? = null,
            ): HttpURLConnection {
                val connection =
                    URL("http://$LOOPBACK_ADDRESS:$port$path")
                        .openConnection(Proxy.NO_PROXY) as HttpURLConnection
                connection.requestMethod = "GET"
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
                connection.readTimeout = READ_TIMEOUT_MILLIS
                connection.setRequestProperty(AUTHORIZATION_HEADER, "$BEARER_PREFIX$pairingCode")
                rangeStart?.let { connection.setRequestProperty(RANGE_HEADER, "bytes=$it-") }
                return connection
            }

            private fun acquireConnection(connection: HttpURLConnection): HttpURLConnection {
                if (!activeConnection.compareAndSet(null, connection)) {
                    connection.disconnect()
                    throw IOException("A transfer is already active in this session")
                }
                if (closed) {
                    releaseConnection(connection)
                    throw IOException("Transfer session is closed")
                }
                return connection
            }

            private fun releaseConnection(connection: HttpURLConnection) {
                activeConnection.compareAndSet(connection, null)
                connection.disconnect()
            }

            private fun requireReceiverProtocol(connection: HttpURLConnection) {
                val receiverProtocol = connection.getHeaderField(PcArchiveTransferClient.PROTOCOL_HEADER)?.toIntOrNull()
                if (receiverProtocol != PcArchiveTransferClient.PROTOCOL_VERSION) {
                    throw PcReceiverProtocolException(receiverProtocol)
                }
            }

            private fun volumePath(volume: PcArchiveVolumeInfo): String =
                "${PcArchiveTransferClient.ENDPOINT}/${volume.archiveId}/${volume.role.toProtocolRole()}/${volume.volumeIndex}"

            private inner class RangeDownloadInputStream(
                private val volume: PcArchiveVolumeInfo,
            ) : InputStream() {
                private val digest = newSha256Digest()
                private val expectedDigest = volume.sha256.hexToBytes()
                private var position = 0L
                private var connection: HttpURLConnection? = null
                private var input: InputStream? = null
                private var retries = 0
                private var closedStream = false
                private var verified = false

                override fun read(): Int {
                    val singleByte = ByteArray(1)
                    val bytesRead = read(singleByte, 0, 1)
                    return if (bytesRead < 0) -1 else singleByte[0].toInt() and 0xFF
                }

                override fun read(
                    buffer: ByteArray,
                    offset: Int,
                    length: Int,
                ): Int {
                    if (closedStream) throw IOException("PC archive stream is closed")
                    if (offset < 0 || length < 0 || offset + length > buffer.size) {
                        throw IndexOutOfBoundsException()
                    }
                    if (length == 0) return 0
                    if (position == volume.sizeBytes) {
                        verifyChecksum()
                        return -1
                    }

                    while (true) {
                        try {
                            val currentInput =
                                input ?: openRangeConnection(volume, position).let { opened ->
                                    connection = opened
                                    opened.inputStream.also { input = it }
                                }
                            val requestedBytes = minOf(length.toLong(), volume.sizeBytes - position).toInt()
                            val bytesRead = currentInput.read(buffer, offset, requestedBytes)
                            if (bytesRead < 0) {
                                closeCurrentConnection()
                                if (position == volume.sizeBytes) {
                                    verifyChecksum()
                                    return -1
                                }
                                throw IOException("PC receiver ended before the archive volume was complete")
                            }
                            if (bytesRead == 0) continue
                            digest.update(buffer, offset, bytesRead)
                            position += bytesRead
                            retries = 0
                            if (position == volume.sizeBytes) verifyChecksum()
                            return bytesRead
                        } catch (e: IOException) {
                            closeCurrentConnection()
                            if (e is PcArchiveChecksumException ||
                                e is PcReceiverProtocolException ||
                                e is PcReceiverRejectedException ||
                                position == volume.sizeBytes
                            ) {
                                throw e
                            }
                            retries++
                            if (retries > MAX_RANGE_RETRIES) {
                                throw PcArchiveConnectionException(e)
                            }
                        }
                    }
                }

                override fun close() {
                    if (closedStream) return
                    closedStream = true
                    closeCurrentConnection()
                }

                private fun verifyChecksum() {
                    if (verified) return
                    if (!MessageDigest.isEqual(digest.digest(), expectedDigest)) {
                        throw PcArchiveChecksumException()
                    }
                    verified = true
                }

                private fun closeCurrentConnection() {
                    val currentConnection = connection ?: return
                    try {
                        input?.close()
                    } finally {
                        input = null
                        connection = null
                        releaseConnection(currentConnection)
                    }
                }
            }

            private fun openConnection(header: ArchiveHeader): HttpURLConnection {
                val connection =
                    URL("http://$LOOPBACK_ADDRESS:$port${PcArchiveTransferClient.ENDPOINT}")
                        .openConnection(Proxy.NO_PROXY) as HttpURLConnection
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.instanceFollowRedirects = false
                connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
                connection.readTimeout = READ_TIMEOUT_MILLIS
                connection.setChunkedStreamingMode(TRANSFER_CHUNK_SIZE)
                connection.setRequestProperty(AUTHORIZATION_HEADER, "$BEARER_PREFIX$pairingCode")
                connection.setRequestProperty(ARCHIVE_ID_HEADER, header.archiveId.toString())
                connection.setRequestProperty(VOLUME_ROLE_HEADER, header.role.toProtocolRole())
                connection.setRequestProperty(VOLUME_INDEX_HEADER, header.volumeIndex.toString())
                return connection
            }
        }

        private class ProgressOutputStream(
            output: OutputStream,
            private val onProgress: (Long) -> Unit,
        ) : FilterOutputStream(output) {
            var bytesWritten = 0L
                private set

            private var lastProgressNanos = System.nanoTime()
            val lastWriteNanos = AtomicLong(System.nanoTime())

            override fun write(value: Int) {
                if (bytesWritten == Long.MAX_VALUE) throw IOException("Volume is too large")
                out.write(value)
                bytesWritten++
                lastWriteNanos.set(System.nanoTime())
                reportProgress()
            }

            override fun write(
                buffer: ByteArray,
                offset: Int,
                length: Int,
            ) {
                if (length > 0 && bytesWritten > Long.MAX_VALUE - length) throw IOException("Volume is too large")
                out.write(buffer, offset, length)
                bytesWritten += length
                if (length > 0) lastWriteNanos.set(System.nanoTime())
                reportProgress()
            }

            override fun close() {
                flush()
            }

            fun reportFinalProgress() {
                onProgress(bytesWritten)
            }

            private fun reportProgress() {
                val now = System.nanoTime()
                if (now - lastProgressNanos >= PROGRESS_INTERVAL_NANOS) {
                    onProgress(bytesWritten)
                    lastProgressNanos = now
                }
            }
        }

        companion object {
            const val ENDPOINT = "/api/v1/volumes"
            const val SESSION_ENDPOINT = "/api/v1/session"
            const val PROTOCOL_HEADER = "X-ChatStat-Receiver-Protocol"
            const val PROTOCOL_VERSION = 2

            const val FREE_BYTES_HEADER = "X-ChatStat-Free-Bytes"

            private const val LOOPBACK_ADDRESS = "127.0.0.1"
            private const val AUTHORIZATION_HEADER = "Authorization"
            private const val BEARER_PREFIX = "Bearer "
            private const val ARCHIVE_ID_HEADER = "X-ChatStat-Archive-Id"
            private const val VOLUME_ROLE_HEADER = "X-ChatStat-Volume-Role"
            private const val VOLUME_INDEX_HEADER = "X-ChatStat-Volume-Index"
            private const val SHA256_HEADER = "X-ChatStat-Sha256"
            private const val CONTENT_RANGE_HEADER = "Content-Range"
            private const val RANGE_HEADER = "Range"
            private const val CONNECT_TIMEOUT_MILLIS = 15_000
            private const val READ_TIMEOUT_MILLIS = 300_000
            private const val WRITE_STALL_TIMEOUT_MILLIS = 60_000L
            private const val TRANSFER_CHUNK_SIZE = 64 * 1024
            private const val PROGRESS_INTERVAL_NANOS = 250_000_000L
            private const val MIN_PORT = 1
            private const val MAX_PORT = 65535
            private const val STATUS_OK = 200
            private const val STATUS_CREATED = 201
            private const val STATUS_PARTIAL_CONTENT = 206
            private const val HEADER_READ_BYTES = 54
            private const val MAX_RANGE_RETRIES = 3
            private val CONTENT_RANGE_PATTERN = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)")
            private val PAIRING_CODE_PATTERN = Regex("\\d{8}")
        }
    }

data class PcArchiveTransferResult(
    val archiveId: UUID,
    val role: ArchiveVolumeRole,
    val volumeIndex: Int,
    val bytesSent: Long,
    val sha256: String,
    val duplicate: Boolean,
)

private fun ArchiveVolumeRole.toProtocolRole(): String =
    when (this) {
        ArchiveVolumeRole.CORE -> "core"
        ArchiveVolumeRole.MEDIA -> "media"
    }

private fun newSha256Digest(): MessageDigest =
    try {
        MessageDigest.getInstance("SHA-256")
    } catch (e: NoSuchAlgorithmException) {
        throw IOException("SHA-256 is unavailable", e)
    }

private fun ByteArray.toHexString(): String =
    buildString(size * 2) {
        for (byte in this@toHexString) {
            val value = byte.toInt() and 0xff
            append(HEX_DIGITS[value ushr 4])
            append(HEX_DIGITS[value and 0x0f])
        }
    }

private fun String.hexToBytes(): ByteArray {
    if (length % 2 != 0) throw IllegalArgumentException("Invalid hexadecimal value")
    return ByteArray(length / 2) { index ->
        val high = Character.digit(this[index * 2], 16)
        val low = Character.digit(this[index * 2 + 1], 16)
        if (high < 0 || low < 0) throw IllegalArgumentException("Invalid hexadecimal value")
        ((high shl 4) or low).toByte()
    }
}

private const val HEX_DIGITS = "0123456789abcdef"
