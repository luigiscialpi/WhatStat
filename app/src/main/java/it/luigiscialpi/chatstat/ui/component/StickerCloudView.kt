package it.luigiscialpi.chatstat.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import it.luigiscialpi.chatstat.data.db.model.StickerStat

@OptIn(ExperimentalLayoutApi::class)
@Composable
@Suppress("FunctionName")
fun InteractiveStickerCloud(
    stickers: List<StickerStat>,
    modifier: Modifier = Modifier,
    onStickerClick: ((String, Int) -> Unit)? = null,
    isLiteMode: Boolean = false,
) {
    if (stickers.isEmpty()) return

    val maxFreq = remember(stickers) { stickers.maxOf { it.count }.toFloat().coerceAtLeast(1f) }

    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        stickers.forEach { sticker ->
            val ratio = sticker.count / maxFreq
            // Size from 40dp (least used) to 80dp (most used)
            val size = (40 + ratio * 40).dp

            StickerCloudItem(
                fileName = sticker.fileName,
                count = sticker.count,
                size = size,
                isLiteMode = isLiteMode,
                litePath = sticker.filePath,
                onClick =
                    if (onStickerClick != null) {
                        { onStickerClick(sticker.fileName, sticker.count) }
                    } else {
                        null
                    },
            )
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun StickerCloudItem(
    fileName: String,
    count: Int,
    size: Dp,
    onClick: (() -> Unit)?,
    isLiteMode: Boolean = false,
    litePath: String? = null,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier =
                Modifier
                    .size(size)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            StickerImage(
                fileName = fileName,
                fallbackIconSize = size * 0.5f,
                isLiteMode = isLiteMode,
                litePath = litePath,
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            "(%d)".format(count),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
