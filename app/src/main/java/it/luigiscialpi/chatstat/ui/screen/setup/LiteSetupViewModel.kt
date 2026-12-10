package it.luigiscialpi.chatstat.ui.screen.setup

import android.content.Context
import android.content.Context.MODE_PRIVATE
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import it.luigiscialpi.chatstat.R
import it.luigiscialpi.chatstat.data.lite.LiteDbWriter
import it.luigiscialpi.chatstat.data.lite.LiteModeManager
import it.luigiscialpi.chatstat.data.lite.MergeCandidate
import it.luigiscialpi.chatstat.data.lite.PreparedZipImport
import it.luigiscialpi.chatstat.data.lite.importErrorDetail
import it.luigiscialpi.chatstat.data.repository.AnalyticsRepository
import it.luigiscialpi.chatstat.data.repository.WhatsAppRepository
import it.luigiscialpi.chatstat.data.root.LiteZipSourceUnavailableException
import it.luigiscialpi.chatstat.service.LiteImportService
import it.luigiscialpi.chatstat.util.DebugLogManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZoneId
import javax.inject.Inject

@HiltViewModel
class LiteSetupViewModel
    @Inject
    constructor(
        private val liteModeManager: LiteModeManager,
        private val liteDbWriter: LiteDbWriter,
        private val repository: WhatsAppRepository,
        private val analyticsRepository: AnalyticsRepository,
        @ApplicationContext private val context: Context,
    ) : ViewModel() {
        companion object {
            private const val PREFS_NAME = "whatstat_lite_prefs"
            private const val LAST_OWNER_KEY = "last_owner_name"

            /** How long to wait for the service to reach the foreground before stopping it anyway. */
            private const val FOREGROUND_START_WAIT_MS = 3_000L
        }

        private val _state = MutableStateFlow(LiteSetupState())
        val state: StateFlow<LiteSetupState> = _state.asStateFlow()
        private val prefs = context.getSharedPreferences(PREFS_NAME, MODE_PRIVATE)

        private var progressJob: Job? = null
        private var lastRequestedUri: String? = null
        private var lastRequestedAtMs: Long = 0L
        private var pendingPreparedImport: PreparedZipImport? = null
        private var pendingOwnerName: String? = null
        private var forcedTargetChatId: Long? = null
        private var foregroundServiceRequested = false

        fun setForcedTargetChatId(chatId: Long?) {
            forcedTargetChatId = chatId?.takeIf { it > 0L }
        }

        fun onZipSelected(uri: Uri) {
            val uriString = uri.toString()
            val now = System.currentTimeMillis()
            if (_state.value.isLoading && lastRequestedUri == uriString && (now - lastRequestedAtMs) < 5000L) {
                return
            }
            lastRequestedUri = uriString
            lastRequestedAtMs = now
            pendingPreparedImport = null
            pendingOwnerName = null
            _state.update {
                it.copy(
                    selectedZipUri = uri,
                    error = null,
                    isComplete = false,
                    showSenderSelection = false,
                    mergePrompt = null,
                    identifiedSenders = emptyList(),
                    progressPercent = 0f,
                    progressLabel = "",
                )
            }
            startProcessing(uri)
        }

        private fun startProcessing(uri: Uri) {
            _state.update { it.copy(isLoading = true, progressPercent = 0f, progressLabel = "") }
            startForegroundService()

            progressJob?.cancel()
            progressJob =
                viewModelScope.launch {
                    liteModeManager.importProgress.collect { progress ->
                        _state.update { it.copy(progressPercent = progress.percent, progressLabel = progress.label) }
                    }
                }

            viewModelScope.launch {
                liteModeManager.prepareZipImport(uri)
                    .onSuccess { prepared ->
                        pendingPreparedImport = prepared
                        progressJob?.cancel()
                        stopForegroundService()
                        val rememberedOwner = prefs.getString(LAST_OWNER_KEY, null)
                        if (!rememberedOwner.isNullOrBlank() && prepared.identifiedSenders.contains(rememberedOwner)) {
                            _state.update {
                                it.copy(
                                    isLoading = false,
                                    showSenderSelection = false,
                                    identifiedSenders = prepared.identifiedSenders,
                                )
                            }
                            onSenderSelected(rememberedOwner)
                        } else {
                            _state.update {
                                it.copy(
                                    isLoading = false,
                                    showSenderSelection = true,
                                    identifiedSenders = prepared.identifiedSenders,
                                )
                            }
                        }
                    }
                    .onFailure { error ->
                        progressJob?.cancel()
                        stopForegroundService()
                        _state.update { it.copy(isLoading = false, error = importErrorMessage(error)) }
                    }
            }
        }

        fun onSenderSelected(name: String) {
            if (_state.value.isLoading) {
                return
            }
            val prepared =
                pendingPreparedImport ?: run {
                    DebugLogManager.log("LiteImport.onSenderSelected | no prepared import to commit")
                    _state.update { it.copy(error = context.getString(R.string.error_unknown_simple)) }
                    return
                }
            pendingOwnerName = name
            _state.update {
                it.copy(
                    showSenderSelection = false,
                    isLoading = true,
                    progressPercent = 0.62f,
                    progressLabel = context.getString(R.string.lite_import_save_db),
                )
            }

            viewModelScope.launch {
                val candidates =
                    runCatching {
                        val found = liteModeManager.findMergeCandidates(prepared, name)
                        val forcedId = forcedTargetChatId
                        if (forcedId != null && found.none { it.chat.chatId == forcedId }) {
                            val forcedChat = liteDbWriter.loadExistingChatSummaries().firstOrNull { it.chatId == forcedId }
                            if (forcedChat != null) {
                                listOf(
                                    MergeCandidate(
                                        chat = forcedChat,
                                        matchedByAliasOrKey = false,
                                        matchedByName = false,
                                        contentMatch = null,
                                    ),
                                ) + found
                            } else {
                                found
                            }
                        } else {
                            found
                        }
                    }.getOrElse { emptyList() }

                if (candidates.isEmpty() && forcedTargetChatId == null) {
                    commitImport(prepared, name, targetChatId = null, forceNewChat = false)
                } else if (candidates.isEmpty()) {
                    commitImport(prepared, name, targetChatId = forcedTargetChatId, forceNewChat = false)
                } else {
                    val incomingMaxTs =
                        prepared.messages.maxOfOrNull {
                            it.timestamp.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                        }
                    _state.update {
                        it.copy(
                            isLoading = false,
                            mergePrompt =
                                ZipMergePrompt(
                                    candidates = candidates,
                                    incomingMessageCount = prepared.messages.size,
                                    incomingMaxTimestampMillis = incomingMaxTs,
                                    preselectedChatId = forcedTargetChatId,
                                ),
                        )
                    }
                }
            }
        }

        fun onConfirmMerge(targetChatId: Long) {
            val prepared = pendingPreparedImport ?: return
            val ownerName = pendingOwnerName ?: return
            _state.update { it.copy(mergePrompt = null, isLoading = true) }
            viewModelScope.launch {
                commitImport(prepared, ownerName, targetChatId = targetChatId, forceNewChat = false)
            }
        }

        fun onConfirmNewChat() {
            val prepared = pendingPreparedImport ?: return
            val ownerName = pendingOwnerName ?: return
            _state.update { it.copy(mergePrompt = null, isLoading = true) }
            viewModelScope.launch {
                commitImport(prepared, ownerName, targetChatId = null, forceNewChat = true)
            }
        }

        fun onCancelMerge() {
            val prepared = pendingPreparedImport
            pendingPreparedImport = null
            pendingOwnerName = null
            _state.update { it.copy(mergePrompt = null, isLoading = false) }
            if (prepared != null) {
                viewModelScope.launch {
                    liteModeManager.discardPreparedImport(prepared)
                }
            }
        }

        private suspend fun commitImport(
            prepared: PreparedZipImport,
            ownerName: String,
            targetChatId: Long?,
            forceNewChat: Boolean,
        ) {
            startForegroundService()
            progressJob?.cancel()
            progressJob =
                viewModelScope.launch {
                    liteModeManager.importProgress.collect { progress ->
                        _state.update { it.copy(progressPercent = progress.percent, progressLabel = progress.label) }
                    }
                }

            val commitResult =
                withContext(NonCancellable) {
                    liteModeManager.commitPreparedImport(
                        prepared = prepared,
                        ownerName = ownerName,
                        targetChatId = targetChatId,
                        forceNewChat = forceNewChat,
                    )
                }

            progressJob?.cancel()
            stopForegroundService()
            pendingPreparedImport = null
            pendingOwnerName = null

            if (commitResult.isSuccess) {
                withContext(NonCancellable) {
                    analyticsRepository.setLiteMode(true)
                    analyticsRepository.notifyLiteImportDone()
                }
                prefs.edit().putString(LAST_OWNER_KEY, ownerName).apply()
                _state.update { it.copy(isLoading = false, isComplete = true) }
            } else {
                _state.update { it.copy(isLoading = false, error = importErrorMessage(commitResult.exceptionOrNull())) }
            }
        }

        private fun importErrorMessage(error: Throwable?): String =
            when (error) {
                null -> context.getString(R.string.error_unknown_simple)
                is LiteZipSourceUnavailableException -> context.getString(R.string.error_open_file)
                else -> context.getString(R.string.error_unknown, importErrorDetail(error))
            }

        fun consumeImportComplete() {
            _state.update { state ->
                if (state.isComplete) state.copy(isComplete = false) else state
            }
        }

        private fun startForegroundService() {
            val intent =
                Intent(context, LiteImportService::class.java)
                    .setAction(LiteImportService.ACTION_START)
            LiteImportService.isForeground.value = false
            foregroundServiceRequested =
                try {
                    context.startForegroundService(intent)
                    true
                } catch (e: Exception) {
                    // The import can still run without the notification: do not take the app down.
                    DebugLogManager.log("LiteImport.startForegroundService failed | ${importErrorDetail(e)}", e)
                    false
                }
        }

        /**
         * startForegroundService() obliges the service to call startForeground(). Stopping it before it
         * did (a fast or immediately failing import) makes Android crash the app, so wait for it first.
         */
        private suspend fun stopForegroundService() {
            try {
                if (foregroundServiceRequested) {
                    withContext(NonCancellable) {
                        withTimeoutOrNull(FOREGROUND_START_WAIT_MS) { LiteImportService.isForeground.first { it } }
                    }
                }
            } finally {
                foregroundServiceRequested = false
                context.stopService(Intent(context, LiteImportService::class.java))
            }
        }
    }

data class LiteSetupState(
    val isLoading: Boolean = false,
    val isComplete: Boolean = false,
    val error: String? = null,
    val selectedZipUri: Uri? = null,
    val identifiedSenders: List<String> = emptyList(),
    val showSenderSelection: Boolean = false,
    val mergePrompt: ZipMergePrompt? = null,
    val progressPercent: Float = 0f,
    val progressLabel: String = "",
)
