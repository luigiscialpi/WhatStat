package it.luigiscialpi.chatstat.data.root

import android.content.Context
import android.util.Log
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

internal data class RootInventoryParseResult(
    val files: Map<String, RootFileInfo>,
    val skippedLines: Int,
)

internal fun isAcceptableInventoryExit(
    exitCode: Int,
    outputHasData: Boolean,
): Boolean = exitCode == 0 || (exitCode == XARGS_PARTIAL_EXIT_CODE && outputHasData)

internal fun parseInventoryLines(lines: Sequence<String>): RootInventoryParseResult {
    val files = linkedMapOf<String, RootFileInfo>()
    var skippedLines = 0
    lines.forEach { line ->
        if (line.isEmpty()) return@forEach
        val parsed = parseInventoryLine(line)
        if (parsed == null) {
            skippedLines++
        } else {
            files[parsed.first] = parsed.second
        }
    }
    return RootInventoryParseResult(files = files, skippedLines = skippedLines)
}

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
                val quotedOutput = RootMediaPath.shellQuote(output.absolutePath)
                val command =
                    "find ${RootMediaPath.shellQuote("$base/Media")} -type f -print0 | " +
                        "xargs -0 stat -c '%s %Y %n' > $quotedOutput; " +
                        "status=\$?; " +
                        "chmod 644 $quotedOutput; " +
                        "exit \$status"
                val result = Shell.cmd(command).exec()
                val hasData = output.isFile && output.length() > 0L
                if (!isAcceptableInventoryExit(result.code, hasData)) {
                    throw IOException("Unable to inventory Root media files (exit ${result.code})")
                }
                if (!hasData) throw IOException("Root media inventory is empty")
                val parsed = output.bufferedReader().useLines(::parseInventoryLines)
                if (result.code == XARGS_PARTIAL_EXIT_CODE || parsed.skippedLines > 0) {
                    Log.w(TAG, "root_media_inventory_partial exit=${result.code} skipped_lines=${parsed.skippedLines}")
                }
                parsed.files
            } finally {
                output.delete()
            }
        }
    }

private val INVENTORY_LINE = Regex("^(\\d+) (\\d+) (/.+)$")
private const val MILLIS_PER_SECOND = 1000L
private const val XARGS_PARTIAL_EXIT_CODE = 123
private const val TAG = "RootMediaInventory"
