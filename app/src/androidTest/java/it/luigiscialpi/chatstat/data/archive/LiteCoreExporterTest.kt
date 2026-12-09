package it.luigiscialpi.chatstat.data.archive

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
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class LiteCoreExporterTest {
    @Test
    fun checkpointsAndCopiesLiteDatabases() =
        runBlocking {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val targetContext = instrumentation.targetContext
            val workDirectory =
                File(
                    requireNotNull(targetContext.getExternalFilesDir("perf")),
                    "lite_core_export_${UUID.randomUUID()}",
                )
            assertTrue(workDirectory.mkdirs())

            val liteContext =
                object : ContextWrapper(targetContext) {
                    override fun getFilesDir(): File = workDirectory
                }
            val telemetryPrefsStore = TelemetryPrefsStore(targetContext)
            val telemetryRepository =
                TelemetryRepository(
                    targetContext,
                    telemetryPrefsStore,
                    InstallationIdRepository(targetContext, telemetryPrefsStore),
                )
            val liteDatabase = LiteDatabase(liteContext, telemetryRepository)

            try {
                val msgstore = liteDatabase.getOrCreate()
                msgstore.execSQL(
                    "INSERT INTO jid (_id, raw_string, server, user) VALUES (1, 'alice@s.whatsapp.net', 's.whatsapp.net', 'alice')",
                )
                msgstore.execSQL(
                    "INSERT INTO chat (_id, jid_row_id, import_key) VALUES (1, 1, 'rootjid:alice@s.whatsapp.net')",
                )
                msgstore.execSQL(
                    "INSERT INTO message (_id, chat_row_id, timestamp, text_data) VALUES (1, 1, 1000, 'Hello')",
                )
                msgstore.execSQL(
                    "INSERT INTO message_media (message_row_id, file_path, mime_type, file_size) VALUES (1, 'image.jpg', 'image/jpeg', 5)",
                )
                liteDatabase.getWaDb().execSQL(
                    "INSERT INTO wa_contacts (jid, display_name) VALUES ('alice@s.whatsapp.net', 'Alice')",
                )

                val snapshot = LiteCoreExporter(liteDatabase).export(File(workDirectory, "output"))

                assertEquals(1L, snapshot.counts.chats)
                assertEquals(1L, snapshot.counts.messages)
                assertEquals(1L, snapshot.counts.mediaFiles)
                assertTrue(snapshot.msgstoreDb.isFile)
                assertTrue(snapshot.waDb.isFile)

                SQLiteDatabase.openDatabase(
                    snapshot.msgstoreDb.absolutePath,
                    null,
                    SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                ).use { database ->
                    assertEquals(1L, scalarCount(database, "SELECT COUNT(*) FROM message"))
                    assertEquals("Hello", scalarString(database, "SELECT text_data FROM message WHERE _id = 1"))
                }
                SQLiteDatabase.openDatabase(
                    snapshot.waDb.absolutePath,
                    null,
                    SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                ).use { database ->
                    assertEquals("Alice", scalarString(database, "SELECT display_name FROM wa_contacts"))
                }

                msgstore.execSQL("INSERT INTO jid (_id, raw_string) VALUES (2, 'bob@s.whatsapp.net')")
                msgstore.execSQL("INSERT INTO chat (_id, jid_row_id, import_key) VALUES (2, 2, 'rootjid:bob')")
                msgstore.execSQL("INSERT INTO message (_id, chat_row_id, timestamp, text_data) VALUES (2, 2, 2000, 'Private')")
                msgstore.execSQL("INSERT INTO call_log (_id, jid_row_id, group_jid_row_id) VALUES (1, 2, NULL)")
                liteDatabase.getWaDb().execSQL(
                    "INSERT INTO wa_contacts (jid, display_name) VALUES ('bob@s.whatsapp.net', 'Bob')",
                )
                ArchiveMergeSchema.migrate(msgstore)
                msgstore.execSQL("INSERT INTO chat (_id, jid_row_id, import_key) VALUES (3, 1, 'rootjid:alice@s.whatsapp.net')")
                msgstore.execSQL("INSERT INTO call_log (_id, jid_row_id, group_jid_row_id) VALUES (2, 1, NULL), (3, 1, NULL)")
                msgstore.execSQL("INSERT INTO lite_call_metadata (call_id, chat_id) VALUES (2, 1), (3, 3)")
                val filtered = LiteCoreExporter(liteDatabase).export(File(workDirectory, "filtered"), setOf(1L))
                assertEquals(1L, filtered.counts.chats)
                assertEquals(1L, filtered.counts.messages)
                SQLiteDatabase.openDatabase(filtered.msgstoreDb.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { database ->
                    assertEquals(0L, scalarCount(database, "SELECT COUNT(*) FROM message WHERE text_data = 'Private'"))
                    assertEquals(0L, scalarCount(database, "SELECT COUNT(*) FROM jid WHERE _id = 2"))
                    assertEquals(1L, scalarCount(database, "SELECT COUNT(*) FROM call_log WHERE _id = 2"))
                    assertEquals(0L, scalarCount(database, "SELECT COUNT(*) FROM call_log WHERE _id IN (1, 3)"))
                    assertEquals(1L, scalarCount(database, "SELECT COUNT(*) FROM lite_call_metadata WHERE call_id = 2"))
                    assertEquals(0L, scalarCount(database, "SELECT COUNT(*) FROM lite_call_metadata WHERE call_id = 3"))
                }
                SQLiteDatabase.openDatabase(filtered.waDb.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { database ->
                    assertEquals(1L, scalarCount(database, "SELECT COUNT(*) FROM wa_contacts"))
                    assertEquals("Alice", scalarString(database, "SELECT display_name FROM wa_contacts"))
                }
                assertFalse(filtered.msgstoreDb.readBytes().toString(Charsets.ISO_8859_1).contains("Private"))
                assertEquals(2L, scalarCount(msgstore, "SELECT COUNT(*) FROM message"))
                val invalid = File(workDirectory, "invalid")
                try {
                    LiteCoreExporter(liteDatabase).export(invalid, setOf(999L))
                    fail("Expected the export to reject an unknown chat")
                } catch (e: IOException) {
                    assertEquals("Archive chat selection contains missing chats: 1", e.message)
                }
                assertFalse(File(invalid, "lite_msgstore.db").exists())
                assertFalse(File(invalid, "lite_wa.db").exists())
                msgstore.execSQL("INSERT INTO call_log (_id, jid_row_id, group_jid_row_id) VALUES (4, 1, NULL)")
                try {
                    LiteCoreExporter(liteDatabase).export(File(workDirectory, "ambiguous"), setOf(1L))
                    fail("Expected ambiguous call ownership to be rejected")
                } catch (e: IOException) {
                    assertEquals("Selected chats have calls with ambiguous ownership: 1", e.message)
                }
            } finally {
                liteDatabase.close()
                workDirectory.deleteRecursively()
            }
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
