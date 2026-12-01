package it.luigiscialpi.chatstat.domain.lexical

import java.util.LinkedHashMap

object MonthlyFrequencyIndexMerger {
    fun merge(
        existing: Map<String, Map<String, Int>>,
        delta: Map<String, Map<String, Int>>,
    ): Map<String, Map<String, Int>> {
        if (delta.isEmpty()) return existing

        val merged = LinkedHashMap(existing)
        delta.forEach { (month, frequencies) ->
            val monthCounts = LinkedHashMap(merged[month].orEmpty())
            frequencies.forEach { (key, count) ->
                monthCounts[key] = (monthCounts[key] ?: 0) + count
            }
            merged[month] = monthCounts
        }
        return merged
    }
}
