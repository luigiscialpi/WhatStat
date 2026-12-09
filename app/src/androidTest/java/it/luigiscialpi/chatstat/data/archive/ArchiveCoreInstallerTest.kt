package it.luigiscialpi.chatstat.data.archive

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.luigiscialpi.chatstat.data.lite.LiteDatabase
import it.luigiscialpi.chatstat.data.preferences.BadgeUnlockStore
import it.luigiscialpi.chatstat.data.preferences.SenderColorOverrideStore
import it.luigiscialpi.chatstat.telemetry.InstallationIdRepository
import it.luigiscialpi.chatstat.telemetry.TelemetryPrefsStore
import it.luigiscialpi.chatstat.telemetry.TelemetryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.util.Random
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ArchiveCoreInstallerTest {
    @Test
    fun measuresCoreImportPeakWithLargeSyntheticAvatar() =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "archive_core_peak_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())
            val sourceContext = contextWithFilesDir(baseContext, File(workDirectory, "source-files"))
            val targetFiles = File(workDirectory, "target-files")
            val targetContext = contextWithFilesDir(baseContext, targetFiles)
            val telemetryRepository = telemetryRepository(baseContext)
            val targetDatabase = LiteDatabase(targetContext, telemetryRepository)
            val badges = BadgeUnlockStore(targetContext)
            val senderColors = SenderColorOverrideStore(targetContext)
            val originalRootBadges = badges.read(isLiteMode = false)
            val originalLiteBadges = badges.read(isLiteMode = true)
            val originalSenderColors = senderColors.snapshot()
            val installer =
                ArchiveCoreInstaller(
                    context = targetContext,
                    liteDatabase = targetDatabase,
                    badgeUnlockStore = badges,
                    senderColorOverrideStore = senderColors,
                    streamFactory = PlainArchiveStreamFactory,
                    pcArchiveTransferClient = PcArchiveTransferClient(),
                )
            val avatarBytes = ByteArray(SYNTHETIC_AVATAR_BYTES).also { Random(0).nextBytes(it) }
            val coreFile =
                createCoreArchive(
                    workDirectory = workDirectory,
                    sourceContext = sourceContext,
                    telemetryRepository = telemetryRepository,
                    avatarBytes = avatarBytes,
                )
            val volume = volumeDocument(coreFile)
            val baselineFileBytes = totalFileBytes(targetFiles)
            val peakFileBytes = AtomicLong(baselineFileBytes)
            val sampler =
                launch(Dispatchers.IO) {
                    while (isActive) {
                        val currentFileBytes = totalFileBytes(targetFiles)
                        peakFileBytes.updateAndGet { maxOf(it, currentFileBytes) }
                        delay(SAMPLE_INTERVAL_MS)
                    }
                }

            try {
                installer.importCore(volume, replaceExistingLite = false)
                sampler.cancelAndJoin()

                val finalFileBytes = totalFileBytes(targetFiles)
                val measuredPeakBytes = maxOf(peakFileBytes.get(), finalFileBytes)
                println("core_volume_bytes=${coreFile.length()}")
                println("core_import_peak_app_files_bytes=${measuredPeakBytes - baselineFileBytes}")
                println("core_import_final_app_files_bytes=${finalFileBytes - baselineFileBytes}")
                assertTrue(measuredPeakBytes >= finalFileBytes)
                assertTrue(measuredPeakBytes <= finalFileBytes + MAX_CORE_STAGING_OVERHEAD_BYTES)
                assertFalse(targetFiles.walkTopDown().any { it.name.endsWith(".chatstat") })
            } finally {
                sampler.cancelAndJoin()
                targetDatabase.close()
                badges.replace(isLiteMode = false, originalRootBadges)
                badges.replace(isLiteMode = true, originalLiteBadges)
                senderColors.replace(originalSenderColors)
                workDirectory.deleteRecursively()
            }
        }

    @Test
    fun reportsCoreReadProgressBeforeRejectingIncompleteArchive() =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "archive_core_progress_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())
            val context = contextWithFilesDir(baseContext, File(workDirectory, "app-files"))
            val database = LiteDatabase(context, telemetryRepository(context))
            val installer =
                ArchiveCoreInstaller(
                    context = context,
                    liteDatabase = database,
                    badgeUnlockStore = BadgeUnlockStore(context),
                    senderColorOverrideStore = SenderColorOverrideStore(context),
                    streamFactory = PlainArchiveStreamFactory,
                    pcArchiveTransferClient = PcArchiveTransferClient(),
                )
            try {
                val volume = volumeDocument(createInvalidCoreVolume(workDirectory, UUID.randomUUID()))
                val progress = mutableListOf<Float?>()
                try {
                    installer.importCore(volume, replaceExistingLite = false, onProgress = progress::add)
                    throw AssertionError("Expected incomplete archive rejection")
                } catch (_: InvalidArchiveFile) {
                }
                assertTrue(progress.any { it != null && it > 0f })
                assertEquals(null, progress.last())
            } finally {
                database.close()
                workDirectory.deleteRecursively()
            }
        }

    @Test
    fun validatesBeforeReplacingAndImportsCoreData() =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "archive_core_import_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())

            val sourceContext = contextWithFilesDir(baseContext, File(workDirectory, "source-files"))
            val targetContext = contextWithFilesDir(baseContext, File(workDirectory, "target-files"))
            val telemetryRepository = telemetryRepository(baseContext)
            val targetDatabase = LiteDatabase(targetContext, telemetryRepository)
            val targetBadges = BadgeUnlockStore(targetContext)
            val targetSenderColors = SenderColorOverrideStore(targetContext)
            val originalRootBadges = targetBadges.read(isLiteMode = false)
            val originalLiteBadges = targetBadges.read(isLiteMode = true)
            val originalSenderColors = targetSenderColors.snapshot()
            val installer =
                ArchiveCoreInstaller(
                    context = targetContext,
                    liteDatabase = targetDatabase,
                    badgeUnlockStore = targetBadges,
                    senderColorOverrideStore = targetSenderColors,
                    streamFactory = PlainArchiveStreamFactory,
                    pcArchiveTransferClient = PcArchiveTransferClient(),
                )

            try {
                val coreFile = createCoreArchive(workDirectory, sourceContext, telemetryRepository)
                targetDatabase.getOrCreate().apply {
                    execSQL(
                        "INSERT INTO jid (_id, raw_string, server, user) VALUES (1, 'old@s.whatsapp.net', 's.whatsapp.net', 'old')",
                    )
                    execSQL("INSERT INTO chat (_id, jid_row_id, import_key) VALUES (10, 1, 'old-chat')")
                }
                targetDatabase.getWaDb().execSQL(
                    "INSERT INTO wa_contacts (jid, display_name) VALUES ('old@s.whatsapp.net', 'Old Contact')",
                )
                targetBadges.replace(
                    isLiteMode = false,
                    BadgeUnlockStore.Snapshot(initialized = true, unlockedIds = setOf("old-root")),
                )
                targetBadges.replace(
                    isLiteMode = true,
                    BadgeUnlockStore.Snapshot(initialized = true, unlockedIds = setOf("old-lite")),
                )
                targetSenderColors.replace(mapOf("old-chat" to 0xFF010203.toInt()))
                File(targetContext.filesDir, "avatars/old.jpg").apply {
                    parentFile?.mkdirs()
                    writeBytes(byteArrayOf(9, 8, 7))
                }

                val validVolume = volumeDocument(coreFile)
                try {
                    installer.importCore(validVolume, replaceExistingLite = false)
                    throw AssertionError("Expected replacement confirmation")
                } catch (_: ArchiveReplacementConfirmationRequired) {
                }
                assertEquals(1L, scalarCount(targetDatabase.getOrCreate(), "SELECT COUNT(*) FROM chat WHERE import_key = 'old-chat'"))

                val invalidVolume = volumeDocument(createInvalidCoreVolume(workDirectory, validVolume.header.archiveId))
                try {
                    installer.importCore(invalidVolume, replaceExistingLite = true)
                    throw AssertionError("Expected invalid archive rejection")
                } catch (_: InvalidArchiveFile) {
                }
                assertEquals(1L, scalarCount(targetDatabase.getOrCreate(), "SELECT COUNT(*) FROM chat WHERE import_key = 'old-chat'"))
                assertEquals("Old Contact", scalarString(targetDatabase.getWaDb(), "SELECT display_name FROM wa_contacts"))

                val progress = mutableListOf<Float?>()
                val manifest = installer.importCore(validVolume, replaceExistingLite = true, onProgress = progress::add)

                assertTrue(progress.any { it != null && it > 0f })
                assertEquals(null, progress.last())
                assertEquals(1L, manifest.counts.chats)
                assertEquals(1L, manifest.counts.messages)
                val importedDatabase = targetDatabase.getOrCreate()
                assertEquals(0L, scalarCount(importedDatabase, "SELECT COUNT(*) FROM chat WHERE import_key = 'old-chat'"))
                assertEquals(1L, scalarCount(importedDatabase, "SELECT COUNT(*) FROM chat WHERE import_key = 'archive-chat'"))
                assertEquals("Imported message", scalarString(importedDatabase, "SELECT text_data FROM message"))
                assertEquals(
                    "Archived Contact",
                    scalarString(targetDatabase.getWaDb(), "SELECT display_name FROM wa_contacts"),
                )
                assertEquals(
                    setOf("archive-root"),
                    targetBadges.read(isLiteMode = false).unlockedIds,
                )
                assertEquals(
                    setOf("archive-lite"),
                    targetBadges.read(isLiteMode = true).unlockedIds,
                )
                assertEquals(
                    mapOf("archive-chat" to 0xFF123456.toInt()),
                    targetSenderColors.snapshot(),
                )
                assertTrue(File(targetContext.filesDir, "avatars/old.jpg").readBytes().contentEquals(byteArrayOf(9, 8, 7)))
                assertTrue(File(targetContext.filesDir, "avatars/imported.jpg").readBytes().contentEquals(byteArrayOf(1, 2, 3)))
            } finally {
                targetDatabase.close()
                targetBadges.replace(isLiteMode = false, originalRootBadges)
                targetBadges.replace(isLiteMode = true, originalLiteBadges)
                targetSenderColors.replace(originalSenderColors)
                workDirectory.deleteRecursively()
            }
        }

    private suspend fun createCoreArchive(
        workDirectory: File,
        sourceContext: Context,
        telemetryRepository: TelemetryRepository,
        avatarBytes: ByteArray = byteArrayOf(1, 2, 3),
    ): File {
        val sourceDatabase = LiteDatabase(sourceContext, telemetryRepository)
        val badgeUnlockStore = BadgeUnlockStore(sourceContext)
        val senderColorOverrideStore = SenderColorOverrideStore(sourceContext)

        try {
            sourceDatabase.getOrCreate().apply {
                execSQL(
                    "INSERT INTO jid (_id, raw_string, server, user) VALUES (1, 'archive@s.whatsapp.net', 's.whatsapp.net', 'archive')",
                )
                execSQL("INSERT INTO chat (_id, jid_row_id, import_key) VALUES (20, 1, 'archive-chat')")
                execSQL(
                    "INSERT INTO message (_id, chat_row_id, timestamp, text_data) VALUES (30, 20, 1000, 'Imported message')",
                )
            }
            sourceDatabase.getWaDb().execSQL(
                "INSERT INTO wa_contacts (jid, display_name) VALUES ('archive@s.whatsapp.net', 'Archived Contact')",
            )
            badgeUnlockStore.replace(
                isLiteMode = false,
                BadgeUnlockStore.Snapshot(initialized = true, unlockedIds = setOf("archive-root")),
            )
            badgeUnlockStore.replace(
                isLiteMode = true,
                BadgeUnlockStore.Snapshot(initialized = true, unlockedIds = setOf("archive-lite")),
            )
            senderColorOverrideStore.replace(mapOf("archive-chat" to 0xFF123456.toInt()))
            File(sourceContext.filesDir, "avatars/imported.jpg").apply {
                parentFile?.mkdirs()
                writeBytes(avatarBytes)
            }

            val snapshot =
                LiteCoreExporter(sourceDatabase).export(
                    File(workDirectory, "core-snapshot"),
                )
            val archiveId = UUID.randomUUID()
            val header =
                ArchiveHeader(
                    role = ArchiveVolumeRole.CORE,
                    volumeIndex = 0,
                    archiveId = archiveId,
                )
            val manifest =
                ArchiveManifest(
                    formatVersion = ArchiveHeader.CURRENT_FORMAT_VERSION,
                    archiveId = archiveId.toString(),
                    createdAtMs = 1L,
                    appVersionName = "test",
                    appVersionCode = 1,
                    source = ArchiveSource.LITE,
                    liteSchemaVersion = 1,
                    counts = ArchiveCounts(chats = 0, messages = 0, mediaFiles = 0),
                    volumes = listOf(ArchiveVolumeInfo(ArchiveVolumeRole.CORE, 0, "core.chatstat", 0L)),
                )
            val archiveFile = File(workDirectory, "core.chatstat")
            FileOutputStream(archiveFile).use { output ->
                ArchiveCoreBuilder(sourceContext, badgeUnlockStore, senderColorOverrideStore).write(
                    output = output,
                    header = header,
                    manifest = manifest,
                    snapshot = snapshot,
                )
            }
            return archiveFile
        } finally {
            sourceDatabase.close()
        }
    }

    private fun createInvalidCoreVolume(
        workDirectory: File,
        archiveId: UUID,
    ): File {
        val file = File(workDirectory, "invalid-core.chatstat")
        val header =
            ArchiveHeader(
                role = ArchiveVolumeRole.CORE,
                volumeIndex = 0,
                archiveId = archiveId,
            )
        FileOutputStream(file).use { output ->
            header.writeTo(output)
            ZipOutputStream(output).use { }
        }
        return file
    }

    private fun volumeDocument(file: File): ArchiveVolumeDocument {
        val header = file.inputStream().use(ArchiveHeader::readFrom)
        return ArchiveVolumeDocument(
            source = ArchiveVolumeSource.Saf(Uri.fromFile(file)),
            displayName = file.name,
            header = header,
            sizeBytes = file.length(),
        )
    }

    private fun contextWithFilesDir(
        context: Context,
        filesDirectory: File,
    ): Context {
        check(filesDirectory.mkdirs())
        return object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this

            override fun getFilesDir(): File = filesDirectory

            override fun getFileStreamPath(name: String): File = File(filesDir, name)
        }
    }

    private fun totalFileBytes(directory: File): Long = directory.walkTopDown().filter(File::isFile).sumOf(File::length)

    private companion object {
        const val MAX_CORE_STAGING_OVERHEAD_BYTES = 512L * 1024L
        const val SAMPLE_INTERVAL_MS = 10L
        const val SYNTHETIC_AVATAR_BYTES = 16 * 1024 * 1024
    }

    private fun telemetryRepository(context: Context): TelemetryRepository {
        val preferences = TelemetryPrefsStore(context)
        return TelemetryRepository(
            context,
            preferences,
            InstallationIdRepository(context, preferences),
        )
    }

    private fun scalarCount(
        database: SQLiteDatabase,
        query: String,
    ): Long =
        database.rawQuery(query, null).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getLong(0)
        }

    private fun scalarString(
        database: SQLiteDatabase,
        query: String,
    ): String =
        database.rawQuery(query, null).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getString(0)
        }
}
