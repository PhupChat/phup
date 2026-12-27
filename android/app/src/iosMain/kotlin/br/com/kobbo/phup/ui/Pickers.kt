package br.com.kobbo.phup.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import br.com.kobbo.phup.data.ChatRepository
import br.com.kobbo.phup.data.Contact
import br.com.kobbo.phup.data.Content
import br.com.kobbo.phup.data.FileDraft
import br.com.kobbo.phup.data.FileType
import br.com.kobbo.phup.data.LocalFile
import br.com.kobbo.phup.data.PhoneContact
import br.com.kobbo.phup.data.Place
import br.com.kobbo.phup.data.SharedContact
import br.com.kobbo.phup.data.diskDispatcher
import br.com.kobbo.phup.data.newId
import br.com.kobbo.phup.media.AudioRecorder
import br.com.kobbo.phup.media.Chosen
import br.com.kobbo.phup.media.FileProblem
import br.com.kobbo.phup.media.PHOTO_SIDE
import br.com.kobbo.phup.media.chooseContact
import br.com.kobbo.phup.media.chooseFiles
import br.com.kobbo.phup.media.chooseFromGallery
import br.com.kobbo.phup.media.choosePhone
import br.com.kobbo.phup.media.deleteFile
import br.com.kobbo.phup.media.hasCamera
import br.com.kobbo.phup.media.recordVideo
import br.com.kobbo.phup.media.takePhoto
import br.com.kobbo.phup.media.temporaryPlace
import br.com.kobbo.phup.media.toDraft
import br.com.kobbo.phup.media.videoDraft
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image as SkiaImage
import platform.AVFAudio.AVAudioSession
import platform.AVFoundation.AVAuthorizationStatusDenied
import platform.AVFoundation.AVAuthorizationStatusRestricted
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.authorizationStatusForMediaType
import platform.Foundation.NSBundle

/** A primeira vez, quem pergunta se pode usar a câmera é o próprio iPhone. */
private fun checkCamera() {
    if (!hasCamera()) throw FileProblem("Este aparelho não tem câmera")
    val permission = AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo)
    if (permission == AVAuthorizationStatusDenied || permission == AVAuthorizationStatusRestricted) {
        throw FileProblem("Libere a câmera para o Phup nos Ajustes do iPhone")
    }
}

private suspend fun photograph(side: Int): FileDraft? {
    checkCamera()
    return takePhoto()?.let { toDraft(it, side) }
}

/** Faz [block] e mostra o que deu errado, se algo deu. */
private fun CoroutineScope.attempt(block: suspend () -> Unit): Job {
    return launch {
        try {
            block()
        } catch (e: FileProblem) {
            IosPlatform.toast(e.message, long = true)
        }
    }
}

@Composable
actual fun PhotoSourceSheet(
    open: Boolean,
    onDismiss: () -> Unit,
    onRemove: (() -> Unit)?,
    more: @Composable () -> Unit,
    gifs: Boolean,
    side: Int,
    onVideo: ((FileDraft) -> Unit)?,
    onPhoto: (FileDraft) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val deliver by rememberUpdatedState(onPhoto)
    val deliverVideo by rememberUpdatedState(onVideo)
    // `null` se nenhum vídeo está sendo preparado.
    var progress by remember { mutableStateOf<Float?>(null) }
    var work by remember { mutableStateOf<Job?>(null) }

    suspend fun prepare(source: LocalFile) {
        progress = 0f
        deliverVideo?.invoke(videoDraft(source) { progress = it })
    }

    /** O aviso some no fim, tenha dado certo ou não. */
    fun start(block: suspend () -> Unit) {
        work = scope.attempt { try { block() } finally { progress = null } }
    }

    progress?.let { PreparingVideo(it, onCancel = { work?.cancel() }) }
    if (!open) return
    SourceSheet(
        onDismiss,
        onGallery = {
            start {
                val chosen = chooseFromGallery(videos = onVideo != null, onVideo = { progress = 0f })
                if (chosen?.isVideo == true) prepare(chosen.file) else if (chosen != null) deliver(toDraft(chosen, side, gifs))
            }
        },
        onCamera = { scope.attempt { photograph(side)?.let { deliver(it) } } },
        onRecord = if (onVideo == null) null else ({
            start {
                checkCamera()
                recordVideo()?.let { prepare(it) }
            }
        }),
        onRemove, more,
    )
}

@Composable
actual fun rememberPickFiles(onPick: (List<FileDraft>) -> Unit): () -> Unit {
    val scope = rememberCoroutineScope()
    return {
        scope.launch {
            val (files, problem) = chooseFiles()
            if (problem != null) IosPlatform.toast(problem, long = true)
            if (files.isNotEmpty()) onPick(files)
        }
    }
}

