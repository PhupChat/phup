@file:OptIn(UnstableApi::class)

package br.com.kobbo.phup.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.muxer.Muxer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.DefaultMuxer
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import androidx.media3.ui.PlayerView
import br.com.kobbo.phup.data.FileDraft
import br.com.kobbo.phup.data.FileType
import br.com.kobbo.phup.data.MAX_FILE
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** O que interessa de um vídeo, já na posição em que ele aparece. */
private class VideoFacts(val width: Int, val height: Int, val durationMs: Long, val bitrate: Long, val wideColors: Boolean)

/** Prepara um vídeo para enviar: reduz, tira o lugar onde ele foi gravado e guarda um quadro como miniatura. */
suspend fun importVideo(context: Context, uri: Uri, onProgress: (Float) -> Unit): Result<FileDraft> {
    val target = withContext(Dispatchers.IO) { File.createTempFile("video", ".mp4", context.cacheDir) }
    var draft: FileDraft? = null
    try {
        val facts = withContext(Dispatchers.IO) { read(context, uri) { facts(it) } } ?: return Result.failure(FileProblem(VIDEO_BROKEN))
        if (facts.durationMs > MAX_VIDEO_MS) return Result.failure(FileProblem(VIDEO_TOO_LONG))
        val done = withContext(Dispatchers.Main) { shrink(context, uri, facts, target, onProgress) }
        if (!done || target.length() !in 1..MAX_FILE) return Result.failure(FileProblem(VIDEO_BROKEN))
        draft = withContext(Dispatchers.IO) {
            read(context, Uri.fromFile(target)) { video ->
                val final = facts(video) ?: return@read null
                val poster = video.getFrameAtTime(posterTime(final.durationMs) * 1_000)?.let(::posterOf)
                FileDraft(FileType.Video, target.path, final.width, final.height, final.durationMs, poster = poster)
            }
        }
        return draft?.let { Result.success(it) } ?: Result.failure(FileProblem(VIDEO_BROKEN))
    } finally {
        if (draft == null) target.delete()
    }
}

private fun <T> read(context: Context, uri: Uri, block: (MediaMetadataRetriever) -> T?): T? {
    val video = MediaMetadataRetriever()
    return try {
        video.setDataSource(context, uri)
        block(video)
    } catch (_: RuntimeException) { // não é um vídeo, ou o endereço não abre mais
        null
    } finally {
        try {
            video.release()
        } catch (_: IOException) {
        }
    }
}

private fun facts(video: MediaMetadataRetriever): VideoFacts? {
    fun number(key: Int) = video.extractMetadata(key)?.toLongOrNull()
    val width = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: return null
    val height = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: return null
    val turned = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) in listOf(90L, 270L)
    val transfer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) number(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER)?.toInt() else null
    return VideoFacts(
        if (turned) height else width, if (turned) width else height,
        number(MediaMetadataRetriever.METADATA_KEY_DURATION) ?: return null,
        number(MediaMetadataRetriever.METADATA_KEY_BITRATE) ?: Long.MAX_VALUE,
        transfer == MediaFormat.COLOR_TRANSFER_HLG || transfer == MediaFormat.COLOR_TRANSFER_ST2084,
    )
}

private fun posterOf(frame: Bitmap): ByteArray? =
    toLinkPicture(ByteArrayOutputStream().also { frame.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray())?.jpeg

/** Regrava em H.264, que todo celular abre. O que já é pequeno só troca de embalagem, sem perder qualidade. */
private suspend fun shrink(context: Context, uri: Uri, facts: VideoFacts, target: File, onProgress: (Float) -> Unit): Boolean = coroutineScope {
    val bitrate = videoBitrate(facts.durationMs)
    val large = min(facts.width, facts.height) > VIDEO_SIDE
    val encoder = DefaultEncoderFactory.Builder(context).apply {
        if (large || facts.wideColors || facts.bitrate > bitrate * 5 / 4) {
            setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate.toInt()).build())
        }
    }.build()
    val effects = if (large) listOf<Effect>(Presentation.createForShortSide(VIDEO_SIDE)) else emptyList()
    val item = EditedMediaItem.Builder(MediaItem.fromUri(uri)).setEffects(Effects(emptyList(), effects)).build()
    val composition = Composition.Builder(EditedMediaItemSequence.Builder(item).build())
        .setHdrMode(if (facts.wideColors) Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL else Composition.HDR_MODE_KEEP_HDR)
        .build()
    var watcher: Job? = null
    val done = suspendCancellableCoroutine { reply ->
        val transformer = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(encoder)
            .setMuxerFactory(PrivateMuxer)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    if (reply.isActive) reply.resume(true)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    if (reply.isActive) reply.resume(false)
                }
            })
            .build()
        transformer.start(composition, target.path)
        watcher = watch(transformer, onProgress)
        reply.invokeOnCancellation { transformer.cancel() }
    }
    watcher?.cancel()
    done
}

private fun CoroutineScope.watch(transformer: Transformer, onProgress: (Float) -> Unit) = launch {
    val holder = ProgressHolder()
    while (isActive) {
        if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress / 100f)
        delay(200)
    }
}

/** Não copia os dados escondidos no original, como o lugar da gravação. */
private object PrivateMuxer : Muxer.Factory {
    private val real = DefaultMuxer.Factory()

    override fun create(path: String): Muxer {
        val muxer = real.create(path)
        return object : Muxer by muxer {
            override fun addMetadataEntry(metadataEntry: Metadata.Entry) = Unit
        }
    }

    override fun getSupportedSampleMimeTypes(trackType: Int) = real.getSupportedSampleMimeTypes(trackType)
}

@Composable
actual fun VideoPlayer(path: String, modifier: Modifier) {
    val context = LocalContext.current
    // Virar o celular recria a tela: o vídeo segue de onde estava.
    var position by rememberSaveable(path) { mutableLongStateOf(0L) }
    var playing by rememberSaveable(path) { mutableStateOf(true) }
    val player = remember(path) {
        ExoPlayer.Builder(context)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build().apply {
                setMediaItem(MediaItem.fromUri(Uri.fromFile(File(path))), position)
                playWhenReady = playing
                prepare()
            }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        position = player.currentPosition
        playing = player.playWhenReady
        player.pause()
    }
    DisposableEffect(player) { onDispose { player.release() } }
    AndroidView(
        factory = {
            PlayerView(it).apply {
                setShowNextButton(false)
                setShowPreviousButton(false)
                setShowRewindButton(false)
                setShowFastForwardButton(false)
                keepScreenOn = true
            }
        },
        modifier = modifier,
        onRelease = { it.player = null },
    ) { it.player = player }
}
