package it.luigiscialpi.chatstat.data.archive

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.luigiscialpi.chatstat.data.cache.CacheManager
import it.luigiscialpi.chatstat.data.db.ActiveDatabaseProvider
import it.luigiscialpi.chatstat.data.db.WhatsAppDatabase
import it.luigiscialpi.chatstat.data.db.dao.ChatDao
import it.luigiscialpi.chatstat.data.db.dao.ContactDao
import it.luigiscialpi.chatstat.data.db.dao.MessageDao
import it.luigiscialpi.chatstat.data.lite.LiteDatabase
import it.luigiscialpi.chatstat.data.lite.LiteDbWriter
import it.luigiscialpi.chatstat.data.lite.LiteMediaManager
import it.luigiscialpi.chatstat.data.lite.LiteModeManager
import it.luigiscialpi.chatstat.data.lite.TextChatParser
import it.luigiscialpi.chatstat.data.preferences.BadgeUnlockStore
import it.luigiscialpi.chatstat.data.preferences.SenderColorOverrideStore
import it.luigiscialpi.chatstat.data.repository.AnalyticsRepository
import it.luigiscialpi.chatstat.data.root.FileExtractor
import it.luigiscialpi.chatstat.data.root.RootManager
import it.luigiscialpi.chatstat.telemetry.InstallationIdRepository
import it.luigiscialpi.chatstat.telemetry.TelemetryPrefsStore
import it.luigiscialpi.chatstat.telemetry.TelemetryRepository
import it.luigiscialpi.chatstat.ui.state.FilterStateHolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ArchiveImporterEndToEndTest {
    @Test
    fun filtersUnavailableLiteMediaAndSelectsAvailableStickerPaths() =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "archive_media_filter_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())
            val preferencesPrefix = "archive_media_filter_${UUID.randomUUID()}"
            val context =
                contextWithDirectories(
                    baseContext,
                    File(workDirectory, "files"),
                    File(workDirectory, "cache"),
                    preferencesPrefix,
                )
            val telemetry = telemetryRepository(context)
            val liteDatabase = LiteDatabase(context, telemetry)
            val activeDatabase = ActiveDatabaseProvider(WhatsAppDatabase(context, telemetry), liteDatabase, context)
            activeDatabase.isLiteMode = true
            val messageDao = MessageDao(activeDatabase)
            val repository =
                AnalyticsRepository(
                    messageDao,
                    ChatDao(activeDatabase),
                    ContactDao(activeDatabase),
                    CacheManager(context, activeDatabase),
                    liteDatabase,
                    activeDatabase,
                    LiteModeManager(
                        context,
                        FileExtractor(context, RootManager()),
                        TextChatParser(),
                        LiteMediaManager(),
                        LiteDbWriter(liteDatabase),
                        liteDatabase,
                        telemetry,
                    ),
                    FilterStateHolder(),
                    context,
                    telemetry,
                )

            try {
                val zipPath = ArchivePaths.localPathFor(UUID.randomUUID(), 1, "stickers/sticker.webp")
                val zipFile = File(context.filesDir, "lite_media/${zipPath.removePrefix("zip://").substringBefore("|")}")
                assertTrue(zipFile.parentFile!!.mkdirs())
                ZipOutputStream(zipFile.outputStream()).use { zip ->
                    zip.putNextEntry(ZipEntry("stickers/sticker.webp"))
                    zip.write(byteArrayOf(1, 2, 3))
                    zip.closeEntry()
                }
                liteDatabase.getOrCreate().apply {
                    execSQL("INSERT INTO jid (_id, raw_string) VALUES (1, 'test@s.whatsapp.net')")
                    execSQL("INSERT INTO chat (_id, jid_row_id) VALUES (1, 1)")
                    execSQL("INSERT INTO message (_id, chat_row_id, timestamp, message_type) VALUES (1, 1, 1, 1)")
                    execSQL("INSERT INTO message_media (message_row_id, file_path, mime_type) VALUES (1, '', 'image/jpeg')")

                    val paths = listOf("", "", "", "Media/missing.webp", zipPath, "missing.webp")
                    paths.forEachIndexed { index, path ->
                        val id = 10 + index
                        val hash =
                            when {
                                index < 3 -> "missing"
                                index < 5 -> "available"
                                else -> "other"
                            }
                        execSQL(
                            "INSERT INTO message (_id, chat_row_id, timestamp, message_type) VALUES (?, 1, 1, 20)",
                            arrayOf(id),
                        )
                        execSQL(
                            "INSERT INTO message_media (message_row_id, file_path, file_hash) VALUES (?, ?, ?)",
                            arrayOf(id, path, hash),
                        )
                    }
                }

                assertEquals(listOf(zipPath), repository.getMediaFiles().map { it.filePath })
                val stickers = repository.getTopStickers(chatId = 1, limit = 1)
                assertEquals(1, stickers.size)
                assertEquals(zipPath, stickers.single().filePath)
                assertEquals(2, stickers.single().count)
            } finally {
                liteDatabase.close()
                baseContext.deleteSharedPreferences("${preferencesPrefix}_${ActiveDatabaseProvider.PREFS_NAME}")
                workDirectory.deleteRecursively()
            }
        }

    @Test
    fun importsCoreAndMediaIntoGalleryAndPreservesArchiveMediaAfterChatDeletion() =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "archive_import_e2e_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())
            val preferencesPrefix = "archive_import_e2e_${UUID.randomUUID()}"

            val sourceContext =
                contextWithDirectories(
                    baseContext,
                    File(workDirectory, "source-files"),
                    File(workDirectory, "source-cache"),
                    "$preferencesPrefix-source",
                )
            val targetContext =
                contextWithDirectories(
                    baseContext,
                    File(workDirectory, "target-files"),
                    File(workDirectory, "target-cache"),
                    "$preferencesPrefix-target",
                )
            val sourceTelemetry = telemetryRepository(sourceContext)
            val targetTelemetry = telemetryRepository(targetContext)
            val sourceDatabase = LiteDatabase(sourceContext, sourceTelemetry)
            val targetDatabase = LiteDatabase(targetContext, targetTelemetry)
            val whatsAppDatabase = WhatsAppDatabase(targetContext, targetTelemetry)
            val activeDatabaseProvider = ActiveDatabaseProvider(whatsAppDatabase, targetDatabase, targetContext)
            val targetPreferences =
                targetContext.getSharedPreferences(ActiveDatabaseProvider.PREFS_NAME, Context.MODE_PRIVATE)
            val messageDao = MessageDao(activeDatabaseProvider)
            val cacheManager = CacheManager(targetContext, activeDatabaseProvider)
            val liteModeManager =
                LiteModeManager(
                    targetContext,
                    FileExtractor(targetContext, RootManager()),
                    TextChatParser(),
                    LiteMediaManager(),
                    LiteDbWriter(targetDatabase),
                    targetDatabase,
                    targetTelemetry,
                )
            val analyticsRepository =
                AnalyticsRepository(
                    messageDao,
                    ChatDao(activeDatabaseProvider),
                    ContactDao(activeDatabaseProvider),
                    cacheManager,
                    targetDatabase,
                    activeDatabaseProvider,
                    liteModeManager,
                    FilterStateHolder(),
                    targetContext,
                    targetTelemetry,
                )

            try {
                val archiveId = UUID.randomUUID()
                val imageContents = byteArrayOf(1, 2, 3)
                val audioContents = byteArrayOf(4, 5, 6)
                val imagePath = ArchivePaths.localPathFor(archiveId, 1, "WhatsApp Images/photo.jpg")
                val audioPath = ArchivePaths.localPathFor(archiveId, 2, "WhatsApp Audio/voice.opus")

                sourceDatabase.getOrCreate().apply {
                    execSQL(
                        "INSERT INTO jid (_id, raw_string, server, user) VALUES (1, 'first@s.whatsapp.net', 's.whatsapp.net', 'first')",
                    )
                    execSQL(
                        "INSERT INTO jid (_id, raw_string, server, user) VALUES (2, 'second@s.whatsapp.net', 's.whatsapp.net', 'second')",
                    )
                    execSQL(
                        "INSERT INTO chat (_id, jid_row_id, import_key, subject) VALUES (20, 1, 'f3-first', 'First chat')",
                    )
                    execSQL(
                        "INSERT INTO chat (_id, jid_row_id, import_key, subject) VALUES (21, 2, 'f3-second', 'Second chat')",
                    )
                    execSQL(
                        "INSERT INTO message (_id, chat_row_id, timestamp, message_type, text_data) VALUES (?, ?, ?, 1, ?)",
                        arrayOf(30, 20, 1_700_000_000_000L, "Photo"),
                    )
                    execSQL(
                        "INSERT INTO message (_id, chat_row_id, timestamp, message_type, text_data) VALUES (?, ?, ?, 3, ?)",
                        arrayOf(31, 21, 1_700_000_001_000L, "Audio"),
                    )
                    execSQL(
                        "INSERT INTO message_media (message_row_id, file_path, mime_type, file_size) VALUES (?, ?, ?, ?)",
                        arrayOf(30, imagePath, "image/jpeg", 3),
                    )
                    execSQL(
                        "INSERT INTO message_media (message_row_id, file_path, mime_type, file_size) VALUES (?, ?, ?, ?)",
                        arrayOf(31, audioPath, "audio/ogg", 3),
                    )
                }

                val mediaVolume1 =
                    createMediaVolume(
                        workDirectory = workDirectory,
                        archiveId = archiveId,
                        index = 1,
                        entries =
                            mapOf(
                                "WhatsApp Images/photo.jpg" to imageContents,
                                "WhatsApp Documents/readme.txt" to byteArrayOf(7, 8, 9),
                            ),
                    )
                val mediaVolume2 =
                    createMediaVolume(
                        workDirectory = workDirectory,
                        archiveId = archiveId,
                        index = 2,
                        entries = mapOf("WhatsApp Audio/voice.opus" to audioContents),
                    )
                val snapshot =
                    LiteCoreExporter(sourceDatabase).export(
                        File(workDirectory, "core-snapshot"),
                    )
                val coreFile = File(workDirectory, "f3-core.chatstat")
                val manifest =
                    ArchiveManifest(
                        formatVersion = ArchiveHeader.CURRENT_FORMAT_VERSION,
                        archiveId = archiveId.toString(),
                        createdAtMs = 1L,
                        appVersionName = "instrumentation",
                        appVersionCode = 1,
                        source = ArchiveSource.LITE,
                        liteSchemaVersion = 1,
                        counts = snapshot.counts,
                        volumes =
                            listOf(
                                ArchiveVolumeInfo(ArchiveVolumeRole.CORE, 0, coreFile.name, 0L),
                                ArchiveVolumeInfo(
                                    ArchiveVolumeRole.MEDIA,
                                    1,
                                    mediaVolume1.name,
                                    mediaVolume1.length(),
                                    entries = 2,
                                ),
                                ArchiveVolumeInfo(
                                    ArchiveVolumeRole.MEDIA,
                                    2,
                                    mediaVolume2.name,
                                    mediaVolume2.length(),
                                    entries = 1,
                                ),
                            ),
                    )
                FileOutputStream(coreFile).use { output ->
                    ArchiveCoreBuilder(
                        sourceContext,
                        BadgeUnlockStore(sourceContext),
                        SenderColorOverrideStore(sourceContext),
                    ).write(
                        output = output,
                        header =
                            ArchiveHeader(
                                role = ArchiveVolumeRole.CORE,
                                volumeIndex = 0,
                                archiveId = archiveId,
                            ),
                        manifest = manifest,
                        snapshot = snapshot,
                    )
                }

                val coreInstaller =
                    ArchiveCoreInstaller(
                        context = targetContext,
                        liteDatabase = targetDatabase,
                        badgeUnlockStore = BadgeUnlockStore(targetContext),
                        senderColorOverrideStore = SenderColorOverrideStore(targetContext),
                        streamFactory = PlainArchiveStreamFactory,
                        pcArchiveTransferClient = PcArchiveTransferClient(),
                    )
                val mediaInstaller =
                    ArchiveMediaInstaller(targetContext, PlainArchiveStreamFactory, PcArchiveTransferClient())
                val additiveImporter =
                    ArchiveAdditiveImporter(
                        targetDatabase,
                        coreInstaller,
                        BadgeUnlockStore(targetContext),
                        SenderColorOverrideStore(targetContext),
                    )
                val importer =
                    ArchiveImporter(
                        targetContext,
                        coreInstaller,
                        additiveImporter,
                        mediaInstaller,
                        targetDatabase,
                        analyticsRepository,
                        PcArchiveTransferClient(),
                    )

                val incompleteGroup =
                    importer.scan(listOf(coreFile, mediaVolume1).map(Uri::fromFile)).single()
                val incompleteResult = importer.importGroup(incompleteGroup, replaceExistingLite = false)
                assertTrue(incompleteResult.coreImported)
                assertEquals(listOf(1), incompleteResult.importedMediaVolumeIndices)
                assertEquals(listOf(2), incompleteResult.missingMediaVolumeIndices)
                assertTrue(incompleteResult.liteModeReady)

                val completeGroup =
                    importer.scan(listOf(coreFile, mediaVolume1, mediaVolume2).map(Uri::fromFile)).single()
                val completeResult = importer.importGroup(completeGroup, replaceExistingLite = true)
                assertEquals(listOf(1, 2), completeResult.importedMediaVolumeIndices)
                assertTrue(completeResult.missingMediaVolumeIndices.isEmpty())

                val archiveRoot = File(targetContext.filesDir, "lite_media/lite_archive_$archiveId")
                val imageZip = File(archiveRoot, "media/1.zip")
                assertTrue(imageZip.isFile)
                ZipFile(imageZip).use { zip ->
                    val imageEntry = requireNotNull(zip.getEntry("WhatsApp Images/photo.jpg"))
                    assertArrayEquals(imageContents, zip.getInputStream(imageEntry).use { it.readBytes() })
                }

                val audioFile = File(File(targetContext.filesDir, "lite_media"), audioPath)
                assertTrue(
                    archiveRoot.walkTopDown().map { it.relativeTo(archiveRoot).invariantSeparatorsPath }.toList().toString(),
                    audioFile.isFile,
                )
                assertArrayEquals(audioContents, audioFile.readBytes())
                assertEquals(2L, scalarCount(targetDatabase.getOrCreate(), "SELECT COUNT(*) FROM chat"))
                assertEquals(2, analyticsRepository.getMediaFiles().size)
                assertEquals(imagePath, analyticsRepository.getMediaFiles(chatId = 20).single().filePath)
                assertEquals(
                    audioFile.absolutePath,
                    analyticsRepository.getMediaFiles(chatId = 21).single().filePath,
                )

                targetDatabase.close()
                assertEquals(2L, scalarCount(targetDatabase.getOrCreate(), "SELECT COUNT(*) FROM chat"))
                assertEquals(2, analyticsRepository.getMediaFiles().size)

                LiteDbWriter(targetDatabase).deleteChat(20)
                analyticsRepository.notifyLiteChatDeleted()

                assertTrue(archiveRoot.isDirectory)
                assertEquals(1L, scalarCount(targetDatabase.getOrCreate(), "SELECT COUNT(*) FROM chat"))
                assertEquals(audioFile.absolutePath, analyticsRepository.getMediaFiles().single().filePath)

                LiteDbWriter(targetDatabase).deleteChat(21)
                analyticsRepository.fullResetLiteMode()

                assertFalse(targetDatabase.hasChatData())
                assertFalse(archiveRoot.exists())
            } finally {
                sourceDatabase.close()
                targetDatabase.close()
                targetPreferences.edit().clear().commit()
                baseContext.deleteSharedPreferences("$preferencesPrefix-source_${ActiveDatabaseProvider.PREFS_NAME}")
                baseContext.deleteSharedPreferences("$preferencesPrefix-target_${ActiveDatabaseProvider.PREFS_NAME}")
                workDirectory.deleteRecursively()
            }
        }

    @Test
    fun cancellingDuringMediaRollsBackMediaAndLeavesCoreUnapplied() =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "archive_cancel_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())
            val preferencesPrefix = "archive_cancel_${UUID.randomUUID()}"

            val sourceContext =
                contextWithDirectories(
                    baseContext,
                    File(workDirectory, "source-files"),
                    File(workDirectory, "source-cache"),
                    "$preferencesPrefix-source",
                )
            val targetContext =
                contextWithDirectories(
                    baseContext,
                    File(workDirectory, "target-files"),
                    File(workDirectory, "target-cache"),
                    "$preferencesPrefix-target",
                )
            val sourceTelemetry = telemetryRepository(sourceContext)
            val targetTelemetry = telemetryRepository(targetContext)
            val sourceDatabase = LiteDatabase(sourceContext, sourceTelemetry)
            val targetDatabase = LiteDatabase(targetContext, targetTelemetry)
            val whatsAppDatabase = WhatsAppDatabase(targetContext, targetTelemetry)
            val activeDatabaseProvider = ActiveDatabaseProvider(whatsAppDatabase, targetDatabase, targetContext)
            val targetPreferences =
                targetContext.getSharedPreferences(ActiveDatabaseProvider.PREFS_NAME, Context.MODE_PRIVATE)
            val messageDao = MessageDao(activeDatabaseProvider)
            val cacheManager = CacheManager(targetContext, activeDatabaseProvider)
            val liteModeManager =
                LiteModeManager(
                    targetContext,
                    FileExtractor(targetContext, RootManager()),
                    TextChatParser(),
                    LiteMediaManager(),
                    LiteDbWriter(targetDatabase),
                    targetDatabase,
                    targetTelemetry,
                )
            val analyticsRepository =
                AnalyticsRepository(
                    messageDao,
                    ChatDao(activeDatabaseProvider),
                    ContactDao(activeDatabaseProvider),
                    cacheManager,
                    targetDatabase,
                    activeDatabaseProvider,
                    liteModeManager,
                    FilterStateHolder(),
                    targetContext,
                    targetTelemetry,
                )

            try {
                // Pre-populate target Lite DB with an existing chat to verify additive cancel preserves it.
                targetDatabase.getOrCreate().apply {
                    execSQL(
                        "INSERT INTO jid (_id, raw_string, server, user) " +
                            "VALUES (1, 'existing@s.whatsapp.net', 's.whatsapp.net', 'existing')",
                    )
                    execSQL(
                        "INSERT INTO chat (_id, jid_row_id, import_key, subject) VALUES (10, 1, 'existing-key', 'Existing chat')",
                    )
                    execSQL(
                        "INSERT INTO message (_id, chat_row_id, timestamp, message_type, text_data) " +
                            "VALUES (1, 10, 1700000000000, 0, 'Keep me')",
                    )
                }

                val archiveId = UUID.randomUUID()
                val imagePath = ArchivePaths.localPathFor(archiveId, 1, "WhatsApp Images/photo.jpg")
                val audioPath = ArchivePaths.localPathFor(archiveId, 2, "WhatsApp Audio/voice.opus")

                sourceDatabase.getOrCreate().apply {
                    execSQL(
                        "INSERT INTO jid (_id, raw_string, server, user) " +
                            "VALUES (1, 'incoming@s.whatsapp.net', 's.whatsapp.net', 'incoming')",
                    )
                    execSQL(
                        "INSERT INTO chat (_id, jid_row_id, import_key, subject) VALUES (20, 1, 'incoming-key', 'Incoming chat')",
                    )
                    execSQL(
                        "INSERT INTO message (_id, chat_row_id, timestamp, message_type, text_data) " +
                            "VALUES (30, 20, 1700000001000, 1, 'Photo')",
                    )
                    execSQL(
                        "INSERT INTO message (_id, chat_row_id, timestamp, message_type, text_data) " +
                            "VALUES (31, 20, 1700000002000, 3, 'Audio')",
                    )
                    execSQL(
                        "INSERT INTO message_media (message_row_id, file_path, mime_type, file_size) VALUES (?, ?, ?, ?)",
                        arrayOf(30, imagePath, "image/jpeg", 3),
                    )
                    execSQL(
                        "INSERT INTO message_media (message_row_id, file_path, mime_type, file_size) VALUES (?, ?, ?, ?)",
                        arrayOf(31, audioPath, "audio/ogg", 3),
                    )
                }

                val mediaVolume1 =
                    createMediaVolume(
                        workDirectory = workDirectory,
                        archiveId = archiveId,
                        index = 1,
                        entries = mapOf("WhatsApp Images/photo.jpg" to byteArrayOf(1, 2, 3)),
                    )
                val mediaVolume2 =
                    createMediaVolume(
                        workDirectory = workDirectory,
                        archiveId = archiveId,
                        index = 2,
                        entries = mapOf("WhatsApp Audio/voice.opus" to byteArrayOf(4, 5, 6)),
                    )
                val snapshot = LiteCoreExporter(sourceDatabase).export(File(workDirectory, "core-snapshot"))
                val coreFile = File(workDirectory, "cancel-core.chatstat")
                val manifest =
                    ArchiveManifest(
                        formatVersion = ArchiveHeader.CURRENT_FORMAT_VERSION,
                        archiveId = archiveId.toString(),
                        createdAtMs = 1L,
                        appVersionName = "instrumentation",
                        appVersionCode = 1,
                        source = ArchiveSource.LITE,
                        liteSchemaVersion = 1,
                        counts = snapshot.counts,
                        volumes =
                            listOf(
                                ArchiveVolumeInfo(ArchiveVolumeRole.CORE, 0, coreFile.name, 0L),
                                ArchiveVolumeInfo(ArchiveVolumeRole.MEDIA, 1, mediaVolume1.name, mediaVolume1.length(), entries = 1),
                                ArchiveVolumeInfo(ArchiveVolumeRole.MEDIA, 2, mediaVolume2.name, mediaVolume2.length(), entries = 1),
                            ),
                    )
                FileOutputStream(coreFile).use { output ->
                    ArchiveCoreBuilder(
                        sourceContext,
                        BadgeUnlockStore(sourceContext),
                        SenderColorOverrideStore(sourceContext),
                    ).write(
                        output = output,
                        header = ArchiveHeader(role = ArchiveVolumeRole.CORE, volumeIndex = 0, archiveId = archiveId),
                        manifest = manifest,
                        snapshot = snapshot,
                    )
                }

                val coreInstaller =
                    ArchiveCoreInstaller(
                        context = targetContext,
                        liteDatabase = targetDatabase,
                        badgeUnlockStore = BadgeUnlockStore(targetContext),
                        senderColorOverrideStore = SenderColorOverrideStore(targetContext),
                        streamFactory = PlainArchiveStreamFactory,
                        pcArchiveTransferClient = PcArchiveTransferClient(),
                    )
                val mediaInstaller =
                    ArchiveMediaInstaller(targetContext, PlainArchiveStreamFactory, PcArchiveTransferClient())
                val additiveImporter =
                    ArchiveAdditiveImporter(
                        targetDatabase,
                        coreInstaller,
                        BadgeUnlockStore(targetContext),
                        SenderColorOverrideStore(targetContext),
                    )
                val importer =
                    ArchiveImporter(
                        targetContext,
                        coreInstaller,
                        additiveImporter,
                        mediaInstaller,
                        targetDatabase,
                        analyticsRepository,
                        PcArchiveTransferClient(),
                    )

                val group = importer.scan(listOf(coreFile, mediaVolume1, mediaVolume2).map(Uri::fromFile)).single()
                var importJob: Job? = null
                importJob =
                    launch {
                        importer.importGroup(
                            group = group,
                            replaceExistingLite = false,
                            onProgress = { progress ->
                                if (progress.stage == ArchiveImportStage.MEDIA && progress.currentVolumeIndex == 2) {
                                    importJob?.cancel(CancellationException("Cancelled during media volume 2"))
                                }
                            },
                        )
                    }
                importJob.join()
                assertTrue(importJob.isCancelled)

                val archiveRoot = File(targetContext.filesDir, "lite_media/lite_archive_$archiveId")
                assertFalse(archiveRoot.exists())
                assertEquals(1L, scalarCount(targetDatabase.getOrCreate(), "SELECT COUNT(*) FROM chat"))
                assertEquals(1L, scalarCount(targetDatabase.getOrCreate(), "SELECT COUNT(*) FROM message"))
            } finally {
                sourceDatabase.close()
                targetDatabase.close()
                targetPreferences.edit().clear().commit()
                baseContext.deleteSharedPreferences("$preferencesPrefix-source_${ActiveDatabaseProvider.PREFS_NAME}")
                baseContext.deleteSharedPreferences("$preferencesPrefix-target_${ActiveDatabaseProvider.PREFS_NAME}")
                workDirectory.deleteRecursively()
            }
        }

    @Test
    fun selectiveImportFiltersChatsAndMediaTypesAndSkipsMessagesOnlyVolumes() =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "archive_selective_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())
            val preferencesPrefix = "archive_selective_${UUID.randomUUID()}"

            val sourceContext =
                contextWithDirectories(
                    baseContext,
                    File(workDirectory, "source-files"),
                    File(workDirectory, "source-cache"),
                    "$preferencesPrefix-source",
                )
            val targetContext =
                contextWithDirectories(
                    baseContext,
                    File(workDirectory, "target-files"),
                    File(workDirectory, "target-cache"),
                    "$preferencesPrefix-target",
                )
            val sourceTelemetry = telemetryRepository(sourceContext)
            val targetTelemetry = telemetryRepository(targetContext)
            val sourceDatabase = LiteDatabase(sourceContext, sourceTelemetry)
            val targetDatabase = LiteDatabase(targetContext, targetTelemetry)
            val whatsAppDatabase = WhatsAppDatabase(targetContext, targetTelemetry)
            val activeDatabaseProvider = ActiveDatabaseProvider(whatsAppDatabase, targetDatabase, targetContext)
            val targetPreferences =
                targetContext.getSharedPreferences(ActiveDatabaseProvider.PREFS_NAME, Context.MODE_PRIVATE)
            val messageDao = MessageDao(activeDatabaseProvider)
            val cacheManager = CacheManager(targetContext, activeDatabaseProvider)
            val liteModeManager =
                LiteModeManager(
                    targetContext,
                    FileExtractor(targetContext, RootManager()),
                    TextChatParser(),
                    LiteMediaManager(),
                    LiteDbWriter(targetDatabase),
                    targetDatabase,
                    targetTelemetry,
                )
            val analyticsRepository =
                AnalyticsRepository(
                    messageDao,
                    ChatDao(activeDatabaseProvider),
                    ContactDao(activeDatabaseProvider),
                    cacheManager,
                    targetDatabase,
                    activeDatabaseProvider,
                    liteModeManager,
                    FilterStateHolder(),
                    targetContext,
                    targetTelemetry,
                )

            try {
                val archiveId = UUID.randomUUID()
                val imagePath = ArchivePaths.localPathFor(archiveId, 1, "WhatsApp Images/photo.jpg")
                val audioPath = ArchivePaths.localPathFor(archiveId, 2, "WhatsApp Audio/voice.opus")
                val docPath = ArchivePaths.localPathFor(archiveId, 2, "WhatsApp Documents/doc.pdf")

                sourceDatabase.getOrCreate().apply {
                    execSQL(
                        "INSERT INTO jid (_id, raw_string, server, user) " +
                            "VALUES (1, 'kept@s.whatsapp.net', 's.whatsapp.net', 'kept')",
                    )
                    execSQL(
                        "INSERT INTO jid (_id, raw_string, server, user) " +
                            "VALUES (2, 'excluded@s.whatsapp.net', 's.whatsapp.net', 'excluded')",
                    )
                    execSQL(
                        "INSERT INTO chat (_id, jid_row_id, import_key, subject) VALUES (20, 1, 'kept-key', 'Kept chat')",
                    )
                    execSQL(
                        "INSERT INTO chat (_id, jid_row_id, import_key, subject) VALUES (21, 2, 'excl-key', 'Excluded chat')",
                    )
                    execSQL(
                        "INSERT INTO message (_id, chat_row_id, timestamp, message_type, text_data) " +
                            "VALUES (30, 20, 1700000001000, 1, 'Photo')",
                    )
                    execSQL(
                        "INSERT INTO message (_id, chat_row_id, timestamp, message_type, text_data) " +
                            "VALUES (31, 20, 1700000002000, 3, 'Audio')",
                    )
                    execSQL(
                        "INSERT INTO message (_id, chat_row_id, timestamp, message_type, text_data) " +
                            "VALUES (32, 21, 1700000003000, 9, 'Doc')",
                    )
                    execSQL(
                        "INSERT INTO message_media (message_row_id, file_path, mime_type, file_size) VALUES (?, ?, ?, ?)",
                        arrayOf(30, imagePath, "image/jpeg", 3),
                    )
                    execSQL(
                        "INSERT INTO message_media (message_row_id, file_path, mime_type, file_size) VALUES (?, ?, ?, ?)",
                        arrayOf(31, audioPath, "audio/ogg", 3),
                    )
                    execSQL(
                        "INSERT INTO message_media (message_row_id, file_path, mime_type, file_size) VALUES (?, ?, ?, ?)",
                        arrayOf(32, docPath, "application/pdf", 3),
                    )
                }

                val mediaVolume1 =
                    createMediaVolume(
                        workDirectory = workDirectory,
                        archiveId = archiveId,
                        index = 1,
                        entries = mapOf("WhatsApp Images/photo.jpg" to byteArrayOf(1, 2, 3)),
                    )
                val mediaVolume2 =
                    createMediaVolume(
                        workDirectory = workDirectory,
                        archiveId = archiveId,
                        index = 2,
                        entries =
                            mapOf(
                                "WhatsApp Audio/voice.opus" to byteArrayOf(4, 5, 6),
                                "WhatsApp Documents/doc.pdf" to byteArrayOf(7, 8, 9),
                            ),
                    )
                val snapshot = LiteCoreExporter(sourceDatabase).export(File(workDirectory, "core-snapshot"))
                val coreFile = File(workDirectory, "sel-core.chatstat")
                val manifest =
                    ArchiveManifest(
                        formatVersion = ArchiveHeader.CURRENT_FORMAT_VERSION,
                        archiveId = archiveId.toString(),
                        createdAtMs = 1L,
                        appVersionName = "instrumentation",
                        appVersionCode = 1,
                        source = ArchiveSource.LITE,
                        liteSchemaVersion = 1,
                        counts = snapshot.counts,
                        volumes =
                            listOf(
                                ArchiveVolumeInfo(ArchiveVolumeRole.CORE, 0, coreFile.name, 0L),
                                ArchiveVolumeInfo(ArchiveVolumeRole.MEDIA, 1, mediaVolume1.name, mediaVolume1.length(), entries = 1),
                                ArchiveVolumeInfo(ArchiveVolumeRole.MEDIA, 2, mediaVolume2.name, mediaVolume2.length(), entries = 2),
                            ),
                    )
                FileOutputStream(coreFile).use { output ->
                    ArchiveCoreBuilder(
                        sourceContext,
                        BadgeUnlockStore(sourceContext),
                        SenderColorOverrideStore(sourceContext),
                    ).write(
                        output = output,
                        header = ArchiveHeader(role = ArchiveVolumeRole.CORE, volumeIndex = 0, archiveId = archiveId),
                        manifest = manifest,
                        snapshot = snapshot,
                    )
                }

                val coreInstaller =
                    ArchiveCoreInstaller(
                        context = targetContext,
                        liteDatabase = targetDatabase,
                        badgeUnlockStore = BadgeUnlockStore(targetContext),
                        senderColorOverrideStore = SenderColorOverrideStore(targetContext),
                        streamFactory = PlainArchiveStreamFactory,
                        pcArchiveTransferClient = PcArchiveTransferClient(),
                    )
                val mediaInstaller =
                    ArchiveMediaInstaller(targetContext, PlainArchiveStreamFactory, PcArchiveTransferClient())
                val additiveImporter =
                    ArchiveAdditiveImporter(
                        targetDatabase,
                        coreInstaller,
                        BadgeUnlockStore(targetContext),
                        SenderColorOverrideStore(targetContext),
                    )
                val importer =
                    ArchiveImporter(
                        targetContext,
                        coreInstaller,
                        additiveImporter,
                        mediaInstaller,
                        targetDatabase,
                        analyticsRepository,
                        PcArchiveTransferClient(),
                    )

                val group = importer.scan(listOf(coreFile, mediaVolume1, mediaVolume2).map(Uri::fromFile)).single()
                val result =
                    importer.importGroup(
                        group = group,
                        replaceExistingLite = false,
                        selectionResolver = { prompt ->
                            assertEquals(2, prompt.chats.size)
                            ArchiveImportSelection(
                                selectedChatIds = setOf(20L),
                                mediaTypes = setOf(ArchiveMediaType.IMAGE),
                                conflictDecisions = emptyList(),
                            )
                        },
                    )
                assertTrue(result.coreImported)
                assertTrue(result.mediaFilteredByUser)
                assertEquals(listOf(1, 2), result.importedMediaVolumeIndices)
                assertTrue(result.missingMediaVolumeIndices.isEmpty())

                val archiveRoot = File(targetContext.filesDir, "lite_media/lite_archive_$archiveId")
                assertTrue(File(archiveRoot, "media/1.zip").isFile)
                assertFalse(File(archiveRoot, "media/2.zip").exists())
                assertFalse(File(archiveRoot, "files/WhatsApp Audio/voice.opus").exists())
                assertEquals(1L, scalarCount(targetDatabase.getOrCreate(), "SELECT COUNT(*) FROM chat"))
                assertEquals(2L, scalarCount(targetDatabase.getOrCreate(), "SELECT COUNT(*) FROM message"))
                assertEquals(imagePath, analyticsRepository.getMediaFiles().single().filePath)

                // Messages-only import skips all media volumes cleanly.
                val messagesOnlyArchiveId = UUID.randomUUID()
                val msgOnlyCore = File(workDirectory, "msg-only-core.chatstat")
                val msgOnlyManifest =
                    manifest.copy(
                        archiveId = messagesOnlyArchiveId.toString(),
                        volumes =
                            listOf(
                                ArchiveVolumeInfo(ArchiveVolumeRole.CORE, 0, msgOnlyCore.name, 0L),
                                ArchiveVolumeInfo(ArchiveVolumeRole.MEDIA, 1, "m1.chatstat", 10L, entries = 1),
                            ),
                    )
                FileOutputStream(msgOnlyCore).use { output ->
                    ArchiveCoreBuilder(
                        sourceContext,
                        BadgeUnlockStore(sourceContext),
                        SenderColorOverrideStore(sourceContext),
                    ).write(
                        output = output,
                        header = ArchiveHeader(role = ArchiveVolumeRole.CORE, volumeIndex = 0, archiveId = messagesOnlyArchiveId),
                        manifest = msgOnlyManifest,
                        snapshot = snapshot,
                    )
                }
                val m1 = createMediaVolume(workDirectory, messagesOnlyArchiveId, 1, mapOf("WhatsApp Images/a.jpg" to byteArrayOf(1)))
                val msgOnlyGroup = importer.scan(listOf(msgOnlyCore, m1).map(Uri::fromFile)).single()
                val msgOnlyResult =
                    importer.importGroup(
                        group = msgOnlyGroup,
                        replaceExistingLite = false,
                        selectionResolver = { prompt ->
                            ArchiveImportSelection(
                                selectedChatIds = setOf(21L),
                                mediaTypes = emptySet(),
                                conflictDecisions = emptyList(),
                            )
                        },
                    )
                assertTrue(msgOnlyResult.coreImported)
                assertEquals(listOf(1), msgOnlyResult.skippedMediaVolumeIndices)
                assertTrue(msgOnlyResult.missingMediaVolumeIndices.isEmpty())
                assertFalse(File(targetContext.filesDir, "lite_media/lite_archive_$messagesOnlyArchiveId").exists())
            } finally {
                sourceDatabase.close()
                targetDatabase.close()
                targetPreferences.edit().clear().commit()
                baseContext.deleteSharedPreferences("$preferencesPrefix-source_${ActiveDatabaseProvider.PREFS_NAME}")
                baseContext.deleteSharedPreferences("$preferencesPrefix-target_${ActiveDatabaseProvider.PREFS_NAME}")
                workDirectory.deleteRecursively()
            }
        }

    private fun createMediaVolume(
        workDirectory: File,
        archiveId: UUID,
        index: Int,
        entries: Map<String, ByteArray>,
    ): File {
        val file = File(workDirectory, "media-$index.chatstat")
        val header =
            ArchiveHeader(
                role = ArchiveVolumeRole.MEDIA,
                volumeIndex = index,
                archiveId = archiveId,
            )
        FileOutputStream(file).use { output ->
            header.writeTo(output)
            ZipOutputStream(output).use { zip ->
                entries.forEach { (entryName, contents) ->
                    zip.putNextEntry(ZipEntry(entryName))
                    zip.write(contents)
                    zip.closeEntry()
                }
            }
        }
        return file
    }

    private fun contextWithDirectories(
        context: Context,
        filesDirectory: File,
        cacheDirectory: File,
        sharedPreferencesPrefix: String,
    ): Context {
        check(filesDirectory.mkdirs())
        check(cacheDirectory.mkdirs())
        return object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this

            override fun getFilesDir(): File = filesDirectory

            override fun getCacheDir(): File = cacheDirectory

            override fun getFileStreamPath(name: String): File = File(filesDirectory, name)

            override fun getSharedPreferences(
                name: String,
                mode: Int,
            ) = context.getSharedPreferences("${sharedPreferencesPrefix}_$name", mode)
        }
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
}
