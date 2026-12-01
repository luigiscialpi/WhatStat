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
import it.luigiscialpi.chatstat.data.lite.LiteModeManager
import it.luigiscialpi.chatstat.data.repository.AnalyticsRepository
import it.luigiscialpi.chatstat.data.repository.WhatsAppRepository
import it.luigiscialpi.chatstat.service.LiteImportService
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class LiteSetupViewModel
    @Inject
    constructor(
        private val liteModeManager: LiteModeManager,
        private val repository: WhatsAppRepository,
        private val analyticsRepository: AnalyticsRepository,
        @ApplicationContext private val context: Context,
    ) : ViewModel() {
        companion object {
            private const val PREFS_NAME = "whatstat_lite_prefs"
            private const val LAST_OWNER_KEY = "last_owner_name"
        }

        private val _state = MutableStateFlow(LiteSetupState())
        val state: StateFlow<LiteSetupState> = _state.asStateFlow()
        private val prefs = context.getSharedPreferences(PREFS_NAME, MODE_PRIVATE)

        private var progressJob: Job? = null
        private var lastRequestedUri: String? = null
        private var lastRequestedAtMs: Long = 0L

        fun onZipSelected(uri: Uri) {
            val uriString = uri.toString()
            val now = System.currentTimeMillis()
            if (_state.value.isLoading && lastRequestedUri == uriString && (now - lastRequestedAtMs) < 5000L) {
                return
            }
            lastRequestedUri = uriString
            lastRequestedAtMs = now
            _state.update {
                it.copy(
                    selectedZipUri = uri,
                    error = null,
                    isComplete = false,
                    showSenderSelection = false,
                    identifiedSenders = emptyList(),
                    progressPercent = 0f,
                    progressLabel = "",
                )
            }
            startProcessing(uri, "Guest")
        }

        private fun startProcessing(
            uri: Uri,
            ownerName: String,
        ) {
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
                liteModeManager.importAndProcess(uri, ownerName)
                    .onSuccess { result ->
                        progressJob?.cancel()
                        stopForegroundService()
                        val rememberedOwner = prefs.getString(LAST_OWNER_KEY, null)
                        if (!rememberedOwner.isNullOrBlank() && result.identifiedSenders.contains(rememberedOwner)) {
                            _state.update {
                                it.copy(
                                    isLoading = false,
                                    showSenderSelection = false,
                                    identifiedSenders = result.identifiedSenders,
                                )
                            }
                            onSenderSelected(rememberedOwner)
                        } else {
                            _state.update {
                                it.copy(
                                    isLoading = false,
                                    showSenderSelection = true,
                                    identifiedSenders = result.identifiedSenders,
                                )
                            }
                        }
                    }
                    .onFailure { e ->
                        progressJob?.cancel()
                        stopForegroundService()
                        _state.update { it.copy(isLoading = false, error = context.getString(R.string.error_unknown_simple)) }
                    }
            }
        }

        fun onSenderSelected(name: String) {
            if (_state.value.isLoading) {
                return
            }
            _state.update {
                it.copy(
                    showSenderSelection = false,
                    isLoading = true,
                    progressPercent = 0.96f,
                    progressLabel = context.getString(R.string.lite_import_finalize_owner),
                )
            }

            viewModelScope.launch {
                val finalizeResult =
                    withContext(NonCancellable) {
                        liteModeManager.finalizeOwnerSelection(name)
                    }
                if (finalizeResult.isSuccess) {
                    withContext(NonCancellable) {
                        analyticsRepository.setLiteMode(true)
                        analyticsRepository.notifyLiteImportDone()
                    }
                    prefs.edit().putString(LAST_OWNER_KEY, name).apply()
                    stopForegroundService()
                    _state.update { it.copy(isLoading = false, isComplete = true) }
                } else {
                    stopForegroundService()
                    _state.update { it.copy(isLoading = false, error = context.getString(R.string.error_unknown_simple)) }
                }
            }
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
            context.startForegroundService(intent)
        }

        private fun stopForegroundService() {
            context.stopService(Intent(context, LiteImportService::class.java))
        }
    }

data class LiteSetupState(
    val isLoading: Boolean = false,
    val isComplete: Boolean = false,
    val error: String? = null,
    val selectedZipUri: Uri? = null,
    val identifiedSenders: List<String> = emptyList(),
    val showSenderSelection: Boolean = false,
    val progressPercent: Float = 0f,
    val progressLabel: String = "",
)
