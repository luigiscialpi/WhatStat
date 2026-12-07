package it.luigiscialpi.chatstat.ui.component

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.request.ImageRequest
import java.io.File

private val ROOT_STICKER_DIRS =
    listOf(
        "/sdcard/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Stickers",
        "/sdcard/WhatsApp/Media/WhatsApp Stickers",
    )

internal object StickerImageLoader {
    @Volatile
    private var instance: ImageLoader? = null

    fun get(context: Context): ImageLoader =
        instance ?: synchronized(this) {
            instance ?: ImageLoader.Builder(context.applicationContext)
                .components {
                    add(RootFileFetcher.Factory())
                    add(ZipFileFetcher.Factory())
                }
                .build()
                .also { instance = it }
        }
}

/** Path Lite: `zip://...` (letto da [ZipFileFetcher]), assoluto o relativo a `lite_media`. */
private fun liteStickerModel(
    context: Context,
    litePath: String?,
): Any? =
    when {
        litePath.isNullOrBlank() -> null
        litePath.startsWith("zip://") -> litePath
        litePath.startsWith("/") -> File(litePath)
        else -> File(File(context.filesDir, "lite_media"), litePath)
    }

/**
 * Carica l'immagine di uno sticker supportando sia Lite (path privato locale) sia Root
 * (Scoped Storage via [RootFileFetcher], senza chiamare File.exists() sui path esterni).
 */
@Composable
@Suppress("FunctionName")
fun StickerImage(
    fileName: String,
    fallbackIconSize: Dp,
    isLiteMode: Boolean = false,
    litePath: String? = null,
) {
    val context = LocalContext.current
    val candidates: List<Any> =
        remember(fileName, isLiteMode, litePath) {
            if (isLiteMode) {
                listOfNotNull(liteStickerModel(context, litePath))
            } else {
                ROOT_STICKER_DIRS.map { File(it, fileName) }
            }
        }
    var candidateIndex by remember(fileName, isLiteMode, litePath) { mutableIntStateOf(0) }

    if (candidateIndex < candidates.size) {
        AsyncImage(
            model =
                ImageRequest.Builder(context)
                    .data(candidates[candidateIndex])
                    .crossfade(true)
                    .build(),
            imageLoader = StickerImageLoader.get(context),
            contentDescription = fileName,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
            onError = { candidateIndex++ },
        )
    } else {
        Icon(
            Icons.Outlined.PhotoLibrary,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(fallbackIconSize),
        )
    }
}
