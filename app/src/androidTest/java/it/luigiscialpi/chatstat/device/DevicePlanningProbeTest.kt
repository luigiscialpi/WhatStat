package it.luigiscialpi.chatstat.device

import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.topjohnwu.superuser.Shell
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DevicePlanningProbeTest {
    private val arguments = InstrumentationRegistry.getArguments()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun measuresPlanningProbesAndInventory() {
        assumeTrue(arguments.getString("chatstatPlanning") == "true")
        assertTrue("Root access not granted to the debug app", Shell.getShell().isRoot)
        val report = DeviceReport("planning-probe.txt")
        val databaseFile = File(context.filesDir, "msgstore.db")
        assertTrue("Root message database missing", databaseFile.isFile)
        val base = whatsappBases.firstOrNull { directoryExists("$it/Media") }
        assertTrue("WhatsApp Media directory missing", base != null)
        val mediaPaths = readMediaPaths(databaseFile, requireNotNull(base))
        assertTrue("No media paths found", mediaPaths.isNotEmpty())
        val pathFile = File(context.cacheDir, "planning-paths.txt")
        val outputFile = File(context.cacheDir, "planning-inventory.txt")
        try {
            pathFile.writeText(mediaPaths.joinToString("\n", postfix = "\n"))
            val printfMs =
                measure {
                    Shell.cmd(
                        "while IFS= read -r p; do [ -f \"\$p\" ] && printf '%s\\n' \"\$p\"; done < ${quote(pathFile.absolutePath)}",
                    ).exec()
                }
            val echoMs =
                measure {
                    Shell.cmd(
                        "while IFS= read -r p; do [ -f \"\$p\" ] && echo \"\$p\"; done < ${quote(pathFile.absolutePath)}",
                    ).exec()
                }
            val candidates =
                mediaPaths.flatMap { path ->
                    val relative = path.removePrefix("$base/")
                    listOf(path, "$base/${relative.substringBeforeLast("/")}/Sent/${relative.substringAfterLast("/")}")
                        .distinct()
                }.distinct()
            val statResults = mutableMapOf<String, Pair<Long, Long>>()
            val statMs =
                measure {
                    candidates.chunked(STAT_BATCH_SIZE).forEach { batch ->
                        val command =
                            batch.joinToString("; ") { path ->
                                "if [ -f ${quote(path)} ]; then stat -c '%s %Y %n' ${quote(path)}; fi"
                            }
                        Shell.cmd(command).exec().out.forEach { line ->
                            parseStatLine(line)?.let { statResults[it.first] = it.second }
                        }
                    }
                }
            val primary = inventory("D1", commandFor(base, outputFile))
            val inventory =
                if (primary.exitCode == 0 && primary.lines > 0) {
                    primary
                } else {
                    inventory("D2", fallbackCommandFor(base, outputFile))
                }
            val inventoryEntries =
                outputFile.takeIf { it.isFile }?.readLines()?.mapNotNull(::parseStatLine)?.toMap().orEmpty()
            val differences =
                statResults.count { (path, info) -> inventoryEntries[path]?.let { it != info } ?: false }
            val absent =
                mediaPaths.count { path ->
                    val relative = path.removePrefix("$base/")
                    path !in inventoryEntries &&
                        "$base/${relative.substringBeforeLast("/")}/Sent/${relative.substringAfterLast("/")}" !in
                        inventoryEntries
                }
            report.line("sample_paths=${mediaPaths.size}")
            report.line("A1_printf_total_ms=$printfMs")
            report.line("A1_printf_ms_per_file=${printfMs / mediaPaths.size}")
            report.line("A2_echo_total_ms=$echoMs")
            report.line("A2_echo_ms_per_file=${echoMs / mediaPaths.size}")
            report.line("A3_stat_total_ms=$statMs")
            report.line("A3_stat_ms_per_file=${statMs / mediaPaths.size}")
            report.line("inventory_method=${inventory.method}")
            report.line("inventory_seconds=${inventory.elapsedMs / 1000.0}")
            report.line("inventory_lines=${inventory.lines}")
            report.line("inventory_parseable=${inventoryEntries.size}")
            report.line("inventory_exit=${inventory.exitCode}")
            report.line("parity_differences=$differences")
            report.line("database_paths_absent=$absent")
            assertTrue("Inventory command failed", inventory.exitCode == 0)
            assertTrue("Inventory output was empty", inventory.lines > 0)
        } finally {
            pathFile.delete()
            outputFile.delete()
        }
    }

    private fun readMediaPaths(
        databaseFile: File,
        base: String,
    ): List<String> {
        val database =
            SQLiteDatabase.openDatabase(
                databaseFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            )
        return database.use {
            it.rawQuery(
                "SELECT file_path FROM message_media WHERE file_path LIKE 'Media/%' " +
                    "GROUP BY file_path ORDER BY MIN(message_row_id) LIMIT $SAMPLE_SIZE",
                null,
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add("$base/${cursor.getString(0)}")
                }
            }
        }
    }

    private fun inventory(
        method: String,
        command: String,
    ): InventoryResult {
        val started = SystemClock.elapsedRealtime()
        val result = Shell.cmd(command).exec()
        val elapsed = SystemClock.elapsedRealtime() - started
        val lines = File(context.cacheDir, "planning-inventory.txt").takeIf { it.isFile }?.readLines()?.size ?: 0
        return InventoryResult(method, result.code, elapsed, lines)
    }

    private fun commandFor(
        base: String,
        output: File,
    ): String =
        "find ${quote("$base/Media")} -type f -exec stat -c '%s %Y %n' {} + " +
            "> ${quote(output.absolutePath)} && chmod 644 ${quote(output.absolutePath)}"

    private fun fallbackCommandFor(
        base: String,
        output: File,
    ): String =
        "find ${quote("$base/Media")} -type f -print0 | xargs -0 stat -c '%s %Y %n' " +
            "> ${quote(output.absolutePath)} && chmod 644 ${quote(output.absolutePath)}"

    private fun directoryExists(path: String): Boolean = Shell.cmd("[ -d ${quote(path)} ]").exec().isSuccess

    private fun measure(block: () -> Unit): Long {
        val started = SystemClock.elapsedRealtime()
        block()
        return SystemClock.elapsedRealtime() - started
    }

    private fun parseStatLine(line: String): Pair<String, Pair<Long, Long>>? {
        val match = STAT_LINE.matchEntire(line) ?: return null
        val size = match.groupValues[1].toLongOrNull() ?: return null
        val modified = match.groupValues[2].toLongOrNull() ?: return null
        return match.groupValues[3] to (size to modified)
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private data class InventoryResult(
        val method: String,
        val exitCode: Int,
        val elapsedMs: Long,
        val lines: Int,
    )

    private companion object {
        const val SAMPLE_SIZE = 500
        const val STAT_BATCH_SIZE = 200
        val STAT_LINE = Regex("^(\\d+) (\\d+) (/.+)$")
        val whatsappBases =
            listOf(
                "/data/media/0/Android/media/com.whatsapp/WhatsApp",
                "/sdcard/Android/media/com.whatsapp/WhatsApp",
                "/data/media/0/WhatsApp",
                "/sdcard/WhatsApp",
            )
    }
}
