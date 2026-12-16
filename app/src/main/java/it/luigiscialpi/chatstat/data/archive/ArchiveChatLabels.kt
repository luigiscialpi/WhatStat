package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import java.io.File

internal class ArchiveChatLabel(
    val subject: String?,
    val jid: String?,
)

internal class ArchiveMessageStats(
    val count: Long,
    val firstTimestampMs: Long?,
    val lastTimestampMs: Long?,
)

internal fun readChatLabels(
    database: SQLiteDatabase,
    schema: String,
): Map<Long, ArchiveChatLabel> =
    database.rawQuery(
        "SELECT chat._id, chat.subject, jid.raw_string FROM $schema.chat AS chat " +
            "LEFT JOIN $schema.jid AS jid ON jid._id = chat.jid_row_id",
        null,
    ).use { cursor ->
        buildMap {
            while (cursor.moveToNext()) {
                put(cursor.getLong(0), ArchiveChatLabel(cursor.getString(1), cursor.getString(2)))
            }
        }
    }

internal fun readMessageStats(
    database: SQLiteDatabase,
    schema: String,
): Map<Long, ArchiveMessageStats> =
    database.rawQuery(
        "SELECT chat_row_id, COUNT(*), MIN(CASE WHEN timestamp > 0 THEN timestamp END), " +
            "MAX(CASE WHEN timestamp > 0 THEN timestamp END) FROM $schema.message GROUP BY chat_row_id",
        null,
    ).use { cursor ->
        buildMap {
            while (cursor.moveToNext()) {
                put(
                    cursor.getLong(0),
                    ArchiveMessageStats(
                        count = cursor.getLong(1),
                        firstTimestampMs = if (cursor.isNull(2)) null else cursor.getLong(2),
                        lastTimestampMs = if (cursor.isNull(3)) null else cursor.getLong(3),
                    ),
                )
            }
        }
    }

internal fun readContactNames(waDb: File): Map<String, String> =
    SQLiteDatabase.openDatabase(
        waDb.absolutePath,
        null,
        SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
    ).use { database ->
        val hasTable =
            database.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'wa_contacts'",
                null,
            ).use { it.moveToFirst() }
        if (!hasTable) {
            emptyMap()
        } else {
            database.rawQuery(
                "SELECT jid, display_name FROM wa_contacts " +
                    "WHERE jid IS NOT NULL AND display_name IS NOT NULL AND display_name != ''",
                null,
            ).use { cursor ->
                buildMap {
                    while (cursor.moveToNext()) {
                        put(cursor.getString(0), cursor.getString(1))
                    }
                }
            }
        }
    }

internal fun resolveArchiveChatTitle(
    label: ArchiveChatLabel?,
    contactNames: Map<String, String>,
): String? {
    if (label == null) return null
    label.subject?.takeIf { it.isNotBlank() }?.let { return it }
    val jid = label.jid ?: return null
    contactNames[jid]?.takeIf { it.isNotBlank() }?.let { return it }
    return jid.takeIf { !it.endsWith("@g.us") }?.substringBefore('@')?.takeIf { it.isNotBlank() }
}
