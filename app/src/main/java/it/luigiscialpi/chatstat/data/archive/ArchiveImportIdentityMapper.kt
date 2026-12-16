package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import java.io.IOException
import java.util.Locale
import java.util.UUID

internal object ArchiveImportIdentityMapper {
    fun buildPrompt(
        database: SQLiteDatabase,
        archiveId: UUID,
        chatIds: Set<Long>,
        contactNames: Map<String, String>,
    ): ArchiveImportOwnerSelectionPrompt? {
        if (chatIds.isEmpty()) return null
        fillChatIds(database, chatIds)
        val candidateIds =
            database.rawQuery(
                """
                SELECT DISTINCT jid._id, jid.raw_string
                FROM jid
                WHERE jid._id IN (
                    SELECT chat.jid_row_id
                    FROM chat
                    WHERE chat._id IN (SELECT id FROM archive_owner_chat)
                    UNION
                    SELECT message.sender_jid_row_id
                    FROM message
                    WHERE message.chat_row_id IN (SELECT id FROM archive_owner_chat)
                      AND message.sender_jid_row_id > 0
                )
                  AND jid.raw_string IS NOT NULL
                  AND jid.raw_string != 'me@s.whatsapp.net'
                  AND jid.raw_string NOT LIKE '%@g.us'
                """.trimIndent(),
                null,
            ).use { cursor ->
                buildMap {
                    while (cursor.moveToNext()) {
                        put(cursor.getLong(0), cursor.getString(1))
                    }
                }
            }
        if (candidateIds.isEmpty()) return null

        val allJids =
            database.rawQuery("SELECT _id, raw_string FROM jid WHERE raw_string IS NOT NULL", null).use { cursor ->
                buildMap {
                    while (cursor.moveToNext()) {
                        put(cursor.getLong(0), cursor.getString(1))
                    }
                }
            }
        val aliases = readAliases(database)
        val components = candidateIds.keys.groupBy { aliases.componentFor(it) }
        val identities =
            components.values.mapNotNull { componentIds ->
                val memberIds = aliases.componentFor(componentIds.first())
                val values = memberIds.mapNotNull(allJids::get).distinct()
                if (values.isEmpty() || "me@s.whatsapp.net" in values) {
                    null
                } else {
                    val jid =
                        values.minWithOrNull(
                            compareBy<String> { if (it in contactNames) 0 else 1 }
                                .thenBy { if (it.endsWith("@s.whatsapp.net") || it.endsWith("@c.us")) 0 else 1 }
                                .thenBy { it.lowercase(Locale.ROOT) },
                        ) ?: return@mapNotNull null
                    ArchiveImportIdentityOption(
                        jid = jid,
                        displayName = contactNames[jid] ?: jid.substringBefore('@'),
                    )
                }
            }.sortedWith(
                compareBy<ArchiveImportIdentityOption> { it.displayName.lowercase(Locale.ROOT) }
                    .thenBy { it.jid },
            )

        return identities.takeIf { it.isNotEmpty() }?.let {
            ArchiveImportOwnerSelectionPrompt(archiveId = archiveId, identities = it)
        }
    }

    fun apply(
        database: SQLiteDatabase,
        contactsDatabase: SQLiteDatabase,
        archiveId: UUID,
        chatIds: Set<Long>,
        identityJid: String,
        archiveAuthorName: String,
    ) {
        if (chatIds.isEmpty()) return
        if (archiveAuthorName.isBlank()) throw IOException("Archive author name is required")
        val identityId =
            database.rawQuery(
                "SELECT _id FROM jid WHERE raw_string = ?",
                arrayOf(identityJid),
            ).use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else null
            } ?: throw IOException("Selected archive identity was not found")
        val identityIds = readAliases(database).componentFor(identityId)

