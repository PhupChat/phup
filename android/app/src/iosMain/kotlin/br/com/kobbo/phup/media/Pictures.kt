package br.com.kobbo.phup.media

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import br.com.kobbo.phup.data.FileDraft
import br.com.kobbo.phup.data.LocalFile
import br.com.kobbo.phup.data.diskDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import org.jetbrains.skia.Image as SkiaImage

actual fun deleteFile(path: String) {
    LocalFile(path).delete()
}

/** As fotos abertas por último, para não piscarem ao rolar a conversa. Só na linha das telas. */
private object Recent {
    private const val LIMIT = 48L * 1024 * 1024
    private val photos = LinkedHashMap<String, ImageBitmap>()
    private var size = 0L

    private fun weight(photo: ImageBitmap) = photo.width * photo.height * 4L

    fun get(path: String): ImageBitmap? = photos.remove(path)?.also { photos[path] = it }

    fun put(path: String, photo: ImageBitmap) {
        photos.remove(path)?.let { size -= weight(it) }
        photos[path] = photo
        size += weight(photo)
        while (size > LIMIT && photos.size > 1) {
            val oldest = photos.keys.first()
            size -= weight(photos.remove(oldest)!!)
        }
    }
}

@Composable
actual fun rememberPhoto(path: String, side: Int): State<ImageBitmap?> = key(path) {
    produceState(Recent.get(path)) {
        if (value != null) return@produceState
        value = withContext(diskDispatcher) {
            runCatching { SkiaImage.makeFromEncoded(LocalFile(path).readBytes()).toComposeImageBitmap() }.getOrNull()
        }?.also { Recent.put(path, it) }
    }
}

actual suspend fun toPortrait(photo: FileDraft): ByteArray? = withContext(diskDispatcher) { portrait(photo.source) }

@Composable
actual fun MovingPicture(source: String, description: String, modifier: Modifier, crop: Boolean, onLoad: (Boolean) -> Unit) {
    key(source) {
        val picture by produceState<ImageBitmap?>(null) {
            val frames = try {
                val bytes = if (source.startsWith("https://")) RemotePictures.get(source) else withContext(diskDispatcher) { LocalFile(source).readBytes() }
                withContext(Dispatchers.Default) { Frames(bytes) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                null
            } catch (_: IllegalArgumentException) {
                null // não é uma imagem
            }
            if (frames == null) {
                onLoad(false)
                return@produceState
            }
            var frame = 0
            while (isActive) {
                val opened = withContext(Dispatchers.Default) { runCatching { frames.open(frame).toComposeImageBitmap() }.getOrNull() }
                if (frame == 0 && value == null) onLoad(opened != null)
                if (opened != null) value = opened
                if (frames.count == 1 || opened == null) break
                delay(frames.duration(frame))
                frame = (frame + 1) % frames.count
            }
        }
        Box(modifier.semantics { contentDescription = description }) {
            picture?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = if (crop) ContentScale.Crop else ContentScale.Fit) }
        }
    }
}

@Composable
actual fun temporaryFolder(name: String): LocalFile = remember(name) { temporaryPlace(name) }

@Composable
actual fun rememberSaveFile(): (path: String, name: String) -> Unit = ::shareFile

@Composable
actual fun rememberSavePhoto(): (path: String) -> Unit = ::saveToGallery

@Composable
actual fun rememberMicrophone(): Microphone = remember { IosMicrophone() }

@Composable
actual fun rememberSpeaker(): Speaker = remember { IosSpeaker() }
