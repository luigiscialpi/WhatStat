package it.luigiscialpi.chatstat.data.archive

import android.content.Context
import com.topjohnwu.superuser.Shell
import dagger.hilt.android.qualifiers.ApplicationContext
import it.luigiscialpi.chatstat.data.root.RootMediaNioProvider
import it.luigiscialpi.chatstat.data.root.RootMediaPath
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton

class ArchiveMediaSourceUnavailableException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

@Singleton
class ArchiveMediaSourceOpener
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val rootMediaNioProvider: RootMediaNioProvider,
    ) {
        fun isFastReadAvailable(): Boolean = rootMediaNioProvider.isAvailable()

        fun open(
            source: ArchiveSource,
            entry: ArchiveMediaPlanEntry,
        ): InputStream =
            when (source) {
                ArchiveSource.ROOT -> openRootFile(entry)
                ArchiveSource.LITE ->
                    if (entry.sourcePath.startsWith(ZIP_SCHEME)) {
                        openLiteZipEntry(entry)
                    } else {
                        openLiteFile(entry)
                    }
            }

        private fun openRootFile(entry: ArchiveMediaPlanEntry): InputStream {
            val directPath = RootMediaPath.toDirectPath(entry.sourcePath)
            rootMediaNioProvider.open(directPath)?.let { return it }
            if (directPath != entry.sourcePath) {
                rootMediaNioProvider.open(entry.sourcePath)?.let { return it }
            }

            val temporaryFile = File(context.cacheDir, "$ROOT_TEMP_PREFIX${UUID.randomUUID()}$TEMP_EXTENSION")
            if (!copyRootFile(directPath, temporaryFile, entry) &&
                (directPath == entry.sourcePath || !copyRootFile(entry.sourcePath, temporaryFile, entry))
            ) {
                temporaryFile.delete()
                throw ArchiveMediaSourceUnavailableException("Unable to read a Root media file")
            }
            if (!temporaryFile.isFile || temporaryFile.length() != entry.sizeBytes) {
                temporaryFile.delete()
                throw ArchiveMediaSourceUnavailableException("Root media file changed after planning")
            }
            return deletingInputStream(temporaryFile)
        }

        private fun copyRootFile(
            sourcePath: String,
            destination: File,
            entry: ArchiveMediaPlanEntry,
        ): Boolean {
            val command =
                "stat -c '%s %Y' ${RootMediaPath.shellQuote(sourcePath)} && " +
                    "cp ${RootMediaPath.shellQuote(sourcePath)} ${RootMediaPath.shellQuote(destination.absolutePath)}"
            val result = Shell.cmd(command).exec()
            if (!result.isSuccess || destination.length() != entry.sourceSizeBytes) return false
            val metadata = result.out.singleOrNull()?.trim()?.split(WHITESPACE, limit = 2) ?: return false
            val sourceSize = metadata.firstOrNull()?.toLongOrNull() ?: return false
            val modifiedSeconds = metadata.getOrNull(1)?.toLongOrNull() ?: return false
            if (sourceSize != entry.sourceSizeBytes ||
                modifiedSeconds * MILLIS_PER_SECOND != entry.sourceModifiedAtMs
            ) {
                destination.delete()
                throw ArchiveMediaSourceUnavailableException("Root media file changed after planning")
            }
            return true
        }

        private fun openLiteFile(entry: ArchiveMediaPlanEntry): InputStream {
            val mediaRoot = File(context.filesDir, LITE_MEDIA_DIRECTORY).canonicalFile
            val sourceFile = File(entry.sourcePath).canonicalFile
            if (!sourceFile.isWithin(mediaRoot)) {
                throw ArchiveMediaSourceUnavailableException("Lite media file is outside archive storage")
            }
            if (!sourceFile.isFile ||
                sourceFile.length() != entry.sourceSizeBytes ||
                sourceFile.lastModified() != entry.sourceModifiedAtMs ||
                sourceFile.length() != entry.sizeBytes
            ) {
                throw ArchiveMediaSourceUnavailableException("Lite media file changed after planning")
            }
            return sourceFile.inputStream()
        }

        private fun openLiteZipEntry(entry: ArchiveMediaPlanEntry): InputStream {
            val uri =
                decodeLiteZipMediaUri(entry.sourcePath)
                    ?: throw ArchiveMediaSourceUnavailableException("Lite ZIP media path is invalid")
            val mediaRoot = File(context.filesDir, LITE_MEDIA_DIRECTORY).canonicalFile
            val zipFilePath =
                resolveLiteZipFile(mediaRoot, uri.archivePath)
                    ?: throw ArchiveMediaSourceUnavailableException("Lite ZIP media path is outside archive storage")
            if (!zipFilePath.isFile ||
                zipFilePath.length() != entry.sourceSizeBytes ||
                zipFilePath.lastModified() != entry.sourceModifiedAtMs
            ) {
                throw ArchiveMediaSourceUnavailableException("Lite media archive changed after planning")
            }

            val zipFile =
                try {
                    ZipFile(zipFilePath)
                } catch (e: IOException) {
                    throw ArchiveMediaSourceUnavailableException("Unable to open Lite media archive", e)
                }
            val zipEntry =
                zipFile.getEntry(uri.entryName)
                    ?: run {
                        zipFile.close()
                        throw ArchiveMediaSourceUnavailableException("Lite media entry is missing")
                    }
            if (zipEntry.isDirectory || zipEntry.size != entry.sizeBytes) {
                zipFile.close()
                throw ArchiveMediaSourceUnavailableException("Lite media entry changed after planning")
            }

            val source =
                try {
                    zipFile.getInputStream(zipEntry)
                } catch (e: IOException) {
                    zipFile.close()
                    throw ArchiveMediaSourceUnavailableException("Unable to read Lite media entry", e)
                }
            return object : FilterInputStream(source) {
                override fun close() {
                    var failure: IOException? = null
                    try {
                        super.close()
                    } catch (e: IOException) {
                        failure = e
                    }
                    try {
                        zipFile.close()
                    } catch (e: IOException) {
                        failure?.addSuppressed(e) ?: run { failure = e }
                    }
                    failure?.let { throw it }
                }
            }
        }

        private fun deletingInputStream(file: File): InputStream =
            object : FilterInputStream(file.inputStream()) {
                override fun close() {
                    var failure: IOException? = null
                    try {
                        super.close()
                    } catch (e: IOException) {
                        failure = e
                    }
                    if (file.exists() && !file.delete()) {
                        val cleanupError = IOException("Unable to remove temporary Root media file")
                        failure?.addSuppressed(cleanupError) ?: run { failure = cleanupError }
                    }
                    failure?.let { throw it }
                }
            }

        private fun File.isWithin(root: File): Boolean = canonicalPath.startsWith(root.canonicalPath + File.separator)

        private companion object {
            const val ROOT_TEMP_PREFIX = "archive-media-"
            const val TEMP_EXTENSION = ".tmp"
            const val LITE_MEDIA_DIRECTORY = "lite_media"
            const val ZIP_SCHEME = "zip://"
            const val MILLIS_PER_SECOND = 1000L
            val WHITESPACE = Regex("\\s+")
        }
    }
