package it.luigiscialpi.chatstat.data.lite

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.luigiscialpi.chatstat.data.archive.ArchiveMergeSchema
import it.luigiscialpi.chatstat.data.archive.ArchivePaths
import it.luigiscialpi.chatstat.data.preferences.SenderColorOverrideStore
import it.luigiscialpi.chatstat.telemetry.InstallationIdRepository
import it.luigiscialpi.chatstat.telemetry.TelemetryPrefsStore
import it.luigiscialpi.chatstat.telemetry.TelemetryRepository
import it.luigiscialpi.chatstat.ui.theme.senderColorOverrideKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
class LiteChatDeleteTest {
    @Test
    fun deleteChatRemovesAllRowsContactsAvatarsColorsAndLiteChatMedia() =
        withFixture { fixture ->
            val db = fixture.liteDatabase.getOrCreate()
            val waDb = fixture.liteDatabase.getWaDb()
            ArchiveMergeSchema.migrate(db)

            val jidA = "alice@s.whatsapp.net"
            val jidB = "bob@s.whatsapp.net"
            val lidA = "1001@lid"
            val sharedSender = "shared@s.whatsapp.net"

            db.execSQL(
                "INSERT INTO jid (_id, raw_string, server, user) VALUES (1, ?, 's.whatsapp.net', 'Alice')",
                arrayOf(jidA),
            )
            db.execSQL(
                "INSERT INTO jid (_id, raw_string, server, user) VALUES (2, ?, 's.whatsapp.net', 'Bob')",
                arrayOf(jidB),
            )
            db.execSQL(
                "INSERT INTO jid (_id, raw_string, server, user) VALUES (3, ?, 'lid', '1001')",
                arrayOf(lidA),
            )
            db.execSQL(
                "INSERT INTO jid (_id, raw_string, server, user) VALUES (4, ?, 's.whatsapp.net', 'Shared')",
                arrayOf(sharedSender),
            )
            db.execSQL("INSERT INTO jid_map (lid_row_id, jid_row_id) VALUES (3, 1)")

            waDb.execSQL("INSERT INTO wa_contacts (jid, display_name) VALUES (?, 'Alice')", arrayOf(jidA))
            waDb.execSQL("INSERT INTO wa_contacts (jid, display_name) VALUES (?, 'Bob')", arrayOf(jidB))
            waDb.execSQL("INSERT INTO wa_contacts (jid, display_name) VALUES (?, 'Shared')", arrayOf(sharedSender))

            db.execSQL("INSERT INTO chat (_id, jid_row_id, import_key, subject, group_type) VALUES (10, 1, 'k10', 'Alice', 0)")
            db.execSQL("INSERT INTO chat (_id, jid_row_id, import_key, subject, group_type) VALUES (20, 2, 'k20', 'Bob', 0)")
            db.execSQL("INSERT INTO lite_chat_metadata (chat_id, import_timestamp) VALUES (10, 1000)")
            db.execSQL("INSERT INTO lite_chat_metadata (chat_id, import_timestamp) VALUES (20, 2000)")

            db.execSQL(
                "INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp, message_type, text_data) " +
                    "VALUES (101, 10, 0, 4, 1000, 1, 'hi')",
            )
            db.execSQL(
                "INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp, message_type, text_data) " +
                    "VALUES (102, 10, 0, 1, 1001, 7, 'sys')",
            )
            db.execSQL(
                "INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp, message_type, text_data) " +
                    "VALUES (201, 20, 0, 4, 2000, 0, 'yo')",
            )

            val liteChatFolder = File(fixture.mediaRoot, "lite_chat_10").apply { mkdirs() }
            File(liteChatFolder, "img.jpg").writeBytes(byteArrayOf(1, 2, 3))
            db.execSQL("INSERT INTO message_media (message_row_id, file_path) VALUES (101, 'lite_chat_10/img.jpg')")
            db.execSQL(
                "INSERT INTO addon_message_media (message_row_id, addon_message_index, file_path) " +
                    "VALUES (101, 0, 'lite_chat_10/img.jpg')",
            )
            db.execSQL("INSERT INTO message_system (message_row_id, action_type) VALUES (102, 1)")
            db.execSQL("INSERT INTO message_system_chat_participant (message_row_id, user_jid_row_id) VALUES (102, 1)")
            db.execSQL("INSERT INTO message_system_value_change (message_row_id, old_data, new_data) VALUES (102, 'a', 'b')")

            db.execSQL("INSERT INTO call_log (_id, jid_row_id, from_me, timestamp) VALUES (501, 1, 0, 1000)")
            db.execSQL("INSERT INTO call_log_participant_v3 (_id, call_log_row_id, jid_row_id, call_result) VALUES (601, 501, 1, 5)")
            db.execSQL("INSERT INTO lite_call_metadata (call_id, chat_id) VALUES (501, 10)")

            val avatarDir = File(fixture.filesDirectory, "avatars").apply { mkdirs() }
            val meAvatar = File(avatarDir, "me.jpg").apply { writeBytes(byteArrayOf(9)) }
            val aliceAvatar = File(avatarDir, "$jidA.jpg").apply { writeBytes(byteArrayOf(8)) }
            val bobAvatar = File(avatarDir, "$jidB.jpg").apply { writeBytes(byteArrayOf(7)) }

            fixture.senderColorOverrideStore.setOverride(senderColorOverrideKey(10L, jidA), 0xFF112233.toInt())
            fixture.senderColorOverrideStore.setOverride(senderColorOverrideKey(20L, jidB), 0xFF445566.toInt())

            fixture.writer.deleteChat(10L)

            assertEquals(0L, count(db, "SELECT COUNT(*) FROM chat WHERE _id = 10"))
            assertEquals(0L, count(db, "SELECT COUNT(*) FROM lite_chat_metadata WHERE chat_id = 10"))
            assertEquals(0L, count(db, "SELECT COUNT(*) FROM message WHERE chat_row_id = 10"))
            assertEquals(0L, count(db, "SELECT COUNT(*) FROM message_media WHERE message_row_id = 101"))
            assertEquals(0L, count(db, "SELECT COUNT(*) FROM addon_message_media WHERE message_row_id = 101"))
            assertEquals(0L, count(db, "SELECT COUNT(*) FROM message_system WHERE message_row_id = 102"))
            assertEquals(0L, count(db, "SELECT COUNT(*) FROM message_system_chat_participant WHERE message_row_id = 102"))
            assertEquals(0L, count(db, "SELECT COUNT(*) FROM message_system_value_change WHERE message_row_id = 102"))
            assertEquals(0L, count(db, "SELECT COUNT(*) FROM call_log WHERE _id = 501"))
            assertEquals(0L, count(db, "SELECT COUNT(*) FROM call_log_participant_v3 WHERE _id = 601"))
            assertEquals(0L, count(db, "SELECT COUNT(*) FROM lite_call_metadata WHERE chat_id = 10"))
            assertEquals(0L, count(db, "SELECT COUNT(*) FROM jid WHERE raw_string IN (?, ?)", arrayOf(jidA, lidA)))
            assertEquals(0L, count(db, "SELECT COUNT(*) FROM jid_map"))
            assertEquals(1L, count(db, "SELECT COUNT(*) FROM jid WHERE raw_string = ?", arrayOf(sharedSender)))
            assertEquals(0L, count(waDb, "SELECT COUNT(*) FROM wa_contacts WHERE jid = ?", arrayOf(jidA)))
            assertEquals(1L, count(waDb, "SELECT COUNT(*) FROM wa_contacts WHERE jid = ?", arrayOf(jidB)))
            assertEquals(1L, count(waDb, "SELECT COUNT(*) FROM wa_contacts WHERE jid = ?", arrayOf(sharedSender)))

            assertTrue(meAvatar.isFile)
            assertFalse(aliceAvatar.exists())
            assertTrue(bobAvatar.isFile)
            assertFalse(liteChatFolder.exists())
            val overrides = fixture.senderColorOverrideStore.snapshot()
            assertNull(overrides[senderColorOverrideKey(10L, jidA)])
            assertEquals(0xFF445566.toInt(), overrides[senderColorOverrideKey(20L, jidB)])
        }

