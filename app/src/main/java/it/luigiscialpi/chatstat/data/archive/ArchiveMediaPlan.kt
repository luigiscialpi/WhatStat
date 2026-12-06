package it.luigiscialpi.chatstat.data.archive

import it.luigiscialpi.chatstat.data.db.model.MediaStat
import it.luigiscialpi.chatstat.data.db.model.MediaTable
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class ArchiveMediaType {
    IMAGE,
    VIDEO,
    AUDIO,
    OTHER,
}

@Serializable
data class ArchiveMediaReference(
    val messageRowId: Long,
    val mediaRowId: Long,
    val chatRowId: Long,
    val mediaTable: MediaTable,
)

@Serializable
data class ArchiveMediaPlanEntry(
    val entryName: String,
    val sourcePath: String,
    val sizeBytes: Long,
    val sourceSizeBytes: Long,
    val sourceModifiedAtMs: Long,
    val modifiedAtMs: Long,
    val volumeIndex: Int,
    val references: List<ArchiveMediaReference>,
)

@Serializable
data class ArchiveMediaPlan(
    val entries: List<ArchiveMediaPlanEntry>,
    val missingMediaCount: Int,
) {
    val totalBytes: Long
        get() = entries.sumOf { it.sizeBytes }

    val volumeCount: Int
        get() = entries.maxOfOrNull { it.volumeIndex } ?: 0
}

data class ArchiveMediaCandidate(
    val media: MediaStat,
    val entryName: String,
    val sourceSizeBytes: Long,
    val sourceModifiedAtMs: Long,
    val sizeBytes: Long,
)

object ArchiveMediaPlanBuilder {
    fun build(
        candidates: List<ArchiveMediaCandidate>,
        maxVolumeBytes: Long,
        missingMediaCount: Int,
    ): ArchiveMediaPlan {
        require(missingMediaCount >= 0) { "Missing media count must not be negative" }

        val ordered =
            candidates.sortedWith(
                compareBy<ArchiveMediaCandidate> { it.media.chatRowId }
                    .thenBy { it.media.messageRowId }
                    .thenBy { it.media.mediaRowId }
                    .thenBy { it.media.mediaTable.ordinal },
            )
        val entriesBySource = linkedMapOf<String, MutablePlanEntry>()
        val allocatedNames = mutableSetOf<String>()
        var skippedEntries = 0

        ordered.forEach { candidate ->
            if (candidate.sourceSizeBytes < 0L || candidate.sizeBytes < 0L || candidate.entryName.isBlank()) {
                skippedEntries++
                return@forEach
            }

            val existing = entriesBySource[candidate.media.filePath]
            if (existing != null) {
                existing.references += candidate.media.toArchiveReference()
                return@forEach
            }

            val entryName =
                try {
                    allocateEntryName(candidate.entryName, candidate.media, allocatedNames)
                } catch (_: IllegalArgumentException) {
                    skippedEntries++
                    return@forEach
                }
            allocatedNames += entryName
            entriesBySource[candidate.media.filePath] =
                MutablePlanEntry(
                    entryName = entryName,
                    sourcePath = candidate.media.filePath,
                    sizeBytes = candidate.sizeBytes,
                    sourceSizeBytes = candidate.sourceSizeBytes,
                    sourceModifiedAtMs = candidate.sourceModifiedAtMs,
                    modifiedAtMs = candidate.media.timestamp,
                    references = mutableListOf(candidate.media.toArchiveReference()),
                )
        }

        val uniqueEntries = entriesBySource.values.toList()
        val volumeIndices =
            VolumePlanner
                .plan(
                    files = uniqueEntries.map { PlannedFile(it.entryName, it.sizeBytes) },
                    maxBytes = maxVolumeBytes,
                ).flatMapIndexed { index, fileIndices ->
                    fileIndices.map { fileIndex -> fileIndex to index + 1 }
                }.toMap()
        val planEntries =
            uniqueEntries.mapIndexed { index, entry ->
                entry.toPlanEntry(volumeIndices.getValue(index))
            }

        return ArchiveMediaPlan(
            entries = planEntries,
            missingMediaCount = missingMediaCount + skippedEntries,
        )
    }

    fun mediaType(media: MediaStat): ArchiveMediaType {
        val mimeType = media.mimeType.lowercase()
        val extension = media.filePath.substringAfterLast('.', "").lowercase()
        return when {
            mimeType.startsWith("image/") || extension in IMAGE_EXTENSIONS -> ArchiveMediaType.IMAGE
            mimeType.startsWith("video/") || extension in VIDEO_EXTENSIONS -> ArchiveMediaType.VIDEO
            mimeType.startsWith("audio/") || extension in AUDIO_EXTENSIONS -> ArchiveMediaType.AUDIO
            else -> ArchiveMediaType.OTHER
        }
    }

    private fun allocateEntryName(
        originalName: String,
        media: MediaStat,
        allocatedNames: Set<String>,
    ): String {
        validateEntryName(originalName)
        if (originalName !in allocatedNames) return originalName

        val separator = originalName.lastIndexOf('/')
        val directory = originalName.substring(0, separator + 1)
        val fileName = originalName.substring(separator + 1)
        val extensionIndex = fileName.lastIndexOf('.').takeIf { it > 0 } ?: fileName.length
        val stem = fileName.substring(0, extensionIndex)
        val extension = fileName.substring(extensionIndex)
        var suffix = 1
        var candidate: String
        do {
            candidate = "$directory$stem-${media.chatRowId}-${media.messageRowId}-$suffix$extension"
            suffix++
        } while (candidate in allocatedNames)
        validateEntryName(candidate)
        return candidate
    }

    private fun validateEntryName(entryName: String) {
        ArchivePaths.localPathFor(UUID(0L, 0L), 1, entryName)
    }

    private fun MediaStat.toArchiveReference() =
        ArchiveMediaReference(
            messageRowId = messageRowId,
            mediaRowId = mediaRowId,
            chatRowId = chatRowId,
            mediaTable = mediaTable,
        )

    private data class MutablePlanEntry(
        val entryName: String,
        val sourcePath: String,
        val sizeBytes: Long,
        val sourceSizeBytes: Long,
        val sourceModifiedAtMs: Long,
        val modifiedAtMs: Long,
        val references: MutableList<ArchiveMediaReference>,
    ) {
        fun toPlanEntry(volumeIndex: Int) =
            ArchiveMediaPlanEntry(
                entryName = entryName,
                sourcePath = sourcePath,
                sizeBytes = sizeBytes,
                sourceSizeBytes = sourceSizeBytes,
                sourceModifiedAtMs = sourceModifiedAtMs,
                modifiedAtMs = modifiedAtMs,
                volumeIndex = volumeIndex,
                references = references,
            )
    }

    private val IMAGE_EXTENSIONS = setOf("bmp", "gif", "heic", "jpeg", "jpg", "png", "webp")
    private val VIDEO_EXTENSIONS = setOf("3gp", "avi", "m4v", "mkv", "mov", "mp4", "webm")
    private val AUDIO_EXTENSIONS = setOf("aac", "m4a", "mp3", "ogg", "opus", "wav")
}