/** A galeria do iPhone não separa só os GIFs: uma foto comum escolhida aqui segue como foto. */
@Composable
actual fun rememberPickGif(onPick: (FileDraft) -> Unit): () -> Unit {
    val scope = rememberCoroutineScope()
    return { scope.attempt { chooseFromGallery()?.let { onPick(toDraft(it, PHOTO_SIDE, gifs = true)) } } }
}

@Composable
actual fun rememberLinkContact(onPick: (PhoneContact) -> Unit): () -> Unit {
    val scope = rememberCoroutineScope()
    return { scope.launch { chooseContact()?.let(onPick) } }
}

@Composable
actual fun rememberPickPhone(onPick: (SharedContact) -> Unit): () -> Unit {
    val scope = rememberCoroutineScope()
    return { scope.launch { choosePhone()?.let(onPick) } }
}

@Composable
actual fun rememberStickerStudio(): StickerStudio = IosStickers

private object IosStickers : StickerStudio {
    override fun pack() = NSBundle.mainBundle.pathsForResourcesOfType("webp", "stickers").filterIsInstance<String>().sorted()

    override suspend fun copy(source: String): FileDraft? = withContext(diskDispatcher) {
        try {
            val target = temporaryPlace("sticker-${newId()}")
            val bytes = LocalFile(source).readBytes()
            target.writeBytes(bytes)
            val picture = SkiaImage.makeFromEncoded(bytes)
            FileDraft(FileType.Sticker, target.path, picture.width, picture.height)
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    override suspend fun write(picture: ImageBitmap): String? = withContext(diskDispatcher) {
        val image = SkiaImage.makeFromBitmap(picture.asSkiaBitmap())
        val data = image.encodeToData(EncodedImageFormat.WEBP, 85) ?: image.encodeToData(EncodedImageFormat.PNG) ?: return@withContext null
        val target = temporaryPlace("sticker-${newId()}")
        try {
            target.writeBytes(data.bytes)
            target.path
        } catch (_: IOException) {
            null // sem espaço
        }
    }
}

/** Uma imagem com fundo transparente fica como é; o resto passa antes por foto, que já vem reduzida. */
@Composable
actual fun rememberPickForSticker(onPick: (ImageBitmap?) -> Unit): () -> Unit {
    val scope = rememberCoroutineScope()
    return {
        scope.attempt {
            val chosen = chooseFromGallery() ?: return@attempt
            onPick(withContext(diskDispatcher) { readForSticker(chosen) })
        }
    }
}

private suspend fun readForSticker(chosen: Chosen): ImageBitmap? {
    fun open(path: String) = runCatching { SkiaImage.makeFromEncoded(LocalFile(path).readBytes()) }.getOrNull()
    // O Skia não abre o formato das fotos do iPhone nem aplica a rotação da câmera: só interessa se há transparência.
    val direct = open(chosen.file.path)?.takeIf { !it.isOpaque && it.width <= PHOTO_SIDE && it.height <= PHOTO_SIDE }
    if (direct != null) {
        chosen.file.delete()
        return direct.toComposeImageBitmap()
    }
    val photo = toDraft(chosen, PHOTO_SIDE, gifs = false)
    return open(photo.source)?.toComposeImageBitmap().also { deleteFile(photo.source) }
}

@Composable
actual fun LocationSheet(to: Contact, onDismiss: () -> Unit, onSend: (Place, liveFor: Long?) -> Unit) {
    LaunchedEffect(Unit) {
        IosPlatform.notReady()
        onDismiss()
    }
}

/** O mapa daqui ainda não foi ligado: o lugar abre no app Mapas. */
@Composable
actual fun MapScreen(repository: ChatRepository, chatId: String, messageId: String, onBack: () -> Unit) {
    LaunchedEffect(Unit) {
        val message = repository.chats.value.find { it.contact.id == chatId }?.messages?.find { it.id == messageId }
        (message?.content as? Content.Location)?.place?.let { IosPlatform.open("https://maps.apple.com/?q=${it.latitude},${it.longitude}") }
        onBack()
    }
}

@Composable
actual fun MapPicture(place: Place, person: Contact?, modifier: Modifier) {
    Box(modifier.background(PhupColors.Note), contentAlignment = Alignment.Center) { MapMarker(person) }
}

@Composable
actual fun rememberStartRecording(recorder: AudioRecorder, onStart: () -> Unit): () -> Unit {
    val scope = rememberCoroutineScope()
    return {
        AVAudioSession.sharedInstance().requestRecordPermission { granted ->
            // A resposta pode vir fora da linha das telas.
            scope.launch {
                if (granted) {
                    onStart()
                    if (!recorder.start()) IosPlatform.toast("O microfone está ocupado")
                } else {
                    IosPlatform.toast("Libere o microfone para o Phup nos Ajustes do iPhone", long = true)
                }
            }
        }
    }
}

@Composable
actual fun pictureReceiver(onPicture: (FileDraft) -> Unit): Modifier = Modifier

/** Um emoji mais novo que o iPhone aparece como um quadro vazio, que é raro. */
actual fun emojiCheck(): (String) -> Boolean = { true }
