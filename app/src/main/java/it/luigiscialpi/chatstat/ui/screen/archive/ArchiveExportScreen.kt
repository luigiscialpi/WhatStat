package it.luigiscialpi.chatstat.ui.screen.archive

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import it.luigiscialpi.chatstat.R
import it.luigiscialpi.chatstat.data.archive.ArchiveExportJob
import it.luigiscialpi.chatstat.data.archive.ArchiveExportJobState
import it.luigiscialpi.chatstat.data.archive.ArchiveExportProgress
import it.luigiscialpi.chatstat.data.archive.ArchiveExportStage
import it.luigiscialpi.chatstat.data.archive.ArchiveExportSummary
import it.luigiscialpi.chatstat.data.archive.ArchiveMediaType
import it.luigiscialpi.chatstat.data.archive.ArchiveSource
import it.luigiscialpi.chatstat.data.archive.ArchiveVolumeRole
import it.luigiscialpi.chatstat.ui.component.SimpleScreenHeader
import java.util.Locale
import kotlin.math.roundToInt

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
    val running = state.jobState as? ArchiveExportJobState.Running
    val awaitingConfirmation = state.jobState as? ArchiveExportJobState.AwaitingConfirmation
    val isBusy = running != null || awaitingConfirmation != null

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
                context.getString(R.string.archive_export_success),
                Toast.LENGTH_LONG,
            ).show()
            viewModel.consumeCompletion()
        }
    }

    if (awaitingConfirmation != null) {
        ExportSummaryDialog(
            summary = awaitingConfirmation.summary,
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

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState()),
    ) {
        SimpleScreenHeader(
            title = stringResource(R.string.archive_export_title),
            onBack = onNavigateBack,
        )

        Column(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(R.string.archive_export_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors =
                    CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.archive_export_requirements_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.archive_export_requirement_receiver),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.archive_export_requirement_usb),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.archive_export_requirement_folder),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.archive_export_requirement_transfer),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.archive_export_requirement_time),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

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
                    colors =
                        CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                        ),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = errorText,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        TextButton(onClick = viewModel::dismissError) {
                            Text(stringResource(R.string.dialog_close))
                        }
                    }
                }
            }

            if (running != null) {
                ExportProgressCard(progress = running.progress)
            }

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
                        onDelete = { viewModel.deleteJob(job) },
                    )
                }
            }

            Text(
                text = stringResource(R.string.archive_export_source_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            state.availableSources.forEach { source ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = state.selectedSource == source,
                        onClick = { viewModel.selectSource(source) },
                        enabled = !isBusy,
                    )
                    Text(
                        text =
                            stringResource(
                                if (source == ArchiveSource.ROOT) {
                                    R.string.archive_export_source_root
                                } else {
                                    R.string.archive_export_source_lite
                                },
                            ),
                    )
                }
            }

            Text(
                text = stringResource(R.string.archive_export_chats_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text =
                            if (state.chats.isNotEmpty() && state.selectedChatIds.size == state.chats.size) {
                                stringResource(R.string.archive_export_chats_all, state.chats.size)
                            } else {
                                stringResource(
                                    R.string.archive_export_chats_selected_count,
                                    state.selectedChatIds.size,
                                    state.chats.size,
                                )
                            },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (state.selectedChatIds.size < state.chats.size) {
                        Text(
                            text = stringResource(R.string.archive_export_chats_partial_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(
                        onClick = { showChatPicker = true },
                        enabled = !isBusy && state.chats.isNotEmpty(),
                    ) {
                        Text(stringResource(R.string.archive_export_chats_choose))
                    }
                }
            }

            TextButton(onClick = { showAdvanced = !showAdvanced }) {
                Text(
                    stringResource(
                        if (showAdvanced) {
                            R.string.archive_export_advanced_hide
                        } else {
                            R.string.archive_export_advanced_show
                        },
                    ),
                )
            }
            if (showAdvanced) {
                Text(
                    text = stringResource(R.string.archive_export_period_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !state.isLastThirtyDays,
                        onClick = { viewModel.setLastThirtyDays(false) },
                        enabled = !isBusy,
                        label = { Text(stringResource(R.string.archive_export_period_all)) },
                    )
                    FilterChip(
                        selected = state.isLastThirtyDays,
                        onClick = { viewModel.setLastThirtyDays(true) },
                        enabled = !isBusy,
                        label = { Text(stringResource(R.string.archive_export_period_30_days)) },
                    )
                }

                Text(
                    text = stringResource(R.string.archive_export_media_types_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                ArchiveMediaType.entries.forEach { mediaType ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = mediaType in state.mediaTypes,
                            onCheckedChange = { viewModel.toggleMediaType(mediaType) },
                            enabled = !isBusy,
                        )
                        Text(text = mediaTypeLabel(mediaType))
                    }
                }

                Text(
                    text = stringResource(R.string.archive_export_volume_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        500L * 1024L * 1024L,
                        1024L * 1024L * 1024L,
                        2L * 1024L * 1024L * 1024L,
                        3584L * 1024L * 1024L,
                    ).forEach { volumeBytes ->
                        FilterChip(
                            selected = state.maxVolumeBytes == volumeBytes,
                            onClick = { viewModel.setMaxVolumeBytes(volumeBytes) },
                            enabled = !isBusy,
                            label = {
                                if (volumeBytes == 500L * 1024L * 1024L) {
                                    Text(
                                        stringResource(
                                            R.string.archive_export_volume_mb,
                                            500,
                                        ),
                                    )
                                } else if (volumeBytes == 3584L * 1024L * 1024L) {
                                    Text(stringResource(R.string.archive_export_volume_gb_35))
                                } else {
                                    Text(
                                        stringResource(
                                            R.string.archive_export_volume_gb,
                                            (volumeBytes / (1024L * 1024L * 1024L)).coerceAtLeast(1),
                                        ),
                                    )
                                }
                            },
                        )
                    }
                }
            }

            Text(
                text = stringResource(R.string.archive_export_pc_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            ReceiverGuideCard()
            OutlinedTextField(
                value = port,
                onValueChange = { port = it.filter { char -> char.isDigit() }.take(5) },
                label = { Text(stringResource(R.string.archive_export_port)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                enabled = running == null,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = pairingCode,
                onValueChange = { pairingCode = it.filter { char -> char.isDigit() }.take(8) },
                label = { Text(stringResource(R.string.archive_export_code)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                enabled = !isBusy,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = state.encryptArchive,
                    onCheckedChange = viewModel::setEncryptArchive,
                    enabled = !isBusy,
                )
                Text(stringResource(R.string.archive_export_encrypt_toggle))
            }
            if (state.encryptArchive || state.resumableJobs.any { it.encrypted }) {
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text(stringResource(R.string.archive_export_passphrase)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (state.encryptArchive) {
                OutlinedTextField(
                    value = confirmPassphrase,
                    onValueChange = { confirmPassphrase = it },
                    label = { Text(stringResource(R.string.archive_export_passphrase_confirm)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth(),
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
                        state.selectedSource != null &&
                        state.selectedChatIds.isNotEmpty() &&
                        state.mediaTypes.isNotEmpty(),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(56.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Upload,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.archive_export_start))
            }
        }
    }
}

@Composable
private fun ExportProgressCard(progress: ArchiveExportProgress) {
    val label =
        when (progress.stage) {
            ArchiveExportStage.PLANNING ->
                stringResource(R.string.archive_export_notification_planning)
            ArchiveExportStage.AWAITING_CONFIRMATION ->
                stringResource(R.string.archive_export_notification_awaiting_confirmation)
            ArchiveExportStage.MEDIA ->
                stringResource(R.string.archive_export_notification_media, progress.volumeIndex ?: 1)
            ArchiveExportStage.CORE_PREPARATION ->
                stringResource(R.string.archive_export_notification_core_preparation)
            ArchiveExportStage.CORE ->
                stringResource(R.string.archive_export_notification_core)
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
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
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
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onResume,
                    enabled = enabled && port.isNotBlank() && pairingCode.isNotBlank(),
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

@Composable
private fun mediaTypeLabel(mediaType: ArchiveMediaType): String =
    stringResource(
        when (mediaType) {
            ArchiveMediaType.IMAGE -> R.string.archive_export_media_image
            ArchiveMediaType.VIDEO -> R.string.archive_export_media_video
            ArchiveMediaType.AUDIO -> R.string.archive_export_media_audio
            ArchiveMediaType.OTHER -> R.string.archive_export_media_other
        },
    )

private fun toMegabytes(bytes: Long): Long {
    val megabyte = 1024L * 1024L
    return bytes / megabyte + if (bytes % megabyte == 0L) 0L else 1L
}

@Composable
private fun ExportSummaryDialog(
    summary: ArchiveExportSummary,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val etaLabel = formatEstimatedDuration(summary.estimatedDurationMs)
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
                Text(
                    text =
                        stringResource(
                            R.string.archive_export_summary_pc_free,
                            formatSummarySize(summary.receiverFreeBytes),
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text(stringResource(R.string.archive_export_summary_continue))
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

private fun formatSummarySize(bytes: Long): String {
    val gigabyte = 1024.0 * 1024.0 * 1024.0
    if (bytes >= gigabyte) {
        return String.format(Locale.getDefault(), "%.2f GB", bytes / gigabyte)
    }
    val megabyte = 1024.0 * 1024.0
    return String.format(Locale.getDefault(), "%.1f MB", bytes / megabyte)
}
