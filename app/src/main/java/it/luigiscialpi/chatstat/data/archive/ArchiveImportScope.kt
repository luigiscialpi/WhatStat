package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * Limita contatti, avatar e chiamate senza chat quando l'utente ha escluso almeno una chat.
 */
internal data class ArchiveImportScope(
    val restrictsToAcceptedChats: Boolean,
    val allowedJids: Set<String>?,
) {
    companion object {
        val FULL = ArchiveImportScope(restrictsToAcceptedChats = false, allowedJids = null)

        fun resolve(
            msgstoreDb: File,
            decisions: List<ArchiveChatDecision>,
            hasSelectionFilter: Boolean,
        ): ArchiveImportScope {
            if (!hasSelectionFilter || decisions.none { it.action == ArchiveChatAction.SKIP }) {
                return FULL
            }
            val acceptedChatIds = decisions.filter { it.action != ArchiveChatAction.SKIP }.map { it.incomingChatId }
            val jids =
                SQLiteDatabase.openDatabase(
                    msgstoreDb.absolutePath,
                    null,
                    SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                ).use { database ->
                    database.execSQL("CREATE TEMP TABLE IF NOT EXISTS scope_chats (id INTEGER PRIMARY KEY)")
                    database.execSQL("DELETE FROM scope_chats")
                    database.compileStatement("INSERT OR IGNORE INTO scope_chats (id) VALUES (?)").use { stmt ->
                        acceptedChatIds.forEach { chatId ->
                            stmt.bindLong(1, chatId)
                            stmt.executeInsert()
                        }
                    }
                    buildSet {
                        add("me@s.whatsapp.net")
                        database.rawQuery(
                            "SELECT DISTINCT j.raw_string FROM chat AS c " +
                                "JOIN jid AS j ON j._id = c.jid_row_id " +
                                "WHERE c._id IN (SELECT id FROM scope_chats) AND j.raw_string IS NOT NULL",
                            null,
                        ).use { cursor ->
                            while (cursor.moveToNext()) add(cursor.getString(0))
                        }
                        database.rawQuery(
                            "SELECT DISTINCT j.raw_string FROM message AS m " +
                                "JOIN jid AS j ON j._id = m.sender_jid_row_id " +
                                "WHERE m.chat_row_id IN (SELECT id FROM scope_chats) AND j.raw_string IS NOT NULL",
                            null,
                        ).use { cursor ->
                            while (cursor.moveToNext()) add(cursor.getString(0))
                        }
                    }
                }
            return ArchiveImportScope(restrictsToAcceptedChats = true, allowedJids = jids)
        }

        fun pruneAvatars(
            avatarDirectory: File?,
            allowedJids: Set<String>?,
        ) {
            if (allowedJids == null || avatarDirectory == null || !avatarDirectory.isDirectory) return
            val allowedFiles =
                buildSet {
                    add("me.jpg")
                    allowedJids.forEach { jid -> add("$jid.jpg") }
                }
            avatarDirectory.walkTopDown().filter(File::isFile).forEach { file ->
                val relative = file.relativeTo(avatarDirectory).invariantSeparatorsPath
                if (relative !in allowedFiles) {
                    file.delete()
                }
            }
        }
    }
}
