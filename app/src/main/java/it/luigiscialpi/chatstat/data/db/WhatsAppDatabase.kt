package it.luigiscialpi.chatstat.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import dagger.hilt.android.qualifiers.ApplicationContext
import it.luigiscialpi.chatstat.util.PerfLog
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Wrapper per i database SQLite di WhatsApp.
 *
 * Non usa Room perché stiamo leggendo un database esterno esistente
 * (non gestito dalla nostra app). Apriamo i file decifrati in READONLY.
 *
 * Due database:
 * - msgstore.db : messaggi, chat, JID
 * - wa.db       : contatti (nomi di rubrica)
 */
@Singleton
class WhatsAppDatabase
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val telemetryRepository: it.luigiscialpi.chatstat.telemetry.TelemetryRepository,
    ) : DatabaseProvider {
        private var msgDb: SQLiteDatabase? = null
        private var waDb: SQLiteDatabase? = null

        /**
         * Apre entrambi i database.
         * msgstore.db in READWRITE per creare indici di ottimizzazione.
         * wa.db in READONLY (non serve modificarlo).
         * I file devono già essere stati decifrati / estratti.
         */
        @Synchronized
        fun open(
            msgstoreFile: File,
            waDbFile: File,
        ) {
            close() // Chiudi eventuali connessioni precedenti
            val dbSizeMb = (msgstoreFile.length().toDouble() / (1024.0 * 1024.0))
            val perfStart = PerfLog.now()

            try {
                msgDb =
                    SQLiteDatabase.openDatabase(
                        msgstoreFile.absolutePath,
                        null,
                        SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                    )
                // Abilita WAL per letture concorrenti (più thread possono leggere in parallelo)
                msgDb?.enableWriteAheadLogging()
                if (waDbFile.exists()) {
                    waDb =
                        SQLiteDatabase.openDatabase(
                            waDbFile.absolutePath,
                            null,
                            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                        )
                }

                PerfLog.log("db.open_files ms=${PerfLog.since(perfStart)} sizeMb=${dbSizeMb.toLong()}")

                // Crea indici per ottimizzare le query
                createIndexes()
                PerfLog.log("db.open_total ms=${PerfLog.since(perfStart)}")

                telemetryRepository.setUserProperties(dbSizeMb = dbSizeMb)
                telemetryRepository.updateMode()
            } catch (e: Exception) {
                telemetryRepository.trackDbParseError(reason = "root_db_open_failed", exceptionMessage = e.message)
                throw e
            }
        }

        /**
         * Crea indici sulla copia locale di msgstore.db per velocizzare le query.
         * Usa IF NOT EXISTS per evitare errori a riaperture successive.
         */
        private fun createIndexes() {
            val db = msgDb ?: return
            val failed = RootIndexes.createAll(db)
            if (failed.isEmpty()) {
                android.util.Log.d("ChatStat", "Database indexes created successfully")
            } else {
                android.util.Log.w("ChatStat", "Failed to create indexes: ${failed.joinToString()}")
            }
        }

        /**
         * Chiude entrambi i database in modo sicuro.
         */
        @Synchronized
        fun close() {
            msgDb?.close()
            waDb?.close()
            msgDb = null
            waDb = null
        }

        /**
         * Ritorna il database messaggi (msgstore.db).
         * @throws IllegalStateException se il database non è stato aperto
         */
        override fun getMsgDb(): SQLiteDatabase =
            msgDb
                ?: throw IllegalStateException("Database msgstore.db non aperto. Chiama open() prima.")

        /**
         * Ritorna il database contatti (wa.db), o null se non disponibile.
         */
        override fun getWaDb(): SQLiteDatabase? = waDb

        /**
         * Verifica se il database principale (msgstore) è aperto e accessibile.
         * wa.db è opzionale (potrebbe non esistere su tutti i dispositivi).
         */
        override fun isOpen(): Boolean = msgDb?.isOpen == true
    }
