package it.luigiscialpi.chatstat.data.db

import android.database.sqlite.SQLiteDatabase
import android.util.Log
import it.luigiscialpi.chatstat.util.PerfLog

internal object RootIndexes {
    private data class IndexDef(
        val name: String,
        val sql: String,
    )

    private val INDEXES =
        listOf(
            // Indice composito principale: chat_row_id + message_type + timestamp
            // Copre: getMessageCountForChat, getActivityAggregates per chat,
            //        getTopWords, getConversationStarters, ecc.
            IndexDef(
                "idx_message_chat_type_ts",
                "CREATE INDEX IF NOT EXISTS idx_message_chat_type_ts ON message (chat_row_id, message_type, timestamp)",
            ),
            // Indice per from_me nelle query per mittente (pie chart, starters)
            IndexDef(
                "idx_message_chat_type_from",
                "CREATE INDEX IF NOT EXISTS idx_message_chat_type_from ON message (chat_row_id, message_type, from_me)",
            ),
            // Indice per sender_jid_row_id (JOINs nelle query per-sender)
            IndexDef(
                "idx_message_sender_jid",
                "CREATE INDEX IF NOT EXISTS idx_message_sender_jid ON message (sender_jid_row_id)",
            ),
            // Indice per message_media (LEFT JOIN nelle query media/link)
            IndexDef(
                "idx_message_media_row",
                "CREATE INDEX IF NOT EXISTS idx_message_media_row ON message_media (message_row_id)",
            ),
            // Indice per addon_message_media (JOIN nelle query media/link)
            IndexDef(
                "idx_addon_media_row",
                "CREATE INDEX IF NOT EXISTS idx_addon_media_row ON addon_message_media (message_row_id)",
            ),
            // Indice per chat.jid_row_id (JOIN chat -> jid)
            IndexDef(
                "idx_chat_jid",
                "CREATE INDEX IF NOT EXISTS idx_chat_jid ON chat (jid_row_id)",
            ),
            // Indice per call_log (query chiamate)
            IndexDef(
                "idx_call_log_jid",
                "CREATE INDEX IF NOT EXISTS idx_call_log_jid ON call_log (jid_row_id)",
            ),
            // Indice per ricerca testo con LIKE (searchWordFrequency)
            IndexDef(
                "idx_message_chat_text",
                "CREATE INDEX IF NOT EXISTS idx_message_chat_text ON message (chat_row_id, message_type) WHERE text_data IS NOT NULL",
            ),
            // Indice per query globali (senza chat_row_id): filtri su message_type + timestamp
            IndexDef(
                "idx_message_type_ts",
                "CREATE INDEX IF NOT EXISTS idx_message_type_ts ON message (message_type, timestamp)",
            ),
            // Indici coprenti per l'aggregatore activity della Fase 2.
            IndexDef(
                "idx_message_cover_global",
                """
                CREATE INDEX IF NOT EXISTS idx_message_cover_global
                ON message (timestamp, message_type, chat_row_id, from_me, sender_jid_row_id)
                """.trimIndent(),
            ),
            IndexDef(
                "idx_message_cover_chat",
                """
                CREATE INDEX IF NOT EXISTS idx_message_cover_chat
                ON message (chat_row_id, timestamp, message_type, from_me, sender_jid_row_id)
                """.trimIndent(),
            ),
        )

    fun createAll(db: SQLiteDatabase): List<String> {
        val failed = mutableListOf<String>()
        val perfStart = PerfLog.now()
        for (index in INDEXES) {
            val perfIndex = PerfLog.now()
            try {
                db.execSQL(index.sql)
            } catch (e: Exception) {
                Log.w("ChatStat", "Failed to create index ${index.name}: ${e.message}")
                failed.add(index.name)
            }
            PerfLog.log("db.index name=${index.name} ms=${PerfLog.since(perfIndex)}")
        }
        PerfLog.log("db.indexes_total ms=${PerfLog.since(perfStart)} failed=${failed.size}")
        return failed
    }
}
