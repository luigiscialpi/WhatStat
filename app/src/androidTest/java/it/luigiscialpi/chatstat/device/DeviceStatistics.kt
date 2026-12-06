package it.luigiscialpi.chatstat.device

import android.database.sqlite.SQLiteDatabase
import it.luigiscialpi.chatstat.data.db.DatabaseProvider
import it.luigiscialpi.chatstat.data.db.dao.ChatDao
import it.luigiscialpi.chatstat.data.db.dao.MessageDao
import java.io.File
import java.security.MessageDigest

/** Numbers computed with the app queries. Texts and names are only compared through a digest. */
internal data class DeviceStatistics(
    val metrics: Map<String, String>,
    val perChat: Map<Long, String>,
)

internal fun collectStatistics(
    msgstore: File,
    contacts: File,
): DeviceStatistics =
    openReadOnly(msgstore).use { msgDb ->
        val waDb = if (contacts.isFile && contacts.length() > 0L) openReadOnly(contacts) else null
        try {
            collectStatistics(msgDb, waDb)
        } finally {
            waDb?.close()
        }
    }

private fun collectStatistics(
    msgDb: SQLiteDatabase,
    waDb: SQLiteDatabase?,
): DeviceStatistics {
    val provider =
        object : DatabaseProvider {
            override fun getMsgDb(): SQLiteDatabase = msgDb

            override fun getWaDb(): SQLiteDatabase? = waDb

            override fun isOpen(): Boolean = msgDb.isOpen
        }
    val messages = MessageDao(provider)
    val chats = ChatDao(provider)
    val metrics = LinkedHashMap<String, String>()
    val perChat = LinkedHashMap<Long, String>()

    fun metric(
        name: String,
        value: () -> Any?,
    ) {
        metrics[name] =
            try {
                value().toString()
            } catch (e: Exception) {
                "ERRORE ${e.javaClass.simpleName}: ${e.message}"
            }
    }

    metric("dashboard.messaggi") { messages.getTotalMessageCount() }
    metric("dashboard.chat") { chats.getChatCount() }
    metric("dashboard.primo_messaggio") { messages.getFirstMessageTimestamp() }
    metric("messaggi.inviati") { msgDb.count("$VISIBLE_MESSAGES AND from_me = 1") }
    metric("messaggi.ricevuti") { msgDb.count("$VISIBLE_MESSAGES AND from_me = 0") }
    // Raw metrics ignore messages whose chat is missing: the converter does not copy them.
    metric("messaggi.ultimo") { msgDb.count("SELECT MAX(m.timestamp) $WITH_CHAT") }
    metric("messaggi.per_tipo") {
        msgDb.joined("SELECT COALESCE(m.message_type, 0) AS type, COUNT(*) $WITH_CHAT GROUP BY type ORDER BY type")
    }
    metric("attivita.per_ora") {
        digest(
            msgDb.joined(
                "SELECT strftime('%H', m.timestamp / 1000, 'unixepoch', 'localtime') AS hour, COUNT(*) " +
                    "$WITH_CHAT GROUP BY hour ORDER BY hour",
            ),
        )
    }

    metric("chat.con_messaggi") {
        messages.getMessageCountByChat().forEach {
            perChat[it.chatId] = "${it.total}:${it.sent}:${it.received}:${it.sentWords}:${it.receivedWords}"
        }
        perChat.size
    }

    val ranking = lazy { messages.getGlobalWordsAndEmojis(wordsLimit = 20, emojisLimit = 20) }
    metric("parole.top20") { digest(ranking.value.first.joinToString()) }
    metric("emoji.top20") { digest(ranking.value.second.joinToString()) }

    val calls = lazy { messages.getCallStats(limit = Int.MAX_VALUE) }
    metric("chiamate.totali") { calls.value.sumOf { it.totalCalls } }
    metric("chiamate.video") { calls.value.sumOf { it.videoCalls } }
    metric("chiamate.perse") { calls.value.sumOf { it.missedCalls } }
    metric("chiamate.durata_secondi") { calls.value.sumOf { it.totalDurationSec } }

    listOf("message_media", "addon_message_media", "message_system").forEach { table ->
        metric("righe.$table") {
            if (!msgDb.hasTable(table)) {
                0L
            } else {
                msgDb.count(
                    "SELECT COUNT(DISTINCT t.message_row_id) FROM $table AS t " +
                        "JOIN message AS m ON m._id = t.message_row_id " +
                        "JOIN chat AS c ON c._id = m.chat_row_id",
                )
            }
        }
    }
    metric("contatti.jid") {
        waDb?.count("SELECT COUNT(DISTINCT jid) FROM wa_contacts WHERE jid IS NOT NULL") ?: 0L
    }

    // Informative only: sticker handling and merged JIDs change these on purpose.
    metric("info.media_dashboard_senza_sticker") { messages.getMediaCount(includeStickers = false) }
    metric("info.media_dashboard_con_sticker") { messages.getMediaCount(includeStickers = true) }
    metric("info.jid_map") { if (msgDb.hasTable("jid_map")) msgDb.count("SELECT COUNT(*) FROM jid_map") else 0L }

    return DeviceStatistics(metrics, perChat)
}

internal fun openReadOnly(file: File): SQLiteDatabase =
    SQLiteDatabase.openDatabase(
        file.absolutePath,
        null,
        SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
    )

internal fun SQLiteDatabase.count(query: String): Long =
    rawQuery(query, null).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }

internal fun SQLiteDatabase.joined(query: String): String =
    rawQuery(query, null).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add((0 until cursor.columnCount).joinToString("=") { cursor.getString(it).orEmpty() })
            }
        }.joinToString(",")
    }

internal fun SQLiteDatabase.hasTable(name: String): Boolean =
    rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?", arrayOf(name)).use { it.moveToFirst() }

private fun digest(value: String): String =
    MessageDigest
        .getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .take(8)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

private const val VISIBLE_MESSAGES = "SELECT COUNT(*) FROM message WHERE message_type NOT IN (7, 15, 90)"
private const val WITH_CHAT = "FROM message AS m JOIN chat AS c ON c._id = m.chat_row_id"
