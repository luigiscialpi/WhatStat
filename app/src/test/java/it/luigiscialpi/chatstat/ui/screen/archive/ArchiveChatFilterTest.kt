package it.luigiscialpi.chatstat.ui.screen.archive

import it.luigiscialpi.chatstat.data.db.model.ChatListItem
import org.junit.Assert.assertEquals
import org.junit.Test

class ArchiveChatFilterTest {
    private val chats =
        listOf(
            chat(1, "Alpha Team", isGroup = true, messages = 500, lastTimestamp = 100),
            chat(2, "Beta", isGroup = false, messages = 900, lastTimestamp = 300),
            chat(3, "Gamma Elena", isGroup = false, messages = 10, lastTimestamp = 200),
            chat(4, "Delta Group", isGroup = true, messages = 700, lastTimestamp = 50),
        )

    @Test
    fun emptyQueryKeepsEveryChat() {
        val result = filterArchiveChats(chats, "", ArchiveChatKind.ALL, ArchiveChatSort.NAME)

        assertEquals(listOf(1L, 2L, 4L, 3L), result.map(ChatListItem::chatId))
    }

    @Test
    fun queryIgnoresCaseAndAccents() {
        val accented = chats + chat(5, "Zo\u00e9 Rossi", isGroup = false, messages = 1, lastTimestamp = 1)

        assertEquals(listOf(5L), filterArchiveChats(accented, "zoe", ArchiveChatKind.ALL, ArchiveChatSort.NAME).map { it.chatId })
        assertEquals(listOf(3L), filterArchiveChats(chats, "ELENA", ArchiveChatKind.ALL, ArchiveChatSort.NAME).map { it.chatId })
    }

    @Test
    fun kindFilterSeparatesGroupsFromIndividuals() {
        val groups = filterArchiveChats(chats, "", ArchiveChatKind.GROUPS, ArchiveChatSort.NAME)
        val individuals = filterArchiveChats(chats, "", ArchiveChatKind.INDIVIDUALS, ArchiveChatSort.NAME)

        assertEquals(listOf(1L, 4L), groups.map(ChatListItem::chatId))
        assertEquals(listOf(2L, 3L), individuals.map(ChatListItem::chatId))
    }

    @Test
    fun sortsByRecentActivityAndMessageCount() {
        val recent = filterArchiveChats(chats, "", ArchiveChatKind.ALL, ArchiveChatSort.RECENT)
        val messages = filterArchiveChats(chats, "", ArchiveChatKind.ALL, ArchiveChatSort.MESSAGES)

        assertEquals(listOf(2L, 3L, 1L, 4L), recent.map(ChatListItem::chatId))
        assertEquals(listOf(2L, 4L, 1L, 3L), messages.map(ChatListItem::chatId))
    }

    @Test
    fun selectingFilteredResultsKeepsHiddenSelection() {
        val current = setOf(1L, 2L)

        assertEquals(setOf(1L, 2L, 3L), applyChatSelection(current, listOf(3L), true))
        assertEquals(setOf(1L), applyChatSelection(current, listOf(2L, 3L), false))
    }

    private fun chat(
        id: Long,
        name: String,
        isGroup: Boolean,
        messages: Int,
        lastTimestamp: Long,
    ) = ChatListItem(
        chatId = id,
        jid = "$id@test",
        displayName = name,
        isGroup = isGroup,
        totalMessages = messages,
        lastMessageTimestamp = lastTimestamp,
    )
}
