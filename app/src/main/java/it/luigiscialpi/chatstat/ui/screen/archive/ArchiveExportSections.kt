package it.luigiscialpi.chatstat.ui.screen.archive

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import it.luigiscialpi.chatstat.R
import it.luigiscialpi.chatstat.data.archive.ArchiveMediaType
import it.luigiscialpi.chatstat.data.archive.ArchiveSource

// Sections shared by every export destination.

@OptIn(ExperimentalLayoutApi::class)
@Composable
@Suppress("FunctionName")
internal fun ArchiveExportSourceCard(
    state: ArchiveExportScreenState,
    enabled: Boolean,
    onSelectSource: (ArchiveSource) -> Unit,
    onChooseChats: () -> Unit,
) {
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
                        enabled = enabled && isAvailable,
                        onClick = { onSelectSource(source) },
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
                onClick = onChooseChats,
                enabled = enabled && state.chats.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.archive_export_chats_choose))
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
internal fun ArchiveExportAdvancedOptions(
    state: ArchiveExportScreenState,
    enabled: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    onLastThirtyDays: (Boolean) -> Unit,
    onToggleMediaType: (ArchiveMediaType) -> Unit,
    onMaxVolumeBytes: (Long) -> Unit,
) {
    ArchiveAccordionCard(
        title = stringResource(R.string.archive_export_advanced_show),
        expanded = expanded,
        onToggle = onToggle,
    ) {
        Text(
            text = stringResource(R.string.archive_export_period_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !state.isLastThirtyDays,
                onClick = { onLastThirtyDays(false) },
                enabled = enabled,
                label = { Text(stringResource(R.string.archive_export_period_all)) },
            )
            FilterChip(
                selected = state.isLastThirtyDays,
                onClick = { onLastThirtyDays(true) },
                enabled = enabled,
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
                            enabled = enabled,
                            role = Role.Checkbox,
                            onValueChange = { onToggleMediaType(mediaType) },
                        ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = mediaType in state.mediaTypes,
                    onCheckedChange = null,
                    enabled = enabled,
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
                            enabled = enabled,
                            role = Role.RadioButton,
                            onClick = { onMaxVolumeBytes(volumeBytes) },
                        ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(
                    selected = state.maxVolumeBytes == volumeBytes,
                    onClick = null,
                    enabled = enabled,
                )
                Text(volumeSizeLabel(volumeBytes))
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
internal fun ArchiveExportProtectionCard(
    encrypt: Boolean,
    hasEncryptedJobs: Boolean,
    enabled: Boolean,
    passphrase: String,
    confirmPassphrase: String,
    onEncryptChange: (Boolean) -> Unit,
    onPassphraseChange: (String) -> Unit,
    onConfirmPassphraseChange: (String) -> Unit,
) {
    val focusManager = LocalFocusManager.current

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
                            value = encrypt,
                            enabled = enabled,
                            role = Role.Switch,
                            onValueChange = onEncryptChange,
                        ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.archive_export_encrypt_toggle),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Switch(
                    checked = encrypt,
                    onCheckedChange = null,
                    enabled = enabled,
                )
            }
            if (encrypt || hasEncryptedJobs) {
                if (!encrypt) {
                    Text(
                        text = stringResource(R.string.archive_export_resume_passphrase_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = onPassphraseChange,
                    label = { Text(stringResource(R.string.archive_export_passphrase)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = if (encrypt) ImeAction.Next else ImeAction.Done,
                        ),
                    keyboardActions =
                        KeyboardActions(
                            onNext = { focusManager.moveFocus(FocusDirection.Down) },
                            onDone = { focusManager.clearFocus() },
                        ),
                    singleLine = true,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (encrypt) {
                OutlinedTextField(
                    value = confirmPassphrase,
                    onValueChange = onConfirmPassphraseChange,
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
                    enabled = enabled,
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
internal fun mediaTypeLabel(mediaType: ArchiveMediaType): String =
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