    @Test
    fun deleteChatCompactsSharedArchiveZipAndKeepsSharedEntriesUntilLastChatDeleted() =
        withFixture { fixture ->
            val db = fixture.liteDatabase.getOrCreate()
            ArchiveMergeSchema.migrate(db)

            val archiveId = UUID.randomUUID()
            val folderName = ArchivePaths.archiveFolderName(archiveId)
            val archiveDir = File(fixture.mediaRoot, folderName)
            val mediaDir = File(archiveDir, "media").apply { mkdirs() }
            val filesDir = File(archiveDir, "files").apply { mkdirs() }
            val zipFile = File(mediaDir, "1.zip")

            val onlyABytes = byteArrayOf(1, 2, 3, 4)
            val onlyBBytes = byteArrayOf(5, 6, 7, 8)
            val sharedBytes = byteArrayOf(9, 10, 11, 12)
            writeStoredZip(
                zipFile,
                mapOf(
                    "Media/only_a.jpg" to onlyABytes,
                    "Media/only_b.jpg" to onlyBBytes,
                    "Media/shared.jpg" to sharedBytes,
                ),
            )
            val onlyAPhysical = File(filesDir, "only_a.mp4").apply { writeBytes(byteArrayOf(21, 22)) }
            val sharedPhysical = File(filesDir, "shared.mp4").apply { writeBytes(byteArrayOf(31, 32)) }

            db.execSQL(
                "INSERT INTO lite_archive (archive_id, account_key, created_at_ms, core_imported_at) VALUES (?, 'acc', 100, 200)",
                arrayOf(archiveId.toString()),
            )
            db.execSQL("INSERT INTO jid (_id, raw_string, server, user) VALUES (1, 'a@s.whatsapp.net', 's.whatsapp.net', 'A')")
            db.execSQL("INSERT INTO jid (_id, raw_string, server, user) VALUES (2, 'b@s.whatsapp.net', 's.whatsapp.net', 'B')")
            db.execSQL("INSERT INTO chat (_id, jid_row_id, import_key, subject) VALUES (10, 1, 'k10', 'A')")
            db.execSQL("INSERT INTO chat (_id, jid_row_id, import_key, subject) VALUES (20, 2, 'k20', 'B')")

            db.execSQL(
                "INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp, message_type) " +
                    "VALUES (101, 10, 0, 0, 1000, 1)",
            )
            db.execSQL(
                "INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp, message_type) " +
                    "VALUES (102, 10, 0, 0, 1001, 1)",
            )
            db.execSQL(
                "INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp, message_type) " +
                    "VALUES (103, 10, 0, 0, 1002, 3)",
            )
            db.execSQL(
                "INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp, message_type) " +
                    "VALUES (104, 10, 0, 0, 1003, 3)",
            )

            db.execSQL(
                "INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp, message_type) " +
                    "VALUES (201, 20, 0, 0, 2000, 1)",
            )
            db.execSQL(
                "INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp, message_type) " +
                    "VALUES (202, 20, 0, 0, 2001, 1)",
            )
            db.execSQL(
                "INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp, message_type) " +
                    "VALUES (203, 20, 0, 0, 2002, 3)",
            )

            db.execSQL(
                "INSERT INTO message_media (message_row_id, file_path) VALUES (101, ?)",
                arrayOf(ArchivePaths.localPathFor(archiveId, 1, "Media/only_a.jpg")),
            )
            db.execSQL(
                "INSERT INTO message_media (message_row_id, file_path) VALUES (102, ?)",
                arrayOf(ArchivePaths.localPathFor(archiveId, 1, "Media/shared.jpg")),
            )
            db.execSQL(
                "INSERT INTO message_media (message_row_id, file_path) VALUES (103, ?)",
                arrayOf(ArchivePaths.localPathFor(archiveId, 1, "only_a.mp4")),
            )
            db.execSQL(
                "INSERT INTO message_media (message_row_id, file_path) VALUES (104, ?)",
                arrayOf(ArchivePaths.localPathFor(archiveId, 1, "shared.mp4")),
            )

            db.execSQL(
                "INSERT INTO message_media (message_row_id, file_path) VALUES (201, ?)",
                arrayOf(ArchivePaths.localPathFor(archiveId, 1, "Media/only_b.jpg")),
            )
            db.execSQL(
                "INSERT INTO message_media (message_row_id, file_path) VALUES (202, ?)",
                arrayOf(ArchivePaths.localPathFor(archiveId, 1, "Media/shared.jpg")),
            )
            db.execSQL(
                "INSERT INTO message_media (message_row_id, file_path) VALUES (203, ?)",
                arrayOf(ArchivePaths.localPathFor(archiveId, 1, "shared.mp4")),
            )

            fixture.writer.deleteChat(10L)

            assertFalse(onlyAPhysical.exists())
            assertTrue(sharedPhysical.isFile)
            assertTrue(zipFile.isFile)
            ZipFile(zipFile).use { zip ->
                assertNull(zip.getEntry("Media/only_a.jpg"))
                assertArrayEquals(onlyBBytes, zip.getInputStream(zip.getEntry("Media/only_b.jpg")).use { it.readBytes() })
                assertArrayEquals(sharedBytes, zip.getInputStream(zip.getEntry("Media/shared.jpg")).use { it.readBytes() })
            }
            assertEquals(1L, count(db, "SELECT COUNT(*) FROM lite_archive WHERE archive_id = ?", arrayOf(archiveId.toString())))

            fixture.writer.deleteChat(20L)

            assertFalse(zipFile.exists())
            assertFalse(sharedPhysical.exists())
            assertFalse(archiveDir.exists())
            assertEquals(0L, count(db, "SELECT COUNT(*) FROM lite_archive WHERE archive_id = ?", arrayOf(archiveId.toString())))
        }

