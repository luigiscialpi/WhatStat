package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import it.luigiscialpi.chatstat.data.lite.LiteSchema
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ArchiveChatMergePlannerTest {
    @Test
    fun requiresExplicitDecisionForUnknownAccountsDespiteOverlappingMessages() =
        runBlocking {
            SQLiteDatabase.create(null).use { database ->
                createFixture(database)
                database.execSQL(
                    "INSERT INTO main.message (chat_row_id, timestamp, from_me, key_id, root_id_reliable) VALUES (1, 10, 0, 'same', 1)",
                )
                database.execSQL("INSERT INTO archive_source.message VALUES (10, 'same', 0, 10)")

                val rootPlan = ArchiveChatMergePlanner.plan(database, ArchiveSource.ROOT, emptyMap()).single()
                assertEquals(ArchiveChatDefault.SKIP, rootPlan.default)
                assertEquals(1, rootPlan.candidates.single().sharedRootMessages)
                assertNull(rootPlan.defaultTargetChatId)

                val litePlan = ArchiveChatMergePlanner.plan(database, ArchiveSource.LITE, emptyMap()).single()
                assertEquals(ArchiveChatDefault.SKIP, litePlan.default)
                assertEquals(0, litePlan.candidates.single().sharedRootMessages)
            }
        }

    @Test
    fun defaultsToMergeOnlyForOneVerifiedAccountMatch() =
        runBlocking {
            SQLiteDatabase.create(null).use { database ->
                createFixture(database)
                database.execSQL("INSERT INTO lite_chat_metadata (chat_id, import_timestamp, account_key) VALUES (1, 1, 'account-a')")
                val same = ArchiveChatMergePlanner.plan(database, ArchiveSource.ROOT, mapOf(10L to "account-a")).single()
                assertEquals(ArchiveChatDefault.MERGE, same.default)
                assertEquals(1L, same.defaultTargetChatId)

                database.execSQL("UPDATE archive_source.jid SET raw_string = 'other@s.whatsapp.net' WHERE _id = 1")
                val sameKeyDifferentJid = ArchiveChatMergePlanner.plan(database, ArchiveSource.ROOT, mapOf(10L to "account-a")).single()
                assertEquals(ArchiveChatDefault.SKIP, sameKeyDifferentJid.default)
                database.execSQL("UPDATE archive_source.jid SET raw_string = 'alice@s.whatsapp.net' WHERE _id = 1")

                val different = ArchiveChatMergePlanner.plan(database, ArchiveSource.ROOT, mapOf(10L to "account-b")).single()
                assertEquals(ArchiveChatDefault.ADD, different.default)

                database.execSQL("INSERT INTO chat (_id, jid_row_id, import_key) VALUES (2, 1, 'rootjid:alice')")
                val unknownCandidate = ArchiveChatMergePlanner.plan(database, ArchiveSource.ROOT, mapOf(10L to "account-b")).single()
                assertEquals(ArchiveChatDefault.SKIP, unknownCandidate.default)
                database.execSQL("INSERT INTO lite_chat_metadata (chat_id, import_timestamp, account_key) VALUES (2, 1, 'account-a')")
                val ambiguous = ArchiveChatMergePlanner.plan(database, ArchiveSource.ROOT, mapOf(10L to "account-a")).single()
                assertEquals(ArchiveChatDefault.SKIP, ambiguous.default)
            }
        }

    @Test
    fun ignoresUnreliableExistingIdsAndAddsNewChat() =
        runBlocking {
            SQLiteDatabase.create(null).use { database ->
                createFixture(database)
                database.execSQL("INSERT INTO message (chat_row_id, timestamp, from_me, key_id) VALUES (1, 10, 0, 'sender name')")
                database.execSQL("INSERT INTO archive_source.message VALUES (10, 'sender name', 0, 10)")
                database.execSQL("INSERT INTO archive_source.jid VALUES (2, 'new@s.whatsapp.net')")
                database.execSQL("INSERT INTO archive_source.chat VALUES (20, 2, 'rootjid:new', 'New')")
                val plan = ArchiveChatMergePlanner.plan(database, ArchiveSource.ROOT, emptyMap())
                assertEquals(0, plan.first().candidates.single().sharedRootMessages)
                assertEquals(ArchiveChatDefault.SKIP, plan.first().default)
                assertEquals(ArchiveChatDefault.ADD, plan.last().default)
            }
        }

    private fun createFixture(database: SQLiteDatabase) {
        LiteSchema.create(database)
        ArchiveMergeSchema.migrate(database)
        database.execSQL("INSERT INTO jid (_id, raw_string) VALUES (1, 'alice@s.whatsapp.net')")
        database.execSQL("INSERT INTO chat (_id, jid_row_id, import_key) VALUES (1, 1, 'rootjid:alice')")
        database.execSQL("ATTACH DATABASE ':memory:' AS archive_source")
        database.execSQL("CREATE TABLE archive_source.jid (_id INTEGER PRIMARY KEY, raw_string TEXT)")
        database.execSQL("CREATE TABLE archive_source.chat (_id INTEGER PRIMARY KEY, jid_row_id INTEGER, import_key TEXT, subject TEXT)")
        database.execSQL("CREATE TABLE archive_source.message (chat_row_id INTEGER, key_id TEXT, from_me INTEGER, timestamp INTEGER)")
        database.execSQL("INSERT INTO archive_source.jid VALUES (1, 'alice@s.whatsapp.net')")
        database.execSQL("INSERT INTO archive_source.chat VALUES (10, 1, 'rootjid:alice', 'Alice')")
    }
}
