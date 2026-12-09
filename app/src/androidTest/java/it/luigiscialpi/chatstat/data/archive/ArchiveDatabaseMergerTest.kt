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
class ArchiveDatabaseMergerTest {
    @Test
    fun mergesAThenAAndBWithoutLosingExistingChatOrDuplicatingCalls() {
        val first = createSource(includeB = false)
        val second = createSource(includeB = true)
        try {
            SQLiteDatabase.create(null).use { database ->
                createTarget(database)
                database.execSQL("INSERT INTO jid (_id, raw_string) VALUES (1, 'other@s.whatsapp.net')")
                database.execSQL("INSERT INTO chat (_id, jid_row_id, import_key) VALUES (5, 1, 'other')")
                database.execSQL("INSERT INTO message (_id, chat_row_id, timestamp, text_data) VALUES (55, 5, 5, 'keep')")
                database.execSQL("INSERT INTO lite_chat_metadata (chat_id, import_timestamp) VALUES (5, 7)")

                attach(database, first)
                merge(database, listOf(ArchiveChatDecision(10, ArchiveChatAction.ADD)), 100)
                val aId = scalar(database, "SELECT _id FROM chat WHERE import_key = 'rootjid:alice'")
                database.execSQL("DETACH DATABASE archive_source")

                attach(database, second)
                merge(
                    database,
                    listOf(
                        ArchiveChatDecision(10, ArchiveChatAction.MERGE, aId),
                        ArchiveChatDecision(20, ArchiveChatAction.ADD),
                    ),
                    200,
                )
                val bId = scalar(database, "SELECT _id FROM chat WHERE import_key = 'rootjid:bob'")

                assertEquals(3L, scalar(database, "SELECT COUNT(*) FROM chat"))
                assertEquals(2L, scalar(database, "SELECT COUNT(*) FROM message WHERE chat_row_id = $aId"))
                assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM message WHERE chat_row_id = $bId"))
                assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM message WHERE chat_row_id = 5 AND text_data = 'keep'"))
                assertEquals(7L, scalar(database, "SELECT import_timestamp FROM lite_chat_metadata WHERE chat_id = 5"))
                assertEquals(200L, scalar(database, "SELECT import_timestamp FROM lite_chat_metadata WHERE chat_id = $aId"))
                assertEquals(200L, scalar(database, "SELECT import_timestamp FROM lite_chat_metadata WHERE chat_id = $bId"))
                assertEquals(2L, scalar(database, "SELECT COUNT(*) FROM call_log"))
                assertEquals(2L, scalar(database, "SELECT COUNT(*) FROM call_log_participant_v3"))
                assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM lite_call_metadata WHERE chat_id = $aId AND root_call_id = 9"))
                assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM lite_call_metadata WHERE chat_id = $bId AND root_call_id = 19"))
                assertEquals(
                    1L,
                    scalar(
                        database,
                        "SELECT COUNT(*) FROM message_media WHERE file_path = 'old.jpg' AND message_row_id IN " +
                            "(SELECT _id FROM message WHERE chat_row_id = $aId)",
                    ),
                )
                assertEquals(
                    scalar(database, "SELECT _id FROM message WHERE chat_row_id = $aId ORDER BY timestamp DESC LIMIT 1"),
                    scalar(database, "SELECT last_message_row_id FROM chat WHERE _id = $aId"),
                )
            }
        } finally {
            first.delete()
            second.delete()
        }
    }

