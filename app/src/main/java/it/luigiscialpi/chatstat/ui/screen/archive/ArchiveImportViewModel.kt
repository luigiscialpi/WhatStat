package it.luigiscialpi.chatstat.ui.screen.archive

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import it.luigiscialpi.chatstat.R
import it.luigiscialpi.chatstat.data.archive.ArchiveDecryptionException
import it.luigiscialpi.chatstat.data.archive.ArchiveEncryptionUnavailableException
import it.luigiscialpi.chatstat.data.archive.ArchiveImportChatDecision
import it.luigiscialpi.chatstat.data.archive.ArchiveImportGroup
import it.luigiscialpi.chatstat.data.archive.ArchiveImportJobState
import it.luigiscialpi.chatstat.data.archive.ArchiveImportOwnerSelection
import it.luigiscialpi.chatstat.data.archive.ArchiveImportProgress
import it.luigiscialpi.chatstat.data.archive.ArchiveImportSelection
import it.luigiscialpi.chatstat.data.archive.ArchiveImportStage
import it.luigiscialpi.chatstat.data.archive.ArchiveImportStatus
import it.luigiscialpi.chatstat.data.archive.ArchiveImporter
import it.luigiscialpi.chatstat.data.archive.ArchiveInsufficientStorageException
import it.luigiscialpi.chatstat.data.archive.ArchiveLiteChangedException
import it.luigiscialpi.chatstat.data.archive.ArchivePassphraseHolder
import it.luigiscialpi.chatstat.data.archive.ArchiveVolumeSource
import it.luigiscialpi.chatstat.data.archive.InvalidArchiveFile
import it.luigiscialpi.chatstat.data.archive.PcArchiveChecksumException
import it.luigiscialpi.chatstat.data.archive.PcArchiveConnectionException
import it.luigiscialpi.chatstat.data.archive.PcReceiverProtocolException
import it.luigiscialpi.chatstat.data.archive.PcReceiverRejectedException
import it.luigiscialpi.chatstat.data.archive.UnsupportedArchiveVersion
import it.luigiscialpi.chatstat.service.ArchiveImportService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ArchiveImportViewModel
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val archiveImporter: ArchiveImporter,
    ) : ViewModel() {
        private val mutableState = MutableStateFlow(ArchiveImportScreenState())
        val state: StateFlow<ArchiveImportScreenState> = mutableState.asStateFlow()
        private var lastImportFromPhone = false

        init {
            viewModelScope.launch {
                ArchiveImportStatus.state.collect { jobState ->
                    mutableState.update { current ->
                        current.copy(
                            jobState = jobState,
                            error = (jobState as? ArchiveImportJobState.Failed)?.error?.toUiError(),
                        )
                    }
                }
            }
        }

        fun onDocumentsSelected(uris: List<Uri>) {
            if (uris.isEmpty()) return

            ArchiveImportStatus.reset()
            mutableState.update {
                it.copy(
                    isScanning = true,
                    groups = emptyList(),
                    jobState = ArchiveImportJobState.Idle,
                    error = null,
                )
            }
            viewModelScope.launch {
                try {
                    uris.forEach { uri ->
                        context.contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                    }
                    val groups = archiveImporter.scan(uris)
                    mutableState.update { it.copy(isScanning = false, groups = groups) }
                    if (groups.isEmpty()) {
                        mutableState.update {
                            it.copy(error = ArchiveImportUiError(R.string.archive_import_error_no_files))
                        }
                    }
                } catch (e: Exception) {
                    mutableState.update {
                        it.copy(isScanning = false, error = e.toUiError())
                    }
                }
            }
        }

        fun onPcReceiverSelected(
            port: String,
            pairingCode: String,
        ) {
            val portNumber = port.toIntOrNull()
            if (portNumber == null || portNumber !in 1..65535) {
                mutableState.update { it.copy(error = ArchiveImportUiError(R.string.archive_import_pc_error_port)) }
                return
            }
            if (!pairingCode.matches(Regex("\\d{8}"))) {
                mutableState.update { it.copy(error = ArchiveImportUiError(R.string.archive_import_pc_error_code)) }
                return
            }

            ArchiveImportStatus.reset()
            mutableState.update {
                it.copy(
                    isScanning = true,
                    groups = emptyList(),
                    jobState = ArchiveImportJobState.Idle,
                    error = null,
                )
            }
            viewModelScope.launch {
                try {
                    val groups = archiveImporter.scanPc(portNumber, pairingCode)
                    mutableState.update { it.copy(isScanning = false, groups = groups) }
                    if (groups.isEmpty()) {
                        mutableState.update {
                            it.copy(error = ArchiveImportUiError(R.string.archive_import_pc_no_archives))
                        }
                    }
                } catch (e: Exception) {
                    mutableState.update {
                        it.copy(isScanning = false, error = e.toUiError())
                    }
                }
            }
        }

        fun importGroup(
            group: ArchiveImportGroup,
            passphrase: CharArray? = null,
            chooseSelection: Boolean = false,
        ) {
            try {
                if (passphrase != null) {
                    ArchivePassphraseHolder.putImport(group.archiveId.toString(), passphrase)
                }
                startImport(group, replaceExistingLite = false, chooseSelection = chooseSelection)
            } finally {
                passphrase?.fill('\u0000')
            }
        }

        /** Invia le scelte per le chat in conflitto; il servizio riprende e applica l'import. */
        fun submitChatDecisions(decisions: List<ArchiveImportChatDecision>) {
            val awaiting = mutableState.value.jobState as? ArchiveImportJobState.AwaitingChatDecisions ?: return
            if (ArchiveImportStatus.submitDecisions(decisions)) {
                ArchiveImportStatus.publish(
                    ArchiveImportJobState.Running(
                        archiveId = awaiting.prompt.archiveId,
                        progress =
                            ArchiveImportProgress(
                                percent = null,
                                stage = ArchiveImportStage.CORE,
                                fromPhone = lastImportFromPhone,
                            ),
                    ),
                )
            }
        }

        /** Annulla prima di qualsiasi modifica: il servizio scarta lo staging e il Lite resta com'e'. */
        fun cancelChatDecisions() {
            ArchiveImportStatus.cancelDecisions()
        }

        /** Invia la selezione personalizzata; il servizio riprende con i filtri scelti. */
        fun submitImportSelection(selection: ArchiveImportSelection) {
            val awaiting = mutableState.value.jobState as? ArchiveImportJobState.AwaitingImportSelection ?: return
            if (ArchiveImportStatus.submitSelection(selection)) {
                ArchiveImportStatus.publish(
                    ArchiveImportJobState.Running(
                        archiveId = awaiting.prompt.archiveId,
                        progress =
                            ArchiveImportProgress(
                                percent = null,
                                stage = ArchiveImportStage.CORE,
                                fromPhone = lastImportFromPhone,
                            ),
                    ),
                )
            }
        }

        fun cancelImportSelection() {
            ArchiveImportStatus.cancelSelection()
        }

        fun submitOwnerSelection(selection: ArchiveImportOwnerSelection) {
            val awaiting = mutableState.value.jobState as? ArchiveImportJobState.AwaitingOwnerSelection ?: return
            if (ArchiveImportStatus.submitOwnerSelection(selection)) {
                ArchiveImportStatus.publish(
                    ArchiveImportJobState.Running(
                        archiveId = awaiting.prompt.archiveId,
                        progress =
                            ArchiveImportProgress(
                                percent = null,
                                stage = ArchiveImportStage.CORE,
                                fromPhone = lastImportFromPhone,
                            ),
                    ),
                )
            }
        }

        fun cancelOwnerSelection() {
            ArchiveImportStatus.cancelOwnerSelection()
        }

        fun cancelImport() {
            runCatching {
                val intent =
                    Intent(context, ArchiveImportService::class.java)
                        .setAction(ArchiveImportService.ACTION_CANCEL)
                context.startService(intent)
            }
        }

        fun consumeCompletion() {
            ArchiveImportStatus.reset()
            mutableState.update { it.copy(jobState = ArchiveImportJobState.Idle) }
        }

        fun dismissError() {
            mutableState.update { it.copy(error = null) }
        }

        private fun startImport(
            group: ArchiveImportGroup,
            replaceExistingLite: Boolean,
            chooseSelection: Boolean,
        ) {
            val fromPhone = group.volumes.firstOrNull()?.source is ArchiveVolumeSource.Saf
            lastImportFromPhone = fromPhone
            ArchiveImportStatus.reset()
            mutableState.update {
                it.copy(
                    jobState =
                        ArchiveImportJobState.Running(
                            archiveId = group.archiveId,
                            progress =
                                ArchiveImportProgress(
                                    percent = null,
                                    stage = ArchiveImportStage.SCANNING,
                                    totalVolumes = group.volumes.size,
                                    fromPhone = fromPhone,
                                ),
                        ),
                    error = null,
                )
            }
            try {
                val intent =
                    Intent(context, ArchiveImportService::class.java)
                        .setAction(ArchiveImportService.ACTION_START)
                        .putExtra(ArchiveImportService.EXTRA_ARCHIVE_ID, group.archiveId.toString())
                        .putExtra(ArchiveImportService.EXTRA_TOTAL_VOLUMES, group.volumes.size)
                        .putExtra(ArchiveImportService.EXTRA_REPLACE_LITE, replaceExistingLite)
                        .putExtra(ArchiveImportService.EXTRA_CHOOSE_SELECTION, chooseSelection)
                when (val source = group.volumes.firstOrNull()?.source) {
                    is ArchiveVolumeSource.Saf -> {
                        val uris =
                            group.volumes.map { volume ->
                                (volume.source as? ArchiveVolumeSource.Saf)?.uri?.toString()
                                    ?: throw InvalidArchiveFile("Archive group contains mixed source types")
                            }
                        intent.putStringArrayListExtra(ArchiveImportService.EXTRA_URIS, ArrayList(uris))
                    }
                    is ArchiveVolumeSource.Pc -> {
                        if (group.volumes.any { volume ->
                                val pcSource = volume.source as? ArchiveVolumeSource.Pc
                                pcSource == null ||
                                    pcSource.port != source.port ||
                                    pcSource.pairingCode != source.pairingCode
                            }
                        ) {
                            throw InvalidArchiveFile("Archive group contains mixed PC receiver sessions")
                        }
                        intent
                            .putExtra(ArchiveImportService.EXTRA_PC_PORT, source.port)
                            .putExtra(ArchiveImportService.EXTRA_PC_PAIRING_CODE, source.pairingCode)
                    }
                    null -> throw InvalidArchiveFile("Archive group is empty")
                }
                context.startForegroundService(intent)
            } catch (e: Exception) {
                ArchiveImportStatus.publish(ArchiveImportJobState.Failed(e))
            }
        }

        private fun Exception.toUiError(): ArchiveImportUiError =
            when (this) {
                is ArchiveInsufficientStorageException ->
                    ArchiveImportUiError(
                        messageRes = R.string.archive_import_error_storage,
                        requiredMegabytes = toMegabytes(requiredBytes),
                        availableMegabytes = toMegabytes(availableBytes),
                    )
                is ArchiveLiteChangedException ->
                    ArchiveImportUiError(R.string.archive_import_error_lite_changed)
                is ArchiveDecryptionException ->
                    ArchiveImportUiError(R.string.archive_import_error_decryption)
                is PcReceiverProtocolException ->
                    ArchiveImportUiError(R.string.archive_import_pc_error_protocol)
                is PcReceiverRejectedException ->
                    when (this.statusCode) {
                        401 -> ArchiveImportUiError(R.string.archive_import_pc_error_code)
                        429 -> ArchiveImportUiError(R.string.archive_import_pc_error_blocked)
                        else -> ArchiveImportUiError(R.string.archive_import_pc_error_connection)
                    }
                is PcArchiveChecksumException ->
                    ArchiveImportUiError(R.string.archive_import_pc_error_integrity)
                is PcArchiveConnectionException ->
                    ArchiveImportUiError(R.string.archive_import_pc_error_connection)
                is ArchiveEncryptionUnavailableException ->
                    ArchiveImportUiError(R.string.archive_import_error_encrypted)
                is UnsupportedArchiveVersion ->
                    ArchiveImportUiError(R.string.archive_import_error_version)
                is InvalidArchiveFile ->
                    ArchiveImportUiError(R.string.archive_import_error_invalid)
                is SecurityException ->
                    ArchiveImportUiError(R.string.archive_import_error_permission)
                else ->
                    ArchiveImportUiError(R.string.archive_import_error_generic)
            }

        private fun toMegabytes(bytes: Long): Long {
            val megabyte = 1024L * 1024L
            return bytes / megabyte + if (bytes % megabyte == 0L) 0L else 1L
        }
    }

data class ArchiveImportScreenState(
    val isScanning: Boolean = false,
    val groups: List<ArchiveImportGroup> = emptyList(),
    val jobState: ArchiveImportJobState = ArchiveImportJobState.Idle,
    val error: ArchiveImportUiError? = null,
)

data class ArchiveImportUiError(
    val messageRes: Int,
    val requiredMegabytes: Long? = null,
    val availableMegabytes: Long? = null,
)
