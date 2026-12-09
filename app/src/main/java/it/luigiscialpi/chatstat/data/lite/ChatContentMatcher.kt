package it.luigiscialpi.chatstat.data.lite

import java.util.Locale

data class ContentKey(
    val minuteEpoch: Long,
    val fromMe: Boolean,
    val normalizedText: String,
)

data class ContentSampleMessage(
    val timestampMillis: Long,
    val fromMe: Boolean,
    val text: String?,
)

data class ContentMatchResult(
    val matchedCount: Int,
    val sampleSize: Int,
) {
    val isMatch: Boolean
        get() =
            sampleSize >= ChatContentMatcher.MIN_SAMPLE_SIZE &&
                matchedCount * 100 >= sampleSize * ChatContentMatcher.MATCH_THRESHOLD_PERCENT
}

object ChatContentMatcher {
    const val SAMPLE_SIZE = 12
    const val MIN_SAMPLE_SIZE = 4
    const val MIN_TEXT_LENGTH = 8
    const val MATCH_THRESHOLD_PERCENT = 80

    private val DIRECTIONAL_MARKS_REGEX = Regex("[\u200E\u200F]")
    private val WHITESPACE_REGEX = Regex("\\s+")

    fun normalizeText(text: String): String =
        text
            .replace(DIRECTIONAL_MARKS_REGEX, "")
            .trim()
            .replace(WHITESPACE_REGEX, " ")
            .lowercase(Locale.ROOT)

    fun minuteEpoch(timestampMillis: Long): Long = Math.floorDiv(timestampMillis, 60_000L)

    fun selectDeterministicSample(
        messages: List<ContentSampleMessage>,
        minOverlapMillis: Long? = null,
        maxOverlapMillis: Long? = null,
        maxCount: Int = SAMPLE_SIZE,
    ): List<ContentKey> {
        if (maxCount <= 0) return emptyList()
        val minMinute = minOverlapMillis?.let(::minuteEpoch)
        val maxMinute = maxOverlapMillis?.let(::minuteEpoch)

        val eligible =
            messages
                .asSequence()
                .mapNotNull { msg ->
                    val rawText = msg.text ?: return@mapNotNull null
                    val normalized = normalizeText(rawText)
                    if (normalized.length < MIN_TEXT_LENGTH) return@mapNotNull null
                    val minute = minuteEpoch(msg.timestampMillis)
                    if (minMinute != null && minute < minMinute) return@mapNotNull null
                    if (maxMinute != null && minute > maxMinute) return@mapNotNull null
                    ContentKey(
                        minuteEpoch = minute,
                        fromMe = msg.fromMe,
                        normalizedText = normalized,
                    )
                }
                .sortedWith(compareBy<ContentKey>({ it.minuteEpoch }, { it.fromMe }, { it.normalizedText }))
                .toList()

        if (eligible.size <= maxCount) return eligible
        if (maxCount == 1) return listOf(eligible.first())

        return (0 until maxCount).map { i ->
            val index = i * (eligible.size - 1) / (maxCount - 1)
            eligible[index]
        }
    }

    fun match(
        sample: List<ContentKey>,
        existingMessages: List<ContentSampleMessage>,
    ): ContentMatchResult {
        if (sample.isEmpty()) return ContentMatchResult(matchedCount = 0, sampleSize = 0)
        val existingCounts = HashMap<ContentKey, Int>()
        existingMessages.forEach { msg ->
            val rawText = msg.text ?: return@forEach
            val normalized = normalizeText(rawText)
            if (normalized.isBlank()) return@forEach
            val key =
                ContentKey(
                    minuteEpoch = minuteEpoch(msg.timestampMillis),
                    fromMe = msg.fromMe,
                    normalizedText = normalized,
                )
            existingCounts[key] = (existingCounts[key] ?: 0) + 1
        }

        var matched = 0
        sample.forEach { key ->
            val count = existingCounts[key] ?: 0
            if (count > 0) {
                matched++
                existingCounts[key] = count - 1
            }
        }
        return ContentMatchResult(matchedCount = matched, sampleSize = sample.size)
    }
}
