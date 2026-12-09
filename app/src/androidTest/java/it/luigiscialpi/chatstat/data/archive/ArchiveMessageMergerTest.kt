package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.luigiscialpi.chatstat.data.lite.LiteSchema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ArchiveMessageMergerTest {
    @Test
    fun mergesRootMessagesWithoutLosingExistingOrNewMedia() {
        val source = createSource()
        try {
            SQLiteDatabase.create(null).use { database ->
                createTarget(database, source)
                database.execSQL(
                    "INSERT INTO message (_id, chat_row_id, timestamp, key_id, root_id_reliable) VALUES " +
                        "(1, 1, 10, 'first', 1), (2, 1, 20, 'second', 1), (3, 1, 40, 'sender name', 0)",
                )
                database.execSQL("INSERT INTO message_media (message_row_id, file_path) VALUES (1, 'old.jpg'), (2, '')")
                database.execSQL(
                    "INSERT INTO addon_message_media (message_row_id, addon_message_index, chat_row_id, file_path) " +
                        "VALUES (1, 0, 1, 'old-addon.jpg'), (2, 0, 1, '')",
                )

                repeat(2) {
                    database.beginTransaction()
                    try {
                        ArchiveMessageMerger.mergeChat(database, 10, 1, ArchiveSource.ROOT)
                        database.setTransactionSuccessful()
                    } finally {
                        database.endTransaction()
                    }
                }

                assertEquals(5L, scalar(database, "SELECT COUNT(*) FROM message WHERE chat_row_id = 1"))
                assertEquals(2L, scalar(database, "SELECT COUNT(*) FROM message WHERE key_id = 'sender name'"))
                assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM message WHERE key_id = 'new'"))
                assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM message_media WHERE message_row_id = 1 AND file_path = 'old.jpg'"))
                assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM message_media WHERE message_row_id = 2 AND file_path = 'new2.jpg'"))
                assertEquals(
                    1L,
                    scalar(
                        database,
                        "SELECT COUNT(*) FROM message_media WHERE message_row_id = 2 AND mime_type = 'image/jpeg' AND file_size = 8",
                    ),
                )
                assertEquals(
                    1L,
                    scalar(database, "SELECT COUNT(*) FROM addon_message_media WHERE message_row_id = 1 AND file_path = 'old-addon.jpg'"),
                )
                assertEquals(
                    1L,
                    scalar(
                        database,
                        "SELECT COUNT(*) FROM addon_message_media WHERE message_row_id = 2 " +
                            "AND file_path = 'new-addon.jpg' AND mime_type = 'image/jpeg' AND file_size = 9",
                    ),
                )
                assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM message_system WHERE message_row_id = 1"))
                assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM message_system_chat_participant WHERE user_jid_row_id = 1"))
            }
        } finally {
            source.delete()
        }
    }

    @Test
    fun rejectsUnmappedSendersWithoutChangingMessages() {
        val source = createSource()
        try {
            SQLiteDatabase.openDatabase(source.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
                database.execSQL("UPDATE message SET sender_jid_row_id = 999 WHERE _id = 11")
            }
            SQLiteDatabase.create(null).use { database ->
                createTarget(database, source)
                database.beginTransaction()
                try {
                    try {
                        ArchiveMessageMerger.mergeChat(database, 10, 1, ArchiveSource.ROOT)
                        fail("Expected unmapped sender to be rejected")
                    } catch (e: IOException) {
                        assertEquals("Archive message references unmapped senders: 1", e.message)
                    }
                } finally {
                    database.endTransaction()
                }
                assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM message"))
            }
        } finally {
            source.delete()
        }
    }

    @Test
    fun doesNotDeduplicateLegacyLiteSenderNames() {
        val source = createSource()
        try {
            SQLiteDatabase.create(null).use { database ->
                createTarget(database, source)
                database.execSQL(
                    "INSERT INTO message (_id, chat_row_id, timestamp, key_id, root_id_reliable) VALUES (1, 1, 10, 'first', 1)",
                )
                database.beginTransaction()
                try {
                    ArchiveMessageMerger.mergeChat(database, 10, 1, ArchiveSource.LITE)
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
                assertEquals(2L, scalar(database, "SELECT COUNT(*) FROM message WHERE key_id = 'first'"))
                assertEquals(4L, scalar(database, "SELECT COUNT(*) FROM message WHERE root_id_reliable = 0"))
            }
        } finally {
            source.delete()
        }
    }

    @Test
    fun rollsBackWhenParticipantCannotBeMapped() {
        val source = createSource()
        try {
            SQLiteDatabase.openDatabase(source.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
                database.execSQL("UPDATE message_system_chat_participant SET user_jid_row_id = 999")
            }
            SQLiteDatabase.create(null).use { database ->
                createTarget(database, source)
                database.beginTransaction()
                try {
                    try {
                        ArchiveMessageMerger.mergeChat(database, 10, 1, ArchiveSource.ROOT)
                        fail("Expected unmapped participant to be rejected")
                    } catch (e: IOException) {
                        assertEquals("Archive message references unmapped participants: 1", e.message)
                    }
                } finally {
                    database.endTransaction()
                }
                assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM message"))
                assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM message_media"))
            }
        } finally {
            source.delete()
        }
    }

    @Test
    fun rejectsAmbiguousReliableIds() {
        val source = createSource()
        try {
            SQLiteDatabase.openDatabase(source.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
                database.execSQL("UPDATE message SET key_id = 'first' WHERE _id = 12")
            }
            SQLiteDatabase.create(null).use { database ->
                createTarget(database, source)
                database.beginTransaction()
                try {
                    try {
                        ArchiveMessageMerger.mergeChat(database, 10, 1, ArchiveSource.ROOT)
                        fail("Expected ambiguous IDs to be rejected")
                    } catch (e: IOException) {
                        assertEquals("Archive contains ambiguous Root message IDs: 1", e.message)
                    }
                } finally {
                    database.endTransaction()
                }
                assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM message"))
            }
        } finally {
            source.delete()
        }
    }

    private fun createSource(): File {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File(context.cacheDir, "archive_merge_${UUID.randomUUID()}.db")
        SQLiteDatabase.openOrCreateDatabase(source, null).use { database ->
            LiteSchema.create(database)
            LiteSchema.ensureColumnExists(database, "message_media", "media_duration", "INTEGER")
            database.execSQL("INSERT INTO jid (_id, raw_string) VALUES (7, 'alice@s.whatsapp.net')")
            database.execSQL("INSERT INTO chat (_id, jid_row_id) VALUES (10, 7)")
            database.execSQL(
                "INSERT INTO message (_id, chat_row_id, timestamp, key_id) VALUES " +
                    "(11, 10, 10, 'first'), (12, 10, 20, 'second'), (13, 10, 30, 'new'), (14, 10, 40, 'sender name')",
            )
            database.execSQL(
                "INSERT INTO message_media (message_row_id, file_path, mime_type, file_size) " +
                    "VALUES (11, 'new1.jpg', 'image/jpeg', 8), (12, 'new2.jpg', 'image/jpeg', 8)",
            )
            database.execSQL(
                "INSERT INTO addon_message_media (message_row_id, addon_message_index, chat_row_id, file_path, mime_type, file_size) " +
                    "VALUES (11, 0, 10, 'new-addon-ignored.jpg', 'image/jpeg', 9), (12, 0, 10, 'new-addon.jpg', 'image/jpeg', 9)",
            )
            database.execSQL("INSERT INTO message_system (message_row_id, action_type) VALUES (11, 1)")
            database.execSQL("INSERT INTO message_system_chat_participant (message_row_id, user_jid_row_id) VALUES (11, 7)")
        }
        return source
    }

    private fun createTarget(
        database: SQLiteDatabase,
        source: File,
    ) {
        LiteSchema.create(database)
        ArchiveMergeSchema.migrate(database)
        database.execSQL("INSERT INTO jid (_id, raw_string) VALUES (1, 'alice@s.whatsapp.net')")
        database.execSQL("INSERT INTO chat (_id, jid_row_id) VALUES (1, 1)")
        database.execSQL("ATTACH DATABASE ? AS archive_source", arrayOf(source.absolutePath))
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
