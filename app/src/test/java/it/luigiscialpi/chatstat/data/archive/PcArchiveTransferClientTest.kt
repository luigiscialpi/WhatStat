package it.luigiscialpi.chatstat.data.archive

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

class PcArchiveTransferClientTest {
    @Test
    fun `streams archive and verifies the receiver digest`() {
        val payload = "media payload".toByteArray()
        val header = ArchiveHeader(ArchiveVolumeRole.CORE, 0, UUID.randomUUID())
        val expectedVolume = archiveBytes(header, payload)

        withServer({ it }) { port, request ->
            val session = PcArchiveTransferClient().openSession(port, PAIRING_CODE)
            val progress = mutableListOf<Long>()
            try {
                val result =
                    runBlocking {
                        session.sendVolume(
                            header = header,
                            onProgress = { progress.add(it) },
                        ) {
                            header.writeTo(it)
                            it.write(payload)
                            it.close()
                        }
                    }

                assertEquals(header.archiveId, result.archiveId)
                assertEquals(ArchiveVolumeRole.CORE, result.role)
                assertEquals(0, result.volumeIndex)
                assertEquals(expectedVolume.size.toLong(), result.bytesSent)
                assertEquals(sha256(expectedVolume), result.sha256)
                assertFalse(result.duplicate)
                assertArrayEquals(expectedVolume, request.get().volume)
                assertEquals(sha256(expectedVolume), request.get().footerSha256)
                assertEquals("Bearer $PAIRING_CODE", request.get().authorization)
                assertEquals(header.archiveId.toString(), request.get().archiveId)
                assertEquals("core", request.get().role)
                assertTrue(progress.isNotEmpty())
            } finally {
                session.close()
            }
        }
    }

    @Test
    fun `rejects a receiver digest that differs from the sent volume`() {
        val header = ArchiveHeader(ArchiveVolumeRole.CORE, 0, UUID.randomUUID())
        val payload = "payload".toByteArray()

        withServer({ "0".repeat(64) }) { port, _ ->
            val session = PcArchiveTransferClient().openSession(port, PAIRING_CODE)
            try {
                assertThrows(IOException::class.java) {
                    runBlocking {
                        session.sendVolume(header) {
                            header.writeTo(it)
                            it.write(payload)
                        }
                    }
                }
            } finally {
                session.close()
            }
        }
    }

    @Test
    fun `a ZIP writer closing its stream still lets the client send the checksum`() {
        val header = ArchiveHeader(ArchiveVolumeRole.CORE, 0, UUID.randomUUID())

        withServer({ it }) { port, request ->
            PcArchiveTransferClient().openSession(port, PAIRING_CODE).use { session ->
                val result =
                    runBlocking {
                        // ArchiveCoreBuilder wraps the transfer stream in a ZipOutputStream and closes it.
                        session.sendVolume(header) { output ->
                            header.writeTo(output)
                            ZipOutputStream(output).use { zip ->
                                zip.putNextEntry(ZipEntry("manifest.json"))
                                zip.write("{}".toByteArray())
                                zip.closeEntry()
                            }
                        }
                    }

                assertEquals(request.get().volume.size.toLong(), result.bytesSent)
                assertEquals(sha256(request.get().volume), request.get().footerSha256)
            }
        }
    }

    @Test
    fun `session check returns the receiver free space`() {
        withReadinessServer("HTTP/1.1 200 OK\r\nX-ChatStat-Free-Bytes: 4096\r\nX-ChatStat-Receiver-Protocol: 1\r\n") { port ->
            PcArchiveTransferClient().openSession(port, PAIRING_CODE).use { session ->
                assertEquals(4096L, runBlocking { session.checkReady() })
            }
        }
    }

    @Test
    fun `session check rejects a receiver without the expected protocol`() {
        withReadinessServer("HTTP/1.1 200 OK\r\nX-ChatStat-Free-Bytes: 4096\r\n") { port ->
            PcArchiveTransferClient().openSession(port, PAIRING_CODE).use { session ->
                val missing =
                    assertThrows(PcReceiverProtocolException::class.java) {
                        runBlocking { session.checkReady() }
                    }
                assertEquals(null, missing.receiverProtocol)
            }
        }
        withReadinessServer("HTTP/1.1 200 OK\r\nX-ChatStat-Free-Bytes: 4096\r\nX-ChatStat-Receiver-Protocol: 2\r\n") { port ->
            PcArchiveTransferClient().openSession(port, PAIRING_CODE).use { session ->
                val newer =
                    assertThrows(PcReceiverProtocolException::class.java) {
                        runBlocking { session.checkReady() }
                    }
                assertEquals(2, newer.receiverProtocol)
            }
        }
    }

