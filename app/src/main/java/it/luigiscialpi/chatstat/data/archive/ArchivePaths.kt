package it.luigiscialpi.chatstat.data.archive

import java.util.UUID

object ArchivePaths {
    private val physicalMediaExtensions =
        setOf(
            "mp4",
            "3gp",
            "mov",
            "m4v",
            "opus",
            "aac",
            "mp3",
            "m4a",
            "wav",
        )

    fun localPathFor(
        archiveId: UUID,
        volumeIndex: Int,
        entryName: String,
    ): String {
        require(volumeIndex > 0) { "Media volume index must be positive" }
        validateEntryName(entryName)

        val archiveFolder = archiveFolderName(archiveId)
        return if (isPhysicalMedia(entryName)) {
            "$archiveFolder/files/$entryName"
        } else {
            "$ZIP_SCHEME$archiveFolder/media/$volumeIndex.zip|${encodeZipEntryName(entryName)}"
        }
    }

    fun archiveFolderName(archiveId: UUID): String = "lite_archive_$archiveId"

    /** Prefissi di ogni path prodotto da [localPathFor] per questo archivio. */
    fun localPathPrefixes(archiveId: UUID): List<String> {
        val archiveFolder = archiveFolderName(archiveId)
        return listOf("$archiveFolder/", "$ZIP_SCHEME$archiveFolder/")
    }

    data class ArchiveLocalMediaTarget(
        val volumeIndex: Int?,
        val entryName: String,
    )

    fun parseLocalPath(
        archiveId: UUID,
        localPath: String,
    ): ArchiveLocalMediaTarget? {
        val archiveFolder = archiveFolderName(archiveId)
        val physicalPrefix = "$archiveFolder/files/"
        if (localPath.startsWith(physicalPrefix)) {
            val entryName = localPath.removePrefix(physicalPrefix)
            return if (isValidEntryName(entryName)) {
                ArchiveLocalMediaTarget(volumeIndex = null, entryName = entryName)
            } else {
                null
            }
        }
        val zipUri = decodeLiteZipMediaUri(localPath) ?: return null
        val zipPrefix = "$archiveFolder/media/"
        val zipSuffix = ".zip"
        if (!zipUri.archivePath.startsWith(zipPrefix) || !zipUri.archivePath.endsWith(zipSuffix)) return null
        val indexString = zipUri.archivePath.removePrefix(zipPrefix).removeSuffix(zipSuffix)
        val volumeIndex = indexString.toIntOrNull()?.takeIf { it > 0 } ?: return null
        return if (isValidEntryName(zipUri.entryName)) {
            ArchiveLocalMediaTarget(volumeIndex = volumeIndex, entryName = zipUri.entryName)
        } else {
            null
        }
    }

    fun isPhysicalMedia(entryName: String): Boolean {
        val extension = entryName.substringAfterLast('/').substringAfterLast('.', "").lowercase()
        return extension in physicalMediaExtensions
    }

    private fun validateEntryName(entryName: String) {
        require(entryName.isNotEmpty()) { "Archive entry name must not be empty" }
        require(!entryName.startsWith('/')) { "Archive entry name must be relative" }
        require('\\' !in entryName && '\u0000' !in entryName && '|' !in entryName) {
            "Archive entry name contains an unsupported character"
        }
        require(entryName.split('/').none { it.isEmpty() || it == "." || it == ".." }) {
            "Archive entry name contains an invalid path segment"
        }
    }

    private fun isValidEntryName(entryName: String): Boolean =
        entryName.isNotEmpty() &&
            !entryName.startsWith('/') &&
            '\\' !in entryName &&
            '\u0000' !in entryName &&
            '|' !in entryName &&
            entryName.split('/').none { it.isEmpty() || it == "." || it == ".." }

    private fun encodeZipEntryName(entryName: String): String =
        entryName
            .replace("%", "%25")
            .replace("+", "%2B")

    private const val ZIP_SCHEME = "zip://"
}
