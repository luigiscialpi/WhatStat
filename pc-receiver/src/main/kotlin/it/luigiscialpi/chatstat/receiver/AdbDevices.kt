package it.luigiscialpi.chatstat.receiver

import java.io.IOException

data class AdbDevice(
    val serial: String,
    val state: String,
)

/** What the window tells the user about the phone. */
enum class PhoneStatus {
    ADB_UNAVAILABLE,
    ADB_ERROR,
    NONE,
    UNAUTHORIZED,
    MULTIPLE,
    READY,
}

object AdbDevices {
    private const val STATE_DEVICE = "device"
    private const val STATE_UNAUTHORIZED = "unauthorized"
    private val WHITESPACE = Regex("\\s+")

    /** Lists the devices known to adb (`adb devices`). */
    fun query(): List<AdbDevice> = parse(AdbCommand.run("devices"))

    internal fun classifyError(error: IOException): PhoneStatus =
        if (error is AdbNotFoundException) PhoneStatus.ADB_UNAVAILABLE else PhoneStatus.ADB_ERROR

    /** Parses `adb devices` output: skips the header and daemon messages. */
    internal fun parse(output: String): List<AdbDevice> =
        output
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("List of devices") && !it.startsWith("*") }
            .mapNotNull { line ->
                val parts = line.split(WHITESPACE)
                if (parts.size >= 2) AdbDevice(parts[0], parts[1]) else null
            }.toList()

    internal fun classify(devices: List<AdbDevice>): PhoneStatus {
        val ready = devices.count { it.state == STATE_DEVICE }
        return when {
            ready > 1 -> PhoneStatus.MULTIPLE
            ready == 1 -> PhoneStatus.READY
            devices.any { it.state == STATE_UNAUTHORIZED } -> PhoneStatus.UNAUTHORIZED
            else -> PhoneStatus.NONE
        }
    }
}
