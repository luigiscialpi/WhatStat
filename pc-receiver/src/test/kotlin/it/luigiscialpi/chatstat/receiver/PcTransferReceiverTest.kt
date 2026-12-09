package it.luigiscialpi.chatstat.receiver

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.UUID

class PcTransferReceiverTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `authenticated upload is saved with a verified archive name`() {
        val payload = "chatstat archive payload".toByteArray()
        val archiveId = UUID.randomUUID()

        withReceiver { receiver, destination ->
            val response = upload(receiver, payload, archiveId = archiveId)

            assertEquals(201, response.statusCode)
            assertEquals(
                sha256(buildVolume(payload, archiveId, "core", 0)),
                response.sha256,
            )
            val archiveFile = destination.resolve("chatstat-$archiveId-core.chatstat")
            assertArrayEquals(buildVolume(payload, archiveId, "core", 0), Files.readAllBytes(archiveFile))
            assertTrue(Files.list(destination).use { paths -> paths.noneMatch { it.fileName.toString().endsWith(".part") } })
        }
    }

    @Test
    fun `media volume is saved using its archive index`() {
        val payload = "media payload".toByteArray()
        val archiveId = UUID.randomUUID()

        withReceiver { receiver, destination ->
            val response =
                upload(
                    receiver = receiver,
                    payload = payload,
                    archiveId = archiveId,
                    role = "media",
                    volumeIndex = 3,
                )

            assertEquals(201, response.statusCode)
            assertArrayEquals(
                buildVolume(payload, archiveId, "media", 3),
                Files.readAllBytes(destination.resolve("chatstat-$archiveId-media-003.chatstat")),
            )
        }
    }

    @Test
    fun `retry is idempotent and different data cannot overwrite received volume`() {
        val archiveId = UUID.randomUUID()
        val payload = "first payload".toByteArray()

        withReceiver { receiver, destination ->
            val first = upload(receiver, payload, archiveId = archiveId)
            val retry = upload(receiver, payload, archiveId = archiveId)
            val conflicting = upload(receiver, "different payload".toByteArray(), archiveId = archiveId)

            assertEquals(201, first.statusCode)
            assertEquals(200, retry.statusCode)
            assertEquals(409, conflicting.statusCode)
            assertEquals(first.sha256, conflicting.sha256)
            assertArrayEquals(
                buildVolume(payload, archiveId, "core", 0),
                Files.readAllBytes(destination.resolve("chatstat-$archiveId-core.chatstat")),
            )
        }
    }

    @Test
    fun `hash mismatch leaves no partial or final file`() {
        val payload = "unverified payload".toByteArray()

        withReceiver { receiver, destination ->
            val response =
                upload(
                    receiver = receiver,
                    payload = payload,
                    footerSha256 = "0".repeat(64),
                )

            assertEquals(422, response.statusCode)
            assertTrue(Files.list(destination).use { paths -> paths.findAny().isEmpty })
        }
    }

    @Test
    fun `missing checksum footer leaves no partial or final file`() {
        val payload = "incomplete payload".toByteArray()

        withReceiver { receiver, destination ->
            val response = upload(receiver, payload, includeFooter = false)

            assertEquals(400, response.statusCode)
            assertTrue(Files.list(destination).use { paths -> paths.findAny().isEmpty })
        }
    }

    @Test
    fun `archive header must match transfer metadata`() {
        val payload = "payload".toByteArray()

        withReceiver { receiver, destination ->
            val response =
                upload(
                    receiver = receiver,
                    payload = payload,
                    headerArchiveId = UUID.randomUUID(),
                )

            assertEquals(422, response.statusCode)
            assertTrue(Files.list(destination).use { paths -> paths.findAny().isEmpty })
        }
    }

    @Test
    fun `volumes of any format version from 1 up are accepted`() {
        val payload = "payload".toByteArray()

        withReceiver { receiver, destination ->
            // 1 = first format, 2 = current app format, 3 = a future one the receiver must not block.
            for (version in intArrayOf(1, 2, 3, 0xFFFF)) {
                val archiveId = UUID.randomUUID()

                val response = upload(receiver, payload, archiveId = archiveId, formatVersion = version)

                assertEquals("format version $version", 201, response.statusCode)
                assertTrue(Files.exists(destination.resolve("chatstat-$archiveId-core.chatstat")))
            }
        }
    }

    @Test
    fun `format version zero is rejected`() {
        withReceiver { receiver, destination ->
            val response = upload(receiver, "payload".toByteArray(), formatVersion = 0)

            assertEquals(422, response.statusCode)
            assertTrue(Files.list(destination).use { paths -> paths.findAny().isEmpty })
        }
    }

    @Test
    fun `invalid pairing code is rejected before receiving data`() {
        val payload = "unauthorized payload".toByteArray()

        withReceiver { receiver, destination ->
            val response = upload(receiver, payload, pairingCode = "00000000")

            assertEquals(401, response.statusCode)
            assertTrue(Files.list(destination).use { paths -> paths.findAny().isEmpty })
        }
    }

    @Test
    fun `repeated authorization headers are rejected`() {
        val payload = "unauthorized payload".toByteArray()

        withReceiver { receiver, destination ->
            val response = upload(receiver, payload, repeatAuthorizationHeader = true)

            assertEquals(401, response.statusCode)
            assertTrue(Files.list(destination).use { paths -> paths.findAny().isEmpty })
        }
    }

    @Test
    fun `pairing session locks after repeated invalid codes`() {
        val payload = "payload".toByteArray()

        withReceiver { receiver, destination ->
            repeat(9) {
                assertEquals(401, upload(receiver, payload, pairingCode = "00000000").statusCode)
            }
            assertEquals(429, upload(receiver, payload, pairingCode = "00000000").statusCode)
            assertEquals(429, upload(receiver, payload).statusCode)
            assertFalse(Files.list(destination).use { paths -> paths.findAny().isPresent })
        }
    }

    @Test
    fun `invalid volume metadata is rejected`() {
        val payload = "payload".toByteArray()

        withReceiver { receiver, destination ->
            val response = upload(receiver, payload, role = "media", volumeIndex = 0)

            assertEquals(400, response.statusCode)
            assertTrue(Files.list(destination).use { paths -> paths.findAny().isEmpty })
        }
    }

    @Test
    fun `session check reports free space only to the paired phone`() {
        withReceiver { receiver, destination ->
            val ready = checkSession(receiver, PAIRING_CODE)
            val rejected = checkSession(receiver, "00000000")

            assertEquals(200, ready.first)
            assertTrue(requireNotNull(ready.second).toLong() >= 0L)
            assertEquals(401, rejected.first)
            assertEquals(null, rejected.second)
            assertTrue(Files.list(destination).use { paths -> paths.findAny().isEmpty })
        }
    }

    @Test
    fun `session check declares the protocol version`() {
        withReceiver { receiver, _ ->
            val connection =
                URL("http://127.0.0.1:${receiver.port}${PcTransferReceiver.SESSION_ENDPOINT}")
                    .openConnection() as HttpURLConnection
            connection.setRequestProperty("Authorization", "Bearer $PAIRING_CODE")
            try {
                assertEquals(200, connection.responseCode)
                assertEquals(
                    PcTransferReceiver.PROTOCOL_VERSION.toString(),
                    connection.getHeaderField(PcTransferReceiver.PROTOCOL_HEADER),
                )
            } finally {
                connection.disconnect()
            }
        }
    }

    @Test
    fun `failed session checks count towards the pairing lock`() {
        withReceiver { receiver, _ ->
            repeat(9) {
                assertEquals(401, checkSession(receiver, "00000000").first)
            }
            assertEquals(429, checkSession(receiver, "00000000").first)
            assertEquals(429, upload(receiver, "payload".toByteArray()).statusCode)
        }
    }

    private fun checkSession(
        receiver: PcTransferReceiver,
        pairingCode: String,
    ): Pair<Int, String?> {
        val connection =
            URL("http://127.0.0.1:${receiver.port}${PcTransferReceiver.SESSION_ENDPOINT}")
                .openConnection() as HttpURLConnection
        connection.setRequestProperty("Authorization", "Bearer $pairingCode")
        return try {
            connection.responseCode to connection.getHeaderField("X-ChatStat-Free-Bytes")
        } finally {
            connection.disconnect()
        }
    }

    private fun withReceiver(block: (PcTransferReceiver, Path) -> Unit) {
        val destination = temporaryFolder.newFolder().toPath()
        val receiver = PcTransferReceiver(destination, PAIRING_CODE)
        receiver.start()
        try {
            block(receiver, destination)
        } finally {
            receiver.close()
        }
    }

    private fun upload(
        receiver: PcTransferReceiver,
        payload: ByteArray,
        pairingCode: String = PAIRING_CODE,
        archiveId: UUID = UUID.randomUUID(),
        role: String = "core",
        volumeIndex: Int = 0,
        footerSha256: String? = null,
        includeFooter: Boolean = true,
        headerArchiveId: UUID = archiveId,
        repeatAuthorizationHeader: Boolean = false,
        formatVersion: Int = CURRENT_FORMAT_VERSION,
    ): HttpResponse {
        val volumeBytes = buildVolume(payload, headerArchiveId, role, volumeIndex, formatVersion)
        val connection =
            URL("http://127.0.0.1:${receiver.port}${PcTransferReceiver.ENDPOINT}")
                .openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setChunkedStreamingMode(17)
        connection.setRequestProperty("Authorization", "Bearer $pairingCode")
        if (repeatAuthorizationHeader) {
            connection.addRequestProperty("Authorization", "Bearer $pairingCode")
        }
        connection.setRequestProperty("X-ChatStat-Archive-Id", archiveId.toString())
        connection.setRequestProperty("X-ChatStat-Volume-Role", role)
        connection.setRequestProperty("X-ChatStat-Volume-Index", volumeIndex.toString())
        val checksum = (footerSha256 ?: sha256(volumeBytes)).hexToBytes()
        connection.outputStream.use { output ->
            output.write(volumeBytes)
            if (includeFooter) {
                output.write(checksum)
            }
        }

        val responseCode = connection.responseCode
        val responseStream = if (responseCode >= 400) connection.errorStream else connection.inputStream
        val responseBody = responseStream?.bufferedReader()?.use { it.readText() }.orEmpty()
        val responseSha256 = connection.getHeaderField("X-ChatStat-Sha256").orEmpty()
        connection.disconnect()
        return HttpResponse(responseCode, responseBody, responseSha256)
    }

    private fun buildVolume(
        payload: ByteArray,
        archiveId: UUID,
        role: String,
        volumeIndex: Int,
        formatVersion: Int = CURRENT_FORMAT_VERSION,
    ): ByteArray {
        val roleCode = if (role == "media") 1 else 0
        return ByteBuffer
            .allocate(33 + payload.size)
            .order(ByteOrder.BIG_ENDIAN)
            .put("CHATSTAT".toByteArray(StandardCharsets.US_ASCII))
            .putShort(formatVersion.toShort())
            .putShort(0)
            .put(roleCode.toByte())
            .putInt(volumeIndex)
            .putLong(archiveId.mostSignificantBits)
            .putLong(archiveId.leastSignificantBits)
            .put(payload)
            .array()
    }

    private fun sha256(payload: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(payload)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun String.hexToBytes(): ByteArray =
        ByteArray(length / 2) { index ->
            substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }

    private data class HttpResponse(
        val statusCode: Int,
        val body: String,
        val sha256: String,
    )

    private companion object {
        const val PAIRING_CODE = "12345678"

        /** Mirrors the app's `ArchiveHeader.CURRENT_FORMAT_VERSION`; the receiver must not depend on it. */
        const val CURRENT_FORMAT_VERSION = 2
    }
}
