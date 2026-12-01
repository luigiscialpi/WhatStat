package it.luigiscialpi.chatstat.domain.lexical

object EmojiExtractor {
    fun stripSkinTone(emoji: String): String {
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
