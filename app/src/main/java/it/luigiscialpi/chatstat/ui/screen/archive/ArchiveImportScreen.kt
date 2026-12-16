package it.luigiscialpi.chatstat.ui.screen.archive

import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import it.luigiscialpi.chatstat.R
import it.luigiscialpi.chatstat.data.archive.ArchiveImportGroup
import it.luigiscialpi.chatstat.data.archive.ArchiveImportJobState
import it.luigiscialpi.chatstat.data.archive.ArchiveImportStage
import it.luigiscialpi.chatstat.data.archive.ArchiveVolumeSource
import it.luigiscialpi.chatstat.ui.component.SimpleScreenHeader
import kotlin.math.roundToInt

@Composable
@Suppress("FunctionName")
fun ArchiveImportScreen(
    onNavigateBack: () -> Unit,
    onImportComplete: () -> Unit,
    viewModel: ArchiveImportViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    var passphrasePromptRequest by remember { mutableStateOf<Pair<ArchiveImportGroup, Boolean>?>(null) }
    var passphraseInput by remember { mutableStateOf("") }
    var pcPort by remember { mutableStateOf("") }
    var pcPairingCode by remember { mutableStateOf("") }
    var selectedSourceTab by rememberSaveable { mutableIntStateOf(0) }
    val focusManager = LocalFocusManager.current
    val visibleGroups =
        remember(state.groups, selectedSourceTab) {
            state.groups.filter { group ->
                when (group.volumes.firstOrNull()?.source) {
                    is ArchiveVolumeSource.Saf -> selectedSourceTab == 0
                    is ArchiveVolumeSource.Pc -> selectedSourceTab == 1
                    null -> false
                }
            }
        }
    val picker =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenMultipleDocuments(),
            onResult = viewModel::onDocumentsSelected,
        )
    val completedResult = (state.jobState as? ArchiveImportJobState.Completed)?.result
    val jobBusy =
        state.jobState is ArchiveImportJobState.Running ||
            state.jobState is ArchiveImportJobState.AwaitingChatDecisions ||
            state.jobState is ArchiveImportJobState.AwaitingImportSelection ||
            state.jobState is ArchiveImportJobState.AwaitingOwnerSelection

    LaunchedEffect(completedResult) {
        if (completedResult?.liteModeReady == true) {
            val message =
                if (completedResult.missingMediaVolumeIndices.isEmpty()) {
                    when {
                        completedResult.skippedMediaVolumeIndices.isNotEmpty() ->
                            context.getString(
                                R.string.archive_import_skipped_media,
                                completedResult.skippedMediaVolumeIndices.joinToString(),
                            )
                        completedResult.freedMediaBytes > 0L ->
                            context.getString(
                                R.string.archive_import_success_freed,
                                Formatter.formatFileSize(context, completedResult.freedMediaBytes),
                            )
                        else ->
                            context.getString(R.string.archive_import_success)
                    }
                } else {
                    context.getString(
                        R.string.archive_import_missing_media,
                        completedResult.missingMediaVolumeIndices.joinToString(),
                    )
                }
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            viewModel.consumeCompletion()
            onImportComplete()
        }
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
            title = stringResource(R.string.archive_import_title),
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
                    text = stringResource(R.string.archive_import_intro),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    Column {
                        SecondaryScrollableTabRow(
                            selectedTabIndex = selectedSourceTab,
                            edgePadding = 0.dp,
                        ) {
                            Tab(
                                selected = selectedSourceTab == 0,
                                onClick = { if (!state.isScanning && !jobBusy) selectedSourceTab = 0 },
                                enabled = !state.isScanning && !jobBusy,
                                text = { Text(stringResource(R.string.archive_import_source_files)) },
                            )
                            Tab(
                                selected = selectedSourceTab == 1,
                                onClick = { if (!state.isScanning && !jobBusy) selectedSourceTab = 1 },
                                enabled = !state.isScanning && !jobBusy,
                                text = { Text(stringResource(R.string.archive_import_source_pc)) },
                            )
                        }
                        if (selectedSourceTab == 0) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.archive_import_files_instructions),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                OutlinedButton(
                                    onClick = { picker.launch(arrayOf("*/*")) },
                                    enabled = !state.isScanning && !jobBusy,
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .height(56.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.FolderOpen,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Spacer(Modifier.size(8.dp))
                                    Text(stringResource(R.string.archive_import_select_files))
                                }
                            }
                        } else {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.archive_import_pc_instructions),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                ReceiverGuideAccordion(importing = true)
                                OutlinedTextField(
                                    value = pcPort,
                                    onValueChange = { pcPort = it.filter(Char::isDigit).take(5) },
                                    label = { Text(stringResource(R.string.archive_import_pc_port)) },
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
                                    enabled = !state.isScanning && !jobBusy,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = pcPairingCode,
                                    onValueChange = { pcPairingCode = it.filter(Char::isDigit).take(8) },
                                    label = { Text(stringResource(R.string.archive_import_pc_code)) },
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
                                    enabled = !state.isScanning && !jobBusy,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Button(
                                    onClick = { viewModel.onPcReceiverSelected(pcPort, pcPairingCode) },
                                    enabled = !state.isScanning && !jobBusy,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(stringResource(R.string.archive_import_pc_connect))
                                }
                            }
                        }
                    }
                }

                if (state.isScanning) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.archive_import_notification_scanning),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }

                state.error?.let { error ->
                    val errorText =
                        if (error.requiredMegabytes != null && error.availableMegabytes != null) {
                            stringResource(
                                error.messageRes,
                                error.requiredMegabytes,
                                error.availableMegabytes,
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

                (state.jobState as? ArchiveImportJobState.Running)?.let { running ->
                    val progress = running.progress
                    val label =
                        when (progress.stage) {
                            ArchiveImportStage.SCANNING ->
                                stringResource(R.string.archive_import_notification_scanning)
                            ArchiveImportStage.CORE -> stringResource(R.string.archive_import_notification_core)
                            ArchiveImportStage.MEDIA ->
                                stringResource(
                                    R.string.archive_import_notification_media,
                                    progress.currentVolumeIndex ?: 0,
                                )
                            ArchiveImportStage.COMPLETE -> stringResource(R.string.archive_import_notification_core)
                        }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        val percent = progress.percent?.coerceIn(0f, 1f)
                        if (percent != null) {
                            Row(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = stringResource(R.string.archive_import_notification_scanning),
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Text(
                                    text = stringResource(R.string.engagement_percent_value, (percent * 100).roundToInt()),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            LinearProgressIndicator(
                                progress = { percent },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        if (progress.fromPhone && progress.stage != ArchiveImportStage.COMPLETE) {
                            OutlinedButton(
                                onClick = viewModel::cancelImport,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(R.string.cancel))
                            }
                        }
                    }
                }

                (state.jobState as? ArchiveImportJobState.Completed)?.result
                    ?.takeIf { !it.liteModeReady }
                    ?.let { result ->
                        Card(
                            colors =
                                CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                ),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.archive_import_media_only_success),
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                                if (result.missingMediaVolumeIndices.isNotEmpty()) {
                                    Text(
                                        text =
                                            stringResource(
                                                R.string.archive_import_missing_media,
                                                result.missingMediaVolumeIndices.joinToString(),
                                            ),
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                }
                                TextButton(onClick = viewModel::consumeCompletion) {
                                    Text(stringResource(R.string.dialog_close))
                                }
                            }
                        }
                    }

                if (visibleGroups.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.archive_import_groups_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    visibleGroups.forEach { group ->
                        ArchiveImportGroupCard(
                            group = group,
                            enabled = !jobBusy,
                            onImport = { chooseSelection ->
                                if (group.volumes.any { it.header.encrypted }) {
                                    passphrasePromptRequest = group to chooseSelection
                                } else {
                                    viewModel.importGroup(group, chooseSelection = chooseSelection)
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    val promptRequest = passphrasePromptRequest
    if (promptRequest != null) {
        val (promptGroup, chooseSelection) = promptRequest
        AlertDialog(
            modifier = Modifier.imePadding(),
            onDismissRequest = {
                passphraseInput = ""
                passphrasePromptRequest = null
            },
            title = { Text(stringResource(R.string.archive_import_passphrase_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = passphraseInput,
                        onValueChange = { passphraseInput = it },
                        label = { Text(stringResource(R.string.archive_export_passphrase)) },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = stringResource(R.string.archive_import_passphrase_disclosure),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val chars = passphraseInput.toCharArray()
                        passphraseInput = ""
                        passphrasePromptRequest = null
                        viewModel.importGroup(promptGroup, chars, chooseSelection = chooseSelection)
                    },
                    enabled = passphraseInput.isNotEmpty(),
                ) {
                    Text(stringResource(R.string.archive_import_import_button))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        passphraseInput = ""
                        passphrasePromptRequest = null
                    },
                ) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    val pendingChats = (state.jobState as? ArchiveImportJobState.AwaitingChatDecisions)?.prompt
    if (pendingChats != null) {
        ArchiveImportChatsDialog(
            prompt = pendingChats,
            onConfirm = viewModel::submitChatDecisions,
            onCancel = viewModel::cancelChatDecisions,
        )
    }

    val pendingSelection = (state.jobState as? ArchiveImportJobState.AwaitingImportSelection)?.prompt
    if (pendingSelection != null) {
        ArchiveImportSelectionDialog(
            prompt = pendingSelection,
            onConfirm = viewModel::submitImportSelection,
            onCancel = viewModel::cancelImportSelection,
        )
    }

    val pendingOwnerSelection = (state.jobState as? ArchiveImportJobState.AwaitingOwnerSelection)?.prompt
    if (pendingOwnerSelection != null) {
        ArchiveImportOwnerSelectionDialog(
            prompt = pendingOwnerSelection,
            onConfirm = viewModel::submitOwnerSelection,
            onCancel = viewModel::cancelOwnerSelection,
        )
    }
}

@Composable
private fun ArchiveImportGroupCard(
    group: ArchiveImportGroup,
    enabled: Boolean,
    onImport: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val coreLabel =
        stringResource(
            if (group.core != null) {
                R.string.archive_import_core_present
            } else {
                R.string.archive_import_core_missing
            },
        )
    val mediaVolumeCount =
        group.mediaVolumes
            .size
            .takeIf { it > 0 }
            ?.toString()
            ?: stringResource(R.string.archive_import_no_media)
    val totalSize =
        totalArchiveSourceBytes(group.volumes.map { it.sizeBytes })
            ?.let { Formatter.formatFileSize(context, it) }
            ?: stringResource(R.string.archive_import_size_unavailable)
    val encrypted = group.volumes.any { it.header.encrypted }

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
                    stringResource(
                        R.string.archive_import_archive_id,
                        group.archiveId.toString().take(8),
                    ),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.archive_import_group_summary, coreLabel, mediaVolumeCount),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.archive_import_total_size, totalSize),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (encrypted) {
                Text(
                    text = stringResource(R.string.archive_import_encrypted_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Button(
                onClick = { onImport(false) },
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.archive_import_import_button))
            }
            if (group.core != null) {
                OutlinedButton(
                    onClick = { onImport(true) },
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.archive_import_choose_selection))
                }
            }
        }
    }
}

internal fun totalArchiveSourceBytes(sizeBytes: Iterable<Long?>): Long? {
    var totalBytes = 0L
    var hasSize = false
    for (size in sizeBytes) {
        if (size == null || size < 0L || totalBytes > Long.MAX_VALUE - size) return null
        totalBytes += size
        hasSize = true
    }
    return totalBytes.takeIf { hasSize }
}