    @Test
    fun `session check exposes the status of a rejected pairing code`() {
        withReadinessServer("HTTP/1.1 401 Unauthorized\r\n") { port ->
            PcArchiveTransferClient().openSession(port, PAIRING_CODE).use { session ->
                val error =
                    assertThrows(PcReceiverRejectedException::class.java) {
                        runBlocking { session.checkReady() }
                    }
                assertEquals(401, error.statusCode)
            }
        }
    }

    @Test
    fun `write stall watchdog aborts a stalled volume upload`() {
        val header = ArchiveHeader(ArchiveVolumeRole.MEDIA, 1, UUID.randomUUID())
        ServerSocket(0, 0, InetAddress.getByName(LOOPBACK_ADDRESS)).use { server ->
            val acceptThread =
                thread(start = true) {
                    runCatching {
                        server.accept().use { socket ->
                            Thread.sleep(1_500L)
                            socket.close()
                        }
                    }
                }
            try {
                val client = PcArchiveTransferClient(writeStallTimeoutMillis = 150L)
                client.openSession(server.localPort, PAIRING_CODE).use { session ->
                    val error =
                        assertThrows(PcWriteStallException::class.java) {
                            runBlocking {
                                session.sendVolume(header) { output ->
                                    header.writeTo(output)
                                    Thread.sleep(450L)
                                    output.write(ByteArray(128 * 1024))
                                    output.flush()
                                }
                            }
                        }
                    assertEquals(150L, error.timeoutMillis)
                }
            } finally {
                acceptThread.join(1_000L)
            }
        }
    }

    @Test
    fun `conflict response preserves existing sha256 header when present`() {
        val header = ArchiveHeader(ArchiveVolumeRole.CORE, 0, UUID.randomUUID())
        val existingHash = "a".repeat(64)
        withServer(
            responseSha256 = { existingHash },
            statusLine = "HTTP/1.1 409 Conflict",
        ) { port, _ ->
            PcArchiveTransferClient().openSession(port, PAIRING_CODE).use { session ->
                val error =
                    assertThrows(PcReceiverRejectedException::class.java) {
                        runBlocking {
                            session.sendVolume(header) { output ->
                                header.writeTo(output)
                            }
                        }
                    }
                assertEquals(409, error.statusCode)
                assertEquals(existingHash, error.existingSha256)
            }
        }
    }

    private fun withReadinessServer(
        statusAndHeaders: String,
        block: (Int) -> Unit,
    ) {
        ServerSocket(0, 0, InetAddress.getByName(LOOPBACK_ADDRESS)).use { server ->
            server.soTimeout = SOCKET_TIMEOUT_MILLIS
            val serverThread =
                Thread {
                    server.accept().use { socket ->
                        socket.soTimeout = SOCKET_TIMEOUT_MILLIS
                        val input = socket.getInputStream()
                        readHttpLine(input)
                        readHeaders(input)
                        val response = "${statusAndHeaders}Content-Length: 0\r\nConnection: close\r\n\r\n"
                        socket.getOutputStream().write(response.toByteArray(StandardCharsets.US_ASCII))
                        socket.getOutputStream().flush()
                    }
                }.apply {
                    isDaemon = true
                    start()
                }

            block(server.localPort)
            serverThread.join(SOCKET_TIMEOUT_MILLIS.toLong())
            assertFalse("Local HTTP receiver did not finish", serverThread.isAlive)
        }
    }

