package it.luigiscialpi.chatstat.data.archive

import android.database.sqlite.SQLiteDatabase
import it.luigiscialpi.chatstat.data.lite.LiteDatabase
import it.luigiscialpi.chatstat.data.lite.LiteSchema
import it.luigiscialpi.chatstat.data.preferences.BadgeUnlockStore
import it.luigiscialpi.chatstat.data.preferences.SenderColorOverrideStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

class ArchiveLiteChangedException :
    IOException("Lite data changed while the archive import was being prepared")

/** Esito della preparazione: copia di staging del Lite attuale e proposta per ogni chat dell'archivio. */
internal class ArchiveAdditivePlan(
    val prepared: PreparedArchiveCore,
    val liveMsgstoreDb: File,
    val liveWaDb: File,
    val liveFingerprint: ArchiveLiteFingerprint,
    val chats: List<ArchiveChatMergePlan>,
)

/** Decisione proposta dal pianificatore; Salta per ogni caso non dimostrato. */
internal fun ArchiveChatMergePlan.defaultDecision(): ArchiveChatDecision =
    when (default) {
        ArchiveChatDefault.ADD -> {
            ArchiveChatDecision(incomingChatId, ArchiveChatAction.ADD)
        }
        ArchiveChatDefault.MERGE -> {
            ArchiveChatDecision(incomingChatId, ArchiveChatAction.MERGE, existingChatId = defaultTargetChatId)
        }
        ArchiveChatDefault.SKIP -> {
            ArchiveChatDecision(incomingChatId, ArchiveChatAction.SKIP)
        }
    }

/**
 * Import additivo del core: lavora su una copia del Lite attuale, applica l'unione in una
 * transazione e sostituisce i file con rollback. Il Lite vivo non viene scritto prima dello scambio.
 */