    @Test
    fun fullRootImportSkipsOwnedCallsOfSkippedChatsAndKeepsUnownedCallsOnce() {
        val source = createSource(includeB = true)
        try {
            SQLiteDatabase.openDatabase(source.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
                database.execSQL("INSERT INTO jid (_id, raw_string) VALUES (9, 'unmatched@s.whatsapp.net')")
                database.execSQL("INSERT INTO call_log (_id, jid_row_id, timestamp) VALUES (29, 9, 30)")
            }
            SQLiteDatabase.create(null).use { database ->
                createTarget(database)
                attach(database, source)
                val decisions =
                    listOf(
                        ArchiveChatDecision(10, ArchiveChatAction.ADD),
                        ArchiveChatDecision(20, ArchiveChatAction.SKIP),
                    )
                merge(database, decisions, 100, fullArchiveId = "root-a")
                val skipAll = decisions.map { ArchiveChatDecision(it.incomingChatId, ArchiveChatAction.SKIP) }
                merge(database, skipAll, 200, fullArchiveId = "root-a")
                assertEquals(2L, scalar(database, "SELECT COUNT(*) FROM call_log"))
                assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM lite_call_metadata WHERE root_call_id = 9"))
                assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM lite_unowned_call_metadata WHERE root_call_id = 29"))
                assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM call_log_participant_v3"))
                assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM jid WHERE raw_string = 'bob@s.whatsapp.net'"))
                assertEquals(
                    1L,
                    scalar(
                        database,
                        "SELECT COUNT(*) FROM call_log WHERE jid_row_id = " +
                            "(SELECT _id FROM jid WHERE raw_string = 'unmatched@s.whatsapp.net')",
                    ),
                )
            }
        } finally {
            source.delete()
        }
    }

    @Test
    fun fullLiteImportKeepsOwnedAndGlobalCallsSeparateAcrossExports() {
        val source = createSource(includeB = true)
        try {
            SQLiteDatabase.openDatabase(source.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
                ArchiveMergeSchema.migrate(database)
                // The global call shares a JID with a chat, but the explicit marker takes precedence.
                database.execSQL("INSERT INTO call_log (_id, jid_row_id) VALUES (29, 7)")
                database.execSQL(
                    "INSERT INTO lite_unowned_call_metadata (call_id, archive_id, source_call_id, root_call_id) " +
                        "VALUES (29, 'origin', 129, 129)",
                )
            }
            SQLiteDatabase.create(null).use { database ->
                createTarget(database)
                attach(database, source)
                val decisions = listOf(ArchiveChatDecision(10, ArchiveChatAction.ADD), ArchiveChatDecision(20, ArchiveChatAction.ADD))
                merge(database, decisions, 100, ArchiveSource.LITE, fullArchiveId = "lite-a")
                assertEquals(3L, scalar(database, "SELECT COUNT(*) FROM call_log"))
                assertEquals(2L, scalar(database, "SELECT COUNT(*) FROM lite_call_metadata"))
                val globalCall = scalar(database, "SELECT call_id FROM lite_unowned_call_metadata WHERE root_call_id = 129")

                val skipAll = decisions.map { ArchiveChatDecision(it.incomingChatId, ArchiveChatAction.SKIP) }
                merge(database, skipAll, 200, ArchiveSource.LITE, fullArchiveId = "lite-b")
                assertEquals(3L, scalar(database, "SELECT COUNT(*) FROM call_log"))
                assertEquals(2L, scalar(database, "SELECT COUNT(*) FROM call_log_participant_v3"))
                assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM lite_unowned_call_metadata WHERE call_id = $globalCall"))
            }
        } finally {
            source.delete()
        }
    }

