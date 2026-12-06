package it.luigiscialpi.chatstat.data.root

object RootMediaPath {
    fun toDirectPath(path: String): String =
        when {
            path.startsWith("/sdcard/") -> "/data/media/0/" + path.removePrefix("/sdcard/")
            path.startsWith("/storage/emulated/0/") -> "/data/media/0/" + path.removePrefix("/storage/emulated/0/")
            else -> path
        }

    fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}

internal fun String.isSafeWhatsAppMediaPath(): Boolean =
    startsWith("Media/") &&
        '\\' !in this &&
        '\u0000' !in this &&
        split('/').none { it.isEmpty() || it == "." || it == ".." }

internal fun buildMediaCandidatePaths(
    statPath: String,
    base: String,
): Pair<String, String?> {
    val direct = "$base/$statPath"
    val sent =
        if (statPath.contains("Media/") && !statPath.contains("/Sent/")) {
            val relDir = statPath.substringBeforeLast("/", "")
            val fileName = statPath.substringAfterLast("/")
            "$base/$relDir/Sent/$fileName"
        } else {
            null
        }
    return direct to sent
}

internal fun resolveFromInventory(
    statPath: String,
    base: String,
    inventory: Map<String, RootFileInfo>,
): Pair<String, RootFileInfo>? {
    val (direct, sent) = buildMediaCandidatePaths(statPath, base)
    return inventory[direct]?.let { direct to it }
        ?: sent?.let { path -> inventory[path]?.let { path to it } }
}
