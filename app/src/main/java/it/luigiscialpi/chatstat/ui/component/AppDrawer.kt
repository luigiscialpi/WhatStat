package it.luigiscialpi.chatstat.ui.component

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.BrightnessMedium
import androidx.compose.material.icons.outlined.Cached
import androidx.compose.material.icons.outlined.Feedback
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import it.luigiscialpi.chatstat.BuildConfig
import it.luigiscialpi.chatstat.MainActivity
import it.luigiscialpi.chatstat.R
import it.luigiscialpi.chatstat.data.store.ThemeMode
import it.luigiscialpi.chatstat.telemetry.TrackOverlayView
import it.luigiscialpi.chatstat.ui.MainViewModel
import it.luigiscialpi.chatstat.ui.feedback.FeedbackViewModel
import kotlinx.coroutines.launch

val LocalDrawerState = compositionLocalOf<DrawerState> { error("No DrawerState provided") }

@Composable
@Suppress("FunctionName")
fun AppDrawerContent(
    isOnSetupScreen: Boolean = false,
    onNavigateToSetup: () -> Unit = {},
    onNavigateToArchiveImport: () -> Unit = {},
    onNavigateToArchiveExport: () -> Unit = {},
    mainViewModel: MainViewModel = hiltViewModel(),
    feedbackViewModel: FeedbackViewModel = hiltViewModel(),
) {
    val themeMode by mainViewModel.themeMode.collectAsState()
    val appLanguage by mainViewModel.appLanguage.collectAsState()
    val isLiteMode by mainViewModel.isLiteMode.collectAsState()
    val adsUiState by mainViewModel.adsUiState.collectAsState()
    val unreadReply by feedbackViewModel.unreadReply.collectAsState()
    val monthlyReminderEnabled by mainViewModel.monthlyReminderEnabled.collectAsState()
    val context = LocalContext.current

    var showThemeDialog by remember { mutableStateOf(false) }
    var showLanguageDialog by remember { mutableStateOf(false) }
    var showCacheDialog by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }
    var showFeedbackDialog by remember { mutableStateOf(false) }

    val drawerState = LocalDrawerState.current
    val coroutineScope = rememberCoroutineScope()

    fun closeDrawer() {
        coroutineScope.launch { drawerState.close() }
    }

    ModalDrawerSheet(
        modifier = Modifier.width(300.dp),
    ) {
        Column(modifier = Modifier.fillMaxHeight()) {
            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = stringResource(R.string.drawer_app_name),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(vertical = 16.dp),
                )

                HorizontalDivider(modifier = Modifier.padding(bottom = 8.dp))

                DrawerItem(
                    icon = Icons.Outlined.BrightnessMedium,
                    label = stringResource(R.string.whatstat_drawer_theme),
                    onClick = {
                        mainViewModel.trackClick("drawer", "theme", "preferences")
                        showThemeDialog = true
                        closeDrawer()
                    },
                )

                DrawerItem(
                    icon = Icons.Outlined.Language,
                    label = stringResource(R.string.whatstat_drawer_language),
                    onClick = {
                        mainViewModel.trackClick("drawer", "language", "preferences")
                        showLanguageDialog = true
                        closeDrawer()
                    },
                )

                if (adsUiState.areAdsEnabled || adsUiState.rewardedAdsFreeUnlocked) {
                    val adsFreeLabel =
                        if (adsUiState.rewardedAdsFreeUnlocked) {
                            val remainingMs = adsUiState.rewardedAdsFreeUnlockedUntilMs - System.currentTimeMillis()
                            val remainingHours = (remainingMs / (60 * 60 * 1000L) + 1).coerceAtLeast(1)
                            stringResource(R.string.drawer_ads_free_unlocked_active, remainingHours)
                        } else {
                            stringResource(R.string.drawer_ads_free_unlock)
                        }
                    DrawerItem(
                        icon = Icons.Outlined.VisibilityOff,
                        label = adsFreeLabel,
                        onClick = {
                            mainViewModel.trackClick("drawer", "ads_free_unlock", "monetization")
                            if (adsUiState.rewardedAdsFreeUnlocked) {
                                Toast
                                    .makeText(
                                        context,
                                        context.getString(R.string.drawer_ads_free_already_active_toast),
                                        Toast.LENGTH_LONG,
                                    ).show()
                            } else {
                                val activity = context.findActivity()
                                if (activity != null) {
                                    mainViewModel.requestRewardedAdsFreeUnlock(
                                        activity = activity,
                                        source = "drawer",
                                    ) { unlocked ->
                                        val msgRes =
                                            if (unlocked) {
                                                R.string.rewarded_unlock_ads_free_success_toast
                                            } else {
                                                R.string.rewarded_unlock_not_available_toast
                                            }
                                        Toast.makeText(context, context.getString(msgRes), Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                            closeDrawer()
                        },
                    )
                }

                DrawerSwitchItem(
                    icon = Icons.Outlined.NotificationsActive,
                    label = stringResource(R.string.drawer_monthly_reminder),
                    checked = monthlyReminderEnabled,
                    onCheckedChange = { enabled ->
                        mainViewModel.trackClick("drawer", "monthly_reminder_toggle", "preferences")
                        mainViewModel.setMonthlyReminderEnabled(enabled)
                    },
                )

                DrawerItem(
                    icon = Icons.Outlined.Feedback,
                    label = stringResource(R.string.drawer_feedback),
                    badge = if (unreadReply != null) "!" else null,
                    onClick = {
                        mainViewModel.trackClick("drawer", "feedback", "help")
                        showFeedbackDialog = true
                        closeDrawer()
                    },
                )

                DrawerItem(
                    icon = Icons.AutoMirrored.Outlined.HelpOutline,
                    label = stringResource(R.string.drawer_tutorial),
                    onClick = {
                        mainViewModel.trackClick("drawer", "tutorial", "help")
                        mainViewModel.requestTutorial()
                        closeDrawer()
                    },
                )
            }

            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                if (adsUiState.isPrivacyOptionsRequired) {
                    DrawerItem(
                        icon = Icons.Outlined.Info,
                        label = stringResource(R.string.drawer_ads_privacy_options),
                        onClick = {
                            mainViewModel.trackClick("drawer", "ads_privacy_options", "privacy")
                            val activity = context.findActivity()
                            if (activity != null) {
                                mainViewModel.showAdsPrivacyOptions(activity)
                            }
                            closeDrawer()
                        },
                    )
                }

                DrawerItem(
                    icon = Icons.Outlined.FolderOpen,
                    label = stringResource(R.string.archive_import_entry),
                    onClick = {
                        mainViewModel.trackClick("drawer", "archive_import", "maintenance")
                        closeDrawer()
                        onNavigateToArchiveImport()
                    },
                )

                DrawerItem(
                    icon = Icons.Outlined.Upload,
                    label = stringResource(R.string.archive_export_entry),
                    onClick = {
                        mainViewModel.trackClick("drawer", "archive_export", "maintenance")
                        closeDrawer()
                        onNavigateToArchiveExport()
                    },
                )

                DrawerItem(
                    icon = Icons.Outlined.Cached,
                    label = stringResource(R.string.whatstat_drawer_cache),
                    onClick = {
                        mainViewModel.trackClick("drawer", "clear_cache", "maintenance")
                        showCacheDialog = true
                        closeDrawer()
                    },
                )

                HorizontalDivider(modifier = Modifier.padding(top = 8.dp, bottom = 8.dp))

                DrawerItem(
                    icon = Icons.Outlined.Info,
                    label = stringResource(R.string.whatstat_drawer_about),
                    onClick = {
                        mainViewModel.trackClick("drawer", "about", "info")
                        showAboutDialog = true
                        closeDrawer()
                    },
                )
            }
        }
    }

    if (showThemeDialog) {
        ThemeSelectionDialog(
            currentMode = themeMode,
            onModeSelected = {
                mainViewModel.setThemeMode(it)
                showThemeDialog = false
            },
            onDismiss = { showThemeDialog = false },
        )
    }

    if (showLanguageDialog) {
        LanguageSelectionDialog(
            currentLang = appLanguage,
            onLangSelected = { lang ->
                context
                    .getSharedPreferences(MainActivity.LANGUAGE_PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(MainActivity.LANGUAGE_PREFS_KEY, lang)
                    .commit()
                mainViewModel.setAppLanguage(lang)
                showLanguageDialog = false
                Handler(Looper.getMainLooper()).post {
                    context.findActivity()?.recreate()
                }
            },
            onDismiss = { showLanguageDialog = false },
        )
    }

    if (showCacheDialog) {
        key(appLanguage) {
            val clearMessageRes =
                when {
                    isOnSetupScreen -> R.string.dialog_clear_data_message_both
                    !isLiteMode -> R.string.dialog_clear_data_message_root
                    else -> R.string.dialog_clear_data_message_lite
                }
            val clearLite = isOnSetupScreen || isLiteMode
            val clearMessageBase = stringResource(clearMessageRes)
            val archiveResetWarning =
                if (clearLite) stringResource(R.string.archive_lite_reset_warning) else null
            val clearMessage = listOfNotNull(clearMessageBase, archiveResetWarning).joinToString("\n\n")
            AlertDialog(
                onDismissRequest = { showCacheDialog = false },
                title = { Text(stringResource(R.string.dialog_clear_cache_title)) },
                text = { Text(clearMessage) },
                confirmButton = {
                    TextButton(onClick = {
                        mainViewModel.fullReset(
                            clearRoot = isOnSetupScreen || !isLiteMode,
                            clearLite = isOnSetupScreen || isLiteMode,
                        )
                        showCacheDialog = false
                        if (!isOnSetupScreen) {
                            onNavigateToSetup()
                        }
                    }) {
                        Text(stringResource(R.string.dialog_clear))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showCacheDialog = false }) {
                        Text(stringResource(R.string.dialog_cancel))
                    }
                },
            )
        }
    }

    if (showAboutDialog) {
        key(appLanguage) {
            AlertDialog(
                onDismissRequest = { showAboutDialog = false },
                title = { Text(stringResource(R.string.dialog_about_title)) },
                text = {
                    Text(
                        stringResource(
                            R.string.dialog_about_message,
                            "${BuildConfig.VERSION_NAME} - ${BuildConfig.VERSION_CODE}",
                        ),
                    )
                },
                confirmButton = {
                    TextButton(onClick = { showAboutDialog = false }) {
                        Text(stringResource(R.string.dialog_close))
                    }
                },
            )
        }
    }

    if (showFeedbackDialog) {
        FeedbackDialog(
            initialTab = if (unreadReply != null) 1 else 0,
            isLiteMode = isLiteMode,
            onDismiss = { showFeedbackDialog = false },
            feedbackViewModel = feedbackViewModel,
        )
    }
}

