package it.luigiscialpi.chatstat.data.db

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RootIndexesTest {
    private val allExpectedIndexes =
        setOf(
            "idx_message_chat_type_ts",
            "idx_message_chat_type_from",
            "idx_message_sender_jid",
            "idx_message_media_row",
            "idx_addon_media_row",
            "idx_chat_jid",
            "idx_call_log_jid",
            "idx_message_chat_text",
            "idx_message_type_ts",
            "idx_message_cover_global",
            "idx_message_cover_chat",
        )

    @Test
    fun createsAllElevenIndexesOnCompleteSchema() {
        SQLiteDatabase.create(null).use { db ->
            createBaseTables(db)
            db.execSQL("CREATE TABLE call_log (_id INTEGER PRIMARY KEY, jid_row_id INTEGER)")

            val failed = RootIndexes.createAll(db)

            assertEquals(emptyList<String>(), failed)
            assertEquals(allExpectedIndexes, readCreatedIndexes(db))
        }
    }

    @Test
    fun createsCoveringIndexesEvenWhenCallLogIsMissing() {
        SQLiteDatabase.create(null).use { db ->
            createBaseTables(db)

            val failed = RootIndexes.createAll(db)
            val created = readCreatedIndexes(db)

            assertEquals(listOf("idx_call_log_jid"), failed)
            assertTrue(created.contains("idx_message_cover_global"))
            assertTrue(created.contains("idx_message_cover_chat"))
            assertEquals(allExpectedIndexes - "idx_call_log_jid", created)
        }
    }

    private fun createBaseTables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE message (
                _id INTEGER PRIMARY KEY,
                chat_row_id INTEGER,
                message_type INTEGER,
                timestamp INTEGER,
                from_me INTEGER,
                sender_jid_row_id INTEGER,
                text_data TEXT
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE TABLE message_media (message_row_id INTEGER)")
        db.execSQL("CREATE TABLE addon_message_media (message_row_id INTEGER)")
        db.execSQL("CREATE TABLE chat (_id INTEGER PRIMARY KEY, jid_row_id INTEGER)")
    }

    private fun readCreatedIndexes(db: SQLiteDatabase): Set<String> {
        val names = mutableSetOf<String>()
        db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'index' AND name LIKE 'idx_%'", null).use { c ->
            while (c.moveToNext()) names.add(c.getString(0))
        }
        return names
    }
}
