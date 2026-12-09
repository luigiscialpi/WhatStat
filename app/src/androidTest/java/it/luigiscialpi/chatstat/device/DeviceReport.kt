package it.luigiscialpi.chatstat.device

import android.app.Instrumentation
import android.os.Bundle
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

/**
 * Report of a manual device test: printed by `am instrument`, logged and saved in
 * `Android/data/<app>/files/device-tests/`. Write numbers only, never chat content or names.
 */
internal class DeviceReport(
    fileName: String,
) {
    private val file: File =
        File(
            requireNotNull(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir("device-tests")),
            fileName,
        ).apply { writeText("") }

    fun line(text: String) {
        file.appendText("$text\n")
        Log.i("ChatStatDevice", text)
        InstrumentationRegistry.getInstrumentation().sendStatus(
            0,
            Bundle().apply { putString(Instrumentation.REPORT_KEY_STREAMRESULT, "$text\n") },
        )
    }
}
