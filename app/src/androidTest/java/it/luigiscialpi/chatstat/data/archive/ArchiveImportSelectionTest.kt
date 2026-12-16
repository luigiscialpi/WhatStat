package it.luigiscialpi.chatstat.data.archive

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.luigiscialpi.chatstat.data.lite.LiteDatabase
import it.luigiscialpi.chatstat.data.lite.LiteSchema
import it.luigiscialpi.chatstat.telemetry.InstallationIdRepository
import it.luigiscialpi.chatstat.telemetry.TelemetryPrefsStore
import it.luigiscialpi.chatstat.telemetry.TelemetryRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ArchiveImportSelectionTest {
    @Test
    fun catalogCountsDistinctMediaBytesAndSelectorClearsExcludedPaths() =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "archive_selection_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())
            val filesDir = File(workDirectory, "files").apply { mkdirs() }
            val cacheDir = File(workDirectory, "cache").apply { mkdirs() }
            val prefix = "archive_selection_${UUID.randomUUID()}"
            val context =
                object : ContextWrapper(baseContext) {
                    override fun getApplicationContext(): Context = this

                    override fun getFilesDir(): File = filesDir

                    override fun getCacheDir(): File = cacheDir

                    override fun getSharedPreferences(
                        name: String,
                        mode: Int,
                    ) = baseContext.getSharedPreferences("${prefix}_$name", mode)
                }

            val telemetryPrefs = TelemetryPrefsStore(context)
            val telemetry = TelemetryRepository(context, telemetryPrefs, InstallationIdRepository(context, telemetryPrefs))
            val liteDatabase = LiteDatabase(context, telemetry)
            val archiveId = UUID.randomUUID()
            val otherArchiveId = UUID.randomUUID()
            val msgstoreDb = File(workDirectory, "staged_msgstore.db")
            val waDb = File(workDirectory, "staged_wa.db")

            try {
                SQLiteDatabase.openOrCreateDatabase(waDb, null).use { db ->
                    db.execSQL(
                        "CREATE TABLE wa_contacts (_id INTEGER PRIMARY KEY, jid TEXT UNIQUE, " +
                            "display_name TEXT, given_name TEXT, number TEXT)",
                    )
                    db.execSQL("INSERT INTO wa_contacts (jid, display_name) VALUES ('a@s.whatsapp.net', 'Alice')")
                }
                val sharedImgPath = ArchivePaths.localPathFor(archiveId, 1, "WhatsApp Images/a+b%.jpg")
                val videoPath = ArchivePaths.localPathFor(archiveId, 2, "WhatsApp Video/clip.mp4")
                val addonAudioPath = ArchivePaths.localPathFor(archiveId, 2, "WhatsApp Audio/voice.opus")
                val foreignPath = ArchivePaths.localPathFor(otherArchiveId, 1, "WhatsApp Images/foreign.jpg")

                SQLiteDatabase.openOrCreateDatabase(msgstoreDb, null).use { db ->
                    LiteSchema.create(db)
                    db.execSQL("INSERT INTO jid (_id, raw_string) VALUES (1, 'a@s.whatsapp.net')")
                    db.execSQL("INSERT INTO jid (_id, raw_string) VALUES (2, 'b@s.whatsapp.net')")
                    db.execSQL("INSERT INTO chat (_id, jid_row_id, subject) VALUES (10, 1, NULL)")
                    db.execSQL("INSERT INTO chat (_id, jid_row_id, subject) VALUES (20, 2, 'Bob')")
                    db.execSQL("INSERT INTO message (_id, chat_row_id, timestamp, message_type) VALUES (100, 10, 1000, 1)")
                    db.execSQL("INSERT INTO message (_id, chat_row_id, timestamp, message_type) VALUES (101, 10, 2000, 1)")
                    db.execSQL("INSERT INTO message (_id, chat_row_id, timestamp, message_type) VALUES (102, 10, 3000, 3)")
                    db.execSQL("INSERT INTO message (_id, chat_row_id, timestamp, message_type) VALUES (103, 10, 4000, 1)")
                    db.execSQL("INSERT INTO message (_id, chat_row_id, timestamp, message_type) VALUES (200, 20, 5000, 2)")

                    // Two rows sharing the same image path -> count=2, bytes=500 (deduplicated).
                    db.execSQL(
                        "INSERT INTO message_media (message_row_id, file_path, mime_type, file_size) VALUES (100, ?, 'image/jpeg', 500)",
                        arrayOf(sharedImgPath),
                    )
                    db.execSQL(
                        "INSERT INTO message_media (message_row_id, file_path, mime_type, file_size) VALUES (101, ?, 'image/jpeg', 500)",
                        arrayOf(sharedImgPath),
                    )
                    db.execSQL(
                        "INSERT INTO message_media (message_row_id, file_path, mime_type, file_size) VALUES (103, ?, 'image/jpeg', 999)",
                        arrayOf(foreignPath),
                    )
                    db.execSQL(
                        "INSERT INTO message_media (message_row_id, file_path, mime_type, file_size) VALUES (200, ?, 'video/mp4', 1200)",
                        arrayOf(videoPath),
                    )
                    db.execSQL(
                        "INSERT INTO addon_message_media " +
                            "(_id, message_row_id, addon_message_index, chat_row_id, file_path, mime_type, file_size) " +
                            "VALUES (1, 102, 0, 10, ?, 'audio/ogg', 300)",
                        arrayOf(addonAudioPath),
                    )
                }

                val core =
                    PreparedArchiveCore(
                        stagingRoot = workDirectory,
                        msgstoreDb = msgstoreDb,
                        waDb = waDb,
                        stagedAvatars = null,
                        manifest =
                            ArchiveManifest(
                                formatVersion = ArchiveHeader.CURRENT_FORMAT_VERSION,
                                archiveId = archiveId.toString(),
                                createdAtMs = 1L,
                                appVersionName = "test",
                                appVersionCode = 1,
                                source = ArchiveSource.LITE,
                                liteSchemaVersion = 1,
                                counts = ArchiveCounts(2, 5, 4),
                                volumes = emptyList(),
                            ),
                        badges =
                            ArchivedBadgeUnlocks(
                                root = ArchivedBadgeUnlockState(false, emptySet()),
                                lite = ArchivedBadgeUnlockState(false, emptySet()),
                            ),
                        senderColors = ArchivedSenderColorOverrides(emptyMap()),
                    )
                val plan =
                    ArchiveAdditivePlan(
                        prepared = core,
                        liveMsgstoreDb = File(workDirectory, "live_msgstore.db"),
                        liveWaDb = File(workDirectory, "live_wa.db"),
                        liveFingerprint = ArchiveLiteFingerprint(emptyList()),
                        chats =
                            listOf(
                                ArchiveChatMergePlan(10L, "Alice", emptyList(), ArchiveChatDefault.ADD),
                                ArchiveChatMergePlan(20L, "Bob", emptyList(), ArchiveChatDefault.ADD),
                            ),
                    )

                val prompt = ArchiveImportCatalog.buildPrompt(plan, archiveId, hasMediaVolumes = true, conflicts = emptyList())
                assertEquals(2, prompt.chats.size)
                val alice = prompt.chats.first { it.incomingChatId == 10L }
                assertEquals("Alice", alice.title)
                assertEquals(ArchiveImportMediaStat(2, 500L), alice.mediaStats[ArchiveMediaType.IMAGE])
                assertEquals(ArchiveImportMediaStat(1, 300L), alice.mediaStats[ArchiveMediaType.AUDIO])

                val filter =
                    ArchiveImportMediaSelector.apply(
                        msgstoreDb = msgstoreDb,
                        archiveId = archiveId,
                        acceptedChatIds = setOf(10L),
                        allowedMediaTypes = setOf(ArchiveMediaType.IMAGE),
                    )
                assertEquals(setOf("WhatsApp Images/a+b%.jpg"), filter.allowedEntryNames)
                assertEquals(500L, filter.estimatedBytes)

                SQLiteDatabase.openDatabase(msgstoreDb.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    db.rawQuery("SELECT file_path FROM addon_message_media WHERE _id = 1", null).use { c ->
                        assertTrue(c.moveToFirst())
                        assertEquals("", c.getString(0))
                    }
                    db.rawQuery("SELECT file_path FROM message_media WHERE message_row_id = 103", null).use { c ->
                        assertTrue(c.moveToFirst())
                        assertEquals(foreignPath, c.getString(0))
                    }
                }
            } finally {
                liteDatabase.close()
                workDirectory.deleteRecursively()
            }
        }
}