    @Test
    fun allowsDistinctAccountsAndReplacesOnlyConfirmedChat() {
        val source = createSource(includeB = true)
        try {
            SQLiteDatabase.create(null).use { database ->
                createTarget(database)
                attach(database, source)
                merge(
                    database,
                    listOf(
                        ArchiveChatDecision(10, ArchiveChatAction.ADD, accountKey = "account-a"),
                        ArchiveChatDecision(20, ArchiveChatAction.SKIP),
                    ),
                    100,
                )
                val firstId = scalar(database, "SELECT _id FROM chat")
                merge(
                    database,
                    listOf(
                        ArchiveChatDecision(10, ArchiveChatAction.ADD, accountKey = "account-b"),
                        ArchiveChatDecision(20, ArchiveChatAction.ADD),
                    ),
                    200,
                )
                val secondId = scalar(database, "SELECT MAX(_id) FROM chat WHERE import_key = 'rootjid:alice'")
                assertEquals(2L, scalar(database, "SELECT COUNT(*) FROM chat WHERE import_key = 'rootjid:alice'"))
                assertEquals(1L, scalar(database, "SELECT COUNT(DISTINCT jid_row_id) FROM chat WHERE import_key = 'rootjid:alice'"))
                assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM lite_call_metadata WHERE chat_id = $firstId"))
                assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM lite_call_metadata WHERE chat_id = $secondId"))
                database.execSQL("INSERT INTO message (chat_row_id, timestamp, key_id) VALUES ($firstId, 500, 'remove')")
                merge(
                    database,
                    listOf(
                        ArchiveChatDecision(10, ArchiveChatAction.REPLACE, firstId, "account-a"),
                        ArchiveChatDecision(20, ArchiveChatAction.SKIP),
                    ),
                    300,
                )
                assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM message WHERE chat_row_id = $firstId AND key_id = 'remove'"))
                assertEquals(2L, scalar(database, "SELECT COUNT(*) FROM message WHERE chat_row_id = $secondId"))
                assertEquals(3L, scalar(database, "SELECT COUNT(*) FROM call_log"))
                assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM lite_call_metadata WHERE chat_id = $secondId"))
            }
        } finally {
            source.delete()
        }
    }

    @Test
    fun rollsBackAllChatsWhenLaterChatFails() {
        val source = createSource(includeB = true)
        try {
            SQLiteDatabase.openDatabase(source.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
                database.execSQL("INSERT INTO message (_id, chat_row_id, timestamp, key_id) VALUES (22, 20, 22, 'b1')")
            }
            SQLiteDatabase.create(null).use { database ->
                createTarget(database)
                attach(database, source)
                try {
                    merge(
                        database,
                        listOf(
                            ArchiveChatDecision(10, ArchiveChatAction.ADD),
                            ArchiveChatDecision(20, ArchiveChatAction.ADD),
                        ),
                        100,
                    )
                    fail("Expected ambiguous message ID to be rejected")
                } catch (e: IOException) {
                    assertEquals("Archive contains ambiguous Root message IDs: 1", e.message)
                }
                assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM chat"))
                assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM message"))
                assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM jid"))
                assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM call_log"))
            }
        } finally {
            source.delete()
        }
    }

    @Test
    fun skippedChatsDoNotRequireAmbiguousCallOwnership() {
        val source = createSource(includeB = false)
        try {
            SQLiteDatabase.openDatabase(source.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
                database.execSQL("INSERT INTO call_log (_id, jid_row_id) VALUES (10, 999)")
            }
            SQLiteDatabase.create(null).use { database ->
                createTarget(database)
                attach(database, source)
                merge(database, listOf(ArchiveChatDecision(10, ArchiveChatAction.SKIP)), 100)
                assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM chat"))
                assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM call_log"))
            }
        } finally {
            source.delete()
        }
    }

    @Test
    fun rejectsDuplicateRootCallIdsInLiteSource() {
        val source = createSource(includeB = false)
        try {
            SQLiteDatabase.openDatabase(source.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
                ArchiveMergeSchema.migrate(database)
                database.execSQL("UPDATE lite_call_metadata SET root_call_id = 42 WHERE call_id = 9")
                database.execSQL("INSERT INTO call_log (_id, jid_row_id) VALUES (10, 7)")
                database.execSQL("INSERT INTO lite_call_metadata (call_id, chat_id, root_call_id) VALUES (10, 10, 42)")
            }
            SQLiteDatabase.create(null).use { database ->
                createTarget(database)
                attach(database, source)
                try {
                    merge(database, listOf(ArchiveChatDecision(10, ArchiveChatAction.ADD)), 100, ArchiveSource.LITE)
                    fail("Expected ambiguous Root call ID to be rejected")
                } catch (e: IOException) {
                    assertEquals("Archive contains ambiguous Root call IDs: 1", e.message)
                }
                assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM chat"))
                assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM call_log"))
            }
        } finally {
            source.delete()
        }
    }