        database.beginTransaction()
        try {
            fillChatIds(database, chatIds)
            database.execSQL("CREATE TEMP TABLE archive_owner_jid (id INTEGER PRIMARY KEY)")
            database.execSQL("CREATE TEMP TABLE archive_author_jid (id INTEGER PRIMARY KEY)")
            database.compileStatement("INSERT INTO archive_owner_jid (id) VALUES (?)").use { statement ->
                identityIds.forEach { id ->
                    statement.bindLong(1, id)
                    statement.executeInsert()
                }
            }
            val archiveAuthorJid = "archive-author-$archiveId@chatstat.invalid"
            val archiveAuthorUser = "archive-author-$archiveId"
            database.execSQL(
                "INSERT OR IGNORE INTO jid (raw_string, server, \"user\") VALUES (?, 'chatstat.invalid', ?)",
                arrayOf(archiveAuthorJid, archiveAuthorUser),
            )
            val archiveAuthorId =
                database.rawQuery(
                    "SELECT _id FROM jid WHERE raw_string = ?",
                    arrayOf(archiveAuthorJid),
                ).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getLong(0) else null
                } ?: throw IOException("Unable to create archive author identity")
            database.execSQL("INSERT INTO archive_author_jid (id) VALUES (?)", arrayOf(archiveAuthorId))
            database.execSQL(
                """
                UPDATE message
                SET sender_jid_row_id = CASE
                    WHEN from_me = 1 AND COALESCE(sender_jid_row_id, 0) NOT IN (SELECT id FROM archive_owner_jid) AND (
                        EXISTS (
                            SELECT 1
                            FROM chat AS group_chat
                            JOIN jid AS group_jid ON group_jid._id = group_chat.jid_row_id
                            JOIN message AS participant_message ON participant_message.chat_row_id = group_chat._id
                            WHERE group_chat._id = message.chat_row_id
                              AND group_jid.raw_string LIKE '%@g.us'
                              AND participant_message.sender_jid_row_id IN (SELECT id FROM archive_owner_jid)
                        )
                        OR EXISTS (
                            SELECT 1
                            FROM chat AS direct_chat
                            JOIN jid AS direct_jid ON direct_jid._id = direct_chat.jid_row_id
                            WHERE direct_chat._id = message.chat_row_id
                              AND direct_chat.jid_row_id IN (SELECT id FROM archive_owner_jid)
                              AND direct_jid.raw_string NOT LIKE '%@g.us'
                        )
                    ) THEN (SELECT id FROM archive_author_jid)
                    ELSE sender_jid_row_id
                END,
                from_me = CASE
                    WHEN EXISTS (
                        SELECT 1
                        FROM chat AS group_chat
                        JOIN jid AS group_jid ON group_jid._id = group_chat.jid_row_id
                        JOIN message AS participant_message ON participant_message.chat_row_id = group_chat._id
                        WHERE group_chat._id = message.chat_row_id
                          AND group_jid.raw_string LIKE '%@g.us'
                          AND participant_message.sender_jid_row_id IN (SELECT id FROM archive_owner_jid)
                    ) THEN
                        CASE WHEN sender_jid_row_id IN (SELECT id FROM archive_owner_jid) THEN 1 ELSE 0 END
                    WHEN EXISTS (
                        SELECT 1
                        FROM chat AS direct_chat
                        JOIN jid AS direct_jid ON direct_jid._id = direct_chat.jid_row_id
                        WHERE direct_chat._id = message.chat_row_id
                          AND direct_chat.jid_row_id IN (SELECT id FROM archive_owner_jid)
                          AND direct_jid.raw_string NOT LIKE '%@g.us'
                    ) THEN 1 - from_me
                    ELSE from_me
                END
                WHERE chat_row_id IN (SELECT id FROM archive_owner_chat)
                """.trimIndent(),
            )
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }

        val archiveAuthorJid = "archive-author-$archiveId@chatstat.invalid"
        val hasArchiveAuthorMessages =
            database.rawQuery(
                """
                SELECT 1
                FROM message
                JOIN jid ON jid._id = message.sender_jid_row_id
                WHERE jid.raw_string = ?
                LIMIT 1
                """.trimIndent(),
                arrayOf(archiveAuthorJid),
            ).use { it.moveToFirst() }
        if (!hasArchiveAuthorMessages) return

        contactsDatabase.execSQL(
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
        contactsDatabase.execSQL(
            "INSERT OR IGNORE INTO wa_contacts (jid, display_name) VALUES (?, ?)",
            arrayOf(archiveAuthorJid, archiveAuthorName),
        )
    }

    private fun fillChatIds(
        database: SQLiteDatabase,
        chatIds: Set<Long>,
    ) {
        database.execSQL("CREATE TEMP TABLE IF NOT EXISTS archive_owner_chat (id INTEGER PRIMARY KEY)")
        database.execSQL("DELETE FROM archive_owner_chat")
        database.compileStatement("INSERT OR IGNORE INTO archive_owner_chat (id) VALUES (?)").use { statement ->
            chatIds.forEach { chatId ->
                statement.bindLong(1, chatId)
                statement.executeInsert()
            }
        }
    }

    private fun readAliases(database: SQLiteDatabase): Map<Long, Set<Long>> {
        val aliases = mutableMapOf<Long, MutableSet<Long>>()
        val hasJidMap =
            database.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'jid_map'",
                null,
            ).use { it.moveToFirst() }
        if (!hasJidMap) return emptyMap()

        database.rawQuery("SELECT lid_row_id, jid_row_id FROM jid_map WHERE lid_row_id > 0 AND jid_row_id > 0", null).use { cursor ->
            while (cursor.moveToNext()) {
                val left = cursor.getLong(0)
                val right = cursor.getLong(1)
                aliases.getOrPut(left) { mutableSetOf() }.add(right)
                aliases.getOrPut(right) { mutableSetOf() }.add(left)
            }
        }
        return aliases
    }

    private fun Map<Long, Set<Long>>.componentFor(id: Long): Set<Long> {
        val visited = mutableSetOf(id)
        val pending = ArrayDeque<Long>().apply { add(id) }
        while (pending.isNotEmpty()) {
            for (alias in get(pending.removeFirst()).orEmpty()) {
                if (visited.add(alias)) pending.add(alias)
            }
        }
        return visited
    }
}
