package it.luigiscialpi.chatstat.service

import it.luigiscialpi.chatstat.data.archive.ArchiveExportJobState
import it.luigiscialpi.chatstat.data.archive.ArchiveExportStatus
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ArchiveExportServiceTimeoutTest {
    @Test
    fun timeoutCancelsJobAndPublishesInterrupted() {
        val exportJob = Job()
        val archiveId = UUID.randomUUID()
        var notificationRemoved = false
        var stoppedStartId: Int? = null

        handleArchiveExportTimeout(
            exportJob = exportJob,
            archiveId = archiveId,
            removeForegroundNotification = { notificationRemoved = true },
            stopService = { stoppedStartId = it },
            startId = 42,
        )

        assertTrue(exportJob.isCancelled)
        assertTrue(notificationRemoved)
        assertEquals(42, stoppedStartId)
        val state = ArchiveExportStatus.state.value as? ArchiveExportJobState.Interrupted
        assertEquals(archiveId, state?.archiveId)
    }
}