    @Test
    fun failedPreparationPreservesMainTablesWithTemporaryNames() {
        val source = createSource(includeB = false)
        try {
            SQLiteDatabase.openDatabase(source.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
                database.execSQL("INSERT INTO call_log (_id, jid_row_id) VALUES (10, 999)")
            }
            SQLiteDatabase.create(null).use { database ->
                createTarget(database)
                database.execSQL("CREATE TABLE archive_merge_jid (id INTEGER)")
                attach(database, source)
                database.beginTransaction()
                try {
                    try {
                        ArchiveDatabaseMerger.merge(
                            database,
                            ArchiveSource.ROOT,
                            listOf(ArchiveChatDecision(10, ArchiveChatAction.ADD)),
                            100,
                        )
                        fail("Expected ambiguous call ownership to be rejected")
                    } catch (e: IOException) {
                        assertEquals("Archive contains calls with ambiguous chat ownership: 1", e.message)
                    }
                    assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM sqlite_master WHERE name = 'archive_merge_jid'"))
                } finally {
                    database.endTransaction()
                }
            }
        } finally {
            source.delete()
        }
    }

    private fun createTarget(database: SQLiteDatabase) {
        LiteSchema.create(database)
        LiteSchema.createIndexes(database)
        ArchiveMergeSchema.migrate(database)
    }

    private fun createSource(includeB: Boolean): File {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File(context.cacheDir, "archive_database_merge_${UUID.randomUUID()}.db")
        SQLiteDatabase.openOrCreateDatabase(source, null).use { database ->
            LiteSchema.create(database)
            LiteSchema.ensureColumnExists(database, "message_media", "media_duration", "INTEGER")
            database.execSQL("INSERT INTO jid (_id, raw_string) VALUES (7, 'alice@s.whatsapp.net')")
            database.execSQL("INSERT INTO chat (_id, jid_row_id, import_key) VALUES (10, 7, 'rootjid:alice')")
            database.execSQL("INSERT INTO message (_id, chat_row_id, timestamp, key_id) VALUES (11, 10, 10, 'a1')")
            database.execSQL("INSERT INTO message_media (message_row_id, file_path) VALUES (11, 'old.jpg')")
            database.execSQL("INSERT INTO call_log (_id, jid_row_id, timestamp, group_jid_row_id) VALUES (9, 7, 10, 0)")
            database.execSQL("INSERT INTO call_log_participant_v3 (_id, call_log_row_id, jid_row_id) VALUES (9, 9, 7)")
            if (includeB) {
                database.execSQL("INSERT INTO message (_id, chat_row_id, timestamp, key_id) VALUES (12, 10, 20, 'a2')")
                database.execSQL("INSERT INTO jid (_id, raw_string) VALUES (8, 'bob@s.whatsapp.net')")
                database.execSQL("INSERT INTO chat (_id, jid_row_id, import_key) VALUES (20, 8, 'rootjid:bob')")
                database.execSQL("INSERT INTO message (_id, chat_row_id, timestamp, key_id) VALUES (21, 20, 20, 'b1')")
                database.execSQL("INSERT INTO call_log (_id, jid_row_id, timestamp, group_jid_row_id) VALUES (19, 8, 20, 0)")
                database.execSQL("INSERT INTO call_log_participant_v3 (_id, call_log_row_id, jid_row_id) VALUES (19, 19, 8)")
            }
        }
        return source
    }

    private fun attach(
        database: SQLiteDatabase,
        source: File,
    ) {
        database.execSQL("ATTACH DATABASE ? AS archive_source", arrayOf(source.absolutePath))
    }

    private fun merge(
        database: SQLiteDatabase,
        decisions: List<ArchiveChatDecision>,
        createdAtMs: Long,
        source: ArchiveSource = ArchiveSource.ROOT,
        fullArchiveId: String? = null,
    ) {
        database.beginTransaction()
        try {
            ArchiveDatabaseMerger.merge(
                database,
                source,
                decisions,
                createdAtMs,
                fullArchiveId.orEmpty(),
                includeUnownedCalls = fullArchiveId != null,
            )
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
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
