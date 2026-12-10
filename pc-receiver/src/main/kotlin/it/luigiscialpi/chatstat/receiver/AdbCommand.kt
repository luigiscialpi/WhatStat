package it.luigiscialpi.chatstat.receiver

import java.io.IOException
import java.util.concurrent.TimeUnit

/** Runs one adb command and returns its output. Throws [IOException] if adb is missing, slow or fails. */
object AdbCommand {
    private const val COMMAND_TIMEOUT_SECONDS = 15L

    fun run(vararg arguments: String): String {
        val adb = AdbLocator.find()
        val process =
            try {
                ProcessBuilder(adb?.absolutePath ?: "adb", *arguments)
                    .redirectErrorStream(true)
                    .start()
            } catch (e: IOException) {
                val message = "Unable to start adb. Install Android platform-tools (adb) and try again."
                if (adb == null) throw AdbNotFoundException(message, e)
                throw IOException(message, e)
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

internal class AdbNotFoundException(
    message: String,
    cause: IOException,
) : IOException(message, cause)
