package it.luigiscialpi.chatstat.domain.lexical

import java.util.regex.Pattern

/**
 * NON MODIFICARE.
 * Riferimento congelato dalla tokenizzazione originale di MessageDao.
 */
object LegacyLexicalReference {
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

    private val WORD_NORMALIZER = Regex("(.)\\1{2,}")
    private val WORD_SPLITTER = Regex("\\s+")
    private val WORD_CLEANER =
        Regex(
            "[^a-z\u00e0\u00e1\u00e2\u00e3\u00e4\u00e5\u00e6\u00e7\u00e8\u00e9\u00ea\u00eb" +
                "\u00ec\u00ed\u00ee\u00ef\u00f0\u00f1\u00f2\u00f3\u00f4\u00f5\u00f6\u00f8\u00f9\u00fa\u00fb\u00fc\u00fd\\s]",
        )

    fun buildWordFrequencyMap(texts: List<String>): Map<String, Int> {
        val freq = mutableMapOf<String, Int>()
        // Match both http(s):// and www. and common domain paths
        val urlPattern = Pattern.compile("(https?://\\S+|www\\.\\S+|\\S+\\.(com|it|org|net|me)/\\S+)", Pattern.CASE_INSENSITIVE)

        texts.forEach { text ->
            // 1. Rimuovi URL prima di pulire i caratteri
            val textWithoutUrls = urlPattern.matcher(text).replaceAll(" ")

            // 2. Normalizza e conta
            textWithoutUrls.lowercase()
                .replace(WORD_CLEANER, " ") // Sostituisci con spazio invece di stringa vuota per evitare fusioni
                .split(WORD_SPLITTER)
                .filter { it.length > 2 && it !in STOP_WORDS }
                .forEach { word ->
                    val norm = word.replace(WORD_NORMALIZER, "$1$1")
                    if (norm.isNotBlank()) {
                        freq[norm] = (freq[norm] ?: 0) + 1
                    }
                }
        }
        return freq
    }

    fun buildEmojiFrequencyMap(texts: List<String>): Map<String, Int> {
        val freq = mutableMapOf<String, Int>()
        try {
            texts.forEach { text ->
                extractEmojis(text).forEach { emoji ->
                    val base = stripSkinTone(emoji)
                    freq[base] = (freq[base] ?: 0) + 1
                }
            }
        } catch (_: Exception) {
        }
        return freq
    }

    fun extractEmojis(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val emojis = mutableListOf<String>()
        var i = 0
        try {
            while (i < text.length) {
                val codePoint = text.codePointAt(i)
                val isKeycapBase = codePoint in 0x30..0x39 || codePoint == 0x23 || codePoint == 0x2A

                if (isEmoji(codePoint) || isKeycapBase) {
                    val emojiChar = String(Character.toChars(codePoint))
                    val nextIndex = i + Character.charCount(codePoint)

                    if (nextIndex < text.length) {
                        var j = nextIndex
                        val combined = StringBuilder(emojiChar)
                        var hasValidModifier = false

                        while (j < text.length) {
                            val nextCodePoint = text.codePointAt(j)
                            if (nextCodePoint == 0xFE0F.toInt()) {
                                combined.appendCodePoint(nextCodePoint)
                                j += Character.charCount(nextCodePoint)
                                hasValidModifier = true
                            } else if (nextCodePoint == 0x200D.toInt()) {
                                combined.appendCodePoint(nextCodePoint)
                                j += Character.charCount(nextCodePoint)
                                if (j < text.length && isEmoji(text.codePointAt(j))) {
                                    combined.appendCodePoint(text.codePointAt(j))
                                    j += Character.charCount(text.codePointAt(j))
                                    hasValidModifier = true
                                }
                            } else if (isSkinToneModifier(nextCodePoint)) {
                                combined.appendCodePoint(nextCodePoint)
                                j += Character.charCount(nextCodePoint)
                                hasValidModifier = true
                            } else if (isRegionalIndicator(nextCodePoint)) {
                                val nextPos = j + Character.charCount(nextCodePoint)
                                if (nextPos < text.length && isRegionalIndicator(text.codePointAt(nextPos))) {
                                    combined.appendCodePoint(nextCodePoint)
                                    combined.appendCodePoint(text.codePointAt(nextPos))
                                    j = nextPos + Character.charCount(text.codePointAt(nextPos))
                                    hasValidModifier = true
                                } else {
                                    break
                                }
                            } else {
                                break
                            }
                        }

                        if (isKeycapBase && !hasValidModifier) {
                            i += Character.charCount(codePoint)
                            continue
                        }
                        emojis.add(combined.toString())
                        i = j
                        continue
                    }

                    if (isKeycapBase) {
                        i += Character.charCount(codePoint)
                        continue
                    }
                    emojis.add(emojiChar)
                    i = nextIndex
                } else {
                    i += Character.charCount(codePoint)
                }
            }
            return emojis
        } catch (_: Exception) {
            return emptyList()
        }
    }

    private fun stripSkinTone(emoji: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < emoji.length) {
            val cp = emoji.codePointAt(i)
            if (!isSkinToneModifier(cp)) {
                sb.appendCodePoint(cp)
            }
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    private fun isEmoji(codePoint: Int): Boolean =
        when (codePoint) {
            in 0x1F600..0x1F64F, in 0x1F300..0x1F5FF, in 0x1F680..0x1F6FF, in 0x1F1E0..0x1F1FF,
            in 0x2700..0x27BF, in 0x2600..0x26FF, in 0x1F0A0..0x1F0FF, in 0x1F900..0x1F9FF, in 0x1FA00..0x1FAFF,
            -> true
            else -> false
        }

    private fun isSkinToneModifier(codePoint: Int): Boolean = codePoint in 0x1F3FB..0x1F3FF

    private fun isRegionalIndicator(codePoint: Int): Boolean = codePoint in 0x1F1E6..0x1F1FF
}
