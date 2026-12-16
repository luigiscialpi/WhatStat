package it.luigiscialpi.chatstat.ui.screen.archive

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import it.luigiscialpi.chatstat.R
import it.luigiscialpi.chatstat.data.archive.ArchiveImportCandidate
import it.luigiscialpi.chatstat.data.archive.ArchiveImportChatAction
import it.luigiscialpi.chatstat.data.archive.ArchiveImportChatConflict
import it.luigiscialpi.chatstat.data.archive.ArchiveImportChatDecision
import it.luigiscialpi.chatstat.data.archive.ArchiveImportPrompt
import java.text.DateFormat
import java.util.Date

internal data class ArchiveImportChatChoice(
    val action: ArchiveImportChatAction,
    val targetChatId: Long?,
)

/**
 * Scelta per chat dell'archivio che coincidono con chat gia' presenti. Salta e' il default per
 * account non verificati; Unisci, Sostituisci e chat distinta richiedono una scelta esplicita.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
@Suppress("FunctionName")
fun ArchiveImportChatsDialog(
    prompt: ArchiveImportPrompt,
    onConfirm: (List<ArchiveImportChatDecision>) -> Unit,
    onCancel: () -> Unit,
) {
    val choices =
        remember(prompt) {
            mutableStateMapOf<Long, ArchiveImportChatChoice>().apply {
                prompt.conflicts.forEach { conflict -> put(conflict.incomingChatId, initialChoice(conflict)) }
            }
        }
    val hasRepeatedTarget =
        choices.values
            .filter { it.action == ArchiveImportChatAction.MERGE || it.action == ArchiveImportChatAction.REPLACE }
            .mapNotNull { it.targetChatId }
            .let { targets -> targets.size != targets.toSet().size }

    AlertDialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.archive_import_chats_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.archive_import_chats_intro, prompt.conflicts.size, prompt.newChatCount),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = stringResource(R.string.archive_import_chats_identity_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextButton(
                        onClick = {
                            prompt.conflicts.forEach { conflict ->
                                choices[conflict.incomingChatId] =
                                    ArchiveImportChatChoice(ArchiveImportChatAction.SKIP, choices[conflict.incomingChatId]?.targetChatId)
                            }
                        },
                    ) {
                        Text(stringResource(R.string.archive_import_skip_all))
                    }
                    TextButton(
                        onClick = {
                            prompt.conflicts.forEach { conflict ->
                                val target = choices[conflict.incomingChatId]?.targetChatId ?: bestCandidate(conflict)?.chatId
                                choices[conflict.incomingChatId] = ArchiveImportChatChoice(ArchiveImportChatAction.MERGE, target)
                            }
                        },
                    ) {
                        Text(stringResource(R.string.archive_import_merge_all))
                    }
                }
                LazyColumn(
                    modifier = Modifier.heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(prompt.conflicts, key = { it.incomingChatId }) { conflict ->
                        ArchiveImportChatItem(
                            conflict = conflict,
                            choice = choices[conflict.incomingChatId] ?: initialChoice(conflict),
                            onChoice = { choices[conflict.incomingChatId] = it },
                        )
                    }
                }
                if (hasRepeatedTarget) {
                    Text(
                        text = stringResource(R.string.archive_import_repeated_target),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !hasRepeatedTarget,
                onClick = {
                    onConfirm(
                        prompt.conflicts.map { conflict ->
                            val choice = choices[conflict.incomingChatId] ?: initialChoice(conflict)
                            val needsTarget =
                                choice.action == ArchiveImportChatAction.MERGE || choice.action == ArchiveImportChatAction.REPLACE
                            ArchiveImportChatDecision(
                                incomingChatId = conflict.incomingChatId,
                                action = choice.action,
                                targetChatId = choice.targetChatId.takeIf { needsTarget },
                            )
                        },
                    )
                },
            ) {
                Text(stringResource(R.string.archive_import_chats_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text(stringResource(R.string.dialog_cancel))
            }
        },
    )
}

@Composable
@Suppress("FunctionName")
private fun ArchiveImportChatItem(
    conflict: ArchiveImportChatConflict,
    choice: ArchiveImportChatChoice,
    onChoice: (ArchiveImportChatChoice) -> Unit,
) {
    val unnamed = stringResource(R.string.archive_import_chat_unnamed)
    val dateFormat = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    val first = conflict.firstTimestampMs
    val last = conflict.lastTimestampMs
    val summary =
        if (first != null && last != null) {
            stringResource(
                R.string.archive_import_chat_summary_range,
                conflict.messageCount,
                dateFormat.format(Date(first)),
                dateFormat.format(Date(last)),
            )
        } else {
            stringResource(R.string.archive_import_chat_summary, conflict.messageCount)
        }
    val selectedCandidate =
        conflict.candidates.firstOrNull { it.chatId == choice.targetChatId } ?: bestCandidate(conflict)
    val choosesTarget = choice.action == ArchiveImportChatAction.MERGE || choice.action == ArchiveImportChatAction.REPLACE

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = conflict.title ?: unnamed,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text(text = summary, style = MaterialTheme.typography.bodySmall)
        if (!choosesTarget || conflict.candidates.size <= 1) {
            selectedCandidate?.let { CandidateInfo(it, unnamed) }
        }
        ActionOption(R.string.archive_import_action_skip, choice.action == ArchiveImportChatAction.SKIP) {
            onChoice(choice.copy(action = ArchiveImportChatAction.SKIP))
        }
        ActionOption(R.string.archive_import_action_merge, choice.action == ArchiveImportChatAction.MERGE) {
            onChoice(ArchiveImportChatChoice(ArchiveImportChatAction.MERGE, selectedCandidate?.chatId))
        }
        ActionOption(R.string.archive_import_action_replace, choice.action == ArchiveImportChatAction.REPLACE) {
            onChoice(ArchiveImportChatChoice(ArchiveImportChatAction.REPLACE, selectedCandidate?.chatId))
        }
        ActionOption(R.string.archive_import_action_add, choice.action == ArchiveImportChatAction.ADD) {
            onChoice(choice.copy(action = ArchiveImportChatAction.ADD))
        }
        if (choosesTarget && conflict.candidates.size > 1) {
            conflict.candidates.forEach { candidate ->
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = candidate.chatId == choice.targetChatId,
                                onClick = { onChoice(choice.copy(targetChatId = candidate.chatId)) },
                                role = Role.RadioButton,
                            )
                            .padding(start = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = candidate.chatId == choice.targetChatId, onClick = null)
                    Column(modifier = Modifier.padding(start = 8.dp)) {
                        CandidateInfo(candidate, unnamed)
                    }
                }
            }
        }
        if (choice.action == ArchiveImportChatAction.REPLACE) {
            Text(
                text = stringResource(R.string.archive_import_action_replace_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
@Suppress("FunctionName")
internal fun CandidateInfo(
    candidate: ArchiveImportCandidate,
    unnamed: String,
) {
    Text(
        text = stringResource(R.string.archive_import_existing_info, candidate.title ?: unnamed, candidate.messageCount),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (candidate.hasSharedMessages) {
        Text(
            text = stringResource(R.string.archive_import_shared_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
@Suppress("FunctionName")
internal fun ActionOption(
    labelRes: Int,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .selectable(selected = selected, onClick = onSelect, role = Role.RadioButton),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

internal fun initialChoice(conflict: ArchiveImportChatConflict): ArchiveImportChatChoice =
    ArchiveImportChatChoice(
        action = conflict.defaultAction,
        targetChatId = conflict.defaultTargetChatId ?: bestCandidate(conflict)?.chatId,
    )

internal fun bestCandidate(conflict: ArchiveImportChatConflict): ArchiveImportCandidate? =
    conflict.candidates.firstOrNull { it.sameJid && it.hasSharedMessages }
        ?: conflict.candidates.firstOrNull { it.sameJid }
        ?: conflict.candidates.firstOrNull()
