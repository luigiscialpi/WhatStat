package it.luigiscialpi.chatstat.receiver

import java.io.IOException
import java.util.concurrent.TimeUnit

object AdbReverse {
    private const val ADB_COMMAND = "adb"
    private const val COMMAND_TIMEOUT_SECONDS = 15L

    fun add(port: Int) {
        validatePort(port)
        execute("reverse", "tcp:$port", "tcp:$port")
    }

    fun remove(port: Int) {
        validatePort(port)
        execute("reverse", "--remove", "tcp:$port")
    }

    private fun execute(vararg arguments: String) {
        val process =
            try {
                ProcessBuilder(ADB_COMMAND, *arguments)
                    .redirectErrorStream(true)
                    .start()
            } catch (e: IOException) {
                throw IOException("Unable to start adb. Install Android platform-tools and add adb to PATH.", e)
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
    }

    private fun validatePort(port: Int) {
        require(port in 1..MAX_PORT) { "Port must be between 1 and $MAX_PORT" }
    }

    private const val MAX_PORT = 65535
}
