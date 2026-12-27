package br.com.kobbo.phup.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import br.com.kobbo.phup.data.FileDraft
import br.com.kobbo.phup.media.ASSET
import br.com.kobbo.phup.media.deleteFile
import br.com.kobbo.phup.media.importPhoto
import br.com.kobbo.phup.media.importPicture
import br.com.kobbo.phup.media.stickerDraft
import br.com.kobbo.phup.media.toSticker
import java.io.IOException
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val STICKER_SIDE = 512

@Composable
actual fun rememberStickerStudio(): StickerStudio {
    val context = LocalContext.current
    return remember(context) {
        object : StickerStudio {
            override fun pack() = context.assets.list("stickers").orEmpty().sorted().map { "${ASSET}stickers/$it" }

            override suspend fun copy(source: String) = stickerDraft(context, source)

            override suspend fun write(picture: ImageBitmap): String? = withContext(Dispatchers.IO) {
                try {
                    picture.asAndroidBitmap().toSticker(context).path
                } catch (_: IOException) {
                    null // sem espaço
                }
            }
        }
    }
}

@Composable
actual fun rememberPickForSticker(onPick: (ImageBitmap?) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { onPick(readForSticker(context, uri)?.asImageBitmap()) }
    }
    return { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
}

private suspend fun readForSticker(context: Context, uri: Uri): Bitmap? {
    val type = context.contentResolver.getType(uri)
    // Regravar como foto perderia o fundo transparente.
    if (type == "image/png" || type == "image/webp") {
        return withContext(Dispatchers.IO) {
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= STICKER_SIDE) sample *= 2
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
        }
    }
    val photo = importPhoto(context, uri) ?: return null
    return withContext(Dispatchers.IO) { BitmapFactory.decodeFile(photo.source).also { deleteFile(photo.source) } }
}

@Composable
actual fun rememberPickGif(onPick: (FileDraft) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            importPicture(context, uri, stickers = false)
                .onSuccess(onPick)
                .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
        }
    }
    return { picker.launch(PickVisualMediaRequest(PickVisualMedia.SingleMimeType("image/gif"))) }
}
