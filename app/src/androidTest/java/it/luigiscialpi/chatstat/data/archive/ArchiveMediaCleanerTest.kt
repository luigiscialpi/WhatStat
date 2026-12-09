package it.luigiscialpi.chatstat.data.archive

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.luigiscialpi.chatstat.data.lite.LiteDatabase
import it.luigiscialpi.chatstat.telemetry.InstallationIdRepository
import it.luigiscialpi.chatstat.telemetry.TelemetryPrefsStore
import it.luigiscialpi.chatstat.telemetry.TelemetryRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ArchiveMediaCleanerTest {
    @Test
    fun deletesOnlyImportedArchivesThatNoMessageReferences() =
        withFixture { fixture ->
            val referencedZip = UUID.randomUUID()
            val referencedPhysical = UUID.randomUUID()
            val unreferenced = UUID.randomUUID()
            val mediaBeforeCore = UUID.randomUUID()
            val legacyWithoutRow = UUID.randomUUID()
            val current = UUID.randomUUID()
            val database = fixture.liteDatabase.getOrCreate()

            fixture.addArchive(database, referencedZip, coreImportedAt = 10L, bytes = 3)
            fixture.addArchive(database, referencedPhysical, coreImportedAt = 10L, bytes = 3)
            fixture.addArchive(database, unreferenced, coreImportedAt = 10L, bytes = 7)
            fixture.addArchive(database, mediaBeforeCore, coreImportedAt = null, bytes = 5)
            fixture.addArchive(database, current, coreImportedAt = 10L, bytes = 4)
            fixture.addFolder(legacyWithoutRow, bytes = 11)
            database.execSQL(
                "INSERT INTO message_media (message_row_id, file_path) VALUES (1, ?)",
                arrayOf("zip://${ArchivePaths.archiveFolderName(referencedZip)}/media/1.zip|a.jpg"),
            )
            database.execSQL(
                "INSERT INTO addon_message_media (message_row_id, addon_message_index, file_path) VALUES (2, 0, ?)",
                arrayOf("${ArchivePaths.archiveFolderName(referencedPhysical)}/files/v.mp4"),
            )

            val result = ArchiveMediaCleaner(fixture.liteDatabase).cleanup(excludeArchiveId = current)

            assertEquals(listOf(unreferenced), result.removedArchiveIds)
            assertEquals(7L, result.freedBytes)
            assertFalse(fixture.folder(unreferenced).exists())
            assertTrue(fixture.folder(referencedZip).isDirectory)
            assertTrue(fixture.folder(referencedPhysical).isDirectory)
            assertTrue("media imported before the core must stay", fixture.folder(mediaBeforeCore).isDirectory)
            assertTrue("folders without a lite_archive row must stay", fixture.folder(legacyWithoutRow).isDirectory)
            assertTrue("the archive of the running job must stay", fixture.folder(current).isDirectory)
            assertEquals(0L, count(database, "SELECT COUNT(*) FROM lite_archive WHERE archive_id = '$unreferenced'"))
            assertEquals(1L, count(database, "SELECT COUNT(*) FROM lite_archive WHERE archive_id = '$mediaBeforeCore'"))
            assertEquals(1L, count(database, "SELECT COUNT(*) FROM lite_archive WHERE archive_id = '$current'"))
        }

    @Test
    fun releasingTheLastReferenceFreesTheFolderOnTheNextCleanup() =
        withFixture { fixture ->
            val archiveId = UUID.randomUUID()
            val database = fixture.liteDatabase.getOrCreate()
            fixture.addArchive(database, archiveId, coreImportedAt = 10L, bytes = 9)
            database.execSQL(
                "INSERT INTO message_media (message_row_id, file_path) VALUES (1, ?)",
                arrayOf("zip://${ArchivePaths.archiveFolderName(archiveId)}/media/1.zip|a.jpg"),
            )
            val cleaner = ArchiveMediaCleaner(fixture.liteDatabase)

            assertEquals(ArchiveMediaCleanupResult.NONE, cleaner.cleanup())
            assertTrue(fixture.folder(archiveId).isDirectory)

            database.execSQL("DELETE FROM message_media")
            val result = cleaner.cleanup()

            assertEquals(9L, result.freedBytes)
            assertFalse(fixture.folder(archiveId).exists())
        }

    @Test
    fun doesNothingWithoutAnImportedLiteDatabase() =
        withFixture(createLiteDatabase = false) { fixture ->
            val archiveId = UUID.randomUUID()
            fixture.addFolder(archiveId, bytes = 5)

            // Nessun file Lite: non si crea il database e non si cancella nulla.
            assertEquals(ArchiveMediaCleanupResult.NONE, ArchiveMediaCleaner(fixture.liteDatabase).cleanup())
            assertFalse(File(fixture.filesDirectory, "lite_msgstore.db").exists())
            assertTrue(fixture.folder(archiveId).isDirectory)
        }

    @Test
    fun keepsTheRowWhenTheFolderIsASymbolicLink() =
        withFixture { fixture ->
            val archiveId = UUID.randomUUID()
            val database = fixture.liteDatabase.getOrCreate()
            fixture.addArchive(database, archiveId, coreImportedAt = 10L, bytes = 0)
            val target = File(fixture.workDirectory, "outside").apply { mkdirs() }
            File(target, "keep.txt").writeText("keep")
            val link = fixture.folder(archiveId)
            link.deleteRecursively()
            java.nio.file.Files.createSymbolicLink(link.toPath(), target.toPath())

            val result = ArchiveMediaCleaner(fixture.liteDatabase).cleanup()

            assertEquals(ArchiveMediaCleanupResult.NONE, result)
            assertTrue(File(target, "keep.txt").isFile)
            assertEquals(1L, count(database, "SELECT COUNT(*) FROM lite_archive WHERE archive_id = '$archiveId'"))
        }

    private fun count(
        database: SQLiteDatabase,
        query: String,
    ): Long =
        database.rawQuery(query, null).use {
            assertTrue(it.moveToFirst())
            it.getLong(0)
        }

    private class Fixture(
        val workDirectory: File,
        val filesDirectory: File,
        val liteDatabase: LiteDatabase,
    ) {
        fun folder(archiveId: UUID) = File(File(filesDirectory, "lite_media"), ArchivePaths.archiveFolderName(archiveId))

        fun addFolder(
            archiveId: UUID,
            bytes: Int,
        ) {
            val folder = folder(archiveId)
            File(folder, "media").mkdirs()
            File(folder, "media/1.zip").writeBytes(ByteArray(bytes))
        }

        fun addArchive(
            database: SQLiteDatabase,
            archiveId: UUID,
            coreImportedAt: Long?,
            bytes: Int,
        ) {
            addFolder(archiveId, bytes)
            database.execSQL(
                "INSERT INTO lite_archive (archive_id, account_key, created_at_ms, core_imported_at) VALUES (?, NULL, 1, ?)",
                arrayOf(archiveId.toString(), coreImportedAt),
            )
        }
    }

    private fun withFixture(
        createLiteDatabase: Boolean = true,
        block: suspend (Fixture) -> Unit,
    ) =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "archive_cleaner_${UUID.randomUUID()}")
            val filesDirectory = File(workDirectory, "files").also { assertTrue(it.mkdirs()) }
            val cacheDirectory = File(workDirectory, "cache").also { assertTrue(it.mkdirs()) }
            val preferencesPrefix = "archive_cleaner_${UUID.randomUUID()}"
            val context =
                object : ContextWrapper(baseContext) {
                    override fun getApplicationContext(): Context = this

                    override fun getFilesDir(): File = filesDirectory

                    override fun getCacheDir(): File = cacheDirectory

                    override fun getFileStreamPath(name: String): File = File(filesDirectory, name)

                    override fun getSharedPreferences(
                        name: String,
                        mode: Int,
                    ) = baseContext.getSharedPreferences("${preferencesPrefix}_$name", mode)
                }
            val preferences = TelemetryPrefsStore(context)
            val telemetry = TelemetryRepository(context, preferences, InstallationIdRepository(context, preferences))
            val liteDatabase = LiteDatabase(context, telemetry)
            try {
                if (createLiteDatabase) ArchiveMergeSchema.migrate(liteDatabase.getOrCreate())
                block(Fixture(workDirectory, filesDirectory, liteDatabase))
            } finally {
                liteDatabase.close()
                workDirectory.deleteRecursively()
            }
        }
}
