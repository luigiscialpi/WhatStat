package it.luigiscialpi.chatstat.data.archive

private val IMAGE_EXTENSIONS = setOf("bmp", "gif", "heic", "jpeg", "jpg", "png", "webp")
private val VIDEO_EXTENSIONS = setOf("3gp", "avi", "m4v", "mkv", "mov", "mp4", "webm")
private val AUDIO_EXTENSIONS = setOf("aac", "m4a", "mp3", "ogg", "opus", "wav")

/** Classifies a media item by MIME type first, then by file extension. */
internal fun classifyMediaType(
    mimeType: String?,
    pathOrEntryName: String,
): ArchiveMediaType {
    val normalizedMime = mimeType.orEmpty().lowercase()
    when {
        normalizedMime.startsWith("image/") -> return ArchiveMediaType.IMAGE
        normalizedMime.startsWith("video/") -> return ArchiveMediaType.VIDEO
        normalizedMime.startsWith("audio/") -> return ArchiveMediaType.AUDIO
    }
    val extension = pathOrEntryName.substringAfterLast('/').substringAfterLast('.', "").lowercase()
    return when (extension) {
        in IMAGE_EXTENSIONS -> ArchiveMediaType.IMAGE
        in VIDEO_EXTENSIONS -> ArchiveMediaType.VIDEO
        in AUDIO_EXTENSIONS -> ArchiveMediaType.AUDIO
        else -> ArchiveMediaType.OTHER
    }
}
