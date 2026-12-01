package it.luigiscialpi.chatstat.domain.lexical

import java.util.regex.Pattern

object LexicalTokenizer {
    val STOP_WORDS: Set<String> =
        setOf(
            // Italiano
            "il", "lo", "la", "i", "gli", "le", "un", "uno", "una",
            "di", "da", "in", "con", "su", "per", "tra", "fra",
            "e", "o", "ma", "se", "che", "non", "ho", "hai", "ha",
            "a", "al", "del", "della", "dei", "degli", "delle",
            "mi", "ti", "ci", "si", "ne", "\u00e8", "sono", "sei", "siamo",
            "come", "quando", "dove", "perch\u00e9", "poi", "gi\u00e0", "anche",
            "pi\u00f9", "questo", "questa", "quello", "quella", "cosa",
            "tutto", "tutti", "molto", "bene", "solo", "ancora",
            "ora", "qui", "cos\u00ec", "fare", "fatto", "dire", "detto",
            "stato", "stata", "essere", "avere", "dopo", "prima",
            // Inglese
            "the", "a", "is", "in", "of", "and", "to", "it", "for",
            "on", "are", "was", "with", "that", "this", "but", "not",
            "you", "all", "can", "had", "her", "one", "our", "out",
            // WhatsApp-specifiche
            "http", "https", "www", "com", "media", "omitted",
        )

    private val URL_PATTERN =
        Pattern.compile(
            "(https?://\\S+|www\\.\\S+|\\S+\\.(com|it|org|net|me)/\\S+)",
            Pattern.CASE_INSENSITIVE,
        )

    fun forEachWord(
        text: String,
        action: (String) -> Unit,
    ) {
        val withoutUrls =
            if ('/' in text || text.contains("www.", ignoreCase = true)) {
                URL_PATTERN.matcher(text).replaceAll(" ")
            } else {
                text
            }
        val lowerCase = withoutUrls.lowercase()
        var tokenStart = -1

        fun emit(tokenEnd: Int) {
            if (tokenStart < 0) return
            val length = tokenEnd - tokenStart
            if (length <= 2) return
            val word = lowerCase.substring(tokenStart, tokenEnd)
            if (word !in STOP_WORDS) action(normalizeRepeatedCharacters(word))
        }

        lowerCase.forEachIndexed { index, character ->
            if (isAllowed(character)) {
                if (tokenStart < 0) tokenStart = index
            } else {
                emit(index)
                tokenStart = -1
            }
        }
        emit(lowerCase.length)
    }

    fun tokenize(text: String): List<String> =
        buildList {
            forEachWord(text, ::add)
        }

    private fun isAllowed(character: Char): Boolean =
        character in 'a'..'z' || character in '\u00e0'..'\u00f6' || character in '\u00f8'..'\u00fd'

    private fun normalizeRepeatedCharacters(word: String): String {
        val normalized = StringBuilder(word.length)
        var index = 0
        while (index < word.length) {
            val character = word[index]
            var end = index + 1
            while (end < word.length && word[end] == character) end++
            normalized.append(character)
            if (end - index > 1) normalized.append(character)
            index = end
        }
        return normalized.toString()
    }
}
