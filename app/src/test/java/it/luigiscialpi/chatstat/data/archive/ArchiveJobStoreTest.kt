package it.luigiscialpi.chatstat.data.archive

import it.luigiscialpi.chatstat.data.db.model.MediaTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID

class ArchiveJobStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun coreScopeIsPersistedAndMissingScopeMeansAllChats() {
        val store = ArchiveJobStore(temporaryFolder.newFolder("archive_jobs_scope"))
        val partial =
            store.create(
                source = ArchiveSource.LITE,
                selectedChatIds = listOf(1L),
                mediaTypes = listOf(ArchiveMediaType.IMAGE),
                startTimeMs = null,
                endTimeMs = null,
                maxVolumeBytes = 1024L,
                coreScope = ArchiveScope.CHATS,
            )
        val full =
            store.create(
                source = ArchiveSource.LITE,
                selectedChatIds = listOf(1L),
                mediaTypes = listOf(ArchiveMediaType.IMAGE),
                startTimeMs = null,
                endTimeMs = null,
                maxVolumeBytes = 1024L,
            )

        assertEquals(ArchiveScope.CHATS, store.load(partial.archiveId).coreScope)
        assertEquals(ArchiveScope.ALL, store.load(full.archiveId).coreScope)
        // Job salvato prima di F8: nessun campo, quindi nessun filtro.
        val legacyJson = ArchiveJobStore.archiveJobJson.encodeToString(ArchiveExportJob.serializer(), full)
        assertTrue("coreScope" !in legacyJson)
        assertEquals(
            ArchiveScope.ALL,
            ArchiveJobStore.archiveJobJson.decodeFromString(ArchiveExportJob.serializer(), legacyJson).coreScope,
        )
    }

    @Test
    fun createsWritesAndResumesJobPlan() {
        val store = ArchiveJobStore(temporaryFolder.newFolder("archive_jobs"))
        val archiveId = UUID.randomUUID()
        val job =
            store.create(
                source = ArchiveSource.ROOT,
                selectedChatIds = listOf(2L, 1L, 1L),
                mediaTypes = listOf(ArchiveMediaType.VIDEO, ArchiveMediaType.IMAGE),
                startTimeMs = 10L,
                endTimeMs = 20L,
                maxVolumeBytes = 1024L,
                archiveId = archiveId,
                createdAtMs = 100L,
            )

        assertEquals(listOf(1L, 2L), job.selectedChatIds)
        assertEquals(ArchiveExportJobStatus.READY, store.load(archiveId.toString()).status)

        val plan =
            ArchiveMediaPlan(
                entries =
                    listOf(
                        ArchiveMediaPlanEntry(
                            entryName = "Media/IMG.jpg",
                            sourcePath = "Media/IMG.jpg",
                            sizeBytes = 10L,
                            sourceSizeBytes = 10L,
                            sourceModifiedAtMs = 100L,
                            modifiedAtMs = 100L,
                            volumeIndex = 1,
                            references =
                                listOf(
                                    ArchiveMediaReference(
                                        messageRowId = 7L,
                                        mediaRowId = 8L,
                                        chatRowId = 1L,
                                        mediaTable = MediaTable.MESSAGE_MEDIA,
                                    ),
                                ),
                        ),
                    ),
                missingMediaCount = 2,
            )
        store.writePlan(archiveId.toString(), plan)

        val loaded = store.load(archiveId.toString())
        assertTrue(loaded.planReady)
        assertEquals(2, loaded.missingMediaCount)
        assertEquals(plan, store.readPlan(archiveId.toString()))

        store.updateStatus(archiveId.toString(), ArchiveExportJobStatus.RUNNING)
        store.markCorePrepared(archiveId.toString())
        store.recordVolume(
            archiveId.toString(),
            ArchiveCompletedVolume(
                role = ArchiveVolumeRole.MEDIA,
                index = 1,
                fileName = "media.chatstat",
                bytes = 10L,
                entries = 1,
                sha256 = "sha",
                duplicate = false,
                packedEntryNames = listOf("Media/IMG.jpg"),
            ),
        )

        val resumable = store.load(archiveId.toString())
        assertTrue(resumable.corePrepared)
        assertEquals(1, resumable.completedVolumes.size)
        assertEquals(ArchiveExportJobStatus.RUNNING, resumable.status)
        assertEquals(resumable, store.resumableJobs().single())
    }

    @Test
    fun replacingVolumeKeepsOneConfirmedRecord() {
        val store = ArchiveJobStore(temporaryFolder.newFolder("archive_jobs_replace"))
        val job =
            store.create(
                source = ArchiveSource.LITE,
                selectedChatIds = listOf(1L),
                mediaTypes = listOf(ArchiveMediaType.IMAGE),
                startTimeMs = null,
                endTimeMs = null,
                maxVolumeBytes = 1024L,
            )

        store.recordVolume(
            job.archiveId,
            ArchiveCompletedVolume(
                role = ArchiveVolumeRole.MEDIA,
                index = 2,
                fileName = "old.chatstat",
                bytes = 10L,
                entries = 1,
                sha256 = "old",
                duplicate = false,
            ),
        )
        store.recordVolume(
            job.archiveId,
            ArchiveCompletedVolume(
                role = ArchiveVolumeRole.MEDIA,
                index = 2,
                fileName = "new.chatstat",
                bytes = 12L,
                entries = 2,
                sha256 = "new",
                duplicate = true,
            ),
        )

        val loaded = store.load(job.archiveId)
        assertEquals(1, loaded.completedVolumes.size)
        assertEquals("new.chatstat", loaded.completedVolumes.single().fileName)
        assertEquals("new", loaded.completedVolumes.single().sha256)
    }
}
