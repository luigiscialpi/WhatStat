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
