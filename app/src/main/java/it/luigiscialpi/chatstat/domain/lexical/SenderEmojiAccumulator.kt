package it.luigiscialpi.chatstat.domain.lexical

import java.util.LinkedHashMap

data class SenderEmojiSummary(
    val sender: String,
    val totalCount: Int,
    val emojiFrequencies: Map<String, Int>,
)

class SenderEmojiAccumulator {
    private val countsBySender = LinkedHashMap<String, LinkedHashMap<String, Int>>()

    fun add(
        sender: String,
        text: String,
    ) {
        if (text.isBlank()) return

        val emojiCounts = countsBySender.getOrPut(sender) { LinkedHashMap() }
        EmojiExtractor.extractEmojis(text).forEach { emoji ->
            val base = EmojiExtractor.stripSkinTone(emoji)
            emojiCounts[base] = (emojiCounts[base] ?: 0) + 1
        }
    }

    fun summaries(): List<SenderEmojiSummary> =
        countsBySender.mapNotNull { (sender, frequencies) ->
            val totalCount = frequencies.values.sum()
            if (totalCount == 0) {
                null
            } else {
                SenderEmojiSummary(
                    sender = sender,
                    totalCount = totalCount,
                    emojiFrequencies = LinkedHashMap(frequencies),
                )
            }
        }
}
