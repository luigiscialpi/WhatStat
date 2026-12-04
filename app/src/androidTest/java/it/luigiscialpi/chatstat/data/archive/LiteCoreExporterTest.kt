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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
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
