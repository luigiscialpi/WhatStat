package it.luigiscialpi.chatstat.data.archive

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ArchiveMediaInstaller
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val streamFactory: ArchiveStreamFactory,
        private val pcArchiveTransferClient: PcArchiveTransferClient,
    ) {
        private val storageGuard = ArchiveStorageGuard(context.filesDir)

        suspend fun importVolume(
            volume: ArchiveVolumeDocument,
            passphrase: CharArray? = null,
            onProgress: (Float?) -> Unit = {},
        ) {
            importVolumeTracked(volume, passphrase, onProgress)
        }

        internal suspend fun importVolumeTracked(
            volume: ArchiveVolumeDocument,
            passphrase: CharArray? = null,
            onProgress: (Float?) -> Unit = {},
        ): List<File> {
            val coroutineContext = currentCoroutineContext()
            coroutineContext.ensureActive()
            val header = volume.header
            if (header.role != ArchiveVolumeRole.MEDIA) {
                throw InvalidArchiveFile("Media volume has an invalid role")
            }

            ArchiveStorageGuard(context.filesDir).requireSpace(volume.sizeBytes ?: 0L)

            val mediaRoot = File(context.filesDir, "lite_media")
            val archiveRoot = File(mediaRoot, "lite_archive_${header.archiveId}")
            ensureDirectory(mediaRoot)
            ensureDirectory(archiveRoot)
            requireWithin(mediaRoot, archiveRoot)

            val stagingRoot = File(archiveRoot, ".chatstat-import-${UUID.randomUUID()}")
            val stagingFiles = File(stagingRoot, "files")
            val stagingMedia = File(stagingRoot, "media")
            ensureDirectory(stagingFiles)
            ensureDirectory(stagingMedia)

            try {
                val stagedZip = File(stagingMedia, "${header.volumeIndex}.zip")
                val seenEntries = mutableSetOf<String>()
                var entryCount = 0

                volume.source.openInput(context, pcArchiveTransferClient)?.use { source ->
                    val progressSource = ArchiveProgressInputStream(source.stream, volume.sizeBytes, onProgress)
                    val actualHeader = ArchiveHeader.readFrom(progressSource)
                    requireMatchingHeader(volume, actualHeader)
                    val payload =
                        streamFactory.wrapInput(
                            NonClosingInputStream(progressSource),
                            actualHeader,
                            passphrase,
                        )

                    try {
                        ZipInputStream(NonClosingInputStream(payload), Charsets.UTF_8).use { archiveZip ->
                            ZipOutputStream(FileOutputStream(stagedZip), Charsets.UTF_8).use { mediaZip ->
                                mediaZip.setLevel(0)
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val entry = archiveZip.nextEntry ?: break
                                    val entryName = normalizedEntryName(entry)
                                    validateEntryPath(header, entryName)
                                    entryCount++
                                    if (entryCount > VolumePlanner.DEFAULT_MAX_ENTRIES) {
                                        throw InvalidArchiveFile("Media volume contains too many entries")
                                    }
                                    if (!seenEntries.add(entryName)) {
                                        throw InvalidArchiveFile("Media volume contains a duplicate entry")
                                    }
                                    if (entry.isDirectory) {
                                        archiveZip.closeEntry()
                                        continue
                                    }

                                    val bytesWritten =
                                        if (ArchivePaths.isPhysicalMedia(entryName)) {
                                            val target = resolveInside(stagingFiles, entryName)
                                            ensureDirectory(requireNotNull(target.parentFile))
                                            val copied =
                                                target.outputStream().use { output ->
                                                    copyEntry(archiveZip, output)
                                                }
                                            if (entry.time >= 0L) {
                                                if (!target.setLastModified(entry.time)) {
                                                    throw IOException("Unable to preserve imported media timestamp")
                                                }
                                            }
                                            copied
                                        } else {
                                            mediaZip.putNextEntry(
                                                ZipEntry(entryName).apply {
                                                    if (entry.time >= 0L) time = entry.time
                                                },
                                            )
                                            val copied = copyEntry(archiveZip, mediaZip)
                                            mediaZip.closeEntry()
                                            copied
                                        }

                                    archiveZip.closeEntry()
                                    if (entry.size >= 0L && bytesWritten != entry.size) {
                                        throw InvalidArchiveFile("Media entry size does not match its ZIP metadata")
                                    }
                                }
                            }
                        }
                        drainArchivePayload(payload)
                    } finally {
                        payload.close()
                    }
                } ?: throw IOException("Unable to open selected archive volume")

                onProgress(null)
                return installStagedFiles(
                    stagingFiles = stagingFiles,
                    archiveRoot = archiveRoot,
                    volumeIndex = header.volumeIndex,
                    stagedZip = stagedZip,
                )
            } finally {
                stagingRoot.deleteRecursively()
            }
        }

        private suspend fun installStagedFiles(
            stagingFiles: File,
            archiveRoot: File,
            volumeIndex: Int,
            stagedZip: File,
        ): List<File> {
            val coroutineContext = currentCoroutineContext()
            coroutineContext.ensureActive()
            val installed = mutableListOf<File>()
            stagingFiles.walkTopDown().filter(File::isFile).forEach { stagedFile ->
                val relativePath = stagedFile.relativeTo(stagingFiles).invariantSeparatorsPath
                val target = resolveInside(File(archiveRoot, "files"), relativePath)
                ensureDirectory(requireNotNull(target.parentFile))
                val isNew = !target.exists()
                moveFile(stagedFile, target)
                if (isNew) installed += target
            }

            val mediaDirectory = File(archiveRoot, "media")
            ensureDirectory(mediaDirectory)
            val targetZip = File(mediaDirectory, "$volumeIndex.zip")
            val isNewZip = !targetZip.exists()
            moveFile(stagedZip, targetZip)
            if (isNewZip) installed += targetZip
            return installed
        }

        private fun normalizedEntryName(entry: ZipEntry): String {
            val name = if (entry.isDirectory && entry.name.endsWith('/')) entry.name.dropLast(1) else entry.name
            if (name.isEmpty()) {
                throw InvalidArchiveFile("Media volume contains an empty entry name")
            }
            return name
        }

        private fun validateEntryPath(
            header: ArchiveHeader,
            entryName: String,
        ) {
            try {
                ArchivePaths.localPathFor(header.archiveId, header.volumeIndex, entryName)
            } catch (e: IllegalArgumentException) {
                throw InvalidArchiveFile("Media volume contains an invalid entry path", e)
            }
        }

        private fun resolveInside(
            root: File,
            relativePath: String,
        ): File {
            val target = File(root, relativePath).canonicalFile
            val canonicalRoot = root.canonicalFile
            if (target == canonicalRoot || !target.path.startsWith(canonicalRoot.path + File.separator)) {
                throw InvalidArchiveFile("Media entry escapes its archive directory")
            }
            return target
        }

        private fun requireWithin(
            parent: File,
            child: File,
        ) {
            val canonicalParent = parent.canonicalFile
            val canonicalChild = child.canonicalFile
            if (canonicalChild == canonicalParent || !canonicalChild.path.startsWith(canonicalParent.path + File.separator)) {
                throw IOException("Archive media directory is outside Lite storage")
            }
        }

        private fun ensureDirectory(directory: File) {
            if (!directory.exists() && !directory.mkdirs()) {
                throw IOException("Unable to create archive media directory")
            }
            if (!directory.isDirectory) {
                throw IOException("Archive media path is not a directory")
            }
        }

        private fun moveFile(
            source: File,
            target: File,
        ) {
            try {
                Os.rename(source.absolutePath, target.absolutePath)
            } catch (e: ErrnoException) {
                throw IOException("Unable to install imported media file", e)
            }
        }

        private fun requireMatchingHeader(
            volume: ArchiveVolumeDocument,
            actual: ArchiveHeader,
        ) {
            val expected = volume.header
            if (actual.role != expected.role ||
                actual.volumeIndex != expected.volumeIndex ||
                actual.archiveId != expected.archiveId ||
                actual.formatVersion != expected.formatVersion ||
                actual.encrypted != expected.encrypted
            ) {
                throw InvalidArchiveFile("Archive header changed after selection")
            }
        }

        private suspend fun copyEntry(
            input: InputStream,
            output: OutputStream,
        ): Long {
            val coroutineContext = currentCoroutineContext()
            val buffer = ByteArray(BUFFER_SIZE)
            var totalBytes = 0L
            while (true) {
                coroutineContext.ensureActive()
                val bytesRead = input.read(buffer)
                if (bytesRead < 0) break
                storageGuard.requireChunkSpace(bytesRead)
                output.write(buffer, 0, bytesRead)
                totalBytes += bytesRead
            }
            return totalBytes
        }

        private companion object {
            const val BUFFER_SIZE = 256 * 1024
        }
    }
