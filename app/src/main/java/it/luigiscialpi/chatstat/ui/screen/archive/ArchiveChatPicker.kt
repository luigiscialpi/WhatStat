package it.luigiscialpi.chatstat.ui.screen.archive

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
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
import it.luigiscialpi.chatstat.ui.component.SimpleScreenHeader
import it.luigiscialpi.chatstat.ui.component.horizontalScrollFade

/** Full-screen chat picker with search, kind filter and sort. The list is lazy: 700+ chats stay cheap. */
@OptIn(ExperimentalLayoutApi::class)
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
    val kindFilters =
        remember {
            listOf(
                ArchiveChatKind.ALL to R.string.archive_export_chats_filter_all,
                ArchiveChatKind.GROUPS to R.string.archive_export_chats_filter_groups,
                ArchiveChatKind.INDIVIDUALS to R.string.archive_export_chats_filter_individuals,
            )
        }
    val selectedKindIndex = kindFilters.indexOfFirst { it.first == kind }
    val kindListState = rememberLazyListState(initialFirstVisibleItemIndex = selectedKindIndex)
    val showKindLeadingFade by remember(kindListState) { derivedStateOf { kindListState.canScrollBackward } }
    val showKindTrailingFade by remember(kindListState) { derivedStateOf { kindListState.canScrollForward } }
    val filterChipColors =
        FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    val backgroundColor = MaterialTheme.colorScheme.background

    LaunchedEffect(kind) {
        val layoutInfo = kindListState.layoutInfo
        val selectedItem = layoutInfo.visibleItemsInfo.firstOrNull { it.index == selectedKindIndex }
        val isSelectedItemFullyVisible =
            selectedItem?.let {
                it.offset >= layoutInfo.viewportStartOffset &&
                    it.offset + it.size <= layoutInfo.viewportEndOffset
            } == true
        if (selectedKindIndex >= 0 && !isSelectedItemFullyVisible) {
            kindListState.animateScrollToItem(selectedKindIndex)
        }
    }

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
                        .fillMaxSize()
                        .statusBarsPadding()
                        .imePadding()
                        .navigationBarsPadding(),
            ) {
                SimpleScreenHeader(
                    title = stringResource(R.string.archive_export_chats_title),
                    onBack = onDismiss,
                )
                Column(
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text(stringResource(R.string.archive_export_chats_search)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    LazyRow(
                        state = kindListState,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .horizontalScrollFade(showKindLeadingFade, showKindTrailingFade, backgroundColor),
                    ) {
                        items(kindFilters, key = { it.first.name }) { (filterKind, labelRes) ->
                            FilterChip(
                                selected = kind == filterKind,
                                onClick = { kind = filterKind },
                                label = { Text(stringResource(labelRes)) },
                                colors = filterChipColors,
                            )
                        }
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = sort == ArchiveChatSort.RECENT,
                            onClick = { sort = ArchiveChatSort.RECENT },
                            label = { Text(stringResource(R.string.archive_export_chats_sort_recent)) },
                            colors = filterChipColors,
                        )
                        FilterChip(
                            selected = sort == ArchiveChatSort.MESSAGES,
                            onClick = { sort = ArchiveChatSort.MESSAGES },
                            label = { Text(stringResource(R.string.archive_export_chats_sort_messages)) },
                            colors = filterChipColors,
                        )
                        FilterChip(
                            selected = sort == ArchiveChatSort.NAME,
                            onClick = { sort = ArchiveChatSort.NAME },
                            label = { Text(stringResource(R.string.archive_export_chats_sort_name)) },
                            colors = filterChipColors,
                        )
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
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
}
