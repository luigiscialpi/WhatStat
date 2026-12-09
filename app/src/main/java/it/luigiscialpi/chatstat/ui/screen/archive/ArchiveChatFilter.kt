package it.luigiscialpi.chatstat.ui.screen.archive

import it.luigiscialpi.chatstat.data.db.model.ChatListItem
import java.text.Normalizer
import java.util.Locale

enum class ArchiveChatKind {
    ALL,
    GROUPS,
    INDIVIDUALS,
}

enum class ArchiveChatSort {
    RECENT,
    MESSAGES,
    NAME,
}

private val DIACRITICS_REGEX = Regex("\\p{Mn}+")

/** Lowercases and strips accents so the search ignores case and diacritics. */
internal fun normalizeChatSearchText(text: String): String =
    Normalizer
        .normalize(text, Normalizer.Form.NFD)
        .replace(DIACRITICS_REGEX, "")
        .lowercase(Locale.ROOT)
        .trim()

/** Filters by name and kind, then sorts. Pure function: no state, no I/O. */
internal fun filterArchiveChats(
    chats: List<ChatListItem>,
    query: String,
    kind: ArchiveChatKind,
    sort: ArchiveChatSort,
): List<ChatListItem> {
    val needle = normalizeChatSearchText(query)
    val filtered =
        chats.filter { chat ->
            val kindMatches =
                when (kind) {
                    ArchiveChatKind.ALL -> true
                    ArchiveChatKind.GROUPS -> chat.isGroup
                    ArchiveChatKind.INDIVIDUALS -> !chat.isGroup
                }
            kindMatches && (needle.isEmpty() || normalizeChatSearchText(chat.displayName).contains(needle))
        }
    return when (sort) {
        ArchiveChatSort.RECENT -> filtered.sortedByDescending { it.lastMessageTimestamp }
        ArchiveChatSort.MESSAGES -> filtered.sortedByDescending { it.totalMessages }
        ArchiveChatSort.NAME -> filtered.sortedBy { normalizeChatSearchText(it.displayName) }
    }
}

/** Adds or removes [chatIds] from [current]; ids outside [chatIds] are never touched. */
internal fun applyChatSelection(
    current: Set<Long>,
    chatIds: Collection<Long>,
    selected: Boolean,
): Set<Long> =
    if (selected) {
        current + chatIds
    } else {
        current - chatIds.toSet()
    }
