package it.luigiscialpi.chatstat.ui.screen.archive

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import it.luigiscialpi.chatstat.R

/** Stable page that always points to the latest receiver release. */
internal const val RECEIVER_DOWNLOAD_URL = "https://github.com/luigiscialpi/ChatStat-Receiver/releases/latest"

/** Explains how to get and start the PC receiver. */
@Composable
@Suppress("FunctionName")
internal fun ReceiverGuideAccordion(
    importing: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var expanded by rememberSaveable(importing) { mutableStateOf(false) }
    ArchiveAccordionCard(
        title =
            stringResource(
                if (importing) {
                    R.string.archive_import_pc_guide_title
                } else {
                    R.string.archive_export_guide_title
                },
            ),
        expanded = expanded,
        onToggle = { expanded = !expanded },
        modifier = modifier,
    ) {
        Text(stringResource(R.string.archive_export_guide_step1), style = MaterialTheme.typography.bodyMedium)
        Text(
            text = RECEIVER_DOWNLOAD_URL,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            stringResource(
                if (importing) {
                    R.string.archive_import_pc_guide_step2
                } else {
                    R.string.archive_export_guide_step2
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            stringResource(
                if (importing) {
                    R.string.archive_import_pc_guide_step3
                } else {
                    R.string.archive_export_guide_step3
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            text = stringResource(R.string.archive_export_guide_unsigned),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!importing) {
            Text(
                text = stringResource(R.string.archive_export_requirement_transfer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.archive_export_requirement_time),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.archive_export_guide_plaintext),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Button(
            onClick = { openReceiverPage(context) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.archive_export_guide_open))
        }
        OutlinedButton(
            onClick = { copyReceiverLink(context) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.archive_export_guide_copy))
        }
        OutlinedButton(
            onClick = { shareReceiverLink(context) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.archive_export_guide_share))
        }
    }
}

@Composable
internal fun ArchiveAccordionCard(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .toggleable(
                            value = expanded,
                            role = Role.Button,
                            onValueChange = { onToggle() },
                        )
                        .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Icon(
                    imageVector = Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp).rotate(if (expanded) 180f else 0f),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (expanded) {
                Column(
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    content = content,
                )
            }
        }
    }
}

private fun openReceiverPage(context: Context) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RECEIVER_DOWNLOAD_URL)))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, R.string.archive_export_guide_no_browser, Toast.LENGTH_LONG).show()
    }
}

private fun copyReceiverLink(context: Context) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.archive_export_pc_title), RECEIVER_DOWNLOAD_URL))
    Toast.makeText(context, R.string.archive_export_guide_copied, Toast.LENGTH_SHORT).show()
}

private fun shareReceiverLink(context: Context) {
    val send =
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, RECEIVER_DOWNLOAD_URL)
        }
    context.startActivity(Intent.createChooser(send, context.getString(R.string.archive_export_guide_share)))
}
