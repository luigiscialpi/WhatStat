package it.luigiscialpi.chatstat.domain.chatstats

import it.luigiscialpi.chatstat.data.db.model.SenderStat
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

/** A-11: passaggio unico contro un riferimento naive che emula LAG su righe ordinate per (timestamp, _id). */
class ChatSenderPassTest {
    private data class Row(
        val id: Int,
        val fromMe: Int?,
        val sender: Long?,
        val timestamp: Long?,
    )

    private data class Output(
        val senders: List<SenderStat>,
        val starters: List<SenderStat>,
        val averageResponseTimeMs: Long,
    )

    private class Jids(
        val chat: String?,
        val raw: Map<Long, String?>,
        val real: Map<Long, String>,
    )

    private val jids =
        Jids(
            chat = "group@g.us",
            raw =
                mapOf(
                    2L to "anna@s.whatsapp.net",
                    3L to "bruno@s.whatsapp.net",
                    4L to null,
                    5L to "mapped@lid",
                    6L to "orphan@lid",
                    7L to "\uD83D\uDE42@s.whatsapp.net",
                    8L to "\uff21@s.whatsapp.net",
                    10L to "me@s.whatsapp.net",
                ),
            // 5 -> stesso jid canonico di 2; 6 resta orfano (jid mappato mancante).
            real = mapOf(5L to "anna@s.whatsapp.net"),
        )

    @Test
    fun matchesNaiveReferenceOnRandomChats() {
        val random = Random(42)
        val senders = listOf(null, 0L, -1L, 999L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 10L)
        val steps = listOf(0L, 0L, 1L, 1_000L, GAP, GAP + 1, DAY - 1, DAY, 5_000_000L)
        repeat(2_000) { iteration ->
            var now = 1_600_000_000_000L
            val rows =
                List(random.nextInt(0, 60)) { index ->
                    now += steps.random(random)
                    val roll = random.nextInt(100)
                    Row(
                        id = index,
                        fromMe = if (random.nextInt(100) < 3) null else random.nextInt(2),
                        sender = senders.random(random),
                        timestamp =
                            if (roll < 3) {
                                null
                            } else if (roll < 5) {
                                0L
                            } else {
                                now
                            },
                    )
                }.shuffled(random)
            val chatJids = if (iteration % 5 == 0) Jids(null, jids.raw, jids.real) else jids
            assertEquals("iteration $iteration", reference(rows, chatJids), singlePass(rows, chatJids))
        }
    }

    @Test
    fun handlesEmptyAndSingleMessageChats() {
        assertEquals(Output(emptyList(), emptyList(), 0L), singlePass(emptyList(), jids))

        val single = singlePass(listOf(Row(1, 0, 2L, 1_000L)), jids)
        val anna = listOf(SenderStat("anna@s.whatsapp.net", "anna@s.whatsapp.net", 1))
        assertEquals(Output(anna, anna, 0L), single)
    }

    @Test
    fun appliesStrictConversationGapAndResponseLimit() {
        fun pair(delta: Long) = singlePass(listOf(Row(1, 0, 2L, 1_000L), Row(2, 1, null, 1_000L + delta)), jids)

        assertEquals(1, pair(GAP).starters.sumOf { it.count })
        assertEquals(2, pair(GAP + 1).starters.sumOf { it.count })
        assertEquals(DAY - 1, pair(DAY - 1).averageResponseTimeMs)
        assertEquals(0L, pair(DAY).averageResponseTimeMs)
    }

    @Test
    fun treatsNullPreviousValuesLikeLag() {
        val rows = listOf(Row(1, 0, 2L, null), Row(2, 1, null, 1_000L), Row(3, null, 3L, 2_000L), Row(4, 0, 2L, 3_000L))

        val output = singlePass(rows, jids)

        // La riga dopo un timestamp NULL conta come inizio; from_me NULL non genera risposte.
        assertEquals(2, output.starters.sumOf { it.count })
        assertEquals(0L, output.averageResponseTimeMs)
    }

