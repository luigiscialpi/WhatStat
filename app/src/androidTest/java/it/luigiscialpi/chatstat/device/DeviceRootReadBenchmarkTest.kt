package it.luigiscialpi.chatstat.device

import android.content.Context
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.topjohnwu.superuser.Shell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.random.Random

/**
 * F0/S1: how fast can the app receive many Root-only media files?
 * Compares one `cp` per file (what RootFileFetcher does) with a single `tar` stream.
 * Skipped unless `-e chatstatBenchmark true` is passed. Prints numbers only.
 */
@RunWith(AndroidJUnit4::class)
class DeviceRootReadBenchmarkTest {
    private val arguments = InstrumentationRegistry.getArguments()
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun comparesCopyPerFileWithOneTarStream() {
        assumeTrue("Pass -e chatstatBenchmark true", arguments.getString("chatstatBenchmark") == "true")
        assertTrue("Root access not granted to the debug app", Shell.getShell().isRoot)
        // Debug builds log every shell line: it would slow down `cp` and put file names in logcat.
        val verboseLogging = Shell.enableVerboseLogging
        Shell.enableVerboseLogging = false
        val mediaDirectory = arguments.getString("chatstatMediaDir") ?: DEFAULT_MEDIA_DIRECTORY
        val requested = arguments.getString("chatstatFiles")?.toIntOrNull() ?: DEFAULT_FILES

        val listing =
            Shell.cmd("(cd ${quote(mediaDirectory)} && find . -type f -size +0c -size -${MAX_FILE_BYTES}c)").exec()
        val sample = listing.out.filter { it.startsWith("./") }.shuffled(Random(SEED)).take(requested)
        assertTrue("No media files found in the media directory", sample.isNotEmpty())

        val report = DeviceReport("benchmark.txt")
        report.line("file nel campione: ${sample.size} (disponibili: ${listing.out.size})")
        val listFile = File(context.cacheDir, "bench-list.txt")
        try {
            listFile.writeText(sample.joinToString(separator = "\n", postfix = "\n"))
            report.line("metodo | cache | file letti | MB | secondi | file/s | MB/s | minuti per 100000 file")

            val totals = mutableListOf<TarTotals>()
            totals += measure(report, "cp per file", dropCaches()) { copyPerFile(mediaDirectory, sample) }
            totals += measure(report, "cp per file", "calda") { copyPerFile(mediaDirectory, sample) }
            totals += measure(report, "tar unico", dropCaches()) { tarStream(report, mediaDirectory, listFile) }
            totals += measure(report, "tar unico", "calda") { tarStream(report, mediaDirectory, listFile) }

            totals.forEach { assertEquals("Not every file was read", sample.size, it.files) }
            assertEquals("The methods read a different number of bytes", 1, totals.map { it.bytes }.distinct().size)
        } finally {
            listFile.delete()
            Shell.enableVerboseLogging = verboseLogging
        }
    }

    private fun measure(
        report: DeviceReport,
        method: String,
        cache: String,
        block: () -> TarTotals,
    ): TarTotals {
        val started = SystemClock.elapsedRealtime()
        val totals = block()
        val seconds = (SystemClock.elapsedRealtime() - started).coerceAtLeast(1L) / 1000.0
        val filesPerSecond = totals.files / seconds
        val megabytes = totals.bytes / 1_000_000.0
        val minutes = if (filesPerSecond > 0.0) 100_000 / filesPerSecond / 60.0 else Double.NaN
        report.line(
            "$method | $cache | ${totals.files} | %.1f | %.1f | %.1f | %.1f | %.1f".format(
                megabytes,
                seconds,
                filesPerSecond,
                megabytes / seconds,
                minutes,
            ),
        )
        return totals
    }

    /** Returns the cache label for the run that follows. */
    private fun dropCaches(): String =
        if (Shell.cmd("sync", "echo 3 > /proc/sys/vm/drop_caches").exec().isSuccess) {
            "fredda"
        } else {
            "NON svuotata"
        }

    private fun copyPerFile(
        mediaDirectory: String,
        sample: List<String>,
    ): TarTotals {
        val destination = File(context.cacheDir, "bench-copy.tmp")
        val buffer = ByteArray(256 * 1024)
        var files = 0
        var bytes = 0L
        sample.forEach { relative ->
            // Created by the app first, so that it stays readable after the root copy.
            destination.writeBytes(ByteArray(0))
            val source = "$mediaDirectory/${relative.removePrefix("./")}"
            if (Shell.cmd("cp ${quote(source)} ${quote(destination.absolutePath)}").exec().isSuccess) {
                destination.inputStream().use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        bytes += read
                    }
                }
                files++
            }
            destination.delete()
        }
        return TarTotals(files, bytes, 0)
    }

    private fun tarStream(
        report: DeviceReport,
        mediaDirectory: String,
        listFile: File,
    ): TarTotals {
        val errors = File(context.cacheDir, "bench-tar.err")
        errors.writeBytes(ByteArray(0))
        val command =
            "cd ${quote(mediaDirectory)} && tar -c -f - -T ${quote(listFile.absolutePath)} 2>${quote(errors.absolutePath)}"
        val process = ProcessBuilder("su", "-c", command).start()
        try {
            val totals = process.inputStream.buffered(256 * 1024).use { TarStreamCounter.count(it) }
            val exitCode = process.waitFor()
            val errorLines = errors.readLines().size
            if (exitCode != 0 || errorLines > 0 || totals.otherEntries > 0) {
                report.line("tar: uscita $exitCode, righe di errore $errorLines, voci non regolari ${totals.otherEntries}")
            }
            return totals
        } finally {
            process.destroy()
            errors.delete()
        }
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private companion object {
        const val DEFAULT_MEDIA_DIRECTORY = "/data/media/0/Android/media/com.whatsapp/WhatsApp/Media"
        const val DEFAULT_FILES = 5_000
        const val MAX_FILE_BYTES = 20 * 1024 * 1024
        const val SEED = 42
    }
}
