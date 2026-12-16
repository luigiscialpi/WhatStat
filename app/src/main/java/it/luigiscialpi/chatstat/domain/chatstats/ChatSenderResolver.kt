package it.luigiscialpi.chatstat.domain.chatstats

import it.luigiscialpi.chatstat.data.db.model.SenderStat

/** Statistiche per mittente di una chat, prima della risoluzione dei nomi dei contatti. */
data class ChatSenderStats(
    val senders: List<SenderStat>,
    val starters: List<SenderStat>,
    val averageResponseTimeMs: Long,
)

private const val CURRENT_USER_JID = "me@s.whatsapp.net"
private const val CURRENT_USER_NAME = "Tu"
private const val UNKNOWN_JID = "unknown"
private const val UNKNOWN_NAME = "Sconosciuto"

/**
 * Traduce le chiavi di [ChatSenderPassAccumulator] in jid canonici e unisce le chiavi
 * con lo stesso jid. Ordine: conteggio decrescente, poi jid decrescente per code point.
 *
 * @param chatJid jid della chat, usato quando il mittente non e' noto.
 * @param rawJidByRowId righe jid esistenti dei mittenti (raw_string puo' essere null).
 * @param realJidByLidRowId jid reale da jid_map per i mittenti @lid.
 */
fun resolveChatSenders(
    countsByKey: Map<Long, Int>,
    chatJid: String?,
    rawJidByRowId: Map<Long, String?>,
    realJidByLidRowId: Map<Long, String>,
): List<SenderStat> {
    val merged = LinkedHashMap<String, SenderStat>()
    val isGroupChat = chatJid?.endsWith("@g.us") == true
    for ((key, count) in countsByKey) {
        val senderJid =
            when {
                key > ChatSenderPassAccumulator.CHAT_KEY && rawJidByRowId.containsKey(key) ->
                    realJidByLidRowId[key] ?: rawJidByRowId[key] ?: if (isGroupChat) null else chatJid
                isGroupChat -> null
                else -> chatJid
            }
        val jid = if (key == ChatSenderPassAccumulator.ME_KEY) CURRENT_USER_JID else senderJid ?: UNKNOWN_JID
        val name =
            when {
                jid == CURRENT_USER_JID -> CURRENT_USER_NAME
                senderJid == null -> UNKNOWN_NAME
                else -> senderJid
            }
        val previousCount = merged[jid]?.count ?: 0
        merged[jid] = SenderStat(jid = jid, displayName = name, count = previousCount + count)
    }
    return merged.values.sortedWith(
        Comparator { left, right ->
            val byCount = right.count.compareTo(left.count)
            if (byCount != 0) byCount else compareByCodePoint(right.jid, left.jid)
        },
    )
}

/** Stesso ordine della collation BINARY di SQLite (byte UTF-8), diverso da String.compareTo. */
private fun compareByCodePoint(
    left: String,
    right: String,
): Int {
    var index = 0
    while (index < left.length && index < right.length) {
        val leftCodePoint = left.codePointAt(index)
        val rightCodePoint = right.codePointAt(index)
        if (leftCodePoint != rightCodePoint) return leftCodePoint.compareTo(rightCodePoint)
        index += Character.charCount(leftCodePoint)
    }
    return left.length.compareTo(right.length)
}
