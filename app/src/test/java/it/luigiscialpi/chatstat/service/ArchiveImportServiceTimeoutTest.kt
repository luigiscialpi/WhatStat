package it.luigiscialpi.chatstat.service

import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveImportServiceTimeoutTest {
    @Test
    fun timeoutCancelsImportAndStopsForegroundService() {
        val importJob = Job()
        val actions = mutableListOf<String>()
        importJob.invokeOnCompletion { actions += "cancel" }

        handleArchiveImportTimeout(
            importJob = importJob,
            startId = 7,
            removeForegroundNotification = { actions += "remove-notification" },
            stopService = { actions += "stop-service:$it" },
        )

        assertTrue(importJob.isCancelled)
        assertEquals(
            listOf("cancel", "remove-notification", "stop-service:7"),
            actions,
        )
    }
}
