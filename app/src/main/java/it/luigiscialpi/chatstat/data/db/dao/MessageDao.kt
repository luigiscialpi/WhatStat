package it.luigiscialpi.chatstat.data.db.dao

import android.database.Cursor
import android.util.Log
import it.luigiscialpi.chatstat.BuildConfig
import it.luigiscialpi.chatstat.data.db.DatabaseProvider
import it.luigiscialpi.chatstat.data.db.model.CallStat
import it.luigiscialpi.chatstat.data.db.model.ChatMessageCount
import it.luigiscialpi.chatstat.data.db.model.ConversationStarterStats
import it.luigiscialpi.chatstat.data.db.model.EmojiStat
import it.luigiscialpi.chatstat.data.db.model.GroupNameChangeEntity
import it.luigiscialpi.chatstat.data.db.model.GroupParticipantHistoryEntity
import it.luigiscialpi.chatstat.data.db.model.LexicalDelta
import it.luigiscialpi.chatstat.data.db.model.LinkStat
import it.luigiscialpi.chatstat.data.db.model.MediaStat
import it.luigiscialpi.chatstat.data.db.model.MediaTable
import it.luigiscialpi.chatstat.data.db.model.MediaTypeStat
import it.luigiscialpi.chatstat.data.db.model.SenderStat
import it.luigiscialpi.chatstat.data.db.model.StickerStat
import it.luigiscialpi.chatstat.data.db.model.UserEmojiStat
import it.luigiscialpi.chatstat.data.db.model.WordFrequency
import it.luigiscialpi.chatstat.data.db.model.WordSearchResult
import it.luigiscialpi.chatstat.domain.activity.ActivityAggregates
import it.luigiscialpi.chatstat.domain.activity.ActivityAggregator
import it.luigiscialpi.chatstat.domain.activity.ActivityRow
import it.luigiscialpi.chatstat.domain.chatstats.ChatSenderPassAccumulator
import it.luigiscialpi.chatstat.domain.chatstats.ChatSenderStats
import it.luigiscialpi.chatstat.domain.chatstats.resolveChatSenders
import it.luigiscialpi.chatstat.domain.lexical.EmojiExtractor
import it.luigiscialpi.chatstat.domain.lexical.LexicalAccumulator
import it.luigiscialpi.chatstat.domain.lexical.LexicalRanking
import it.luigiscialpi.chatstat.domain.lexical.LexicalTokenizer
import it.luigiscialpi.chatstat.domain.lexical.SenderEmojiAccumulator
import it.luigiscialpi.chatstat.domain.wordsearch.WordSearchMatcher
import java.time.ZoneId
import java.util.TimeZone
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * DAO per le query sui messaggi.
 * Legge dalla tabella `message` del database msgstore.db.
 */
