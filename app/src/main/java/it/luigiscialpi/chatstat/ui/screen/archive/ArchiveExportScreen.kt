package it.luigiscialpi.chatstat.ui.screen.archive

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
@Suppress("FunctionName")
fun ArchiveExportScreen(
    onNavigateBack: () -> Unit,
    viewModel: ArchiveExportViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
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
                context.getString(R.string.archive_export_success),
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

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.archive_export_source_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(ArchiveSource.LITE, ArchiveSource.ROOT).forEach { source ->
                                val isAvailable = source in state.availableSources
                                ExportSourceOption(
                                    source = source,
                                    selected = state.selectedSource == source,
                                    enabled = !isBusy && isAvailable,
                                    onClick = { viewModel.selectSource(source) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        HorizontalDivider()
                        Text(
                            text = stringResource(R.string.archive_export_chats_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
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
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.archive_export_chats_choose))
                        }
                    }
                }

                ArchiveAccordionCard(
                    title = stringResource(R.string.archive_export_advanced_show),
                    expanded = showAdvanced,
                    onToggle = { showAdvanced = !showAdvanced },
                ) {
                    Text(
                        text = stringResource(R.string.archive_export_period_title),
                        style = MaterialTheme.typography.titleSmall,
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
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    ArchiveMediaType.entries.forEach { mediaType ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .toggleable(
                                        value = mediaType in state.mediaTypes,
                                        enabled = !isBusy,
                                        role = Role.Checkbox,
                                        onValueChange = { viewModel.toggleMediaType(mediaType) },
                                    ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = mediaType in state.mediaTypes,
                                onCheckedChange = null,
                                enabled = !isBusy,
                            )
                            Text(text = mediaTypeLabel(mediaType))
                        }
                    }
                    Text(
                        text = stringResource(R.string.archive_export_volume_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    listOf(
                        500L * 1024L * 1024L,
                        1024L * 1024L * 1024L,
                        2L * 1024L * 1024L * 1024L,
                        3584L * 1024L * 1024L,
                    ).forEach { volumeBytes ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .selectable(
                                        selected = state.maxVolumeBytes == volumeBytes,
                                        enabled = !isBusy,
                                        role = Role.RadioButton,
                                        onClick = { viewModel.setMaxVolumeBytes(volumeBytes) },
                                    ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = state.maxVolumeBytes == volumeBytes,
                                onClick = null,
                                enabled = !isBusy,
                            )
                            Text(volumeSizeLabel(volumeBytes))
                        }
                    }
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.archive_export_pc_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        ReceiverGuideAccordion(importing = false)
                        Text(
                            text = stringResource(R.string.archive_export_requirement_folder),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = port,
                            onValueChange = { port = it.filter(Char::isDigit).take(5) },
                            label = { Text(stringResource(R.string.archive_export_port)) },
                            keyboardOptions =
                                KeyboardOptions(
                                    keyboardType = KeyboardType.Number,
                                    imeAction = ImeAction.Next,
                                ),
                            keyboardActions =
                                KeyboardActions(
                                    onNext = { focusManager.moveFocus(FocusDirection.Down) },
                                ),
                            singleLine = true,
                            enabled = !isBusy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = pairingCode,
                            onValueChange = { pairingCode = it.filter(Char::isDigit).take(8) },
                            label = { Text(stringResource(R.string.archive_export_code)) },
                            keyboardOptions =
                                KeyboardOptions(
                                    keyboardType = KeyboardType.Number,
                                    imeAction = ImeAction.Done,
                                ),
                            keyboardActions =
                                KeyboardActions(
                                    onDone = { focusManager.clearFocus() },
                                ),
                            singleLine = true,
                            enabled = !isBusy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.archive_export_protection_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .toggleable(
                                        value = state.encryptArchive,
                                        enabled = !isBusy,
                                        role = Role.Switch,
                                        onValueChange = viewModel::setEncryptArchive,
                                    ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.archive_export_encrypt_toggle),
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Switch(
                                checked = state.encryptArchive,
                                onCheckedChange = null,
                                enabled = !isBusy,
                            )
                        }
                        if (state.encryptArchive || hasEncryptedJobs) {
                            if (!state.encryptArchive) {
                                Text(
                                    text = stringResource(R.string.archive_export_resume_passphrase_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            OutlinedTextField(
                                value = passphrase,
                                onValueChange = { passphrase = it },
                                label = { Text(stringResource(R.string.archive_export_passphrase)) },
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions =
                                    KeyboardOptions(
                                        keyboardType = KeyboardType.Password,
                                        imeAction = if (state.encryptArchive) ImeAction.Next else ImeAction.Done,
                                    ),
                                keyboardActions =
                                    KeyboardActions(
                                        onNext = { focusManager.moveFocus(FocusDirection.Down) },
                                        onDone = { focusManager.clearFocus() },
                                    ),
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
                                keyboardOptions =
                                    KeyboardOptions(
                                        keyboardType = KeyboardType.Password,
                                        imeAction = ImeAction.Done,
                                    ),
                                keyboardActions =
                                    KeyboardActions(
                                        onDone = { focusManager.clearFocus() },
                                    ),
                                singleLine = true,
                                enabled = !isBusy,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = stringResource(R.string.archive_export_passphrase_disclosure),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.archive_export_guide_plaintext),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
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
                    ExportProgressCard(progress = running.progress)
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
                    Text(stringResource(R.string.archive_export_prepare))
                }
            }
        }
    }
}

@Composable
private fun ExportSourceOption(
    source: ArchiveSource,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val containerColor =
        when {
            selected -> MaterialTheme.colorScheme.primaryContainer
            enabled -> MaterialTheme.colorScheme.surfaceContainer
            else -> MaterialTheme.colorScheme.surface
        }
    val borderColor =
        when {
            selected -> MaterialTheme.colorScheme.primary
            enabled -> MaterialTheme.colorScheme.outlineVariant
            else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.38f)
        }
    val labelColor =
        when {
            selected -> MaterialTheme.colorScheme.onPrimaryContainer
            enabled -> MaterialTheme.colorScheme.onSurface
            else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        }
    val sourceLabel =
        stringResource(
            if (source == ArchiveSource.ROOT) {
                R.string.archive_export_source_root
            } else {
                R.string.archive_export_source_lite
            },
        )
    Card(
        modifier =
            modifier
                .heightIn(min = 64.dp)
                .selectable(
                    selected = selected,
                    enabled = enabled,
                    role = Role.RadioButton,
                    onClick = onClick,
                ),
        border = BorderStroke(1.dp, borderColor),
        colors = CardDefaults.cardColors(containerColor = containerColor),
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = selected, onClick = null, enabled = enabled)
                Text(
                    text = sourceLabel,
                    style = MaterialTheme.typography.titleSmall,
                    color = labelColor,
                )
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
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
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

@Composable
private fun volumeSizeLabel(volumeBytes: Long): String =
    when (volumeBytes) {
        500L * 1024L * 1024L -> stringResource(R.string.archive_export_volume_mb, 500)
        3584L * 1024L * 1024L -> stringResource(R.string.archive_export_volume_gb_35)
        else ->
            stringResource(
                R.string.archive_export_volume_gb,
                (volumeBytes / (1024L * 1024L * 1024L)).coerceAtLeast(1),
            )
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
            Button(onClick = onConfirm) {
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

private fun formatSummarySize(bytes: Long): String {
    val gigabyte = 1024.0 * 1024.0 * 1024.0
    if (bytes >= gigabyte) {
        return String.format(Locale.getDefault(), "%.2f GB", bytes / gigabyte)
    }
    val megabyte = 1024.0 * 1024.0
    return String.format(Locale.getDefault(), "%.1f MB", bytes / megabyte)
}
