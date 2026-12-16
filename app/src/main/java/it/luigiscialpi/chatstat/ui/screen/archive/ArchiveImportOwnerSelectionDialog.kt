package it.luigiscialpi.chatstat.ui.screen.archive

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
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import it.luigiscialpi.chatstat.R
import it.luigiscialpi.chatstat.data.archive.ArchiveImportOwnerSelection
import it.luigiscialpi.chatstat.data.archive.ArchiveImportOwnerSelectionPrompt
import it.luigiscialpi.chatstat.ui.component.SimpleScreenHeader

@Composable
@Suppress("FunctionName")
internal fun ArchiveImportOwnerSelectionDialog(
    prompt: ArchiveImportOwnerSelectionPrompt,
    onConfirm: (ArchiveImportOwnerSelection) -> Unit,
    onCancel: () -> Unit,
) {
    val defaultArchiveAuthorName = stringResource(R.string.archive_import_archive_author_default)
    var selectedJid by remember(prompt) { mutableStateOf<String?>(null) }
    var hasMadeChoice by remember(prompt) { mutableStateOf(false) }
    var searchQuery by remember(prompt) { mutableStateOf("") }
    var archiveAuthorName by remember(prompt) { mutableStateOf(defaultArchiveAuthorName) }
    val visibleIdentities =
        remember(prompt.identities, searchQuery) {
            prompt.identities.filter {
                it.displayName.contains(searchQuery, ignoreCase = true) ||
                    it.jid.contains(searchQuery, ignoreCase = true)
            }
        }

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
                    title = stringResource(R.string.archive_import_owner_title),
                    onBack = onCancel,
                )
                Text(
                    text = stringResource(R.string.archive_import_owner_description),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = archiveAuthorName,
                    onValueChange = { archiveAuthorName = it },
                    label = { Text(stringResource(R.string.archive_import_archive_author_label)) },
                    supportingText = { Text(stringResource(R.string.archive_import_archive_author_helper)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                )
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    label = { Text(stringResource(R.string.archive_export_chats_search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                )
                LazyColumn(
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    item(key = "keep_archive_perspective") {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .selectable(
                                        selected = hasMadeChoice && selectedJid == null,
                                        role = Role.RadioButton,
                                        onClick = {
                                            selectedJid = null
                                            hasMadeChoice = true
                                        },
                                    ).padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = hasMadeChoice && selectedJid == null, onClick = null)
                            Column(
                                modifier = Modifier.padding(start = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.archive_import_owner_keep),
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = stringResource(R.string.archive_import_owner_keep_description),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    items(visibleIdentities, key = { it.jid }) { identity ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .selectable(
                                        selected = selectedJid == identity.jid,
                                        role = Role.RadioButton,
                                        onClick = {
                                            selectedJid = identity.jid
                                            hasMadeChoice = true
                                        },
                                    ).padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selectedJid == identity.jid,
                                onClick = null,
                            )
                            Column(
                                modifier = Modifier.padding(start = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = identity.displayName,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = identity.jid,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TextButton(onClick = onCancel, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.cancel))
                    }
                    Button(
                        onClick = {
                            onConfirm(
                                ArchiveImportOwnerSelection(
                                    jid = selectedJid,
                                    archiveAuthorName = archiveAuthorName.trim(),
                                ),
                            )
                        },
                        enabled = hasMadeChoice && (selectedJid == null || archiveAuthorName.isNotBlank()),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.archive_import_owner_confirm))
                    }
                }
            }
        }
    }
}
