package it.luigiscialpi.chatstat.receiver

import java.io.IOException
import java.util.concurrent.TimeUnit

/** Runs one adb command and returns its output. Throws [IOException] if adb is missing, slow or fails. */
object AdbCommand {
    private const val COMMAND_TIMEOUT_SECONDS = 15L

    fun run(vararg arguments: String): String {
        val process =
            try {
                ProcessBuilder(AdbLocator.command(), *arguments)
                    .redirectErrorStream(true)
                    .start()
            } catch (e: IOException) {
                throw IOException("Unable to start adb. Install Android platform-tools (adb) and try again.", e)
            }

        val completed =
            try {
                process.waitFor(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                process.destroyForcibly()
                Thread.currentThread().interrupt()
                throw IOException("ADB command was interrupted", e)
            }
        if (!completed) {
            process.destroyForcibly()
            throw IOException("ADB command timed out")
        }

        val output = process.inputStream.bufferedReader().use { it.readText().trim() }
        if (process.exitValue() != 0) {
            throw IOException(output.ifBlank { "ADB command failed" })
        }
        return output
    }
}
