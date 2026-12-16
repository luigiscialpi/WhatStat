package it.luigiscialpi.chatstat.data.archive

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

@Serializable
data class ArchiveExportJob(
    val archiveId: String,
    val source: ArchiveSource,
    val selectedChatIds: List<Long>,
    val mediaTypes: List<ArchiveMediaType>,
    val startTimeMs: Long?,
    val endTimeMs: Long?,
    val maxVolumeBytes: Long,
    val createdAtMs: Long,
    val encrypted: Boolean = false,
    val status: ArchiveExportJobStatus = ArchiveExportJobStatus.READY,
    val planReady: Boolean = false,
    val missingMediaCount: Int = 0,
    val corePrepared: Boolean = false,
    val completedVolumes: List<ArchiveCompletedVolume> = emptyList(),
    /** I job salvati prima di F8 non hanno il campo: il loro core contiene tutte le chat. */
    val coreScope: ArchiveScope = ArchiveScope.ALL,
    /** Folder on the phone; null when the job sends to the PC receiver. */
    val destinationTreeUri: String? = null,
)

@Serializable
enum class ArchiveExportJobStatus {
    READY,
    RUNNING,
    INTERRUPTED,
    COMPLETED,
}

@Serializable
data class ArchiveCompletedVolume(
    val role: ArchiveVolumeRole,
    val index: Int,
    val fileName: String,
    val bytes: Long,
    val entries: Int,
    val sha256: String,
    val duplicate: Boolean,
    val packedEntryNames: List<String> = emptyList(),
)

