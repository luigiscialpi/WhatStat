package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.io.IOException

data class ArchiveCoreSnapshot(
    val msgstoreDb: File,
    val waDb: File,
    val counts: ArchiveCounts,
    val warnings: List<String> = emptyList(),
)

internal data class CoreOutputFiles(
    val msgstoreDb: File,
    val waDb: File,
)

internal fun prepareCoreOutputFiles(directory: File): CoreOutputFiles {
    if (!directory.exists() && !directory.mkdirs()) {
        throw IOException("Unable to create archive build directory")
    }
    if (!directory.isDirectory) {
        throw IOException("Archive build path is not a directory")
    }

    val msgstoreDb = File(directory, "lite_msgstore.db")
    val waDb = File(directory, "lite_wa.db")
    if (msgstoreDb.exists() || waDb.exists()) {
        throw IOException("Archive build database already exists")
    }

    return CoreOutputFiles(msgstoreDb, waDb)
}

internal fun checkpointWal(database: SQLiteDatabase) {
    val busy =
        database.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    if (busy != 0) {
        throw IOException("Unable to checkpoint SQLite database")
    }
}

internal fun readArchiveCounts(database: SQLiteDatabase): ArchiveCounts {
    val chatCount = scalarCount(database, "SELECT COUNT(*) FROM chat")
    val messageCount = scalarCount(database, "SELECT COUNT(*) FROM message")
    val mediaCount =
        scalarCount(database, "SELECT COUNT(*) FROM message_media") +
            scalarCount(database, "SELECT COUNT(*) FROM addon_message_media")

    return ArchiveCounts(
        chats = chatCount,
        messages = messageCount,
        mediaFiles = mediaCount,
    )
}

internal fun scalarCount(
    database: SQLiteDatabase,
    query: String,
): Long =
    database.rawQuery(query, null).use { cursor ->
        if (cursor.moveToFirst()) cursor.getLong(0) else 0L
    }
