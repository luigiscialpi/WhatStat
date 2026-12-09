package it.luigiscialpi.chatstat.domain.wordsearch

import java.util.regex.Pattern

class WordSearchMatcher(
    term: String,
    isCaseSensitive: Boolean,
    isExactMatch: Boolean,
) {
    private val normalizeText = !isCaseSensitive
    private val normalizedTerm = if (isCaseSensitive) term else term.lowercase()
    private val exactPattern =
        if (isExactMatch) {
            val flags = if (isCaseSensitive) 0 else Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
            Pattern.compile("(?<!\\p{L})${Pattern.quote(term)}(?!\\p{L})", flags)
        } else {
            null
        }

    fun countOccurrences(text: String): Int {
        val pattern = exactPattern
        if (pattern != null) {
            val matcher = pattern.matcher(text)
            var count = 0
            while (matcher.find()) count++
            return count
        }

        val haystack = if (normalizeText) text.lowercase() else text
        var count = 0
        var index = 0
        while (true) {
            val found = haystack.indexOf(normalizedTerm, index)
            if (found == -1) break
            count++
            index = found + 1
        }
        return count
    }

    fun contains(text: String): Boolean {
        val pattern = exactPattern
        if (pattern != null) return pattern.matcher(text).find()

        val haystack = if (normalizeText) text.lowercase() else text
        return haystack.contains(normalizedTerm)
    }
}