class ArchiveJobStore(
    private val rootDirectory: File,
) {
    @Synchronized
    fun create(
        source: ArchiveSource,
        selectedChatIds: Collection<Long>,
        mediaTypes: Collection<ArchiveMediaType>,
        startTimeMs: Long?,
        endTimeMs: Long?,
        maxVolumeBytes: Long,
        encrypted: Boolean = false,
        coreScope: ArchiveScope = ArchiveScope.ALL,
        archiveId: UUID = UUID.randomUUID(),
        createdAtMs: Long = System.currentTimeMillis(),
        destinationTreeUri: String? = null,
    ): ArchiveExportJob {
        require(maxVolumeBytes > 0L) { "Maximum volume size must be positive" }
        require(startTimeMs == null || endTimeMs == null || startTimeMs <= endTimeMs) {
            "Media start time must not be after end time"
        }
        val job =
            ArchiveExportJob(
                archiveId = archiveId.toString(),
                source = source,
                selectedChatIds = selectedChatIds.distinct().sorted(),
                mediaTypes = mediaTypes.distinct().sortedBy(ArchiveMediaType::ordinal),
                startTimeMs = startTimeMs,
                endTimeMs = endTimeMs,
                maxVolumeBytes = maxVolumeBytes,
                createdAtMs = createdAtMs,
                encrypted = encrypted,
                coreScope = coreScope,
                destinationTreeUri = destinationTreeUri,
            )
        val directory = jobDirectory(job.archiveId)
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Unable to create archive job directory")
        }
        writeJob(job)
        return job
    }

    @Synchronized
    fun load(archiveId: String): ArchiveExportJob {
        val file = File(jobDirectory(archiveId), JOB_FILE)
        if (!file.isFile) throw IOException("Archive export job is missing")
        return try {
            archiveJobJson.decodeFromString(file.readText(StandardCharsets.UTF_8))
        } catch (e: SerializationException) {
            throw IOException("Archive export job is invalid", e)
        }
    }

    @Synchronized
    fun resumableJobs(): List<ArchiveExportJob> {
        if (!rootDirectory.isDirectory) return emptyList()
        return rootDirectory
            .listFiles()
            .orEmpty()
            .asSequence()
            .filter(File::isDirectory)
            .mapNotNull { directory ->
                val file = File(directory, JOB_FILE)
                if (!file.isFile) return@mapNotNull null
                load(directory.name)
            }.filter { it.status != ArchiveExportJobStatus.COMPLETED }
            .sortedByDescending(ArchiveExportJob::createdAtMs)
            .toList()
    }

    @Synchronized
    fun writePlan(
        archiveId: String,
        plan: ArchiveMediaPlan,
    ) {
        val directory = jobDirectory(archiveId)
        ensureDirectory(directory)
        val temporaryFile = File(directory, "$PLAN_FILE.tmp")
        try {
            temporaryFile.bufferedWriter(StandardCharsets.UTF_8).use { writer ->
                plan.entries.forEach { entry ->
                    writer.append(archiveJobJson.encodeToString(entry))
                    writer.newLine()
                }
            }
            moveAtomically(temporaryFile, File(directory, PLAN_FILE))
            update(archiveId) {
                it.copy(
                    planReady = true,
                    missingMediaCount = plan.missingMediaCount,
                )
            }
        } catch (e: Exception) {
            temporaryFile.delete()
            throw e
        }
    }

    @Synchronized
    fun readPlan(archiveId: String): ArchiveMediaPlan {
        val file = File(jobDirectory(archiveId), PLAN_FILE)
        if (!file.isFile) throw IOException("Archive media plan is missing")
        val entries = mutableListOf<ArchiveMediaPlanEntry>()
        try {
            file.useLines { lines ->
                lines.forEachIndexed { index, line ->
                    if (line.isBlank()) return@forEachIndexed
                    try {
                        entries += archiveJobJson.decodeFromString<ArchiveMediaPlanEntry>(line)
                    } catch (e: SerializationException) {
                        throw IOException("Archive media plan is invalid at line ${index + 1}", e)
                    }
                }
            }
        } catch (e: IOException) {
            throw e
        }
        return ArchiveMediaPlan(entries, load(archiveId).missingMediaCount)
    }

    @Synchronized
    fun updateStatus(
        archiveId: String,
        status: ArchiveExportJobStatus,
    ) {
        update(archiveId) { it.copy(status = status) }
    }

    @Synchronized
    fun markCorePrepared(archiveId: String) {
        update(archiveId) { it.copy(corePrepared = true) }
    }

    @Synchronized
    fun recordVolume(
        archiveId: String,
        volume: ArchiveCompletedVolume,
    ) {
        update(archiveId) { job ->
            val otherVolumes =
                job.completedVolumes.filterNot {
                    it.role == volume.role && it.index == volume.index
                }
            job.copy(completedVolumes = (otherVolumes + volume).sortedWith(VOLUME_ORDER))
        }
    }

    @Synchronized
    fun markCompleted(archiveId: String) {
        update(archiveId) { it.copy(status = ArchiveExportJobStatus.COMPLETED) }
        val directory = jobDirectory(archiveId)
        File(directory, PLAN_FILE).delete()
        File(directory, CORE_DIRECTORY).deleteRecursively()
    }

    @Synchronized
    fun delete(archiveId: String) {
        val directory = jobDirectory(archiveId)
        if (directory.exists() && !directory.deleteRecursively()) {
            throw IOException("Unable to remove archive export job")
        }
    }

    fun coreSnapshotDirectory(archiveId: String): File = File(jobDirectory(archiveId), CORE_DIRECTORY)

    private fun update(
        archiveId: String,
        transform: (ArchiveExportJob) -> ArchiveExportJob,
    ) {
        val current = load(archiveId)
        val updated = transform(current)
        require(updated.archiveId == current.archiveId) { "Archive job ID cannot change" }
        writeJob(updated)
    }

    private fun writeJob(job: ArchiveExportJob) {
        val directory = jobDirectory(job.archiveId)
        ensureDirectory(directory)
        val file = File(directory, JOB_FILE)
        val temporaryFile = File(directory, "$JOB_FILE.tmp")
        temporaryFile.writeText(archiveJobJson.encodeToString(job), StandardCharsets.UTF_8)
        moveAtomically(temporaryFile, file)
    }

    private fun moveAtomically(
        source: File,
        destination: File,
    ) {
        try {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun jobDirectory(archiveId: String): File {
        val normalizedId =
            try {
                UUID.fromString(archiveId).toString()
            } catch (e: IllegalArgumentException) {
                throw IOException("Archive export job ID is invalid", e)
            }
        val root = rootDirectory.canonicalFile
        val directory = File(root, normalizedId).canonicalFile
        if (!directory.path.startsWith(root.path + File.separator)) {
            throw IOException("Archive export job is outside job storage")
        }
        return directory
    }

    private fun ensureDirectory(directory: File) {
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Unable to create archive job storage")
        }
        if (!directory.isDirectory) {
            throw IOException("Archive job storage path is not a directory")
        }
    }

    internal companion object {
        private const val JOB_FILE = "job.json"
        private const val PLAN_FILE = "plan.jsonl"
        private const val CORE_DIRECTORY = "core_snapshot"
        private val VOLUME_ORDER = compareBy<ArchiveCompletedVolume> { it.role.code }.thenBy { it.index }
        internal val archiveJobJson: Json =
            Json {
                ignoreUnknownKeys = true
            }
    }
}
