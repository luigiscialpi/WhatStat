package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import it.luigiscialpi.chatstat.data.lite.LiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LiteCoreExporter
    @Inject
    constructor(
        private val liteDatabase: LiteDatabase,
    ) {
        suspend fun export(outputDirectory: File): ArchiveCoreSnapshot =
            withContext(Dispatchers.IO) {
                val sourceMsgstoreDb = File(liteDatabase.filesDir, "lite_msgstore.db")
                val sourceWaDb = File(liteDatabase.filesDir, "lite_wa.db")
                val msgstore = liteDatabase.getOrCreate()
                val waDb = liteDatabase.getWaDb()
                checkpointWal(msgstore)
                checkpointWal(waDb)

                if (!sourceMsgstoreDb.isFile || !sourceWaDb.isFile) {
                    throw IOException("Lite database files are missing")
                }

                val output = prepareCoreOutputFiles(outputDirectory)
                sourceMsgstoreDb.copyTo(output.msgstoreDb)
                sourceWaDb.copyTo(output.waDb)

                val counts =
                    SQLiteDatabase.openDatabase(
                        output.msgstoreDb.absolutePath,
                        null,
                        SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                    ).use(::readArchiveCounts)

                ArchiveCoreSnapshot(
                    msgstoreDb = output.msgstoreDb,
                    waDb = output.waDb,
                    counts = counts,
                )
            }
    }
