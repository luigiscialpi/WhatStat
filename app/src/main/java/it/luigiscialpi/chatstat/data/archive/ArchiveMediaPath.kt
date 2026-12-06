package it.luigiscialpi.chatstat.data.archive

import java.io.File
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

internal data class LiteZipMediaUri(
    val archivePath: String,
    val entryName: String,
)

internal fun decodeLiteZipMediaUri(value: String): LiteZipMediaUri? {
    if (!value.startsWith(ZIP_SCHEME)) return null
    val decoded =
        try {
            URLDecoder.decode(value, StandardCharsets.UTF_8.name())
        } catch (_: IllegalArgumentException) {
            return null
        }
    val source = decoded.removePrefix(ZIP_SCHEME)
    val separator = source.indexOf('|')
    if (separator <= 0 || separator == source.lastIndex) return null
    val archivePath = source.substring(0, separator)
    if (archivePath.startsWith('/') || archivePath.split('/').any { it == ".." || it.isEmpty() }) return null
    return LiteZipMediaUri(
        archivePath = archivePath,
        entryName = source.substring(separator + 1),
    )
}

internal fun resolveLiteZipFile(
    mediaRoot: File,
    archivePath: String,
): File? {
    val root = mediaRoot.canonicalFile
    val file = File(root, archivePath).canonicalFile
    return file.takeIf { it.path.startsWith(root.path + File.separator) }
}

private const val ZIP_SCHEME = "zip://"
