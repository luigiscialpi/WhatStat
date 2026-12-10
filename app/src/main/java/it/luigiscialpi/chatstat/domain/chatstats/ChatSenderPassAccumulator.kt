package it.luigiscialpi.chatstat.domain.chatstats

/** Conteggi per chiave mittente prodotti da [ChatSenderPassAccumulator]. */
data class ChatSenderPassResult(
    val messageCounts: Map<Long, Int>,
    val starterCounts: Map<Long, Int>,
    val averageResponseTimeMs: Long,
)

/**
 * Passaggio unico sulle righe di una chat ordinate per (timestamp, _id).
 * Calcola messaggi per mittente, inizi di conversazione e tempo medio di risposta,
 * con la stessa semantica SQL delle vecchie query basate su LAG (NULL inclusi).
 */
class ChatSenderPassAccumulator {
    private val messageCounts = LinkedHashMap<Long, Int>()
    private val starterCounts = LinkedHashMap<Long, Int>()
    private var previousTimestamp: Long? = null
    private var previousFromMe: Int? = null
    private var responseSum = 0L
    private var responseCount = 0L

    fun add(
        fromMe: Int?,
        senderJidRowId: Long?,
        timestamp: Long?,
    ) {
        val key =
            when {
                fromMe == 1 -> ME_KEY
                senderJidRowId != null && senderJidRowId > 0L -> senderJidRowId
                else -> CHAT_KEY
            }
        val lastTimestamp = previousTimestamp
        val lastFromMe = previousFromMe

        messageCounts[key] = (messageCounts[key] ?: 0) + 1
        if (lastTimestamp == null || (timestamp != null && timestamp - lastTimestamp > CONVERSATION_GAP_MS)) {
            starterCounts[key] = (starterCounts[key] ?: 0) + 1
        }
        if (fromMe != null && lastFromMe != null && fromMe != lastFromMe && timestamp != null && lastTimestamp != null) {
            val delta = timestamp - lastTimestamp
            if (delta > 0L && delta < RESPONSE_LIMIT_MS) {
                responseSum += delta
                responseCount++
            }
        }
        // Anche i NULL diventano "precedente", come con LAG.
        previousTimestamp = timestamp
        previousFromMe = fromMe
    }

    fun result(): ChatSenderPassResult =
        ChatSenderPassResult(
            messageCounts = messageCounts,
            starterCounts = starterCounts,
            // Come AVG (double) letto con getLong: troncamento verso zero.
            averageResponseTimeMs = if (responseCount == 0L) 0L else (responseSum.toDouble() / responseCount).toLong(),
        )

    companion object {
        /** Messaggi propri (from_me = 1). */
        const val ME_KEY = -1L

        /** Mittente non indicato: vale il jid della chat. */
        const val CHAT_KEY = 0L

        private const val CONVERSATION_GAP_MS = 10_800_000L
        private const val RESPONSE_LIMIT_MS = 86_400_000L
    }
}
