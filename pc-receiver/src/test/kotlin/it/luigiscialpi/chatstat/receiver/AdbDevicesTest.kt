package it.luigiscialpi.chatstat.receiver

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class AdbDevicesTest {
    @Test
    fun parseSkipsHeaderAndDaemonMessages() {
        val output =
            "* daemon not running; starting now at tcp:5037\n" +
                "* daemon started successfully\n" +
                "List of devices attached\n" +
                "ABC123\tdevice\n" +
                "XYZ789\tunauthorized\n"

        assertEquals(
            listOf(AdbDevice("ABC123", "device"), AdbDevice("XYZ789", "unauthorized")),
            AdbDevices.parse(output),
        )
    }

    @Test
    fun classifyReportsTheStateTheUserMustFix() {
        assertEquals(PhoneStatus.NONE, AdbDevices.classify(emptyList()))
        assertEquals(PhoneStatus.NONE, AdbDevices.classify(listOf(AdbDevice("A", "offline"))))
        assertEquals(PhoneStatus.UNAUTHORIZED, AdbDevices.classify(listOf(AdbDevice("A", "unauthorized"))))
        assertEquals(PhoneStatus.READY, AdbDevices.classify(listOf(AdbDevice("A", "device"), AdbDevice("B", "unauthorized"))))
        assertEquals(PhoneStatus.MULTIPLE, AdbDevices.classify(listOf(AdbDevice("A", "device"), AdbDevice("B", "device"))))
    }

    @Test
    fun classifyErrorShowsAdbNotFoundOnlyWhenExecutableIsMissing() {
        assertEquals(
            PhoneStatus.ADB_UNAVAILABLE,
            AdbDevices.classifyError(AdbNotFoundException("adb missing", IOException())),
        )
        assertEquals(PhoneStatus.ADB_ERROR, AdbDevices.classifyError(IOException("adb command failed")))
    }
}
