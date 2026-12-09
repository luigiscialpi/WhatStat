package it.luigiscialpi.chatstat.data.lite

import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

data class ExistingChatSummary(
    val chatId: Long,
    val displayName: String,
    val importKey: String?,
    val isGroup: Boolean,
    val messageCount: Int,
    val minTimestampMillis: Long?,
    val maxTimestampMillis: Long?,
    val hasArchiveData: Boolean,
)

data class MergeCandidate(
    val chat: ExistingChatSummary,
    val matchedByAliasOrKey: Boolean,
    val matchedByName: Boolean,
    val contentMatch: ContentMatchResult?,
) {
    val hasHighContentEvidence: Boolean
        get() = contentMatch?.isMatch == true
}

data class IncomingMergeMessage(
    val index: Int,
    val timestampMillis: Long,
    val fromMe: Boolean,
    val senderName: String,
    val textData: String?,
    val messageType: Int,
)

data class BoundaryMessageKey(
    val fromMe: Boolean,
    val normalizedSender: String,
    val textHash: String,
    val messageType: Int,
)

object ChatMergeMatcher {
    private val DIRECTIONAL_MARKS_REGEX = Regex("[\u200E\u200F]")
    private val DIACRITICS_REGEX = Regex("\\p{M}+")
    private val WHITESPACE_REGEX = Regex("\\s+")

    fun normalizeName(name: String): String {
        val withoutMarks = name.replace(DIRECTIONAL_MARKS_REGEX, "")
        val decomposed = Normalizer.normalize(withoutMarks, Normalizer.Form.NFD)
        return decomposed
            .replace(DIACRITICS_REGEX, "")
            .trim()
            .replace(WHITESPACE_REGEX, " ")
            .lowercase(Locale.ROOT)
    }

    fun findCandidates(
        existingChats: List<ExistingChatSummary>,
        aliasChatId: Long?,
        incomingImportKey: String,
        incomingDisplayName: String,
        contentMatchesByChatId: Map<Long, ContentMatchResult>,
    ): List<MergeCandidate> {
        val normalizedIncoming = normalizeName(incomingDisplayName)
        return existingChats
            .mapNotNull { chat ->
                val byAliasOrKey = chat.importKey == incomingImportKey || aliasChatId == chat.chatId
                val byName = normalizedIncoming.isNotBlank() && normalizeName(chat.displayName) == normalizedIncoming
                val contentMatch = contentMatchesByChatId[chat.chatId]
                val byContent = contentMatch?.isMatch == true
                if (!byAliasOrKey && !byName && !byContent) return@mapNotNull null
                MergeCandidate(
                    chat = chat,
                    matchedByAliasOrKey = byAliasOrKey,
                    matchedByName = byName,
                    contentMatch = contentMatch,
                )
            }
            .sortedWith(
                compareByDescending<MergeCandidate> { it.matchedByAliasOrKey }
                    .thenByDescending { it.hasHighContentEvidence }
                    .thenByDescending { it.contentMatch?.matchedCount ?: 0 }
                    .thenByDescending { it.matchedByName }
                    .thenByDescending { it.chat.messageCount },
            )
    }

    fun computeBoundaryKey(
        fromMe: Boolean,
        senderName: String?,
        textData: String?,
        messageType: Int,
        isGroup: Boolean,
    ): BoundaryMessageKey {
        val normalizedSender =
            if (isGroup && !senderName.isNullOrBlank()) {
                normalizeName(senderName)
            } else {
                ""
            }
        val normalizedText = textData?.let(ChatContentMatcher::normalizeText) ?: ""
        return BoundaryMessageKey(
            fromMe = fromMe,
            normalizedSender = normalizedSender,
            textHash = sha256Hex(normalizedText),
            messageType = messageType,
        )
    }

    fun selectMessagesToAppend(
        incoming: List<IncomingMergeMessage>,
        existingMaxTimestampMillis: Long?,
        existingBoundaryMessages: List<BoundaryMessageKey>,
        isGroup: Boolean,
    ): List<IncomingMergeMessage> {
        if (existingMaxTimestampMillis == null) return incoming
        val tMaxMinute = ChatContentMatcher.minuteEpoch(existingMaxTimestampMillis)

        val remainingBoundary = HashMap<BoundaryMessageKey, Int>()
        existingBoundaryMessages.forEach { key ->
            remainingBoundary[key] = (remainingBoundary[key] ?: 0) + 1
        }

        val result = ArrayList<IncomingMergeMessage>(incoming.size)
        incoming.forEach { msg ->
            val msgMinute = ChatContentMatcher.minuteEpoch(msg.timestampMillis)
            when {
                msgMinute < tMaxMinute -> Unit
                msgMinute > tMaxMinute -> result.add(msg)
                else -> {
                    val key =
                        computeBoundaryKey(
                            fromMe = msg.fromMe,
                            senderName = msg.senderName,
                            textData = msg.textData,
                            messageType = msg.messageType,
                            isGroup = isGroup,
                        )
                    val remaining = remainingBoundary[key] ?: 0
                    if (remaining > 0) {
                        remainingBoundary[key] = remaining - 1
                    } else {
                        result.add(msg)
                    }
                }
            }
        }
        return result
    }

    private fun sha256Hex(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
