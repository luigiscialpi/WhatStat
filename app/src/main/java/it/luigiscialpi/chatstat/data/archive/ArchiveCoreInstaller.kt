package it.luigiscialpi.chatstat.data.archive

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.system.ErrnoException
import android.system.Os
import dagger.hilt.android.qualifiers.ApplicationContext
import it.luigiscialpi.chatstat.data.lite.LiteDatabase
import it.luigiscialpi.chatstat.data.lite.LiteSchema
import it.luigiscialpi.chatstat.data.preferences.BadgeUnlockStore
import it.luigiscialpi.chatstat.data.preferences.SenderColorOverrideStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton

internal class ArchiveRollbackException(
    val recoveryDirectory: File,
    cause: Throwable,
) : IOException("Archive rollback incomplete; recovery data remains in ${recoveryDirectory.absolutePath}", cause)

/** Core estratto e validato nello staging; chi lo riceve deve installarlo o chiamare discardPrepared. */
internal class PreparedArchiveCore(
    val stagingRoot: File,
    val msgstoreDb: File,
    val waDb: File,
    val stagedAvatars: File?,
    val manifest: ArchiveManifest,
    val badges: ArchivedBadgeUnlocks,
    val senderColors: ArchivedSenderColorOverrides,
)

@Singleton
class ArchiveCoreInstaller
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val liteDatabase: LiteDatabase,
        private val badgeUnlockStore: BadgeUnlockStore,
        private val senderColorOverrideStore: SenderColorOverrideStore,
        private val streamFactory: ArchiveStreamFactory,
        private val pcArchiveTransferClient: PcArchiveTransferClient,
    ) {
        private val storageGuard = ArchiveStorageGuard(context.filesDir)

        suspend fun importCore(
            volume: ArchiveVolumeDocument,
            replaceExistingLite: Boolean,
            passphrase: CharArray? = null,
            onProgress: (Float?) -> Unit = {},
        ): ArchiveManifest =
            withContext(Dispatchers.IO) {
                importCoreOnIo(volume, replaceExistingLite, passphrase, onProgress)
            }

        internal suspend fun prepareCore(
            volume: ArchiveVolumeDocument,
            passphrase: CharArray? = null,
            onProgress: (Float?) -> Unit = {},
        ): PreparedArchiveCore =
            withContext(Dispatchers.IO) {
                prepareCoreOnIo(volume, passphrase, onProgress)
            }

        internal suspend fun commitPreparedCore(prepared: PreparedArchiveCore): ArchiveManifest =
            withContext(Dispatchers.IO) {
                commitPreparedCoreOnIo(prepared)
            }

        internal fun discardPrepared(prepared: PreparedArchiveCore) {
            if (prepared.stagingRoot.exists() && !prepared.stagingRoot.deleteRecursively()) {
                throw IOException("Unable to clean temporary archive import files")
            }
        }

        private suspend fun importCoreOnIo(
            volume: ArchiveVolumeDocument,
            replaceExistingLite: Boolean,
            passphrase: CharArray?,
            onProgress: (Float?) -> Unit,
        ): ArchiveManifest {
            currentCoroutineContext().ensureActive()
            if (liteDatabase.hasChatData() && !replaceExistingLite) {
                throw ArchiveReplacementConfirmationRequired()
            }

            val prepared = prepareCoreOnIo(volume, passphrase, onProgress)
            return commitPreparedCoreOnIo(prepared)
        }

        private suspend fun commitPreparedCoreOnIo(prepared: PreparedArchiveCore): ArchiveManifest {
            var preserveStagingRoot = false
            var operationFailure: Exception? = null
            try {
                currentCoroutineContext().ensureActive()
                if (prepared.manifest.scope == ArchiveScope.CHATS) {
                    // Sostituire l'intero Lite con un archivio parziale cancellerebbe le altre chat.
                    throw IOException("A partial archive cannot replace the whole Lite database")
                }
                val stagedAvatarInstall =
                    prepared.stagedAvatars?.let {
                        buildMergedAvatarDirectory(prepared.stagingRoot, it, overwriteExisting = true)
                    }

                installCoreFiles(
                    stagingRoot = prepared.stagingRoot,
                    msgstoreDb = prepared.msgstoreDb,
                    waDb = prepared.waDb,
                    avatars = stagedAvatarInstall,
                    badges = prepared.badges,
                    senderColors = prepared.senderColors,
                )
                return prepared.manifest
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

        private suspend fun prepareCoreOnIo(
            volume: ArchiveVolumeDocument,
            passphrase: CharArray?,
            onProgress: (Float?) -> Unit,
        ): PreparedArchiveCore {
            val coroutineContext = currentCoroutineContext()
            coroutineContext.ensureActive()
            val expectedHeader = volume.header
            if (expectedHeader.role != ArchiveVolumeRole.CORE || expectedHeader.volumeIndex != 0) {
                throw InvalidArchiveFile("Selected core volume has an invalid header")
            }

            ArchiveStorageGuard(context.filesDir).requireSpace(volume.sizeBytes ?: 0L)

            val stagingRoot = File(context.filesDir, ".chatstat-core-import-${UUID.randomUUID()}")
            ensureDirectory(stagingRoot)
            val payloadDirectory = File(stagingRoot, "payload")
            val stagedAvatars = File(payloadDirectory, "avatars")
            ensureDirectory(payloadDirectory)

            var prepared: PreparedArchiveCore? = null
            var operationFailure: Exception? = null
            var manifestBytes: ByteArray? = null
            var badgeBytes: ByteArray? = null
            var senderColorBytes: ByteArray? = null
            var hasMsgstore = false
            var hasWaDb = false
            var entryCount = 0
            val seenEntries = mutableSetOf<String>()

            try {
                volume.source.openInput(context, pcArchiveTransferClient)?.use { source ->
                    val progressSource = ArchiveProgressInputStream(source.stream, volume.sizeBytes, onProgress)
                    val actualHeader = ArchiveHeader.readFrom(progressSource)
                    requireMatchingHeader(volume, actualHeader)
                    val payload =
                        streamFactory.wrapInput(
                            NonClosingInputStream(progressSource),
                            actualHeader,
                            passphrase,
                        )

                    try {
                        ZipInputStream(NonClosingInputStream(payload), Charsets.UTF_8).use { archiveZip ->
                            while (true) {
                                coroutineContext.ensureActive()
                                val entry = archiveZip.nextEntry ?: break
                                val entryName = normalizedEntryName(entry)
                                validateCorePath(entryName)
                                entryCount++
                                if (entryCount > MAX_CORE_ENTRIES) {
                                    throw InvalidArchiveFile("Core volume contains too many entries")
                                }
                                if (entry.isDirectory) {
                                    archiveZip.closeEntry()
                                    continue
                                }
                                if (!seenEntries.add(entryName)) {
                                    throw InvalidArchiveFile("Core volume contains a duplicate entry")
                                }

                                when {
                                    entryName == MANIFEST_ENTRY -> {
                                        manifestBytes = readSmallEntry(archiveZip)
                                    }
                                    entryName == MSGSTORE_ENTRY -> {
                                        writeEntry(archiveZip, File(payloadDirectory, MSGSTORE_ENTRY))
                                        hasMsgstore = true
                                    }
                                    entryName == WA_DB_ENTRY -> {
                                        writeEntry(archiveZip, File(payloadDirectory, WA_DB_ENTRY))
                                        hasWaDb = true
                                    }
                                    entryName == BADGES_ENTRY -> {
                                        badgeBytes = readSmallEntry(archiveZip)
                                    }
                                    entryName == SENDER_COLORS_ENTRY -> {
                                        senderColorBytes = readSmallEntry(archiveZip)
                                    }
                                    entryName.startsWith(AVATARS_PREFIX) -> {
                                        val relativePath = entryName.removePrefix(AVATARS_PREFIX)
                                        val target = resolveInside(stagedAvatars, relativePath)
                                        ensureDirectory(requireNotNull(target.parentFile))
                                        writeEntry(archiveZip, target)
                                    }
                                    else -> throw InvalidArchiveFile("Core volume contains an unsupported entry")
                                }

                                archiveZip.closeEntry()
                                if (entry.size >= 0L && entryName in setOf(MSGSTORE_ENTRY, WA_DB_ENTRY)) {
                                    val file = File(payloadDirectory, entryName)
                                    if (file.length() != entry.size) {
                                        throw InvalidArchiveFile("Core database size does not match its ZIP metadata")
                                    }
                                }
                            }
                        }
                        drainArchivePayload(payload)
                    } finally {
                        payload.close()
                    }
                } ?: throw IOException("Unable to open selected core volume")

                onProgress(null)
                if (!hasMsgstore || !hasWaDb) {
                    throw InvalidArchiveFile("Core volume is missing a database")
                }

                val manifest = decodeRequired<ArchiveManifest>(manifestBytes, "Archive manifest")
                val badges = decodeRequired<ArchivedBadgeUnlocks>(badgeBytes, "Badge preferences")
                val senderColors =
                    decodeRequired<ArchivedSenderColorOverrides>(senderColorBytes, "Sender color preferences")
                validateManifest(manifest, expectedHeader)

                coroutineContext.ensureActive()
                val msgstoreDb = File(payloadDirectory, MSGSTORE_ENTRY)
                val waDb = File(payloadDirectory, WA_DB_ENTRY)
                val counts = migrateAndValidateDatabases(msgstoreDb, waDb)
                if (counts != manifest.counts) {
                    throw InvalidArchiveFile("Archive manifest counts do not match its databases")
                }

                coroutineContext.ensureActive()
                val result =
                    PreparedArchiveCore(
                        stagingRoot = stagingRoot,
                        msgstoreDb = msgstoreDb,
                        waDb = waDb,
                        stagedAvatars = stagedAvatars.takeIf { it.exists() },
                        manifest = manifest,
                        badges = badges,
                        senderColors = senderColors,
                    )
                prepared = result
                return result
            } catch (e: Exception) {
                operationFailure = e
                throw e
            } finally {
                if (prepared == null && stagingRoot.exists() && !stagingRoot.deleteRecursively()) {
                    val cleanupError = IOException("Unable to clean temporary archive import files")
                    operationFailure?.addSuppressed(cleanupError) ?: throw cleanupError
                }
            }
        }

        private fun validateManifest(
            manifest: ArchiveManifest,
            header: ArchiveHeader,
        ) {
            if (manifest.archiveId != header.archiveId.toString() ||
                manifest.formatVersion != header.formatVersion ||
                manifest.liteSchemaVersion !in 1..SUPPORTED_LITE_SCHEMA_VERSION ||
                manifest.volumes.count { it.role == ArchiveVolumeRole.CORE && it.index == 0 } != 1 ||
                manifest.counts.chats < 0 ||
                manifest.counts.messages < 0 ||
                manifest.counts.mediaFiles < 0
            ) {
                throw InvalidArchiveFile("Archive manifest does not match its core header")
            }

            val volumes = manifest.volumes
            val mediaVolumes = volumes.filter { it.role == ArchiveVolumeRole.MEDIA }
            val mediaIndices = mediaVolumes.map { it.index }
            if (volumes.any { it.fileName.isBlank() || it.bytes < 0L || (it.entries ?: 0) < 0 } ||
                mediaIndices.any { it <= 0 } ||
                mediaIndices.distinct().size != mediaIndices.size
            ) {
                throw InvalidArchiveFile("Archive manifest contains invalid media volume indexes")
            }
        }

        private fun migrateAndValidateDatabases(
            msgstoreDb: File,
            waDb: File,
        ): ArchiveCounts {
            SQLiteDatabase.openDatabase(
                msgstoreDb.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            ).use { database ->
                requireDatabaseIntegrity(database)
                LiteSchema.create(database)
                LiteSchema.ensureColumnExists(database, "message_media", "media_duration", "INTEGER")
                LiteSchema.createIndexes(database)
                checkpointWal(database)
                requireDatabaseIntegrity(database)
            }

            SQLiteDatabase.openDatabase(
                waDb.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            ).use { database ->
                requireDatabaseIntegrity(database)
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
                LiteSchema.ensureColumnExists(database, "wa_contacts", "display_name", "TEXT")
                LiteSchema.ensureColumnExists(database, "wa_contacts", "given_name", "TEXT")
                LiteSchema.ensureColumnExists(database, "wa_contacts", "number", "TEXT")
                checkpointWal(database)
                requireDatabaseIntegrity(database)
            }

            return SQLiteDatabase.openDatabase(
                msgstoreDb.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            ).use(::readArchiveCounts)
        }

        private fun requireDatabaseIntegrity(database: SQLiteDatabase) {
            val result =
                database.rawQuery("PRAGMA quick_check", null).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            if (result != "ok") {
                throw InvalidArchiveFile("Archive contains an invalid SQLite database")
            }
        }

        internal suspend fun buildMergedAvatarDirectory(
            stagingRoot: File,
            importedAvatars: File,
            overwriteExisting: Boolean,
        ): File {
            val currentAvatars = File(context.filesDir, "avatars")
            val currentAvatarsPath = currentAvatars.toPath()
            if (Files.isSymbolicLink(currentAvatarsPath) ||
                (Files.exists(currentAvatarsPath, LinkOption.NOFOLLOW_LINKS) && !currentAvatars.isDirectory)
            ) {
                throw IOException("Avatar path is not a directory")
            }
            if (!Files.exists(currentAvatarsPath, LinkOption.NOFOLLOW_LINKS) ||
                currentAvatars.listFiles()?.isEmpty() == true
            ) {
                return importedAvatars
            }

            val mergedAvatars = File(stagingRoot, "avatars-install")
            ensureDirectory(mergedAvatars)
            if (currentAvatars.isDirectory) {
                copyDirectoryContents(currentAvatars, mergedAvatars, overwriteExisting = true)
            }
            copyDirectoryContents(importedAvatars, mergedAvatars, overwriteExisting)
            return mergedAvatars
        }

        private suspend fun copyDirectoryContents(
            source: File,
            destination: File,
            overwriteExisting: Boolean,
        ) {
            val canonicalSource = source.canonicalFile
            val coroutineContext = currentCoroutineContext()
            for (sourceFile in source.walkTopDown()) {
                coroutineContext.ensureActive()
                if (sourceFile == source) continue
                val canonicalFile = sourceFile.canonicalFile
                if (!canonicalFile.path.startsWith(canonicalSource.path + File.separator)) {
                    throw IOException("Avatar entry is outside its source directory")
                }

                val relativePath = sourceFile.relativeTo(source).invariantSeparatorsPath
                val target = resolveInside(destination, relativePath)
                if (sourceFile.isDirectory) {
                    ensureDirectory(target)
                } else {
                    if (!overwriteExisting && target.exists()) continue
                    ensureDirectory(requireNotNull(target.parentFile))
                    sourceFile.inputStream().use { input ->
                        target.outputStream().use { output ->
                            copyEntry(input, output)
                        }
                    }
                }
            }
        }

        /**
         * Sostituisce i file Lite con quelli dello staging; ripristina i backup in caso di errore.
         * [afterLiteClosed] gira dopo la chiusura del Lite e prima di spostare qualsiasi file:
         * un'eccezione li' lascia il Lite attuale intatto.
         */
        internal suspend fun installCoreFiles(
            stagingRoot: File,
            msgstoreDb: File,
            waDb: File,
            avatars: File?,
            badges: ArchivedBadgeUnlocks,
            senderColors: ArchivedSenderColorOverrides,
            afterLiteClosed: () -> Unit = {},
        ) {
            val coroutineContext = currentCoroutineContext()
            val oldRootBadges = badgeUnlockStore.read(isLiteMode = false)
            val oldLiteBadges = badgeUnlockStore.read(isLiteMode = true)
            val oldSenderColors = senderColorOverrideStore.snapshot()
            val backupDirectory = File(stagingRoot, "backup")
            ensureDirectory(backupDirectory)

            val targets =
                listOf(
                    File(context.filesDir, MSGSTORE_ENTRY),
                    File(context.filesDir, WA_DB_ENTRY),
                    File(context.filesDir, "$MSGSTORE_ENTRY-wal"),
                    File(context.filesDir, "$MSGSTORE_ENTRY-shm"),
                    File(context.filesDir, "$WA_DB_ENTRY-wal"),
                    File(context.filesDir, "$WA_DB_ENTRY-shm"),
                ) + listOfNotNull(avatars?.let { File(context.filesDir, "avatars") })
            val backups = mutableListOf<Pair<File, File>>()
            val installed = mutableListOf<File>()

            try {
                coroutineContext.ensureActive()
                liteDatabase.close()
                afterLiteClosed()
                targets.forEach { target ->
                    coroutineContext.ensureActive()
                    if (!target.exists()) return@forEach
                    val backup = File(backupDirectory, target.name)
                    moveFile(target, backup)
                    backups += target to backup
                }

                coroutineContext.ensureActive()
                moveFile(msgstoreDb, File(context.filesDir, MSGSTORE_ENTRY))
                installed += File(context.filesDir, MSGSTORE_ENTRY)
                coroutineContext.ensureActive()
                moveFile(waDb, File(context.filesDir, WA_DB_ENTRY))
                installed += File(context.filesDir, WA_DB_ENTRY)
                avatars?.let {
                    coroutineContext.ensureActive()
                    moveFile(it, File(context.filesDir, "avatars"))
                    installed += File(context.filesDir, "avatars")
                }

                coroutineContext.ensureActive()
                liteDatabase.ensureIndexes()
                coroutineContext.ensureActive()
                badgeUnlockStore.replace(
                    isLiteMode = false,
                    BadgeUnlockStore.Snapshot(
                        initialized = badges.root.initialized,
                        unlockedIds = badges.root.unlockedIds,
                    ),
                )
                badgeUnlockStore.replace(
                    isLiteMode = true,
                    BadgeUnlockStore.Snapshot(
                        initialized = badges.lite.initialized,
                        unlockedIds = badges.lite.unlockedIds,
                    ),
                )
                senderColorOverrideStore.replace(senderColors.overrides)
            } catch (e: Exception) {
                try {
                    liteDatabase.close()
                } catch (rollbackError: Exception) {
                    e.addSuppressed(rollbackError)
                }
                var fileRollbackFailed = false
                installed.asReversed().forEach { target ->
                    if (target.exists() && !target.deleteRecursively()) {
                        fileRollbackFailed = true
                        e.addSuppressed(IOException("Unable to remove partially installed archive data"))
                    }
                }
                backups.asReversed().forEach { (target, backup) ->
                    if (backup.exists()) {
                        try {
                            moveFile(backup, target)
                        } catch (rollbackError: Exception) {
                            fileRollbackFailed = true
                            e.addSuppressed(rollbackError)
                        }
                    }
                }
                try {
                    badgeUnlockStore.replace(isLiteMode = false, oldRootBadges)
                } catch (rollbackError: Exception) {
                    e.addSuppressed(rollbackError)
                }
                try {
                    badgeUnlockStore.replace(isLiteMode = true, oldLiteBadges)
                } catch (rollbackError: Exception) {
                    e.addSuppressed(rollbackError)
                }
                try {
                    senderColorOverrideStore.replace(oldSenderColors)
                } catch (rollbackError: Exception) {
                    e.addSuppressed(rollbackError)
                }
                if (fileRollbackFailed) {
                    throw ArchiveRollbackException(backupDirectory, e)
                }
                throw e
            }
        }

        private suspend fun writeEntry(
            input: InputStream,
            target: File,
        ) {
            ensureDirectory(requireNotNull(target.parentFile))
            target.outputStream().use { output ->
                copyEntry(input, output)
            }
        }

        private suspend fun copyEntry(
            input: InputStream,
            output: OutputStream,
        ): Long {
            val coroutineContext = currentCoroutineContext()
            val buffer = ByteArray(BUFFER_SIZE)
            var totalBytes = 0L
            while (true) {
                coroutineContext.ensureActive()
                val bytesRead = input.read(buffer)
                if (bytesRead < 0) break
                storageGuard.requireChunkSpace(bytesRead)
                output.write(buffer, 0, bytesRead)
                totalBytes += bytesRead
            }
            return totalBytes
        }

        private suspend fun readSmallEntry(input: InputStream): ByteArray {
            val coroutineContext = currentCoroutineContext()
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(BUFFER_SIZE)
            var totalBytes = 0
            while (true) {
                coroutineContext.ensureActive()
                val bytesRead = input.read(buffer)
                if (bytesRead < 0) break
                totalBytes += bytesRead
                if (totalBytes > MAX_SMALL_ENTRY_BYTES) {
                    throw InvalidArchiveFile("Core metadata entry is too large")
                }
                output.write(buffer, 0, bytesRead)
            }
            return output.toByteArray()
        }

        private inline fun <reified T> decodeRequired(
            bytes: ByteArray?,
            label: String,
        ): T {
            if (bytes == null) {
                throw InvalidArchiveFile("$label is missing")
            }
            return try {
                archiveManifestJson.decodeFromString(bytes.toString(Charsets.UTF_8))
            } catch (e: SerializationException) {
                throw InvalidArchiveFile("$label is invalid", e)
            }
        }

        private fun normalizedEntryName(entry: java.util.zip.ZipEntry): String {
            val name = if (entry.isDirectory) entry.name.trimEnd('/') else entry.name
            if (name.isEmpty()) {
                throw InvalidArchiveFile("Core volume contains an empty entry name")
            }
            return name
        }

        private fun validateCorePath(entryName: String) {
            if (entryName.startsWith('/') ||
                '\\' in entryName ||
                '\u0000' in entryName ||
                entryName.split('/').any { it.isEmpty() || it == "." || it == ".." }
            ) {
                throw InvalidArchiveFile("Core volume contains an invalid entry path")
            }
        }

        private fun resolveInside(
            root: File,
            relativePath: String,
        ): File {
            val target = File(root, relativePath).canonicalFile
            val canonicalRoot = root.canonicalFile
            if (target == canonicalRoot || !target.path.startsWith(canonicalRoot.path + File.separator)) {
                throw InvalidArchiveFile("Core entry escapes its staging directory")
            }
            return target
        }

        private fun ensureDirectory(directory: File) {
            if (!directory.exists() && !directory.mkdirs()) {
                throw IOException("Unable to create archive import directory")
            }
            if (!directory.isDirectory) {
                throw IOException("Archive import path is not a directory")
            }
        }

        private fun moveFile(
            source: File,
            target: File,
        ) {
            try {
                Os.rename(source.absolutePath, target.absolutePath)
            } catch (e: ErrnoException) {
                throw IOException("Unable to install archive core file", e)
            }
        }

        private fun requireMatchingHeader(
            volume: ArchiveVolumeDocument,
            actual: ArchiveHeader,
        ) {
            val expected = volume.header
            if (actual.role != expected.role ||
                actual.volumeIndex != expected.volumeIndex ||
                actual.archiveId != expected.archiveId ||
                actual.formatVersion != expected.formatVersion ||
                actual.encrypted != expected.encrypted
            ) {
                throw InvalidArchiveFile("Archive header changed after selection")
            }
        }

        private companion object {
            const val MANIFEST_ENTRY = "manifest.json"
            const val MSGSTORE_ENTRY = "lite_msgstore.db"
            const val WA_DB_ENTRY = "lite_wa.db"
            const val BADGES_ENTRY = "prefs/badge_unlocks.json"
            const val SENDER_COLORS_ENTRY = "prefs/sender_colors.json"
            const val AVATARS_PREFIX = "avatars/"
            const val SUPPORTED_LITE_SCHEMA_VERSION = 1
            const val MAX_SMALL_ENTRY_BYTES = 2 * 1024 * 1024
            const val MAX_CORE_ENTRIES = 50_000
            const val BUFFER_SIZE = 256 * 1024
        }
    }