    @Test
    fun ordersTiesByCodePointDescendingAndFallsBackWhenChatHasNoJid() {
        val rows = listOf(Row(1, 0, 8L, 1L), Row(2, 0, 7L, 2L), Row(3, 0, null, 3L))

        val output = singlePass(rows, Jids(null, jids.raw, jids.real))

        assertEquals(listOf("\uD83D\uDE42@s.whatsapp.net", "\uff21@s.whatsapp.net", "unknown"), output.senders.map { it.jid })
        assertEquals("Sconosciuto", output.senders.last().displayName)
    }

    @Test
    fun usesUnknownForGroupMessagesWithoutSenderJid() {
        val output =
            singlePass(
                listOf(Row(1, 0, 0L, 1L)),
                Jids("group@g.us", emptyMap(), emptyMap()),
            )

        assertEquals(listOf(SenderStat("unknown", "Sconosciuto", 1)), output.senders)
    }

    private fun singlePass(
        rows: List<Row>,
        chatJids: Jids,
    ): Output {
        val accumulator = ChatSenderPassAccumulator()
        ordered(rows).forEach { accumulator.add(it.fromMe, it.sender, it.timestamp) }
        val result = accumulator.result()
        return Output(
            senders = resolveChatSenders(result.messageCounts, chatJids.chat, chatJids.raw, chatJids.real),
            starters =
                resolveChatSenders(result.starterCounts, chatJids.chat, chatJids.raw, chatJids.real)
                    .map { it.copy(displayName = it.jid) },
            averageResponseTimeMs = result.averageResponseTimeMs,
        )
    }

    private fun reference(
        rows: List<Row>,
        chatJids: Jids,
    ): Output {
        val sorted = ordered(rows)
        val withPrevious = sorted.mapIndexed { index, row -> sorted.getOrNull(index - 1) to row }

        fun jid(row: Row): String {
            if (row.fromMe == 1) return "me@s.whatsapp.net"
            val sender = row.sender
            val known = sender != null && sender > 0 && chatJids.raw.containsKey(sender)
            val own = if (known) chatJids.real[sender] ?: chatJids.raw[sender] else null
            return own
                ?: if (chatJids.chat?.endsWith("@g.us") == true) {
                    "unknown"
                } else {
                    chatJids.chat ?: "unknown"
                }
        }

        fun name(jid: String): String =
            when (jid) {
                "me@s.whatsapp.net" -> "Tu"
                "unknown" -> "Sconosciuto"
                else -> jid
            }

        fun grouped(source: List<Row>): List<SenderStat> =
            source
                .groupingBy { jid(it) }
                .eachCount()
                .map { (jid, count) -> SenderStat(jid, name(jid), count) }
                // Ordine dei byte UTF-8, come SQLite.
                .sortedWith(compareByDescending<SenderStat> { it.count }.thenByDescending { utf8Key(it.jid) })

        val starters =
            withPrevious
                .filter { (previous, row) ->
                    val before = previous?.timestamp
                    before == null || (row.timestamp != null && row.timestamp - before > GAP)
                }.map { it.second }
        val responses =
            withPrevious.mapNotNull { (previous, row) ->
                val before = previous?.timestamp
                val after = row.timestamp
                if (previous?.fromMe == null || row.fromMe == null || row.fromMe == previous.fromMe) return@mapNotNull null
                if (before == null || after == null) return@mapNotNull null
                (after - before).takeIf { it > 0 && it < DAY }
            }
        return Output(
            senders = grouped(sorted),
            starters = grouped(starters).map { it.copy(displayName = it.jid) },
            averageResponseTimeMs = if (responses.isEmpty()) 0L else responses.average().toLong(),
        )
    }

    // ORDER BY timestamp, _id: in SQLite i NULL vengono prima.
    private fun ordered(rows: List<Row>): List<Row> = rows.sortedWith(compareBy<Row, Long?>(nullsFirst()) { it.timestamp }.thenBy { it.id })

    private fun utf8Key(value: String): String = value.encodeToByteArray().joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private companion object {
        const val GAP = 10_800_000L
        const val DAY = 86_400_000L
    }
}
