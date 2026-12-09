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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ArchiveAdditiveImporterTest {
    @Test
    fun importsIntoEmptyLiteWithReliableRootIds() =
        withFixture { fixture ->
            val core = fixture.createCore("first", ArchiveSource.ROOT, this::populateFirstArchive)
            fixture.additive.importWithDecisions(volumeDocument(core))

            val database = fixture.targetDatabase.getOrCreate()
            assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM chat"))
            assertEquals(2L, scalar(database, "SELECT COUNT(*) FROM message WHERE root_id_reliable = 1"))
            assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM lite_archive WHERE core_imported_at IS NOT NULL"))
            assertEquals(1L, scalar(fixture.targetDatabase.getWaDb(), "SELECT COUNT(*) FROM wa_contacts"))
            assertEquals(0, fixture.stagingDirectories().size)
        }

    @Test
    fun mergesSecondArchiveWithoutDuplicatesAndKeepsExistingData() =
        withFixture { fixture ->
            fixture.additive.importWithDecisions(
                volumeDocument(fixture.createCore("first", ArchiveSource.ROOT, this::populateFirstArchive)),
            )
            File(fixture.targetContext.filesDir, "avatars/alice.jpg").apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(9))
            }

            val second = fixture.createCore("second", ArchiveSource.ROOT, this::populateSecondArchive)
            val plan = fixture.additive.prepareAndPlan(volumeDocument(second))
            val alicePlan = plan.chats.single { it.subject == "Alice chat" }
            val bobPlan = plan.chats.single { it.subject == "Bob chat" }
            assertEquals(ArchiveChatDefault.SKIP, alicePlan.default)
            assertEquals(1, alicePlan.candidates.size)
            assertEquals(ArchiveChatDefault.ADD, bobPlan.default)

            val existingAliceId =
                scalar(fixture.targetDatabase.getOrCreate(), "SELECT _id FROM chat WHERE import_key = 'rootjid:alice'")
            fixture.additive.commit(
                plan,
                listOf(
                    ArchiveChatDecision(alicePlan.incomingChatId, ArchiveChatAction.MERGE, existingChatId = existingAliceId),
                    ArchiveChatDecision(bobPlan.incomingChatId, ArchiveChatAction.ADD),
                ),
            )

            val database = fixture.targetDatabase.getOrCreate()
            assertEquals(2L, scalar(database, "SELECT COUNT(*) FROM chat"))
            assertEquals(3L, scalar(database, "SELECT COUNT(*) FROM message WHERE chat_row_id = $existingAliceId"))
            assertEquals(4L, scalar(database, "SELECT COUNT(*) FROM message"))
            assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM message_media WHERE file_path = 'old.jpg'"))
            assertEquals(2L, scalar(database, "SELECT COUNT(*) FROM lite_archive WHERE core_imported_at IS NOT NULL"))
            val contacts = fixture.targetDatabase.getWaDb()
            assertEquals(2L, scalar(contacts, "SELECT COUNT(*) FROM wa_contacts"))
            assertEquals(1L, scalar(contacts, "SELECT COUNT(*) FROM wa_contacts WHERE display_name = 'Alice Two'"))
            assertTrue(File(fixture.targetContext.filesDir, "avatars/alice.jpg").readBytes().contentEquals(byteArrayOf(9)))
            assertTrue(File(fixture.targetContext.filesDir, "avatars/bob.jpg").readBytes().contentEquals(byteArrayOf(3)))
            assertEquals(0, fixture.stagingDirectories().size)
        }

    @Test
    fun concurrentLiteWriteAbortsAndLeavesLiteIntact() =
        withFixture { fixture ->
            fixture.additive.importWithDecisions(
                volumeDocument(fixture.createCore("first", ArchiveSource.ROOT, this::populateFirstArchive)),
            )
            val second = fixture.createCore("second", ArchiveSource.ROOT, this::populateSecondArchive)
            val plan = fixture.additive.prepareAndPlan(volumeDocument(second))

            val aliceChatId = scalar(fixture.targetDatabase.getOrCreate(), "SELECT _id FROM chat LIMIT 1")
            fixture.targetDatabase.getOrCreate().execSQL(
                "INSERT INTO message (chat_row_id, timestamp, key_id, from_me) VALUES ($aliceChatId, 5000, 'live-write', 1)",
            )

            try {
                fixture.additive.commit(plan, plan.chats.map { it.defaultDecision() })
                fail("Expected ArchiveLiteChangedException")
            } catch (_: ArchiveLiteChangedException) {
            }

            val database = fixture.targetDatabase.getOrCreate()
            assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM chat"))
            assertEquals(3L, scalar(database, "SELECT COUNT(*) FROM message"))
            assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM lite_archive"))
            assertEquals(0, fixture.stagingDirectories().size)
        }

    @Test
    fun resolverReceivesDescribedConflictsAndItsChoicesAreApplied() =
        withFixture { fixture ->
            fixture.additive.importWithDecisions(
                volumeDocument(fixture.createCore("first", ArchiveSource.ROOT, this::populateFirstArchive)),
            )
            val second = fixture.createCore("second", ArchiveSource.ROOT, this::populateSecondArchive)
            var prompt: ArchiveImportPrompt? = null

            fixture.additive.importWithDecisions(
                volumeDocument(second),
                resolver = { received ->
                    prompt = received
                    received.conflicts.map { conflict ->
                        ArchiveImportChatDecision(
                            incomingChatId = conflict.incomingChatId,
                            action = ArchiveImportChatAction.MERGE,
                            targetChatId = conflict.candidates.single().chatId,
                        )
                    }
                },
            )

            val received = requireNotNull(prompt)
            assertEquals(1, received.newChatCount)
            val conflict = received.conflicts.single()
            assertEquals("Alice chat", conflict.title)
            assertEquals(3L, conflict.messageCount)
            assertEquals(ArchiveImportChatAction.SKIP, conflict.defaultAction)
            assertEquals(2L, conflict.candidates.single().messageCount)
            assertTrue(conflict.candidates.single().hasSharedMessages)

            val database = fixture.targetDatabase.getOrCreate()
            assertEquals(2L, scalar(database, "SELECT COUNT(*) FROM chat"))
            assertEquals(4L, scalar(database, "SELECT COUNT(*) FROM message"))
            assertEquals(0, fixture.stagingDirectories().size)
        }

    @Test
    fun cancellingTheChoiceLeavesLiteUntouchedAndCleansStaging() =
        withFixture { fixture ->
            fixture.additive.importWithDecisions(
                volumeDocument(fixture.createCore("first", ArchiveSource.ROOT, this::populateFirstArchive)),
            )
            val second = fixture.createCore("second", ArchiveSource.ROOT, this::populateSecondArchive)

            try {
                fixture.additive.importWithDecisions(volumeDocument(second), resolver = { null })
                fail("Expected ArchiveImportCancelledException")
            } catch (_: ArchiveImportCancelledException) {
            }

            val database = fixture.targetDatabase.getOrCreate()
            assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM chat"))
            assertEquals(2L, scalar(database, "SELECT COUNT(*) FROM message"))
            assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM lite_archive"))
            assertEquals(0, fixture.stagingDirectories().size)
        }

    @Test
    fun conflictsWithoutAResolverStopBeforeAnyChange() =
        withFixture { fixture ->
            fixture.additive.importWithDecisions(
                volumeDocument(fixture.createCore("first", ArchiveSource.ROOT, this::populateFirstArchive)),
            )
            val second = fixture.createCore("second", ArchiveSource.ROOT, this::populateSecondArchive)

            try {
                fixture.additive.importWithDecisions(volumeDocument(second))
                fail("Expected ArchiveReplacementConfirmationRequired")
            } catch (_: ArchiveReplacementConfirmationRequired) {
            }

            assertEquals(1L, scalar(fixture.targetDatabase.getOrCreate(), "SELECT COUNT(*) FROM chat"))
            assertEquals(0, fixture.stagingDirectories().size)
        }

    private fun populateFirstArchive(source: LiteDatabase) {
        source.getOrCreate().apply {
            execSQL("INSERT INTO jid (_id, raw_string, server, user) VALUES (1, 'alice@s.whatsapp.net', 's.whatsapp.net', 'alice')")
            execSQL("INSERT INTO chat (_id, jid_row_id, import_key, subject) VALUES (20, 1, 'rootjid:alice', 'Alice chat')")
            execSQL("INSERT INTO message (_id, chat_row_id, timestamp, key_id, from_me) VALUES (30, 20, 1000, 'k1', 1)")
            execSQL("INSERT INTO message (_id, chat_row_id, timestamp, key_id, from_me) VALUES (31, 20, 2000, 'k2', 0)")
            execSQL("INSERT INTO message_media (message_row_id, file_path) VALUES (30, 'old.jpg')")
        }
        source.getWaDb().execSQL("INSERT INTO wa_contacts (jid, display_name) VALUES ('alice@s.whatsapp.net', 'Alice')")
    }

    private fun populateSecondArchive(source: LiteDatabase) {
        source.getOrCreate().apply {
            execSQL("INSERT INTO jid (_id, raw_string, server, user) VALUES (1, 'alice@s.whatsapp.net', 's.whatsapp.net', 'alice')")
            execSQL("INSERT INTO jid (_id, raw_string, server, user) VALUES (2, 'bob@s.whatsapp.net', 's.whatsapp.net', 'bob')")
            execSQL("INSERT INTO chat (_id, jid_row_id, import_key, subject) VALUES (20, 1, 'rootjid:alice', 'Alice chat')")
            execSQL("INSERT INTO chat (_id, jid_row_id, import_key, subject) VALUES (21, 2, 'rootjid:bob', 'Bob chat')")
            execSQL("INSERT INTO message (_id, chat_row_id, timestamp, key_id, from_me) VALUES (30, 20, 1000, 'k1', 1)")
            execSQL("INSERT INTO message (_id, chat_row_id, timestamp, key_id, from_me) VALUES (31, 20, 2000, 'k2', 0)")
            execSQL("INSERT INTO message (_id, chat_row_id, timestamp, key_id, from_me) VALUES (32, 20, 3000, 'k3', 1)")
            execSQL("INSERT INTO message (_id, chat_row_id, timestamp, key_id, from_me) VALUES (40, 21, 4000, 'b1', 1)")
        }
        source.getWaDb().apply {
            execSQL("INSERT INTO wa_contacts (jid, display_name) VALUES ('alice@s.whatsapp.net', 'Alice Two')")
            execSQL("INSERT INTO wa_contacts (jid, display_name) VALUES ('bob@s.whatsapp.net', 'Bob')")
        }
        File(source.filesDir, "avatars").apply {
            mkdirs()
            File(this, "alice.jpg").writeBytes(byteArrayOf(1, 2))
            File(this, "bob.jpg").writeBytes(byteArrayOf(3))
        }
    }

    private fun withFixture(block: suspend (Fixture) -> Unit) =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "archive_additive_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())
            val targetContext = contextWithFilesDir(baseContext, File(workDirectory, "target-files"))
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
            val fixture =
                Fixture(
                    baseContext = baseContext,
                    workDirectory = workDirectory,
                    targetContext = targetContext,
                    targetDatabase = targetDatabase,
                    telemetryRepository = telemetryRepository,
                    additive = ArchiveAdditiveImporter(targetDatabase, installer, badges, senderColors),
                )
            try {
                block(fixture)
            } finally {
                targetDatabase.close()
                badges.replace(isLiteMode = false, originalRootBadges)
                badges.replace(isLiteMode = true, originalLiteBadges)
                senderColors.replace(originalSenderColors)
                workDirectory.deleteRecursively()
            }
        }

    private class Fixture(
        val baseContext: Context,
        val workDirectory: File,
        val targetContext: Context,
        val targetDatabase: LiteDatabase,
        val telemetryRepository: TelemetryRepository,
        val additive: ArchiveAdditiveImporter,
    ) {
        fun stagingDirectories(): List<File> =
            targetContext.filesDir.listFiles { file -> file.name.startsWith(".chatstat-core-import-") }.orEmpty().toList()

        suspend fun createCore(
            name: String,
            source: ArchiveSource,
            populate: (LiteDatabase) -> Unit,
        ): File {
            val directory = File(workDirectory, name)
            assertTrue(directory.mkdirs())
            val sourceContext =
                object : ContextWrapper(baseContext) {
                    private val filesDirectory = File(directory, "source-files").also { check(it.mkdirs()) }

                    override fun getApplicationContext(): Context = this

                    override fun getFilesDir(): File = filesDirectory

                    override fun getFileStreamPath(name: String): File = File(filesDir, name)
                }
            val sourceDatabase = LiteDatabase(sourceContext, telemetryRepository)
            try {
                populate(sourceDatabase)
                val snapshot = LiteCoreExporter(sourceDatabase).export(File(directory, "core-snapshot"))
                val archiveId = UUID.randomUUID()
                val manifest =
                    ArchiveManifest(
                        formatVersion = ArchiveHeader.CURRENT_FORMAT_VERSION,
                        archiveId = archiveId.toString(),
                        createdAtMs = 1_000L + directory.name.length,
                        appVersionName = "test",
                        appVersionCode = 1,
                        source = source,
                        liteSchemaVersion = 1,
                        counts = ArchiveCounts(chats = 0, messages = 0, mediaFiles = 0),
                        volumes = listOf(ArchiveVolumeInfo(ArchiveVolumeRole.CORE, 0, "core.chatstat", 0L)),
                    )
                val archiveFile = File(directory, "core.chatstat")
                FileOutputStream(archiveFile).use { output ->
                    ArchiveCoreBuilder(sourceContext, BadgeUnlockStore(sourceContext), SenderColorOverrideStore(sourceContext)).write(
                        output = output,
                        header = ArchiveHeader(role = ArchiveVolumeRole.CORE, volumeIndex = 0, archiveId = archiveId),
                        manifest = manifest,
                        snapshot = snapshot,
                    )
                }
                return archiveFile
            } finally {
                sourceDatabase.close()
            }
        }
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

    private fun telemetryRepository(context: Context): TelemetryRepository {
        val preferences = TelemetryPrefsStore(context)
        return TelemetryRepository(
            context,
            preferences,
            InstallationIdRepository(context, preferences),
        )
    }

    private fun scalar(
        database: SQLiteDatabase,
        query: String,
    ): Long =
        database.rawQuery(query, null).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getLong(0)
        }
}
