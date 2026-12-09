package it.luigiscialpi.chatstat.data.archive

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

data class MediaVolumePackResult(
    val packedEntries: List<String>,
    val skippedEntries: List<String>,
)

@Singleton
class MediaPacker
    @Inject
    constructor(
        private val sourceOpener: ArchiveMediaSourceOpener,
        private val streamFactory: ArchiveStreamFactory,
    ) {
        fun isFastReadAvailable(): Boolean = sourceOpener.isFastReadAvailable()

        suspend fun writeVolume(
            output: OutputStream,
            header: ArchiveHeader,
            source: ArchiveSource,
            entries: List<ArchiveMediaPlanEntry>,
            passphrase: CharArray? = null,
        ): MediaVolumePackResult {
            require(header.role == ArchiveVolumeRole.MEDIA) { "Media packer requires a media header" }
            require(entries.all { it.volumeIndex == header.volumeIndex }) { "Media entries do not match volume index" }

            header.writeTo(output)
            val packed = mutableListOf<String>()
            val skipped = mutableListOf<String>()
            ZipOutputStream(streamFactory.wrapOutput(output, header, passphrase), Charsets.UTF_8).use { zip ->
                zip.setLevel(Deflater.NO_COMPRESSION)
                entries.forEach { entry ->
                    currentCoroutineContext().ensureActive()
                    val input =
                        try {
                            sourceOpener.open(source, entry)
                        } catch (e: FileNotFoundException) {
                            skipped += entry.entryName
                            return@forEach
                        } catch (e: ArchiveMediaSourceUnavailableException) {
                            skipped += entry.entryName
                            return@forEach
                        }

                    input.use { mediaInput ->
                        zip.putNextEntry(
                            ZipEntry(entry.entryName).apply {
                                time = entry.modifiedAtMs
                            },
                        )
                        val copiedBytes = copyMedia(mediaInput, zip)
                        zip.closeEntry()
                        if (copiedBytes != entry.sizeBytes) {
                            throw IOException("Media source size changed while packing")
                        }
                    }
                    packed += entry.entryName
                }
            }
            return MediaVolumePackResult(packed, skipped)
        }

        private suspend fun copyMedia(
            input: java.io.InputStream,
            output: OutputStream,
        ): Long {
            val buffer = ByteArray(BUFFER_SIZE)
            var totalBytes = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
                totalBytes += count
            }
            return totalBytes
        }

        private companion object {
            const val BUFFER_SIZE = 256 * 1024
        }
    }
