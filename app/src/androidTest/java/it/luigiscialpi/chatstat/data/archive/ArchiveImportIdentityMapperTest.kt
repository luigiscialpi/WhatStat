package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import it.luigiscialpi.chatstat.data.lite.LiteSchema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ArchiveImportIdentityMapperTest {
    @Test
    fun remapsOnlyChatsWhereSelectedIdentityParticipates() {
        SQLiteDatabase.create(null).use { database ->
            LiteSchema.create(database)
            val archiveId = UUID.randomUUID()
            val acceptedChatIds = setOf(10L, 11L, 12L, 13L)
            database.execSQL("INSERT INTO jid (_id, raw_string) VALUES (1, 'me@s.whatsapp.net')")
            database.execSQL("INSERT INTO jid (_id, raw_string) VALUES (2, 'alice@s.whatsapp.net')")
            database.execSQL("INSERT INTO jid (_id, raw_string) VALUES (3, 'bob@s.whatsapp.net')")
            database.execSQL("INSERT INTO jid (_id, raw_string) VALUES (4, 'group-a@g.us')")
            database.execSQL("INSERT INTO jid (_id, raw_string) VALUES (5, 'group-b@g.us')")
            database.execSQL("INSERT INTO jid (_id, raw_string) VALUES (6, 'alice@lid')")
            database.execSQL("INSERT INTO jid (_id, raw_string) VALUES (7, 'unselected@s.whatsapp.net')")
            database.execSQL("INSERT INTO jid_map (lid_row_id, jid_row_id) VALUES (6, 2)")
            database.execSQL("INSERT INTO chat (_id, jid_row_id) VALUES (10, 2)")
            database.execSQL("INSERT INTO chat (_id, jid_row_id) VALUES (11, 3)")
            database.execSQL("INSERT INTO chat (_id, jid_row_id) VALUES (12, 4)")
            database.execSQL("INSERT INTO chat (_id, jid_row_id) VALUES (13, 5)")
            database.execSQL("INSERT INTO chat (_id, jid_row_id) VALUES (14, 7)")
            database.execSQL("INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp) VALUES (1, 10, 1, 0, 1)")
            database.execSQL("INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp) VALUES (2, 10, 0, 0, 2)")
            database.execSQL("INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp) VALUES (3, 11, 1, 0, 3)")
            database.execSQL("INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp) VALUES (4, 11, 0, 0, 4)")
            database.execSQL("INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp) VALUES (5, 12, 0, 2, 5)")
            database.execSQL("INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp) VALUES (6, 12, 0, 3, 6)")
            database.execSQL("INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp) VALUES (7, 12, 1, 1, 7)")
            database.execSQL("INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp) VALUES (8, 12, 0, 6, 8)")
            database.execSQL("INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp) VALUES (9, 13, 1, 1, 9)")
            database.execSQL("INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp) VALUES (10, 13, 0, 3, 10)")
            database.execSQL("INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp) VALUES (11, 14, 0, 0, 11)")
            database.execSQL("INSERT INTO message (_id, chat_row_id, from_me, sender_jid_row_id, timestamp) VALUES (12, 12, 1, 0, 12)")

            val prompt =
                ArchiveImportIdentityMapper.buildPrompt(
                    database = database,
                    archiveId = archiveId,
                    chatIds = acceptedChatIds,
                    contactNames = mapOf("alice@s.whatsapp.net" to "Alice", "bob@s.whatsapp.net" to "Bob"),
                )
            assertTrue(prompt!!.identities.any { it.jid == "alice@s.whatsapp.net" && it.displayName == "Alice" })
            assertEquals(1, prompt.identities.count { it.jid == "alice@s.whatsapp.net" || it.jid == "alice@lid" })
            assertTrue(prompt.identities.none { it.jid == "unselected@s.whatsapp.net" })

            SQLiteDatabase.create(null).use { contactsDatabase ->
                ArchiveImportIdentityMapper.apply(
                    database = database,
                    contactsDatabase = contactsDatabase,
                    archiveId = archiveId,
                    chatIds = acceptedChatIds,
                    identityJid = "alice@s.whatsapp.net",
                    archiveAuthorName = "Luca",
                )
                val archiveAuthorJid = "archive-author-$archiveId@chatstat.invalid"
                val archiveAuthorId = jidId(database, archiveAuthorJid)

                assertEquals(0L, fromMe(database, 1))
                assertEquals(1L, fromMe(database, 2))
                assertEquals(1L, fromMe(database, 3))
                assertEquals(0L, fromMe(database, 4))
                assertEquals(1L, fromMe(database, 5))
                assertEquals(0L, fromMe(database, 6))
                assertEquals(0L, fromMe(database, 7))
                assertEquals(1L, fromMe(database, 8))
                assertEquals(1L, fromMe(database, 9))
                assertEquals(0L, fromMe(database, 10))
                assertEquals(0L, fromMe(database, 11))
                assertEquals(0L, fromMe(database, 12))
                assertEquals(archiveAuthorId, senderJid(database, 1))
                assertEquals(archiveAuthorId, senderJid(database, 7))
                assertEquals(archiveAuthorId, senderJid(database, 12))
                assertEquals("Luca", contactName(contactsDatabase, archiveAuthorJid))
            }
        }
    }

    private fun fromMe(
        database: SQLiteDatabase,
        messageId: Long,
    ): Long =
        database.rawQuery("SELECT from_me FROM message WHERE _id = ?", arrayOf(messageId.toString())).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getLong(0)
        }

    private fun senderJid(
        database: SQLiteDatabase,
        messageId: Long,
    ): Long =
        database.rawQuery(
            "SELECT sender_jid_row_id FROM message WHERE _id = ?",
            arrayOf(messageId.toString()),
        ).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getLong(0)
        }

    private fun jidId(
        database: SQLiteDatabase,
        jid: String,
    ): Long =
        database.rawQuery("SELECT _id FROM jid WHERE raw_string = ?", arrayOf(jid)).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getLong(0)
        }

    private fun contactName(
        database: SQLiteDatabase,
        jid: String,
    ): String =
        database.rawQuery("SELECT display_name FROM wa_contacts WHERE jid = ?", arrayOf(jid)).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getString(0)
        }
}