    private fun withServer(
        responseSha256: (String) -> String,
        statusLine: String = "HTTP/1.1 201 Created",
        block: (Int, AtomicReference<ReceivedRequest>) -> Unit,
    ) {
        val server = ServerSocket(0, 0, InetAddress.getByName(LOOPBACK_ADDRESS))
        server.soTimeout = SOCKET_TIMEOUT_MILLIS
        val request = AtomicReference<ReceivedRequest>()
        val serverFailure = AtomicReference<Throwable?>()
        val serverThread =
            Thread {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = SOCKET_TIMEOUT_MILLIS
                        handleRequest(socket, responseSha256, statusLine, request)
                    }
                } catch (e: Throwable) {
                    serverFailure.set(e)
                }
            }.apply {
                isDaemon = true
                name = "pc-transfer-test-server"
                start()
            }

        try {
            block(server.localPort, request)
            serverThread.join(SOCKET_TIMEOUT_MILLIS.toLong())
            assertFalse("Local HTTP receiver did not finish", serverThread.isAlive)
            serverFailure.get()?.let { throw AssertionError("Local HTTP receiver failed", it) }
        } finally {
            server.close()
            serverThread.interrupt()
            serverThread.join(SHUTDOWN_TIMEOUT_MILLIS)
        }
    }

    private fun handleRequest(
        socket: Socket,
        responseSha256: (String) -> String,
        statusLine: String,
        capturedRequest: AtomicReference<ReceivedRequest>,
    ) {
        val input = socket.getInputStream()
        val requestLine = readHttpLine(input)
        if (!requestLine.startsWith("POST ")) throw IOException("Expected a POST request")
        val headers = readHeaders(input)
        if (headers["expect"] == "100-continue") {
            socket.getOutputStream().write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
        }
        val body = readChunkedBody(input, headers)
        val volumeSize = body.size - SHA256_SIZE_BYTES
        if (volumeSize < 0) throw IOException("Transfer footer is missing")
        val volume = body.copyOfRange(0, volumeSize)
        val footer = body.copyOfRange(volumeSize, body.size)
        val digest = sha256(volume)
        capturedRequest.set(
            ReceivedRequest(
                volume = volume,
                footerSha256 = footer.toHexString(),
                authorization = headers["authorization"].orEmpty(),
                archiveId = headers[ARCHIVE_ID_HEADER].orEmpty(),
                role = headers[VOLUME_ROLE_HEADER].orEmpty(),
            ),
        )

        val response =
            "$statusLine\r\n" +
                "$SHA256_HEADER: ${responseSha256(digest)}\r\n" +
                "Content-Length: 0\r\n" +
                "Connection: close\r\n\r\n"
        socket.getOutputStream().write(response.toByteArray(StandardCharsets.US_ASCII))
        socket.getOutputStream().flush()
    }

    private fun readHeaders(input: InputStream): Map<String, String> {
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = readHttpLine(input)
            if (line.isEmpty()) return headers
            val separator = line.indexOf(':')
            if (separator <= 0) throw IOException("Invalid HTTP header")
            headers[line.substring(0, separator).lowercase()] = line.substring(separator + 1).trim()
        }
    }

    private fun readChunkedBody(
        input: InputStream,
        headers: Map<String, String>,
    ): ByteArray {
        if (headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) != true) {
            throw IOException("Expected a chunked request body")
        }

        val body = ByteArrayOutputStream()
        while (true) {
            val chunkSize =
                readHttpLine(input)
                    .substringBefore(';')
                    .trim()
                    .toIntOrNull(16)
                    ?: throw IOException("Invalid HTTP chunk size")
            if (chunkSize == 0) {
                while (readHttpLine(input).isNotEmpty()) {
                    continue
                }
                return body.toByteArray()
            }

            body.write(readExactly(input, chunkSize))
            if (readHttpLine(input).isNotEmpty()) throw IOException("Invalid HTTP chunk terminator")
        }
    }

    private fun readHttpLine(input: InputStream): String {
        val line = ByteArrayOutputStream()
        while (true) {
            val value = input.read()
            if (value < 0) throw EOFException("Unexpected end of HTTP request")
            if (value == CARRIAGE_RETURN) {
                if (input.read() != LINE_FEED) throw IOException("Invalid HTTP line ending")
                return String(line.toByteArray(), StandardCharsets.US_ASCII)
            }
            line.write(value)
        }
    }

    private fun readExactly(
        input: InputStream,
        length: Int,
    ): ByteArray {
        val bytes = ByteArray(length)
        var offset = 0
        while (offset < bytes.size) {
            val read = input.read(bytes, offset, bytes.size - offset)
            if (read < 0) throw EOFException("Unexpected end of HTTP chunk")
            if (read > 0) offset += read
        }
        return bytes
    }

    private fun archiveBytes(
        header: ArchiveHeader,
        payload: ByteArray,
    ): ByteArray =
        ByteArrayOutputStream().use { output ->
            header.writeTo(output)
            output.write(payload)
            output.toByteArray()
        }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .toHexString()

    private fun ByteArray.toHexString(): String = joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private data class ReceivedRequest(
        val volume: ByteArray,
        val footerSha256: String,
        val authorization: String,
        val archiveId: String,
        val role: String,
    )

    private companion object {
        const val PAIRING_CODE = "12345678"
        const val LOOPBACK_ADDRESS = "127.0.0.1"
        const val ARCHIVE_ID_HEADER = "x-chatstat-archive-id"
        const val VOLUME_ROLE_HEADER = "x-chatstat-volume-role"
        const val SHA256_HEADER = "X-ChatStat-Sha256"
        const val SHA256_SIZE_BYTES = 32
        const val CARRIAGE_RETURN = 13
        const val LINE_FEED = 10
        const val SOCKET_TIMEOUT_MILLIS = 10_000
        const val SHUTDOWN_TIMEOUT_MILLIS = 1_000L
    }
}
