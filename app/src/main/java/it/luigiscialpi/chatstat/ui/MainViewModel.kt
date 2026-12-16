package it.luigiscialpi.chatstat.ui

import android.app.Activity
import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import it.luigiscialpi.chatstat.ads.AdsRepository
import it.luigiscialpi.chatstat.ads.AdsUiState
import it.luigiscialpi.chatstat.data.preferences.BadgeUnlockStore
import it.luigiscialpi.chatstat.data.repository.AnalyticsRepository
import it.luigiscialpi.chatstat.data.repository.WhatsAppRepository
import it.luigiscialpi.chatstat.data.store.AppPreferencesStore
import it.luigiscialpi.chatstat.data.store.ThemeMode
import it.luigiscialpi.chatstat.telemetry.TelemetryRepository
import it.luigiscialpi.chatstat.update.ForceUpdateState
import it.luigiscialpi.chatstat.update.RemoteWarningAction
import it.luigiscialpi.chatstat.update.RemoteWarningState
import it.luigiscialpi.chatstat.update.UpdateGate
import it.luigiscialpi.chatstat.worker.MonthlyReminderWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

@HiltViewModel
class MainViewModel
    @Inject
    constructor(
        private val analyticsRepository: AnalyticsRepository,
        private val whatsAppRepository: WhatsAppRepository,
        private val appPreferencesStore: AppPreferencesStore,
        private val adsRepository: AdsRepository,
        private val telemetryRepository: TelemetryRepository,
        private val updateGate: UpdateGate,
        @ApplicationContext private val context: Context,
        private val badgeUnlockStore: BadgeUnlockStore,
    ) : ViewModel() {
        val isLiteMode: StateFlow<Boolean> = analyticsRepository.isLiteMode
        val adsUiState: StateFlow<AdsUiState> = adsRepository.uiState
        private val _globalCallsAvailable = MutableStateFlow(false)
        val globalCallsAvailable: StateFlow<Boolean> = _globalCallsAvailable.asStateFlow()

        val themeMode: StateFlow<ThemeMode> =
            appPreferencesStore.themeMode.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = ThemeMode.SYSTEM,
            )

        val appLanguage: StateFlow<String> =
            appPreferencesStore.language.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = "system",
            )

        val hasSeenTutorial: StateFlow<Boolean> =
            appPreferencesStore.hasSeenTutorial.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = true,
            )

        val monthlyReminderEnabled: StateFlow<Boolean> =
            appPreferencesStore.monthlyReminderEnabled.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = true,
            )

        private val _showTutorial = MutableStateFlow(false)
        val showTutorial: StateFlow<Boolean> = _showTutorial.asStateFlow()

        private val _forceUpdateState = MutableStateFlow<ForceUpdateState>(ForceUpdateState.Idle)
        val forceUpdateState: StateFlow<ForceUpdateState> = _forceUpdateState.asStateFlow()

        private val _remoteWarningState = MutableStateFlow<RemoteWarningState>(RemoteWarningState.Hidden)
        val remoteWarningState: StateFlow<RemoteWarningState> = _remoteWarningState.asStateFlow()

        val telemetryReady: StateFlow<Boolean> = telemetryRepository.isReady
        private var globalCallsAvailabilityJob: Job? = null

        init {
            viewModelScope.launch {
                combine(analyticsRepository.isLiteMode, analyticsRepository.liteCacheVersion) { _, version -> version }
                    .collect { refreshGlobalCallsAvailability() }
            }
        }

        fun refreshGlobalCallsAvailability() {
            globalCallsAvailabilityJob?.cancel()
            _globalCallsAvailable.value = false
            globalCallsAvailabilityJob =
                viewModelScope.launch {
                    updateGlobalCallsAvailability()
                }
        }

        private suspend fun updateGlobalCallsAvailability() {
            try {
                _globalCallsAvailable.value = analyticsRepository.hasCallStats()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to check global call availability", e)
                _globalCallsAvailable.value = false
            }
        }

        fun initializeTelemetry() {
            telemetryRepository.initialize()
        }

        fun checkForUpdate() {
            if (_forceUpdateState.value is ForceUpdateState.Required) return
            updateGate.check { customMessage ->
                _forceUpdateState.value = ForceUpdateState.Required(customMessage)
            }
        }

        fun startForceUpdate(activity: Activity) {
            updateGate.startForceUpdate(activity)
        }

        fun checkRemoteWarning() {
            if (_forceUpdateState.value is ForceUpdateState.Required) return
            if (_remoteWarningState.value is RemoteWarningState.Visible) return
            val payload = updateGate.getRemoteWarning() ?: return
            _remoteWarningState.value = RemoteWarningState.Visible(payload)
        }

        fun dismissRemoteWarning() {
            _remoteWarningState.value = RemoteWarningState.Hidden
        }

        fun executeRemoteWarningAction(
            activity: Activity,
            action: RemoteWarningAction,
        ) {
            val current = _remoteWarningState.value
            if (current !is RemoteWarningState.Visible) return
            updateGate.executeWarningAction(activity, current.payload, action)
            _remoteWarningState.value = RemoteWarningState.Hidden
        }

        fun trackAppOpen() {
            telemetryRepository.trackAppOpen()
        }

        fun incrementAppLaunchCount() {
            viewModelScope.launch {
                appPreferencesStore.incrementAppLaunchCount()
            }
        }

        fun trackScreenView(
            screenName: String,
            graphName: String,
        ) {
            telemetryRepository.trackScreenView(screenName, graphName)
        }

        fun trackClick(
            screenName: String,
            ctaName: String,
            section: String,
        ) {
            telemetryRepository.trackClick(screenName, ctaName, section)
        }

        private companion object {
            const val TAG = "MainViewModel"
        }

        fun trackAnalysisEvent(
            eventName: String,
            flowType: String,
            source: String,
        ) {
            telemetryRepository.trackAnalysisEvent(eventName, flowType, source)
        }

        fun trackScreenTime(
            screenName: String,
            stayMs: Long,
        ) {
            telemetryRepository.trackScreenTime(screenName, stayMs)
        }

        fun setThemeMode(mode: ThemeMode) {
            viewModelScope.launch {
                appPreferencesStore.setThemeMode(mode)
            }
        }

        fun setAppLanguage(lang: String) {
            viewModelScope.launch {
                appPreferencesStore.setLanguage(lang)
            }
        }

        fun setMonthlyReminderEnabled(enabled: Boolean) {
            viewModelScope.launch {
                appPreferencesStore.setMonthlyReminderEnabled(enabled)
                if (enabled) {
                    MonthlyReminderWorker.schedule(context)
                } else {
                    MonthlyReminderWorker.cancel(context)
                }
            }
        }

        fun recordAppActive() {
            viewModelScope.launch {
                appPreferencesStore.recordAppActive()
            }
        }

        private val _incomingZipUri = MutableStateFlow<String?>(null)
        val incomingZipUri: StateFlow<String?> = _incomingZipUri.asStateFlow()

        fun setIncomingZipUri(uri: String?) {
            _incomingZipUri.value = uri
        }

        fun requestTutorial() {
            _showTutorial.value = true
        }

        fun dismissTutorial() {
            _showTutorial.value = false
        }

        fun completeTutorial() {
            viewModelScope.launch {
                appPreferencesStore.setTutorialSeen(true)
                _showTutorial.value = false
            }
        }

        fun requestAdsConsent(activity: Activity) {
            adsRepository.requestConsent(activity)
        }

        fun showAdsPrivacyOptions(activity: Activity) {
            adsRepository.showPrivacyOptions(activity)
        }

        fun dismissAdsMessage() {
            adsRepository.clearMessage()
        }

        fun tryShowInterstitialAfterLongOperation(
            activity: Activity,
            source: String,
        ): Boolean {
            return adsRepository.tryShowInterstitialAfterLongOperation(activity, source)
        }

        fun requestRewardedTabsUnlock(
            activity: Activity,
            source: String,
            onResult: (Boolean) -> Unit,
        ) {
            adsRepository.requestRewardedTabsUnlock(activity, source, onResult)
        }

        fun requestRewardedPredictionUnlock(
            activity: Activity,
            source: String,
            onResult: (Boolean) -> Unit,
        ) {
            adsRepository.requestRewardedPredictionUnlock(activity, source, onResult)
        }

        fun requestRewardedAdsFreeUnlock(
            activity: Activity,
            source: String,
            onResult: (Boolean) -> Unit,
        ) {
            adsRepository.requestRewardedAdsFreeUnlock(activity, source, onResult)
        }

        fun refreshRewardedInsightsLockState() {
            adsRepository.refreshRewardedInsightsLockState()
        }

        fun resetLiteMode() {
            analyticsRepository.resetLiteMode()
        }

        private val _resetComplete = MutableSharedFlow<Unit>()
        val resetComplete = _resetComplete.asSharedFlow()

        fun fullReset(
            clearRoot: Boolean,
            clearLite: Boolean,
        ) {
            viewModelScope.launch {
                withContext(Dispatchers.IO) {
                    if (clearRoot) {
                        whatsAppRepository.cleanup()
                        File(context.filesDir, "avatars").deleteRecursively()
                        badgeUnlockStore.clear(isLiteMode = false)
                    }
                    if (clearLite) {
                        analyticsRepository.fullResetLiteMode()
                        badgeUnlockStore.clear(isLiteMode = true)
                    }
                }
                _resetComplete.emit(Unit)
            }
        }
    }
