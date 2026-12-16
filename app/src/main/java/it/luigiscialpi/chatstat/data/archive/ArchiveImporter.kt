package it.luigiscialpi.chatstat.data.archive

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import android.system.Os
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import it.luigiscialpi.chatstat.data.lite.LiteDatabase
import it.luigiscialpi.chatstat.data.repository.AnalyticsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ArchiveImporter
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val coreInstaller: ArchiveCoreInstaller,
        private val additiveImporter: ArchiveAdditiveImporter,
        private val mediaInstaller: ArchiveMediaInstaller,
        private val liteDatabase: LiteDatabase,
        private val analyticsRepository: AnalyticsRepository,
        private val pcArchiveTransferClient: PcArchiveTransferClient,
    ) {
        private val mediaCleaner = ArchiveMediaCleaner(liteDatabase)

        suspend fun scan(uris: List<Uri>): List<ArchiveImportGroup> =
            withContext(Dispatchers.IO) {
                if (uris.isEmpty()) return@withContext emptyList()

                val coroutineContext = currentCoroutineContext()
                val documents =
                    uris.map { uri ->
                        coroutineContext.ensureActive()
                        val display = readDocumentMetadata(context.contentResolver, uri)
                        val header =
                            context.contentResolver.openInputStream(uri)?.use(ArchiveHeader::readFrom)
                                ?: throw IOException("Unable to open selected archive file")
                        ArchiveVolumeDocument(
                            source = ArchiveVolumeSource.Saf(uri),
                            displayName = display.first,
                            header = header,
                            sizeBytes = display.second,
                        )
                    }

                groupDocuments(documents)
            }

        suspend fun scanPc(
            port: Int,
            pairingCode: String,
        ): List<ArchiveImportGroup> =
            withContext(Dispatchers.IO) {
                val coroutineContext = currentCoroutineContext()
                try {
                    pcArchiveTransferClient.openSession(port, pairingCode).use { session ->
                        session.checkReady()
                        val volumes =
                            try {
                                session.listVolumes()
                            } catch (e: SerializationException) {
                                throw InvalidArchiveFile("PC receiver returned an invalid volume list", e)
                            }
                        val documents =
                            volumes.map { volume ->
                                coroutineContext.ensureActive()
                                val header = session.readVolumeHeader(volume)
                                ArchiveVolumeDocument(
                                    source =
                                        ArchiveVolumeSource.Pc(
                                            port = port,
                                            pairingCode = pairingCode,
                                            volume = volume,
                                        ),
                                    displayName = volume.fileName,
                                    header = header,
                                    sizeBytes = volume.sizeBytes,
                                )
                            }
                        groupDocuments(documents)
                    }
                } catch (e: PcReceiverProtocolException) {
                    throw e
                } catch (e: PcReceiverRejectedException) {
                    throw e
                } catch (e: PcArchiveChecksumException) {
                    throw e
                } catch (e: UnsupportedArchiveVersion) {
                    throw e
                } catch (e: InvalidArchiveFile) {
                    throw e
                } catch (e: IOException) {
                    throw PcArchiveConnectionException(e)
                }
            }

        suspend fun importGroup(
            group: ArchiveImportGroup,
            replaceExistingLite: Boolean,
            passphrase: CharArray? = null,
            resolveChatDecisions: ArchiveChatDecisionResolver? = null,
            selectionResolver: ArchiveImportSelectionResolver? = null,
            ownerSelectionResolver: ArchiveImportOwnerSelectionResolver? = null,
            onProgress: (ArchiveImportProgress) -> Unit = {},
        ): ArchiveImportResult =
            withContext(Dispatchers.IO) {
                val coroutineContext = currentCoroutineContext()
                validateGroup(group.archiveId, group.volumes)
                if (selectionResolver != null) {
                    require(!replaceExistingLite) { "Selective import is only supported in additive mode" }
                    require(group.core != null) { "Selective import requires the core archive volume" }
                }
                if (group.volumes.any { it.header.encrypted } &&
                    (passphrase == null || passphrase.isEmpty())
                ) {
                    throw ArchiveDecryptionException("Archive passphrase is required")
                }

                val core = group.core
                val mediaVolumes = group.mediaVolumes
                val totalVolumes = group.volumes.size
                val archiveMediaRoot = File(File(context.filesDir, "lite_media"), "lite_archive_${group.archiveId}")
                val archiveRootExistedBefore = archiveMediaRoot.exists()
                val installedMediaFiles = mutableListOf<File>()
                val replacedMediaFiles = mutableListOf<ReplacedMediaFile>()
                var preparedReplaceCore: PreparedArchiveCore? = null
                var preparedAdditive: PreparedAdditiveImport? = null
                var coreImported = false
                var dataChanged = false
                var committed = false
                var importNotified = false
                var operationFailure: Exception? = null
                var manifest: ArchiveManifest? = null

                fun publishVolumeProgress(
                    volume: ArchiveVolumeDocument,
                    stage: ArchiveImportStage,
                    percent: Float?,
                ) {
                    onProgress(
                        ArchiveImportProgress(
                            percent = percent,
                            stage = stage,
                            currentVolumeIndex = volume.header.volumeIndex,
                            totalVolumes = totalVolumes,
                        ),
                    )
                }

                try {
                    core?.let { volume ->
                        coroutineContext.ensureActive()
                        publishVolumeProgress(
                            volume,
                            ArchiveImportStage.CORE,
                            if (volume.sizeBytes != null && volume.sizeBytes > 0L) 0f else null,
                        )
                        // Prepara e valida il core prima dei media, ma applica sul Lite vivo solo alla fine
                        // cosi' un'interruzione durante i media non lascia modifiche parziali al database.
                        manifest =
                            if (replaceExistingLite) {
                                val prepared =
                                    coreInstaller.prepareCore(volume, passphrase) { percent ->
                                        publishVolumeProgress(volume, ArchiveImportStage.CORE, percent)
                                    }
                                if (prepared.manifest.scope == ArchiveScope.CHATS) {
                                    coreInstaller.discardPrepared(prepared)
                                    throw IOException("A partial archive cannot replace the whole Lite database")
                                }
                                preparedReplaceCore = prepared
                                prepared.manifest
                            } else {
                                val prepared =
                                    additiveImporter.prepareWithDecisions(
                                        volume = volume,
                                        passphrase = passphrase,
                                        resolver = resolveChatDecisions,
                                        selectionResolver = selectionResolver,
                                        ownerSelectionResolver = ownerSelectionResolver,
                                        hasMediaVolumes = mediaVolumes.isNotEmpty(),
                                    ) { percent ->
                                        publishVolumeProgress(volume, ArchiveImportStage.CORE, percent)
                                    }
                                preparedAdditive = prepared
                                prepared.plan.prepared.manifest
                            }
                    }

                    val expectedMediaIndices =
                        manifest?.volumes
                            ?.filter { it.role == ArchiveVolumeRole.MEDIA }
                            ?.map { it.index }
                    if (expectedMediaIndices != null &&
                        mediaVolumes.any { it.header.volumeIndex !in expectedMediaIndices }
                    ) {
                        throw InvalidArchiveFile("Selected media volume is not listed in the core manifest")
                    }

                    val mediaFilter = preparedAdditive?.mediaFilter
                    val importedMediaIndices = mutableListOf<Int>()
                    val skippedMediaIndices = mutableListOf<Int>()
                    mediaVolumes.forEach { volume ->
                        coroutineContext.ensureActive()
                        if (mediaFilter != null && mediaFilter.allowedEntryNames.isEmpty()) {
                            skippedMediaIndices += volume.header.volumeIndex
                            return@forEach
                        }
                        publishVolumeProgress(
                            volume,
                            ArchiveImportStage.MEDIA,
                            if (volume.sizeBytes != null && volume.sizeBytes > 0L) 0f else null,
                        )
                        val mediaResult =
                            mediaInstaller.importVolumeWithBackup(
                                volume = volume,
                                passphrase = passphrase,
                                allowedEntryNames = mediaFilter?.allowedEntryNames,
                                expectedBytes = mediaFilter?.estimatedBytes,
                            ) { percent ->
                                publishVolumeProgress(volume, ArchiveImportStage.MEDIA, percent)
                            }
                        installedMediaFiles += mediaResult.createdFiles
                        replacedMediaFiles += mediaResult.replacedFiles
                        importedMediaIndices += volume.header.volumeIndex
                    }

                    coroutineContext.ensureActive()
                    core?.let { volume ->
                        publishVolumeProgress(volume, ArchiveImportStage.CORE, null)
                        val replaceCore = preparedReplaceCore
                        val additive = preparedAdditive
                        if (replaceCore != null) {
                            preparedReplaceCore = null
                            manifest = coreInstaller.commitPreparedCore(replaceCore)
                            coreImported = true
                            dataChanged = true
                        } else if (additive != null) {
                            preparedAdditive = null
                            manifest = additiveImporter.commitPrepared(additive)
                            coreImported = true
                            dataChanged = true
                        }
                    }
                    if (importedMediaIndices.isNotEmpty()) {
                        dataChanged = true
                    }
                    committed = true

                    // Dopo un core importato, libera i media di archivi che nessuna chat referenzia piu'
                    // (ad esempio dopo Sostituisci). L'archivio di questo job non viene mai toccato.
                    val cleanup =
                        if (coreImported) {
                            try {
                                mediaCleaner.cleanup(excludeArchiveId = group.archiveId)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w(TAG, "media_cleanup_failed", e)
                                ArchiveMediaCleanupResult.NONE
                            }
                        } else {
                            ArchiveMediaCleanupResult.NONE
                        }
                    val liteModeReady = coreImported || liteDatabase.hasChatData()
                    if (dataChanged && liteModeReady) {
                        analyticsRepository.notifyLiteImportDone()
                        importNotified = true
                    }

                    onProgress(
                        ArchiveImportProgress(
                            percent = 1f,
                            stage = ArchiveImportStage.COMPLETE,
                            totalVolumes = totalVolumes,
                        ),
                    )

                    ArchiveImportResult(
                        archiveId = group.archiveId,
                        coreImported = coreImported,
                        importedMediaVolumeIndices = importedMediaIndices,
                        missingMediaVolumeIndices =
                            manifest?.missingMediaVolumeIndices(importedMediaIndices + skippedMediaIndices).orEmpty(),
                        liteModeReady = liteModeReady,
                        freedMediaBytes = cleanup.freedBytes,
                        skippedMediaVolumeIndices = skippedMediaIndices,
                        mediaFilteredByUser = mediaFilter != null,
                    )
                } catch (e: Exception) {
                    operationFailure = e
                    throw e
                } finally {
                    withContext(NonCancellable) {
                        preparedReplaceCore?.let { runCatching { coreInstaller.discardPrepared(it) } }
                        preparedAdditive?.let { runCatching { additiveImporter.discardPrepared(it) } }
                        if (!committed) {
                            rollbackMediaFiles(
                                archiveMediaRoot = archiveMediaRoot,
                                archiveRootExistedBefore = archiveRootExistedBefore,
                                installedFiles = installedMediaFiles,
                                replacedFiles = replacedMediaFiles,
                            )
                        } else {
                            replacedMediaFiles.forEach { it.backupRoot.deleteRecursively() }
                        }
                        if (dataChanged &&
                            !importNotified &&
                            (coreImported || liteDatabase.hasChatData()) &&
                            operationFailure != null
                        ) {
                            try {
                                analyticsRepository.notifyLiteImportDone()
                            } catch (notificationError: Exception) {
                                operationFailure.addSuppressed(notificationError)
                            }
                        }
                    }
                }
            }

        private fun rollbackMediaFiles(
            archiveMediaRoot: File,
            archiveRootExistedBefore: Boolean,
            installedFiles: List<File>,
            replacedFiles: List<ReplacedMediaFile>,
        ) {
            replacedFiles.forEach { replaced ->
                if (replaced.backup.isFile) {
                    runCatching {
                        if (replaced.target.exists()) replaced.target.delete()
                        Os.rename(replaced.backup.absolutePath, replaced.target.absolutePath)
                    }
                }
                replaced.backupRoot.deleteRecursively()
            }
            if (!archiveRootExistedBefore) {
                archiveMediaRoot.deleteRecursively()
                return
            }
            installedFiles.forEach { file ->
                if (file.exists()) {
                    file.delete()
                }
                var parent = file.parentFile
                while (parent != null && parent != archiveMediaRoot) {
                    val children = parent.list()
                    if (children != null && children.isEmpty()) {
                        parent.delete()
                        parent = parent.parentFile
                    } else {
                        break
                    }
                }
            }
        }

        private fun validateGroup(
            archiveId: UUID,
            volumes: List<ArchiveVolumeDocument>,
        ) {
            if (volumes.isEmpty() || volumes.any { it.header.archiveId != archiveId }) {
                throw InvalidArchiveFile("Selected archive volumes do not belong to one archive")
            }

            val volumeKeys = volumes.map { it.header.role to it.header.volumeIndex }
            if (volumeKeys.distinct().size != volumeKeys.size) {
                throw InvalidArchiveFile("More than one file was selected for the same archive volume")
            }
            if (volumes.map { it.header.formatVersion }.distinct().size > 1) {
                throw InvalidArchiveFile("Selected archive volumes use incompatible formats")
            }
        }

        private fun groupDocuments(documents: List<ArchiveVolumeDocument>): List<ArchiveImportGroup> =
            documents
                .groupBy { it.header.archiveId }
                .map { (archiveId, volumes) ->
                    validateGroup(archiveId, volumes)
                    ArchiveImportGroup(archiveId, volumes.sortedWith(VOLUME_ORDER))
                }.sortedBy { it.archiveId.toString() }

        private fun readDocumentMetadata(
            resolver: ContentResolver,
            uri: Uri,
        ): Pair<String, Long?> {
            val cursor =
                resolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null,
                )
            return cursor.use { result ->
                if (result == null || !result.moveToFirst()) {
                    return@use uri.lastPathSegment.orEmpty() to null
                }

                val displayName = result.stringOrNull(OpenableColumns.DISPLAY_NAME) ?: uri.lastPathSegment.orEmpty()
                val size = result.longOrNull(OpenableColumns.SIZE)?.takeIf { it >= 0L }
                displayName to size
            } ?: (uri.lastPathSegment.orEmpty() to null)
        }

        private fun Cursor.stringOrNull(column: String): String? {
            val index = getColumnIndex(column)
            return if (index >= 0 && !isNull(index)) getString(index) else null
        }

        private fun Cursor.longOrNull(column: String): Long? {
            val index = getColumnIndex(column)
            return if (index >= 0 && !isNull(index)) getLong(index) else null
        }

        private companion object {
            const val TAG = "ArchiveImporter"
            val VOLUME_ORDER =
                compareBy<ArchiveVolumeDocument>(
                    { it.header.role.code },
                    { it.header.volumeIndex },
                )
        }
    }
