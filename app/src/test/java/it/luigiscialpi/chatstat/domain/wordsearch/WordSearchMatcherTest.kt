package it.luigiscialpi.chatstat.domain.wordsearch

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.regex.Pattern

class WordSearchMatcherTest {
    @Test
    fun matchesLegacyCountsAcrossSearchOptionsAndTerms() {
        val cases =
            listOf(
                "casa" to "Casa casale incasato CASA",
                "casa mattina" to "casa mattina; casa la mattina",
                "a+b" to "a+b aaab (a+b)",
                "cafe\u0301" to "caf\u00E9 cafe\u0301 CAF\u00C9",
                "\u0130" to "\u0130 i I i\u0307",
                "\uD83D\uDE00" to "x\uD83D\uDE00y \uD83D\uDE00",
                "\uD83D\uDC69\u200D\uD83D\uDCBB" to "x\uD83D\uDC69\u200D\uD83D\uDCBB y",
            )

        for ((term, text) in cases) {
            for (isCaseSensitive in listOf(false, true)) {
                for (isExactMatch in listOf(false, true)) {
                    val expected = legacyCountOccurrences(text, term, isCaseSensitive, isExactMatch)
                    val matcher = WordSearchMatcher(term, isCaseSensitive, isExactMatch)

                    assertEquals("count for term=$term text=$text", expected, matcher.countOccurrences(text))
                    assertEquals("contains for term=$term text=$text", expected > 0, matcher.contains(text))
                }
            }
        }
    }

    private fun legacyCountOccurrences(
        text: String,
        searchWord: String,
        isCaseSensitive: Boolean,
        isExactMatch: Boolean,
    ): Int {
        if (isExactMatch) {
            val flags = if (isCaseSensitive) 0 else Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
            val pattern = Pattern.compile("(?<!\\p{L})" + Pattern.quote(searchWord) + "(?!\\p{L})", flags)
            val matcher = pattern.matcher(text)
            var count = 0
            while (matcher.find()) count++
            return count
        }

        val haystack = if (isCaseSensitive) text else text.lowercase()
        val needle = if (isCaseSensitive) searchWord else searchWord.lowercase()
        var count = 0
        var index = 0
        while (true) {
            val found = haystack.indexOf(needle, index)
            if (found == -1) break
            count++
            index = found + 1
        }
        return count
    }
}
