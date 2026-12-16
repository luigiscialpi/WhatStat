package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import it.luigiscialpi.chatstat.data.db.DatabaseProvider
import it.luigiscialpi.chatstat.data.db.dao.MessageDao
import it.luigiscialpi.chatstat.data.lite.LiteSchema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ArchiveCallStatsTest {
    @Test
    fun keepsCallsSeparateForChatsWithSameJid() {
        SQLiteDatabase.create(null).use { database ->
            LiteSchema.create(database)
            ArchiveMergeSchema.migrate(database)
            database.execSQL("INSERT INTO jid (_id, raw_string) VALUES (1, 'alice@s.whatsapp.net'), (2, 'group@g.us')")
            database.execSQL("INSERT INTO chat (_id, jid_row_id) VALUES (1, 1), (2, 1), (3, 2)")
            database.execSQL(
                "INSERT INTO call_log (_id, jid_row_id, group_jid_row_id, from_me, timestamp) " +
                    "VALUES (10, 1, 0, 0, 10), (11, 1, 0, 1, 11), (12, 1, 0, 0, 12), (13, 1, 2, 0, 13)",
            )
            database.execSQL("INSERT INTO lite_call_metadata (call_id, chat_id) VALUES (10, 1), (11, 2), (13, 3)")
            val dao = MessageDao(provider(database))
            assertEquals(1, dao.getCallStats(chatId = 1).sumOf { it.totalCalls })
            assertEquals(1, dao.getCallStats(chatId = 2).sumOf { it.totalCalls })
            assertEquals(1, dao.getCallStats(chatId = 3).sumOf { it.totalCalls })
            assertEquals(4, dao.getCallStats().sumOf { it.totalCalls })

            database.execSQL("DELETE FROM chat WHERE _id = 2")
            assertEquals(2, dao.getCallStats(chatId = 1).sumOf { it.totalCalls })
        }
    }

    @Test
    fun preservesLegacyCallFilteringWithoutMetadata() {
        SQLiteDatabase.create(null).use { database ->
            LiteSchema.create(database)
            database.execSQL("INSERT INTO jid (_id, raw_string) VALUES (1, 'alice@s.whatsapp.net')")
            database.execSQL("INSERT INTO chat (_id, jid_row_id) VALUES (1, 1)")
            database.execSQL("INSERT INTO call_log (_id, jid_row_id, from_me) VALUES (1, 1, 0)")
            assertEquals(1, MessageDao(provider(database)).getCallStats(chatId = 1).sumOf { it.totalCalls })
        }
    }

    @Test
    fun detectsOnlyRenderableGroupHistoryEvents() {
        SQLiteDatabase.create(null).use { database ->
            LiteSchema.create(database)
            database.execSQL("INSERT INTO chat (_id, jid_row_id) VALUES (1, 1)")
            database.execSQL(
                "INSERT INTO message (_id, chat_row_id, timestamp, message_type, text_data) " +
                    "VALUES (10, 1, 10, 7, ''), (11, 1, 11, 7, ''), (12, 1, 12, 7, '')",
            )
            database.execSQL(
                "INSERT INTO message_system (message_row_id, action_type) VALUES (10, 6), (11, 27), (12, 27)",
            )

            val dao = MessageDao(provider(database))
            assertFalse(dao.hasGroupHistory(chatId = 1))

            database.execSQL("UPDATE message SET text_data = 'Description' WHERE _id = 11")
            assertTrue(dao.hasGroupHistory(chatId = 1))

            database.execSQL("UPDATE message SET text_data = '' WHERE _id = 11")
            database.execSQL(
                "INSERT INTO message (_id, chat_row_id, timestamp, message_type, text_data) VALUES (13, 1, 13, 7, '')",
            )
            database.execSQL("INSERT INTO message_system (message_row_id, action_type) VALUES (13, 4)")

            assertTrue(dao.hasGroupHistory(chatId = 1))
        }
    }

    private fun provider(database: SQLiteDatabase): DatabaseProvider =
        object : DatabaseProvider {
            override fun getMsgDb(): SQLiteDatabase = database

            override fun getWaDb(): SQLiteDatabase? = null

            override fun isOpen(): Boolean = database.isOpen
        }
}
