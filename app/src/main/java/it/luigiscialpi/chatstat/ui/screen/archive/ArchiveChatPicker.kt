package it.luigiscialpi.chatstat.ui.screen.archive

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import it.luigiscialpi.chatstat.R
import it.luigiscialpi.chatstat.data.db.model.ChatListItem

/** Full-screen chat picker with search, kind filter and sort. The list is lazy: 700+ chats stay cheap. */
@Composable
@Suppress("FunctionName")
internal fun ArchiveChatPickerDialog(
    chats: List<ChatListItem>,
    selectedChatIds: Set<Long>,
    onToggleChat: (Long) -> Unit,
    onSetSelected: (Collection<Long>, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf(ArchiveChatKind.ALL) }
    var sort by rememberSaveable { mutableStateOf(ArchiveChatSort.RECENT) }
    val visibleChats = remember(chats, query, kind, sort) { filterArchiveChats(chats, query, kind, sort) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(
                modifier =
                    Modifier
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.archive_export_chats_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.archive_export_chats_search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = kind == ArchiveChatKind.ALL,
                        onClick = { kind = ArchiveChatKind.ALL },
                        label = { Text(stringResource(R.string.archive_export_chats_filter_all)) },
                    )
                    FilterChip(
                        selected = kind == ArchiveChatKind.GROUPS,
                        onClick = { kind = ArchiveChatKind.GROUPS },
                        label = { Text(stringResource(R.string.archive_export_chats_filter_groups)) },
                    )
                    FilterChip(
                        selected = kind == ArchiveChatKind.INDIVIDUALS,
                        onClick = { kind = ArchiveChatKind.INDIVIDUALS },
                        label = { Text(stringResource(R.string.archive_export_chats_filter_individuals)) },
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = sort == ArchiveChatSort.RECENT,
                        onClick = { sort = ArchiveChatSort.RECENT },
                        label = { Text(stringResource(R.string.archive_export_chats_sort_recent)) },
                    )
                    FilterChip(
                        selected = sort == ArchiveChatSort.MESSAGES,
                        onClick = { sort = ArchiveChatSort.MESSAGES },
                        label = { Text(stringResource(R.string.archive_export_chats_sort_messages)) },
                    )
                    FilterChip(
                        selected = sort == ArchiveChatSort.NAME,
                        onClick = { sort = ArchiveChatSort.NAME },
                        label = { Text(stringResource(R.string.archive_export_chats_sort_name)) },
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = { onSetSelected(visibleChats.map(ChatListItem::chatId), true) },
                        enabled = visibleChats.isNotEmpty(),
                    ) {
                        Text(stringResource(R.string.archive_export_chats_select_shown))
                    }
                    TextButton(
                        onClick = { onSetSelected(visibleChats.map(ChatListItem::chatId), false) },
                        enabled = visibleChats.isNotEmpty(),
                    ) {
                        Text(stringResource(R.string.archive_export_chats_deselect_shown))
                    }
                }
                LazyColumn(
                    modifier = Modifier.weight(1f),
                ) {
                    if (visibleChats.isEmpty()) {
                        item {
                            Text(
                                text = stringResource(R.string.archive_export_chats_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 16.dp),
                            )
                        }
                    }
                    items(visibleChats, key = { it.chatId }) { chat ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { onToggleChat(chat.chatId) }
                                    .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = chat.chatId in selectedChatIds,
                                onCheckedChange = null,
                                modifier = Modifier.padding(horizontal = 8.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = chat.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Text(
                                    text = stringResource(R.string.archive_export_chat_message_count, chat.totalMessages),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                Text(
                    text = stringResource(R.string.archive_export_chats_selected_count, selectedChatIds.size, chats.size),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.archive_export_chats_done))
                }
            }
        }
    }
}
