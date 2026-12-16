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
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

internal data class ReplacedMediaFile(
    val target: File,
    val backup: File,
    val backupRoot: File,
)

internal data class InstalledMediaResult(
    val createdFiles: List<File>,
    val replacedFiles: List<ReplacedMediaFile>,
)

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
            importVolumeTracked(volume, passphrase, onProgress = onProgress)
        }

        internal suspend fun importVolumeTracked(
            volume: ArchiveVolumeDocument,
            passphrase: CharArray? = null,
            allowedEntryNames: Set<String>? = null,
            expectedBytes: Long? = null,
            onProgress: (Float?) -> Unit = {},
        ): List<File> =
            importVolumeWithBackup(
                volume = volume,
                passphrase = passphrase,
                allowedEntryNames = allowedEntryNames,
                expectedBytes = expectedBytes,
                onProgress = onProgress,
            ).createdFiles

        internal suspend fun importVolumeWithBackup(
            volume: ArchiveVolumeDocument,
            passphrase: CharArray? = null,
            allowedEntryNames: Set<String>? = null,
            expectedBytes: Long? = null,
            onProgress: (Float?) -> Unit = {},
        ): InstalledMediaResult {
            val coroutineContext = currentCoroutineContext()
            coroutineContext.ensureActive()
            val header = volume.header
            if (header.role != ArchiveVolumeRole.MEDIA) {
                throw InvalidArchiveFile("Media volume has an invalid role")
            }

            val requiredSpace =
                if (allowedEntryNames != null && expectedBytes != null) {
                    minOf(volume.sizeBytes ?: expectedBytes, expectedBytes)
                } else {
                    volume.sizeBytes ?: 0L
                }
            ArchiveStorageGuard(context.filesDir).requireSpace(requiredSpace)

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
                val stagedZipFile = File(stagingMedia, "${header.volumeIndex}.zip")
                val writtenZipEntryNames = mutableSetOf<String>()
                var mediaZip: ZipOutputStream? =
                    if (allowedEntryNames == null) {
                        ZipOutputStream(FileOutputStream(stagedZipFile), Charsets.UTF_8).apply { setLevel(0) }
                    } else {
                        null
                    }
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
                        try {
                            ZipInputStream(NonClosingInputStream(payload), Charsets.UTF_8).use { archiveZip ->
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
                                    if (allowedEntryNames != null && entryName !in allowedEntryNames) {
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
                                            val zipOut =
                                                mediaZip
                                                    ?: ZipOutputStream(FileOutputStream(stagedZipFile), Charsets.UTF_8)
                                                        .apply { setLevel(0) }
                                                        .also { mediaZip = it }
                                            zipOut.putNextEntry(
                                                ZipEntry(entryName).apply {
                                                    if (entry.time >= 0L) time = entry.time
                                                },
                                            )
                                            val copied = copyEntry(archiveZip, zipOut)
                                            zipOut.closeEntry()
                                            writtenZipEntryNames += entryName
                                            copied
                                        }

                                    archiveZip.closeEntry()
                                    if (entry.size >= 0L && bytesWritten != entry.size) {
                                        throw InvalidArchiveFile("Media entry size does not match its ZIP metadata")
                                    }
                                }
                            }
                        } finally {
                            mediaZip?.close()
                        }
                        drainArchivePayload(payload)
                    } finally {
                        payload.close()
                    }
                } ?: throw IOException("Unable to open selected archive volume")

                onProgress(null)
                return installStagedFiles(
                    stagingFiles = stagingFiles,
                    stagingMedia = stagingMedia,
                    archiveRoot = archiveRoot,
                    volumeIndex = header.volumeIndex,
                    stagedZip = stagedZipFile.takeIf { mediaZip != null },
                    writtenZipEntryNames = writtenZipEntryNames,
                    mergeExistingZip = allowedEntryNames != null,
                )
            } finally {
                stagingRoot.deleteRecursively()
            }
        }

        private suspend fun installStagedFiles(
            stagingFiles: File,
            stagingMedia: File,
            archiveRoot: File,
            volumeIndex: Int,
            stagedZip: File?,
            writtenZipEntryNames: Set<String>,
            mergeExistingZip: Boolean,
        ): InstalledMediaResult {
            val coroutineContext = currentCoroutineContext()
            coroutineContext.ensureActive()
            val created = mutableListOf<File>()
            val replaced = mutableListOf<ReplacedMediaFile>()
            stagingFiles.walkTopDown().filter(File::isFile).forEach { stagedFile ->
                val relativePath = stagedFile.relativeTo(stagingFiles).invariantSeparatorsPath
                val target = resolveInside(File(archiveRoot, "files"), relativePath)
                ensureDirectory(requireNotNull(target.parentFile))
                val isNew = !target.exists()
                moveFile(stagedFile, target)
                if (isNew) created += target
            }

            if (stagedZip != null) {
                val mediaDirectory = File(archiveRoot, "media")
                ensureDirectory(mediaDirectory)
                val targetZip = File(mediaDirectory, "$volumeIndex.zip")
                if (mergeExistingZip && targetZip.exists()) {
                    val mergedZip = File(stagingMedia, "$volumeIndex.merged.zip")
                    mergeZipFiles(
                        existingZip = targetZip,
                        stagedZip = stagedZip,
                        newEntryNames = writtenZipEntryNames,
                        outputZip = mergedZip,
                    )
                    val backupRoot = File(archiveRoot, ".chatstat-backup-${UUID.randomUUID()}")
                    val backupMediaDir = File(backupRoot, "media")
                    ensureDirectory(backupMediaDir)
                    val backupZip = File(backupMediaDir, "$volumeIndex.zip")
                    moveFile(targetZip, backupZip)
                    replaced += ReplacedMediaFile(target = targetZip, backup = backupZip, backupRoot = backupRoot)
                    moveFile(mergedZip, targetZip)
                } else {
                    val isNewZip = !targetZip.exists()
                    moveFile(stagedZip, targetZip)
                    if (isNewZip) created += targetZip
                }
            }
            return InstalledMediaResult(createdFiles = created, replacedFiles = replaced)
        }

        private suspend fun mergeZipFiles(
            existingZip: File,
            stagedZip: File,
            newEntryNames: Set<String>,
            outputZip: File,
        ) {
            val coroutineContext = currentCoroutineContext()
            ZipOutputStream(FileOutputStream(outputZip), Charsets.UTF_8).use { merged ->
                merged.setLevel(0)
                ZipFile(existingZip).use { existing ->
                    val entries = existing.entries()
                    while (entries.hasMoreElements()) {
                        coroutineContext.ensureActive()
                        val entry = entries.nextElement()
                        if (entry.isDirectory || entry.name in newEntryNames) continue
                        merged.putNextEntry(
                            ZipEntry(entry.name).apply {
                                if (entry.time >= 0L) time = entry.time
                            },
                        )
                        existing.getInputStream(entry).use { input ->
                            copyEntry(input, merged)
                        }
                        merged.closeEntry()
                    }
                }
                ZipFile(stagedZip).use { staged ->
                    val entries = staged.entries()
                    while (entries.hasMoreElements()) {
                        coroutineContext.ensureActive()
                        val entry = entries.nextElement()
                        if (entry.isDirectory) continue
                        merged.putNextEntry(
                            ZipEntry(entry.name).apply {
                                if (entry.time >= 0L) time = entry.time
                            },
                        )
                        staged.getInputStream(entry).use { input ->
                            copyEntry(input, merged)
                        }
                        merged.closeEntry()
                    }
                }
            }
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
