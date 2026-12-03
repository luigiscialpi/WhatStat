package it.luigiscialpi.chatstat.perf

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import it.luigiscialpi.chatstat.data.db.DatabaseProvider
import it.luigiscialpi.chatstat.data.db.dao.ContactDao
import it.luigiscialpi.chatstat.data.db.dao.MessageDao
import it.luigiscialpi.chatstat.data.db.model.WordMessageResult
import it.luigiscialpi.chatstat.data.repository.resolveWordMessageChatNames
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.regex.Pattern

@RunWith(AndroidJUnit4::class)
class WordSearchParityTest {
    @Test
    fun analyticsRepositoryResolvesGroupFromInstalledRootDatabase() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val entryPoint = EntryPointAccessors.fromApplication(context, C7RepositoryEntryPoint::class.java)
            val activeDatabase = entryPoint.activeDatabaseProvider()
            assertFalse("C-7 device check expects Root mode", activeDatabase.isLiteMode)
            val whatsAppDatabase = entryPoint.whatsAppDatabase()
            whatsAppDatabase.open(File(context.filesDir, "msgstore.db"), File(context.filesDir, "wa.db"))

            try {
                val database = activeDatabase.getMsgDb()
                val fixture = findGroupMessage(database)
                assertNotNull("No searchable group found in Root DB", fixture)
                val selected = requireNotNull(fixture)
                for (caseSensitive in listOf(false, true)) {
                    for (exactMatch in listOf(false, true)) {
                        for (onlyQuestions in listOf(false, true)) {
                            for (multiWordMode in 0..2) {
                                val rawMessages =
                                    entryPoint.messageDao().searchWordMessages(
                                        selected.term,
                                        selected.senderJid,
                                        chatId = selected.chatId,
                                        isCaseSensitive = caseSensitive,
                                        isExactMatch = exactMatch,
                                        onlyQuestions = onlyQuestions,
                                        multiWordMode = multiWordMode,
                                    )
                                val expected =
                                    resolveWordMessageChatNames(rawMessages) { jids ->
                                        entryPoint.contactDao().resolveContactNames(jids)
                                    }
                                val actual =
                                    entryPoint.analyticsRepository().getWordMessages(
                                        selected.term,
                                        selected.senderJid,
                                        chatId = selected.chatId,
                                        isCaseSensitive = caseSensitive,
                                        isExactMatch = exactMatch,
                                        onlyQuestions = onlyQuestions,
                                        multiWordMode = multiWordMode,
                                    )

                                assertEquals(
                                    "repository options $caseSensitive/$exactMatch/$onlyQuestions/$multiWordMode",
                                    expected,
                                    actual,
                                )
                                if (!caseSensitive && !exactMatch && !onlyQuestions && multiWordMode == 0) {
                                    assertTrue("Expected preview rows from group ${selected.chatJid}", actual.isNotEmpty())
                                    assertTrue(actual.all { it.chatDisplayName != selected.chatJid })
                                }
                            }
                        }
                    }
                }
            } finally {
                whatsAppDatabase.close()
            }
        }

    @Test
    fun matchesLegacyWordSearchOnRootAndLiteSmallDatabases() {
        for (schema in arrayOf("root", "lite")) {
            withWritableSmallDatabase(schema) { database ->
                val fixture = insertFixture(database)
                val provider = PerfDatabaseProvider(database)
                val dao = MessageDao(provider)
                val contactDao = ContactDao(provider)

                for (caseSensitive in listOf(false, true)) {
                    for (exactMatch in listOf(false, true)) {
                        for (onlyQuestions in listOf(false, true)) {
                            for (multiWordMode in 0..2) {
                                val word = "ciao casa"
                                val expectedCounts =
                                    legacyFrequency(
                                        fixture.messages,
                                        word,
                                        caseSensitive,
                                        exactMatch,
                                        onlyQuestions,
                                        multiWordMode,
                                    )
                                val actualCounts =
                                    dao.searchWordFrequency(
                                        word,
                                        chatId = fixture.chatId,
                                        isCaseSensitive = caseSensitive,
                                        isExactMatch = exactMatch,
                                        onlyQuestions = onlyQuestions,
                                        multiWordMode = multiWordMode,
                                    ).associate { it.jid to it.count }
                                assertEquals(
                                    "frequency $schema/$caseSensitive/$exactMatch/$onlyQuestions/$multiWordMode",
                                    expectedCounts,
                                    actualCounts,
                                )

                                for (senderJid in listOf("me@s.whatsapp.net", fixture.senderJid)) {
                                    val expectedMessages =
                                        legacyMessages(
                                            fixture.messages,
                                            senderJid,
                                            word,
                                            caseSensitive,
                                            exactMatch,
                                            onlyQuestions,
                                            multiWordMode,
                                            fixture.chatId,
                                            fixture.chatJid,
                                        )
                                    val actualMessages =
                                        dao.searchWordMessages(
                                            word,
                                            senderJid,
                                            chatId = fixture.chatId,
                                            isCaseSensitive = caseSensitive,
                                            isExactMatch = exactMatch,
                                            onlyQuestions = onlyQuestions,
                                            multiWordMode = multiWordMode,
                                        )
                                    assertEquals(
                                        "messages $schema/$senderJid/$caseSensitive/$exactMatch/$onlyQuestions/$multiWordMode",
                                        expectedMessages,
                                        actualMessages,
                                    )
                                }
                            }
                        }
                    }
                }

                val rawGroupMessages =
                    dao.searchWordMessages("ciao", fixture.senderJid, chatId = fixture.chatId)
                assertTrue(rawGroupMessages.isNotEmpty())
                assertTrue(rawGroupMessages.all { it.chatDisplayName == fixture.chatJid })

                val resolved =
                    resolveWordMessageChatNames(rawGroupMessages) { jids ->
                        assertEquals(listOf(fixture.chatJid), jids)
                        contactDao.resolveContactNames(jids)
                    }
                val legacyResolved =
                    rawGroupMessages.map { message ->
                        val name = contactDao.resolveContactName(message.chatDisplayName) ?: message.chatDisplayName.substringBefore("@")
                        message.copy(chatDisplayName = name)
                    }
                assertEquals("subjectless group name $schema", legacyResolved, resolved)
                assertTrue("subjectless group name must resolve from jid.user", resolved.all { it.chatDisplayName == "c7-group" })
            }
        }
    }

    private fun legacyFrequency(
        messages: List<FixtureMessage>,
        word: String,
        isCaseSensitive: Boolean,
        isExactMatch: Boolean,
        onlyQuestions: Boolean,
        multiWordMode: Int,
    ): Map<String, Int> {
        val terms = if (multiWordMode == 0) listOf(word) else word.split(" ").filter { it.isNotBlank() }
        val counts = linkedMapOf<String, Int>()
        messages.forEach { message ->
            if (onlyQuestions && !message.text.contains("?")) return@forEach
            val occurrences = terms.map { legacyCountOccurrences(message.text, it, isCaseSensitive, isExactMatch) }
            val matches = if (multiWordMode == 2) occurrences.any { it > 0 } else occurrences.all { it > 0 }
            if (!matches) return@forEach
            val jid = if (message.fromMe) "me@s.whatsapp.net" else message.senderJid
            val increment = if (multiWordMode == 0) occurrences.sum() else 1
            counts[jid] = (counts[jid] ?: 0) + increment
        }
        return counts
    }

    private fun legacyMessages(
        messages: List<FixtureMessage>,
        senderJid: String,
        word: String,
        isCaseSensitive: Boolean,
        isExactMatch: Boolean,
        onlyQuestions: Boolean,
        multiWordMode: Int,
        chatId: Long,
        chatJid: String,
    ): List<WordMessageResult> {
        val terms = if (multiWordMode == 0) listOf(word) else word.split(" ").filter { it.isNotBlank() }
        return messages
            .filter { message ->
                val jid = if (message.fromMe) "me@s.whatsapp.net" else message.senderJid
                val occurrences = terms.map { legacyCountOccurrences(message.text, it, isCaseSensitive, isExactMatch) }
                val matches = if (multiWordMode == 2) occurrences.any { it > 0 } else occurrences.all { it > 0 }
                jid == senderJid && (!onlyQuestions || message.text.contains("?")) && matches
            }.sortedByDescending { it.timestamp }
            .map { message -> WordMessageResult(message.text, message.timestamp, chatId, chatJid) }
    }

    private fun legacyCountOccurrences(
        text: String,
        term: String,
        isCaseSensitive: Boolean,
        isExactMatch: Boolean,
    ): Int {
        if (isExactMatch) {
            val flags = if (isCaseSensitive) 0 else Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
            val matcher = Pattern.compile("(?<!\\p{L})${Pattern.quote(term)}(?!\\p{L})", flags).matcher(text)
            var count = 0
            while (matcher.find()) count++
            return count
        }

        val haystack = if (isCaseSensitive) text else text.lowercase()
        val needle = if (isCaseSensitive) term else term.lowercase()
        var count = 0
        var index = 0
        while (true) {
            val found = haystack.indexOf(needle, index)
            if (found == -1) return count
            count++
            index = found + 1
        }
    }

    private fun insertFixture(database: SQLiteDatabase): Fixture {
        val chatJid = "c7-group@g.us"
        val senderJid = "c7-sender@s.whatsapp.net"
        val chatJidId = insertJid(database, chatJid, "c7-group")
        val senderJidId = insertJid(database, senderJid, "c7-sender")
        database.execSQL("INSERT INTO chat (jid_row_id, subject, group_type) VALUES (?, NULL, 1)", arrayOf(chatJidId))
        val chatId =
            database.rawQuery("SELECT last_insert_rowid()", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getLong(0)
            }
        val messages =
            listOf(
                FixtureMessage(true, 1_700_000_000_001, "me@s.whatsapp.net", "ciao casa? ciao casa!"),
                FixtureMessage(false, 1_700_000_000_002, senderJid, "Ciao casale casa"),
                FixtureMessage(false, 1_700_000_000_003, senderJid, "ciao-casa? a+b Ciao"),
                FixtureMessage(
                    true,
                    1_700_000_000_004,
                    "me@s.whatsapp.net",
                    "non cercare ciao senza domanda",
                ),
            )
        messages.forEach { message ->
            database.execSQL(
                """
                INSERT INTO message (
                    chat_row_id, from_me, sender_jid_row_id, timestamp, message_type, text_data, key_id
                ) VALUES (?, ?, ?, ?, 0, ?, ?)
                """.trimIndent(),
                arrayOf(
                    chatId,
                    if (message.fromMe) 1 else 0,
                    if (message.fromMe) 0 else senderJidId,
                    message.timestamp,
                    message.text,
                    "c7-${message.timestamp}",
                ),
            )
        }
        return Fixture(chatId, chatJid, senderJid, messages)
    }

    private fun findGroupMessage(database: SQLiteDatabase): DeviceFixture? =
        database.rawQuery(
            """
            SELECT
                c._id,
                cj.raw_string,
                m.text_data,
                CASE
                    WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
                    WHEN rj.raw_string IS NOT NULL THEN rj.raw_string
                    WHEN sj.raw_string IS NOT NULL THEN sj.raw_string
                    ELSE COALESCE(cj.raw_string, 'unknown')
                END AS sender_jid
            FROM message m
            JOIN chat c ON c._id = m.chat_row_id
            JOIN jid cj ON cj._id = c.jid_row_id
            LEFT JOIN jid sj ON m.sender_jid_row_id = sj._id AND m.sender_jid_row_id > 0
            LEFT JOIN jid_map jm ON jm.lid_row_id = sj._id
            LEFT JOIN jid rj ON rj._id = jm.jid_row_id
            WHERE cj.raw_string LIKE '%@g.us'
                AND m.message_type = 0
                AND m.text_data IS NOT NULL
                AND length(m.text_data) > 0
            LIMIT 100
            """.trimIndent(),
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val text = cursor.getString(2) ?: continue
                val term = Regex("[\\p{L}0-9]{3,}").find(text)?.value ?: continue
                return@use DeviceFixture(cursor.getLong(0), cursor.getString(1), term, cursor.getString(3))
            }
            null
        }

    private fun insertJid(
        database: SQLiteDatabase,
        raw: String,
        user: String,
    ): Long {
        val server = if (raw.endsWith("@g.us")) "g.us" else "s.whatsapp.net"
        database.execSQL("INSERT INTO jid (raw_string, server, user) VALUES (?, ?, ?)", arrayOf(raw, server, user))
        return database.rawQuery("SELECT last_insert_rowid()", null).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getLong(0)
        }
    }

    private fun withWritableSmallDatabase(
        schema: String,
        block: (SQLiteDatabase) -> Unit,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val externalFile = File(requireNotNull(context.getExternalFilesDir("perf")), "${schema}_S.db")
        val internalFile = File(context.cacheDir, "perf/${schema}_S-c7.db")
        assertTrue("Missing ${externalFile.name}; push it to ${externalFile.parent}", externalFile.isFile)
        internalFile.parentFile?.mkdirs()
        externalFile.copyTo(internalFile, overwrite = true)
        val database = SQLiteDatabase.openDatabase(internalFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            block(database)
        } finally {
            database.close()
            internalFile.delete()
        }
    }

    private class PerfDatabaseProvider(
        private val database: SQLiteDatabase,
    ) : DatabaseProvider {
        override fun getMsgDb(): SQLiteDatabase = database

        override fun getWaDb(): SQLiteDatabase? = null

        override fun isOpen(): Boolean = database.isOpen
    }

    private data class Fixture(
        val chatId: Long,
        val chatJid: String,
        val senderJid: String,
        val messages: List<FixtureMessage>,
    )

    private data class FixtureMessage(
        val fromMe: Boolean,
        val timestamp: Long,
        val senderJid: String,
        val text: String,
    )

    private data class DeviceFixture(
        val chatId: Long,
        val chatJid: String,
        val term: String,
        val senderJid: String,
    )
}
