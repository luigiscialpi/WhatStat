package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import it.luigiscialpi.chatstat.data.lite.LiteSchema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class ArchiveMergeSchemaTest {
    @Test
    fun preservesDataAndAllowsSeparateChatsWithSameJid() {
        SQLiteDatabase.create(null).use { database ->
            LiteSchema.create(database)
            LiteSchema.createIndexes(database)
            database.execSQL("INSERT INTO jid (_id, raw_string) VALUES (1, 'contact@s.whatsapp.net')")
            database.execSQL(
                "INSERT INTO chat (_id, jid_row_id, import_key, subject) VALUES (1, 1, 'rootjid:contact', 'First')",
            )
            database.execSQL("INSERT INTO chat (_id, jid_row_id, import_key) VALUES (100, NULL, 'deleted')")
            database.execSQL("DELETE FROM chat WHERE _id = 100")
            database.execSQL("INSERT INTO message (_id, chat_row_id, timestamp, key_id) VALUES (1, 1, 10, 'key')")
            database.execSQL("INSERT INTO lite_chat_metadata (chat_id, import_timestamp) VALUES (1, 20)")
            database.execSQL("PRAGMA foreign_keys = ON")

            ArchiveMergeSchema.migrate(database)
            LiteSchema.create(database)
            ArchiveMergeSchema.migrate(database)
            database.execSQL(
                "INSERT INTO chat (jid_row_id, import_key, subject) VALUES (1, 'rootjid:contact', 'Second')",
            )

            assertEquals(2L, count(database, "SELECT COUNT(*) FROM chat WHERE jid_row_id = 1"))
            assertEquals(101L, count(database, "SELECT _id FROM chat WHERE subject = 'Second'"))
            assertEquals(1L, count(database, "SELECT COUNT(*) FROM message WHERE chat_row_id = 1 AND key_id = 'key'"))
            assertEquals(0L, count(database, "SELECT root_id_reliable FROM message WHERE _id = 1"))
            assertEquals(20L, count(database, "SELECT import_timestamp FROM lite_chat_metadata WHERE chat_id = 1"))
            assertEquals(1L, count(database, "PRAGMA foreign_keys"))
            database.rawQuery("PRAGMA foreign_key_check", null).use { assertTrue(!it.moveToFirst()) }
        }
    }

    @Test
    fun rejectsUnknownChatColumnsWithoutChangingDatabase() {
        SQLiteDatabase.create(null).use { database ->
            LiteSchema.create(database)
            database.execSQL("ALTER TABLE chat ADD COLUMN extra TEXT")
            database.execSQL("INSERT INTO chat (_id, extra) VALUES (1, 'preserve')")

            try {
                ArchiveMergeSchema.migrate(database)
                fail("Expected an unsupported schema to be rejected")
            } catch (e: IOException) {
                assertEquals("Unsupported Lite chat schema for archive merge", e.message)
            }
            assertEquals(1L, count(database, "SELECT COUNT(*) FROM chat WHERE extra = 'preserve'"))
            assertEquals(0L, count(database, "SELECT COUNT(*) FROM sqlite_master WHERE name = 'lite_archive'"))
        }
    }

    @Test
    fun rejectsMigrationMarkerOnLegacySchema() {
        SQLiteDatabase.create(null).use { database ->
            LiteSchema.create(database)
            database.execSQL("CREATE TABLE lite_archive (archive_id TEXT PRIMARY KEY)")
            database.execSQL("INSERT INTO chat (_id, import_key) VALUES (1, 'keep')")
            try {
                ArchiveMergeSchema.migrate(database)
                fail("Expected inconsistent migration marker to be rejected")
            } catch (e: IOException) {
                assertEquals("Migrated Lite chat schema still has unique indexes", e.message)
            }
            assertEquals(1L, count(database, "SELECT COUNT(*) FROM chat WHERE import_key = 'keep'"))
        }
    }

    private fun count(
        database: SQLiteDatabase,
        query: String,
    ): Long =
        database.rawQuery(query, null).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getLong(0)
        }
}
