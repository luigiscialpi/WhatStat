package it.luigiscialpi.chatstat.data.lite

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import it.luigiscialpi.chatstat.data.archive.ArchiveCoreFilter
import it.luigiscialpi.chatstat.data.archive.ArchiveMediaCleaner
import it.luigiscialpi.chatstat.data.preferences.SenderColorOverrideStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LiteDbWriter
    @Inject
    constructor(
        private val liteDatabase: LiteDatabase,
        private val senderColorOverrideStore: SenderColorOverrideStore?,
    ) {
        constructor(liteDatabase: LiteDatabase) : this(liteDatabase, null)

        /**
         * Scrive una chat importata nel DB Lite.
         * Gestisce: jid, chat, message, message_media.
         * Ritorna il chatId inserito.
         */
        suspend fun writeChat(
            chatName: String,
            chatImportKey: String,
            ownerName: String,
            isGroup: Boolean,
            messages: List<ParsedMessage>,
            mediaItems: List<LiteMediaItem>,
            importTimestamp: Long? = null,
            progressCallback: (Float) -> Unit = {},
        ): Long =
            withContext(Dispatchers.IO) {
                val db = liteDatabase.getOrCreate()

                // 1. Inserisci/recupera jid per ogni mittente
                val senderJidMap = mutableMapOf<String, Long>() // senderName -> jid._id
                val allSenders = messages.map { it.senderName }.distinct()
                for (sender in allSenders) {
                    senderJidMap[sender] = getOrInsertJid(db, sender)
                }

                // 2. Crea entry chat (o recupera esistente per re-import)
                val chatJidId = getOrInsertJid(db, chatName, if (isGroup) "g.us" else "s.whatsapp.net")
                val upsertResult = insertOrUpdateChat(db, chatJidId, chatName, chatImportKey, isGroup)
                val chatId = upsertResult.chatId

                // 2b. Registra il timestamp di import in lite_chat_metadata (se fornito)
                if (importTimestamp != null) {
                    upsertChatMetadata(db, chatId, importTimestamp)
                }

                // 3. Inserisci messaggi in batch (transaction) con Prepared Statement
                var lastMessageId = 0L
                var lastMessageTimestamp = 0L
                db.beginTransaction()
                try {
                    val total = messages.size
                    val stmt =
                        db.compileStatement(
                            """INSERT INTO message (chat_row_id, from_me, sender_jid_row_id, timestamp, message_type, text_data, key_id)
                           VALUES (?, ?, ?, ?, ?, ?, ?)""",
                        )
                    messages.forEachIndexed { i, msg ->
                        val senderJidId = senderJidMap[msg.senderName] ?: 0L
                        val messageType = if (msg.hasMedia) guessMediaType(msg.content) else 0
                        // I messaggi di sistema (es. "codice sicurezza cambiato", "videochiamata persa")
                        // vengono scritti con text_data = null per escluderli automaticamente dalle
                        // query di text analysis e word search (che richiedono text_data IS NOT NULL).
                        val textData =
                            when {
                                msg.hasMedia || msg.isSystemMessage -> null
                                else -> msg.content
                            }
                        val epochMillis =
                            msg.timestamp
                                .atZone(ZoneId.systemDefault())
                                .toInstant()
                                .toEpochMilli()

                        stmt.clearBindings()
                        stmt.bindLong(1, chatId)
                        stmt.bindLong(2, if (msg.isCurrentUser) 1L else 0L)
                        stmt.bindLong(3, senderJidId)
                        stmt.bindLong(4, epochMillis)
                        stmt.bindLong(5, messageType.toLong())
                        if (textData != null) stmt.bindString(6, textData) else stmt.bindNull(6)
                        stmt.bindString(7, msg.senderName)

                        val messageId = stmt.executeInsert()
                        lastMessageId = messageId
                        lastMessageTimestamp = epochMillis

                        if (i % 500 == 0) progressCallback(i.toFloat() / total * 0.9f)
                    }
                    stmt.close()
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }

                // Costruisci mappa timestamp→[messageId, ...] per matching media O(log n).
                // Un ArrayDeque per bucket permette di gestire N messaggi con lo stesso
                // timestamp al secondo (es. sticker iOS inviati in rapida sequenza),
                // evitando che le entry duplicate si sovrascrivano.
                val messageTimestampMap = java.util.TreeMap<Long, ArrayDeque<Long>>() // timestamp → [_id, ...]
                db.rawQuery(
                    "SELECT _id, timestamp FROM message WHERE chat_row_id = ? AND (message_type != 0 OR text_data IS NULL)",
                    arrayOf(chatId.toString()),
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val ts = cursor.getLong(1)
                        val id = cursor.getLong(0)
                        messageTimestampMap.getOrPut(ts) { ArrayDeque() }.addLast(id)
                    }
                }

                // 4. Inserisci media
                insertMediaItems(db, chatId, mediaItems, messageTimestampMap)

                // 4c. Crea indici posticipati (se non presenti)
                liteDatabase.ensureIndexes()

                updateChatSummary(db, chatId, chatName, chatImportKey, isGroup, lastMessageId, lastMessageTimestamp)
                cleanupMediaFolders(upsertResult.obsoleteMediaFolders)

                // 4b. Per chat 1-1: registra in wa_contacts la mappatura sender→chatName.
                // In Lite mode il chatName viene estratto dal nome file ZIP (es. "Matilde lavoro"),
                // mentre il senderName nei messaggi è il nome WhatsApp della persona (es. "Matilde Barbaro").
                // Senza questa mappatura, resolveContactNames non riesce a risolvere il senderJID
                // al nome personalizzato, e le slow stats mostrano il nome raw del file .txt.
                // CONFLICT_IGNORE: preserva eventuali rename manuali già presenti in wa_contacts.
                if (!isGroup) {
                    val waDb = liteDatabase.getWaDb()
                    messages.filter { !it.isCurrentUser }
                        .map { it.senderName }
                        .distinct()
                        .forEach { senderName ->
                            val waValues =
                                ContentValues().apply {
                                    put("jid", senderName)
                                    put("display_name", chatName)
                                }
                            waDb.insertWithOnConflict("wa_contacts", null, waValues, SQLiteDatabase.CONFLICT_IGNORE)
                        }
                }

                progressCallback(1f)
                chatId
            }

        suspend fun appendToChat(
            targetChatId: Long,
            incomingImportKey: String,
            messages: List<ParsedMessage>,
            mediaItems: List<LiteMediaItem>,
            importTimestamp: Long? = null,
            progressCallback: (Float) -> Unit = {},
        ): AppendChatResult =
            withContext(Dispatchers.IO) {
                val db = liteDatabase.getOrCreate()
                val isGroup =
                    db.query(
                        "chat",
                        arrayOf("group_type"),
                        "_id = ?",
                        arrayOf(targetChatId.toString()),
                        null,
                        null,
                        null,
                    ).use { cursor ->
                        check(cursor.moveToFirst()) { "Target chat $targetChatId not found" }
                        cursor.getInt(0) == 1
                    }

                val existingMaxTs =
                    db.rawQuery(
                        "SELECT MAX(timestamp) FROM message WHERE chat_row_id = ?",
                        arrayOf(targetChatId.toString()),
                    ).use { cursor ->
                        if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
                    }

                val boundaryMessages =
                    if (existingMaxTs != null) {
                        loadBoundaryMessages(db, targetChatId, existingMaxTs, isGroup)
                    } else {
                        emptyList()
                    }

                val incomingMergeMessages =
                    messages.mapIndexed { index, msg ->
                        val epochMillis =
                            msg.timestamp
                                .atZone(ZoneId.systemDefault())
                                .toInstant()
                                .toEpochMilli()
                        val messageType = if (msg.hasMedia) guessMediaType(msg.content) else 0
                        val textData =
                            when {
                                msg.hasMedia || msg.isSystemMessage -> null
                                else -> msg.content
                            }
                        IncomingMergeMessage(
                            index = index,
                            timestampMillis = epochMillis,
                            fromMe = msg.isCurrentUser,
                            senderName = msg.senderName,
                            textData = textData,
                            messageType = messageType,
                        )
                    }

                val toAppend =
                    ChatMergeMatcher.selectMessagesToAppend(
                        incoming = incomingMergeMessages,
                        existingMaxTimestampMillis = existingMaxTs,
                        existingBoundaryMessages = boundaryMessages,
                        isGroup = isGroup,
                    )

                val senderJidMap =
                    resolveSendersForAppend(
                        db = db,
                        targetChatId = targetChatId,
                        isGroup = isGroup,
                        senders = toAppend.map { it.senderName }.distinct(),
                    )

                val messageTimestampMap = java.util.TreeMap<Long, ArrayDeque<Long>>()
                if (toAppend.isNotEmpty()) {
                    db.beginTransaction()
                    try {
                        val total = toAppend.size
                        val stmt =
                            db.compileStatement(
                                """INSERT INTO message (chat_row_id, from_me, sender_jid_row_id, timestamp, message_type, text_data, key_id)
                               VALUES (?, ?, ?, ?, ?, ?, ?)""",
                            )
                        toAppend.forEachIndexed { i, msg ->
                            val senderJidId = senderJidMap[msg.senderName] ?: 0L
                            stmt.clearBindings()
                            stmt.bindLong(1, targetChatId)
                            stmt.bindLong(2, if (msg.fromMe) 1L else 0L)
                            stmt.bindLong(3, senderJidId)
                            stmt.bindLong(4, msg.timestampMillis)
                            stmt.bindLong(5, msg.messageType.toLong())
                            if (msg.textData != null) stmt.bindString(6, msg.textData) else stmt.bindNull(6)
                            stmt.bindString(7, msg.senderName)

                            val messageId = stmt.executeInsert()
                            if (msg.messageType != 0 || msg.textData == null) {
                                messageTimestampMap.getOrPut(msg.timestampMillis) { ArrayDeque() }.addLast(messageId)
                            }
                            if (i % 500 == 0) progressCallback(i.toFloat() / total * 0.9f)
                        }
                        stmt.close()
                        db.setTransactionSuccessful()
                    } finally {
                        db.endTransaction()
                    }
                }

                insertMediaItems(db, targetChatId, mediaItems, messageTimestampMap)

                db.rawQuery(
                    "SELECT _id, timestamp FROM message WHERE chat_row_id = ? ORDER BY timestamp DESC, _id DESC LIMIT 1",
                    arrayOf(targetChatId.toString()),
                ).use { cursor ->
                    if (cursor.moveToFirst()) {
                        val lastId = cursor.getLong(0)
                        val lastTs = cursor.getLong(1)
                        val values =
                            ContentValues().apply {
                                put("display_message_row_id", lastId)
                                put("last_message_row_id", lastId)
                                put("sort_timestamp", lastTs)
                            }
                        db.update("chat", values, "_id = ?", arrayOf(targetChatId.toString()))
                    }
                }

                if (importTimestamp != null) {
                    val existingMetaTs =
                        db.query(
                            "lite_chat_metadata",
                            arrayOf("import_timestamp"),
                            "chat_id = ?",
                            arrayOf(targetChatId.toString()),
                            null,
                            null,
                            null,
                        ).use { cursor ->
                            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else 0L
                        }
                    upsertChatMetadata(db, targetChatId, maxOf(existingMetaTs, importTimestamp))
                }

                if (incomingImportKey.isNotBlank() && tableExists(db, "lite_chat_alias")) {
                    val aliasValues =
                        ContentValues().apply {
                            put("import_key", incomingImportKey)
                            put("chat_id", targetChatId)
                        }
                    db.insertWithOnConflict("lite_chat_alias", null, aliasValues, SQLiteDatabase.CONFLICT_REPLACE)
                }

                liteDatabase.ensureIndexes()
                progressCallback(1f)
                AppendChatResult(
                    chatId = targetChatId,
                    appendedCount = toAppend.size,
                )
            }

        suspend fun loadExistingChatSummaries(): List<ExistingChatSummary> =
            withContext(Dispatchers.IO) {
                val db = liteDatabase.getOrCreate()
                val waNames = loadWaDisplayNames()
                val statsByChat = HashMap<Long, Triple<Int, Long?, Long?>>()
                db.rawQuery(
                    "SELECT chat_row_id, COUNT(*), MIN(timestamp), MAX(timestamp) FROM message GROUP BY chat_row_id",
                    null,
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val chatId = cursor.getLong(0)
                        val count = cursor.getInt(1)
                        val minTs = if (cursor.isNull(2)) null else cursor.getLong(2)
                        val maxTs = if (cursor.isNull(3)) null else cursor.getLong(3)
                        statsByChat[chatId] = Triple(count, minTs, maxTs)
                    }
                }

                db.rawQuery(
                    """
                    SELECT c._id, c.subject, c.import_key, c.group_type, j.raw_string, j.user
                    FROM chat AS c
                    LEFT JOIN jid AS j ON j._id = c.jid_row_id
                    """.trimIndent(),
                    null,
                ).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) {
                            val chatId = cursor.getLong(0)
                            val subject = cursor.getString(1)
                            val importKey = cursor.getString(2)
                            val isGroup = cursor.getInt(3) == 1
                            val jidRaw = cursor.getString(4)
                            val jidUser = cursor.getString(5)
                            val displayName =
                                subject?.takeIf { it.isNotBlank() }
                                    ?: jidRaw?.let { waNames[it] }?.takeIf { it.isNotBlank() }
                                    ?: jidUser?.takeIf { it.isNotBlank() }
                                    ?: jidRaw
                                    ?: ""
                            val stats = statsByChat[chatId]
                            add(
                                ExistingChatSummary(
                                    chatId = chatId,
                                    displayName = displayName,
                                    importKey = importKey,
                                    isGroup = isGroup,
                                    messageCount = stats?.first ?: 0,
                                    minTimestampMillis = stats?.second,
                                    maxTimestampMillis = stats?.third,
                                    hasArchiveData = hasArchiveData(db, chatId),
                                ),
                            )
                        }
                    }
                }
            }

        suspend fun lookupAliasChatId(importKey: String): Long? =
            withContext(Dispatchers.IO) {
                val db = liteDatabase.getOrCreate()
                if (!tableExists(db, "lite_chat_alias")) return@withContext null
                db.query(
                    "lite_chat_alias",
                    arrayOf("chat_id"),
                    "import_key = ?",
                    arrayOf(importKey),
                    null,
                    null,
                    null,
                ).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getLong(0) else null
                }
            }

        suspend fun loadChatMessagesForContentMatch(
            chatId: Long,
            minTimestampMillis: Long?,
            maxTimestampMillis: Long?,
        ): List<ContentSampleMessage> =
            withContext(Dispatchers.IO) {
                val db = liteDatabase.getOrCreate()
                val args = mutableListOf(chatId.toString())
                val rangeClause =
                    if (minTimestampMillis != null && maxTimestampMillis != null) {
                        args.add((minTimestampMillis - 60_000L).toString())
                        args.add((maxTimestampMillis + 60_000L).toString())
                        "AND timestamp BETWEEN ? AND ?"
                    } else {
                        ""
                    }
                db.rawQuery(
                    """
                    SELECT timestamp, from_me, text_data
                    FROM message
                    WHERE chat_row_id = ? AND text_data IS NOT NULL $rangeClause
                    """.trimIndent(),
                    args.toTypedArray(),
                ).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) {
                            add(
                                ContentSampleMessage(
                                    timestampMillis = cursor.getLong(0),
                                    fromMe = cursor.getInt(1) == 1,
                                    text = cursor.getString(2),
                                ),
                            )
                        }
                    }
                }
            }

        suspend fun hasArchiveDataForChat(chatId: Long): Boolean =
            withContext(Dispatchers.IO) {
                val db = liteDatabase.getOrCreate()
                hasArchiveData(db, chatId)
            }

        private fun loadWaDisplayNames(): Map<String, String> {
            val waDb = liteDatabase.getWaDb()
            return waDb.rawQuery(
                "SELECT jid, display_name FROM wa_contacts WHERE jid IS NOT NULL AND display_name IS NOT NULL",
                null,
            ).use { cursor ->
                buildMap {
                    while (cursor.moveToNext()) {
                        put(cursor.getString(0), cursor.getString(1))
                    }
                }
            }
        }

        private fun loadBoundaryMessages(
            db: SQLiteDatabase,
            chatId: Long,
            maxTimestampMillis: Long,
            isGroup: Boolean,
        ): List<BoundaryMessageKey> {
            val minuteStart = ChatContentMatcher.minuteEpoch(maxTimestampMillis) * 60_000L
            val minuteEnd = minuteStart + 59_999L
            val waNames = if (isGroup) loadWaDisplayNames() else emptyMap()
            return db.rawQuery(
                """
                SELECT m.from_me, j.raw_string, j.user, m.key_id, m.text_data, m.message_type
                FROM message AS m
                LEFT JOIN jid AS j ON j._id = m.sender_jid_row_id
                WHERE m.chat_row_id = ? AND m.timestamp BETWEEN ? AND ?
                """.trimIndent(),
                arrayOf(chatId.toString(), minuteStart.toString(), minuteEnd.toString()),
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val fromMe = cursor.getInt(0) == 1
                        val jidRaw = cursor.getString(1)
                        val jidUser = cursor.getString(2)
                        val keyId = cursor.getString(3)
                        val textData = cursor.getString(4)
                        val messageType = cursor.getInt(5)
                        val senderName =
                            if (isGroup) {
                                jidRaw?.let { waNames[it] }?.takeIf { it.isNotBlank() }
                                    ?: jidUser?.takeIf { it.isNotBlank() }
                                    ?: jidRaw
                                    ?: keyId
                            } else {
                                null
                            }
                        add(
                            ChatMergeMatcher.computeBoundaryKey(
                                fromMe = fromMe,
                                senderName = senderName,
                                textData = textData,
                                messageType = messageType,
                                isGroup = isGroup,
                            ),
                        )
                    }
                }
            }
        }

        private fun resolveSendersForAppend(
            db: SQLiteDatabase,
            targetChatId: Long,
            isGroup: Boolean,
            senders: List<String>,
        ): Map<String, Long> {
            if (senders.isEmpty()) return emptyMap()
            if (!isGroup) {
                val usesZeroSender =
                    db.rawQuery(
                        "SELECT 1 FROM message WHERE chat_row_id = ? AND sender_jid_row_id = 0 LIMIT 1",
                        arrayOf(targetChatId.toString()),
                    ).use { it.moveToFirst() }
                if (usesZeroSender) {
                    return senders.associateWith { 0L }
                }
                return senders.associateWith { getOrInsertJid(db, it) }
            }

            val waNamesByNormalized = HashMap<String, String>()
            loadWaDisplayNames().forEach { (jid, displayName) ->
                val normalized = ChatMergeMatcher.normalizeName(displayName)
                if (normalized.isNotBlank() && !waNamesByNormalized.containsKey(normalized)) {
                    waNamesByNormalized[normalized] = jid
                }
            }
            val jidByNormalizedUser = HashMap<String, Long>()
            db.rawQuery("SELECT _id, raw_string, user FROM jid", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    val raw = cursor.getString(1)
                    val user = cursor.getString(2)
                    val normRaw = ChatMergeMatcher.normalizeName(raw)
                    if (normRaw.isNotBlank()) jidByNormalizedUser.putIfAbsent(normRaw, id)
                    if (!user.isNullOrBlank()) {
                        val normUser = ChatMergeMatcher.normalizeName(user)
                        if (normUser.isNotBlank()) jidByNormalizedUser.putIfAbsent(normUser, id)
                    }
                }
            }

            return senders.associateWith { sender ->
                val normalized = ChatMergeMatcher.normalizeName(sender)
                val waJid = waNamesByNormalized[normalized]
                if (waJid != null) {
                    getOrInsertJid(db, waJid)
                } else {
                    jidByNormalizedUser[normalized] ?: getOrInsertJid(db, sender)
                }
            }
        }

        private fun getOrInsertJid(
            db: SQLiteDatabase,
            rawString: String,
            server: String = "s.whatsapp.net",
        ): Long {
            val cursor = db.query("jid", arrayOf("_id"), "raw_string = ?", arrayOf(rawString), null, null, null)
            return cursor.use {
                if (it.moveToFirst()) {
                    it.getLong(0)
                } else {
                    val values =
                        ContentValues().apply {
                            put("raw_string", rawString)
                            put("server", server)
                            put("user", rawString)
                        }
                    db.insert("jid", null, values)
                }
            }
        }

        /**
         * Inserisce o aggiorna una chat nel DB Lite.
         *
         * Logica di upsert:
         * - Se esiste una chat con lo stesso [importKey] -> re-import: sovrascrive messaggi.
         * - Se esiste una chat legacy senza importKey con lo stesso jidRowId -> migrazione.
         * - Altrimenti -> nuova chat. Se il [subject] e' gia' usato da un'altra chat,
         *   appende un suffisso numerico progressivo "(2)", "(3)" ecc. per disambiguare.
         */
        private fun insertOrUpdateChat(
            db: SQLiteDatabase,
            jidRowId: Long,
            subject: String,
            importKey: String,
            isGroup: Boolean,
        ): ChatUpsertResult {
            val existingId =
                db.query(
                    "chat",
                    arrayOf("_id"),
                    "import_key = ?",
                    arrayOf(importKey),
                    null,
                    null,
                    null,
                ).use { if (it.moveToFirst()) it.getLong(0) else null }
                    ?: db.query(
                        "chat",
                        arrayOf("_id"),
                        "import_key IS NULL AND jid_row_id = ?",
                        arrayOf(jidRowId.toString()),
                        null,
                        null,
                        null,
                    ).use { if (it.moveToFirst()) it.getLong(0) else null }

            if (existingId != null) {
                check(!hasArchiveData(db, existingId)) {
                    "Cannot overwrite chat $existingId containing archive data"
                }
                val obsoleteMediaFolders = getChatMediaFolders(db, existingId)
                val updateValues =
                    ContentValues().apply {
                        put("jid_row_id", jidRowId)
                        put("subject", subject)
                        put("group_type", if (isGroup) 1 else 0)
                        put("import_key", importKey)
                    }
                db.update("chat", updateValues, "_id = ?", arrayOf(existingId.toString()))
                // Pulizia per re-import
                db.delete(
                    "message_media",
                    "message_row_id IN (SELECT _id FROM message WHERE chat_row_id = ?)",
                    arrayOf(existingId.toString()),
                )
                db.delete("message", "chat_row_id = ?", arrayOf(existingId.toString()))
                return ChatUpsertResult(existingId, obsoleteMediaFolders)
            }

            // Nuova chat: disambigua il displayName se necessario.
            // Conta quante chat hanno gia' lo stesso subject (o subject + suffisso numerico).
            val disambiguatedSubject = disambiguateDisplayName(db, subject)

            val values =
                ContentValues().apply {
                    put("jid_row_id", jidRowId)
                    put("subject", disambiguatedSubject)
                    put("group_type", if (isGroup) 1 else 0)
                    put("import_key", importKey)
                }
            val chatId = db.insert("chat", null, values)
            return ChatUpsertResult(
                chatId = chatId,
                obsoleteMediaFolders = emptySet(),
            )
        }

        /**
         * Se esistono gia' chat con lo stesso nome base, appende un suffisso numerico
         * progressivo: "Nome", "Nome (2)", "Nome (3)", ecc.
         *
         * Cerca nel DB tutte le chat il cui subject corrisponde al nome base
         * (con o senza suffisso numerico) e calcola il prossimo indice disponibile.
         */
        private fun disambiguateDisplayName(
            db: SQLiteDatabase,
            baseName: String,
        ): String {
            // Conta le chat il cui subject e' esattamente baseName oppure baseName + " (N)"
            val cursor =
                db.rawQuery(
                    """
                    SELECT subject FROM chat
                    WHERE subject = ? OR subject LIKE ?
                    """.trimIndent(),
                    arrayOf(baseName, "$baseName (%)"),
                )

            val existingNames =
                cursor.use {
                    buildSet {
                        while (it.moveToNext()) {
                            add(it.getString(0))
                        }
                    }
                }

            if (existingNames.isEmpty()) return baseName

            // Trova il prossimo indice numerico disponibile
            var nextIndex = 2
            while (existingNames.contains("$baseName ($nextIndex)")) {
                nextIndex++
            }
            return "$baseName ($nextIndex)"
        }

        private fun upsertChatMetadata(
            db: SQLiteDatabase,
            chatId: Long,
            importTimestamp: Long,
        ) {
            val values =
                ContentValues().apply {
                    put("chat_id", chatId)
                    put("import_timestamp", importTimestamp)
                }
            db.insertWithOnConflict("lite_chat_metadata", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        }

        private fun guessMediaType(content: String): Int {
            return when {
                content.contains("IMG-") ||
                    content.contains(".jpg", ignoreCase = true) ||
                    content.contains(".jpeg", ignoreCase = true) ||
                    content.contains(".png", ignoreCase = true) -> 1

                content.contains("AUD-") ||
                    content.contains("PTT-") ||
                    content.contains(".opus", ignoreCase = true) ||
                    content.contains(".aac", ignoreCase = true) ||
                    content.contains(".wav", ignoreCase = true) -> 2

                content.contains("VID-") ||
                    content.contains(".mp4", ignoreCase = true) ||
                    content.contains(".gif", ignoreCase = true) ||
                    content.contains(".mov", ignoreCase = true) -> 3

                content.contains("DOC-") ||
                    content.contains(".pdf", ignoreCase = true) -> 9

                content.contains("STK-") ||
                    content.contains("STICKER", ignoreCase = true) ||
                    content.contains(".webp", ignoreCase = true) -> 20

                else -> 0
            }
        }

        private fun insertMediaItems(
            db: SQLiteDatabase,
            chatId: Long,
            items: List<LiteMediaItem>,
            messageTimestampMap: java.util.TreeMap<Long, ArrayDeque<Long>>,
        ) {
            if (items.isEmpty()) return

            val stmt =
                db.compileStatement(
                    """
                    INSERT OR REPLACE INTO message_media (message_row_id, file_path, mime_type, file_size, file_hash)
                    VALUES (?, ?, ?, ?, ?)
                    """.trimIndent(),
                )

            db.beginTransaction()
            try {
                for (item in items) {
                    // Cerca il bucket con timestamp piu' vicino entro ±1 secondo (O(log n)).
                    // Si usa floorEntry(ts+1000) per trovare l'entry con chiave <= ts+1000,
                    // poi si verifica che sia >= ts-1000. Se il bucket ha piu' ID (messaggi
                    // con lo stesso timestamp), si consuma il primo disponibile con removeFirst()
                    // per associare ogni media a un messaggio distinto.
                    val floorEntry = messageTimestampMap.floorEntry(item.timestamp + 1000)
                    val messageId =
                        if (floorEntry != null && floorEntry.key >= item.timestamp - 1000) {
                            // Pop del primo ID disponibile nel bucket; se il bucket si svuota
                            // lo rimuoviamo dalla mappa per non lasciare entry vuote.
                            val id = floorEntry.value.removeFirstOrNull()
                            if (floorEntry.value.isEmpty()) {
                                messageTimestampMap.remove(floorEntry.key)
                            }
                            id
                        } else {
                            null
                        }

                    if (messageId != null) {
                        stmt.clearBindings()
                        stmt.bindLong(1, messageId)
                        stmt.bindString(2, item.relativePath)
                        stmt.bindString(3, getMimeType(item.type))
                        stmt.bindLong(4, item.fileSize)
                        if (item.type == "STICKER") {
                            stmt.bindString(5, item.fileName)
                        } else {
                            stmt.bindNull(5)
                        }
                        stmt.executeInsert()
                    }
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
                stmt.close()
            }
        }

        private fun getMimeType(type: String): String {
            return when (type) {
                "IMAGE" -> "image/jpeg"
                "STICKER" -> "image/webp"
                "GIF" -> "image/gif"
                "VIDEO" -> "video/mp4"
                "AUDIO" -> "audio/ogg"
                "DOCUMENT" -> "application/pdf"
                else -> "application/octet-stream"
            }
        }

        suspend fun deleteChat(chatId: Long) {
            var touchedLiteChatFolders = emptySet<String>()
            var touchedArchiveFolders = emptySet<String>()
            var removedJids = emptySet<String>()

            withContext(Dispatchers.IO) {
                val db = liteDatabase.getOrCreate()
                val chatIdArg = arrayOf(chatId.toString())
                db.beginTransaction()
                try {
                    val mediaFolders = collectChatMediaFolders(db, chatId)
                    touchedLiteChatFolders = mediaFolders.liteChatFolders
                    touchedArchiveFolders = mediaFolders.archiveFolders

                    ArchiveCoreFilter.MESSAGE_CHILD_TABLES.forEach { table ->
                        if (tableExists(db, table)) {
                            db.delete(
                                table,
                                "message_row_id IN (SELECT _id FROM message WHERE chat_row_id = ?)",
                                chatIdArg,
                            )
                        }
                    }
                    db.delete("message", "chat_row_id = ?", chatIdArg)
                    deleteChatCalls(db, chatId)
                    if (tableExists(db, "lite_chat_metadata")) {
                        db.delete("lite_chat_metadata", "chat_id = ?", chatIdArg)
                    }
                    if (tableExists(db, "lite_chat_alias")) {
                        db.delete("lite_chat_alias", "chat_id = ?", chatIdArg)
                    }
                    db.delete("chat", "_id = ?", chatIdArg)
                    deleteOrphanCalls(db)
                    removedJids = ArchiveCoreFilter.pruneJids(db)
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }

                deleteRemovedContacts(removedJids)
                deleteRemovedAvatars(removedJids)
                cleanupLiteChatFolders(db, touchedLiteChatFolders)
            }

            senderColorOverrideStore?.removeByChatId(chatId)
            ArchiveMediaCleaner(liteDatabase).cleanupTouchedArchives(touchedArchiveFolders)
        }

        /**
         * Rinomina una chat aggiornando solo il campo [subject] (nome visualizzato).
         *
         * L'[importKey] non viene modificato: il meccanismo di re-import
         * continua a funzionare correttamente anche dopo il rename.
         */
        suspend fun renameChat(
            chatId: Long,
            newName: String,
        ) = withContext(Dispatchers.IO) {
            val db = liteDatabase.getOrCreate()
            val waDb = liteDatabase.getWaDb()
            val trimmedName = newName.trim()

            // 1. Recupera il JID e il tipo (gruppo/1-1) associati alla chat
            data class ChatMeta(val jid: String, val isGroup: Boolean)
            val chatMeta =
                db.rawQuery(
                    """
                    SELECT j.raw_string, c.group_type
                    FROM jid j
                    JOIN chat c ON c.jid_row_id = j._id
                    WHERE c._id = ?
                    """.trimIndent(),
                    arrayOf(chatId.toString()),
                ).use { if (it.moveToFirst()) ChatMeta(it.getString(0), it.getInt(1) == 1) else null }
            val jid = chatMeta?.jid

            // 2. Aggiorna il subject nel database principale (per la lista chat)
            val values =
                ContentValues().apply {
                    put("subject", trimmedName)
                }
            db.update("chat", values, "_id = ?", arrayOf(chatId.toString()))

            // 3. Aggiorna display_name in wa_contacts (per la risoluzione nomi globale/dashboard)
            // Usiamo insertWithOnConflict perche' in Lite mode wa_contacts potrebbe essere vuota.
            if (jid != null) {
                val waValues =
                    ContentValues().apply {
                        put("jid", jid)
                        put("display_name", trimmedName)
                    }
                waDb.insertWithOnConflict("wa_contacts", null, waValues, SQLiteDatabase.CONFLICT_REPLACE)

                // 4. Aggiorna anche il campo 'user' nella tabella jid per evitare che il fallback
                // di ContactDao ripristini il nome originale dell'importazione.
                val jidValues =
                    ContentValues().apply {
                        put("user", trimmedName)
                    }
                db.update("jid", jidValues, "raw_string = ?", arrayOf(jid))

                // 5. Solo per chat 1-1: aggiorna wa_contacts e jid.user per i sender.
                // In Lite mode il chatName (dal nome file ZIP) e il senderName (dal .txt) sono diversi;
                // questa mappatura garantisce che resolveContactName(senderJID) ritorni il nome
                // personalizzato della chat nelle slow stats (senderBreakdown, ecc.).
                // NON eseguire per gruppi: i membri hanno identità indipendenti dalla chat.
                if (chatMeta?.isGroup == false) {
                    db.rawQuery(
                        """
                        SELECT DISTINCT j.raw_string
                        FROM message m
                        JOIN jid j ON m.sender_jid_row_id = j._id
                        WHERE m.chat_row_id = ? AND m.from_me = 0
                        """.trimIndent(),
                        arrayOf(chatId.toString()),
                    ).use { cursor ->
                        while (cursor.moveToNext()) {
                            val senderRaw = cursor.getString(0) ?: continue
                            db.update("jid", ContentValues().apply { put("user", trimmedName) }, "raw_string = ?", arrayOf(senderRaw))
                            waDb.insertWithOnConflict(
                                "wa_contacts",
                                null,
                                ContentValues().apply {
                                    put("jid", senderRaw)
                                    put("display_name", trimmedName)
                                },
                                SQLiteDatabase.CONFLICT_REPLACE,
                            )
                        }
                    }
                }
            }
        }

        /**
         * Aggiorna i campi di riepilogo della chat (ultimo messaggio, timestamp di ordinamento).
         *
         * NOTA: Non sovrascrive il campo [subject] perche' potrebbe contenere
         * un suffisso di disambiguazione (es. "Nome (2)") impostato da [insertOrUpdateChat].
         */
        private fun updateChatSummary(
            db: SQLiteDatabase,
            chatId: Long,
            subject: String,
            importKey: String,
            isGroup: Boolean,
            lastMessageId: Long,
            lastMessageTimestamp: Long,
        ) {
            val values =
                ContentValues().apply {
                    put("import_key", importKey)
                    put("group_type", if (isGroup) 1 else 0)
                    if (lastMessageId > 0L) {
                        put("display_message_row_id", lastMessageId)
                        put("last_message_row_id", lastMessageId)
                        put("sort_timestamp", lastMessageTimestamp)
                    }
                }
            db.update("chat", values, "_id = ?", arrayOf(chatId.toString()))
        }

        private fun deleteChatCalls(
            db: SQLiteDatabase,
            chatId: Long,
        ) {
            if (!tableExists(db, "lite_call_metadata")) return
            val chatIdArg = arrayOf(chatId.toString())
            if (tableExists(db, "call_log_participant_v3")) {
                db.execSQL(
                    "DELETE FROM call_log_participant_v3 WHERE call_log_row_id IN " +
                        "(SELECT call_id FROM lite_call_metadata WHERE chat_id = ?)",
                    arrayOf(chatId),
                )
            }
            if (tableExists(db, "call_log")) {
                db.execSQL(
                    "DELETE FROM call_log WHERE _id IN (SELECT call_id FROM lite_call_metadata WHERE chat_id = ?)",
                    arrayOf(chatId),
                )
            }
            db.delete("lite_call_metadata", "chat_id = ?", chatIdArg)
        }

        private fun deleteOrphanCalls(db: SQLiteDatabase) {
            if (!tableExists(db, "call_log")) return
            val assignedFilter =
                if (tableExists(db, "lite_call_metadata")) {
                    val unownedFilter =
                        if (tableExists(db, "lite_unowned_call_metadata")) {
                            "AND NOT EXISTS (SELECT 1 FROM lite_unowned_call_metadata WHERE call_id = call_log._id) "
                        } else {
                            ""
                        }
                    "NOT EXISTS (SELECT 1 FROM lite_call_metadata WHERE call_id = call_log._id) $unownedFilter AND "
                } else {
                    ""
                }
            db.execSQL(
                "DELETE FROM call_log WHERE $assignedFilter NOT EXISTS " +
                    "(SELECT 1 FROM chat WHERE chat.jid_row_id = " +
                    "CASE WHEN call_log.group_jid_row_id > 0 THEN call_log.group_jid_row_id ELSE call_log.jid_row_id END)",
            )
            if (tableExists(db, "call_log_participant_v3")) {
                db.execSQL("DELETE FROM call_log_participant_v3 WHERE call_log_row_id NOT IN (SELECT _id FROM call_log)")
            }
        }

        private fun deleteRemovedContacts(removedJids: Set<String>) {
            if (removedJids.isEmpty()) return
            val waDb = liteDatabase.getWaDb()
            waDb.beginTransaction()
            try {
                waDb.compileStatement("DELETE FROM wa_contacts WHERE jid = ?").use { stmt ->
                    removedJids.forEach { jid ->
                        stmt.bindString(1, jid)
                        stmt.executeUpdateDelete()
                    }
                }
                waDb.setTransactionSuccessful()
            } finally {
                waDb.endTransaction()
            }
        }

        private fun deleteRemovedAvatars(removedJids: Set<String>) {
            if (removedJids.isEmpty()) return
            val avatarDir = File(liteDatabase.filesDir, "avatars")
            if (Files.isSymbolicLink(avatarDir.toPath()) || !avatarDir.isDirectory) return
            val canonicalAvatarDir = avatarDir.canonicalFile
            removedJids.forEach { jid ->
                if (jid.isBlank() || '/' in jid || '\\' in jid || jid == "me") return@forEach
                val avatarFile = File(avatarDir, "$jid.jpg")
                if (avatarFile.name == "me.jpg" || Files.isSymbolicLink(avatarFile.toPath()) || !avatarFile.isFile) {
                    return@forEach
                }
                if (avatarFile.canonicalFile.parentFile == canonicalAvatarDir) {
                    avatarFile.delete()
                }
            }
        }

        private fun collectChatMediaFolders(
            db: SQLiteDatabase,
            chatId: Long,
        ): ChatMediaFolders {
            val liteChatFolders = mutableSetOf<String>()
            val archiveFolders = mutableSetOf<String>()
            val chatIdArg = arrayOf(chatId.toString())
            listOf("message_media", "addon_message_media").forEach { table ->
                if (!tableExists(db, table)) return@forEach
                db.rawQuery(
                    """
                    SELECT media.file_path
                    FROM $table AS media
                    JOIN message AS m ON m._id = media.message_row_id
                    WHERE m.chat_row_id = ? AND media.file_path IS NOT NULL
                    """.trimIndent(),
                    chatIdArg,
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val filePath = cursor.getString(0).orEmpty()
                        val relativePath = filePath.removePrefix("zip://")
                        val folderName = relativePath.substringBefore("/", missingDelimiterValue = "")
                        when {
                            folderName.startsWith("lite_chat_") -> liteChatFolders += folderName
                            folderName.startsWith("lite_archive_") -> archiveFolders += folderName
                        }
                    }
                }
            }
            return ChatMediaFolders(liteChatFolders, archiveFolders)
        }

        private fun cleanupLiteChatFolders(
            db: SQLiteDatabase,
            folderNames: Set<String>,
        ) {
            if (folderNames.isEmpty()) return
            val mediaRoot = File(liteDatabase.filesDir, "lite_media")
            if (Files.isSymbolicLink(mediaRoot.toPath()) || !mediaRoot.isDirectory) return
            val canonicalRoot = mediaRoot.canonicalFile
            val mediaTables = listOf("message_media", "addon_message_media").filter { tableExists(db, it) }
            folderNames.forEach { folderName ->
                val stillReferenced =
                    mediaTables.any { table ->
                        db.rawQuery(
                            "SELECT 1 FROM $table WHERE file_path IS NOT NULL AND instr(file_path, ?) > 0 LIMIT 1",
                            arrayOf("$folderName/"),
                        ).use { it.moveToFirst() }
                    }
                if (stillReferenced) return@forEach
                val folder = File(mediaRoot, folderName)
                if (!Files.isSymbolicLink(folder.toPath()) &&
                    folder.isDirectory &&
                    folder.canonicalFile.parentFile == canonicalRoot
                ) {
                    folder.deleteRecursively()
                }
            }
        }

        private fun tableExists(
            db: SQLiteDatabase,
            tableName: String,
        ): Boolean =
            db.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
                arrayOf(tableName),
            ).use { it.moveToFirst() }

        private fun columnExists(
            db: SQLiteDatabase,
            tableName: String,
            columnName: String,
        ): Boolean =
            db.rawQuery("PRAGMA table_info($tableName)", null).use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) == columnName) return@use true
                }
                false
            }

        internal fun hasArchiveData(
            db: SQLiteDatabase,
            chatId: Long,
        ): Boolean {
            val chatIdArg = arrayOf(chatId.toString())
            if (columnExists(db, "message", "root_id_reliable")) {
                val hasReliable =
                    db.rawQuery(
                        "SELECT 1 FROM message WHERE chat_row_id = ? AND root_id_reliable = 1 LIMIT 1",
                        chatIdArg,
                    ).use { it.moveToFirst() }
                if (hasReliable) return true
            }
            val mediaTables = listOf("message_media", "addon_message_media").filter { tableExists(db, it) }
            return mediaTables.any { table ->
                db.rawQuery(
                    """
                    SELECT 1 FROM $table AS media
                    JOIN message AS m ON m._id = media.message_row_id
                    WHERE m.chat_row_id = ? AND media.file_path IS NOT NULL AND instr(media.file_path, 'lite_archive_') > 0
                    LIMIT 1
                    """.trimIndent(),
                    chatIdArg,
                ).use { it.moveToFirst() }
            }
        }

        private fun getChatMediaFolders(
            db: SQLiteDatabase,
            chatId: Long,
        ): Set<String> = collectChatMediaFolders(db, chatId).liteChatFolders

        private fun cleanupMediaFolders(folderNames: Set<String>) {
            if (folderNames.isEmpty()) return
            val mediaRoot = File(liteDatabase.filesDir, "lite_media")
            folderNames.forEach { folderName ->
                File(mediaRoot, folderName).deleteRecursively()
            }
        }

        private data class ChatMediaFolders(
            val liteChatFolders: Set<String>,
            val archiveFolders: Set<String>,
        )

        private data class ChatUpsertResult(
            val chatId: Long,
            val obsoleteMediaFolders: Set<String>,
        )

        data class AppendChatResult(
            val chatId: Long,
            val appendedCount: Int,
        )
    }
