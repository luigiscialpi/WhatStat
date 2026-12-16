package it.luigiscialpi.chatstat.ui.screen.archive

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import it.luigiscialpi.chatstat.R
import it.luigiscialpi.chatstat.data.archive.ArchiveDecryptionException
import it.luigiscialpi.chatstat.data.archive.ArchiveExportFolderException
import it.luigiscialpi.chatstat.data.archive.ArchiveExportJob
import it.luigiscialpi.chatstat.data.archive.ArchiveExportJobState
import it.luigiscialpi.chatstat.data.archive.ArchiveExportProgress
import it.luigiscialpi.chatstat.data.archive.ArchiveExportSpaceException
import it.luigiscialpi.chatstat.data.archive.ArchiveExportStage
import it.luigiscialpi.chatstat.data.archive.ArchiveExportStatus
import it.luigiscialpi.chatstat.data.archive.ArchiveJobStore
import it.luigiscialpi.chatstat.data.archive.ArchiveMediaPlanner
import it.luigiscialpi.chatstat.data.archive.ArchiveMediaType
import it.luigiscialpi.chatstat.data.archive.ArchivePassphraseHolder
import it.luigiscialpi.chatstat.data.archive.ArchiveScope
import it.luigiscialpi.chatstat.data.archive.ArchiveSource
import it.luigiscialpi.chatstat.data.archive.PcReceiverProtocolException
import it.luigiscialpi.chatstat.data.archive.PcReceiverRejectedException
import it.luigiscialpi.chatstat.data.archive.PcWriteStallException
import it.luigiscialpi.chatstat.data.archive.PhoneFolderExportTarget
import it.luigiscialpi.chatstat.data.archive.RootFastReadUnavailableException
import it.luigiscialpi.chatstat.data.db.model.ChatListItem
import it.luigiscialpi.chatstat.service.ArchiveExportService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
class ArchiveExportViewModel
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val archiveMediaPlanner: ArchiveMediaPlanner,
        private val archiveJobStore: ArchiveJobStore,
        private val savedStateHandle: SavedStateHandle,
    ) : ViewModel() {
        private val initialChatId = savedStateHandle.get<String>("chatId")?.toLongOrNull()
        private val requestedSourceName = savedStateHandle.get<String>("source")
        private val requestedSource =
            requestedSourceName?.let { sourceName ->
                ArchiveSource.entries.firstOrNull { it.name == sourceName }
            }
        private val mutableState =
            MutableStateFlow(
                ArchiveExportScreenState(
                    mediaTypes = ArchiveMediaType.entries.toSet(),
                ),
            )
        val state: StateFlow<ArchiveExportScreenState> = mutableState.asStateFlow()
        private var loadChatsJob: Job? = null

        init {
            viewModelScope.launch {
                ArchiveExportStatus.state.collect { jobState ->
                    val wasBusy =
                        mutableState.value.jobState is ArchiveExportJobState.Running ||
                            mutableState.value.jobState is ArchiveExportJobState.AwaitingConfirmation
                    mutableState.update { current ->
                        current.copy(
                            jobState = jobState,
                            error =
                                (jobState as? ArchiveExportJobState.Failed)?.error?.toUiError()
                                    ?: current.error,
                        )
                    }
                    refreshResumableJobs()
                    if (wasBusy && jobState is ArchiveExportJobState.Idle) {
                        mutableState.value.folder?.let { selectFolder(Uri.parse(it.uri)) }
                    }
                }
            }
            viewModelScope.launch {
                val sources = archiveMediaPlanner.availableSources()
                val source =
                    if (requestedSourceName == null) {
                        sources.firstOrNull()
                    } else {
                        requestedSource?.takeIf { it in sources }
                    }
                mutableState.update {
                    it.copy(
                        availableSources = sources,
                        selectedSource = source,
                    )
                }
                source?.let {
                    startLoadingChats(
                        source = it,
                        preselectedChatId = initialChatId,
                        selectAllWhenUnspecified = requestedSourceName == null,
                    )
                }
                refreshResumableJobs()
            }
        }

        fun selectSource(source: ArchiveSource) {
            if (mutableState.value.selectedSource == source) return

            mutableState.update {
                it.copy(
                    selectedSource = source,
                    selectedChatIds = emptySet(),
                    chats = emptyList(),
                )
            }
            startLoadingChats(source)
        }

        fun toggleChat(chatId: Long) {
            mutableState.update { current ->
                val selected =
                    if (chatId in current.selectedChatIds) {
                        current.selectedChatIds - chatId
                    } else {
                        current.selectedChatIds + chatId
                    }
                current.copy(selectedChatIds = selected)
            }
        }

        fun setChatsSelected(
            chatIds: Collection<Long>,
            selected: Boolean,
        ) {
            mutableState.update { current ->
                current.copy(selectedChatIds = applyChatSelection(current.selectedChatIds, chatIds, selected))
            }
        }

        fun toggleMediaType(mediaType: ArchiveMediaType) {
            mutableState.update { current ->
                val mediaTypes =
                    if (mediaType in current.mediaTypes) {
                        current.mediaTypes - mediaType
                    } else {
                        current.mediaTypes + mediaType
                    }
                current.copy(mediaTypes = mediaTypes)
            }
        }

        fun setMaxVolumeBytes(maxVolumeBytes: Long) {
            mutableState.update { it.copy(maxVolumeBytes = maxVolumeBytes) }
        }

        fun setLastThirtyDays(lastThirtyDays: Boolean) {
            mutableState.update { it.copy(isLastThirtyDays = lastThirtyDays) }
        }

        fun setEncryptArchive(encrypted: Boolean) {
            mutableState.update { it.copy(encryptArchive = encrypted) }
        }

        fun setDestination(destination: ArchiveExportDestination) {
            mutableState.update { it.copy(destination = destination, error = null) }
        }

        fun selectFolder(uri: Uri) {
            viewModelScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                        )
                    }
                    val folder = PhoneFolderExportTarget(context, uri)
                    val name = folder.displayName()
                    val freeBytes = folder.availableBytes()
                    mutableState.update {
                        it.copy(
                            folder = ArchiveExportFolder(uri.toString(), name, freeBytes),
                            error = null,
                        )
                    }
                } catch (e: Exception) {
                    mutableState.update {
                        it.copy(
                            folder = null,
                            error = ArchiveExportUiError(R.string.archive_export_error_folder),
                        )
                    }
                }
            }
        }

        fun startExport(
            port: String,
            pairingCode: String,
            passphrase: CharArray? = null,
            confirmPassphrase: CharArray? = null,
        ) {
            try {
                val current = mutableState.value
                val source = current.selectedSource
                if (source == null || !hasRequiredArchiveExportSelection(source, current.selectedChatIds)) {
                    mutableState.update {
                        it.copy(error = ArchiveExportUiError(R.string.archive_export_error_selection))
                    }
                    return
                }
                if (current.encryptArchive) {
                    if (passphrase == null || passphrase.isEmpty()) {
                        mutableState.update {
                            it.copy(error = ArchiveExportUiError(R.string.archive_export_error_passphrase_required))
                        }
                        return
                    }
                    if (confirmPassphrase == null || !passphrase.contentEquals(confirmPassphrase)) {
                        mutableState.update {
                            it.copy(error = ArchiveExportUiError(R.string.archive_export_error_passphrase_mismatch))
                        }
                        return
                    }
                }
                val toPhone = current.destination == ArchiveExportDestination.PHONE
                val folderUri = current.folder?.uri.takeIf { toPhone }
                if (toPhone && folderUri == null) {
                    mutableState.update {
                        it.copy(error = ArchiveExportUiError(R.string.archive_export_error_no_folder))
                    }
                    return
                }
                val portNumber =
                    if (toPhone) {
                        0
                    } else {
                        validatedPort(port, pairingCode) ?: return
                    }

                val startTimeMs =
                    if (current.isLastThirtyDays) {
                        System.currentTimeMillis() - LAST_THIRTY_DAYS_MS
                    } else {
                        null
                    }
                val passphraseCopy = if (current.encryptArchive) passphrase?.copyOf() else null
                viewModelScope.launch {
                    try {
                        val job =
                            archiveJobStore.create(
                                source = source,
                                selectedChatIds = current.selectedChatIds,
                                mediaTypes = current.mediaTypes,
                                startTimeMs = startTimeMs,
                                endTimeMs = null,
                                maxVolumeBytes = current.maxVolumeBytes,
                                encrypted = current.encryptArchive,
                                // Selezione parziale: nel core finiscono solo queste chat.
                                coreScope =
                                    if (current.selectedChatIds.size < current.chats.size) {
                                        ArchiveScope.CHATS
                                    } else {
                                        ArchiveScope.ALL
                                    },
                                destinationTreeUri = folderUri,
                            )
                        if (passphraseCopy != null) {
                            ArchivePassphraseHolder.putExport(job.archiveId, passphraseCopy)
                        }
                        publishStarting(job)
                        startService(job, portNumber, pairingCode)
                    } catch (e: Exception) {
                        ArchiveExportStatus.publish(ArchiveExportJobState.Failed(e))
                    } finally {
                        passphraseCopy?.fill('\u0000')
                    }
                }
            } finally {
                passphrase?.fill('\u0000')
                confirmPassphrase?.fill('\u0000')
            }
        }

        fun resumeExport(
            job: ArchiveExportJob,
            port: String,
            pairingCode: String,
            passphrase: CharArray? = null,
        ) {
            try {
                if (job.encrypted && (passphrase == null || passphrase.isEmpty())) {
                    mutableState.update {
                        it.copy(error = ArchiveExportUiError(R.string.archive_export_error_passphrase_required))
                    }
                    return
                }
                val portNumber =
                    if (job.destinationTreeUri != null) {
                        0
                    } else {
                        validatedPort(port, pairingCode) ?: return
                    }
                if (job.encrypted && passphrase != null) {
                    ArchivePassphraseHolder.putExport(job.archiveId, passphrase)
                }
                publishStarting(job)
                startService(job, portNumber, pairingCode)
            } finally {
                passphrase?.fill('\u0000')
            }
        }

        /** @return the PC receiver port, or null after publishing the validation error */
        private fun validatedPort(
            port: String,
            pairingCode: String,
        ): Int? {
            val portNumber = port.toIntOrNull()
            val errorRes =
                when {
                    portNumber == null || portNumber !in 1..65535 -> R.string.archive_export_error_port
                    !pairingCode.matches(Regex("\\d{8}")) -> R.string.archive_export_error_code
                    else -> return portNumber
                }
            mutableState.update { it.copy(error = ArchiveExportUiError(errorRes)) }
            return null
        }

        fun confirmExport() {
            sendServiceAction(ArchiveExportService.ACTION_CONFIRM)
        }

        fun cancelExport() {
            sendServiceAction(ArchiveExportService.ACTION_CANCEL)
        }

        fun cancelPendingExport() {
            val pending = (mutableState.value.jobState as? ArchiveExportJobState.AwaitingConfirmation)?.archiveId
            try {
                sendServiceAction(ArchiveExportService.ACTION_CANCEL)
            } catch (_: Exception) {
                if (pending != null) {
                    viewModelScope.launch {
                        runCatching { archiveJobStore.delete(pending.toString()) }
                        ArchiveExportStatus.reset()
                        refreshResumableJobs()
                    }
                }
            }
        }

        private fun sendServiceAction(action: String) {
            val intent = Intent(context, ArchiveExportService::class.java).setAction(action)
            context.startService(intent)
        }

        fun deleteJob(job: ArchiveExportJob) {
            viewModelScope.launch {
                try {
                    archiveJobStore.delete(job.archiveId)
                    refreshResumableJobs()
                } catch (e: Exception) {
                    mutableState.update {
                        it.copy(error = ArchiveExportUiError(R.string.archive_export_error_delete))
                    }
                }
            }
        }

        fun consumeCompletion() {
            ArchiveExportStatus.reset()
            mutableState.update { it.copy(jobState = ArchiveExportJobState.Idle, error = null) }
            refreshResumableJobs()
            // Lo spazio libero mostrato per la cartella non e' piu' valido dopo un export.
            mutableState.value.folder?.let { selectFolder(Uri.parse(it.uri)) }
        }

        fun dismissError() {
            mutableState.update { it.copy(error = null) }
        }

        private fun startLoadingChats(
            source: ArchiveSource,
            preselectedChatId: Long? = null,
            selectAllWhenUnspecified: Boolean = true,
        ) {
            loadChatsJob?.cancel()
            loadChatsJob =
                viewModelScope.launch {
                    loadChats(source, preselectedChatId, selectAllWhenUnspecified)
                }
        }

        private suspend fun loadChats(
            source: ArchiveSource,
            preselectedChatId: Long?,
            selectAllWhenUnspecified: Boolean,
        ) {
            try {
                val chats = archiveMediaPlanner.getChats(source)
                mutableState.update { current ->
                    if (current.selectedSource != source) {
                        current
                    } else {
                        current.copy(
                            chats = chats,
                            selectedChatIds =
                                initialExportChatSelection(
                                    chatIds = chats.map(ChatListItem::chatId),
                                    preselectedChatId = preselectedChatId,
                                    selectAllWhenUnspecified = selectAllWhenUnspecified,
                                ),
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (mutableState.value.selectedSource == source) {
                    mutableState.update {
                        it.copy(error = e.toUiError())
                    }
                }
            }
        }

        private fun refreshResumableJobs() {
            viewModelScope.launch {
                mutableState.update {
                    it.copy(resumableJobs = archiveJobStore.resumableJobs())
                }
            }
        }

        private fun publishStarting(job: ArchiveExportJob) {
            val archiveId = UUID.fromString(job.archiveId)
            mutableState.update { it.copy(error = null) }
            ArchiveExportStatus.publish(
                ArchiveExportJobState.Running(
                    archiveId = archiveId,
                    progress =
                        ArchiveExportProgress(
                            stage = ArchiveExportStage.PLANNING,
                            percent = null,
                            toPhone = job.destinationTreeUri != null,
                        ),
                ),
            )
        }

        private fun startService(
            job: ArchiveExportJob,
            port: Int,
            pairingCode: String,
        ) {
            try {
                val intent =
                    Intent(context, ArchiveExportService::class.java)
                        .setAction(ArchiveExportService.ACTION_START)
                        .putExtra(ArchiveExportService.EXTRA_ARCHIVE_ID, job.archiveId)
                        .putExtra(ArchiveExportService.EXTRA_PORT, port)
                        .putExtra(ArchiveExportService.EXTRA_PAIRING_CODE, pairingCode)
                context.startForegroundService(intent)
            } catch (e: Exception) {
                ArchiveExportStatus.publish(ArchiveExportJobState.Failed(e))
            }
        }

        private fun Exception.toUiError(): ArchiveExportUiError =
            when (this) {
                is ArchiveExportSpaceException ->
                    if (onReceiver) {
                        ArchiveExportUiError(
                            R.string.archive_export_error_receiver_storage,
                            requiredBytes,
                            availableBytes,
                        )
                    } else {
                        ArchiveExportUiError(
                            R.string.archive_export_error_phone_storage,
                            requiredBytes,
                            availableBytes,
                        )
                    }
                is ArchiveExportFolderException ->
                    ArchiveExportUiError(R.string.archive_export_error_folder)
                is PcReceiverRejectedException ->
                    when (statusCode) {
                        401 -> ArchiveExportUiError(R.string.archive_export_error_code)
                        429 -> ArchiveExportUiError(R.string.archive_export_error_blocked)
                        409 -> ArchiveExportUiError(R.string.archive_export_error_conflict)
                        507 -> ArchiveExportUiError(R.string.archive_export_error_receiver_storage)
                        else -> ArchiveExportUiError(R.string.archive_export_error_generic)
                    }
                is PcReceiverProtocolException ->
                    ArchiveExportUiError(R.string.archive_export_error_receiver_version)
                is PcWriteStallException ->
                    ArchiveExportUiError(R.string.archive_export_error_write_stall)
                is RootFastReadUnavailableException ->
                    ArchiveExportUiError(R.string.archive_export_error_root_nio)
                is ArchiveDecryptionException ->
                    ArchiveExportUiError(R.string.archive_export_error_passphrase_required)
                is IOException ->
                    ArchiveExportUiError(R.string.archive_export_error_generic)
                else ->
                    ArchiveExportUiError(R.string.archive_export_error_generic)
            }

        private companion object {
            const val LAST_THIRTY_DAYS_MS = 30L * 24L * 60L * 60L * 1000L
        }
    }

enum class ArchiveExportDestination {
    PHONE,
    PC,
}

data class ArchiveExportFolder(
    val uri: String,
    val name: String,
    val freeBytes: Long,
)

data class ArchiveExportScreenState(
    val destination: ArchiveExportDestination = ArchiveExportDestination.PHONE,
    val folder: ArchiveExportFolder? = null,
    val availableSources: List<ArchiveSource> = emptyList(),
    val selectedSource: ArchiveSource? = null,
    val chats: List<ChatListItem> = emptyList(),
    val selectedChatIds: Set<Long> = emptySet(),
    val mediaTypes: Set<ArchiveMediaType> = emptySet(),
    val maxVolumeBytes: Long = 1024L * 1024L * 1024L,
    val isLastThirtyDays: Boolean = false,
    val encryptArchive: Boolean = false,
    val resumableJobs: List<ArchiveExportJob> = emptyList(),
    val jobState: ArchiveExportJobState = ArchiveExportJobState.Idle,
    val error: ArchiveExportUiError? = null,
)

data class ArchiveExportUiError(
    val messageRes: Int,
    val requiredBytes: Long? = null,
    val availableBytes: Long? = null,
)

internal fun initialExportChatSelection(
    chatIds: Collection<Long>,
    preselectedChatId: Long?,
    selectAllWhenUnspecified: Boolean,
): Set<Long> =
    when {
        selectAllWhenUnspecified -> chatIds.toSet()
        preselectedChatId == null -> emptySet()
        else -> chatIds.filterTo(mutableSetOf()) { it == preselectedChatId }
    }

internal fun hasRequiredArchiveExportSelection(
    source: ArchiveSource?,
    selectedChatIds: Set<Long>,
): Boolean = source != null && selectedChatIds.isNotEmpty()
