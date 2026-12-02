package it.luigiscialpi.chatstat.domain.lexical

object LexicalRanking {
    fun orderedEntries(frequencies: Map<String, Int>): List<Map.Entry<String, Int>> =
        frequencies.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })

    fun topMatchingEntries(
        frequencies: Map<String, Int>,
        prefix: String,
        limit: Int = 10,
    ): List<Map.Entry<String, Int>> =
        frequencies.entries.asSequence()
            .filter { it.key.startsWith(prefix) }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(limit)
            .toList()
}
