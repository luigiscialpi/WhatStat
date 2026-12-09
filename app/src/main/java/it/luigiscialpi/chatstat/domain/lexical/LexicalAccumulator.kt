package it.luigiscialpi.chatstat.domain.lexical

import java.util.Calendar
import java.util.LinkedHashMap
import java.util.TimeZone

class LexicalAccumulator(timeZone: TimeZone = TimeZone.getDefault()) {
    private val timeZone = timeZone.clone() as TimeZone
    private val calendar = Calendar.getInstance(this.timeZone)
    private val globalWords = LinkedHashMap<String, IntArray>()
    private val globalEmojis = LinkedHashMap<String, IntArray>()
    private val monthlyWords = LinkedHashMap<String, LinkedHashMap<String, IntArray>>()
    private val monthlyEmojis = LinkedHashMap<String, LinkedHashMap<String, IntArray>>()
    private var cachedMonthBucket = Long.MIN_VALUE
    private var cachedMonth: String? = null
    var maxTimestamp: Long = 0L
        private set

    fun add(
        text: String,
        timestamp: Long,
    ) {
        if (timestamp > maxTimestamp) maxTimestamp = timestamp
        var month: String? = null
        EmojiExtractor.extractEmojis(text).forEach { emoji ->
            val base = EmojiExtractor.stripSkinTone(emoji)
            increment(globalEmojis, base)
            val monthKey = month ?: monthFor(timestamp).also { month = it }
            val emojisForMonth = monthlyEmojis.getOrPut(monthKey) { LinkedHashMap() }
            increment(emojisForMonth, base)
        }
        LexicalTokenizer.forEachWord(text) { word ->
            increment(globalWords, word)
            val monthKey = month ?: monthFor(timestamp).also { month = it }
            val wordsForMonth = monthlyWords.getOrPut(monthKey) { LinkedHashMap() }
            increment(wordsForMonth, word)
        }
    }

    fun merge(other: LexicalAccumulator) {
        require(timeZone.hasSameRules(other.timeZone)) { "Cannot merge accumulators with different time zones" }
        mergeCounts(globalWords, other.globalWords)
        mergeCounts(globalEmojis, other.globalEmojis)
        other.monthlyWords.forEach { (month, words) ->
            val wordsForMonth = monthlyWords.getOrPut(month) { LinkedHashMap() }
            mergeCounts(wordsForMonth, words)
        }
        other.monthlyEmojis.forEach { (month, emojis) ->
            val emojisForMonth = monthlyEmojis.getOrPut(month) { LinkedHashMap() }
            mergeCounts(emojisForMonth, emojis)
        }
        if (other.maxTimestamp > maxTimestamp) maxTimestamp = other.maxTimestamp
    }

    fun globalWordCounts(): Map<String, Int> = toCountMap(globalWords)

    fun monthlyWordCounts(): Map<String, Map<String, Int>> = monthlyWords.mapValuesTo(LinkedHashMap()) { (_, words) -> toCountMap(words) }

    fun globalEmojiCounts(): Map<String, Int> = toCountMap(globalEmojis)

    fun monthlyEmojiCounts(): Map<String, Map<String, Int>> =
        monthlyEmojis.mapValuesTo(LinkedHashMap()) { (_, emojis) -> toCountMap(emojis) }

    fun monthFor(timestamp: Long): String {
        val bucket = Math.floorDiv(timestamp, MONTH_CACHE_BUCKET_MILLIS)
        if (bucket != cachedMonthBucket) {
            calendar.timeInMillis = timestamp
            cachedMonth = "${calendar.get(Calendar.YEAR)}-${String.format("%02d", calendar.get(Calendar.MONTH) + 1)}"
            cachedMonthBucket = bucket
        }
        return requireNotNull(cachedMonth)
    }

    private fun mergeCounts(
        target: MutableMap<String, IntArray>,
        source: Map<String, IntArray>,
    ) {
        source.forEach { (word, sourceCount) ->
            val targetCount = target[word]
            if (targetCount == null) {
                target[word] = intArrayOf(sourceCount[0])
            } else {
                targetCount[0] += sourceCount[0]
            }
        }
    }

    private fun toCountMap(counts: Map<String, IntArray>): Map<String, Int> = counts.mapValuesTo(LinkedHashMap()) { (_, count) -> count[0] }

    private companion object {
        const val MONTH_CACHE_BUCKET_MILLIS = 900_000L

        fun increment(
            counts: MutableMap<String, IntArray>,
            word: String,
        ) {
            val count = counts[word]
            if (count == null) {
                counts[word] = intArrayOf(1)
            } else {
                count[0]++
            }
        }
    }
}
