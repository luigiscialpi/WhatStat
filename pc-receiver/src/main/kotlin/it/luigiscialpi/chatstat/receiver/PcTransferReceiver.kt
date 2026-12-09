package it.luigiscialpi.chatstat.receiver

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class PcTransferReceiver(
    destination: Path,
    private val pairingCode: String = generatePairingCode(),
    requestedPort: Int = 0,
    private val onProgress: (TransferProgress) -> Unit = {},
    private val onCompleted: (ReceivedVolume) -> Unit = {},
    private val onFailure: (IOException) -> Unit = {},
) : AutoCloseable {
    private val destinationDirectory = validateDestination(destination)
    private val failedPairingAttempts = AtomicInteger()
    private val requestExecutor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "chatstat-pc-receiver").apply { isDaemon = true }
        }
    private val server =
        HttpServer.create(
            InetSocketAddress(InetAddress.getByName(LOOPBACK_ADDRESS), validatePort(requestedPort)),
            0,
        )

    @Volatile
    private var running = false

    val port: Int
        get() = server.address.port

    init {
        require(pairingCode.matches(PAIRING_CODE_PATTERN)) { "Pairing code must contain eight digits" }
        server.executor = requestExecutor
        server.createContext(ENDPOINT, ::handle)
        server.createContext(SESSION_ENDPOINT, ::handleSession)
    }

    fun start() {
        check(!running) { "Receiver is already running" }
        server.start()
        running = true
    }

    override fun close() {
        if (running) {
            server.stop(0)
            running = false
        }
        requestExecutor.shutdownNow()
    }

    private fun handle(exchange: HttpExchange) {
        try {
            val path = exchange.requestURI.rawPath
            when {
                path == ENDPOINT && exchange.requestMethod == "POST" -> {
                    if (!requireAuthorization(exchange)) return

                    val request = readRequest(exchange)
                    val target = destinationDirectory.resolve(request.fileName)
                    val received = receiveVolume(exchange, request, target)
                    onCompleted(received)
                    if (received.duplicate) {
                        respond(exchange, STATUS_OK, "Volume already received", received.sha256)
                    } else {
                        respond(exchange, STATUS_CREATED, "Volume received", received.sha256)
                    }
                }
                exchange.requestMethod == "GET" &&
                    (path == ENDPOINT || path.startsWith("$ENDPOINT/")) -> {
                    if (!requireAuthorization(exchange)) return
                    if (path == ENDPOINT) {
                        respondWithVolumes(exchange)
                    } else {
                        respondWithVolume(exchange)
                    }
                }
                path == ENDPOINT -> {
                    exchange.responseHeaders.set("Allow", "GET, POST")
                    respond(exchange, STATUS_METHOD_NOT_ALLOWED, "GET or POST required")
                }
                else -> respond(exchange, STATUS_NOT_FOUND, "Unknown endpoint")
            }
        } catch (e: RejectedRequest) {
            e.contentRange?.let { exchange.responseHeaders.set(CONTENT_RANGE_HEADER, it) }
            respond(exchange, e.statusCode, e.message ?: "Invalid transfer request", e.existingSha256)
        } catch (e: IOException) {
            onFailure(e)
            if (exchange.responseCode == -1) {
                respond(exchange, STATUS_INTERNAL_SERVER_ERROR, "Transfer failed")
            }
        } finally {
            exchange.close()
        }
    }

    private fun handleSession(exchange: HttpExchange) {
        try {
            if (exchange.requestURI.rawPath != SESSION_ENDPOINT) {
                respond(exchange, STATUS_NOT_FOUND, "Unknown endpoint")
                return
            }
            if (exchange.requestMethod != "GET") {
                exchange.responseHeaders.set("Allow", "GET")
                respond(exchange, STATUS_METHOD_NOT_ALLOWED, "GET required")
                return
            }
            if (!requireAuthorization(exchange)) return

            val usableSpace = Files.getFileStore(destinationDirectory).usableSpace
            val freeBytes = maxOf(0L, usableSpace - MINIMUM_FREE_SPACE_BYTES)
            exchange.responseHeaders.set(FREE_BYTES_HEADER, freeBytes.toString())
            exchange.responseHeaders.set(PROTOCOL_HEADER, PROTOCOL_VERSION.toString())
            respond(exchange, STATUS_OK, "Receiver ready")
        } catch (e: IOException) {
            onFailure(e)
            if (exchange.responseCode == -1) {
                respond(exchange, STATUS_INTERNAL_SERVER_ERROR, "Unable to check the destination")
            }
        } finally {
            exchange.close()
        }
    }

    private fun respondWithVolumes(exchange: HttpExchange) {
        val volumes = listAvailableVolumes()
        val body =
            buildString {
                append("{\"volumes\":[")
                volumes.forEachIndexed { index, volume ->
                    if (index > 0) append(',')
                    append("{\"archiveId\":\"")
                    append(volume.request.archiveId)
                    append("\",\"role\":\"")
                    append(volume.request.role.toProtocolRole())
                    append("\",\"volumeIndex\":")
                    append(volume.request.volumeIndex)
                    append(",\"fileName\":\"")
                    append(volume.request.fileName)
                    append("\",\"sizeBytes\":")
                    append(volume.sizeBytes)
                    append(",\"sha256\":\"")
                    append(volume.sha256)
                    append("\"}")
                }
                append("]}")
            }
        respondJson(exchange, STATUS_OK, body)
    }

    private fun respondWithVolume(exchange: HttpExchange) {
        val request = readVolumePath(exchange.requestURI.rawPath)
        val path = destinationDirectory.resolve(request.fileName)
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw RejectedRequest(STATUS_NOT_FOUND, "Archive volume was not found")
        }

        val volume = readStoredVolume(path, request)
        val range = readRange(exchange, volume.sizeBytes)
        val start = range?.start ?: 0L
        val end = range?.end ?: (volume.sizeBytes - 1L)
        val length = end - start + 1L
        val statusCode = if (range == null) STATUS_OK else STATUS_PARTIAL_CONTENT
        val channel =
            FileChannel.open(
                path,
                StandardOpenOption.READ,
                LinkOption.NOFOLLOW_LINKS,
            )
        try {
            if (channel.size() != volume.sizeBytes) {
                throw IOException("Archive volume changed while preparing the download")
            }
            exchange.responseHeaders.set(ACCEPT_RANGES_HEADER, BYTES_VALUE)
            exchange.responseHeaders.set(CACHE_CONTROL_HEADER, NO_STORE_VALUE)
            exchange.responseHeaders.set(CONTENT_TYPE_HEADER, CONTENT_TYPE_BINARY)
            exchange.responseHeaders.set(SHA256_HEADER, volume.sha256)
            exchange.responseHeaders.set(PROTOCOL_HEADER, PROTOCOL_VERSION.toString())
            if (range != null) {
                exchange.responseHeaders.set(
                    CONTENT_RANGE_HEADER,
                    "bytes $start-$end/${volume.sizeBytes}",
                )
            }
            exchange.sendResponseHeaders(statusCode, length)
            channel.position(start)
            exchange.responseBody.use { output ->
                copyRange(channel, output, length)
            }
        } finally {
            channel.close()
        }
    }

    private fun requireAuthorization(exchange: HttpExchange): Boolean {
        if (failedPairingAttempts.get() >= MAX_FAILED_PAIRING_ATTEMPTS) {
            respond(exchange, STATUS_TOO_MANY_REQUESTS, "Pairing session locked")
            return false
        }
        if (!isAuthorized(exchange)) {
            val attempts = failedPairingAttempts.incrementAndGet()
            val status =
                if (attempts >= MAX_FAILED_PAIRING_ATTEMPTS) {
                    STATUS_TOO_MANY_REQUESTS
                } else {
                    STATUS_UNAUTHORIZED
                }
            respond(exchange, status, "Invalid pairing code")
            return false
        }
        return true
    }

    private fun isAuthorized(exchange: HttpExchange): Boolean {
        val authorizationValues = exchange.requestHeaders[AUTHORIZATION_HEADER]
        if (authorizationValues?.size != 1) return false
        val authorization = authorizationValues.single()
        val providedCode =
            if (authorization.startsWith(BEARER_PREFIX) && authorization.length <= MAX_AUTH_HEADER_LENGTH) {
                authorization.removePrefix(BEARER_PREFIX).toByteArray(StandardCharsets.UTF_8)
            } else {
                ByteArray(0)
            }
        val expectedCode = pairingCode.toByteArray(StandardCharsets.UTF_8)
        return MessageDigest.isEqual(expectedCode, providedCode)
    }

    private fun readRequest(exchange: HttpExchange): IncomingVolume {
        val archiveIdValue = requiredHeader(exchange, ARCHIVE_ID_HEADER)
        val archiveId =
            try {
                UUID.fromString(archiveIdValue)
            } catch (e: IllegalArgumentException) {
                throw RejectedRequest(STATUS_BAD_REQUEST, "Invalid archive ID", e)
            }
        val role =
            when (requiredHeader(exchange, VOLUME_ROLE_HEADER)) {
                CORE_ROLE -> VolumeRole.CORE
                MEDIA_ROLE -> VolumeRole.MEDIA
                else -> throw RejectedRequest(STATUS_BAD_REQUEST, "Invalid volume role")
            }
        val volumeIndex =
            requiredHeader(exchange, VOLUME_INDEX_HEADER).toIntOrNull()
                ?: throw RejectedRequest(STATUS_BAD_REQUEST, "Invalid volume index")
        if ((role == VolumeRole.CORE && volumeIndex != 0) ||
            (role == VolumeRole.MEDIA && volumeIndex <= 0)
        ) {
            throw RejectedRequest(STATUS_BAD_REQUEST, "Volume index does not match its role")
        }

        return IncomingVolume(
            archiveId = archiveId,
            role = role,
            volumeIndex = volumeIndex,
            fileName = volumeFileName(archiveId, role, volumeIndex),
        )
    }

    private fun requiredHeader(
        exchange: HttpExchange,
        name: String,
    ): String {
        val values = exchange.requestHeaders[name]
        if (values?.size != 1) {
            throw RejectedRequest(STATUS_BAD_REQUEST, "Missing or repeated $name header")
        }
        return values.first().takeIf(String::isNotBlank)
            ?: throw RejectedRequest(STATUS_BAD_REQUEST, "Empty $name header")
    }

    private fun ensureAvailableSpace(additionalBytes: Int) {
        val requiredBytes = MINIMUM_FREE_SPACE_BYTES + additionalBytes
        val usableBytes = Files.getFileStore(destinationDirectory).usableSpace
        if (usableBytes < requiredBytes) {
            throw RejectedRequest(STATUS_INSUFFICIENT_STORAGE, "Not enough free space on the PC")
        }
    }

    private fun receiveVolume(
        exchange: HttpExchange,
        request: IncomingVolume,
        target: Path,
    ): ReceivedVolume {
        val targetAlreadyExists = Files.exists(target, LinkOption.NOFOLLOW_LINKS)
        val existingInput =
            if (targetAlreadyExists && Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                Files.newInputStream(target)
            } else {
                null
            }
        val temporaryFile =
            if (targetAlreadyExists) {
                null
            } else {
                ensureAvailableSpace(0)
                Files.createTempFile(destinationDirectory, TEMP_FILE_PREFIX, TEMP_FILE_SUFFIX)
            }
        var output: OutputStream? = null
        try {
            output =
                temporaryFile?.let {
                    Files.newOutputStream(
                        it,
                        StandardOpenOption.WRITE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                    )
                }
            val digest = newSha256Digest()
            var receivedBytes = 0L
            var lastProgressNanos = System.nanoTime()
            val buffer = ByteArray(BUFFER_SIZE)
            val headerPrefix = ByteArray(ARCHIVE_HEADER_SIZE)
            var headerBytes = 0
            var headerValidated = false
            val existingBuffer = ByteArray(BUFFER_SIZE)
            var existingMatches = existingInput != null
            val pendingFooter = ByteArray(SHA256_SIZE_BYTES)
            var pendingFooterSize = 0

            fun processVolumeBytes(
                bytes: ByteArray,
                offset: Int,
                length: Int,
            ) {
                if (length == 0) return
                if (receivedBytes > Long.MAX_VALUE - length) {
                    throw RejectedRequest(STATUS_PAYLOAD_TOO_LARGE, "Volume is too large")
                }
                if (headerBytes < headerPrefix.size) {
                    val copiedBytes = minOf(length, headerPrefix.size - headerBytes)
                    System.arraycopy(bytes, offset, headerPrefix, headerBytes, copiedBytes)
                    headerBytes += copiedBytes
                    if (headerBytes == headerPrefix.size) {
                        validateVolumeHeader(headerPrefix, request)
                        headerValidated = true
                    }
                }

                digest.update(bytes, offset, length)
                if (output != null) {
                    ensureAvailableSpace(length)
                    output?.write(bytes, offset, length)
                } else if (existingMatches && existingInput != null) {
                    var comparedBytes = 0
                    while (comparedBytes < length) {
                        val readBytes =
                            existingInput.read(
                                existingBuffer,
                                comparedBytes,
                                length - comparedBytes,
                            )
                        if (readBytes < 0) break
                        if (readBytes > 0) comparedBytes += readBytes
                    }
                    if (comparedBytes != length ||
                        !matchesBytes(existingBuffer, bytes, offset, length)
                    ) {
                        existingMatches = false
                    }
                }
                receivedBytes += length

                val now = System.nanoTime()
                if (now - lastProgressNanos >= PROGRESS_INTERVAL_NANOS) {
                    onProgress(
                        TransferProgress(
                            fileName = request.fileName,
                            bytesReceived = receivedBytes,
                            totalBytes = null,
                        ),
                    )
                    lastProgressNanos = now
                }
            }

            exchange.requestBody.use { input ->
                while (true) {
                    val readBytes = input.read(buffer)
                    if (readBytes < 0) break
                    if (readBytes == 0) continue

                    if (readBytes >= pendingFooter.size) {
                        if (pendingFooterSize > 0) {
                            processVolumeBytes(pendingFooter, 0, pendingFooterSize)
                        }
                        val volumeBytesInBuffer = readBytes - pendingFooter.size
                        processVolumeBytes(buffer, 0, volumeBytesInBuffer)
                        System.arraycopy(
                            buffer,
                            volumeBytesInBuffer,
                            pendingFooter,
                            0,
                            pendingFooter.size,
                        )
                        pendingFooterSize = pendingFooter.size
                    } else {
                        val combined = ByteArray(pendingFooterSize + readBytes)
                        System.arraycopy(pendingFooter, 0, combined, 0, pendingFooterSize)
                        System.arraycopy(buffer, 0, combined, pendingFooterSize, readBytes)
                        val volumeBytesInCombined = maxOf(0, combined.size - pendingFooter.size)
                        processVolumeBytes(combined, 0, volumeBytesInCombined)
                        pendingFooterSize = combined.size - volumeBytesInCombined
                        System.arraycopy(
                            combined,
                            volumeBytesInCombined,
                            pendingFooter,
                            0,
                            pendingFooterSize,
                        )
                    }
                }
            }

            if (pendingFooterSize != pendingFooter.size) {
                throw RejectedRequest(STATUS_BAD_REQUEST, "Archive body is incomplete")
            }
            if (!headerValidated || receivedBytes < ARCHIVE_HEADER_SIZE) {
                throw RejectedRequest(STATUS_BAD_REQUEST, "Archive header is incomplete")
            }
            val sha256 = digest.digest()
            if (!MessageDigest.isEqual(sha256, pendingFooter)) {
                throw RejectedRequest(STATUS_UNPROCESSABLE_ENTITY, "SHA-256 verification failed")
            }

            if (temporaryFile == null) {
                if (existingInput?.read() != -1) {
                    existingMatches = false
                }
                if (!existingMatches) {
                    existingInput?.close()
                    throw RejectedRequest(
                        STATUS_CONFLICT,
                        "A different volume already uses this archive slot",
                        existingSha256 = fileSha256OrNull(target),
                    )
                }
                val checksum = sha256.toHexString()
                persistSha256Metadata(target, checksum)
                return ReceivedVolume(
                    fileName = request.fileName,
                    bytes = receivedBytes,
                    sha256 = checksum,
                    duplicate = true,
                )
            }

            output?.flush()
            output?.close()
            output = null
            moveIntoPlace(temporaryFile, target)
            val checksum = sha256.toHexString()
            persistSha256Metadata(target, checksum)
            return ReceivedVolume(
                fileName = request.fileName,
                bytes = receivedBytes,
                sha256 = checksum,
                duplicate = false,
            )
        } finally {
            try {
                output?.close()
            } finally {
                try {
                    existingInput?.close()
                } finally {
                    temporaryFile?.let(Files::deleteIfExists)
                }
            }
        }
    }

    private fun matchesBytes(
        existing: ByteArray,
        incoming: ByteArray,
        incomingOffset: Int,
        length: Int,
    ): Boolean {
        for (index in 0 until length) {
            if (existing[index] != incoming[incomingOffset + index]) return false
        }
        return true
    }

    private fun validateVolumeHeader(
        prefix: ByteArray,
        request: IncomingVolume,
    ) {
        val header = ByteBuffer.wrap(prefix).order(ByteOrder.BIG_ENDIAN)
        val magic = ByteArray(ARCHIVE_MAGIC.size).also(header::get)
        if (!magic.contentEquals(ARCHIVE_MAGIC)) {
            throw RejectedRequest(STATUS_UNPROCESSABLE_ENTITY, "Invalid archive header")
        }

        val formatVersion = header.short.toInt() and UNSIGNED_SHORT_MASK
        val flags = header.short.toInt() and UNSIGNED_SHORT_MASK
        val roleCode = header.get().toInt() and UNSIGNED_BYTE_MASK
        val volumeIndex = header.int
        val archiveId = UUID(header.long, header.long)
        if (formatVersion < MIN_ARCHIVE_FORMAT_VERSION ||
            flags and ENCRYPTED_FLAG.inv() != 0 ||
            roleCode != request.role.code ||
            volumeIndex != request.volumeIndex ||
            archiveId != request.archiveId
        ) {
            throw RejectedRequest(STATUS_UNPROCESSABLE_ENTITY, "Archive header does not match transfer metadata")
        }
    }

    private fun moveIntoPlace(
        source: Path,
        target: Path,
    ) {
        try {
            Files.move(source, target)
        } catch (e: FileAlreadyExistsException) {
            throw RejectedRequest(
                STATUS_CONFLICT,
                "A volume already uses this archive slot",
                cause = e,
                existingSha256 = fileSha256OrNull(target),
            )
        }
    }

    private fun fileSha256OrNull(path: Path): String? =
        runCatching {
            val digest = newSha256Digest()
            val buffer = ByteArray(BUFFER_SIZE)
            Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            digest.digest().toHexString()
        }.getOrNull()

    private fun listAvailableVolumes(): List<StoredVolume> {
        val result = mutableListOf<StoredVolume>()
        Files.list(destinationDirectory).use { paths ->
            paths
                .filter { path ->
                    val fileName = path.fileName.toString()
                    fileName.startsWith(ARCHIVE_FILE_PREFIX) && fileName.endsWith(ARCHIVE_FILE_SUFFIX)
                }
                .forEach { path ->
                    val request = parseVolumeFileName(path.fileName.toString()) ?: return@forEach
                    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                        throw IOException("Archive volume is not a regular file")
                    }
                    result += readStoredVolume(path, request)
                }
        }
        return result.sortedWith(
            compareBy(
                { it.request.archiveId.toString() },
                { it.request.role.code },
                { it.request.volumeIndex },
            ),
        )
    }

    private fun readStoredVolume(
        path: Path,
        request: IncomingVolume,
    ): StoredVolume {
        val sizeBytes = Files.size(path)
        if (sizeBytes < ARCHIVE_HEADER_SIZE) {
            throw RejectedRequest(STATUS_UNPROCESSABLE_ENTITY, "Archive volume is incomplete")
        }
        validateVolumeHeader(readArchiveHeaderPrefix(path), request)
        val attributes =
            Files.readAttributes(
                path,
                BasicFileAttributes::class.java,
                LinkOption.NOFOLLOW_LINKS,
            )
        val sha256 =
            readSha256Metadata(path, attributes.size(), attributes.lastModifiedTime().toMillis())
                ?: fileSha256(path).also { persistSha256Metadata(path, it) }
        return StoredVolume(request, attributes.size(), sha256)
    }

    private fun parseVolumeFileName(fileName: String): IncomingVolume? {
        val match = ARCHIVE_FILE_PATTERN.matchEntire(fileName) ?: return null
        val archiveId =
            try {
                UUID.fromString(match.groupValues[1])
            } catch (_: IllegalArgumentException) {
                return null
            }
        val roleAndIndex = match.groupValues[2]
        val role: VolumeRole
        val volumeIndex: Int
        if (roleAndIndex == CORE_ROLE) {
            role = VolumeRole.CORE
            volumeIndex = 0
        } else {
            val mediaMatch = MEDIA_FILE_PATTERN.matchEntire(roleAndIndex) ?: return null
            role = VolumeRole.MEDIA
            volumeIndex = mediaMatch.groupValues[1].toIntOrNull() ?: return null
        }
        val expectedName = volumeFileName(archiveId, role, volumeIndex)
        if (fileName != expectedName) return null
        return IncomingVolume(archiveId, role, volumeIndex, expectedName)
    }

    private fun readVolumePath(rawPath: String): IncomingVolume {
        val parts = rawPath.removePrefix("$ENDPOINT/").split('/')
        if (parts.size != 3) {
            throw RejectedRequest(STATUS_NOT_FOUND, "Archive volume was not found")
        }
        val archiveId =
            try {
                UUID.fromString(parts[0])
            } catch (e: IllegalArgumentException) {
                throw RejectedRequest(STATUS_NOT_FOUND, "Archive volume was not found", e)
            }
        val role =
            when (parts[1]) {
                CORE_ROLE -> VolumeRole.CORE
                MEDIA_ROLE -> VolumeRole.MEDIA
                else -> throw RejectedRequest(STATUS_NOT_FOUND, "Archive volume was not found")
            }
        val volumeIndex =
            parts[2].toIntOrNull()
                ?: throw RejectedRequest(STATUS_NOT_FOUND, "Archive volume was not found")
        if ((role == VolumeRole.CORE && volumeIndex != 0) ||
            (role == VolumeRole.MEDIA && volumeIndex <= 0)
        ) {
            throw RejectedRequest(STATUS_NOT_FOUND, "Archive volume was not found")
        }
        return IncomingVolume(
            archiveId = archiveId,
            role = role,
            volumeIndex = volumeIndex,
            fileName = volumeFileName(archiveId, role, volumeIndex),
        )
    }

    private fun readArchiveHeaderPrefix(path: Path): ByteArray {
        val prefix = ByteArray(ARCHIVE_HEADER_SIZE)
        Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { input ->
            var offset = 0
            while (offset < prefix.size) {
                val bytesRead = input.read(prefix, offset, prefix.size - offset)
                if (bytesRead < 0) {
                    throw RejectedRequest(STATUS_UNPROCESSABLE_ENTITY, "Archive header is incomplete")
                }
                offset += bytesRead
            }
        }
        return prefix
    }

    private fun readRange(
        exchange: HttpExchange,
        sizeBytes: Long,
    ): ByteRange? {
        val values = exchange.requestHeaders[RANGE_HEADER] ?: return null
        if (values.size != 1) {
            throw RejectedRequest(
                STATUS_RANGE_NOT_SATISFIABLE,
                "Invalid byte range",
                contentRange = "bytes */$sizeBytes",
            )
        }
        val match =
            RANGE_PATTERN.matchEntire(values.single()) ?: throw RejectedRequest(
                STATUS_RANGE_NOT_SATISFIABLE,
                "Invalid byte range",
                contentRange = "bytes */$sizeBytes",
            )
        val start =
            match.groupValues[1].toLongOrNull()
                ?: throw RejectedRequest(
                    STATUS_RANGE_NOT_SATISFIABLE,
                    "Invalid byte range",
                    contentRange = "bytes */$sizeBytes",
                )
        val requestedEnd = match.groupValues[2].takeIf(String::isNotEmpty)?.toLongOrNull()
        val end = requestedEnd ?: (sizeBytes - 1L)
        if (start >= sizeBytes || end < start) {
            throw RejectedRequest(
                STATUS_RANGE_NOT_SATISFIABLE,
                "Byte range is not satisfiable",
                contentRange = "bytes */$sizeBytes",
            )
        }
        return ByteRange(start, minOf(end, sizeBytes - 1L))
    }

    private fun copyRange(
        channel: FileChannel,
        output: OutputStream,
        length: Long,
    ) {
        val buffer = ByteBuffer.allocate(BUFFER_SIZE)
        var remaining = length
        while (remaining > 0L) {
            buffer.clear()
            buffer.limit(minOf(buffer.capacity().toLong(), remaining).toInt())
            val bytesRead = channel.read(buffer)
            if (bytesRead < 0) {
                throw IOException("Archive volume ended before the requested byte range")
            }
            if (bytesRead == 0) continue
            output.write(buffer.array(), 0, bytesRead)
            remaining -= bytesRead
        }
    }

    private fun fileSha256(path: Path): String {
        val digest = newSha256Digest()
        val buffer = ByteArray(BUFFER_SIZE)
        Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { input ->
            while (true) {
                val bytesRead = input.read(buffer)
                if (bytesRead < 0) break
                digest.update(buffer, 0, bytesRead)
            }
        }
        return digest.digest().toHexString()
    }

    private fun readSha256Metadata(
        volumePath: Path,
        sizeBytes: Long,
        lastModifiedMs: Long,
    ): String? {
        val metadataPath = sha256MetadataPath(volumePath)
        if (!Files.exists(metadataPath, LinkOption.NOFOLLOW_LINKS)) return null
        if (!Files.isRegularFile(metadataPath, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Archive hash metadata is not a regular file")
        }
        if (Files.size(metadataPath) > MAX_HASH_METADATA_BYTES) return null
        val lines = Files.readAllLines(metadataPath, StandardCharsets.US_ASCII)
        if (lines.size != 3 ||
            lines[0].toLongOrNull() != sizeBytes ||
            lines[1].toLongOrNull() != lastModifiedMs ||
            !lines[2].matches(SHA256_PATTERN)
        ) {
            return null
        }
        return lines[2]
    }

    private fun persistSha256Metadata(
        volumePath: Path,
        sha256: String,
    ) {
        val attributes =
            Files.readAttributes(
                volumePath,
                BasicFileAttributes::class.java,
                LinkOption.NOFOLLOW_LINKS,
            )
        val metadata =
            "${attributes.size()}\n${attributes.lastModifiedTime().toMillis()}\n$sha256\n"
                .toByteArray(StandardCharsets.US_ASCII)
        val target = sha256MetadataPath(volumePath)
        val temporary = Files.createTempFile(destinationDirectory, HASH_TEMP_PREFIX, HASH_TEMP_SUFFIX)
        try {
            Files.write(temporary, metadata, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)
            try {
                Files.move(
                    temporary,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun sha256MetadataPath(volumePath: Path): Path =
        destinationDirectory.resolve(".$ARCHIVE_FILE_PREFIX${volumePath.fileName}.sha256")

    private fun newSha256Digest(): MessageDigest =
        try {
            MessageDigest.getInstance(SHA256_ALGORITHM)
        } catch (e: NoSuchAlgorithmException) {
            throw IOException("SHA-256 is unavailable", e)
        }

    private fun respond(
        exchange: HttpExchange,
        statusCode: Int,
        message: String,
        sha256: String? = null,
    ) {
        val body = message.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.set(CONTENT_TYPE_HEADER, CONTENT_TYPE_TEXT)
        exchange.responseHeaders.set(CACHE_CONTROL_HEADER, NO_STORE_VALUE)
        sha256?.let { exchange.responseHeaders.set(SHA256_HEADER, it) }
        exchange.sendResponseHeaders(statusCode, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
    }

    private fun respondJson(
        exchange: HttpExchange,
        statusCode: Int,
        body: String,
    ) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.set(CONTENT_TYPE_HEADER, CONTENT_TYPE_JSON)
        exchange.responseHeaders.set(CACHE_CONTROL_HEADER, NO_STORE_VALUE)
        exchange.responseHeaders.set(PROTOCOL_HEADER, PROTOCOL_VERSION.toString())
        exchange.sendResponseHeaders(statusCode, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun volumeFileName(
        archiveId: UUID,
        role: VolumeRole,
        volumeIndex: Int,
    ): String =
        when (role) {
            VolumeRole.CORE -> "chatstat-$archiveId-core.chatstat"
            VolumeRole.MEDIA -> "chatstat-$archiveId-media-${volumeIndex.toString().padStart(3, '0')}.chatstat"
        }

    private fun VolumeRole.toProtocolRole(): String =
        when (this) {
            VolumeRole.CORE -> CORE_ROLE
            VolumeRole.MEDIA -> MEDIA_ROLE
        }

    private fun ByteArray.toHexString(): String =
        buildString(size * 2) {
            for (byte in this@toHexString) {
                val value = byte.toInt() and 0xff
                append(HEX_DIGITS[value ushr 4])
                append(HEX_DIGITS[value and 0x0f])
            }
        }

    private fun validateDestination(path: Path): Path {
        if (!Files.isDirectory(path) || !Files.isWritable(path)) {
            throw IOException("Destination must be an existing writable folder")
        }
        return path.toRealPath()
    }

    private data class IncomingVolume(
        val archiveId: UUID,
        val role: VolumeRole,
        val volumeIndex: Int,
        val fileName: String,
    )

    private data class StoredVolume(
        val request: IncomingVolume,
        val sizeBytes: Long,
        val sha256: String,
    )

    private data class ByteRange(
        val start: Long,
        val end: Long,
    )

    private enum class VolumeRole(val code: Int) {
        CORE(0),
        MEDIA(1),
    }

    private class RejectedRequest(
        val statusCode: Int,
        message: String,
        cause: Throwable? = null,
        val existingSha256: String? = null,
        val contentRange: String? = null,
    ) : IOException(message, cause)

    companion object {
        const val ENDPOINT = "/api/v1/volumes"
        const val SESSION_ENDPOINT = "/api/v1/session"

        /** Transfer protocol spoken by this receiver. The app refuses a receiver with a different value. */
        const val PROTOCOL_VERSION = 2
        const val PROTOCOL_HEADER = "X-ChatStat-Receiver-Protocol"

        private const val AUTHORIZATION_HEADER = "Authorization"
        private const val BEARER_PREFIX = "Bearer "
        private const val CACHE_CONTROL_HEADER = "Cache-Control"
        private const val CONTENT_TYPE_HEADER = "Content-Type"
        private const val CONTENT_TYPE_TEXT = "text/plain; charset=utf-8"
        private const val CONTENT_TYPE_JSON = "application/json; charset=utf-8"
        private const val CONTENT_TYPE_BINARY = "application/octet-stream"
        private const val ACCEPT_RANGES_HEADER = "Accept-Ranges"
        private const val CONTENT_RANGE_HEADER = "Content-Range"
        private const val RANGE_HEADER = "Range"
        private const val BYTES_VALUE = "bytes"

        /**
         * The receiver only moves bytes: it checks the frozen 33-byte header prefix (magic, version,
         * flags, role, index, archive id) and accepts any format version from 1 up, so a new app format
         * never needs a new receiver. Changing that prefix needs a new [PROTOCOL_VERSION] instead.
         */
        private const val MIN_ARCHIVE_FORMAT_VERSION = 1
        private const val ENCRYPTED_FLAG = 1
        private const val CORE_ROLE = "core"
        private const val LOOPBACK_ADDRESS = "127.0.0.1"
        private const val MEDIA_ROLE = "media"
        private const val ARCHIVE_HEADER_SIZE = 33
        private const val NO_STORE_VALUE = "no-store"
        private const val SHA256_ALGORITHM = "SHA-256"
        private const val TEMP_FILE_PREFIX = ".chatstat-"
        private const val TEMP_FILE_SUFFIX = ".part"
        private const val HASH_TEMP_PREFIX = ".chatstat-hash-"
        private const val HASH_TEMP_SUFFIX = ".part"
        private const val ARCHIVE_FILE_PREFIX = "chatstat-"
        private const val ARCHIVE_FILE_SUFFIX = ".chatstat"
        private const val VOLUME_INDEX_HEADER = "X-ChatStat-Volume-Index"
        private const val VOLUME_ROLE_HEADER = "X-ChatStat-Volume-Role"
        private const val ARCHIVE_ID_HEADER = "X-ChatStat-Archive-Id"
        private const val SHA256_HEADER = "X-ChatStat-Sha256"
        private const val FREE_BYTES_HEADER = "X-ChatStat-Free-Bytes"
        private const val SHA256_SIZE_BYTES = 32
        private const val MAX_AUTH_HEADER_LENGTH = 64
        private const val MAX_FAILED_PAIRING_ATTEMPTS = 10
        private const val MAX_PORT = 65535
        private const val MINIMUM_FREE_SPACE_BYTES = 32L * 1024L * 1024L
        private const val PROGRESS_INTERVAL_NANOS = 250_000_000L
        private const val BUFFER_SIZE = 256 * 1024
        private const val STATUS_OK = 200
        private const val STATUS_CREATED = 201
        private const val STATUS_BAD_REQUEST = 400
        private const val STATUS_UNAUTHORIZED = 401
        private const val STATUS_NOT_FOUND = 404
        private const val STATUS_METHOD_NOT_ALLOWED = 405
        private const val STATUS_CONFLICT = 409
        private const val STATUS_PARTIAL_CONTENT = 206
        private const val STATUS_RANGE_NOT_SATISFIABLE = 416
        private const val STATUS_PAYLOAD_TOO_LARGE = 413
        private const val STATUS_UNPROCESSABLE_ENTITY = 422
        private const val STATUS_TOO_MANY_REQUESTS = 429
        private const val STATUS_INSUFFICIENT_STORAGE = 507
        private const val STATUS_INTERNAL_SERVER_ERROR = 500
        private const val MAX_HASH_METADATA_BYTES = 128L
        private const val UNSIGNED_BYTE_MASK = 0xff
        private const val UNSIGNED_SHORT_MASK = 0xffff
        private val PAIRING_CODE_PATTERN = Regex("\\d{8}")
        private val RANGE_PATTERN = Regex("bytes=([0-9]+)-([0-9]*)")
        private val ARCHIVE_FILE_PATTERN =
            Regex(
                "^chatstat-([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})-" +
                    "(core|media-[0-9]{3,})\\.chatstat$",
            )
        private val MEDIA_FILE_PATTERN = Regex("media-([0-9]{3,})")
        private val SHA256_PATTERN = Regex("[0-9a-f]{64}")
        private val ARCHIVE_MAGIC = "CHATSTAT".toByteArray(StandardCharsets.US_ASCII)
        private val HEX_DIGITS = "0123456789abcdef"

        fun generatePairingCode(random: SecureRandom = SecureRandom()): String =
            random.nextInt(PAIRING_CODE_RANGE).toString().padStart(PAIRING_CODE_LENGTH, '0')

        private fun validatePort(requestedPort: Int): Int {
            require(requestedPort in 0..MAX_PORT) { "Port must be between 0 and $MAX_PORT" }
            return requestedPort
        }
    }
}

data class TransferProgress(
    val fileName: String,
    val bytesReceived: Long,
    val totalBytes: Long?,
)

data class ReceivedVolume(
    val fileName: String,
    val bytes: Long,
    val sha256: String,
    val duplicate: Boolean,
)

private const val PAIRING_CODE_LENGTH = 8
private const val PAIRING_CODE_RANGE = 100_000_000