@Singleton
class ArchiveAdditiveImporter
    @Inject
    constructor(
        private val liteDatabase: LiteDatabase,
        private val coreInstaller: ArchiveCoreInstaller,
        private val badgeUnlockStore: BadgeUnlockStore,
        private val senderColorOverrideStore: SenderColorOverrideStore,
    ) {
        /**
         * Importa il core quando il Lite e' vuoto: ogni chat viene aggiunta. Se il pianificatore
         * propone altro che ADD serve una scelta esplicita e l'import si ferma senza modifiche.
         */
        internal suspend fun importIntoEmptyLite(
            volume: ArchiveVolumeDocument,
            passphrase: CharArray? = null,
            onProgress: (Float?) -> Unit = {},
        ): ArchiveManifest {
            val plan = prepareAndPlan(volume, passphrase, onProgress)
            val decisions =
                try {
                    plan.chats.map { chat ->
                        if (chat.default != ArchiveChatDefault.ADD) throw ArchiveReplacementConfirmationRequired()
                        chat.defaultDecision()
                    }
                } catch (e: Exception) {
                    discardAfterFailure(plan, e)
                    throw e
                }
            return commit(plan, decisions)
        }

        internal suspend fun prepareAndPlan(
            volume: ArchiveVolumeDocument,
            passphrase: CharArray? = null,
            onProgress: (Float?) -> Unit = {},
        ): ArchiveAdditivePlan =
            withContext(Dispatchers.IO) {
                val prepared = coreInstaller.prepareCore(volume, passphrase, onProgress)
                try {
                    buildPlan(prepared)
                } catch (e: Exception) {
                    discardAfterFailure(prepared, e)
                    throw e
                }
            }

        /** Scarta lo staging di un piano che non verra' applicato. */
        internal fun discard(plan: ArchiveAdditivePlan) {
            coreInstaller.discardPrepared(plan.prepared)
        }

        /**
         * Applica le decisioni e sostituisce i file Lite. Lo staging viene sempre rimosso, salvo
         * un ripristino incompleto (i dati di recupero restano nello staging).
         */
        internal suspend fun commit(
            plan: ArchiveAdditivePlan,
            decisions: List<ArchiveChatDecision>,
        ): ArchiveManifest =
            withContext(Dispatchers.IO) {
                val prepared = plan.prepared
                var preserveStagingRoot = false
                var operationFailure: Exception? = null
                try {
                    mergeMessages(plan, decisions)
                    currentCoroutineContext().ensureActive()
                    mergeContacts(plan)
                    currentCoroutineContext().ensureActive()
                    val avatars =
                        prepared.stagedAvatars?.let {
                            coreInstaller.buildMergedAvatarDirectory(prepared.stagingRoot, it, overwriteExisting = false)
                        }
                    coreInstaller.installCoreFiles(
                        stagingRoot = prepared.stagingRoot,
                        msgstoreDb = plan.liveMsgstoreDb,
                        waDb = plan.liveWaDb,
                        avatars = avatars,
                        badges = mergedBadges(prepared.badges),
                        senderColors = ArchivedSenderColorOverrides(prepared.senderColors.overrides + senderColorOverrideStore.snapshot()),
                        afterLiteClosed = { requireLiteUnchanged(plan) },
                    )
                    prepared.manifest
                } catch (e: ArchiveRollbackException) {
                    preserveStagingRoot = true
                    operationFailure = e
                    throw e
                } catch (e: Exception) {
                    operationFailure = e
                    throw e
                } finally {
                    if (!preserveStagingRoot && prepared.stagingRoot.exists() && !prepared.stagingRoot.deleteRecursively()) {
                        val cleanupError = IOException("Unable to clean temporary archive import files")
                        operationFailure?.addSuppressed(cleanupError) ?: throw cleanupError
                    }
                }
            }

        private suspend fun buildPlan(prepared: PreparedArchiveCore): ArchiveAdditivePlan {
            val liveDirectory = File(prepared.stagingRoot, "live")
            if (!liveDirectory.mkdirs() && !liveDirectory.isDirectory) {
                throw IOException("Unable to create archive import directory")
            }
            val liveMsgstoreDb = File(liveDirectory, MSGSTORE_FILE)
            val liveWaDb = File(liveDirectory, WA_FILE)
            val fingerprint = copyLiveDatabases(liveMsgstoreDb, liveWaDb)

            currentCoroutineContext().ensureActive()
            val chats =
                openReadWrite(liveMsgstoreDb).use { database ->
                    requireIntegrity(database)
                    LiteSchema.create(database)
                    LiteSchema.createIndexes(database)
                    ArchiveMergeSchema.migrate(database)
                    checkpointWal(database)
                    database.execSQL("ATTACH DATABASE ? AS archive_source", arrayOf(prepared.msgstoreDb.absolutePath))
                    try {
                        ArchiveChatMergePlanner.plan(database, prepared.manifest.source, emptyMap())
                    } finally {
                        database.execSQL("DETACH DATABASE archive_source")
                    }
                }
            return ArchiveAdditivePlan(prepared, liveMsgstoreDb, liveWaDb, fingerprint, chats)
        }

        /** Copia i file Lite attuali (o ne crea di vuoti) e restituisce l'impronta, stabile durante la copia. */
        private fun copyLiveDatabases(
            targetMsgstoreDb: File,
            targetWaDb: File,
        ): ArchiveLiteFingerprint {
            val sourceMsgstoreDb = File(liteDatabase.filesDir, MSGSTORE_FILE)
            val sourceWaDb = File(liteDatabase.filesDir, WA_FILE)
            ArchiveStorageGuard(liteDatabase.filesDir).requireSpace(fileSize(sourceMsgstoreDb) + fileSize(sourceWaDb))

            if (sourceMsgstoreDb.isFile && sourceMsgstoreDb.length() > 0L) checkpointWal(liteDatabase.getOrCreate())
            if (sourceWaDb.isFile && sourceWaDb.length() > 0L) checkpointWal(liteDatabase.getWaDb())

            val before = ArchiveLiteFingerprint.read(sourceMsgstoreDb, sourceWaDb)
            copyOrCreate(sourceMsgstoreDb, targetMsgstoreDb)
            copyOrCreate(sourceWaDb, targetWaDb)
            val after = ArchiveLiteFingerprint.read(sourceMsgstoreDb, sourceWaDb)
            if (before != after) throw ArchiveLiteChangedException()
            return after
        }

        private fun copyOrCreate(
            source: File,
            target: File,
        ) {
            if (source.isFile && source.length() > 0L) {
                source.copyTo(target)
            } else {
                SQLiteDatabase.openOrCreateDatabase(target, null).close()
            }
        }

        private fun fileSize(file: File): Long = if (file.isFile) file.length() else 0L

        private fun mergeMessages(
            plan: ArchiveAdditivePlan,
            decisions: List<ArchiveChatDecision>,
        ) {
            val manifest = plan.prepared.manifest
            openReadWrite(plan.liveMsgstoreDb).use { database ->
                database.execSQL("ATTACH DATABASE ? AS archive_source", arrayOf(plan.prepared.msgstoreDb.absolutePath))
                try {
                    database.beginTransaction()
                    try {
                        ArchiveDatabaseMerger.merge(database, manifest.source, decisions, manifest.createdAtMs)
                        recordArchive(database, manifest)
                        database.setTransactionSuccessful()
                    } finally {
                        database.endTransaction()
                    }
                } finally {
                    database.execSQL("DETACH DATABASE archive_source")
                }
                requireIntegrity(database)
                checkpointWal(database)
            }
        }

        private fun recordArchive(
            database: SQLiteDatabase,
            manifest: ArchiveManifest,
        ) {
            database.execSQL(
                "INSERT OR IGNORE INTO lite_archive (archive_id, account_key, created_at_ms, core_imported_at) VALUES (?, NULL, ?, NULL)",
                arrayOf(manifest.archiveId, manifest.createdAtMs),
            )
            database.execSQL(
                "UPDATE lite_archive SET core_imported_at = ? WHERE archive_id = ?",
                arrayOf(System.currentTimeMillis(), manifest.archiveId),
            )
        }

        /** Upsert dei contatti: un valore esistente non viene mai sostituito da NULL o da una stringa vuota. */
        private fun mergeContacts(plan: ArchiveAdditivePlan) {
            openReadWrite(plan.liveWaDb).use { database ->
                requireIntegrity(database)
                database.execSQL(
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
                CONTACT_COLUMNS.forEach { column ->
                    LiteSchema.ensureColumnExists(database, "wa_contacts", column, "TEXT")
                }
                database.execSQL("ATTACH DATABASE ? AS archive_wa", arrayOf(plan.prepared.waDb.absolutePath))
                try {
                    database.beginTransaction()
                    try {
                        val assignments =
                            CONTACT_COLUMNS.joinToString(", ") { column ->
                                "$column = COALESCE(NULLIF((SELECT incoming.$column FROM archive_wa.wa_contacts AS incoming " +
                                    "WHERE incoming.jid = wa_contacts.jid), ''), $column)"
                            }
                        database.execSQL(
                            "UPDATE main.wa_contacts SET $assignments " +
                                "WHERE jid IN (SELECT jid FROM archive_wa.wa_contacts WHERE jid IS NOT NULL)",
                        )
                        database.execSQL(
                            """
                            INSERT INTO main.wa_contacts (jid, display_name, given_name, number)
                            SELECT incoming.jid, incoming.display_name, incoming.given_name, incoming.number
                            FROM archive_wa.wa_contacts AS incoming
                            WHERE incoming.jid IS NOT NULL
                              AND NOT EXISTS (SELECT 1 FROM main.wa_contacts AS existing WHERE existing.jid = incoming.jid)
                            """.trimIndent(),
                        )
                        database.setTransactionSuccessful()
                    } finally {
                        database.endTransaction()
                    }
                } finally {
                    database.execSQL("DETACH DATABASE archive_wa")
                }
                requireIntegrity(database)
                checkpointWal(database)
            }
        }

        /** Unione dei badge: gli sblocchi locali non si perdono. */
        private suspend fun mergedBadges(incoming: ArchivedBadgeUnlocks): ArchivedBadgeUnlocks =
            ArchivedBadgeUnlocks(
                root = unionBadges(badgeUnlockStore.read(isLiteMode = false), incoming.root),
                lite = unionBadges(badgeUnlockStore.read(isLiteMode = true), incoming.lite),
            )

        private fun unionBadges(
            local: BadgeUnlockStore.Snapshot,
            incoming: ArchivedBadgeUnlockState,
        ) = ArchivedBadgeUnlockState(
            initialized = local.initialized || incoming.initialized,
            unlockedIds = local.unlockedIds + incoming.unlockedIds,
        )

        /** Gira con il Lite chiuso e prima di spostare file: se e' cambiato, il Lite attuale resta com'e'. */
        private fun requireLiteUnchanged(plan: ArchiveAdditivePlan) {
            val current =
                ArchiveLiteFingerprint.read(
                    File(liteDatabase.filesDir, MSGSTORE_FILE),
                    File(liteDatabase.filesDir, WA_FILE),
                )
            if (current != plan.liveFingerprint) throw ArchiveLiteChangedException()
        }

        private fun openReadWrite(file: File): SQLiteDatabase =
            SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            )

        private fun requireIntegrity(database: SQLiteDatabase) {
            val result =
                database.rawQuery("PRAGMA quick_check", null).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            if (result != "ok") throw IOException("Lite staging database failed its integrity check")
        }

        private fun discardAfterFailure(
            plan: ArchiveAdditivePlan,
            failure: Exception,
        ) {
            discardAfterFailure(plan.prepared, failure)
        }

        private fun discardAfterFailure(
            prepared: PreparedArchiveCore,
            failure: Exception,
        ) {
            try {
                coreInstaller.discardPrepared(prepared)
            } catch (cleanupError: Exception) {
                failure.addSuppressed(cleanupError)
            }
        }

        private companion object {
            const val MSGSTORE_FILE = "lite_msgstore.db"
            const val WA_FILE = "lite_wa.db"
            val CONTACT_COLUMNS = listOf("display_name", "given_name", "number")
        }
    }
