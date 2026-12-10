package it.luigiscialpi.chatstat.data.lite

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.luigiscialpi.chatstat.data.root.FileExtractor
import it.luigiscialpi.chatstat.data.root.LiteZipSourceUnavailableException
import it.luigiscialpi.chatstat.data.root.RootManager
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
import java.io.FileNotFoundException
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class LiteZipImportRegressionTest {
    @Test
    fun importsZipAndPreservesExpectedDatabaseRows() =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "lite_zip_import_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())
            val filesDirectory = File(workDirectory, "app-files")
            val cacheDirectory = File(workDirectory, "app-cache")
            assertTrue(filesDirectory.mkdirs())
            assertTrue(cacheDirectory.mkdirs())
            val context =
                object : ContextWrapper(baseContext) {
                    override fun getApplicationContext(): Context = this

                    override fun getFilesDir(): File = filesDirectory

                    override fun getCacheDir(): File = cacheDirectory

                    override fun getFileStreamPath(name: String): File = File(filesDir, name)
                }
            val preferences = TelemetryPrefsStore(context)
            val telemetryRepository =
                TelemetryRepository(
                    context,
                    preferences,
                    InstallationIdRepository(context, preferences),
                )
            val liteDatabase = LiteDatabase(context, telemetryRepository)

            try {
                val zipFile = createChatZip(workDirectory)
                val extractedFolder =
                    FileExtractor(context, RootManager())
                        .extractFullChatFolder(Uri.fromFile(zipFile))
                        .getOrThrow()
                val txtFile = requireNotNull(extractedFolder.listFiles()?.single { it.extension == "txt" })
                val messages = TextChatParser().parse(txtFile, OWNER_NAME).messages
                val mediaItems = LiteMediaManager().extractMediaFromFolder(extractedFolder, messages).mediaItems

                val chatId =
                    LiteDbWriter(liteDatabase).writeChat(
                        chatName = CHAT_NAME,
                        chatImportKey = "f2-zip-fixture",
                        ownerName = OWNER_NAME,
                        isGroup = false,
                        messages = messages,
                        mediaItems = mediaItems,
                        importTimestamp = IMPORT_TIMESTAMP,
                    )

                val database = liteDatabase.getOrCreate()
                assertEquals(1L, scalarLong(database, "SELECT COUNT(*) FROM chat"))
                assertEquals(3L, scalarLong(database, "SELECT COUNT(*) FROM message"))
                assertEquals(3L, scalarLong(database, "SELECT COUNT(*) FROM message WHERE chat_row_id = $chatId"))
                assertEquals(1L, scalarLong(database, "SELECT COUNT(*) FROM message WHERE from_me = 1"))
                assertEquals(0L, scalarLong(database, "SELECT COUNT(*) FROM message_media"))
                assertEquals(1L, scalarLong(database, "SELECT COUNT(*) FROM lite_chat_metadata"))
                assertEquals(
                    IMPORT_TIMESTAMP,
                    scalarLong(database, "SELECT import_timestamp FROM lite_chat_metadata WHERE chat_id = $chatId"),
                )
                assertEquals(1L, scalarLong(liteDatabase.getWaDb(), "SELECT COUNT(*) FROM wa_contacts"))
                assertEquals(expectedMessageRows(), messageRows(database))
            } finally {
                liteDatabase.close()
                assertTrue(workDirectory.deleteRecursively())
            }
        }

    @Test
    fun reportsUnavailableZipProviderWithoutCreatingImportFolder() =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val filesDirectory = File(baseContext.cacheDir, "missing_zip_${UUID.randomUUID()}")
            val context =
                object : ContextWrapper(baseContext) {
                    override fun getFilesDir(): File = filesDirectory
                }
            val zipUri = Uri.parse("content://it.luigiscialpi.test_missing_zip_provider/chat.zip")
            try {
                val error = FileExtractor(context, RootManager()).extractFullChatFolder(zipUri).exceptionOrNull()
                assertTrue("Unexpected failure: $error", error is LiteZipSourceUnavailableException)
                assertTrue(error?.cause is FileNotFoundException)
                assertFalse(filesDirectory.exists())
            } finally {
                if (filesDirectory.exists()) assertTrue(filesDirectory.deleteRecursively())
            }
        }

    private fun createChatZip(directory: File): File {
        val file = File(directory, "WhatsApp Chat - F2 Fixture.zip")
        val chatText =
            listOf(
                "01/02/24, 10:00 - F2 Contact: fixture first",
                "01/02/24, 10:01 - F2 Owner: fixture reply",
                "01/02/24, 10:02 - F2 Contact: fixture last",
            ).joinToString("\n")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("WhatsApp Chat - F2 Fixture.txt"))
            zip.write(chatText.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return file
    }

    private fun expectedMessageRows(): List<String> {
        val firstTimestamp =
            LocalDateTime
                .of(2024, 2, 1, 10, 0)
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli()
        return listOf(
            "0|$firstTimestamp|0|fixture first|F2 Contact",
            "1|${firstTimestamp + 60_000}|0|fixture reply|F2 Owner",
            "0|${firstTimestamp + 120_000}|0|fixture last|F2 Contact",
        )
    }

    private fun messageRows(database: SQLiteDatabase): List<String> =
        database.rawQuery(
            "SELECT from_me, timestamp, message_type, text_data, key_id FROM message ORDER BY timestamp",
            null,
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        "${cursor.getInt(0)}|${cursor.getLong(1)}|${cursor.getInt(2)}|${cursor.getString(3)}|${cursor.getString(4)}",
                    )
                }
            }
        }

    private fun scalarLong(
        database: SQLiteDatabase,
        query: String,
    ): Long =
        database.rawQuery(query, null).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getLong(0)
        }

    private companion object {
        const val CHAT_NAME = "F2 Fixture"
        const val IMPORT_TIMESTAMP = 1_700_000_000_000L
        const val OWNER_NAME = "F2 Owner"
    }
}