@Composable
@Suppress("FunctionName")
private fun DrawerItem(
    icon: ImageVector,
    label: String,
    badge: String? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(vertical = 12.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (badge != null) {
            Box(
                modifier =
                    Modifier
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.error)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onError,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun DrawerSwitchItem(
    icon: ImageVector,
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable { onCheckedChange(!checked) }
                .padding(vertical = 12.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
@Suppress("FunctionName")
private fun ThemeSelectionDialog(
    currentMode: ThemeMode,
    onModeSelected: (ThemeMode) -> Unit,
    onDismiss: () -> Unit,
) {
    TrackOverlayView("theme_selection")
    val mainVm: MainViewModel = hiltViewModel()
    val appLang by mainVm.appLanguage.collectAsState()
    key(appLang) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.dialog_choose_theme)) },
            text = {
                Column {
                    ThemeMode.entries.forEach { mode ->
                        val text =
                            when (mode) {
                                ThemeMode.SYSTEM -> stringResource(R.string.theme_system_default)
                                ThemeMode.LIGHT -> stringResource(R.string.theme_light)
                                ThemeMode.DARK -> stringResource(R.string.theme_dark)
                            }
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { onModeSelected(mode) }
                                    .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = mode == currentMode,
                                onClick = { onModeSelected(mode) },
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(text)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.dialog_cancel))
                }
            },
        )
    }
}

