package it.luigiscialpi.chatstat.ui.screen.archive

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import it.luigiscialpi.chatstat.R
import it.luigiscialpi.chatstat.data.archive.ArchiveImportChatAction
import it.luigiscialpi.chatstat.data.archive.ArchiveImportChatConflict
import it.luigiscialpi.chatstat.data.archive.ArchiveImportChatEntry
import it.luigiscialpi.chatstat.data.archive.ArchiveImportSelection
import it.luigiscialpi.chatstat.data.archive.ArchiveImportSelectionPrompt
import it.luigiscialpi.chatstat.data.archive.ArchiveMediaType
import it.luigiscialpi.chatstat.ui.component.SimpleScreenHeader
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
@Suppress("FunctionName")
internal fun ArchiveImportSelectionDialog(
    prompt: ArchiveImportSelectionPrompt,
    onConfirm: (ArchiveImportSelection) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    var selectionState by remember(prompt) { mutableStateOf(ArchiveImportSelectionState.create(prompt)) }
    val mediaCounts = selectionState.mediaCountsForSelectedChats
    val unnamed = stringResource(R.string.archive_import_chat_unnamed)
    val dateFormat = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }

    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier =
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .imePadding()
                    .navigationBarsPadding(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                SimpleScreenHeader(
                    title = stringResource(R.string.archive_import_select_title),
                    onBack = onCancel,
                )

                LazyColumn(
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (prompt.hasMediaVolumes) {
                        item(key = "media_section") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = stringResource(R.string.archive_import_select_media_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    ArchiveMediaType.entries.forEach { type ->
                                        val count = mediaCounts[type]?.count ?: 0
                                        val label =
                                            stringResource(
                                                R.string.archive_import_select_media_chip,
                                                mediaTypeLabel(type),
                                                count,
                                            )
                                        FilterChip(
                                            selected = type in selectionState.mediaTypes,
                                            onClick = { selectionState = selectionState.toggleMediaType(type) },
                                            enabled = count > 0,
                                            label = { Text(label) },
                                        )
                                    }
                                }
                                if (selectionState.mediaTypes.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.archive_import_select_messages_only),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = stringResource(R.string.archive_import_select_estimate_note),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                HorizontalDivider()
                            }
                        }
                    }

                    item(key = "chats_header") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.archive_import_select_chats_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            OutlinedTextField(
                                value = selectionState.searchQuery,
                                onValueChange = { selectionState = selectionState.copy(searchQuery = it) },
                                label = { Text(stringResource(R.string.archive_export_chats_search)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                TextButton(onClick = { selectionState = selectionState.setVisibleSelected(true) }) {
                                    Text(stringResource(R.string.archive_import_select_all))
                                }
                                TextButton(onClick = { selectionState = selectionState.setVisibleSelected(false) }) {
                                    Text(stringResource(R.string.archive_import_select_none))
                                }
                            }
                        }
                    }

                    items(selectionState.visibleChats, key = { it.incomingChatId }) { entry ->
                        val checked = entry.incomingChatId in selectionState.selectedChatIds
                        SelectableArchiveChatRow(
                            entry = entry,
                            checked = checked,
                            choice = selectionState.conflictChoices[entry.incomingChatId],
                            unnamed = unnamed,
                            dateFormat = dateFormat,
                            onToggle = { selectionState = selectionState.toggleChat(entry.incomingChatId) },
                            onChoice = { choice ->
                                selectionState = selectionState.setConflictChoice(entry.incomingChatId, choice)
                            },
                        )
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
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val chatSummary =
                            pluralStringResource(
                                R.plurals.archive_import_select_summary_chats,
                                selectionState.acceptedChatCount,
                                selectionState.acceptedChatCount,
                            )
                        val mediaSizeText = Formatter.formatFileSize(context, selectionState.estimatedMediaBytes)
                        Text(
                            text =
                                if (prompt.hasMediaVolumes) {
                                    "$chatSummary · ${stringResource(R.string.archive_import_select_summary_media, mediaSizeText)}"
                                } else {
                                    chatSummary
                                },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (selectionState.hasRepeatedTarget) {
                            Text(
                                text = stringResource(R.string.archive_import_repeated_target),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        } else if (!selectionState.canStart && selectionState.selectedChatIds.isEmpty()) {
                            Text(
                                text = stringResource(R.string.archive_import_select_empty_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            TextButton(
                                onClick = onCancel,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(stringResource(R.string.cancel))
                            }
                            Button(
                                onClick = { onConfirm(selectionState.toSelection()) },
                                enabled = selectionState.canStart,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(stringResource(R.string.archive_import_select_start))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun SelectableArchiveChatRow(
    entry: ArchiveImportChatEntry,
    checked: Boolean,
    choice: ArchiveImportChatChoice?,
    unnamed: String,
    dateFormat: DateFormat,
    onToggle: () -> Unit,
    onChoice: (ArchiveImportChatChoice) -> Unit,
) {
    val title = entry.title ?: unnamed
    val first = entry.firstTimestampMs
    val last = entry.lastTimestampMs
    val summary =
        if (first != null && last != null) {
            stringResource(
                R.string.archive_import_chat_summary_range,
                entry.messageCount,
                dateFormat.format(Date(first)),
                dateFormat.format(Date(last)),
            )
        } else {
            stringResource(R.string.archive_import_chat_summary, entry.messageCount)
        }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .toggleable(
                        value = checked,
                        role = Role.Checkbox,
                        onValueChange = { onToggle() },
                    ).semantics { contentDescription = title }
                    .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = checked, onCheckedChange = null)
            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(start = 8.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (entry.conflict != null) {
                        Text(
                            text = stringResource(R.string.archive_import_select_existing_badge),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        val conflict = entry.conflict
        if (checked && conflict != null) {
            ConflictChoiceSection(
                conflict = conflict,
                choice = choice,
                unnamed = unnamed,
                onChoice = onChoice,
            )
        }
        HorizontalDivider()
    }
}

@Composable
@Suppress("FunctionName")
private fun ConflictChoiceSection(
    conflict: ArchiveImportChatConflict,
    choice: ArchiveImportChatChoice?,
    unnamed: String,
    onChoice: (ArchiveImportChatChoice) -> Unit,
) {
    val selectedCandidate =
        conflict.candidates.firstOrNull { it.chatId == choice?.targetChatId } ?: bestCandidate(conflict)
    val choosesTarget =
        choice?.action == ArchiveImportChatAction.MERGE || choice?.action == ArchiveImportChatAction.REPLACE

    Column(
        modifier = Modifier.padding(start = 36.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (choice == null) {
            Text(
                text = stringResource(R.string.archive_import_select_choose_action),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        if (!choosesTarget || conflict.candidates.size <= 1) {
            selectedCandidate?.let { CandidateInfo(it, unnamed) }
        }
        ActionOption(R.string.archive_import_action_skip, choice?.action == ArchiveImportChatAction.SKIP) {
            onChoice(ArchiveImportChatChoice(ArchiveImportChatAction.SKIP, choice?.targetChatId))
        }
        ActionOption(R.string.archive_import_action_merge, choice?.action == ArchiveImportChatAction.MERGE) {
            onChoice(ArchiveImportChatChoice(ArchiveImportChatAction.MERGE, selectedCandidate?.chatId))
        }
        ActionOption(R.string.archive_import_action_replace, choice?.action == ArchiveImportChatAction.REPLACE) {
            onChoice(ArchiveImportChatChoice(ArchiveImportChatAction.REPLACE, selectedCandidate?.chatId))
        }
        ActionOption(R.string.archive_import_action_add, choice?.action == ArchiveImportChatAction.ADD) {
            onChoice(ArchiveImportChatChoice(ArchiveImportChatAction.ADD, null))
        }
        if (choosesTarget && conflict.candidates.size > 1) {
            conflict.candidates.forEach { candidate ->
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = candidate.chatId == choice?.targetChatId,
                                onClick = {
                                    onChoice(ArchiveImportChatChoice(choice.action, candidate.chatId))
                                },
                                role = Role.RadioButton,
                            ).padding(start = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = candidate.chatId == choice?.targetChatId, onClick = null)
                    Column(modifier = Modifier.padding(start = 8.dp)) {
                        CandidateInfo(candidate, unnamed)
                    }
                }
            }
        }
        if (choice?.action == ArchiveImportChatAction.REPLACE) {
            Text(
                text = stringResource(R.string.archive_import_action_replace_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}
