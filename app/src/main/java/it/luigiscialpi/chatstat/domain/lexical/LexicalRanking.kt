package it.luigiscialpi.chatstat.domain.lexical

object LexicalRanking {
    fun orderedEntries(frequencies: Map<String, Int>): List<Map.Entry<String, Int>> =
        frequencies.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
}
