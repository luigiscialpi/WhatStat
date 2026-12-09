package it.luigiscialpi.chatstat.receiver

import java.io.File
import java.util.Locale

/** Finds the adb executable: PATH first, then SDK variables, then the usual install folders. */
object AdbLocator {
    private const val ADB_NAME = "adb"
    private const val ADB_NAME_WINDOWS = "adb.exe"
    private const val PLATFORM_TOOLS = "platform-tools"

    /** Returns the first existing adb candidate, or null when none is found. */
    fun find(
        osName: String = System.getProperty("os.name").orEmpty(),
        env: Map<String, String> = System.getenv(),
        home: String? = System.getProperty("user.home"),
        isExecutable: (File) -> Boolean = { it.isFile && it.canExecute() },
    ): File? = candidates(osName, env, home).firstOrNull(isExecutable)

    /** Command to start: the located absolute path, or plain "adb" so the system PATH decides. */
    fun command(): String = find()?.absolutePath ?: ADB_NAME

    internal fun candidates(
        osName: String,
        env: Map<String, String>,
        home: String?,
    ): List<File> {
        val os = osName.lowercase(Locale.ROOT)
        val isWindows = os.contains("win")
        val isMac = os.contains("mac")
        val fileName = if (isWindows) ADB_NAME_WINDOWS else ADB_NAME
        val folders = mutableListOf<File>()

        val pathSeparator = if (isWindows) ";" else ":"
        env["PATH"]
            ?.split(pathSeparator)
            ?.filter { it.isNotBlank() }
            ?.forEach { folders += File(it) }

        listOf("ANDROID_HOME", "ANDROID_SDK_ROOT").forEach { name ->
            env[name]?.takeIf { it.isNotBlank() }?.let { folders += File(File(it), PLATFORM_TOOLS) }
        }

        if (isWindows) {
            env["LOCALAPPDATA"]?.takeIf { it.isNotBlank() }?.let {
                folders += File(File(File(it), "Android"), "Sdk/$PLATFORM_TOOLS")
            }
        } else if (isMac) {
            folders += File("/opt/homebrew/bin")
            folders += File("/usr/local/bin")
            home?.takeIf { it.isNotBlank() }?.let { folders += File(File(it), "Library/Android/sdk/$PLATFORM_TOOLS") }
        } else {
            folders += File("/usr/bin")
            folders += File("/usr/local/bin")
            home?.takeIf { it.isNotBlank() }?.let { folders += File(File(it), "Android/Sdk/$PLATFORM_TOOLS") }
        }

        return folders.distinct().map { File(it, fileName) }
    }
}
