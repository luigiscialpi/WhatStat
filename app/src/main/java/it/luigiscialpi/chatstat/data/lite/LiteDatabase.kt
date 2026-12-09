package it.luigiscialpi.chatstat.data.lite

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import dagger.hilt.android.qualifiers.ApplicationContext
import it.luigiscialpi.chatstat.telemetry.TelemetryRepository
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LiteDatabase
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val telemetryRepository: TelemetryRepository,
    ) {
        private var db: SQLiteDatabase? = null
        private var waDb: SQLiteDatabase? = null

        val filesDir: File get() = context.filesDir
        val cacheDir: File get() = context.cacheDir
        val contentResolver get() = context.contentResolver

        fun getOrCreate(): SQLiteDatabase {
            if (db?.isOpen == true) return db!!
            val file = File(context.filesDir, "lite_msgstore.db")
            try {
                db = SQLiteDatabase.openOrCreateDatabase(file, null)
                db!!.enableWriteAheadLogging()
                db!!.execSQL("PRAGMA synchronous = NORMAL")
                db!!.execSQL("PRAGMA cache_size = -64000") // 64 MB di cache
                db!!.execSQL("PRAGMA temp_store = MEMORY")
                LiteSchema.create(db!!)

                val dbSizeMb = if (file.exists()) (file.length().toDouble() / (1024.0 * 1024.0)) else null
                dbSizeMb?.let { telemetryRepository.setUserProperties(dbSizeMb = it) }
                return db!!
            } catch (e: Exception) {
                telemetryRepository.trackDbParseError(reason = "lite_db_open_failed", exceptionMessage = e.message)
                throw e
            }
        }

        fun getWaDb(): SQLiteDatabase {
            if (waDb?.isOpen == true) return waDb!!
            val file = File(context.filesDir, "lite_wa.db")
            waDb = SQLiteDatabase.openOrCreateDatabase(file, null)
            waDb!!.execSQL(
                """
                CREATE TABLE IF NOT EXISTS wa_contacts (
                    _id INTEGER PRIMARY KEY,
                    jid TEXT UNIQUE,
                    display_name TEXT,
                    given_name TEXT,
                    number TEXT
                )
                """.trimIndent(),
            )
            return waDb!!
        }

        fun hasChatData(): Boolean {
            db?.takeIf { it.isOpen }?.let { openDb ->
                return LiteSchema.hasChatRows(openDb)
            }

            val file = File(context.filesDir, "lite_msgstore.db")
            if (!file.exists() || file.length() == 0L) return false

            val readOnlyDb =
                runCatching {
                    SQLiteDatabase.openDatabase(
                        file.absolutePath,
                        null,
                        SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                    )
                }.getOrElse {
                    return false
                }

            return try {
                LiteSchema.hasChatRows(readOnlyDb)
            } finally {
                readOnlyDb.close()
            }
        }

        fun close() {
            db?.close()
            db = null
            waDb?.close()
            waDb = null
        }

        fun deleteAll() {
            close()
            File(context.filesDir, "lite_msgstore.db").delete()
            File(context.filesDir, "lite_wa.db").delete()
        }

        /** Restituisce il timestamp del primo messaggio (più antico) nel database Lite. */
        fun getFirstMessageTimestamp(): Long? {
            val db = getOrCreate()
            val cursor =
                db.rawQuery(
                    "SELECT MIN(timestamp) FROM message WHERE message_type NOT IN (7, 15, 90)",
                    null,
                )
            return cursor.use {
                if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
            }
        }

        fun ensureIndexes() {
            LiteSchema.createIndexes(getOrCreate())
        }
    }
