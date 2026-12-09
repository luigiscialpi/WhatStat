package it.luigiscialpi.chatstat.data.lite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMergeMatcherTest {
    private val minute = 60_000L

    @Test
    fun `normalizeName removes diacritics directional marks and extra spaces`() {
        val raw = " \u200EMat\u00EClde\u200F   Città  "
        assertEquals("matilde citta", ChatMergeMatcher.normalizeName(raw))
    }

    @Test
    fun `selectMessagesToAppend appends all when existing chat is empty`() {
        val incoming =
            listOf(
                IncomingMergeMessage(0, 100 * minute, true, "Me", "ciao", 0),
                IncomingMergeMessage(1, 101 * minute, false, "Matilde", "hey", 0),
            )
        val result =
            ChatMergeMatcher.selectMessagesToAppend(
                incoming = incoming,
                existingMaxTimestampMillis = null,
                existingBoundaryMessages = emptyList(),
                isGroup = false,
            )
        assertEquals(2, result.size)
    }

    @Test
    fun `selectMessagesToAppend handles no overlap full overlap and partial overlap`() {
        val tMax = 200 * minute
        val existingAtBoundary =
            listOf(
                ChatMergeMatcher.computeBoundaryKey(false, "Matilde", "vecchio", 0, false),
            )

        val noOverlap =
            listOf(
                IncomingMergeMessage(0, 201 * minute, true, "Me", "nuovo 1", 0),
                IncomingMergeMessage(1, 202 * minute, false, "Matilde", "nuovo 2", 0),
            )
        assertEquals(
            2,
            ChatMergeMatcher.selectMessagesToAppend(noOverlap, tMax, existingAtBoundary, false).size,
        )

        val fullOverlap =
            listOf(
                IncomingMergeMessage(0, 190 * minute, true, "Me", "antico", 0),
                IncomingMergeMessage(1, 200 * minute, false, "Matilde", "vecchio", 0),
            )
        assertEquals(
            0,
            ChatMergeMatcher.selectMessagesToAppend(fullOverlap, tMax, existingAtBoundary, false).size,
        )

        val partialOverlap = fullOverlap + noOverlap
        val appended = ChatMergeMatcher.selectMessagesToAppend(partialOverlap, tMax, existingAtBoundary, false)
        assertEquals(listOf("nuovo 1", "nuovo 2"), appended.map { it.textData })
    }

    @Test
    fun `boundary minute multiset keeps only excess duplicate messages`() {
        val tMax = 300 * minute + 25_000L
        val existingBoundary =
            listOf(
                ChatMergeMatcher.computeBoundaryKey(true, "Me", "ok", 0, false),
            )
        val incoming =
            listOf(
                IncomingMergeMessage(0, 300 * minute, true, "Me", "ok", 0),
                IncomingMergeMessage(1, 300 * minute, true, "Me", "ok", 0),
                IncomingMergeMessage(2, 300 * minute, false, "Matilde", "va bene", 0),
            )

        val appended =
            ChatMergeMatcher.selectMessagesToAppend(
                incoming = incoming,
                existingMaxTimestampMillis = tMax,
                existingBoundaryMessages = existingBoundary,
                isGroup = false,
            )

        assertEquals(2, appended.size)
        assertEquals("ok", appended[0].textData)
        assertEquals("va bene", appended[1].textData)
    }

    @Test
    fun `findCandidates matches by alias name or content and excludes unrelated`() {
        val chatRoot =
            ExistingChatSummary(
                chatId = 1L,
                displayName = "Matilde Lavoro",
                importKey = "rootjid:39333@s.whatsapp.net",
                isGroup = false,
                messageCount = 500,
                minTimestampMillis = 100 * minute,
                maxTimestampMillis = 500 * minute,
                hasArchiveData = true,
            )
        val chatHomonym =
            ExistingChatSummary(
                chatId = 2L,
                displayName = "Matilde",
                importKey = "dm:matilde:abc123",
                isGroup = false,
                messageCount = 50,
                minTimestampMillis = 100 * minute,
                maxTimestampMillis = 500 * minute,
                hasArchiveData = false,
            )
        val chatOther =
            ExistingChatSummary(
                chatId = 3L,
                displayName = "Luca",
                importKey = "dm:luca:def456",
                isGroup = false,
                messageCount = 80,
                minTimestampMillis = 100 * minute,
                maxTimestampMillis = 500 * minute,
                hasArchiveData = false,
            )

        val candidates =
            ChatMergeMatcher.findCandidates(
                existingChats = listOf(chatRoot, chatHomonym, chatOther),
                aliasChatId = null,
                incomingImportKey = "dm:matilde:999999",
                incomingDisplayName = "Matilde",
                contentMatchesByChatId =
                    mapOf(
                        1L to ContentMatchResult(matchedCount = 11, sampleSize = 12),
                        2L to ContentMatchResult(matchedCount = 0, sampleSize = 12),
                    ),
            )

        assertEquals(listOf(1L, 2L), candidates.map { it.chat.chatId })
        assertTrue(candidates[0].hasHighContentEvidence)
        assertTrue(candidates[1].matchedByName)
    }
}
