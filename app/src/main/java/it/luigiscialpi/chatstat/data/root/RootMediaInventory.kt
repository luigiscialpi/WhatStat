package it.luigiscialpi.chatstat.data.root

import android.content.Context
import com.topjohnwu.superuser.Shell
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class RootFileInfo(
    val sizeBytes: Long,
    val modifiedAtMs: Long,
)

internal fun parseInventoryLine(line: String): Pair<String, RootFileInfo>? {
    val match = INVENTORY_LINE.matchEntire(line) ?: return null
    val sizeBytes = match.groupValues[1].toLongOrNull() ?: return null
    val modifiedSeconds = match.groupValues[2].toLongOrNull() ?: return null
    if (sizeBytes < 0L || modifiedSeconds < 0L) return null
    val modifiedAtMs = modifiedSeconds * MILLIS_PER_SECOND
    if (modifiedAtMs / MILLIS_PER_SECOND != modifiedSeconds) return null
    return match.groupValues[3] to RootFileInfo(sizeBytes, modifiedAtMs)
}

@Singleton
class RootMediaInventory
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        fun scan(base: String): Map<String, RootFileInfo> {
            val output = File(context.cacheDir, "root-media-inventory-${UUID.randomUUID()}.txt")
            return try {
                output.writeBytes(ByteArray(0))
                val command =
                    "find ${RootMediaPath.shellQuote("$base/Media")} -type f -print0 | " +
                        "xargs -0 stat -c '%s %Y %n' > ${RootMediaPath.shellQuote(output.absolutePath)} " +
                        "&& chmod 644 ${RootMediaPath.shellQuote(output.absolutePath)}"
                val result = Shell.cmd(command).exec()
                if (!result.isSuccess) throw IOException("Unable to inventory Root media files")
                if (!output.isFile || output.length() == 0L) throw IOException("Root media inventory is empty")
                output.bufferedReader().useLines { lines ->
                    lines.mapNotNull(::parseInventoryLine).toMap()
                }
            } finally {
                output.delete()
            }
        }
    }

private val INVENTORY_LINE = Regex("^(\\d+) (\\d+) (/.+)$")
private const val MILLIS_PER_SECOND = 1000L
