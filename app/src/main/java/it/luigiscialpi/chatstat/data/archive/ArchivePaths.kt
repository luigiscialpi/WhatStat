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

    private fun encodeZipEntryName(entryName: String): String =
        entryName
            .replace("%", "%25")
            .replace("+", "%2B")

    private const val ZIP_SCHEME = "zip://"
}