    private fun writeStoredZip(
        file: File,
        entries: Map<String, ByteArray>,
    ) {
        ZipOutputStream(FileOutputStream(file), Charsets.UTF_8).use { zip ->
            zip.setLevel(0)
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content)
                zip.closeEntry()
            }
        }
    }

    private fun count(
        database: SQLiteDatabase,
        query: String,
        args: Array<String>? = null,
    ): Long =
        database.rawQuery(query, args).use {
            assertTrue(it.moveToFirst())
            it.getLong(0)
        }

    private class Fixture(
        val filesDirectory: File,
        val mediaRoot: File,
        val liteDatabase: LiteDatabase,
        val senderColorOverrideStore: SenderColorOverrideStore,
        val writer: LiteDbWriter,
    )

    private fun withFixture(block: suspend (Fixture) -> Unit) =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "lite-delete-test-${UUID.randomUUID()}")
            val filesDirectory = File(workDirectory, "files").apply { mkdirs() }
            val cacheDirectory = File(workDirectory, "cache").apply { mkdirs() }
            val mediaRoot = File(filesDirectory, "lite_media").apply { mkdirs() }
            val prefsPrefix = "lite-delete-${UUID.randomUUID()}"
            val context =
                object : ContextWrapper(baseContext) {
                    override fun getApplicationContext(): Context = this

                    override fun getFilesDir(): File = filesDirectory

                    override fun getCacheDir(): File = cacheDirectory

                    override fun getSharedPreferences(
                        name: String,
                        mode: Int,
                    ) = baseContext.getSharedPreferences("${prefsPrefix}_$name", mode)
                }
            val telemetryPrefsStore = TelemetryPrefsStore(context)
            val telemetryRepository =
                TelemetryRepository(
                    context = context,
                    prefsStore = telemetryPrefsStore,
                    installationIdRepository = InstallationIdRepository(context, telemetryPrefsStore),
                )
            val liteDatabase = LiteDatabase(context, telemetryRepository)
            val senderColorOverrideStore = SenderColorOverrideStore(context)
            val writer = LiteDbWriter(liteDatabase, senderColorOverrideStore)
            try {
                block(Fixture(filesDirectory, mediaRoot, liteDatabase, senderColorOverrideStore, writer))
            } finally {
                liteDatabase.close()
                workDirectory.deleteRecursively()
            }
        }
}
