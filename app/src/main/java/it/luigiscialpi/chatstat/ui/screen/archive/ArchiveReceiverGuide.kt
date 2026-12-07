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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import it.luigiscialpi.chatstat.R

/** Stable page that always points to the latest receiver release. */
internal const val RECEIVER_DOWNLOAD_URL = "https://github.com/luigiscialpi/ChatStat-Receiver/releases/latest"

/** Explains how to get and start the PC receiver. The download happens on the PC, so the link can be copied or shared. */
@Composable
@Suppress("FunctionName")
internal fun ReceiverGuideCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.archive_export_guide_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(stringResource(R.string.archive_export_guide_step1), style = MaterialTheme.typography.bodyMedium)
            Text(
                text = RECEIVER_DOWNLOAD_URL,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(stringResource(R.string.archive_export_guide_step2), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.archive_export_guide_step3), style = MaterialTheme.typography.bodyMedium)
            Text(
                text = stringResource(R.string.archive_export_guide_unsigned),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.archive_export_guide_plaintext),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
