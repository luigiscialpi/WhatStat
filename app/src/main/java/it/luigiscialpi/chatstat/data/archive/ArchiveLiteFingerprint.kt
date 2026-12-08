package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * Impronta approssimata del Lite (conteggi, id massimi, somme). Non e' un lock: serve a
 * rilevare scritture concorrenti tra la copia di staging e la sostituzione dei file.
 */
internal data class ArchiveLiteFingerprint(
    val values: List<Long>,
) {
    companion object {
        private val MSGSTORE_QUERIES =
            listOf(
                ArchiveFingerprintProbe(
                    "chat",
                    "SELECT COUNT(*), COALESCE(MAX(_id), 0), COALESCE(SUM(_id), 0), " +
                        "COALESCE(SUM(hidden), 0), COALESCE(SUM(LENGTH(subject)), 0) FROM chat",
                    5,
                ),
                ArchiveFingerprintProbe(
                    "message",
                    "SELECT COUNT(*), COALESCE(MAX(_id), 0), COALESCE(SUM(_id), 0), COALESCE(MAX(timestamp), 0) FROM message",
                    4,
                ),
                ArchiveFingerprintProbe("message_media", "SELECT COUNT(*), COALESCE(SUM(LENGTH(file_path)), 0) FROM message_media", 2),
                ArchiveFingerprintProbe("call_log", "SELECT COUNT(*), COALESCE(MAX(_id), 0), COALESCE(SUM(_id), 0) FROM call_log", 3),
                ArchiveFingerprintProbe("jid", "SELECT COUNT(*), COALESCE(MAX(_id), 0) FROM jid", 2),
                ArchiveFingerprintProbe(
                    "lite_chat_metadata",
                    "SELECT COUNT(*), COALESCE(MAX(import_timestamp), 0), COALESCE(SUM(import_timestamp), 0) FROM lite_chat_metadata",
                    3,
                ),
            )

        private val WA_QUERIES =
            listOf(
                ArchiveFingerprintProbe(
                    "wa_contacts",
                    "SELECT COUNT(*), COALESCE(MAX(_id), 0), COALESCE(SUM(LENGTH(display_name)), 0) FROM wa_contacts",
                    3,
                ),
            )

        /** File assenti o vuoti contano come un Lite vuoto; tabelle assenti come zeri. */
        fun read(
            msgstoreDb: File,
            waDb: File,
        ): ArchiveLiteFingerprint =
            ArchiveLiteFingerprint(readFile(msgstoreDb, MSGSTORE_QUERIES) + readFile(waDb, WA_QUERIES))

        private fun readFile(
            file: File,
            probes: List<ArchiveFingerprintProbe>,
        ): List<Long> {
            if (!file.isFile || file.length() == 0L) {
                return probes.flatMap { List(it.columns) { 0L } }
            }
            return SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            ).use { database ->
                probes.flatMap { probe ->
                    if (!tableExists(database, probe.table)) {
                        List(probe.columns) { 0L }
                    } else {
                        database.rawQuery(probe.query, null).use { cursor ->
                            check(cursor.moveToFirst())
                            List(probe.columns) { index -> cursor.getLong(index) }
                        }
                    }
                }
            }
        }

        private fun tableExists(
            database: SQLiteDatabase,
            table: String,
        ): Boolean =
            database.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
                arrayOf(table),
            ).use { it.moveToFirst() }
    }
}

private class ArchiveFingerprintProbe(
    val table: String,
    val query: String,
    val columns: Int,
)
