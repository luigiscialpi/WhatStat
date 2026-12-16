package it.luigiscialpi.chatstat.ui.screen.archive

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import it.luigiscialpi.chatstat.R

/** Where to export: a folder on the phone or the PC receiver. */
@Composable
@Suppress("FunctionName")
internal fun ArchiveExportDestinationCard(
    destination: ArchiveExportDestination,
    folder: ArchiveExportFolder?,
    enabled: Boolean,
    port: String,
    pairingCode: String,
    onDestinationChange: (ArchiveExportDestination) -> Unit,
    onFolderSelected: (Uri) -> Unit,
    onPortChange: (String) -> Unit,
    onPairingCodeChange: (String) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column {
            Text(
                text = stringResource(R.string.archive_export_destination_title),
                modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            SecondaryScrollableTabRow(
                selectedTabIndex = destination.ordinal,
                containerColor = Color.Transparent,
                edgePadding = 0.dp,
            ) {
                ArchiveExportDestination.entries.forEach { option ->
                    Tab(
                        selected = destination == option,
                        onClick = { if (enabled) onDestinationChange(option) },
                        enabled = enabled,
                        text = { Text(destinationLabel(option)) },
                    )
                }
            }
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (destination) {
                    ArchiveExportDestination.PHONE ->
                        PhoneDestination(folder, enabled, onFolderSelected)
                    ArchiveExportDestination.PC ->
                        PcDestination(port, pairingCode, enabled, onPortChange, onPairingCodeChange)
                }
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun PhoneDestination(
    folder: ArchiveExportFolder?,
    enabled: Boolean,
    onFolderSelected: (Uri) -> Unit,
) {
    val picker =
        rememberLauncherForActivityResult(contract = OpenLocalFolder()) { uri ->
            uri?.let(onFolderSelected)
        }

    Text(
        text = stringResource(R.string.archive_export_phone_instructions),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedButton(
        onClick = { picker.launch(null) },
        enabled = enabled,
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
        Text(stringResource(R.string.archive_export_phone_choose_folder))
    }
    if (folder != null) {
        Text(
            text = stringResource(R.string.archive_export_phone_folder, folder.name),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            text = stringResource(R.string.archive_export_phone_free, formatSummarySize(folder.freeBytes)),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    Text(
        text = stringResource(R.string.archive_export_phone_space_note),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        text =
            stringResource(
                R.string.archive_export_phone_import_hint,
                stringResource(R.string.archive_import_title),
                stringResource(R.string.archive_import_source_files),
            ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
@Suppress("FunctionName")
private fun PcDestination(
    port: String,
    pairingCode: String,
    enabled: Boolean,
    onPortChange: (String) -> Unit,
    onPairingCodeChange: (String) -> Unit,
) {
    val focusManager = LocalFocusManager.current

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
        onValueChange = { onPortChange(it.filter(Char::isDigit).take(5)) },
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
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = pairingCode,
        onValueChange = { onPairingCodeChange(it.filter(Char::isDigit).take(8)) },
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
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun destinationLabel(destination: ArchiveExportDestination): String =
    stringResource(
        when (destination) {
            ArchiveExportDestination.PHONE -> R.string.archive_export_destination_phone
            ArchiveExportDestination.PC -> R.string.archive_export_destination_pc
        },
    )

/** Folder picker limited to local storage: cloud folders cannot report their free space. */
private class OpenLocalFolder : ActivityResultContracts.OpenDocumentTree() {
    override fun createIntent(
        context: Context,
        input: Uri?,
    ): Intent = super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}
