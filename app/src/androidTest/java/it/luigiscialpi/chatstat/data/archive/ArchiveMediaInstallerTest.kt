package it.luigiscialpi.chatstat.data.archive

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Random
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class ArchiveMediaInstallerTest {
    @Test
    fun installsMultipleVolumesAndReimportsIdempotently() =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "archive_media_import_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())
            val filesDirectory = File(workDirectory, "app-files")
            assertTrue(filesDirectory.mkdirs())
            val context =
                object : ContextWrapper(baseContext) {
                    override fun getApplicationContext(): Context = this

                    override fun getFilesDir(): File = filesDirectory
                }
            val archiveId = UUID.randomUUID()
            val firstVolume =
                createMediaVolume(
                    workDirectory = workDirectory,
                    archiveId = archiveId,
                    index = 1,
                    entries = mapOf("WhatsApp Images/photo.jpg" to byteArrayOf(1, 2, 3)),
                )
            val secondVolume =
                createMediaVolume(
                    workDirectory = workDirectory,
                    archiveId = archiveId,
                    index = 2,
                    entries =
                        mapOf(
                            "WhatsApp Audio/voice.opus" to byteArrayOf(4, 5, 6),
                            "WhatsApp Documents/readme.txt" to byteArrayOf(7, 8, 9),
                        ),
                )
            val installer = ArchiveMediaInstaller(context, PlainArchiveStreamFactory, PcArchiveTransferClient())

            try {
                val progress = mutableListOf<Float?>()
                installer.importVolume(volumeDocument(firstVolume), onProgress = progress::add)
                installer.importVolume(volumeDocument(secondVolume))
                assertTrue(progress.any { it != null && it > 0f })
                assertEquals(null, progress.last())

                val archiveRoot = File(filesDirectory, "lite_media/lite_archive_$archiveId")
                assertArrayEquals(
                    byteArrayOf(4, 5, 6),
                    File(archiveRoot, "files/WhatsApp Audio/voice.opus").readBytes(),
                )
                assertEquals(
                    "lite_archive_$archiveId/files/WhatsApp Audio/voice.opus",
                    ArchivePaths.localPathFor(archiveId, 2, "WhatsApp Audio/voice.opus"),
                )
                assertEquals(
                    listOf("WhatsApp Images/photo.jpg"),
                    zipEntryNames(File(archiveRoot, "media/1.zip")),
                )
                assertEquals(
                    listOf("WhatsApp Documents/readme.txt"),
                    zipEntryNames(File(archiveRoot, "media/2.zip")),
                )

                installer.importVolume(volumeDocument(firstVolume))

                assertEquals(
                    listOf("WhatsApp Images/photo.jpg"),
                    zipEntryNames(File(archiveRoot, "media/1.zip")),
                )
                assertEquals(
                    listOf("WhatsApp Documents/readme.txt"),
                    zipEntryNames(File(archiveRoot, "media/2.zip")),
                )
                assertArrayEquals(
                    byteArrayOf(4, 5, 6),
                    File(archiveRoot, "files/WhatsApp Audio/voice.opus").readBytes(),
                )
            } finally {
                workDirectory.deleteRecursively()
            }
        }

    @Test
    fun streamsPcMediaVolumeWithoutSavingTheSourceArchiveLocally() =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "archive_pc_media_import_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())
            val filesDirectory = File(workDirectory, "app-files")
            assertTrue(filesDirectory.mkdirs())
            val context =
                object : ContextWrapper(baseContext) {
                    override fun getApplicationContext(): Context = this

                    override fun getFilesDir(): File = filesDirectory
                }
            val archiveId = UUID.randomUUID()
            val volumeFile =
                createMediaVolume(
                    workDirectory = workDirectory,
                    archiveId = archiveId,
                    index = 1,
                    entries = mapOf("WhatsApp Images/photo.jpg" to byteArrayOf(1, 2, 3)),
                )
            val volumeBytes = volumeFile.readBytes()
            val header = volumeFile.inputStream().use(ArchiveHeader::readFrom)
            val remoteVolume = remoteVolumeInfo(archiveId, 1, volumeBytes, sha256(volumeBytes))
            val server = PcMediaRangeServer(volumeBytes, remoteVolume.sha256)
            val installer = ArchiveMediaInstaller(context, PlainArchiveStreamFactory, PcArchiveTransferClient())

            try {
                installer.importVolume(
                    ArchiveVolumeDocument(
                        source =
                            ArchiveVolumeSource.Pc(
                                port = server.port,
                                pairingCode = PAIRING_CODE,
                                volume = remoteVolume,
                            ),
                        displayName = remoteVolume.fileName,
                        header = header,
                        sizeBytes = remoteVolume.sizeBytes,
                    ),
                )
                server.awaitRequest()

                val archiveRoot = File(filesDirectory, "lite_media/lite_archive_$archiveId")
                assertEquals(
                    listOf("WhatsApp Images/photo.jpg"),
                    zipEntryNames(File(archiveRoot, "media/1.zip")),
                )
                assertFalse(filesDirectory.walkTopDown().any { it.name.endsWith(".chatstat") })
            } finally {
                server.close()
                workDirectory.deleteRecursively()
            }
        }

    @Test
    fun doesNotInstallPcMediaWhenDownloadedHashDoesNotMatch() =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "archive_pc_media_hash_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())
            val filesDirectory = File(workDirectory, "app-files")
            assertTrue(filesDirectory.mkdirs())
            val context =
                object : ContextWrapper(baseContext) {
                    override fun getApplicationContext(): Context = this

                    override fun getFilesDir(): File = filesDirectory
                }
            val archiveId = UUID.randomUUID()
            val volumeFile =
                createMediaVolume(
                    workDirectory = workDirectory,
                    archiveId = archiveId,
                    index = 1,
                    entries = mapOf("WhatsApp Images/photo.jpg" to byteArrayOf(4, 5, 6)),
                )
            val expectedBytes = volumeFile.readBytes()
            val downloadedBytes = expectedBytes + byteArrayOf(7)
            val header = volumeFile.inputStream().use(ArchiveHeader::readFrom)
            val remoteVolume =
                remoteVolumeInfo(archiveId, 1, downloadedBytes, sha256(expectedBytes))
            val server = PcMediaRangeServer(downloadedBytes, remoteVolume.sha256)
            val installer = ArchiveMediaInstaller(context, PlainArchiveStreamFactory, PcArchiveTransferClient())

            try {
                try {
                    installer.importVolume(
                        ArchiveVolumeDocument(
                            source =
                                ArchiveVolumeSource.Pc(
                                    port = server.port,
                                    pairingCode = PAIRING_CODE,
                                    volume = remoteVolume,
                                ),
                            displayName = remoteVolume.fileName,
                            header = header,
                            sizeBytes = remoteVolume.sizeBytes,
                        ),
                    )
                    throw AssertionError("Expected PC volume SHA-256 verification failure")
                } catch (_: PcArchiveChecksumException) {
                }
                server.awaitRequest()

                val archiveRoot = File(filesDirectory, "lite_media/lite_archive_$archiveId")
                assertFalse(File(archiveRoot, "media/1.zip").exists())
                assertFalse(File(archiveRoot, "files/WhatsApp Images/photo.jpg").exists())
            } finally {
                server.close()
                workDirectory.deleteRecursively()
            }
        }

    @Test
    fun streamedPcMediaPeakIsOneInstalledVolume() =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "archive_pc_media_peak_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())
            val filesDirectory = File(workDirectory, "app-files")
            assertTrue(filesDirectory.mkdirs())
            val context =
                object : ContextWrapper(baseContext) {
                    override fun getApplicationContext(): Context = this

                    override fun getFilesDir(): File = filesDirectory
                }
            val archiveId = UUID.randomUUID()
            val mediaBytes = ByteArray(32 * 1024 * 1024).also { Random(1).nextBytes(it) }
            val volumeFile =
                createMediaVolume(
                    workDirectory = workDirectory,
                    archiveId = archiveId,
                    index = 1,
                    entries = mapOf("WhatsApp Images/photo.jpg" to mediaBytes),
                )
            val volumeBytes = volumeFile.readBytes()
            val header = volumeFile.inputStream().use(ArchiveHeader::readFrom)
            val remoteVolume = remoteVolumeInfo(archiveId, 1, volumeBytes, sha256(volumeBytes))
            val server = PcMediaRangeServer(volumeBytes, remoteVolume.sha256)
            val installer = ArchiveMediaInstaller(context, PlainArchiveStreamFactory, PcArchiveTransferClient())
            val peakFileBytes = AtomicLong(0L)
            val sampler =
                launch(Dispatchers.IO) {
                    while (isActive) {
                        peakFileBytes.updateAndGet { maxOf(it, totalFileBytes(filesDirectory)) }
                        delay(20L)
                    }
                }

            try {
                installer.importVolume(
                    ArchiveVolumeDocument(
                        source =
                            ArchiveVolumeSource.Pc(
                                port = server.port,
                                pairingCode = PAIRING_CODE,
                                volume = remoteVolume,
                            ),
                        displayName = remoteVolume.fileName,
                        header = header,
                        sizeBytes = remoteVolume.sizeBytes,
                    ),
                )
                sampler.cancelAndJoin()
                server.awaitRequest()

                val installedZip = File(filesDirectory, "lite_media/lite_archive_$archiveId/media/1.zip")
                val finalFileBytes = totalFileBytes(filesDirectory)
                val measuredPeak = maxOf(peakFileBytes.get(), finalFileBytes)
                assertTrue(installedZip.isFile)
                assertTrue(measuredPeak >= installedZip.length())
                assertTrue(measuredPeak <= installedZip.length() + MAX_STREAMING_OVERHEAD_BYTES)
                assertFalse(filesDirectory.walkTopDown().any { it.name.endsWith(".chatstat") })
            } finally {
                sampler.cancelAndJoin()
                server.close()
                workDirectory.deleteRecursively()
            }
        }

    @Test
    fun rejectsPathTraversalBeforeInstallingMedia() =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "archive_media_invalid_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())
            val filesDirectory = File(workDirectory, "app-files")
            assertTrue(filesDirectory.mkdirs())
            val context =
                object : ContextWrapper(baseContext) {
                    override fun getApplicationContext(): Context = this

                    override fun getFilesDir(): File = filesDirectory
                }
            val archiveId = UUID.randomUUID()
            val invalidVolume =
                createMediaVolume(
                    workDirectory = workDirectory,
                    archiveId = archiveId,
                    index = 1,
                    entries = mapOf("../outside.mp4" to byteArrayOf(1, 2, 3)),
                )
            val installer = ArchiveMediaInstaller(context, PlainArchiveStreamFactory, PcArchiveTransferClient())

            try {
                try {
                    installer.importVolume(volumeDocument(invalidVolume))
                    throw AssertionError("Expected invalid media path rejection")
                } catch (_: InvalidArchiveFile) {
                } catch (_: ZipException) {
                }

                assertFalse(File(filesDirectory, "outside.mp4").exists())
                val archiveRoot = File(filesDirectory, "lite_media/lite_archive_$archiveId")
                assertFalse(archiveRoot.walkTopDown().any { it.name.startsWith(".chatstat-import-") })
            } finally {
                workDirectory.deleteRecursively()
            }
        }

    @Test
    fun cancellationRemovesStagedMediaFiles() =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "archive_media_cancel_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())
            val filesDirectory = File(workDirectory, "app-files")
            assertTrue(filesDirectory.mkdirs())
            val context =
                object : ContextWrapper(baseContext) {
                    override fun getApplicationContext(): Context = this

                    override fun getFilesDir(): File = filesDirectory
                }
            val archiveId = UUID.randomUUID()
            val contents = ByteArray(2 * 1024 * 1024).also { Random(0).nextBytes(it) }
            val volume =
                createMediaVolume(
                    workDirectory = workDirectory,
                    archiveId = archiveId,
                    index = 1,
                    entries = mapOf("WhatsApp Video/clip.mp4" to contents),
                )
            val installer = ArchiveMediaInstaller(context, PlainArchiveStreamFactory, PcArchiveTransferClient())
            val job =
                launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                    val importJob = currentCoroutineContext()[Job]
                    checkNotNull(importJob)
                    installer.importVolume(volumeDocument(volume)) { progress ->
                        if (progress != null && progress >= 0.5f) importJob.cancel()
                    }
                }

            try {
                job.start()
                job.join()

                assertTrue(job.isCancelled)
                val archiveRoot = File(filesDirectory, "lite_media/lite_archive_$archiveId")
                assertFalse(archiveRoot.walkTopDown().any { it.name.startsWith(".chatstat-import-") })
                assertFalse(File(archiveRoot, "files/WhatsApp Video/clip.mp4").exists())
                assertFalse(File(archiveRoot, "media/1.zip").exists())
            } finally {
                job.cancel()
                workDirectory.deleteRecursively()
            }
        }

    private fun createMediaVolume(
        workDirectory: File,
        archiveId: UUID,
        index: Int,
        entries: Map<String, ByteArray>,
    ): File {
        val file = File(workDirectory, "media-$index.chatstat")
        val header =
            ArchiveHeader(
                role = ArchiveVolumeRole.MEDIA,
                volumeIndex = index,
                archiveId = archiveId,
            )
        FileOutputStream(file).use { output ->
            header.writeTo(output)
            ZipOutputStream(output).use { zip ->
                entries.forEach { (entryName, contents) ->
                    zip.putNextEntry(ZipEntry(entryName))
                    zip.write(contents)
                    zip.closeEntry()
                }
            }
        }
        return file
    }

    private fun volumeDocument(file: File): ArchiveVolumeDocument {
        val header = FileInputStream(file).use(ArchiveHeader::readFrom)
        return ArchiveVolumeDocument(
            source = ArchiveVolumeSource.Saf(Uri.fromFile(file)),
            displayName = file.name,
            header = header,
            sizeBytes = file.length(),
        )
    }

    private fun remoteVolumeInfo(
        archiveId: UUID,
        volumeIndex: Int,
        bytes: ByteArray,
        sha256: String,
    ): PcArchiveVolumeInfo =
        PcArchiveVolumeInfo(
            archiveId = archiveId.toString(),
            role = ArchiveVolumeRole.MEDIA,
            volumeIndex = volumeIndex,
            fileName = "chatstat-$archiveId-media-${volumeIndex.toString().padStart(3, '0')}.chatstat",
            sizeBytes = bytes.size.toLong(),
            sha256 = sha256,
        )

    private fun sha256(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun totalFileBytes(directory: File): Long = directory.walkTopDown().filter(File::isFile).sumOf(File::length)

    private fun zipEntryNames(file: File): List<String> =
        ZipInputStream(FileInputStream(file)).use { zip ->
            buildList {
                while (true) {
                    val entry = zip.nextEntry ?: break
                    add(entry.name)
                    zip.closeEntry()
                }
            }
        }

    @Test
    fun filtersPhysicalAndZipEntriesAndSkipsEmptyZip() =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "archive_media_filter_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())
            val filesDirectory = File(workDirectory, "app-files")
            assertTrue(filesDirectory.mkdirs())
            val context =
                object : ContextWrapper(baseContext) {
                    override fun getApplicationContext(): Context = this

                    override fun getFilesDir(): File = filesDirectory
                }
            val archiveId = UUID.randomUUID()
            val volume =
                createMediaVolume(
                    workDirectory = workDirectory,
                    archiveId = archiveId,
                    index = 1,
                    entries =
                        mapOf(
                            "WhatsApp Images/kept.jpg" to byteArrayOf(1, 2, 3),
                            "WhatsApp Images/skipped.jpg" to byteArrayOf(4, 5, 6),
                            "WhatsApp Audio/kept.opus" to byteArrayOf(7, 8, 9),
                            "WhatsApp Video/skipped.mp4" to byteArrayOf(10, 11, 12),
                        ),
                )
            val installer = ArchiveMediaInstaller(context, PlainArchiveStreamFactory, PcArchiveTransferClient())

            try {
                val installed =
                    installer.importVolumeTracked(
                        volume = volumeDocument(volume),
                        allowedEntryNames = setOf("WhatsApp Images/kept.jpg", "WhatsApp Audio/kept.opus"),
                    )
                val archiveRoot = File(filesDirectory, "lite_media/lite_archive_$archiveId")
                assertTrue(File(archiveRoot, "files/WhatsApp Audio/kept.opus").isFile)
                assertFalse(File(archiveRoot, "files/WhatsApp Video/skipped.mp4").exists())
                assertEquals(listOf("WhatsApp Images/kept.jpg"), zipEntryNames(File(archiveRoot, "media/1.zip")))
                assertEquals(2, installed.size)

                // Filtered re-import merges new ZIP entries into existing media/1.zip and backs up original.
                val mergeResult =
                    installer.importVolumeWithBackup(
                        volume = volumeDocument(volume),
                        allowedEntryNames = setOf("WhatsApp Images/skipped.jpg"),
                    )
                assertEquals(
                    listOf("WhatsApp Images/kept.jpg", "WhatsApp Images/skipped.jpg"),
                    zipEntryNames(File(archiveRoot, "media/1.zip")).sorted(),
                )
                assertEquals(1, mergeResult.replacedFiles.size)
                assertEquals(
                    listOf("WhatsApp Images/kept.jpg"),
                    zipEntryNames(mergeResult.replacedFiles.single().backup),
                )
                mergeResult.replacedFiles.forEach { it.backupRoot.deleteRecursively() }
            } finally {
                workDirectory.deleteRecursively()
            }
        }

    @Test
    fun omitsZipWhenFilterAllowsOnlyPhysicalEntries() =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "archive_media_phys_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())
            val filesDirectory = File(workDirectory, "app-files")
            assertTrue(filesDirectory.mkdirs())
            val context =
                object : ContextWrapper(baseContext) {
                    override fun getApplicationContext(): Context = this

                    override fun getFilesDir(): File = filesDirectory
                }
            val archiveId = UUID.randomUUID()
            val volume =
                createMediaVolume(
                    workDirectory = workDirectory,
                    archiveId = archiveId,
                    index = 1,
                    entries =
                        mapOf(
                            "WhatsApp Images/skipped.jpg" to byteArrayOf(1, 2, 3),
                            "WhatsApp Audio/kept.opus" to byteArrayOf(4, 5, 6),
                        ),
                )
            val installer = ArchiveMediaInstaller(context, PlainArchiveStreamFactory, PcArchiveTransferClient())

            try {
                val installed =
                    installer.importVolumeTracked(
                        volume = volumeDocument(volume),
                        allowedEntryNames = setOf("WhatsApp Audio/kept.opus"),
                    )
                val archiveRoot = File(filesDirectory, "lite_media/lite_archive_$archiveId")
                assertFalse(File(archiveRoot, "media/1.zip").exists())
                assertEquals(listOf(File(archiveRoot, "files/WhatsApp Audio/kept.opus").canonicalFile), installed)
            } finally {
                workDirectory.deleteRecursively()
            }
        }

    private companion object {
        const val MAX_STREAMING_OVERHEAD_BYTES = 512L * 1024L
        const val PAIRING_CODE = "12345678"
    }

    private class PcMediaRangeServer(
        private val volumeBytes: ByteArray,
        private val sha256: String,
    ) : AutoCloseable {
        private val server = ServerSocket(0, 0, InetAddress.getByName(LOOPBACK_ADDRESS))
        private val failure = AtomicReference<Throwable?>()
        private val worker =
            thread(start = true, isDaemon = true) {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = SOCKET_TIMEOUT_MILLIS
                        val reader = socket.getInputStream().bufferedReader(StandardCharsets.US_ASCII)
                        val requestLine = reader.readLine()
                        check(requestLine?.startsWith("GET ") == true)
                        var rangeHeader: String? = null
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Range:", ignoreCase = true)) {
                                rangeHeader = line.substringAfter(':').trim()
                            }
                        }
                        val start = requireNotNull(rangeHeader).removePrefix("bytes=").removeSuffix("-").toInt()
                        val response =
                            (
                                "HTTP/1.1 206 Partial Content\r\n" +
                                    "Accept-Ranges: bytes\r\n" +
                                    "Content-Range: bytes $start-${volumeBytes.lastIndex}/${volumeBytes.size}\r\n" +
                                    "Content-Length: ${volumeBytes.size - start}\r\n" +
                                    "X-ChatStat-Sha256: $sha256\r\n" +
                                    "X-ChatStat-Receiver-Protocol: ${PcArchiveTransferClient.PROTOCOL_VERSION}\r\n" +
                                    "Connection: close\r\n\r\n"
                            ).toByteArray(StandardCharsets.US_ASCII)
                        val output = socket.getOutputStream()
                        output.write(response)
                        output.write(volumeBytes, start, volumeBytes.size - start)
                        output.flush()
                    }
                } catch (e: Throwable) {
                    failure.set(e)
                }
            }

        val port: Int
            get() = server.localPort

        fun awaitRequest() {
            worker.join(SOCKET_TIMEOUT_MILLIS.toLong())
            check(!worker.isAlive) { "PC range server did not finish" }
            failure.get()?.let { throw AssertionError("PC range server failed", it) }
        }

        override fun close() {
            server.close()
            worker.join(SOCKET_TIMEOUT_MILLIS.toLong())
            failure.get()?.let { throw AssertionError("PC range server failed", it) }
        }

        private companion object {
            const val LOOPBACK_ADDRESS = "127.0.0.1"
            const val SOCKET_TIMEOUT_MILLIS = 5_000
        }
    }
}
