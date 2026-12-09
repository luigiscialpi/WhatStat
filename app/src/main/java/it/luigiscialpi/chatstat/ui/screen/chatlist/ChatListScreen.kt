package it.luigiscialpi.chatstat.ui.screen.chatlist

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import coil.request.ImageRequest
import it.luigiscialpi.chatstat.R
import it.luigiscialpi.chatstat.data.db.model.ChatListItem
import it.luigiscialpi.chatstat.ui.MainViewModel
import it.luigiscialpi.chatstat.ui.component.ContactNameWithPhone
import it.luigiscialpi.chatstat.ui.component.ScrollToEdgeFab
import it.luigiscialpi.chatstat.ui.component.SimpleScreenHeader
import it.luigiscialpi.chatstat.ui.component.ads.NativeAdCard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
@Suppress("FunctionName")
fun ChatListScreen(
    viewModel: ChatListViewModel = hiltViewModel(),
    onChatSelected: (Long) -> Unit,
    onNavigateBack: () -> Unit,
    onImportChat: () -> Unit = {},
    onMergeChat: (Long) -> Unit = {},
    onAllChatsDeleted: () -> Unit = {},
    showNativeAds: Boolean = false,
) {
    val mainVm: MainViewModel = hiltViewModel()
    val appLang by mainVm.appLanguage.collectAsState()
    val chats by viewModel.filteredChats.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val isLiteMode by viewModel.isLiteMode.collectAsState()
    val shouldNavigateToSetup by viewModel.shouldNavigateToSetup.collectAsState()

    LaunchedEffect(shouldNavigateToSetup) {
        if (shouldNavigateToSetup) {
            viewModel.consumeNavigateToSetup()
            onAllChatsDeleted()
        }
    }

    // In Lite mode il FAB apre AddChatZipScreen senza passare l'URI nel route.
    // Il picker viene lanciato direttamente da AddChatZipScreen, evitando la
    // serializzazione dell'URI che causa Permission Denial sui provider Downloads.

    // Stato dialogo eliminazione
    var chatToDelete by remember { mutableStateOf<ChatListItem?>(null) }
    // Stato dialogo rinomina
    var chatToRename by remember { mutableStateOf<ChatListItem?>(null) }

    val listState = rememberLazyListState()

    LaunchedEffect(searchQuery) {
        // Riporta lo scroll all'inizio quando la ricerca cambia o viene azzerata
        listState.scrollToItem(0)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding(),
        ) {
            // ── Header ───────────────────────────────────────────────
            SimpleScreenHeader(
                title = stringResource(R.string.chatlist_title),
                onBack = null,
            )

            // ── Search Bar ───────────────────────────────────────────
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { viewModel.onSearchQueryChange(it) },
                placeholder = {
                    Text(
                        stringResource(R.string.chatlist_search_hint),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                leadingIcon = {
                    Icon(
                        Icons.Outlined.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { viewModel.onSearchQueryChange("") }) {
                            Icon(
                                Icons.Outlined.Clear,
                                contentDescription = stringResource(R.string.cancel),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                shape = RoundedCornerShape(16.dp),
                colors =
                    OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f),
                    ),
            )

            Spacer(Modifier.height(12.dp))

            // ── Chat counter ─────────────────────────────────────────
            Text(
                stringResource(R.string.chatlist_count_suffix, chats.size),
                modifier = Modifier.padding(horizontal = 20.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(8.dp))

            // ── Chat List ────────────────────────────────────────────
            if (isLoading) {
                ChatListSkeletonContent(
                    modifier = Modifier.fillMaxSize(),
                    isLiteMode = isLiteMode,
                )
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val showAdsInList = showNativeAds && chats.size >= 10 && searchQuery.isBlank()
                    chats.forEachIndexed { index, chat ->
                        item(key = chat.chatId) {
                            AnimatedVisibility(
                                visible = true,
                                enter = fadeIn() + slideInVertically { it / 3 },
                            ) {
                                ChatListItem(
                                    rank = index + 1,
                                    name = chat.displayName,
                                    jid = chat.jid,
                                    messageCount = chat.totalMessages,
                                    isGroup = chat.isGroup,
                                    avatarPath = chat.avatarPath,
                                    importTimestamp = chat.importTimestamp,
                                    isLiteMode = isLiteMode,
                                    onMerge = { onMergeChat(chat.chatId) },
                                    onDelete = { chatToDelete = chat },
                                    onRename = { chatToRename = chat },
                                    onClick = { onChatSelected(chat.chatId) },
                                )
                            }
                        }
                        // Native ad: dopo il 6° item, poi ogni 12
                        if (showAdsInList && (index == 5 || (index > 5 && (index - 5) % 12 == 0))) {
                            item(key = "native_ad_$index") {
                                NativeAdCard()
                            }
                        }
                    }

                    item { Spacer(Modifier.height(if (isLiteMode) 96.dp else 32.dp)) }
                }
            }
        }

        // ── FAB "Aggiungi ZIP" — solo Lite Mode ──────────────────
        if (isLiteMode) {
            ExtendedFloatingActionButton(
                onClick = { onImportChat() },
                modifier =
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 20.dp, bottom = 24.dp),
                containerColor = MaterialTheme.colorScheme.primary,
                icon = {
                    Icon(
                        Icons.Outlined.Add,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                    )
                },
                text = {
                    Text(
                        stringResource(R.string.add_zip_fab),
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                },
            )
        }

        // ── Scroll to Top FAB ──────────────────
        ScrollToEdgeFab(
            listState = listState,
            modifier =
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 20.dp, bottom = if (isLiteMode) 88.dp else 24.dp),
        )
    }

    // ── Dialogo conferma eliminazione ────────────────────────────
    chatToDelete?.let { chat ->
        key(appLang) {
            AlertDialog(
                onDismissRequest = { chatToDelete = null },
                title = { Text(stringResource(R.string.delete_chat_title)) },
                text = {
                    Text(
                        if (isLiteMode && viewModel.isLastChat(chat.chatId)) {
                            stringResource(R.string.delete_chat_confirm_last_lite, chat.displayName)
                        } else {
                            stringResource(R.string.delete_chat_confirm, chat.displayName)
                        },
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            viewModel.deleteChat(chat.chatId)
                            chatToDelete = null
                        },
                    ) {
                        Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { chatToDelete = null }) {
                        Text(stringResource(R.string.cancel))
                    }
                },
            )
        }
    }

    // ── Dialogo rinomina chat ─────────────────────────────────────
    chatToRename?.let { chat ->
        var newName by remember(chat.chatId) { mutableStateOf(chat.displayName) }
        key(appLang) {
            AlertDialog(
                onDismissRequest = { chatToRename = null },
                title = { Text(stringResource(R.string.rename_chat_title)) },
                text = {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.chat_name_label)) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            viewModel.renameChat(chat.chatId, newName)
                            chatToRename = null
                        },
                        enabled = newName.trim().isNotBlank(),
                    ) {
                        Text(stringResource(R.string.save))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { chatToRename = null }) {
                        Text(stringResource(R.string.cancel))
                    }
                },
            )
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun ChatListItem(
    rank: Int,
    name: String,
    jid: String?,
    messageCount: Int,
    isGroup: Boolean,
    avatarPath: String?,
    importTimestamp: Long? = null,
    isLiteMode: Boolean = false,
    onMerge: () -> Unit = {},
    onDelete: () -> Unit = {},
    onRename: () -> Unit = {},
    onClick: () -> Unit,
) {
    Card(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick),
        colors =
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
            ),
        shape = RoundedCornerShape(14.dp),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, top = 16.dp, bottom = 16.dp, end = if (isLiteMode) 4.dp else 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!isLiteMode) {
                // Rank badge
                Box(
                    modifier =
                        Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(
                                if (rank <= 3) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "$rank",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (rank <= 3) FontWeight.Bold else FontWeight.Normal,
                        color =
                            if (rank <= 3) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                    )
                }

                Spacer(Modifier.width(14.dp))
            }

            // Avatar image or icon fallback
            if (avatarPath != null) {
                AsyncImage(
                    model =
                        ImageRequest.Builder(LocalContext.current)
                            .data(java.io.File(avatarPath))
                            .crossfade(true)
                            .build(),
                    contentDescription = null,
                    modifier =
                        Modifier
                            .size(40.dp)
                            .clip(CircleShape),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Box(
                    modifier =
                        Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (isGroup) Icons.Outlined.Group else Icons.Outlined.Person,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.width(10.dp))

            // Name + message count
            Column(modifier = Modifier.weight(1f)) {
                ContactNameWithPhone(
                    name = name,
                    jid = jid,
                    nameStyle =
                        MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.Medium,
                        ),
                )
                if (importTimestamp != null) {
                    val sdf = java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", java.util.Locale.getDefault())
                    val dateStr = sdf.format(java.util.Date(importTimestamp))
                    Text(
                        text = stringResource(R.string.exported_on_prefix, dateStr),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                    )
                }
                Text(
                    stringResource(R.string.messages_count_suffix, messageCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Destra: azioni in Lite mode, pill conteggio in Root mode
            if (isLiteMode) {
                var menuExpanded by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(
                            Icons.Outlined.MoreVert,
                            contentDescription = stringResource(R.string.chat_actions_menu_desc),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.merge_zip_into_chat)) },
                            leadingIcon = {
                                Icon(Icons.Outlined.Add, contentDescription = null)
                            },
                            onClick = {
                                menuExpanded = false
                                onMerge()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.rename_chat_title)) },
                            leadingIcon = {
                                Icon(Icons.Outlined.Edit, contentDescription = null)
                            },
                            onClick = {
                                menuExpanded = false
                                onRename()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(R.string.delete_chat_title),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    Icons.Outlined.Delete,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            },
                        )
                    }
                }
            } else {
                Box(
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        "%,d".format(messageCount),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}
