package it.luigiscialpi.chatstat.device

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Read-only description of the Root message rows whose chat does not exist.
 * Prints numbers and schema names only, never message text, names or chat ids.
 * Skipped unless `-e chatstatDevice true` is passed.
 */
@RunWith(AndroidJUnit4::class)
class DeviceRootDiagnosticTest {
    private val arguments = InstrumentationRegistry.getArguments()
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun describesMessagesWithoutChat() {
        assumeTrue("Pass -e chatstatDevice true", arguments.getString("chatstatDevice") == "true")
        val source = File(context.filesDir, "msgstore.db")
        assertTrue("Root msgstore.db missing: open the debug app in Root mode first", source.isFile)
        val report = DeviceReport("orphans.txt")

        openReadOnly(source).use { database ->
            fun metric(
                name: String,
                value: () -> Any?,
            ) {
                val text =
                    try {
                        value().toString()
                    } catch (e: Exception) {
                        "ERRORE ${e.javaClass.simpleName}: ${e.message}"
                    }
                report.line("$name: $text")
            }

            metric("righe in message") { database.count("SELECT COUNT(*) FROM message") }
            metric("righe in chat") { database.count("SELECT COUNT(*) FROM chat") }
            metric("messaggi senza chat") { database.count("${ORPHANS}SELECT COUNT(*) FROM orphan") }
            metric("di cui chat_row_id NULL") {
                database.count("${ORPHANS}SELECT COUNT(*) FROM orphan WHERE chat_row_id IS NULL")
            }
            metric("di cui chat_row_id 0") {
                database.count("${ORPHANS}SELECT COUNT(*) FROM orphan WHERE chat_row_id = 0")
            }
            metric("di cui chat_row_id positivo") {
                database.count("${ORPHANS}SELECT COUNT(*) FROM orphan WHERE chat_row_id > 0")
            }
            metric("chat_row_id distinti (positivi)") {
                database.count("${ORPHANS}SELECT COUNT(DISTINCT chat_row_id) FROM orphan WHERE chat_row_id > 0")
            }
            metric("con chat_row_id maggiore dell'ultima chat") {
                database.count("${ORPHANS}SELECT COUNT(*) FROM orphan WHERE chat_row_id > (SELECT MAX(_id) FROM chat)")
            }
            metric("contati nel totale Dashboard Root (tipo non 7, 15, 90)") {
                database.count("${ORPHANS}SELECT COUNT(*) FROM orphan WHERE message_type NOT IN (7, 15, 90)")
            }
            metric("per tipo (tipo=righe)") {
                database.joined(
                    "${ORPHANS}SELECT COALESCE(message_type, -1) AS type, COUNT(*) FROM orphan GROUP BY type ORDER BY type",
                )
            }
            metric("per from_me (valore=righe)") {
                database.joined(
                    "${ORPHANS}SELECT COALESCE(from_me, -1) AS sender, COUNT(*) FROM orphan GROUP BY sender ORDER BY sender",
                )
            }
            metric("con testo") { database.count("${ORPHANS}SELECT COUNT(*) FROM orphan WHERE has_text = 1") }
            metric("anno minimo=massimo") {
                database.joined(
                    "${ORPHANS}SELECT MIN(strftime('%Y', timestamp / 1000, 'unixepoch')), " +
                        "MAX(strftime('%Y', timestamp / 1000, 'unixepoch')) FROM orphan WHERE timestamp > 0",
                )
            }

            val tables =
                database
                    .rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name", null)
                    .use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
            report.line("tabelle controllate: ${tables.size} (si stampano solo quelle con righe collegate)")
            tables.forEach { table ->
                val quoted = "\"" + table.replace("\"", "\"\"") + "\""
                try {
                    val columns =
                        database.rawQuery("PRAGMA table_info($quoted)", null).use { cursor ->
                            buildSet { while (cursor.moveToNext()) add(cursor.getString(1)) }
                        }
                    if (table != "message" && "message_row_id" in columns) {
                        val linked =
                            database.count(
                                "${ORPHANS}SELECT COUNT(*) FROM $quoted AS t JOIN orphan AS o ON o._id = t.message_row_id",
                            )
                        if (linked > 0) report.line("tabella $table: righe di messaggi senza chat: $linked")
                    }
                    if (table != "message" && table != "chat" && "chat_row_id" in columns) {
                        val missing =
                            database.count(
                                "SELECT COUNT(*) FROM $quoted AS t LEFT JOIN chat AS c ON c._id = t.chat_row_id " +
                                    "WHERE t.chat_row_id IS NOT NULL AND c._id IS NULL",
                            )
                        if (missing > 0) report.line("tabella $table: righe con chat_row_id inesistente: $missing")
                    }
                } catch (e: Exception) {
                    report.line("tabella $table: ERRORE ${e.javaClass.simpleName}")
                }
            }
        }
    }

    private companion object {
        const val ORPHANS =
            "WITH orphan AS (SELECT m._id AS _id, m.chat_row_id AS chat_row_id, m.message_type AS message_type, " +
                "m.from_me AS from_me, m.timestamp AS timestamp, m.text_data IS NOT NULL AS has_text " +
                "FROM message AS m LEFT JOIN chat AS c ON c._id = m.chat_row_id WHERE c._id IS NULL) "
    }
}