@Composable
@Suppress("FunctionName")
private fun LanguageSelectionDialog(
    currentLang: String,
    onLangSelected: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    TrackOverlayView("language_selection")
    val mainVm: MainViewModel = hiltViewModel()
    val appLang by mainVm.appLanguage.collectAsState()
    key(appLang) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.dialog_choose_language)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    LanguageEntry("system", "System default", currentLang, onLangSelected)
                    LanguageEntry("en", "English", currentLang, onLangSelected)
                    LanguageEntry("it", "Italiano", currentLang, onLangSelected)
                    LanguageEntry("es", "Español", currentLang, onLangSelected)
                    LanguageEntry("fr", "Français", currentLang, onLangSelected)
                    LanguageEntry("de", "Deutsch", currentLang, onLangSelected)
                    LanguageEntry("pt_BR", "Português (BR)", currentLang, onLangSelected)
                    LanguageEntry("tr", "Türkçe", currentLang, onLangSelected)
                    LanguageEntry("hi", "हिन्दी", currentLang, onLangSelected)
                    LanguageEntry("in", "Bahasa Indonesia", currentLang, onLangSelected)
                    LanguageEntry("kk", "Қазақша", currentLang, onLangSelected)
                    LanguageEntry("ro", "Română", currentLang, onLangSelected)
                    LanguageEntry("ru", "Русский", currentLang, onLangSelected)
                }
            },
            confirmButton = {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.dialog_cancel))
                }
            },
        )
    }
}

@Composable
private fun LanguageEntry(
    code: String,
    label: String,
    currentLang: String,
    onLangSelected: (String) -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable { onLangSelected(code) }
                .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = code == currentLang,
            onClick = { onLangSelected(code) },
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(label)
    }
}

private fun Context.findActivity(): Activity? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
