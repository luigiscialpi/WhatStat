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
        suspend fun export(
            outputDirectory: File,
            selectedChatIds: Set<Long>? = null,
        ): ArchiveCoreSnapshot =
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
                val outputFiles =
                    listOf(output.msgstoreDb, output.waDb).flatMap { database ->
                        listOf(database, File("${database.path}-wal"), File("${database.path}-shm"), File("${database.path}-journal"))
                    }
                if (outputFiles.any { it.exists() }) {
                    throw IOException("Archive build database or SQLite sidecar already exists")
                }
                try {
                    sourceMsgstoreDb.copyTo(output.msgstoreDb)
                    sourceWaDb.copyTo(output.waDb)

                    if (selectedChatIds != null) {
                        SQLiteDatabase.openDatabase(
                            output.msgstoreDb.absolutePath,
                            null,
                            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                        ).use { database ->
                            database.beginTransaction()
                            try {
                                ArchiveCoreFilter.selectLiteChats(database, selectedChatIds)
                                database.setTransactionSuccessful()
                            } finally {
                                database.endTransaction()
                            }
                            checkpointWal(database)
                            database.execSQL("VACUUM")
                            checkpointWal(database)
                        }
                        ArchiveCoreFilter.filterContacts(output.waDb, output.msgstoreDb)
                    }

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
                } catch (e: Exception) {
                    outputFiles.forEach { file ->
                        if (file.exists() && !file.delete()) {
                            e.addSuppressed(IOException("Unable to clean temporary archive database: ${file.name}"))
                        }
                    }
                    throw e
                }
            }
    }
