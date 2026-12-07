package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ArchiveChatMatcherTest {
    @Test
    fun countsOnlyDistinctRootMessagesMatchingIdSenderAndTimestamp() =
        runBlocking {
            SQLiteDatabase.create(null).use { database ->
                database.execSQL("ATTACH DATABASE ':memory:' AS archive_source")
                database.execSQL("CREATE TABLE message (chat_row_id INTEGER, key_id TEXT, from_me INTEGER, timestamp INTEGER)")
                database.execSQL(
                    "CREATE TABLE archive_source.message (chat_row_id INTEGER, key_id TEXT, from_me INTEGER, timestamp INTEGER)",
                )
                database.execSQL(
                    "INSERT INTO message VALUES (1, 'a', 1, 100), (1, 'b', 0, 200), (2, 'c', 1, 300), (1, '', 1, 400)",
                )
                database.execSQL(
                    "INSERT INTO archive_source.message VALUES " +
                        "(3, 'a', 1, 100), (3, 'a', 1, 100), (3, 'b', 1, 200), " +
                        "(3, 'c', 1, 300), (3, '', 1, 400), (3, 'b', 0, 201), (4, 'b', 0, 200)",
                )

                assertEquals(1, ArchiveChatMatcher.countMatchingRootMessagesUpToFive(database, 1, 3))
                assertEquals(0, ArchiveChatMatcher.countMatchingRootMessagesUpToFive(database, 2, 4))
                assertEquals(1, ArchiveChatMatcher.countMatchingRootMessagesUpToFive(database, 1, 4))

                repeat(6) { index ->
                    val id = "shared-$index"
                    database.execSQL("INSERT INTO message VALUES (5, ?, 0, 100)", arrayOf(id))
                    database.execSQL("INSERT INTO archive_source.message VALUES (6, ?, 0, 100)", arrayOf(id))
                }
                assertEquals(5, ArchiveChatMatcher.countMatchingRootMessagesUpToFive(database, 5, 6))
            }
        }
}