@Singleton
class MessageDao
    @Inject
    constructor(
        private val database: DatabaseProvider,
    ) {
        @Volatile
        private var hasMessageMediaDurationColumn: Boolean? = null

        companion object {
            private const val LEXICAL_PARALLEL_THRESHOLD = 50_000
            private const val MAX_LEXICAL_WORKERS = 3
            private const val MAX_PROGRESS_ROWS = 2_000
            private const val JID_LOOKUP_CHUNK = 500
            private const val STICKER_PATH_SEPARATOR = '\u001F'

            val STOP_WORDS: Set<String> = LexicalTokenizer.STOP_WORDS
        }

        /** Conta i messaggi totali nel database. */
        fun getTotalMessageCount(): Int {
            val cursor =
                database.getMsgDb().rawQuery(
                    "SELECT COUNT(*) FROM message WHERE message_type NOT IN (7, 15, 90)",
                    null,
                )
            return cursor.use { if (it.moveToFirst()) it.getInt(0) else 0 }
        }

        /** Restituisce il timestamp del primo messaggio (più antico) nel database. */
        fun getFirstMessageTimestamp(): Long? {
            val cursor =
                database.getMsgDb().rawQuery(
                    "SELECT MIN(timestamp) FROM message WHERE message_type NOT IN (7, 15, 90)",
                    null,
                )
            return cursor.use {
                if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
            }
        }

        /** Conta i messaggi per una chat specifica (totale, inviati, ricevuti) con filtro temporale opzionale. */
        fun getMessageCountForChat(
            chatId: Long,
            startTime: Long? = null,
            endTime: Long? = null,
        ): ChatMessageCount {
            val queryBuilder =
                StringBuilder(
                    """
                    SELECT
                        ? AS chat_id,
                        '' AS jid,
                        '' AS name,
                        COUNT(*) AS total,
                        SUM(CASE WHEN from_me = 1 THEN 1 ELSE 0 END) AS sent,
                        SUM(CASE WHEN from_me = 0 THEN 1 ELSE 0 END) AS received,
                        SUM(CASE WHEN from_me = 1 AND message_type = 0 AND text_data IS NOT NULL THEN LENGTH(text_data) - LENGTH(REPLACE(text_data, ' ', '')) + 1 ELSE 0 END) AS sent_words,
                        SUM(CASE WHEN from_me = 0 AND message_type = 0 AND text_data IS NOT NULL THEN LENGTH(text_data) - LENGTH(REPLACE(text_data, ' ', '')) + 1 ELSE 0 END) AS received_words
                    FROM message
                    WHERE chat_row_id = ? AND message_type NOT IN (7, 15, 90)
                    """.trimIndent(),
                )
            val args = mutableListOf(chatId.toString(), chatId.toString())

            if (startTime != null) {
                queryBuilder.append(" AND timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                queryBuilder.append(" AND timestamp <= ?")
                args.add(endTime.toString())
            }

            val cursor = database.getMsgDb().rawQuery(queryBuilder.toString(), args.toTypedArray())
            return cursor.use {
                if (it.moveToFirst()) {
                    ChatMessageCount(
                        chatId = chatId,
                        jid = "",
                        name = null,
                        total = it.getInt(it.getColumnIndexOrThrow("total")),
                        sent = it.getInt(it.getColumnIndexOrThrow("sent")),
                        received = it.getInt(it.getColumnIndexOrThrow("received")),
                        sentWords = it.getInt(it.getColumnIndexOrThrow("sent_words")),
                        receivedWords = it.getInt(it.getColumnIndexOrThrow("received_words")),
                    )
                } else {
                    ChatMessageCount(chatId, "", null, 0, 0, 0, 0, 0)
                }
            }
        }

        /**
         * Conta i messaggi totali per ogni chat, separando inviati e ricevuti.
         * Include i nomi dei contatti tramite JOIN con jid.
         */
        fun getMessageCountByChat(): List<ChatMessageCount> {
            val query =
                """
                SELECT
                    c._id               AS chat_id,
                    j.raw_string        AS jid,
                    COALESCE(c.subject, j.raw_string) AS name,
                    COUNT(*)            AS total,
                    SUM(CASE WHEN m.from_me = 1 THEN 1 ELSE 0 END) AS sent,
                    SUM(CASE WHEN m.from_me = 0 THEN 1 ELSE 0 END) AS received,
                    SUM(CASE WHEN m.from_me = 1 AND m.message_type = 0 AND m.text_data IS NOT NULL THEN LENGTH(m.text_data) - LENGTH(REPLACE(m.text_data, ' ', '')) + 1 ELSE 0 END) AS sent_words,
                    SUM(CASE WHEN m.from_me = 0 AND m.message_type = 0 AND m.text_data IS NOT NULL THEN LENGTH(m.text_data) - LENGTH(REPLACE(m.text_data, ' ', '')) + 1 ELSE 0 END) AS received_words
                FROM message m
                JOIN chat c ON m.chat_row_id = c._id
                JOIN jid j  ON c.jid_row_id  = j._id
                WHERE m.message_type NOT IN (7, 15, 90)
                GROUP BY c._id
                ORDER BY total DESC
                """.trimIndent()

            val cursor = database.getMsgDb().rawQuery(query, null)
            return cursor.use { parseChatMessageCount(it) }
        }

        fun getActivityAggregates(
            chatId: Long? = null,
            startTime: Long? = null,
            endTime: Long? = null,
        ): ActivityAggregates {
            val db = database.getMsgDb()
            val chatJidRowIds = mutableMapOf<Long, Long>()
            db.rawQuery(
                "SELECT c._id, c.jid_row_id FROM chat c JOIN jid j ON c.jid_row_id = j._id",
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    chatJidRowIds[cursor.getLong(0)] = cursor.getLong(1)
                }
            }

            val jidByRowId = mutableMapOf<Long, String?>()
            db.rawQuery("SELECT _id, raw_string FROM jid", null).use { cursor ->
                while (cursor.moveToNext()) {
                    jidByRowId[cursor.getLong(0)] = cursor.getString(1)
                }
            }

            val conditions = mutableListOf("message_type NOT IN (7, 15, 90)")
            val args = mutableListOf<String>()
            if (chatId != null) {
                conditions.add("chat_row_id = ?")
                args.add(chatId.toString())
            }
            if (startTime != null) {
                conditions.add("timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                conditions.add("timestamp <= ?")
                args.add(endTime.toString())
            }

            val query =
                "SELECT timestamp, from_me, sender_jid_row_id, chat_row_id " +
                    "FROM message WHERE ${conditions.joinToString(" AND ")} ORDER BY timestamp"
            val aggregator = ActivityAggregator(ZoneId.systemDefault(), chatJidRowIds)
            // Log temporanei Fase 5 (passo 5.0c): solo build Debug.
            val trace = BuildConfig.DEBUG
            var aggregatorNanos = 0L
            var rows = 0
            val queryStart = if (trace) System.nanoTime() else 0L
            var firstRowAt = 0L
            var loopEnd = 0L
            db.rawQuery(query, args.toTypedArray()).use { cursor ->
                var hasRow = cursor.moveToNext()
                if (trace) firstRowAt = System.nanoTime()
                while (hasRow) {
                    val row =
                        ActivityRow(
                            timestamp = if (cursor.isNull(0)) null else cursor.getLong(0),
                            fromMe = cursor.getInt(1) == 1,
                            senderJidRowId = if (cursor.isNull(2)) 0L else cursor.getLong(2),
                            chatRowId = if (cursor.isNull(3)) null else cursor.getLong(3),
                        )
                    if (trace) {
                        val addStart = System.nanoTime()
                        aggregator.add(row)
                        aggregatorNanos += System.nanoTime() - addStart
                        rows++
                    } else {
                        aggregator.add(row)
                    }
                    hasRow = cursor.moveToNext()
                }
                if (trace) loopEnd = System.nanoTime()
            }
            if (!trace) return aggregator.aggregates(jidByRowId)

            val buildStart = System.nanoTime()
            val result = aggregator.aggregates(jidByRowId)
            val buildNanos = System.nanoTime() - buildStart
            Log.d(
                "ChatStatPerf",
                "getActivityAggregates rows=$rows firstRowMs=${(firstRowAt - queryStart) / 1_000_000} " +
                    "loopMs=${(loopEnd - firstRowAt) / 1_000_000} " +
                    "aggregatorAddMs=${aggregatorNanos / 1_000_000} aggregatorBuildMs=${buildNanos / 1_000_000}",
            )
            return result
        }

        fun getGlobalTopEmojis(
            startTime: Long? = null,
            endTime: Long? = null,
            limit: Int = 20,
        ): List<EmojiStat> {
            val queryBuilder =
                StringBuilder(
                    """
                    SELECT text_data FROM message WHERE message_type = 0 AND text_data IS NOT NULL
                    """.trimIndent(),
                )
            val args = mutableListOf<String>()
            if (startTime != null) {
                queryBuilder.append(" AND timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                queryBuilder.append(" AND timestamp <= ?")
                args.add(endTime.toString())
            }
            val freqEmojis = mutableMapOf<String, Int>()
            database.getMsgDb().rawQuery(queryBuilder.toString(), args.toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) {
                    val text = cursor.getString(0)
                    if (text.isNullOrBlank()) continue
                    EmojiExtractor.extractEmojis(text).forEach { emoji ->
                        val base = EmojiExtractor.stripSkinTone(emoji)
                        freqEmojis[base] = (freqEmojis[base] ?: 0) + 1
                    }
                }
            }
            return LexicalRanking.orderedEntries(freqEmojis).take(limit).map { EmojiStat(it.key, it.value) }
        }

        /**
         * Estrae parole e emoji in un'unica query.
         * Risparmio: una sola SELECT invece di due.
         */
        fun getGlobalWordsAndEmojis(
            startTime: Long? = null,
            endTime: Long? = null,
            wordsLimit: Int = 20,
            emojisLimit: Int = 20,
        ): Pair<List<WordFrequency>, List<EmojiStat>> {
            val queryBuilder =
                StringBuilder(
                    """
                    SELECT text_data FROM message WHERE message_type = 0 AND text_data IS NOT NULL
                    """.trimIndent(),
                )
            val args = mutableListOf<String>()
            if (startTime != null) {
                queryBuilder.append(" AND timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                queryBuilder.append(" AND timestamp <= ?")
                args.add(endTime.toString())
            }

            val freqWords = mutableMapOf<String, Int>()
            val freqEmojis = mutableMapOf<String, Int>()

            database.getMsgDb().rawQuery(queryBuilder.toString(), args.toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) {
                    val text = cursor.getString(0)
                    if (text.isNullOrBlank()) continue

                    EmojiExtractor.extractEmojis(text).forEach { emoji ->
                        val base = EmojiExtractor.stripSkinTone(emoji)
                        freqEmojis[base] = (freqEmojis[base] ?: 0) + 1
                    }

                    LexicalTokenizer.forEachWord(text) { word ->
                        freqWords[word] = (freqWords[word] ?: 0) + 1
                    }
                }
            }

            val topWords = LexicalRanking.orderedEntries(freqWords).take(wordsLimit).map { WordFrequency(it.key, it.value) }
            val topEmojis = LexicalRanking.orderedEntries(freqEmojis).take(emojisLimit).map { EmojiStat(it.key, it.value) }
            return topWords to topEmojis
        }

        /**
         * Parole più frequenti in una chat (esclude stop words italiane e inglesi).
         * Supporta filtro temporale opzionale.
         */
        fun getTopWords(
            chatId: Long,
            jid: String? = null,
            startTime: Long? = null,
            endTime: Long? = null,
            limit: Int = 20,
        ): List<WordFrequency> {
            val conditions = mutableListOf<String>()
            val args = mutableListOf<String>()

            conditions.add("chat_row_id = ? AND text_data IS NOT NULL AND message_type = 0")
            args.add(chatId.toString())

            if (jid != null) {
                if (jid == "me@s.whatsapp.net") {
                    conditions.add("from_me = 1")
                } else {
                    // In chat 1-a-1, sender_jid_row_id potrebbe essere 0,
                    // quindi controlliamo sia sender_jid_row_id che from_me = 0
                    // (se il JID fornito e' quello del contatto della chat).
                    conditions.add(
                        """
                        (
                            (sender_jid_row_id = (SELECT _id FROM jid WHERE raw_string = ?))
                            OR 
                            (from_me = 0 AND sender_jid_row_id = 0)
                        )
                        """.trimIndent(),
                    )
                    args.add(jid)
                }
            }

            if (startTime != null) {
                conditions.add("timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                conditions.add("timestamp <= ?")
                args.add(endTime.toString())
            }

            val query =
                """
                SELECT text_data
                FROM message
                WHERE ${conditions.joinToString(" AND ")}
                """.trimIndent()

            val freqWords = mutableMapOf<String, Int>()

            database.getMsgDb().rawQuery(query, args.toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) {
                    val text = cursor.getString(0)
                    if (text.isNullOrBlank()) continue
                    LexicalTokenizer.forEachWord(text) { word ->
                        freqWords[word] = (freqWords[word] ?: 0) + 1
                    }
                }
            }
            return LexicalRanking.orderedEntries(freqWords).take(limit).map { WordFrequency(it.key, it.value) }
        }

        fun getTopEmojis(
            chatId: Long,
            jid: String? = null,
            startTime: Long? = null,
            endTime: Long? = null,
            limit: Int = 20,
        ): List<EmojiStat> {
            val conditions = mutableListOf<String>()
            val args = mutableListOf<String>()

            conditions.add("chat_row_id = ? AND text_data IS NOT NULL AND message_type = 0")
            args.add(chatId.toString())

            if (jid != null) {
                if (jid == "me@s.whatsapp.net") {
                    conditions.add("from_me = 1")
                } else {
                    conditions.add(
                        """
                        (
                            (sender_jid_row_id = (SELECT _id FROM jid WHERE raw_string = ?))
                            OR 
                            (from_me = 0 AND sender_jid_row_id = 0)
                        )
                        """.trimIndent(),
                    )
                    args.add(jid)
                }
            }

            if (startTime != null) {
                conditions.add("timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                conditions.add("timestamp <= ?")
                args.add(endTime.toString())
            }

            val query =
                """
                SELECT text_data
                FROM message
                WHERE ${conditions.joinToString(" AND ")}
                """.trimIndent()

            val freqEmojis = mutableMapOf<String, Int>()

            database.getMsgDb().rawQuery(query, args.toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) {
                    val text = cursor.getString(0)
                    if (text.isNullOrBlank()) continue
                    EmojiExtractor.extractEmojis(text).forEach { emoji ->
                        val base = EmojiExtractor.stripSkinTone(emoji)
                        freqEmojis[base] = (freqEmojis[base] ?: 0) + 1
                    }
                }
            }
            return LexicalRanking.orderedEntries(freqEmojis).take(limit).map { EmojiStat(it.key, it.value) }
        }

        /**
         * Estrae parole e emoji per una chat in un'unica query.
         */
        fun getWordsAndEmojis(
            chatId: Long,
            jid: String? = null,
            startTime: Long? = null,
            endTime: Long? = null,
            wordsLimit: Int = 20,
            emojisLimit: Int = 20,
        ): Pair<List<WordFrequency>, List<EmojiStat>> {
            val conditions = mutableListOf<String>()
            val args = mutableListOf<String>()

            conditions.add("chat_row_id = ? AND text_data IS NOT NULL AND message_type = 0")
            args.add(chatId.toString())

            if (jid != null) {
                if (jid == "me@s.whatsapp.net") {
                    conditions.add("from_me = 1")
                } else {
                    conditions.add(
                        """
                        (
                            (sender_jid_row_id = (SELECT _id FROM jid WHERE raw_string = ?))
                            OR 
                            (from_me = 0 AND sender_jid_row_id = 0)
                        )
                        """.trimIndent(),
                    )
                    args.add(jid)
                }
            }

            if (startTime != null) {
                conditions.add("timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                conditions.add("timestamp <= ?")
                args.add(endTime.toString())
            }

            val query =
                """
                SELECT text_data
                FROM message
                WHERE ${conditions.joinToString(" AND ")}
                """.trimIndent()

            val freqWords = mutableMapOf<String, Int>()
            val freqEmojis = mutableMapOf<String, Int>()

            database.getMsgDb().rawQuery(query, args.toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) {
                    val text = cursor.getString(0)
                    if (text.isNullOrBlank()) continue

                    EmojiExtractor.extractEmojis(text).forEach { emoji ->
                        val base = EmojiExtractor.stripSkinTone(emoji)
                        freqEmojis[base] = (freqEmojis[base] ?: 0) + 1
                    }

                    LexicalTokenizer.forEachWord(text) { word ->
                        freqWords[word] = (freqWords[word] ?: 0) + 1
                    }
                }
            }

            val topWords = LexicalRanking.orderedEntries(freqWords).take(wordsLimit).map { WordFrequency(it.key, it.value) }
            val topEmojis = LexicalRanking.orderedEntries(freqEmojis).take(emojisLimit).map { EmojiStat(it.key, it.value) }
            return topWords to topEmojis
        }

        fun getEmojiStatsBySender(
            chatId: Long?,
            startTime: Long? = null,
            endTime: Long? = null,
        ): List<UserEmojiStat> {
            val queryBuilder = StringBuilder()
            val args = mutableListOf<String>()

            if (chatId != null) {
                queryBuilder.append(
                    """
                    SELECT 
                        CASE 
                            WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
                            ELSE COALESCE(j.raw_string, 'unknown')
                        END AS jid,
                        m.text_data
                    FROM message m
                    LEFT JOIN jid j ON m.sender_jid_row_id = j._id
                    WHERE m.chat_row_id = ? AND m.message_type = 0 AND m.text_data IS NOT NULL
                    """.trimIndent(),
                )
                args.add(chatId.toString())
            } else {
                queryBuilder.append(
                    """
                    SELECT 
                        CASE 
                            WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
                            ELSE COALESCE(j.raw_string, 'unknown')
                        END AS jid,
                        m.text_data
                    FROM message m
                    LEFT JOIN jid j ON m.sender_jid_row_id = j._id
                    WHERE m.message_type = 0 AND m.text_data IS NOT NULL
                    """.trimIndent(),
                )
            }

            if (startTime != null) {
                queryBuilder.append(" AND m.timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                queryBuilder.append(" AND m.timestamp <= ?")
                args.add(endTime.toString())
            }

            val cursor = database.getMsgDb().rawQuery(queryBuilder.toString(), args.toTypedArray())

            val accumulator = SenderEmojiAccumulator()
            cursor.use {
                while (it.moveToNext()) {
                    val jid = it.getString(0)
                    val text = it.getString(1)
                    if (!text.isNullOrBlank()) {
                        accumulator.add(jid, text)
                    }
                }
            }

            return accumulator.summaries().map { summary ->
                val topEmoji =
                    LexicalRanking.orderedEntries(summary.emojiFrequencies)
                        .take(5)
                        .map { EmojiStat(it.key, it.value) }

                UserEmojiStat(
                    jid = summary.sender,
                    displayName = null,
                    totalEmojiCount = summary.totalCount,
                    topEmoji = topEmoji,
                )
            }
        }

        fun guessUserJid(): String? {
            val query =
                """
                SELECT j.raw_string
                FROM message m
                JOIN jid j ON m.sender_jid_row_id = j._id
                WHERE m.from_me = 1 AND j.raw_string LIKE '%@s.whatsapp.net'
                GROUP BY j.raw_string
                ORDER BY COUNT(*) DESC
                LIMIT 1
                """.trimIndent()

            val cursor = database.getMsgDb().rawQuery(query, null)
            return cursor.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }

        /**
         * Stima il LID (@lid) dell'utente corrente cercando il LID piu' frequente
         * nei messaggi regolari inviati da me (from_me = 1, non messaggi di sistema).
         * Necessario perche' in alcuni account WhatsApp il jid_map non mappa
         * tutti i LID dell'utente verso il JID reale @s.whatsapp.net.
         */
        fun guessUserLid(): String? {
            val query =
                """
                SELECT j.raw_string
                FROM message m
                JOIN jid j ON m.sender_jid_row_id = j._id
                WHERE m.from_me = 1
                  AND m.message_type NOT IN (7, 15)
                  AND j.raw_string LIKE '%@lid'
                GROUP BY j.raw_string
                ORDER BY COUNT(*) DESC
                LIMIT 1
                """.trimIndent()

            val cursor = database.getMsgDb().rawQuery(query, null)
            return cursor.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }

        fun getGroupParticipantHistory(chatId: Long): List<GroupParticipantHistoryEntity> {
            val query =
                """
                SELECT 
                    m.timestamp, 
                    c.jid_row_id,
                    CASE
                        WHEN real_part.raw_string IS NOT NULL THEN real_part.raw_string
                        WHEN j_part.raw_string IS NOT NULL THEN j_part.raw_string
                        WHEN real_sender.raw_string IS NOT NULL THEN real_sender.raw_string
                        WHEN j_sender.raw_string IS NOT NULL THEN j_sender.raw_string
                        ELSE 'unknown'
                    END AS user_jid,
                    sys.action_type,
                    CASE
                        WHEN real_sender.raw_string IS NOT NULL THEN real_sender.raw_string
                        WHEN m.sender_jid_row_id > 0 THEN j_sender.raw_string
                        ELSE 'unknown'
                    END AS admin_jid,
                    m.text_data
                FROM message m
                JOIN chat c ON m.chat_row_id = c._id
                JOIN message_system sys ON m._id = sys.message_row_id
                LEFT JOIN message_system_chat_participant mscp ON m._id = mscp.message_row_id
                LEFT JOIN jid j_part ON mscp.user_jid_row_id = j_part._id
                LEFT JOIN jid_map jm_part ON jm_part.lid_row_id = j_part._id
                LEFT JOIN jid real_part ON real_part._id = jm_part.jid_row_id
                LEFT JOIN jid j_sender ON m.sender_jid_row_id = j_sender._id
                LEFT JOIN jid_map jm_sender ON jm_sender.lid_row_id = j_sender._id
                LEFT JOIN jid real_sender ON real_sender._id = jm_sender.jid_row_id
                WHERE m.chat_row_id = ? AND sys.action_type IN (4, 5, 6, 7, 12, 13, 14, 15, 20, 27)
                ORDER BY m.timestamp DESC
                """.trimIndent()

            val cursor = database.getMsgDb().rawQuery(query, arrayOf(chatId.toString()))
            return cursor.use {
                buildList {
                    while (it.moveToNext()) {
                        val rawAction = it.getInt(3)
                        val textData = it.getString(5)
                        val mappedAction =
                            when (rawAction) {
                                4, 12, 13, 20 -> 1 // Add (aggiunto il 13)
                                5, 7 -> 6 // Leave
                                14 -> 3 // Promote (spostato il 14 qui)
                                15 -> if (textData.isNullOrEmpty()) 6 else 8 // 6=Leave se vuoto, 8=Description se pieno
                                27 -> if (textData.isNullOrEmpty()) 0 else 8 // Description Change
                                else -> 0
                            }
                        if (mappedAction > 0) {
                            add(
                                GroupParticipantHistoryEntity(
                                    timestamp = it.getLong(0),
                                    gjid = "",
                                    jid = it.getString(2),
                                    action = mappedAction,
                                    textData = textData,
                                ),
                            )
                        }
                    }
                }
            }
        }

        fun getGroupNameHistory(chatId: Long): List<GroupNameChangeEntity> {
            val query =
                """
                SELECT 
                    m.timestamp, 
                    svc.old_data, 
                    CASE
                        WHEN real_j.raw_string IS NOT NULL THEN real_j.raw_string
                        WHEN m.sender_jid_row_id > 0 THEN j.raw_string
                        ELSE 'unknown'
                    END AS sender_jid,
                    m.text_data
                FROM message m
                JOIN message_system sys ON m._id = sys.message_row_id
                LEFT JOIN message_system_value_change svc ON m._id = svc.message_row_id
                LEFT JOIN jid j ON m.sender_jid_row_id = j._id
                LEFT JOIN jid_map jm ON jm.lid_row_id = j._id
                LEFT JOIN jid real_j ON real_j._id = jm.jid_row_id
                WHERE m.chat_row_id = ? AND sys.action_type = 1
                ORDER BY m.timestamp DESC
                """.trimIndent()

            val cursor = database.getMsgDb().rawQuery(query, arrayOf(chatId.toString()))
            return cursor.use {
                buildList {
                    while (it.moveToNext()) {
                        add(
                            GroupNameChangeEntity(
                                timestamp = it.getLong(0),
                                oldData = it.getString(1) ?: "",
                                senderJid = it.getString(2) ?: "unknown",
                                newNameFallback = it.getString(3),
                            ),
                        )
                    }
                }
            }
        }

        private fun countEmojis(
            texts: List<String>,
            limit: Int,
        ): List<EmojiStat> {
            return LexicalRanking.orderedEntries(buildEmojiFrequencyMap(texts))
                .take(limit)
                .map { EmojiStat(it.key, it.value) }
        }

        /**
         * Statistiche sui media per tipo MIME.
         *
         * @param includeStickers Se true, rimuove l'esclusione di message_type=20 (sticker).
         *   Deve essere true in Lite Mode perche' gli sticker hanno mime_type='image/webp'
         *   e vanno conteggiati come media. In Root Mode rimane false (sticker esclusi).
         */
        fun getMediaStats(
            chatId: Long,
            startTime: Long? = null,
            endTime: Long? = null,
            includeStickers: Boolean = false,
        ): List<MediaTypeStat> {
            // In Root Mode gli sticker (message_type=20) non hanno mime_type e vengono esclusi.
            // In Lite Mode il LiteDbWriter li importa con mime_type='image/webp', quindi vanno inclusi.
            val conditions = mutableListOf("m.chat_row_id = ?", "m.message_type != 7")
            val args = mutableListOf(chatId.toString())
            if (!includeStickers) conditions.add("m.message_type != 20")

            if (startTime != null) {
                conditions.add("m.timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                conditions.add("m.timestamp <= ?")
                args.add(endTime.toString())
            }

            val whereClause = conditions.joinToString(" AND ")
            val query =
                """
                SELECT mime_type, COUNT(*) AS count, COALESCE(SUM(file_size), 0) AS total_size
                FROM (
                    SELECT
                        CASE
                            WHEN mm.mime_type IS NOT NULL THEN mm.mime_type
                            WHEN m.message_type = 1 THEN 'image/jpeg'
                            WHEN m.message_type = 2 THEN 'audio/ogg'
                            WHEN m.message_type = 3 THEN 'video/mp4'
                            WHEN m.message_type = 13 THEN 'video/mp4'
                            ELSE 'unknown'
                        END AS mime_type,
                        mm.file_size AS file_size
                    FROM message m
                    JOIN message_media mm ON m._id = mm.message_row_id
                    WHERE $whereClause

                    UNION ALL

                    SELECT
                        CASE
                            WHEN mm.mime_type IS NOT NULL THEN mm.mime_type
                            WHEN m.message_type = 1 THEN 'image/jpeg'
                            WHEN m.message_type = 2 THEN 'audio/ogg'
                            WHEN m.message_type = 3 THEN 'video/mp4'
                            WHEN m.message_type = 13 THEN 'video/mp4'
                            ELSE 'unknown'
                        END AS mime_type,
                        mm.file_size AS file_size
                    FROM message m
                    JOIN addon_message_media mm ON m._id = mm.message_row_id
                    WHERE $whereClause
                )
                GROUP BY mime_type
                ORDER BY count DESC
                """.trimIndent()

            val cursor = database.getMsgDb().rawQuery(query, (args + args).toTypedArray())
            return cursor.use { parseMediaStats(it) }
        }

        /**
         * Conteggio messaggi per mittente in una chat (per pie chart).
         * Usa from_me + sender_jid per distinguere correttamente in chat 1-a-1 e gruppi.
         */
        fun getMessageCountBySender(
            chatId: Long,
            startTime: Long? = null,
            endTime: Long? = null,
        ): List<it.luigiscialpi.chatstat.data.db.model.SenderStat> {
            val conditions = mutableListOf("m.chat_row_id = ?", "m.message_type NOT IN (7, 15, 90)")
            val args = mutableListOf(chatId.toString())

            if (startTime != null) {
                conditions.add("m.timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                conditions.add("m.timestamp <= ?")
                args.add(endTime.toString())
            }

            val query =
                """
                SELECT
                    CASE 
                        WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
                        WHEN real_jid.raw_string IS NOT NULL THEN real_jid.raw_string
                        WHEN sender_jid.raw_string IS NOT NULL THEN sender_jid.raw_string
                        ELSE COALESCE(chat_jid.raw_string, 'unknown')
                    END AS canonical_jid,
                    CASE 
                        WHEN m.from_me = 1 THEN 'Tu'
                        WHEN real_jid.raw_string IS NOT NULL THEN real_jid.raw_string
                        WHEN sender_jid.raw_string IS NOT NULL THEN sender_jid.raw_string
                        ELSE COALESCE(chat_jid.raw_string, 'Sconosciuto')
                    END AS sender_name,
                    COUNT(*) AS msg_count
                FROM message m
                LEFT JOIN jid sender_jid ON m.sender_jid_row_id = sender_jid._id AND m.sender_jid_row_id > 0
                LEFT JOIN jid_map jm ON jm.lid_row_id = sender_jid._id
                LEFT JOIN jid real_jid ON real_jid._id = jm.jid_row_id
                LEFT JOIN chat c ON m.chat_row_id = c._id
                LEFT JOIN jid chat_jid ON c.jid_row_id = chat_jid._id
                WHERE ${conditions.joinToString(" AND ")}
                GROUP BY canonical_jid
                ORDER BY msg_count DESC
                """.trimIndent()

            val cursor = database.getMsgDb().rawQuery(query, args.toTypedArray())
            return cursor.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(
                            it.luigiscialpi.chatstat.data.db.model.SenderStat(
                                jid = cursor.getString(0) ?: "",
                                displayName = cursor.getString(1) ?: "Sconosciuto",
                                count = cursor.getInt(2),
                            ),
                        )
                    }
                }
            }
        }

        /**
         * Chi ha iniziato più conversazioni.
         * Una "nuova conversazione" = messaggio dopo almeno 3 ore di silenzio.
         */
        fun getConversationStarters(chatId: Long): ConversationStarterStats {
            val query =
                """
                SELECT
                    from_me,
                    COUNT(*) AS starter_count
                FROM (
                    SELECT
                        from_me,
                        timestamp,
                        LAG(timestamp) OVER (ORDER BY timestamp) AS prev_timestamp
                    FROM message
                    WHERE chat_row_id = ? AND message_type NOT IN (7, 15, 90)
                )
                WHERE prev_timestamp IS NULL
                   OR (timestamp - prev_timestamp) > 10800000
                GROUP BY from_me
                """.trimIndent()

            val cursor = database.getMsgDb().rawQuery(query, arrayOf(chatId.toString()))
            return cursor.use { parseConversationStarters(it) }
        }

        /**
         * Chi ha iniziato più conversazioni, per singolo mittente.
         * Per gruppi: ritorna il dettaglio per ogni membro.
         * Per 1-a-1: ritorna Tu vs l'altra persona (con JID per risoluzione nome).
         */
        fun getConversationStartersBySender(
            chatId: Long,
            startTime: Long? = null,
            endTime: Long? = null,
        ): List<it.luigiscialpi.chatstat.data.db.model.SenderStat> {
            val timeConditions = mutableListOf<String>()
            val args = mutableListOf(chatId.toString())

            if (startTime != null) {
                timeConditions.add("AND timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                timeConditions.add("AND timestamp <= ?")
                args.add(endTime.toString())
            }
            val timeFilter = timeConditions.joinToString(" ")

            val query =
                """
                SELECT
                    CASE 
                        WHEN from_me = 1 THEN 'me@s.whatsapp.net'
                        WHEN real_jid IS NOT NULL THEN real_jid
                        WHEN sender_jid IS NOT NULL THEN sender_jid
                        ELSE COALESCE(chat_jid, 'unknown')
                    END AS starter_jid,
                    COUNT(*) AS starter_count
                FROM (
                    SELECT
                        m.from_me,
                        CASE WHEN m.sender_jid_row_id > 0 THEN sj.raw_string ELSE NULL END AS sender_jid,
                        CASE WHEN m.sender_jid_row_id > 0 THEN rj.raw_string ELSE NULL END AS real_jid,
                        cj.raw_string AS chat_jid,
                        m.timestamp,
                        LAG(m.timestamp) OVER (ORDER BY m.timestamp) AS prev_timestamp
                    FROM message m
                    LEFT JOIN jid sj ON m.sender_jid_row_id = sj._id AND m.sender_jid_row_id > 0
                    LEFT JOIN jid_map jm ON jm.lid_row_id = sj._id
                    LEFT JOIN jid rj ON rj._id = jm.jid_row_id
                    LEFT JOIN chat c ON m.chat_row_id = c._id
                    LEFT JOIN jid cj ON c.jid_row_id = cj._id
                    WHERE m.chat_row_id = ? AND m.message_type NOT IN (7, 15, 90) $timeFilter
                )
                WHERE prev_timestamp IS NULL
                   OR (timestamp - prev_timestamp) > 10800000
                GROUP BY starter_jid
                ORDER BY starter_count DESC
                """.trimIndent()

            val cursor = database.getMsgDb().rawQuery(query, args.toTypedArray())
            return cursor.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(
                            it.luigiscialpi.chatstat.data.db.model.SenderStat(
                                jid = cursor.getString(0) ?: "",
                                displayName = cursor.getString(0) ?: "Sconosciuto",
                                count = cursor.getInt(1),
                            ),
                        )
                    }
                }
            }
        }

        /**
         * Conta i file media filtrati per data.
         *
         * @param includeStickers Se true, rimuove l'esclusione di message_type=20 (sticker).
         *   Deve essere true in Lite Mode perche' gli sticker hanno mime_type='image/webp'.
         */
        fun getMediaCount(
            startTime: Long? = null,
            endTime: Long? = null,
            includeStickers: Boolean = false,
        ): Int {
            // La clausola base esclude sempre i messaggi di sistema (type 7).
            // La condizione sugli sticker (type 20) viene aggiunta solo in Root Mode;
            // in Lite Mode gli sticker hanno mime_type e devono essere conteggiati.
            val conditions = mutableListOf("m.message_type != 7")
            if (!includeStickers) conditions.add("m.message_type != 20")
            val args = mutableListOf<String>()
            if (startTime != null) {
                conditions.add("m.timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                conditions.add("m.timestamp <= ?")
                args.add(endTime.toString())
            }

            val whereClause = conditions.joinToString(" AND ")
            val query =
                """
                SELECT
                    (SELECT COUNT(*) FROM message m
                     JOIN message_media mm ON m._id = mm.message_row_id
                     WHERE $whereClause)
                    +
                    (SELECT COUNT(*) FROM message m
                     JOIN addon_message_media mm ON m._id = mm.message_row_id
                     WHERE $whereClause)
                """.trimIndent()
            val cursor = database.getMsgDb().rawQuery(query, (args + args).toTypedArray())
            return cursor.use { if (it.moveToFirst()) it.getInt(0) else 0 }
        }

        /** Timestamp del messaggio più vecchio (ms). */
        fun getOldestTimestamp(): Long {
            val cursor =
                database.getMsgDb().rawQuery(
                    "SELECT MIN(timestamp) FROM message WHERE message_type NOT IN (7, 15, 90) AND timestamp > 0",
                    null,
                )
            return cursor.use { if (it.moveToFirst()) it.getLong(0) else 0L }
        }

        /** Timestamp del primo messaggio di una chat con filtro temporale. */
        fun getFirstMessageTimestamp(
            chatId: Long,
            startTime: Long? = null,
            endTime: Long? = null,
        ): Long {
            val queryBuilder =
                StringBuilder(
                    """
                    SELECT MIN(timestamp) FROM message WHERE chat_row_id = ? AND message_type NOT IN (7, 15, 90) AND timestamp > 0
                    """.trimIndent(),
                )
            val args = mutableListOf(chatId.toString())

            if (startTime != null) {
                queryBuilder.append(" AND timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                queryBuilder.append(" AND timestamp <= ?")
                args.add(endTime.toString())
            }

            val cursor = database.getMsgDb().rawQuery(queryBuilder.toString(), args.toTypedArray())
            return cursor.use { if (it.moveToFirst()) it.getLong(0) else 0L }
        }

        /** Timestamp dell'ultimo messaggio di una chat con filtro temporale. */
        fun getLastMessageTimestamp(
            chatId: Long,
            startTime: Long? = null,
            endTime: Long? = null,
        ): Long {
            val queryBuilder =
                StringBuilder(
                    """
                    SELECT MAX(timestamp) FROM message WHERE chat_row_id = ? AND message_type NOT IN (7, 15, 90) AND timestamp > 0
                    """.trimIndent(),
                )
            val args = mutableListOf(chatId.toString())

            if (startTime != null) {
                queryBuilder.append(" AND timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                queryBuilder.append(" AND timestamp <= ?")
                args.add(endTime.toString())
            }

            val cursor = database.getMsgDb().rawQuery(queryBuilder.toString(), args.toTypedArray())
            return cursor.use { if (it.moveToFirst()) it.getLong(0) else 0L }
        }

        /** Messaggio più lungo di una chat. */
        fun getLongestMessage(chatId: Long): String {
            val cursor =
                database.getMsgDb().rawQuery(
                    """SELECT text_data FROM message 
               WHERE chat_row_id = ? AND message_type = 0 AND text_data IS NOT NULL
               ORDER BY LENGTH(text_data) DESC LIMIT 1""",
                    arrayOf(chatId.toString()),
                )
            return cursor.use { if (it.moveToFirst()) it.getString(0) ?: "" else "" }
        }

        /** Lunghezza media dei messaggi in una chat con filtro temporale. */
        fun getAverageMessageLength(
            chatId: Long,
            startTime: Long? = null,
            endTime: Long? = null,
        ): Float {
            val queryBuilder =
                StringBuilder(
                    """
                    SELECT AVG(LENGTH(text_data)) FROM message 
                    WHERE chat_row_id = ? AND message_type = 0 AND text_data IS NOT NULL
                    """.trimIndent(),
                )
            val args = mutableListOf(chatId.toString())

            if (startTime != null) {
                queryBuilder.append(" AND timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                queryBuilder.append(" AND timestamp <= ?")
                args.add(endTime.toString())
            }

            val cursor = database.getMsgDb().rawQuery(queryBuilder.toString(), args.toTypedArray())
            return cursor.use { if (it.moveToFirst()) it.getFloat(0) else 0f }
        }

        /**
         * Restituisce le date (come epoch day) in cui c'è stato almeno un messaggio.
         * Usato per calcolare il longest streak.
         * Supporta filtro temporale opzionale.
         */
        fun getActiveDates(startTime: Long? = null): List<Long> {
            val queryBuilder =
                StringBuilder(
                    """
                    SELECT DISTINCT CAST(timestamp / 86400000 AS INTEGER) AS epoch_day
                    FROM message
                    WHERE message_type NOT IN (7, 15, 90) AND timestamp > 0
                    """.trimIndent(),
                )
            val args = mutableListOf<String>()
            if (startTime != null) {
                queryBuilder.append(" AND timestamp >= ?")
                args.add(startTime.toString())
            }
            queryBuilder.append(" ORDER BY epoch_day")

            val cursor = database.getMsgDb().rawQuery(queryBuilder.toString(), args.toTypedArray())
            return cursor.use {
                buildList {
                    while (it.moveToNext()) add(it.getLong(0))
                }
            }
        }

        /**
         * Calcola il tempo medio di risposta (ms) per una chat.
         * Considera solo i cambi di mittente e ignora risposte dopo 24h.
         */
        fun getAverageResponseTime(
            chatId: Long,
            startTime: Long? = null,
            endTime: Long? = null,
        ): Long {
            val timeConditions = mutableListOf<String>()
            val args = mutableListOf(chatId.toString())
            if (startTime != null) {
                timeConditions.add("AND timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                timeConditions.add("AND timestamp <= ?")
                args.add(endTime.toString())
            }
            val timeFilter = if (timeConditions.isNotEmpty()) " ${timeConditions.joinToString(" ")}" else ""

            val query =
                """
                SELECT AVG(response_time) FROM (
                    SELECT
                        timestamp - LAG(timestamp) OVER (ORDER BY timestamp) AS response_time,
                        from_me,
                        LAG(from_me) OVER (ORDER BY timestamp) AS prev_from_me
                    FROM message
                    WHERE chat_row_id = ? AND message_type NOT IN (7, 15, 90)$timeFilter
                )
                WHERE prev_from_me IS NOT NULL AND from_me != prev_from_me
                  AND response_time > 0 AND response_time < 86400000
                """.trimIndent()

            val cursor = database.getMsgDb().rawQuery(query, args.toTypedArray())
            return cursor.use { if (it.moveToFirst()) it.getLong(0) else 0L }
        }

        /**
         * Conta i messaggi totali nel database con filtro temporale opzionale.
         */
        fun getTotalMessageCount(
            startTime: Long? = null,
            endTime: Long? = null,
        ): Int {
            val queryBuilder = StringBuilder("SELECT COUNT(*) FROM message WHERE message_type NOT IN (7, 15, 90)")
            val args = mutableListOf<String>()
            if (startTime != null) {
                queryBuilder.append(" AND timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                queryBuilder.append(" AND timestamp <= ?")
                args.add(endTime.toString())
            }
            val cursor = database.getMsgDb().rawQuery(queryBuilder.toString(), args.toTypedArray())
            return cursor.use { if (it.moveToFirst()) it.getInt(0) else 0 }
        }

        /**
         * Ricerca una parola e restituisce il conteggio OCCORRENZE ESATTE per mittente.
         * Usa from_me per distinguere i messaggi propri da quelli ricevuti,
         * poiché nelle chat 1-a-1 sender_jid_row_id è sempre 0.
         * Per i gruppi, usa sender_jid_row_id quando disponibile.
         * Conta solo occorrenze esatte della parola (non sottostringhe).
         */
        fun searchWordFrequency(
            word: String,
            chatId: Long? = null,
            startTime: Long? = null,
            endTime: Long? = null,
            isCaseSensitive: Boolean = false,
            isExactMatch: Boolean = false,
            onlyQuestions: Boolean = false,
            multiWordMode: Int = 0,
            limit: Int = 20,
        ): List<it.luigiscialpi.chatstat.data.db.model.WordSearchResult> {
            val isMulti = multiWordMode != 0
            val terms =
                if (isMulti) {
                    word.split(" ").filter { it.isNotBlank() }
                } else {
                    listOf(word)
                }

            if (terms.isEmpty()) return emptyList()
            val matchers = terms.map { WordSearchMatcher(it, isCaseSensitive, isExactMatch) }

            val conditions = mutableListOf("m.text_data IS NOT NULL", "m.message_type = 0")
            val args = mutableListOf<String>()

            // Pre-filtro SQL
            if (multiWordMode == 2) { // OR logic
                val orConditions = mutableListOf<String>()
                for (term in terms) {
                    val searchTerm = if (isCaseSensitive) term else term.lowercase()
                    orConditions.add("m.text_data LIKE '%' || ? || '%'")
                    args.add(searchTerm)
                }
                conditions.add("(" + orConditions.joinToString(" OR ") + ")")
            } else { // OFF (single term) or AND logic
                for (term in terms) {
                    val searchTerm = if (isCaseSensitive) term else term.lowercase()
                    conditions.add("m.text_data LIKE '%' || ? || '%'")
                    args.add(searchTerm)
                }
            }

            if (chatId != null) {
                conditions.add("m.chat_row_id = ?")
                args.add(chatId.toString())
            }
            if (startTime != null) {
                conditions.add("m.timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                conditions.add("m.timestamp <= ?")
                args.add(endTime.toString())
            }

            // Carica solo i messaggi che contengono la parola
            val query =
                """
                SELECT
                    m.from_me,
                    CASE 
                        WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
                        WHEN rj.raw_string IS NOT NULL THEN rj.raw_string
                        WHEN sj.raw_string IS NOT NULL THEN sj.raw_string
                        ELSE COALESCE(cj.raw_string, 'unknown')
                    END AS other_jid,
                    CASE 
                        WHEN m.from_me = 1 THEN 'Tu'
                        WHEN rj.raw_string IS NOT NULL THEN rj.raw_string
                        WHEN sj.raw_string IS NOT NULL THEN sj.raw_string
                        ELSE cj.raw_string
                    END AS other_name,
                    m.text_data
                FROM message m
                LEFT JOIN jid sj ON m.sender_jid_row_id = sj._id AND m.sender_jid_row_id > 0
                LEFT JOIN jid_map jm ON jm.lid_row_id = sj._id
                LEFT JOIN jid rj ON rj._id = jm.jid_row_id
                LEFT JOIN chat c ON m.chat_row_id = c._id
                LEFT JOIN jid cj ON c.jid_row_id = cj._id
                WHERE ${conditions.joinToString(" AND ")}
                """.trimIndent()

            android.util.Log.d("ChatStat", "searchWordFrequency: chatId=$chatId, word=$word")

            val cursor = database.getMsgDb().rawQuery(query, args.toTypedArray())

            // Conta occorrenze esatte della parola per ogni mittente
            data class SenderInfo(val jid: String, val displayName: String?)
            val counts = mutableMapOf<SenderInfo, Int>()

            cursor.use { cur ->
                while (cur.moveToNext()) {
                    val fromMe = cur.getInt(0)
                    val otherJid = cur.getString(1) ?: "unknown"
                    val otherName = cur.getString(2)
                    val text = cur.getString(3) ?: continue

                    // Filtro "Solo Domande": se attivo, salta i messaggi senza "?"
                    if (onlyQuestions && !text.contains("?")) continue

                    val sender =
                        if (fromMe == 1) {
                            SenderInfo("me@s.whatsapp.net", "Tu")
                        } else {
                            SenderInfo(otherJid, otherName)
                        }

                    var totalOccurrences = 0
                    var matchFound = false

                    if (multiWordMode == 2) { // OR logic: at least one term
                        for (matcher in matchers) {
                            val count = matcher.countOccurrences(text)
                            if (count > 0) {
                                matchFound = true
                                totalOccurrences += count
                            }
                        }
                    } else { // OFF or AND logic: all terms must be present
                        var allTermsPresent = true
                        for (matcher in matchers) {
                            val count = matcher.countOccurrences(text)
                            if (count == 0) {
                                allTermsPresent = false
                                break
                            }
                            totalOccurrences += count
                        }
                        matchFound = allTermsPresent
                    }

                    if (matchFound && totalOccurrences > 0) {
                        // In modalita' Multi (AND/OR), conta 1 per messaggio
                        val increment = if (isMulti) 1 else totalOccurrences
                        counts[sender] = (counts[sender] ?: 0) + increment
                    }
                }
            }

            android.util.Log.d("ChatStat", "searchWordFrequency results: ${counts.size} senders")

            return counts.entries
                .sortedByDescending { it.value }
                .take(limit)
                .map { (sender, count) ->
                    it.luigiscialpi.chatstat.data.db.model.WordSearchResult(
                        jid = sender.jid,
                        displayName = sender.displayName,
                        count = count,
                    )
                }
        }

        /**
         * Restituisce i messaggi che contengono la parola cercata,
         * filtrati per mittente (JID). Supporta filtro temporale e per chat.
         * Ordinamento: timestamp DESC (messaggi piu' recenti prima).
         */
        fun searchWordMessages(
            word: String,
            senderJid: String,
            chatId: Long? = null,
            startTime: Long? = null,
            endTime: Long? = null,
            isCaseSensitive: Boolean = false,
            isExactMatch: Boolean = false,
            onlyQuestions: Boolean = false,
            multiWordMode: Int = 0,
        ): List<it.luigiscialpi.chatstat.data.db.model.WordMessageResult> {
            val isMulti = multiWordMode != 0
            val terms =
                if (isMulti) {
                    word.split(" ").filter { it.isNotBlank() }
                } else {
                    listOf(word)
                }

            if (terms.isEmpty()) return emptyList()
            val matchers = terms.map { WordSearchMatcher(it, isCaseSensitive, isExactMatch) }

            val conditions = mutableListOf("m.text_data IS NOT NULL", "m.message_type = 0")
            val args = mutableListOf<String>()

            // Pre-filtro SQL
            if (multiWordMode == 2) { // OR logic
                val orConditions = mutableListOf<String>()
                for (term in terms) {
                    val searchTerm = if (isCaseSensitive) term else term.lowercase()
                    orConditions.add("m.text_data LIKE '%' || ? || '%'")
                    args.add(searchTerm)
                }
                conditions.add("(" + orConditions.joinToString(" OR ") + ")")
            } else { // OFF or AND logic
                for (term in terms) {
                    val searchTerm = if (isCaseSensitive) term else term.lowercase()
                    conditions.add("m.text_data LIKE '%' || ? || '%'")
                    args.add(searchTerm)
                }
            }

            if (senderJid == "me@s.whatsapp.net") {
                conditions.add("m.from_me = 1")
            } else {
                conditions.add("m.from_me = 0")
                conditions.add("(rj.raw_string = ? OR sj.raw_string = ? OR cj.raw_string = ?)")
                args.add(senderJid)
                args.add(senderJid)
                args.add(senderJid)
            }

            if (chatId != null) {
                conditions.add("m.chat_row_id = ?")
                args.add(chatId.toString())
            }
            if (startTime != null) {
                conditions.add("m.timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                conditions.add("m.timestamp <= ?")
                args.add(endTime.toString())
            }

            val query =
                """
                SELECT 
                    m.text_data, 
                    m.timestamp, 
                    m.chat_row_id,
                    COALESCE(cj.raw_string, '') AS chat_jid,
                    c.subject AS chat_subject
                FROM message m
                LEFT JOIN jid sj ON m.sender_jid_row_id = sj._id AND m.sender_jid_row_id > 0
                LEFT JOIN jid_map jm ON jm.lid_row_id = sj._id
                LEFT JOIN jid rj ON rj._id = jm.jid_row_id
                LEFT JOIN chat c ON m.chat_row_id = c._id
                LEFT JOIN jid cj ON c.jid_row_id = cj._id
                WHERE ${conditions.joinToString(" AND ")}
                ORDER BY m.timestamp DESC
                """.trimIndent()

            val results = mutableListOf<it.luigiscialpi.chatstat.data.db.model.WordMessageResult>()
            val cursor = database.getMsgDb().rawQuery(query, args.toTypedArray())

            cursor.use { cur ->
                while (cur.moveToNext()) {
                    val text = cur.getString(0) ?: continue

                    // Filtro "Solo Domande": se attivo, salta i messaggi senza "?"
                    if (onlyQuestions && !text.contains("?")) continue

                    // Verifica presenza termini
                    var matchFound = false
                    if (multiWordMode == 2) { // OR
                        matchFound = matchers.any { it.contains(text) }
                    } else { // OFF or AND
                        matchFound = matchers.all { it.contains(text) }
                    }

                    if (matchFound) {
                        val timestamp = cur.getLong(1)
                        val chatRowId = cur.getLong(2)
                        val chatJid = cur.getString(3) ?: ""
                        val chatSubject = cur.getString(4)

                        val displayName = chatSubject ?: chatJid

                        results.add(
                            it.luigiscialpi.chatstat.data.db.model.WordMessageResult(
                                text = text,
                                timestamp = timestamp,
                                chatRowId = chatRowId,
                                chatDisplayName = displayName,
                            ),
                        )
                    }
                }
            }
            return results
        }

        /**
         * Estrazione statistiche chiamate (audio vs video, perse, durata).
         * Usa la tabella call_log dedicata.
         * Supporta filtro per jid (chat) e temporale opzionale.
         * Per una chat specifica, splitta per from_me (Tu vs Altro).
         */
        fun getCallStats(
            chatId: Long? = null,
            startTime: Long? = null,
            endTime: Long? = null,
            limit: Int = 20,
        ): List<it.luigiscialpi.chatstat.data.db.model.CallStat> {
            val db = database.getMsgDb()
            val conditions = mutableListOf<String>()
            val args = mutableListOf<String>()

            if (chatId != null) {
                val hasCallMetadata =
                    db.rawQuery(
                        "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'lite_call_metadata'",
                        null,
                    ).use { it.moveToFirst() }
                val hasUnownedCallMetadata =
                    db.rawQuery(
                        "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'lite_unowned_call_metadata'",
                        null,
                    ).use { it.moveToFirst() }
                if (hasCallMetadata) {
                    val unownedFilter =
                        if (hasUnownedCallMetadata) {
                            "AND NOT EXISTS (SELECT 1 FROM lite_unowned_call_metadata AS unowned WHERE unowned.call_id = cl._id)"
                        } else {
                            ""
                        }
                    conditions.add(
                        """
                        (
                            EXISTS (SELECT 1 FROM lite_call_metadata AS metadata WHERE metadata.call_id = cl._id AND metadata.chat_id = ?)
                            OR (
                                NOT EXISTS (SELECT 1 FROM lite_call_metadata AS metadata WHERE metadata.call_id = cl._id)
                                $unownedFilter
                                AND EXISTS (
                                    SELECT 1 FROM chat c
                                    WHERE c._id = ?
                                      AND c.jid_row_id = CASE WHEN cl.group_jid_row_id > 0 THEN cl.group_jid_row_id ELSE cl.jid_row_id END
                                      AND (SELECT COUNT(*) FROM chat AS other WHERE other.jid_row_id = c.jid_row_id) = 1
                                )
                            )
                        )
                        """.trimIndent(),
                    )
                    args.add(chatId.toString())
                    args.add(chatId.toString())
                } else {
                    conditions.add(
                        """
                        EXISTS (
                            SELECT 1 FROM chat c
                            JOIN jid j2 ON c.jid_row_id = j2._id
                            WHERE c._id = ? AND (
                                cl.jid_row_id = c.jid_row_id
                                OR cl.group_jid_row_id = c.jid_row_id
                            )
                        )
                        """.trimIndent(),
                    )
                    args.add(chatId.toString())
                }
            }

            if (startTime != null) {
                conditions.add("cl.timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                conditions.add("cl.timestamp <= ?")
                args.add(endTime.toString())
            }

            val whereClause = if (conditions.isNotEmpty()) "WHERE ${conditions.joinToString(" AND ")}" else ""

            if (chatId != null) {
                // Per una chat specifica: splitta per from_me (Tu vs Altro)
                val query =
                    """
                    SELECT
                        CASE WHEN cl.from_me = 1 THEN 'me@s.whatsapp.net' ELSE COALESCE(j.raw_string, cl.jid_row_id || '@s.whatsapp.net') END AS jid,
                        COUNT(*) AS total_calls,
                        SUM(CASE WHEN cl.video_call = 1 THEN 1 ELSE 0 END) AS video_calls,
                        SUM(CASE WHEN cl.call_result = 0 THEN 1 ELSE 0 END) AS missed_calls,
                        COALESCE(SUM(cl.duration), 0) AS total_duration,
                        COALESCE(SUM(CASE WHEN cl.video_call = 0 THEN cl.duration ELSE 0 END), 0) AS audio_duration,
                        COALESCE(SUM(CASE WHEN cl.video_call = 1 THEN cl.duration ELSE 0 END), 0) AS video_duration
                    FROM call_log cl
                    LEFT JOIN jid j ON cl.jid_row_id = j._id
                    $whereClause
                    GROUP BY cl.from_me
                    ORDER BY total_calls DESC
                    """.trimIndent()
                val cursor = db.rawQuery(query, args.toTypedArray())
                return cursor.use { parseCallStats(it) }
            } else {
                // Vista globale: raggruppa per contatto
                val query =
                    """
                    SELECT
                        COALESCE(j.raw_string, cl.jid_row_id || '@s.whatsapp.net') AS jid,
                        COUNT(*) AS total_calls,
                        SUM(CASE WHEN cl.video_call = 1 THEN 1 ELSE 0 END) AS video_calls,
                        SUM(CASE WHEN cl.call_result = 0 THEN 1 ELSE 0 END) AS missed_calls,
                        COALESCE(SUM(cl.duration), 0) AS total_duration,
                        COALESCE(SUM(CASE WHEN cl.video_call = 0 THEN cl.duration ELSE 0 END), 0) AS audio_duration,
                        COALESCE(SUM(CASE WHEN cl.video_call = 1 THEN cl.duration ELSE 0 END), 0) AS video_duration
                    FROM call_log cl
                    LEFT JOIN jid j ON cl.jid_row_id = j._id
                    $whereClause
                    GROUP BY cl.jid_row_id
                    ORDER BY total_calls DESC
                    LIMIT $limit
                    """.trimIndent()
                val cursor = db.rawQuery(query, args.toTypedArray())
                return cursor.use { parseCallStats(it) }
            }
        }

        /**
         * Estrazione statistiche link E media.
         * Raggruppa per chat - mostra link e media per ogni conversazione.
         * Usa la tabella message_link con JOIN a message.
         * Supporta filtro per chat e temporale opzionale.
         */
        fun getLinkStats(
            chatId: Long? = null,
            startTime: Long? = null,
            endTime: Long? = null,
            limit: Int = 20,
            includeStickers: Boolean = false,
        ): List<it.luigiscialpi.chatstat.data.db.model.LinkStat> {
            val conditions = mutableListOf<String>("m.message_type != 7")
            val args = mutableListOf<String>()

            if (chatId != null) {
                conditions.add("m.chat_row_id = ?")
                args.add(chatId.toString())
            }
            if (startTime != null) {
                conditions.add("m.timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                conditions.add("m.timestamp <= ?")
                args.add(endTime.toString())
            }

            val mediaCondition = linkMediaExistsCondition(includeStickers)

            val query =
                """
                SELECT
                    j.raw_string AS jid,
                    j.raw_string AS display_name,
                    SUM(CASE WHEN m.text_data LIKE 'http%' OR m.text_data LIKE 'https%' THEN 1 ELSE 0 END) AS total_links,
                    SUM(CASE WHEN $mediaCondition THEN 1 ELSE 0 END) AS media_count,
                    c._id AS chat_id
                FROM message m
                INNER JOIN chat c ON m.chat_row_id = c._id
                INNER JOIN jid j ON c.jid_row_id = j._id
                WHERE ${conditions.joinToString(" AND ")}
                GROUP BY c._id
                HAVING total_links > 0 OR media_count > 0
                ORDER BY (total_links + media_count) DESC
                LIMIT $limit
                """.trimIndent()

            val cursor = database.getMsgDb().rawQuery(query, args.toTypedArray())
            return cursor.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(
                            LinkStat(
                                jid = cursor.getString(0) ?: "",
                                displayName = cursor.getString(1),
                                totalLinks = cursor.getInt(2),
                                mediaCount = cursor.getInt(3),
                                chatId = cursor.getLong(4),
                            ),
                        )
                    }
                }
            }
        }

        /**
         * Estrazione link per sender in una specifica chat.
         * Per chat singole: ritorna Tu vs Altro.
         * Per gruppi: ritorna tutti i partecipanti con i rispettivi link.
         */
        fun getLinkStatsBySender(
            chatId: Long,
            startTime: Long? = null,
            endTime: Long? = null,
            includeStickers: Boolean = false,
        ): List<it.luigiscialpi.chatstat.data.db.model.LinkStat> {
            val conditions = mutableListOf("m.chat_row_id = ?", "m.message_type != 7")
            val args = mutableListOf(chatId.toString())

            if (startTime != null) {
                conditions.add("m.timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                conditions.add("m.timestamp <= ?")
                args.add(endTime.toString())
            }

            val mediaCondition = linkMediaExistsCondition(includeStickers)

            // Usa from_me + chat_jid per distinguere correttamente nelle chat 1-a-1
            val query =
                """
                SELECT
                    CASE
                        WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
                        WHEN sender_jid.raw_string IS NOT NULL THEN sender_jid.raw_string
                        ELSE COALESCE(chat_jid.raw_string, 'other@s.whatsapp.net')
                    END AS sender_jid,
                    CASE
                        WHEN m.from_me = 1 THEN 'Tu'
                        WHEN sender_jid.raw_string IS NOT NULL THEN sender_jid.raw_string
                        ELSE chat_jid.raw_string
                    END AS sender_name,
                    SUM(CASE WHEN m.text_data LIKE 'http%' OR m.text_data LIKE 'https%' THEN 1 ELSE 0 END) AS total_links,
                    SUM(CASE WHEN $mediaCondition THEN 1 ELSE 0 END) AS media_count
                FROM message m
                LEFT JOIN jid sender_jid ON m.sender_jid_row_id = sender_jid._id AND m.sender_jid_row_id > 0
                LEFT JOIN chat c ON m.chat_row_id = c._id
                LEFT JOIN jid chat_jid ON c.jid_row_id = chat_jid._id
                WHERE ${conditions.joinToString(" AND ")}
                GROUP BY m.from_me, CASE
                    WHEN m.from_me = 1 THEN 'me@s.whatsapp.net'
                    WHEN sender_jid.raw_string IS NOT NULL THEN sender_jid.raw_string
                    ELSE COALESCE(chat_jid.raw_string, 'other@s.whatsapp.net')
                END
                HAVING total_links > 0 OR media_count > 0
                ORDER BY (total_links + media_count) DESC
                """.trimIndent()

            val cursor = database.getMsgDb().rawQuery(query, args.toTypedArray())
            return cursor.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(
                            LinkStat(
                                jid = cursor.getString(0) ?: "",
                                displayName = cursor.getString(1),
                                totalLinks = cursor.getInt(2),
                                mediaCount = cursor.getInt(3),
                            ),
                        )
                    }
                }
            }
        }

        private fun linkMediaExistsCondition(includeStickers: Boolean): String {
            val messageMediaMatch =
                "(mm.mime_type LIKE 'image/%' OR mm.mime_type LIKE 'video/%' OR mm.mime_type LIKE 'audio/%' " +
                    "OR (mm.mime_type IS NULL AND m.message_type IN (1, 2, 3, 13)))"
            val addonMediaMatch =
                "(amm.mime_type LIKE 'image/%' OR amm.mime_type LIKE 'video/%' OR amm.mime_type LIKE 'audio/%' " +
                    "OR (amm.mime_type IS NULL AND m.message_type IN (1, 2, 3, 13)))"
            val mediaExists =
                """
                (
                    EXISTS (SELECT 1 FROM message_media mm WHERE mm.message_row_id = m._id AND $messageMediaMatch)
                    OR EXISTS (SELECT 1 FROM addon_message_media amm WHERE amm.message_row_id = m._id AND $addonMediaMatch)
                    OR (
                        m.message_type IN (1, 2, 3, 13)
                        AND NOT EXISTS (SELECT 1 FROM message_media mm WHERE mm.message_row_id = m._id)
                        AND NOT EXISTS (SELECT 1 FROM addon_message_media amm WHERE amm.message_row_id = m._id)
                    )
                )
                """.trimIndent()

            return if (includeStickers) {
                "(m.message_type = 20 OR $mediaExists)"
            } else {
                "(m.message_type != 20 AND $mediaExists)"
            }
        }

        private fun buildMediaFilesBranch(
            tableName: String,
            mediaDurationExpr: String,
            whereClause: String,
        ): String =
            """
            SELECT
                mm.file_path AS file_path,
                CASE
                    WHEN mm.mime_type IS NOT NULL THEN mm.mime_type
                    WHEN m.message_type = 1 THEN 'image/jpeg'
                    WHEN m.message_type = 2 THEN 'audio/ogg'
                    WHEN m.message_type = 3 THEN 'video/mp4'
                    WHEN m.message_type = 13 THEN 'video/mp4'
                    ELSE 'application/octet-stream'
                END AS mime_type,
                m.timestamp AS timestamp,
                mm.message_row_id AS message_row_id,
                $mediaDurationExpr,
                mm.rowid AS media_row_id,
                m.chat_row_id AS chat_row_id,
                '$tableName' AS media_table,
                COALESCE(mm.file_size, 0) AS file_size
            FROM message m
            JOIN $tableName mm ON m._id = mm.message_row_id
            WHERE $whereClause
            """.trimIndent()

        private fun parseWordSearchResults(cursor: Cursor): List<it.luigiscialpi.chatstat.data.db.model.WordSearchResult> =
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        WordSearchResult(
                            jid = cursor.getString(0) ?: "",
                            displayName = cursor.getString(1),
                            count = cursor.getInt(2),
                        ),
                    )
                }
            }

        private fun parseCallStats(cursor: Cursor): List<it.luigiscialpi.chatstat.data.db.model.CallStat> =
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        it.luigiscialpi.chatstat.data.db.model.CallStat(
                            jid = cursor.getString(0) ?: "",
                            displayName = null,
                            totalCalls = cursor.getInt(1),
                            videoCalls = cursor.getInt(2),
                            missedCalls = cursor.getInt(3),
                            totalDurationSec = cursor.getLong(4),
                            audioDurationSec = cursor.getLong(5),
                            videoDurationSec = cursor.getLong(6),
                        ),
                    )
                }
            }

        private fun parseLinkStats(cursor: Cursor): List<it.luigiscialpi.chatstat.data.db.model.LinkStat> =
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        it.luigiscialpi.chatstat.data.db.model.LinkStat(
                            jid = cursor.getString(0) ?: "",
                            displayName = null,
                            totalLinks = cursor.getInt(1),
                            mediaCount = cursor.getInt(2),
                        ),
                    )
                }
            }

        // ═══════════════════════════════════════════════════════════════
        // Parsing helpers
        // ═══════════════════════════════════════════════════════════════

        private fun parseChatMessageCount(cursor: Cursor): List<ChatMessageCount> =
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        ChatMessageCount(
                            chatId = cursor.getLong(cursor.getColumnIndexOrThrow("chat_id")),
                            jid = cursor.getString(cursor.getColumnIndexOrThrow("jid")) ?: "",
                            name = cursor.getString(cursor.getColumnIndexOrThrow("name")),
                            total = cursor.getInt(cursor.getColumnIndexOrThrow("total")),
                            sent = cursor.getInt(cursor.getColumnIndexOrThrow("sent")),
                            received = cursor.getInt(cursor.getColumnIndexOrThrow("received")),
                            sentWords = cursor.getInt(cursor.getColumnIndexOrThrow("sent_words")),
                            receivedWords = cursor.getInt(cursor.getColumnIndexOrThrow("received_words")),
                        ),
                    )
                }
            }

        private fun parseMediaStats(cursor: Cursor): List<MediaTypeStat> =
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        MediaTypeStat(
                            mimeType = cursor.getString(0) ?: "unknown",
                            count = cursor.getInt(1),
                            totalSize = cursor.getLong(2),
                        ),
                    )
                }
            }

        private fun parseConversationStarters(cursor: Cursor): ConversationStarterStats {
            var iStarted = 0
            var theyStarted = 0
            while (cursor.moveToNext()) {
                val fromMe = cursor.getInt(0)
                val count = cursor.getInt(1)
                if (fromMe == 1) iStarted = count else theyStarted = count
            }
            return ConversationStarterStats(iStarted, theyStarted)
        }

        // =====================================================================
        // === Word/Emoji Index Building (metodi pubblici per delta increment) ===
        // =====================================================================

        /**
         * Ritorna coppie (text, timestamp) per costruire o aggiornare l'indice lessicale.
         * - [chatId] null = tutte le chat (globale)
         * - [sinceTimestamp] null = tutti i messaggi; altrimenti solo quelli più recenti
         */
        fun getTextsWithTimestamps(
            chatId: Long? = null,
            sinceTimestamp: Long? = null,
        ): List<Pair<String, Long>> {
            val conditions = mutableListOf("text_data IS NOT NULL", "message_type = 0")
            val args = mutableListOf<String>()
            if (chatId != null) {
                conditions.add("chat_row_id = ?")
                args.add(chatId.toString())
            }
            if (sinceTimestamp != null && sinceTimestamp > 0L) {
                conditions.add("timestamp > ?")
                args.add(sinceTimestamp.toString())
            }
            val query = "SELECT text_data, timestamp FROM message WHERE ${conditions.joinToString(" AND ")}"
            val cursor = database.getMsgDb().rawQuery(query, args.toTypedArray())
            return cursor.use {
                buildList {
                    while (it.moveToNext()) {
                        val text = it.getString(0)
                        val ts = it.getLong(1)
                        if (!text.isNullOrBlank()) add(text to ts)
                    }
                }
            }
        }

        /**
         * Calcola in modo efficiente l'indice lessicale scorrendo il cursore
         * senza allocare l'intera lista di testi in memoria.
         * [rowCountHint] deve corrispondere esattamente ai filtri attivi.
         * [workerLimit] limita i worker e non supera mai tre thread.
         */
        fun buildLexicalDeltaStream(
            chatId: Long? = null,
            sinceTimestamp: Long? = null,
            onProgress: ((Int) -> Unit)? = null,
            checkCancellation: (Int) -> Unit = {},
            rowCountHint: Int? = null,
            workerLimit: Int = MAX_LEXICAL_WORKERS,
        ): LexicalDelta {
            require(workerLimit > 0) { "workerLimit must be positive" }
            require(rowCountHint == null || rowCountHint >= 0) { "rowCountHint must not be negative" }
            val conditions = mutableListOf("text_data IS NOT NULL", "message_type = 0")
            val args = mutableListOf<String>()
            if (chatId != null) {
                conditions.add("chat_row_id = ?")
                args.add(chatId.toString())
            }
            if (sinceTimestamp != null && sinceTimestamp > 0L) {
                conditions.add("timestamp > ?")
                args.add(sinceTimestamp.toString())
            }
            val db = database.getMsgDb()
            var totalRows = rowCountHint ?: 0
            var minimumId = 0L
            var maximumId = -1L
            if (rowCountHint == null) {
                db.rawQuery(
                    "SELECT COUNT(*), MIN(_id), MAX(_id) FROM message WHERE ${conditions.joinToString(" AND ")}",
                    args.toTypedArray(),
                ).use { cursor ->
                    if (cursor.moveToFirst()) {
                        totalRows = cursor.getInt(0)
                        if (!cursor.isNull(1)) minimumId = cursor.getLong(1)
                        if (!cursor.isNull(2)) maximumId = cursor.getLong(2)
                    }
                }
            } else if (workerLimit > 1 && rowCountHint >= LEXICAL_PARALLEL_THRESHOLD) {
                db.rawQuery(
                    "SELECT MIN(_id), MAX(_id) FROM message WHERE ${conditions.joinToString(" AND ")}",
                    args.toTypedArray(),
                ).use { cursor ->
                    if (cursor.moveToFirst()) {
                        if (!cursor.isNull(0)) minimumId = cursor.getLong(0)
                        if (!cursor.isNull(1)) maximumId = cursor.getLong(1)
                    }
                }
            }
            val idSpan = if (maximumId >= minimumId) maximumId - minimumId + 1L else 0L
            val rowsForThreshold = totalRows.toLong()
            val estimatedRows = rowsForThreshold.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val updateInterval = minOf(MAX_PROGRESS_ROWS, maxOf(1, estimatedRows / 100))
            val workerCount =
                if (rowsForThreshold < LEXICAL_PARALLEL_THRESHOLD) {
                    1
                } else {
                    minOf(workerLimit, MAX_LEXICAL_WORKERS, estimatedRows)
                }
            val isParallel = workerCount > 1
            val rowCounter = AtomicInteger()
            val nextUpdate = AtomicInteger(updateInterval)
            val cancelled = AtomicBoolean()
            val progressLock = Any()
            var lastProgress = 0
            val scanTimeZone = TimeZone.getDefault()
            checkCancellation(0)
            onProgress?.invoke(0)

            fun scanPartition(idRange: Pair<Long, Long>?): LexicalAccumulator {
                val partitionConditions = conditions.toMutableList()
                val partitionArgs = args.toMutableList()
                if (idRange != null) {
                    partitionConditions.add("_id >= ? AND _id < ?")
                    partitionArgs.add(idRange.first.toString())
                    partitionArgs.add(idRange.second.toString())
                }
                val query = "SELECT text_data, timestamp FROM message WHERE ${partitionConditions.joinToString(" AND ")}"
                val accumulator = LexicalAccumulator(scanTimeZone)
                var localRowsRead = 0
                try {
                    db.rawQuery(query, partitionArgs.toTypedArray()).use { cursor ->
                        while (cursor.moveToNext()) {
                            if (isParallel && (Thread.currentThread().isInterrupted || cancelled.get())) {
                                throw CancellationException("Lexical scan cancelled")
                            }
                            localRowsRead++
                            val processedRows = if (isParallel) rowCounter.incrementAndGet() else localRowsRead
                            if (processedRows >= nextUpdate.get()) {
                                synchronized(progressLock) {
                                    val currentRows = if (isParallel) rowCounter.get() else localRowsRead
                                    while (currentRows >= nextUpdate.get()) {
                                        if (isParallel && (Thread.currentThread().isInterrupted || cancelled.get())) {
                                            throw CancellationException("Lexical scan cancelled")
                                        }
                                        try {
                                            checkCancellation(currentRows)
                                        } catch (error: Throwable) {
                                            cancelled.set(true)
                                            throw error
                                        }
                                        nextUpdate.addAndGet(updateInterval)
                                        val progress = (currentRows.toLong() * 100 / totalRows.coerceAtLeast(1)).toInt().coerceAtMost(99)
                                        if (progress > lastProgress) {
                                            lastProgress = progress
                                            onProgress?.invoke(progress)
                                        }
                                    }
                                }
                            }
                            val text = cursor.getString(0)
                            if (text.isNullOrBlank()) continue
                            accumulator.add(text, cursor.getLong(1))
                        }
                    }
                    if (!isParallel) rowCounter.set(localRowsRead)
                } catch (error: Throwable) {
                    cancelled.set(true)
                    throw error
                }
                return accumulator
            }

            val accumulators =
                if (workerCount == 1 || totalRows == 0) {
                    listOf(scanPartition(null))
                } else {
                    val baseWidth = idSpan / workerCount
                    val extraRows = idSpan % workerCount
                    var lowerBound = minimumId
                    val partitions =
                        List(workerCount) { index ->
                            val width = baseWidth + if (index < extraRows) 1 else 0
                            val upperBound = lowerBound + width
                            (lowerBound to upperBound).also { lowerBound = upperBound }
                        }
                    val executor = Executors.newFixedThreadPool(workerCount)
                    val futures = mutableListOf<Future<LexicalAccumulator>>()
                    try {
                        partitions.forEach { range ->
                            futures.add(executor.submit<LexicalAccumulator> { scanPartition(range) })
                        }
                        futures.map { future ->
                            try {
                                future.get()
                            } catch (error: ExecutionException) {
                                throw error.cause ?: error
                            }
                        }
                    } catch (error: Throwable) {
                        cancelled.set(true)
                        futures.forEach { it.cancel(true) }
                        throw error
                    } finally {
                        executor.shutdownNow()
                    }
                }

            val accumulator =
                if (accumulators.size == 1) {
                    accumulators[0]
                } else {
                    LexicalAccumulator(scanTimeZone).also { merged -> accumulators.forEach(merged::merge) }
                }
            checkCancellation(rowCounter.get())
            onProgress?.invoke(100)
            return LexicalDelta(
                accumulator.globalWordCounts(),
                accumulator.globalEmojiCounts(),
                accumulator.monthlyWordCounts(),
                accumulator.monthlyEmojiCounts(),
                accumulator.maxTimestamp,
            )
        }

        /** Numero di messaggi testuali globali. Usato per sanity check dell'indice. */
        fun getGlobalTextMessageCount(): Int {
            val cursor =
                database.getMsgDb().rawQuery(
                    "SELECT COUNT(*) FROM message WHERE message_type = 0 AND text_data IS NOT NULL",
                    null,
                )
            return cursor.use { if (it.moveToFirst()) it.getInt(0) else 0 }
        }

        /** Numero di messaggi testuali per chat. Usato per sanity check dell'indice per-chat. */
        fun getChatTextMessageCount(chatId: Long): Int {
            val cursor =
                database.getMsgDb().rawQuery(
                    "SELECT COUNT(*) FROM message WHERE chat_row_id = ? AND message_type = 0 AND text_data IS NOT NULL",
                    arrayOf(chatId.toString()),
                )
            return cursor.use { if (it.moveToFirst()) it.getInt(0) else 0 }
        }

        /**
         * Costruisce una mappa word→frequenza (nessun limite) da una lista di testi.
         * Usa la stessa logica di normalizzazione e filtro stop-words di [countWords].
         * Esposto pubblicamente per la costruzione/aggiornamento dell'indice lessicale.
         */
        fun buildWordFrequencyMap(texts: List<String>): Map<String, Int> {
            val freq = mutableMapOf<String, Int>()
            texts.forEach { text ->
                LexicalTokenizer.forEachWord(text) { word ->
                    freq[word] = (freq[word] ?: 0) + 1
                }
            }
            return freq
        }

        /**
         * Costruisce una mappa emoji→frequenza (nessun limite) da una lista di testi.
         * Esposto pubblicamente per la costruzione/aggiornamento dell'indice lessicale.
         */
        fun buildEmojiFrequencyMap(texts: List<String>): Map<String, Int> {
            val freq = mutableMapOf<String, Int>()
            try {
                texts.forEach { text ->
                    EmojiExtractor.extractEmojis(text).forEach { emoji ->
                        val base = EmojiExtractor.stripSkinTone(emoji)
                        freq[base] = (freq[base] ?: 0) + 1
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("ChatStat", "buildEmojiFrequencyMap error: ${e.message}")
            }
            return freq
        }

        // =====================================================================

        /**
         * Conta le parole escludendo stop words italiane e inglesi.
         * Filtra parole con meno di 3 caratteri.
         */
        private fun countWords(
            texts: List<String>,
            limit: Int,
        ): List<WordFrequency> {
            return LexicalRanking.orderedEntries(buildWordFrequencyMap(texts))
                .take(limit)
                .map { WordFrequency(it.key, it.value) }
        }

        /**
         * Trova il chat_id dato un JID della chat, solo se il JID identifica una sola chat.
         * Con piu' chat sullo stesso JID (account distinti importati) ritorna null: scegliere
         * una chat a caso mostrerebbe dati di un'altra conversazione.
         */
        fun getChatIdByJid(jid: String): Long? {
            val cursor =
                database.getMsgDb().rawQuery(
                    "SELECT c._id FROM chat c INNER JOIN jid j ON c.jid_row_id = j._id WHERE j.raw_string = ? LIMIT 2",
                    arrayOf(jid),
                )
            return cursor.use { rows ->
                if (rows.count == 1 && rows.moveToFirst()) rows.getLong(0) else null
            }
        }

        /**
         * Recupera i testi di tutti i messaggi che contengono potenzialmente link.
         * Serve per l'estrazione granulare dei domini in Kotlin.
         * Ritorna coppie (text, timestamp) per calcolare ultima condivisione di ogni URL.
         */
        fun getLinkTexts(
            chatId: Long? = null,
            jid: String? = null,
            startTime: Long? = null,
            endTime: Long? = null,
        ): List<Pair<String, Long>> {
            val queryBuilder =
                StringBuilder(
                    """
                    SELECT text_data, m.timestamp
                    FROM message m
                    """.trimIndent(),
                )

            val conditions = mutableListOf<String>("text_data IS NOT NULL", "(text_data LIKE '%http://%' OR text_data LIKE '%https://%')")
            val args = mutableListOf<String>()

            if (chatId != null && jid != null) {
                // Filtro per sender dentro una chat specifica
                queryBuilder.append(" LEFT JOIN jid sender_jid ON m.sender_jid_row_id = sender_jid._id AND m.sender_jid_row_id > 0")
                queryBuilder.append(" LEFT JOIN jid_map jm ON jm.lid_row_id = sender_jid._id")
                queryBuilder.append(" LEFT JOIN jid real_jid ON real_jid._id = jm.jid_row_id")
                queryBuilder.append(" LEFT JOIN chat c ON m.chat_row_id = c._id")
                queryBuilder.append(" LEFT JOIN jid chat_jid ON c.jid_row_id = chat_jid._id")
                conditions.add("m.chat_row_id = ?")
                args.add(chatId.toString())
                if (jid == "me@s.whatsapp.net") {
                    conditions.add("m.from_me = 1")
                } else {
                    conditions.add("m.from_me = 0")
                    conditions.add("(sender_jid.raw_string = ? OR real_jid.raw_string = ? OR chat_jid.raw_string = ?)")
                    args.add(jid)
                    args.add(jid)
                    args.add(jid)
                }
            } else if (chatId != null) {
                conditions.add("m.chat_row_id = ?")
                args.add(chatId.toString())
            } else if (jid != null) {
                // Solo JID della chat: valido se identifica una sola chat, altrimenti nessun dato.
                val uniqueChatId = getChatIdByJid(jid) ?: return emptyList()
                conditions.add("m.chat_row_id = ?")
                args.add(uniqueChatId.toString())
            }

            if (startTime != null) {
                conditions.add("m.timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                conditions.add("m.timestamp <= ?")
                args.add(endTime.toString())
            }

            queryBuilder.append(" WHERE ${conditions.joinToString(" AND ")}")

            val cursor = database.getMsgDb().rawQuery(queryBuilder.toString(), args.toTypedArray())
            return cursor.use {
                buildList {
                    while (it.moveToNext()) {
                        val text = it.getString(0)
                        val timestamp = it.getLong(1)
                        if (text != null) add(Pair(text, timestamp))
                    }
                }
            }
        }

        /**
         * Ritorna gli sticker più usati in una chat.
         * Filtro: message_type = 20 (sticker).
         * Supporta filtro per mittente e range temporale.
         * Con [isPathAvailable] scarta i path non disponibili e gli sticker senza alcun path valido.
         */
        fun getTopStickers(
            chatId: Long,
            jid: String? = null,
            startTime: Long? = null,
            endTime: Long? = null,
            limit: Int = 10,
            globalQuery: Boolean = false,
            isPathAvailable: ((String) -> Boolean)? = null,
        ): List<StickerStat> {
            val conditions = mutableListOf("m.message_type = 20")
            val args = mutableListOf<String>()

            if (!globalQuery) {
                conditions.add(0, "m.chat_row_id = ?")
                args.add(0, chatId.toString())
            }

            if (jid != null) {
                if (jid == "me@s.whatsapp.net") {
                    conditions.add("m.from_me = 1")
                } else {
                    conditions.add(
                        """
                        (
                            (m.sender_jid_row_id = (SELECT _id FROM jid WHERE raw_string = ?))
                            OR 
                            (m.from_me = 0 AND 0 = (SELECT sender_jid_row_id FROM message m2 WHERE m2._id = m._id))
                        )
                        """.trimIndent(),
                    )
                    args.add(jid)
                }
            }

            if (startTime != null) {
                conditions.add("m.timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                conditions.add("m.timestamp <= ?")
                args.add(endTime.toString())
            }

            // Con isPathAvailable il LIMIT si applica dopo il filtro, quindi niente LIMIT SQL.
            val limitClause = if (isPathAvailable == null) "LIMIT ?" else ""
            val query =
                """
                SELECT
                    GROUP_CONCAT(file_path, char(31)) AS file_paths,
                    SUM(cnt) AS cnt
                FROM (
                    SELECT
                        mm.file_hash AS file_hash,
                        NULLIF(mm.file_path, '') AS file_path,
                        COUNT(*) AS cnt
                    FROM message m
                    JOIN message_media mm ON m._id = mm.message_row_id
                    WHERE ${conditions.joinToString(" AND ")}
                      AND mm.file_hash IS NOT NULL AND mm.file_hash != ''
                    GROUP BY mm.file_hash, mm.file_path
                )
                GROUP BY file_hash
                ORDER BY cnt DESC
                $limitClause
                """.trimIndent()

            if (isPathAvailable == null) args.add(limit.toString())

            val cursor = database.getMsgDb().rawQuery(query, args.toTypedArray())
            return cursor.use { cursor ->
                buildList {
                    while (size < limit && cursor.moveToNext()) {
                        val candidates =
                            cursor.getString(0)
                                ?.split(STICKER_PATH_SEPARATOR)
                                ?.filter { it.isNotEmpty() }
                                ?.sorted()
                                .orEmpty()
                        val filePath =
                            if (isPathAvailable == null) {
                                candidates.firstOrNull() ?: ""
                            } else {
                                candidates.firstOrNull(isPathAvailable) ?: continue
                            }
                        add(
                            StickerStat(
                                filePath = filePath,
                                fileName = filePath.substringAfterLast("/"),
                                count = cursor.getInt(1),
                            ),
                        )
                    }
                }
            }
        }

        fun getMediaFiles(
            chatId: Long? = null,
            jid: String? = null,
            startTime: Long? = null,
            endTime: Long? = null,
            includeStickers: Boolean = false,
            includeAllMediaTypes: Boolean = false,
        ): List<MediaStat> {
            val hasMediaDurationColumn =
                hasMessageMediaDurationColumn ?: run {
                    val hasColumn = hasColumn(tableName = "message_media", columnName = "media_duration")
                    hasMessageMediaDurationColumn = hasColumn
                    hasColumn
                }
            val messageMediaDurationExpr =
                if (hasMediaDurationColumn) {
                    "media_duration"
                } else {
                    "NULL AS media_duration"
                }

            val conditions = mutableListOf<String>()
            val args = mutableListOf<String>()

            if (chatId != null && jid != null) {
                conditions.add("m.chat_row_id = ?")
                args.add(chatId.toString())
                if (jid == "me@s.whatsapp.net") {
                    conditions.add("m.from_me = 1")
                } else {
                    conditions.add(
                        """
                        (
                            m.sender_jid_row_id IN (
                                SELECT _id FROM jid WHERE raw_string = ?
                                UNION
                                SELECT lid_row_id FROM jid_map WHERE jid_row_id = (SELECT _id FROM jid WHERE raw_string = ?)
                            )
                            OR
                            (m.from_me = 0 AND m.sender_jid_row_id = 0)
                        )
                        """.trimIndent(),
                    )
                    args.add(jid)
                    args.add(jid)
                }
            } else if (chatId != null) {
                conditions.add("m.chat_row_id = ?")
                args.add(chatId.toString())
            } else if (jid != null) {
                // Solo JID della chat: valido se identifica una sola chat, altrimenti nessun dato.
                val uniqueChatId = getChatIdByJid(jid) ?: return emptyList()
                conditions.add("m.chat_row_id = ?")
                args.add(uniqueChatId.toString())
            }

            if (startTime != null) {
                conditions.add("m.timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                conditions.add("m.timestamp <= ?")
                args.add(endTime.toString())
            }

            // Escludi messaggi di sistema (7)
            conditions.add("m.message_type != 7")

            if (!includeAllMediaTypes) {
                // In Root mode gli sticker non devono entrare nella galleria media.
                if (!includeStickers) {
                    conditions.add("m.message_type != 20")
                }

                // Condizione MIME: includi foto/video/audio, oppure sticker se richiesto
                val stickerOr = if (includeStickers) " OR m.message_type = 20" else ""
                conditions.add(
                    "(mm.mime_type LIKE 'image/%' OR mm.mime_type LIKE 'video/%' OR mm.mime_type LIKE 'audio/%' " +
                        "OR (mm.mime_type IS NULL AND m.message_type IN (1, 2, 3, 13))" +
                        "$stickerOr)",
                )
            }
            val whereClause = conditions.joinToString(" AND ")
            val query =
                """
                ${buildMediaFilesBranch("message_media", messageMediaDurationExpr, whereClause)}
                UNION ALL
                ${buildMediaFilesBranch("addon_message_media", "NULL AS media_duration", whereClause)}
                ORDER BY timestamp DESC
                """.trimIndent()

            val cursor = database.getMsgDb().rawQuery(query, (args + args).toTypedArray())
            return cursor.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(
                            MediaStat(
                                filePath = cursor.getString(0) ?: "",
                                mimeType = cursor.getString(1) ?: "",
                                timestamp = cursor.getLong(2),
                                messageRowId = cursor.getLong(3),
                                mediaDuration = if (cursor.isNull(4)) 0L else cursor.getLong(4),
                                mediaRowId = cursor.getLong(5),
                                chatRowId = cursor.getLong(6),
                                mediaTable =
                                    when (cursor.getString(7)) {
                                        "message_media" -> MediaTable.MESSAGE_MEDIA
                                        "addon_message_media" -> MediaTable.ADDON_MESSAGE_MEDIA
                                        else -> throw IllegalStateException("Unknown media table")
                                    },
                                fileSizeBytes = cursor.getLong(8),
                                originalFilePath = cursor.getString(0) ?: "",
                            ),
                        )
                    }
                }
            }
        }

        /**
         * Scorre tutti i messaggi utili ordinati per chat e tempo.
         * Niente window function: Android 8-10 potrebbe non supportarle.
         * Chiamare solo da Dispatchers.IO.
         */
        fun forEachReplyStatsRow(onRow: (chatId: Long, fromMe: Boolean, timestamp: Long) -> Unit) {
            val query =
                """
                SELECT chat_row_id, from_me, timestamp
                FROM message
                WHERE message_type NOT IN (7, 15, 90)
                  AND timestamp > 0
                ORDER BY chat_row_id, timestamp, _id
                """.trimIndent()
            database.getMsgDb().rawQuery(query, null).use { cursor ->
                while (cursor.moveToNext()) {
                    onRow(cursor.getLong(0), cursor.getInt(1) == 1, cursor.getLong(2))
                }
            }
        }

        /**
         * Righe di una chat ordinate per (timestamp, _id), senza window function ne' JOIN
         * (Android 8-10 usa SQLite < 3.25). Chiamare solo da Dispatchers.IO.
         */
        fun forEachChatSenderRow(
            chatId: Long,
            startTime: Long? = null,
            endTime: Long? = null,
            onRow: (fromMe: Int?, senderJidRowId: Long?, timestamp: Long?) -> Unit,
        ) {
            val conditions = mutableListOf("chat_row_id = ?", "message_type NOT IN (7, 15, 90)")
            val args = mutableListOf(chatId.toString())
            if (startTime != null) {
                conditions.add("timestamp >= ?")
                args.add(startTime.toString())
            }
            if (endTime != null) {
                conditions.add("timestamp <= ?")
                args.add(endTime.toString())
            }
            val query =
                "SELECT from_me, sender_jid_row_id, timestamp FROM message " +
                    "WHERE ${conditions.joinToString(" AND ")} ORDER BY timestamp, _id"
            database.getMsgDb().rawQuery(query, args.toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) {
                    onRow(
                        if (cursor.isNull(0)) null else cursor.getInt(0),
                        if (cursor.isNull(1)) null else cursor.getLong(1),
                        if (cursor.isNull(2)) null else cursor.getLong(2),
                    )
                }
            }
        }

        /**
         * Messaggi per mittente, inizi di conversazione (dopo oltre 3 ore di silenzio)
         * e tempo medio di risposta (entro 24 ore) con un solo passaggio sulla chat.
         */
        fun getChatSenderStats(
            chatId: Long,
            startTime: Long? = null,
            endTime: Long? = null,
        ): ChatSenderStats {
            val accumulator = ChatSenderPassAccumulator()
            forEachChatSenderRow(chatId, startTime, endTime, accumulator::add)
            val pass = accumulator.result()

            val db = database.getMsgDb()
            val chatJid =
                db.rawQuery(
                    "SELECT j.raw_string FROM chat c LEFT JOIN jid j ON j._id = c.jid_row_id WHERE c._id = ?",
                    arrayOf(chatId.toString()),
                ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }

            val rawJids = HashMap<Long, String?>()
            val realJids = HashMap<Long, String>()
            // Gli inizi di conversazione usano un sottoinsieme delle chiavi dei messaggi.
            val senderIds = pass.messageCounts.keys.filter { it > ChatSenderPassAccumulator.CHAT_KEY }
            for (chunk in senderIds.chunked(JID_LOOKUP_CHUNK)) {
                val placeholders = chunk.joinToString(",") { "?" }
                val args = chunk.map { it.toString() }.toTypedArray()
                db.rawQuery("SELECT _id, raw_string FROM jid WHERE _id IN ($placeholders)", args).use { cursor ->
                    while (cursor.moveToNext()) {
                        rawJids[cursor.getLong(0)] = cursor.getString(1)
                    }
                }
                // In Lite l'unione di archivi puo' dare piu' righe per lo stesso lid: vale la prima.
                db.rawQuery(
                    "SELECT jm.lid_row_id, j.raw_string FROM jid_map jm JOIN jid j ON j._id = jm.jid_row_id " +
                        "WHERE jm.lid_row_id IN ($placeholders) AND j.raw_string IS NOT NULL " +
                        "ORDER BY jm.lid_row_id, jm.jid_row_id",
                    args,
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val lidRowId = cursor.getLong(0)
                        if (lidRowId !in realJids) realJids[lidRowId] = cursor.getString(1)
                    }
                }
            }

            return ChatSenderStats(
                senders = resolveChatSenders(pass.messageCounts, chatJid, rawJids, realJids),
                starters =
                    resolveChatSenders(pass.starterCounts, chatJid, rawJids, realJids)
                        .map { it.copy(displayName = it.jid) },
                averageResponseTimeMs = pass.averageResponseTimeMs,
            )
        }

        private fun hasColumn(
            tableName: String,
            columnName: String,
        ): Boolean {
            val db = database.getMsgDb()
            val cursor = db.rawQuery("PRAGMA table_info($tableName)", null)
            return cursor.use {
                val nameIndex = it.getColumnIndex("name")
                while (it.moveToNext()) {
                    if (nameIndex >= 0) {
                        val value = it.getString(nameIndex)
                        if (value.equals(columnName, ignoreCase = true)) {
                            return true
                        }
                    }
                }
                false
            }
        }

        /**
         * Restituisce la thumbnail JPEG (BLOB) salvata da WhatsApp nella tabella
         * message_thumbnail per il messaggio dato. Usata per mostrare l'anteprima
         * dei video in galleria senza copiare l'intero file video.
         * Ritorna null se assente, vuota o se la tabella non esiste (es. Lite mode).
         */
        fun getMessageThumbnail(messageRowId: Long): ByteArray? {
            if (messageRowId <= 0L) return null
            return try {
                database
                    .getMsgDb()
                    .rawQuery(
                        "SELECT thumbnail FROM message_thumbnail WHERE message_row_id = ? AND LENGTH(thumbnail) > 0 LIMIT 1",
                        arrayOf(messageRowId.toString()),
                    ).use { cursor ->
                        if (cursor.moveToFirst()) cursor.getBlob(0) else null
                    }
            } catch (e: Exception) {
                null
            }
        }
    }
