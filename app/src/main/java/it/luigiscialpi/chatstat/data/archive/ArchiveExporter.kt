package it.luigiscialpi.chatstat.data.archive

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import it.luigiscialpi.chatstat.BuildConfig
import it.luigiscialpi.chatstat.data.db.model.MediaTable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.SecureRandom
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Converted databases waiting to be written. Closing it deletes the temporary copies. */
class PreparedCoreArchive(
    val header: ArchiveHeader,
    val manifest: ArchiveManifest,
    val snapshot: ArchiveCoreSnapshot,
    private val workDirectory: File,
) : Closeable {
    override fun close() {
        workDirectory.deleteRecursively()
    }
}

data class ArchiveCoreExportResult(
    val manifest: ArchiveManifest,
    val transfer: PcArchiveTransferResult,
)

class ArchiveExportSpaceException(
    val onReceiver: Boolean,
    val requiredBytes: Long,
    val availableBytes: Long,
) : IOException(
        "Not enough free space on the ${if (onReceiver) "PC" else "phone"}: " +
            "required $requiredBytes bytes, available $availableBytes",
    )

class RootFastReadUnavailableException :
    IOException("Root fast-read service is unavailable; copying one file at a time would be too slow")

/**
 * Core-only export (databases, avatars, preferences) to the desktop receiver.
 * Media volumes are not generated yet.
 *
 * The Root source database must not be in use while it is converted: the converter
 * checkpoints its WAL and fails if another connection keeps it busy.
 */
