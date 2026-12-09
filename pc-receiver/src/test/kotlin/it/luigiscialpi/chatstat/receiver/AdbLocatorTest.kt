package it.luigiscialpi.chatstat.receiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class AdbLocatorTest {
    @Test
    fun pathEntryWinsOverSdkFolders() {
        val env = mapOf("PATH" to "/first:/second", "ANDROID_HOME" to "/sdk")
        val found =
            AdbLocator.find("Linux", env, "/home/user") {
                it == File("/second", "adb") || it == File(File("/sdk", "platform-tools"), "adb")
            }

        assertEquals(File("/second", "adb"), found)
    }

    @Test
    fun macOsChecksHomebrewAndUserSdk() {
        val sdkAdb = File(File("/Users/test"), "Library/Android/sdk/platform-tools/adb")

        assertEquals(sdkAdb, AdbLocator.find("Mac OS X", emptyMap(), "/Users/test") { it == sdkAdb })
        assertEquals(
            File("/opt/homebrew/bin", "adb"),
            AdbLocator.find("Mac OS X", emptyMap(), "/Users/test") { it == File("/opt/homebrew/bin", "adb") },
        )
    }

    @Test
    fun windowsUsesExeAndLocalAppData() {
        val candidates = AdbLocator.candidates("Windows 11", mapOf("LOCALAPPDATA" to "C:\\Users\\test\\AppData\\Local"), null)

        assertEquals(true, candidates.isNotEmpty())
        assertEquals(true, candidates.all { it.name == "adb.exe" })
        assertEquals(true, candidates.any { it.path.contains("platform-tools") })
    }

    @Test
    fun returnsNullWhenNothingExists() {
        assertNull(AdbLocator.find("Linux", mapOf("PATH" to "/bin"), "/home/user") { false })
    }
}
