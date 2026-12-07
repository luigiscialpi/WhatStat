package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class ArchiveChatDefault {
    ADD,
    MERGE,
    SKIP,
}

internal data class ArchiveChatCandidate(
    val chatId: Long,
    val subject: String?,
    val accountKey: String?,
    val sharedRootMessages: Int,
    val sameJid: Boolean,
)

internal data class ArchiveChatMergePlan(
    val incomingChatId: Long,
    val subject: String?,
    val candidates: List<ArchiveChatCandidate>,
    val default: ArchiveChatDefault,
    val defaultTargetChatId: Long? = null,
)

internal object ArchiveChatMergePlanner {
    suspend fun plan(
        database: SQLiteDatabase,
        source: ArchiveSource,
        accountKeys: Map<Long, String?>,
    ): List<ArchiveChatMergePlan> =
        withContext(Dispatchers.IO) {
            val incomingChats =
                database.rawQuery(
                    """
                    SELECT chat._id, chat.subject, chat.import_key, jid.raw_string
                    FROM archive_source.chat AS chat
                    LEFT JOIN archive_source.jid AS jid ON jid._id = chat.jid_row_id
                    ORDER BY chat._id
                    """.trimIndent(),
                    null,
                ).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) {
                            add(
                                IncomingChat(
                                    cursor.getLong(0),
                                    cursor.getString(1),
                                    cursor.getString(2),
                                    cursor.getString(3),
                                ),
                            )
                        }
                    }
                }
            incomingChats.map { incoming ->
                val accountKey = accountKeys[incoming.id]?.takeIf { it.isNotBlank() }
                val candidates = findCandidates(database, incoming, source)
                val exactAccountMatches =
                    candidates.filter { accountKey != null && it.accountKey == accountKey && it.sameJid }
                val default =
                    when {
                        candidates.isEmpty() -> ArchiveChatDefault.ADD
                        exactAccountMatches.size == 1 -> ArchiveChatDefault.MERGE
                        exactAccountMatches.size > 1 -> ArchiveChatDefault.SKIP
                        accountKey != null &&
                            candidates.all { !it.accountKey.isNullOrBlank() && it.accountKey != accountKey } -> ArchiveChatDefault.ADD
                        else -> ArchiveChatDefault.SKIP
                    }
                ArchiveChatMergePlan(
                    incomingChatId = incoming.id,
                    subject = incoming.subject,
                    candidates = candidates,
                    default = default,
                    defaultTargetChatId = exactAccountMatches.singleOrNull()?.chatId?.takeIf { default == ArchiveChatDefault.MERGE },
                )
            }
        }

    private suspend fun findCandidates(
        database: SQLiteDatabase,
        incoming: IncomingChat,
        source: ArchiveSource,
    ): List<ArchiveChatCandidate> {
        val candidates =
            database.rawQuery(
                """
                SELECT chat._id, chat.subject, metadata.account_key, jid.raw_string
                FROM main.chat AS chat
                LEFT JOIN main.jid AS jid ON jid._id = chat.jid_row_id
                LEFT JOIN main.lite_chat_metadata AS metadata ON metadata.chat_id = chat._id
                WHERE (? IS NOT NULL AND ? != '' AND jid.raw_string = ?)
                   OR (? IS NOT NULL AND ? != '' AND chat.import_key = ?)
                ORDER BY chat._id
                """.trimIndent(),
                arrayOf(incoming.jid, incoming.jid, incoming.jid, incoming.importKey, incoming.importKey, incoming.importKey),
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(
                            ArchiveChatCandidate(
                                chatId = cursor.getLong(0),
                                subject = cursor.getString(1),
                                accountKey = cursor.getString(2),
                                sharedRootMessages = 0,
                                sameJid = !incoming.jid.isNullOrBlank() && incoming.jid == cursor.getString(3),
                            ),
                        )
                    }
                }
            }
        if (source != ArchiveSource.ROOT) return candidates
        return candidates.map { candidate ->
            candidate.copy(
                sharedRootMessages =
                    ArchiveChatMatcher.countMatchingRootMessagesUpToFive(
                        database,
                        candidate.chatId,
                        incoming.id,
                        requireReliableExisting = true,
                    ),
            )
        }
    }

    private data class IncomingChat(
        val id: Long,
        val subject: String?,
        val importKey: String?,
        val jid: String?,
    )
}