@Singleton
class ArchiveExporter
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val rootToLiteConverter: RootToLiteConverter,
        private val liteCoreExporter: LiteCoreExporter,
        private val coreBuilder: ArchiveCoreBuilder,
        private val streamFactory: ArchiveStreamFactory,
    ) {
        private val random = SecureRandom()

        suspend fun exportFullArchive(
            target: ArchiveExportTarget,
            job: ArchiveExportJob,
            plan: ArchiveMediaPlan,
            mediaPacker: MediaPacker,
            jobStore: ArchiveJobStore,
            passphrase: CharArray? = null,
            onProgress: (ArchiveExportProgress) -> Unit = {},
        ): ArchiveFullExportResult =
            withContext(Dispatchers.IO) {
                val archiveId =
                    try {
                        UUID.fromString(job.archiveId)
                    } catch (e: IllegalArgumentException) {
                        throw IOException("Archive export job ID is invalid", e)
                    }
                if (job.encrypted && (passphrase == null || passphrase.isEmpty())) {
                    throw ArchiveDecryptionException("Archive passphrase is required")
                }

                if (target.onPhone) {
                    val space = phoneExportSpace(target, job, plan)
                    if (!space.fits) {
                        throw ArchiveExportSpaceException(false, space.requiredBytes, space.availableBytes)
                    }
                } else {
                    val receiverFreeBytes = target.availableBytes()
                    val requiredBytes = plan.totalBytes + sourceBytes(job.source) * 2 + PHONE_RESERVE_BYTES
                    if (receiverFreeBytes < requiredBytes) {
                        throw ArchiveExportSpaceException(true, requiredBytes, receiverFreeBytes)
                    }
                    requirePhoneSpace(sourceBytes(job.source))
                }
                if (job.source == ArchiveSource.ROOT &&
                    plan.entries.size >= FAST_READ_REQUIRED_MIN_FILES &&
                    !mediaPacker.isFastReadAvailable()
                ) {
                    throw RootFastReadUnavailableException()
                }
                jobStore.updateStatus(job.archiveId, ArchiveExportJobStatus.RUNNING)

                if (plan.volumeCount > 0) {
                    onProgress(
                        ArchiveExportProgress(
                            stage = ArchiveExportStage.MEDIA,
                            percent = null,
                            volumeIndex = 1,
                            totalVolumes = plan.volumeCount,
                        ),
                    )
                }

                (1..plan.volumeCount).forEach { volumeIndex ->
                    currentCoroutineContext().ensureActive()
                    val currentJob = jobStore.load(job.archiveId)
                    val written =
                        currentJob.completedVolumes.firstOrNull {
                            it.role == ArchiveVolumeRole.MEDIA && it.index == volumeIndex
                        }
                    if (written != null && target.hasVolume(written.fileName, written.bytes)) {
                        return@forEach
                    }

                    val entries = plan.entries.filter { it.volumeIndex == volumeIndex }
                    val receiverFreeBeforeVolume = target.availableBytes()
                    val estimatedVolumeBytes = entries.sumOf { it.sizeBytes } + 1024L
                    if (receiverFreeBeforeVolume < estimatedVolumeBytes) {
                        throw ArchiveExportSpaceException(!target.onPhone, estimatedVolumeBytes, receiverFreeBeforeVolume)
                    }

                    val header = buildVolumeHeader(ArchiveVolumeRole.MEDIA, volumeIndex, archiveId, job.encrypted)
                    lateinit var packResult: MediaVolumePackResult
                    val transfer =
                        target.sendVolume(
                            header,
                            onProgress = { bytes ->
                                onProgress(
                                    ArchiveExportProgress(
                                        stage = ArchiveExportStage.MEDIA,
                                        percent =
                                            (bytes.toFloat() / estimatedVolumeBytes.toFloat())
                                                .coerceIn(0f, 1f),
                                        volumeIndex = volumeIndex,
                                        totalVolumes = plan.volumeCount,
                                    ),
                                )
                            },
                        ) { output ->
                            packResult =
                                mediaPacker.writeVolume(
                                    output = output,
                                    header = header,
                                    source = job.source,
                                    entries = entries,
                                    passphrase = passphrase,
                                )
                        }

                    jobStore.recordVolume(
                        job.archiveId,
                        ArchiveCompletedVolume(
                            role = ArchiveVolumeRole.MEDIA,
                            index = volumeIndex,
                            fileName = archiveVolumeFileName(archiveId, ArchiveVolumeRole.MEDIA, volumeIndex),
                            bytes = transfer.bytesSent,
                            entries = packResult.packedEntries.size,
                            sha256 = transfer.sha256,
                            duplicate = transfer.duplicate,
                            packedEntryNames = packResult.packedEntries,
                        ),
                    )
                    onProgress(
                        ArchiveExportProgress(
                            stage = ArchiveExportStage.MEDIA,
                            percent = (volumeIndex.toFloat() / plan.volumeCount.coerceAtLeast(1)),
                            volumeIndex = volumeIndex,
                            totalVolumes = plan.volumeCount,
                        ),
                    )
                }

                currentCoroutineContext().ensureActive()
                val currentJob = jobStore.load(job.archiveId)
                val packedNames =
                    currentJob.completedVolumes
                        .filter { it.role == ArchiveVolumeRole.MEDIA }
                        .flatMap { it.packedEntryNames }
                        .toSet()
                val coreDirectory = jobStore.coreSnapshotDirectory(job.archiveId)
                val snapshot =
                    if (currentJob.corePrepared &&
                        File(coreDirectory, "lite_msgstore.db").isFile &&
                        File(coreDirectory, "lite_wa.db").isFile
                    ) {
                        loadCoreSnapshot(coreDirectory)
                    } else {
                        onProgress(
                            ArchiveExportProgress(
                                stage = ArchiveExportStage.CORE_PREPARATION,
                                percent = null,
                                volumeIndex = 0,
                                totalVolumes = plan.volumeCount,
                            ),
                        )
                        val preparationStartedMs = SystemClock.elapsedRealtime()
                        if (coreDirectory.exists() && !coreDirectory.deleteRecursively()) {
                            throw IOException("Unable to reset archive core snapshot")
                        }
                        if (!coreDirectory.mkdirs()) {
                            throw IOException("Unable to create archive core snapshot")
                        }
                        val partialSelection = job.coreScope == ArchiveScope.CHATS
                        val snapshot =
                            createSnapshot(
                                job.source,
                                coreDirectory,
                                job.createdAtMs,
                                selectedChatIds = job.selectedChatIds.toSet().takeIf { partialSelection },
                            )
                        rewriteMediaPaths(snapshot.msgstoreDb, plan, packedNames, archiveId)
                        SQLiteDatabase.openDatabase(
                            snapshot.msgstoreDb.absolutePath,
                            null,
                            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                        ).use(::readArchiveCounts)
                            .let {
                                snapshot.copy(counts = it)
                            }.also {
                                jobStore.markCorePrepared(job.archiveId)
                                Log.i(TAG, "core_preparation_ms=${SystemClock.elapsedRealtime() - preparationStartedMs}")
                            }
                    }

                val mediaVolumes =
                    currentJob.completedVolumes
                        .filter { it.role == ArchiveVolumeRole.MEDIA }
                        .sortedBy { it.index }
                        .map {
                            ArchiveVolumeInfo(
                                role = ArchiveVolumeRole.MEDIA,
                                index = it.index,
                                fileName = it.fileName,
                                bytes = it.bytes,
                                entries = it.entries,
                            )
                        }
                val warnings =
                    (
                        snapshot.warnings +
                            if (jobStore.load(job.archiveId).missingMediaCount > 0) {
                                listOf("Media files missing or unreadable: ${jobStore.load(job.archiveId).missingMediaCount}")
                            } else {
                                emptyList()
                            }
                    ).distinct()
                val manifest =
                    createManifest(
                        archiveId = archiveId,
                        createdAtMs = job.createdAtMs,
                        source = job.source,
                        snapshot = snapshot,
                        mediaVolumes = mediaVolumes,
                        warnings = warnings,
                        scope = job.coreScope,
                    )
                val prepared =
                    PreparedCoreArchive(
                        header = buildVolumeHeader(ArchiveVolumeRole.CORE, 0, archiveId, job.encrypted),
                        manifest = manifest,
                        snapshot = snapshot,
                        workDirectory = coreDirectory,
                    )

                currentCoroutineContext().ensureActive()
                onProgress(
                    ArchiveExportProgress(
                        stage = ArchiveExportStage.CORE,
                        percent = null,
                        volumeIndex = 0,
                        totalVolumes = plan.volumeCount,
                    ),
                )

                val writtenCore =
                    jobStore.load(job.archiveId).completedVolumes.firstOrNull {
                        it.role == ArchiveVolumeRole.CORE && it.index == 0
                    }
                val coreAlreadyCompleted =
                    writtenCore != null && target.hasVolume(writtenCore.fileName, writtenCore.bytes)
                val coreTransfer =
                    if (!coreAlreadyCompleted) {
                        val receiverFreeBeforeCore = target.availableBytes()
                        val estimatedCoreBytes = snapshot.msgstoreDb.length() + snapshot.waDb.length() + 1024L
                        if (receiverFreeBeforeCore < estimatedCoreBytes) {
                            throw ArchiveExportSpaceException(!target.onPhone, estimatedCoreBytes, receiverFreeBeforeCore)
                        }
                        try {
                            target.sendVolume(
                                prepared.header,
                                onProgress = { bytes ->
                                    onProgress(
                                        ArchiveExportProgress(
                                            stage = ArchiveExportStage.CORE,
                                            percent = null,
                                            volumeIndex = 0,
                                            totalVolumes = plan.volumeCount,
                                        ),
                                    )
                                },
                            ) { output ->
                                writeCore(prepared, output, passphrase)
                            }
                        } catch (e: PcReceiverRejectedException) {
                            if (e.statusCode == 409) {
                                val existingHash = e.existingSha256
                                if (existingHash != null) {
                                    Log.w(TAG, "core_conflict_existing_sha256=$existingHash")
                                } else {
                                    Log.w(TAG, "core_conflict_unverified_sha256")
                                }
                                PcArchiveTransferResult(
                                    archiveId = archiveId,
                                    role = ArchiveVolumeRole.CORE,
                                    volumeIndex = 0,
                                    bytesSent = 0L,
                                    sha256 = existingHash ?: "",
                                    duplicate = true,
                                )
                            } else {
                                throw e
                            }
                        }
                    } else {
                        currentJob.completedVolumes.first {
                            it.role == ArchiveVolumeRole.CORE && it.index == 0
                        }.let {
                            PcArchiveTransferResult(
                                archiveId = archiveId,
                                role = ArchiveVolumeRole.CORE,
                                volumeIndex = 0,
                                bytesSent = it.bytes,
                                sha256 = it.sha256,
                                duplicate = true,
                            )
                        }
                    }

                jobStore.recordVolume(
                    job.archiveId,
                    ArchiveCompletedVolume(
                        role = ArchiveVolumeRole.CORE,
                        index = 0,
                        fileName = archiveVolumeFileName(archiveId, ArchiveVolumeRole.CORE, 0),
                        bytes = coreTransfer.bytesSent,
                        entries = 0,
                        sha256 = coreTransfer.sha256,
                        duplicate = coreTransfer.duplicate,
                    ),
                )
                jobStore.markCompleted(job.archiveId)
                onProgress(
                    ArchiveExportProgress(
                        stage = ArchiveExportStage.COMPLETE,
                        percent = 1f,
                        totalVolumes = plan.volumeCount,
                    ),
                )

                ArchiveFullExportResult(
                    archiveId = archiveId,
                    manifest = manifest,
                    volumes = jobStore.load(job.archiveId).completedVolumes,
                    toPhone = target.onPhone,
                )
            }

        /** Space an export to a phone folder still needs; volumes already there are not counted. */
        suspend fun phoneExportSpace(
            target: ArchiveExportTarget,
            job: ArchiveExportJob,
            plan: ArchiveMediaPlan,
        ): PhoneExportSpace =
            withContext(Dispatchers.IO) {
                val written = job.completedVolumes.filter { target.hasVolume(it.fileName, it.bytes) }
                val writtenMedia =
                    written
                        .filter { it.role == ArchiveVolumeRole.MEDIA }
                        .map { it.index }
                        .toSet()
                val databaseBytes = sourceBytes(job.source)
                resolvePhoneExportSpace(
                    pendingEntries = plan.entries.filterNot { it.volumeIndex in writtenMedia },
                    coreBytes =
                        if (written.any { it.role == ArchiveVolumeRole.CORE }) {
                            0L
                        } else {
                            databaseBytes + avatarBytes()
                        },
                    workingBytes = databaseBytes * 2,
                    destinationFreeBytes = target.availableBytes(),
                    internalFreeBytes = StatFs(context.filesDir.absolutePath).availableBytes,
                    sharesInternalStorage = target.sharesInternalStorage,
                )
            }

        private fun avatarBytes(): Long =
            File(context.filesDir, "avatars")
                .walkTopDown()
                .filter(File::isFile)
                .sumOf { it.length() }

        suspend fun sendCoreToPc(
            session: PcArchiveTransferClient.Session,
            source: ArchiveSource,
            passphrase: CharArray? = null,
            onProgress: (Long) -> Unit = {},
        ): ArchiveCoreExportResult {
            // Fail on a wrong code or a full PC before the long database conversion.
            val receiverFreeBytes = session.checkReady()
            val requiredBytes = sourceBytes(source)
            if (receiverFreeBytes < requiredBytes) {
                throw ArchiveExportSpaceException(true, requiredBytes, receiverFreeBytes)
            }

            return prepareCore(source, encrypted = passphrase != null).use { core ->
                val transfer =
                    session.sendVolume(core.header, onProgress) { output ->
                        writeCore(core, output, passphrase)
                    }
                ArchiveCoreExportResult(core.manifest, transfer)
            }
        }

        suspend fun prepareCore(
            source: ArchiveSource,
            encrypted: Boolean = false,
        ): PreparedCoreArchive =
            withContext(Dispatchers.IO) {
                requirePhoneSpace(sourceBytes(source))

                val archiveId = UUID.randomUUID()
                val createdAtMs = System.currentTimeMillis()
                val workDirectory = File(context.cacheDir, "$WORK_DIRECTORY_PREFIX$archiveId")
                try {
                    val snapshot = createSnapshot(source, workDirectory, createdAtMs)
                    PreparedCoreArchive(
                        header = buildVolumeHeader(ArchiveVolumeRole.CORE, 0, archiveId, encrypted),
                        manifest = createManifest(archiveId, createdAtMs, source, snapshot),
                        snapshot = snapshot,
                        workDirectory = workDirectory,
                    )
                } catch (e: Exception) {
                    workDirectory.deleteRecursively()
                    throw e
                }
            }

        /** Writes the complete `.chatstat` core volume and closes [output]'s ZIP layer. */
        suspend fun writeCore(
            core: PreparedCoreArchive,
            output: OutputStream,
            passphrase: CharArray? = null,
        ) {
            coreBuilder.write(
                output = output,
                header = core.header,
                manifest = core.manifest,
                snapshot = core.snapshot,
                passphrase = passphrase,
                streamFactory = streamFactory,
            )
        }

        private fun buildVolumeHeader(
            role: ArchiveVolumeRole,
            volumeIndex: Int,
            archiveId: UUID,
            encrypted: Boolean,
        ): ArchiveHeader =
            if (encrypted) {
                val salt = ByteArray(ArchiveHeader.SALT_SIZE_BYTES).also(random::nextBytes)
                ArchiveHeader(
                    role = role,
                    volumeIndex = volumeIndex,
                    archiveId = archiveId,
                    encrypted = true,
                    kdfId = ArchiveHeader.PBKDF2_HMAC_SHA256,
                    iterations = ArchiveHeader.MIN_PBKDF2_ITERATIONS,
                    salt = salt,
                )
            } else {
                ArchiveHeader(role = role, volumeIndex = volumeIndex, archiveId = archiveId)
            }

        private suspend fun createSnapshot(
            source: ArchiveSource,
            workDirectory: File,
            createdAtMs: Long,
            selectedChatIds: Set<Long>? = null,
        ): ArchiveCoreSnapshot =
            when (source) {
                ArchiveSource.ROOT ->
                    rootToLiteConverter.convert(
                        sourceMsgstoreDb = File(context.filesDir, ROOT_MSGSTORE),
                        sourceWaDb = File(context.filesDir, ROOT_WA_DB).takeIf { it.isFile && it.length() > 0L },
                        outputDirectory = workDirectory,
                        exportTimestampMs = createdAtMs,
                        selectedChatIds = selectedChatIds,
                    )
                ArchiveSource.LITE -> liteCoreExporter.export(workDirectory, selectedChatIds)
            }

        private fun createManifest(
            archiveId: UUID,
            createdAtMs: Long,
            source: ArchiveSource,
            snapshot: ArchiveCoreSnapshot,
            mediaVolumes: List<ArchiveVolumeInfo> = emptyList(),
            warnings: List<String>? = null,
            scope: ArchiveScope = ArchiveScope.ALL,
        ): ArchiveManifest {
            val volumeInfos =
                buildList {
                    add(
                        ArchiveVolumeInfo(
                            role = ArchiveVolumeRole.CORE,
                            index = 0,
                            fileName = archiveVolumeFileName(archiveId, ArchiveVolumeRole.CORE, 0),
                            bytes = 0L,
                        ),
                    )
                    addAll(mediaVolumes)
                }
            return ArchiveManifest(
                formatVersion = ArchiveHeader.CURRENT_FORMAT_VERSION,
                archiveId = archiveId.toString(),
                createdAtMs = createdAtMs,
                appVersionName = BuildConfig.VERSION_NAME,
                appVersionCode = BuildConfig.VERSION_CODE,
                source = source,
                liteSchemaVersion = LITE_SCHEMA_VERSION,
                counts = snapshot.counts,
                volumes = volumeInfos,
                warnings =
                    (
                        warnings
                            ?: (snapshot.warnings + WARNING_MEDIA_NOT_INCLUDED).distinct()
                    ).distinct(),
                scope = scope,
                importKeys = if (scope == ArchiveScope.CHATS) readImportKeys(snapshot.msgstoreDb) else emptyList(),
            )
        }

        private fun readImportKeys(msgstoreDb: File): List<String> =
            SQLiteDatabase.openDatabase(
                msgstoreDb.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            ).use { database ->
                database.rawQuery(
                    "SELECT DISTINCT import_key FROM chat WHERE import_key IS NOT NULL AND import_key != '' ORDER BY import_key",
                    null,
                ).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add(cursor.getString(0))
                    }
                }
            }

        private fun loadCoreSnapshot(directory: File): ArchiveCoreSnapshot {
            val msgstoreDb = File(directory, "lite_msgstore.db")
            val waDb = File(directory, "lite_wa.db")
            requireDatabaseFile(msgstoreDb)
            requireDatabaseFile(waDb)
            val counts =
                SQLiteDatabase.openDatabase(
                    msgstoreDb.absolutePath,
                    null,
                    SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                ).use(::readArchiveCounts)
            return ArchiveCoreSnapshot(
                msgstoreDb = msgstoreDb,
                waDb = waDb,
                counts = counts,
            )
        }

        private fun rewriteMediaPaths(
            msgstoreDb: File,
            plan: ArchiveMediaPlan,
            packedEntryNames: Set<String>,
            archiveId: UUID,
        ) {
            if (!msgstoreDb.isFile) throw IOException("Archive core snapshot database is missing")

            SQLiteDatabase.openDatabase(
                msgstoreDb.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            ).use { database ->
                database.beginTransaction()
                try {
                    val messageMediaExists = tableExists(database, "message_media")
                    val addonMediaExists = tableExists(database, "addon_message_media")
                    val addonHasId =
                        addonMediaExists && tableColumns(database, "addon_message_media").contains("_id")

                    plan.entries.forEach { entry ->
                        val localPath =
                            if (entry.entryName in packedEntryNames) {
                                ArchivePaths.localPathFor(archiveId, entry.volumeIndex, entry.entryName)
                            } else {
                                ""
                            }
                        entry.references.forEach { reference ->
                            when (reference.mediaTable) {
                                MediaTable.MESSAGE_MEDIA -> {
                                    if (messageMediaExists) {
                                        compileUpdate(
                                            database,
                                            "UPDATE message_media SET file_path = ? WHERE message_row_id = ?",
                                            localPath,
                                            reference.messageRowId,
                                        )
                                    }
                                }

                                MediaTable.ADDON_MESSAGE_MEDIA -> {
                                    if (addonMediaExists) {
                                        val updated =
                                            if (addonHasId && reference.mediaRowId > 0L) {
                                                compileUpdate(
                                                    database,
                                                    "UPDATE addon_message_media SET file_path = ? WHERE _id = ?",
                                                    localPath,
                                                    reference.mediaRowId,
                                                )
                                            } else {
                                                compileUpdate(
                                                    database,
                                                    "UPDATE addon_message_media SET file_path = ? WHERE rowid = ?",
                                                    localPath,
                                                    reference.mediaRowId,
                                                )
                                            }
                                        if (updated == 0) {
                                            compileUpdate(
                                                database,
                                                "UPDATE addon_message_media SET file_path = ? " +
                                                    "WHERE message_row_id = ? AND chat_row_id = ?",
                                                localPath,
                                                reference.messageRowId,
                                                reference.chatRowId,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    // Media fuori selezione o non impacchettati: path originali non esistono sul
                    // dispositivo di destinazione e genererebbero placeholder. Li azzeriamo.
                    val (physicalPrefix, zipPrefix) = ArchivePaths.localPathPrefixes(archiveId)
                    listOfNotNull(
                        "message_media".takeIf { messageMediaExists },
                        "addon_message_media".takeIf { addonMediaExists },
                    ).forEach { table ->
                        database.compileStatement(
                            "UPDATE $table SET file_path = '' " +
                                "WHERE file_path IS NOT NULL AND file_path != '' " +
                                "AND substr(file_path, 1, length(?1)) != ?1 " +
                                "AND substr(file_path, 1, length(?2)) != ?2",
                        ).use { statement ->
                            statement.bindString(1, physicalPrefix)
                            statement.bindString(2, zipPrefix)
                            statement.executeUpdateDelete()
                        }
                    }
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
                checkpointWal(database)
            }
        }

        private fun compileUpdate(
            database: SQLiteDatabase,
            sql: String,
            stringValue: String,
            vararg numericValues: Long,
        ): Int {
            val statement = database.compileStatement(sql)
            return try {
                statement.bindString(1, stringValue)
                numericValues.forEachIndexed { index, value ->
                    statement.bindLong(index + 2, value)
                }
                statement.executeUpdateDelete()
            } finally {
                statement.close()
            }
        }

        private fun tableExists(
            database: SQLiteDatabase,
            tableName: String,
        ): Boolean =
            database.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
                arrayOf(tableName),
            ).use { it.moveToFirst() }

        private fun tableColumns(
            database: SQLiteDatabase,
            tableName: String,
        ): Set<String> =
            database.rawQuery("PRAGMA table_info($tableName)", null).use { cursor ->
                val nameIndex = cursor.getColumnIndex("name")
                buildSet {
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) add(cursor.getString(nameIndex))
                    }
                }
            }

        private fun requireDatabaseFile(file: File) {
            if (!file.isFile || file.length() == 0L) {
                throw IOException("Archive core snapshot database is missing or empty")
            }
        }

        private fun sourceBytes(source: ArchiveSource): Long {
            val names =
                when (source) {
                    ArchiveSource.ROOT -> listOf(ROOT_MSGSTORE, ROOT_WA_DB)
                    ArchiveSource.LITE -> listOf(LITE_MSGSTORE, LITE_WA_DB)
                }
            return names.sumOf { name ->
                File(context.filesDir, name).length() + File(context.filesDir, "$name-wal").length()
            }
        }

        /** The converted copy plus the temporary file used by VACUUM. */
        private fun requirePhoneSpace(sourceBytes: Long) {
            val requiredBytes = sourceBytes * 2 + PHONE_RESERVE_BYTES
            val availableBytes = StatFs(context.cacheDir.absolutePath).availableBytes
            if (availableBytes < requiredBytes) {
                throw ArchiveExportSpaceException(false, requiredBytes, availableBytes)
            }
        }

        private companion object {
            const val TAG = "ArchiveExporter"
            const val ROOT_MSGSTORE = "msgstore.db"
            const val ROOT_WA_DB = "wa.db"
            const val LITE_MSGSTORE = "lite_msgstore.db"
            const val LITE_WA_DB = "lite_wa.db"
            const val WORK_DIRECTORY_PREFIX = "archive-export-"
            const val LITE_SCHEMA_VERSION = 1
            const val PHONE_RESERVE_BYTES = 32L * 1024L * 1024L
            const val FAST_READ_REQUIRED_MIN_FILES = 100
            const val WARNING_MEDIA_NOT_INCLUDED = "Media files are not included in this archive"
        }
    }
