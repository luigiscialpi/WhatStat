package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
class RootToLiteConverterTest {
    @Test
    fun filtersRootChatsBeforeMergingDuplicateJids() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(context.cacheDir, "root_to_lite_filtered_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())
            try {
                val source = File(workDirectory, "msgstore.db")
                val contacts = File(workDirectory, "wa.db")
                createRootMsgstore(source)
                createRootContacts(contacts)
                SQLiteDatabase.openDatabase(source.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
                    database.execSQL("UPDATE chat SET subject = 'not selected' WHERE _id = 10")
                    database.execSQL("UPDATE chat SET subject = 'selected' WHERE _id = 20")
                }

                val snapshot =
                    RootToLiteConverter().convert(
                        source,
                        contacts,
                        File(workDirectory, "output"),
                        777L,
                        selectedChatIds = setOf(20L),
                    )

                assertEquals(1L, snapshot.counts.chats)
                assertEquals(1L, snapshot.counts.messages)
                assertEquals(0L, snapshot.counts.mediaFiles)
                SQLiteDatabase.openDatabase(snapshot.msgstoreDb.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { database ->
                    assertEquals(1L, queryLong(database, "SELECT COUNT(*) FROM message WHERE _id = 200"))
                    assertEquals(0L, queryLong(database, "SELECT COUNT(*) FROM message WHERE _id IN (100, 300, 400)"))
                    assertEquals(1L, queryLong(database, "SELECT COUNT(*) FROM chat WHERE subject = 'selected'"))
                    assertEquals(200L, queryLong(database, "SELECT display_message_row_id FROM chat"))
                    assertEquals(0L, queryLong(database, "SELECT COUNT(*) FROM call_log"))
                    assertEquals(0L, queryLong(database, "SELECT COUNT(*) FROM call_log_participant_v3"))
                    assertEquals(0L, queryLong(database, "SELECT COUNT(*) FROM message_system"))
                    assertEquals(0L, queryLong(database, "SELECT COUNT(*) FROM jid WHERE raw_string = '123@g.us'"))
                }
                SQLiteDatabase.openDatabase(snapshot.waDb.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { database ->
                    assertEquals(1L, queryLong(database, "SELECT COUNT(*) FROM wa_contacts"))
                }
                SQLiteDatabase.openDatabase(source.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { database ->
                    assertEquals(4L, queryLong(database, "SELECT COUNT(*) FROM message"))
                }
            } finally {
                workDirectory.deleteRecursively()
            }
        }

    @Test
    fun keepsSelectedGroupRelationsAndRejectsUnknownChat() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(context.cacheDir, "root_to_lite_group_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())
            try {
                val source = File(workDirectory, "msgstore.db")
                createRootMsgstore(source)
                val snapshot =
                    RootToLiteConverter().convert(source, null, File(workDirectory, "output"), 777L, setOf(30L))
                assertEquals(1L, snapshot.counts.chats)
                assertEquals(2L, snapshot.counts.messages)
                assertEquals(2L, snapshot.counts.mediaFiles)
                SQLiteDatabase.openDatabase(snapshot.msgstoreDb.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { database ->
                    assertEquals(1L, queryLong(database, "SELECT COUNT(*) FROM message_system"))
                    assertEquals(1L, queryLong(database, "SELECT COUNT(*) FROM message_system_chat_participant"))
                    assertEquals(1L, queryLong(database, "SELECT COUNT(*) FROM message_system_value_change"))
                    assertEquals(1L, queryLong(database, "SELECT COUNT(*) FROM call_log"))
                    assertEquals(1L, queryLong(database, "SELECT COUNT(*) FROM call_log_participant_v3"))
                    assertEquals(1L, queryLong(database, "SELECT COUNT(*) FROM jid_map"))
                }
                try {
                    RootToLiteConverter().convert(source, null, File(workDirectory, "invalid"), 777L, setOf(999L))
                    fail("Expected the conversion to reject an unknown chat")
                } catch (e: IOException) {
                    assertEquals("Archive chat selection contains missing chats: 1", e.message)
                }
                assertFalse(File(workDirectory, "invalid/lite_msgstore.db").exists())
            } finally {
                workDirectory.deleteRecursively()
            }
        }

    @Test
    fun convertsRootDataAndMergesDuplicateJids() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(context.cacheDir, "root_to_lite_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())

            try {
                val sourceMsgstoreDb = File(workDirectory, "msgstore.db")
                val sourceWaDb = File(workDirectory, "wa.db")
                createRootMsgstore(sourceMsgstoreDb)
                createRootContacts(sourceWaDb)

                val result =
                    RootToLiteConverter().convert(
                        sourceMsgstoreDb = sourceMsgstoreDb,
                        sourceWaDb = sourceWaDb,
                        outputDirectory = File(workDirectory, "output"),
                        exportTimestampMs = 777L,
                    )

                assertEquals(2L, result.counts.chats)
                assertEquals(4L, result.counts.messages)
                assertEquals(2L, result.counts.mediaFiles)
                assertEquals(
                    listOf(
                        "Chats merged after JID remapping: 1",
                        "Unmapped JID references replaced with 0: 1",
                    ),
                    result.warnings,
                )

                SQLiteDatabase.openDatabase(
                    result.msgstoreDb.absolutePath,
                    null,
                    SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                ).use { database ->
                    assertEquals(2L, queryLong(database, "SELECT COUNT(*) FROM chat"))
                    assertEquals(10L, queryLong(database, "SELECT chat_row_id FROM message WHERE _id = 200"))
                    assertEquals(0L, queryLong(database, "SELECT sender_jid_row_id FROM message WHERE _id = 100"))
                    assertEquals(9L, queryLong(database, "SELECT sender_jid_row_id FROM message WHERE _id = 300"))
                    assertEquals(0L, queryLong(database, "SELECT sender_jid_row_id FROM message WHERE _id = 400"))
                    assertEquals(1L, queryLong(database, "SELECT jid_row_id FROM call_log WHERE _id = 1"))
                    assertEquals(7L, queryLong(database, "SELECT group_jid_row_id FROM call_log WHERE _id = 1"))
                    assertEquals(1L, queryLong(database, "SELECT jid_row_id FROM jid_map WHERE lid_row_id = 9"))
                    assertEquals(1L, queryLong(database, "SELECT user_jid_row_id FROM message_system_chat_participant"))
                    assertEquals(30L, queryLong(database, "SELECT chat_row_id FROM addon_message_media WHERE _id = 1"))
                    assertEquals(777L, queryLong(database, "SELECT MIN(import_timestamp) FROM lite_chat_metadata"))

                    database.rawQuery(
                        "SELECT mime_type, media_duration FROM message_media WHERE message_row_id = 300",
                        null,
                    ).use { cursor ->
                        assertTrue(cursor.moveToFirst())
                        assertEquals("image/webp", cursor.getString(0))
                        assertEquals(5000L, cursor.getLong(1))
                    }

                    database.rawQuery("SELECT old_data, new_data FROM message_system_value_change WHERE message_row_id = 300", null)
                        .use { cursor ->
                            assertTrue(cursor.moveToFirst())
                            assertEquals("old", cursor.getString(0))
                            assertTrue(cursor.isNull(1))
                        }
                }

                SQLiteDatabase.openDatabase(
                    result.waDb.absolutePath,
                    null,
                    SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                ).use { database ->
                    database.rawQuery("SELECT display_name FROM wa_contacts WHERE jid = ?", arrayOf("111@s.whatsapp.net"))
                        .use { cursor ->
                            assertTrue(cursor.moveToFirst())
                            assertEquals("Alice", cursor.getString(0))
                        }
                }
            } finally {
                workDirectory.deleteRecursively()
            }
        }

    @Test
    fun skipsMessagesWithoutChatAndReportsThem() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(context.cacheDir, "root_to_lite_orphans_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())

            try {
                val sourceMsgstoreDb = File(workDirectory, "msgstore.db")
                createRootMsgstore(sourceMsgstoreDb)
                addMessagesWithoutChat(sourceMsgstoreDb, validMessages = 200)

                val result =
                    RootToLiteConverter().convert(
                        sourceMsgstoreDb = sourceMsgstoreDb,
                        sourceWaDb = null,
                        outputDirectory = File(workDirectory, "output"),
                        exportTimestampMs = 1L,
                    )

                assertEquals(204L, result.counts.messages)
                assertEquals(2L, result.counts.mediaFiles)
                assertTrue(result.warnings.toString(), "Messages without chat skipped: 1" in result.warnings)

                SQLiteDatabase.openDatabase(
                    result.msgstoreDb.absolutePath,
                    null,
                    SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                ).use { database ->
                    assertEquals(0L, queryLong(database, "SELECT COUNT(*) FROM message WHERE _id = 500"))
                    assertEquals(0L, queryLong(database, "SELECT COUNT(*) FROM message_system WHERE message_row_id = 500"))
                    assertEquals(0L, queryLong(database, "SELECT COUNT(*) FROM message_media WHERE message_row_id = 500"))
                    assertEquals(
                        0L,
                        queryLong(database, "SELECT COUNT(*) FROM message_system_chat_participant WHERE message_row_id = 500"),
                    )
                    assertEquals(1L, queryLong(database, "SELECT COUNT(*) FROM message_system WHERE message_row_id = 300"))
                }
            } finally {
                workDirectory.deleteRecursively()
            }
        }

    @Test
    fun rejectsDatabaseWhereMostMessagesHaveNoChat() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(context.cacheDir, "root_to_lite_partial_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())

            try {
                val sourceMsgstoreDb = File(workDirectory, "msgstore.db")
                createRootMsgstore(sourceMsgstoreDb)
                addMessagesWithoutChat(sourceMsgstoreDb, validMessages = 0)

                try {
                    RootToLiteConverter().convert(
                        sourceMsgstoreDb = sourceMsgstoreDb,
                        sourceWaDb = null,
                        outputDirectory = File(workDirectory, "output"),
                        exportTimestampMs = 1L,
                    )
                    fail("Expected the conversion to be rejected")
                } catch (e: IOException) {
                    assertTrue(e.message.orEmpty(), e.message.orEmpty().contains("reference missing chats: 1 of 5"))
                }
                assertFalse(File(workDirectory, "output/lite_msgstore.db").exists())
            } finally {
                workDirectory.deleteRecursively()
            }
        }

    @Test
    fun removesBothDatabasesWhenContactsConversionFails() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(context.cacheDir, "root_to_lite_contacts_failure_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())

            try {
                val sourceMsgstoreDb = File(workDirectory, "msgstore.db")
                val sourceWaDb = File(workDirectory, "wa.db")
                val outputDirectory = File(workDirectory, "output")
                assertTrue(outputDirectory.mkdirs())
                val unrelatedFile = File(outputDirectory, "keep.txt")
                unrelatedFile.writeText("keep")
                createRootMsgstore(sourceMsgstoreDb)
                SQLiteDatabase.openOrCreateDatabase(sourceWaDb, null).use { database ->
                    database.execSQL("CREATE TABLE unrelated (_id INTEGER)")
                }

                try {
                    RootToLiteConverter().convert(sourceMsgstoreDb, sourceWaDb, outputDirectory, 1L)
                    fail("Expected the conversion to be rejected")
                } catch (e: IOException) {
                    assertEquals("Root contacts database is missing wa_contacts", e.message)
                }
                assertEquals(listOf("keep.txt"), outputDirectory.list()?.toList())
                assertEquals("keep", unrelatedFile.readText())

                val retry = RootToLiteConverter().convert(sourceMsgstoreDb, null, outputDirectory, 1L)
                assertEquals(4L, retry.counts.messages)
            } finally {
                workDirectory.deleteRecursively()
            }
        }

    @Test
    fun preservesExistingDatabaseSidecar() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(context.cacheDir, "root_to_lite_sidecar_${UUID.randomUUID()}")
            assertTrue(workDirectory.mkdirs())

            try {
                val sourceMsgstoreDb = File(workDirectory, "msgstore.db")
                val outputDirectory = File(workDirectory, "output")
                assertTrue(outputDirectory.mkdirs())
                val sidecar = File(outputDirectory, "lite_msgstore.db-wal")
                sidecar.writeText("keep")
                createRootMsgstore(sourceMsgstoreDb)

                try {
                    RootToLiteConverter().convert(sourceMsgstoreDb, null, outputDirectory, 1L)
                    fail("Expected the conversion to be rejected")
                } catch (e: IOException) {
                    assertEquals("Archive build database or SQLite sidecar already exists", e.message)
                }
                assertEquals("keep", sidecar.readText())
                assertFalse(File(outputDirectory, "lite_msgstore.db").exists())
            } finally {
                workDirectory.deleteRecursively()
            }
        }

    /** Adds one message of a deleted chat, with related rows, and optionally many valid messages. */
    private fun addMessagesWithoutChat(
        file: File,
        validMessages: Int,
    ) {
        SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
            database.execSQL("INSERT INTO message VALUES (500, 999, 0, 0, 5000, 7, NULL, 'k500', 0, 0)")
            database.execSQL("INSERT INTO message_system VALUES (500, 1)")
            database.execSQL("INSERT INTO message_system_chat_participant VALUES (500, 2)")
            database.execSQL("INSERT INTO message_media VALUES (500, 'Media/WhatsApp Images/x.jpg', 'image/jpeg', 1, 'hash500', 0)")
            repeat(validMessages) { index ->
                val id = 1000 + index
                database.execSQL("INSERT INTO message VALUES ($id, 10, 1, 0, ${5000 + index}, 0, 'x', 'k$id', 0, 0)")
            }
        }
    }

    private fun createRootMsgstore(file: File) {
        SQLiteDatabase.openOrCreateDatabase(file, null).use { database ->
            database.execSQL(
                """
                CREATE TABLE jid (
                    _id INTEGER PRIMARY KEY,
                    raw_string TEXT,
                    server TEXT NOT NULL,
                    user TEXT NOT NULL
                )
                """.trimIndent(),
            )
            database.execSQL(
                "INSERT INTO jid VALUES (1, '111@s.whatsapp.net', 's.whatsapp.net', 'alice')",
            )
            database.execSQL(
                "INSERT INTO jid VALUES (2, '111@s.whatsapp.net', 's.whatsapp.net', 'alice')",
            )
            database.execSQL(
                "INSERT INTO jid VALUES (7, '123@g.us', 'g.us', 'group')",
            )
            database.execSQL(
                "INSERT INTO jid VALUES (9, '222@s.whatsapp.net', 's.whatsapp.net', 'bob')",
            )

            database.execSQL(
                """
                CREATE TABLE chat (
                    _id INTEGER PRIMARY KEY,
                    jid_row_id INTEGER UNIQUE,
                    hidden INTEGER,
                    subject TEXT,
                    sort_timestamp INTEGER,
                    display_message_row_id INTEGER,
                    last_message_row_id INTEGER,
                    unseen_message_count INTEGER,
                    group_type INTEGER
                )
                """.trimIndent(),
            )
            database.execSQL("INSERT INTO chat VALUES (10, 1, 0, NULL, 1000, 100, 100, 0, 0)")
            database.execSQL("INSERT INTO chat VALUES (20, 2, 0, NULL, 2000, 200, 200, 0, 0)")
            database.execSQL("INSERT INTO chat VALUES (30, 7, 0, 'Test group', 3000, 300, 300, 0, 1)")

            database.execSQL(
                """
                CREATE TABLE message (
                    _id INTEGER PRIMARY KEY,
                    chat_row_id INTEGER NOT NULL,
                    from_me INTEGER NOT NULL,
                    sender_jid_row_id INTEGER,
                    timestamp INTEGER,
                    message_type INTEGER,
                    text_data TEXT,
                    key_id TEXT,
                    received_timestamp INTEGER,
                    receipt_server_timestamp INTEGER
                )
                """.trimIndent(),
            )
            database.execSQL("INSERT INTO message VALUES (100, 10, 1, 0, 1000, 0, 'Hello', 'k100', 0, 0)")
            database.execSQL("INSERT INTO message VALUES (200, 20, 0, 0, 2000, 0, 'Reply', 'k200', 0, 0)")
            database.execSQL("INSERT INTO message VALUES (300, 30, 0, 9, 3000, 20, NULL, 'k300', 0, 0)")
            database.execSQL("INSERT INTO message VALUES (400, 30, 0, 99, 4000, 0, 'Unknown sender', 'k400', 0, 0)")

            database.execSQL(
                """
                CREATE TABLE message_media (
                    message_row_id INTEGER PRIMARY KEY,
                    file_path TEXT,
                    mime_type TEXT,
                    file_size INTEGER,
                    file_hash TEXT,
                    media_duration INTEGER
                )
                """.trimIndent(),
            )
            database.execSQL(
                "INSERT INTO message_media VALUES (300, 'Media/WhatsApp Stickers/STK.webp', NULL, 15, 'hash300', 5000)",
            )

            database.execSQL("CREATE TABLE jid_map (lid_row_id INTEGER PRIMARY KEY, jid_row_id INTEGER, sort_id INTEGER)")
            database.execSQL("INSERT INTO jid_map VALUES (9, 2, 1)")
            database.execSQL(
                """
                CREATE TABLE addon_message_media (
                    _id INTEGER PRIMARY KEY,
                    message_row_id INTEGER,
                    addon_message_index INTEGER,
                    chat_row_id INTEGER,
                    file_path TEXT,
                    mime_type TEXT,
                    file_size INTEGER
                )
                """.trimIndent(),
            )
            database.execSQL(
                "INSERT INTO addon_message_media VALUES (1, 300, 0, 30, 'Media/WhatsApp Images/a.jpg', 'image/jpeg', 8)",
            )
            database.execSQL("CREATE TABLE message_system (message_row_id INTEGER PRIMARY KEY, action_type INTEGER)")
            database.execSQL("INSERT INTO message_system VALUES (300, 1)")
            database.execSQL(
                "CREATE TABLE message_system_chat_participant (message_row_id INTEGER, user_jid_row_id INTEGER)",
            )
            database.execSQL("INSERT INTO message_system_chat_participant VALUES (300, 2)")
            database.execSQL(
                "CREATE TABLE message_system_value_change (message_row_id INTEGER PRIMARY KEY, old_data TEXT)",
            )
            database.execSQL("INSERT INTO message_system_value_change VALUES (300, 'old')")
            database.execSQL(
                """
                CREATE TABLE call_log (
                    _id INTEGER PRIMARY KEY,
                    jid_row_id INTEGER,
                    group_jid_row_id INTEGER,
                    from_me INTEGER,
                    timestamp INTEGER,
                    video_call INTEGER,
                    duration INTEGER,
                    call_result INTEGER
                )
                """.trimIndent(),
            )
            database.execSQL("INSERT INTO call_log VALUES (1, 2, 7, 1, 4000, 0, 30, 1)")
            database.execSQL(
                """
                CREATE TABLE call_log_participant_v3 (
                    _id INTEGER PRIMARY KEY,
                    call_log_row_id INTEGER,
                    jid_row_id INTEGER,
                    call_result INTEGER
                )
                """.trimIndent(),
            )
            database.execSQL("INSERT INTO call_log_participant_v3 VALUES (1, 1, 2, 1)")
        }
    }

    private fun createRootContacts(file: File) {
        SQLiteDatabase.openOrCreateDatabase(file, null).use { database ->
            database.execSQL(
                """
                CREATE TABLE wa_contacts (
                    _id INTEGER PRIMARY KEY,
                    jid TEXT NOT NULL,
                    display_name TEXT,
                    given_name TEXT,
                    number TEXT
                )
                """.trimIndent(),
            )
            database.execSQL(
                "INSERT INTO wa_contacts VALUES (1, '111@s.whatsapp.net', 'Alice', 'Alice', '111')",
            )
        }
    }

    private fun queryLong(
        database: SQLiteDatabase,
        query: String,
    ): Long =
        database.rawQuery(query, null).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getLong(0)
        }
}
