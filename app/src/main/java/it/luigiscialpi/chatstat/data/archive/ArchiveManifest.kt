package it.luigiscialpi.chatstat.data.archive

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class ArchiveSource {
    @SerialName("root")
    ROOT,

    @SerialName("lite")
    LITE,
}

@Serializable
enum class ArchiveVolumeRole(val code: Int) {
    @SerialName("core")
    CORE(0),

    @SerialName("media")
    MEDIA(1),
}

/** Contenuto del core: tutte le chat dell'origine oppure solo le chat scelte (formato v2). */
@Serializable
enum class ArchiveScope {
    @SerialName("all")
    ALL,

    @SerialName("chats")
    CHATS,
}

@Serializable
data class ArchiveCounts(
    val chats: Long,
    val messages: Long,
    val mediaFiles: Long,
)

@Serializable
data class ArchiveVolumeInfo(
    val role: ArchiveVolumeRole,
    val index: Int,
    val fileName: String,
    val bytes: Long,
    val entries: Int? = null,
)

@Serializable
data class ArchiveManifest(
    val formatVersion: Int,
    val archiveId: String,
    val createdAtMs: Long,
    val appVersionName: String,
    val appVersionCode: Int,
    val source: ArchiveSource,
    val liteSchemaVersion: Int,
    val counts: ArchiveCounts,
    val volumes: List<ArchiveVolumeInfo>,
    val warnings: List<String> = emptyList(),
    /** Assente nei manifest v1: equivale a [ArchiveScope.ALL]. */
    val scope: ArchiveScope = ArchiveScope.ALL,
    /** `import_key` delle chat contenute quando [scope] e' [ArchiveScope.CHATS]. */
    val importKeys: List<String> = emptyList(),
    /**
     * Identita' verificata dell'account sorgente. Oggi non esiste un modo affidabile di
     * verificarla, quindi resta null e l'import non la usa per unire in automatico.
     */
    val accountKey: String? = null,
)

internal fun ArchiveManifest.missingMediaVolumeIndices(importedIndices: Collection<Int>): List<Int> {
    val imported = importedIndices.toSet()
    return volumes
        .asSequence()
        .filter { it.role == ArchiveVolumeRole.MEDIA }
        .map { it.index }
        .filterNot { it in imported }
        .toList()
}

val archiveManifestJson: Json =
    Json {
        ignoreUnknownKeys = true
    }
