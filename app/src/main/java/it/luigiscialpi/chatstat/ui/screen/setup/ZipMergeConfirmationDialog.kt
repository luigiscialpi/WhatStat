package it.luigiscialpi.chatstat.ui.screen.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import it.luigiscialpi.chatstat.R
import it.luigiscialpi.chatstat.data.lite.MergeCandidate
import java.text.DateFormat
import java.util.Date

data class ZipMergePrompt(
    val candidates: List<MergeCandidate>,
    val incomingMessageCount: Int,
    val incomingMaxTimestampMillis: Long?,
    val preselectedChatId: Long?,
)

@Composable
@Suppress("FunctionName")
fun ZipMergeConfirmationDialog(
    prompt: ZipMergePrompt,
    onConfirmMerge: (Long) -> Unit,
    onCreateNewChat: () -> Unit,
    onCancel: () -> Unit,
) {
    val defaultTargetId =
        prompt.preselectedChatId
            ?: prompt.candidates.firstOrNull { it.hasHighContentEvidence || it.matchedByAliasOrKey }?.chat?.chatId
            ?: prompt.candidates.firstOrNull()?.chat?.chatId
    var selectedChatId by remember(prompt) { mutableStateOf(defaultTargetId) }
    val dateFormat = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    val incomingDateText =
        prompt.incomingMaxTimestampMillis?.let { dateFormat.format(Date(it)) } ?: "-"

    AlertDialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.zip_merge_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text =
                        stringResource(
                            R.string.zip_merge_dialog_intro,
                            prompt.incomingMessageCount,
                            incomingDateText,
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                LazyColumn(
                    modifier = Modifier.heightIn(max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(prompt.candidates, key = { it.chat.chatId }) { candidate ->
                        val isSelected = selectedChatId == candidate.chat.chatId
                        val chatDateText =
                            candidate.chat.maxTimestampMillis?.let { dateFormat.format(Date(it)) } ?: "-"
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .selectable(
                                        selected = isSelected,
                                        role = Role.RadioButton,
                                        onClick = { selectedChatId = candidate.chat.chatId },
                                    )
                                    .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = isSelected,
                                onClick = null,
                            )
                            Column(
                                modifier = Modifier.padding(start = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = candidate.chat.displayName,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text =
                                        stringResource(
                                            R.string.zip_merge_candidate_summary,
                                            candidate.chat.messageCount,
                                            chatDateText,
                                        ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                candidate.contentMatch?.takeIf { it.sampleSize > 0 }?.let { match ->
                                    Text(
                                        text =
                                            stringResource(
                                                R.string.zip_merge_content_evidence,
                                                match.matchedCount,
                                                match.sampleSize,
                                            ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                }
                TextButton(
                    onClick = onCreateNewChat,
                    modifier = Modifier.align(Alignment.Start),
                ) {
                    Text(stringResource(R.string.zip_merge_new_chat))
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = selectedChatId != null,
                onClick = { selectedChatId?.let(onConfirmMerge) },
            ) {
                Text(stringResource(R.string.zip_merge_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
