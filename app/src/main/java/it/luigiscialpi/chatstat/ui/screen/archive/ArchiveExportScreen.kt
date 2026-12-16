package it.luigiscialpi.chatstat.ui.screen.archive

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import it.luigiscialpi.chatstat.R
import it.luigiscialpi.chatstat.data.archive.ArchiveExportJob
import it.luigiscialpi.chatstat.data.archive.ArchiveExportJobState
import it.luigiscialpi.chatstat.data.archive.ArchiveExportProgress
import it.luigiscialpi.chatstat.data.archive.ArchiveExportStage
import it.luigiscialpi.chatstat.data.archive.ArchiveExportSummary
import it.luigiscialpi.chatstat.data.archive.ArchiveVolumeRole
import it.luigiscialpi.chatstat.ui.component.SimpleScreenHeader
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
@Suppress("FunctionName")
fun ArchiveExportScreen(
    onNavigateBack: () -> Unit,
    viewModel: ArchiveExportViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    var port by remember { mutableStateOf("") }
    var pairingCode by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }
    var confirmPassphrase by remember { mutableStateOf("") }
    var showChatPicker by rememberSaveable { mutableStateOf(false) }
    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    var jobToDelete by remember { mutableStateOf<ArchiveExportJob?>(null) }
    val running = state.jobState as? ArchiveExportJobState.Running
    val awaitingConfirmation = state.jobState as? ArchiveExportJobState.AwaitingConfirmation
    val isBusy = running != null || awaitingConfirmation != null
    val hasEncryptedJobs = state.resumableJobs.any { it.encrypted }

    LaunchedEffect(state.jobState) {
        if (state.jobState is ArchiveExportJobState.Running ||
            state.jobState is ArchiveExportJobState.Completed
        ) {
            passphrase = ""
            confirmPassphrase = ""
        }
        val completed = (state.jobState as? ArchiveExportJobState.Completed)?.result
        if (completed != null) {
            Toast.makeText(
                context,
                context.getString(
                    if (completed.toPhone) {
                        R.string.archive_export_success_phone
                    } else {
                        R.string.archive_export_success
                    },
                ),
                Toast.LENGTH_LONG,
            ).show()
            viewModel.consumeCompletion()
        }
    }

    if (awaitingConfirmation != null) {
        ExportSummaryDialog(
            summary = awaitingConfirmation.summary,
            encrypted = state.encryptArchive,
            onConfirm = viewModel::confirmExport,
            onCancel = viewModel::cancelPendingExport,
        )
    }

    if (showChatPicker) {
        ArchiveChatPickerDialog(
            chats = state.chats,
            selectedChatIds = state.selectedChatIds,
            onToggleChat = viewModel::toggleChat,
            onSetSelected = viewModel::setChatsSelected,
            onDismiss = { showChatPicker = false },
        )
    }

    val deletingJob = jobToDelete
    if (deletingJob != null) {
        AlertDialog(
            onDismissRequest = { jobToDelete = null },
            title = { Text(stringResource(R.string.archive_export_delete_title)) },
            text = { Text(stringResource(R.string.archive_export_delete_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        jobToDelete = null
                        viewModel.deleteJob(deletingJob)
                    },
                ) {
                    Text(stringResource(R.string.archive_export_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { jobToDelete = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .imePadding()
                .navigationBarsPadding(),
    ) {
        SimpleScreenHeader(
            title = stringResource(R.string.archive_export_title),
            onBack = onNavigateBack,
        )

        Column(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = stringResource(R.string.archive_export_intro),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                ArchiveExportSourceCard(
                    state = state,
                    enabled = !isBusy,
                    onSelectSource = viewModel::selectSource,
                    onChooseChats = { showChatPicker = true },
                )

                ArchiveExportAdvancedOptions(
                    state = state,
                    enabled = !isBusy,
                    expanded = showAdvanced,
                    onToggle = { showAdvanced = !showAdvanced },
                    onLastThirtyDays = viewModel::setLastThirtyDays,
                    onToggleMediaType = viewModel::toggleMediaType,
                    onMaxVolumeBytes = viewModel::setMaxVolumeBytes,
                )

                ArchiveExportProtectionCard(
                    encrypt = state.encryptArchive,
                    hasEncryptedJobs = hasEncryptedJobs,
                    enabled = !isBusy,
                    passphrase = passphrase,
                    confirmPassphrase = confirmPassphrase,
                    onEncryptChange = viewModel::setEncryptArchive,
                    onPassphraseChange = { passphrase = it },
                    onConfirmPassphraseChange = { confirmPassphrase = it },
                )

                ArchiveExportDestinationCard(
                    destination = state.destination,
                    folder = state.folder,
                    enabled = !isBusy,
                    port = port,
                    pairingCode = pairingCode,
                    onDestinationChange = viewModel::setDestination,
                    onFolderSelected = viewModel::selectFolder,
                    onPortChange = { port = it },
                    onPairingCodeChange = { pairingCode = it },
                )

                if (state.resumableJobs.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.archive_export_resume_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    state.resumableJobs.forEach { job ->
                        ResumableExportCard(
                            job = job,
                            port = port,
                            pairingCode = pairingCode,
                            enabled = !isBusy,
                            onResume = {
                                viewModel.resumeExport(
                                    job = job,
                                    port = port,
                                    pairingCode = pairingCode,
                                    passphrase = if (job.encrypted) passphrase.toCharArray() else null,
                                )
                            },
                            onDelete = { jobToDelete = job },
                        )
                    }
                }
            }
        }

        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 2.dp,
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .padding(top = 8.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                state.error?.let { error ->
                    val errorText =
                        if (error.requiredBytes != null && error.availableBytes != null) {
                            stringResource(
                                error.messageRes,
                                toMegabytes(error.requiredBytes),
                                toMegabytes(error.availableBytes),
                            )
                        } else {
                            stringResource(error.messageRes)
                        }
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = errorText,
                                modifier = Modifier.weight(1f),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            TextButton(onClick = viewModel::dismissError) {
                                Text(stringResource(R.string.dialog_close))
                            }
                        }
                    }
                }
                if (running != null) {
                    ExportProgressCard(
                        progress = running.progress,
                        onCancel = viewModel::cancelExport,
                    )
                }
                Button(
                    onClick = {
                        viewModel.startExport(
                            port = port,
                            pairingCode = pairingCode,
                            passphrase = if (state.encryptArchive) passphrase.toCharArray() else null,
                            confirmPassphrase = if (state.encryptArchive) confirmPassphrase.toCharArray() else null,
                        )
                    },
                    enabled =
                        !isBusy &&
                            (state.destination == ArchiveExportDestination.PC || state.folder != null) &&
                            state.selectedSource != null &&
                            state.selectedChatIds.isNotEmpty() &&
                            state.mediaTypes.isNotEmpty(),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(56.dp),
                ) {
                    Text(stringResource(R.string.archive_export_prepare))
                }
            }
        }
    }
}

@Composable
private fun ExportProgressCard(
    progress: ArchiveExportProgress,
    onCancel: () -> Unit,
) {
    val label =
        when (progress.stage) {
            ArchiveExportStage.PLANNING ->
                stringResource(R.string.archive_export_notification_planning)
            ArchiveExportStage.AWAITING_CONFIRMATION ->
                stringResource(R.string.archive_export_notification_awaiting_confirmation)
            ArchiveExportStage.MEDIA ->
                stringResource(
                    if (progress.toPhone) {
                        R.string.archive_export_notification_media_phone
                    } else {
                        R.string.archive_export_notification_media
                    },
                    progress.volumeIndex ?: 1,
                )
            ArchiveExportStage.CORE_PREPARATION ->
                stringResource(R.string.archive_export_notification_core_preparation)
            ArchiveExportStage.CORE ->
                stringResource(
                    if (progress.toPhone) {
                        R.string.archive_export_notification_core_phone
                    } else {
                        R.string.archive_export_notification_core
                    },
                )
            ArchiveExportStage.COMPLETE ->
                stringResource(R.string.archive_export_notification_complete)
        }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val percent = progress.percent?.coerceIn(0f, 1f)
            if (percent != null) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = label,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Text(
                        text = stringResource(R.string.engagement_percent_value, (percent * 100).roundToInt()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
                LinearProgressIndicator(
                    progress = { percent },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (progress.toPhone && progress.stage != ArchiveExportStage.COMPLETE) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth(),
                    colors =
                        ButtonDefaults.outlinedButtonColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                        ),
                ) {
                    Text(stringResource(R.string.cancel))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResumableExportCard(
    job: ArchiveExportJob,
    port: String,
    pairingCode: String,
    enabled: Boolean,
    onResume: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.archive_export_resume_item, job.archiveId.take(8)),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text =
                    stringResource(
                        R.string.archive_export_resume_summary,
                        job.completedVolumes.count { it.role == ArchiveVolumeRole.CORE },
                        job.completedVolumes.count { it.role == ArchiveVolumeRole.MEDIA },
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text =
                    stringResource(
                        if (job.destinationTreeUri != null) {
                            R.string.archive_export_resume_on_phone
                        } else {
                            R.string.archive_export_resume_on_pc
                        },
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onResume,
                    enabled =
                        enabled &&
                            (job.destinationTreeUri != null || port.isNotBlank() && pairingCode.isNotBlank()),
                ) {
                    Text(stringResource(R.string.archive_export_resume))
                }
                OutlinedButton(
                    onClick = onDelete,
                    enabled = enabled,
                ) {
                    Text(stringResource(R.string.archive_export_delete))
                }
            }
        }
    }
}

private fun toMegabytes(bytes: Long): Long {
    val megabyte = 1024L * 1024L
    return bytes / megabyte + if (bytes % megabyte == 0L) 0L else 1L
}

@Composable
private fun ExportSummaryDialog(
    summary: ArchiveExportSummary,
    encrypted: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val etaLabel = formatEstimatedDuration(summary.estimatedDurationMs)
    val phoneSpace = summary.phoneSpace
    AlertDialog(
        onDismissRequest = {},
        title = {
            Text(stringResource(R.string.archive_export_summary_title))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.archive_export_summary_files, summary.fileCount),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text =
                        stringResource(
                            R.string.archive_export_summary_size,
                            formatSummarySize(summary.totalBytes),
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text =
                        stringResource(
                            R.string.archive_export_summary_volumes,
                            summary.totalVolumeCount,
                            summary.mediaVolumeCount,
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = stringResource(R.string.archive_export_summary_eta, etaLabel),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (phoneSpace == null) {
                    Text(
                        text =
                            stringResource(
                                R.string.archive_export_summary_pc_free,
                                formatSummarySize(summary.receiverFreeBytes),
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    Text(
                        text =
                            stringResource(
                                R.string.archive_export_summary_required,
                                formatSummarySize(phoneSpace.requiredBytes),
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text =
                            stringResource(
                                R.string.archive_export_phone_free,
                                formatSummarySize(phoneSpace.availableBytes),
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (!phoneSpace.fits) {
                        Text(
                            text =
                                stringResource(
                                    R.string.archive_export_summary_not_enough,
                                    formatSummarySize(phoneSpace.missingBytes),
                                ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                if (!encrypted) {
                    Text(
                        text = stringResource(R.string.archive_export_guide_plaintext),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = phoneSpace == null || phoneSpace.fits,
            ) {
                Text(stringResource(R.string.archive_export_start))
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun formatEstimatedDuration(durationMs: Long): String {
    val totalMinutes = (durationMs / 60_000L).toInt()
    if (totalMinutes < 1) {
        return stringResource(R.string.archive_export_summary_eta_under_minute)
    }
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return if (hours > 0) {
        stringResource(R.string.archive_export_summary_eta_hours_minutes, hours, minutes)
    } else {
        stringResource(R.string.archive_export_summary_eta_minutes, totalMinutes)
    }
}

internal fun formatSummarySize(bytes: Long): String {
    val gigabyte = 1024.0 * 1024.0 * 1024.0
    if (bytes >= gigabyte) {
        return String.format(Locale.getDefault(), "%.2f GB", bytes / gigabyte)
    }
    val megabyte = 1024.0 * 1024.0
    return String.format(Locale.getDefault(), "%.1f MB", bytes / megabyte)
}
