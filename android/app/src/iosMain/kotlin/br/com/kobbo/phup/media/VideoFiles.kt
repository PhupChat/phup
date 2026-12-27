@file:OptIn(ExperimentalForeignApi::class)

package br.com.kobbo.phup.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitViewController
import br.com.kobbo.phup.data.FileDraft
import br.com.kobbo.phup.data.FileType
import br.com.kobbo.phup.data.LocalFile
import br.com.kobbo.phup.data.MAX_FILE
import br.com.kobbo.phup.data.diskDispatcher
import br.com.kobbo.phup.data.newId
import br.com.kobbo.phup.data.toByteArray
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.setActive
import platform.AVFoundation.AVAssetExportPreset1280x720
import platform.AVFoundation.AVAssetExportPreset640x480
import platform.AVFoundation.AVAssetExportPreset960x540
import platform.AVFoundation.AVAssetExportSession
import platform.AVFoundation.AVAssetExportSessionStatusCompleted
import platform.AVFoundation.AVAssetImageGenerator
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVFileTypeMPEG4
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVMetadataItemFilter
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.fileLengthLimit
import platform.AVFoundation.metadata
import platform.AVFoundation.metadataItemFilter
import platform.AVFoundation.naturalSize
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.preferredTransform
import platform.AVFoundation.tracksWithMediaType
import platform.AVKit.AVPlayerViewController
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectApplyAffineTransform
import platform.CoreGraphics.CGRectMake
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMake
import platform.Foundation.NSURL
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation

/** O que interessa de um vídeo, já na posição em que ele aparece. */
internal class VideoFacts(val width: Int, val height: Int, val durationMs: Long)

private fun open(file: LocalFile) = AVURLAsset(NSURL.fileURLWithPath(file.path), null)

internal fun videoFacts(file: LocalFile): VideoFacts? = facts(open(file))

private fun facts(video: AVURLAsset): VideoFacts? {
    val track = video.tracksWithMediaType(AVMediaTypeVideo).firstOrNull() as? AVAssetTrack ?: return null
    val seconds = CMTimeGetSeconds(video.duration)
    if (seconds.isNaN() || seconds <= 0) return null
    val (width, height) = track.naturalSize.useContents { width to height }
    return CGRectApplyAffineTransform(CGRectMake(0.0, 0.0, width, height), track.preferredTransform).useContents {
        VideoFacts(abs(size.width).roundToInt(), abs(size.height).roundToInt(), (seconds * 1_000).roundToLong())
    }
}

/**
 * Prepara um vídeo para enviar: reduz, tira o lugar onde ele foi gravado e guarda um quadro como miniatura.
 * [source] é apagado no fim.
 */
internal suspend fun videoDraft(source: LocalFile, bitrate: (durationMs: Long) -> Long = ::videoBitrate, onProgress: (Float) -> Unit = {}): FileDraft {
    val target = temporaryPlace("video-${newId()}.mp4")
    var draft: FileDraft? = null
    try {
        val original = withContext(diskDispatcher) { videoFacts(source) } ?: throw FileProblem(VIDEO_BROKEN)
        if (original.durationMs > MAX_VIDEO_MS) throw FileProblem(VIDEO_TOO_LONG)
        val limit = bitrate(original.durationMs) * original.durationMs / 8_000
        // O iPhone pode cortar o fim para caber no limite: aí tenta de novo com menos pontos.
        for (preset in listOf(AVAssetExportPreset1280x720, AVAssetExportPreset960x540, AVAssetExportPreset640x480)) {
            if (!shrink(source, target, preset, limit, onProgress)) throw FileProblem(VIDEO_BROKEN)
            draft = withContext(diskDispatcher) { finished(target, original) }
            if (draft != null) break
        }
        return draft ?: throw FileProblem(VIDEO_BROKEN)
    } finally {
        source.delete()
        if (draft == null) target.delete()
    }
}

private fun finished(target: LocalFile, original: VideoFacts): FileDraft? {
    val facts = videoFacts(target) ?: return null
    val whole = facts.durationMs >= original.durationMs - 500
    if (!whole || target.length() !in 1..MAX_FILE) return null
    return FileDraft(FileType.Video, target.path, facts.width, facts.height, facts.durationMs, poster = posterOf(open(target), facts.durationMs))
}

private fun posterOf(video: AVURLAsset, durationMs: Long): ByteArray? {
    val generator = AVAssetImageGenerator(video)
    generator.appliesPreferredTrackTransform = true
    val frame = generator.copyCGImageAtTime(CMTimeMake(posterTime(durationMs), 1_000), null, null) ?: return null
    val jpeg = UIImageJPEGRepresentation(UIImage.imageWithCGImage(frame), 0.9)?.toByteArray()
    CGImageRelease(frame)
    return jpeg?.let(::linkPicture)?.jpeg
}

/** Regrava em H.264, que todo celular abre, sem os dados escondidos no original. */
private suspend fun shrink(source: LocalFile, target: LocalFile, preset: String, limit: Long, onProgress: (Float) -> Unit): Boolean = coroutineScope {
    target.delete()
    val export = AVAssetExportSession.exportSessionWithAsset(open(source), preset) ?: return@coroutineScope false
    export.outputURL = NSURL.fileURLWithPath(target.path)
    export.outputFileType = AVFileTypeMPEG4
    export.shouldOptimizeForNetworkUse = true
    export.fileLengthLimit = limit
    export.metadata = emptyList<Any>()
    export.metadataItemFilter = AVMetadataItemFilter.metadataItemFilterForSharing()
    val watcher = launch {
        while (isActive) {
            onProgress(export.progress)
            delay(200)
        }
    }
    suspendCancellableCoroutine { reply ->
        export.exportAsynchronouslyWithCompletionHandler { if (reply.isActive) reply.resume(Unit) }
        reply.invokeOnCancellation { export.cancelExport() }
    }
    watcher.cancel()
    export.status == AVAssetExportSessionStatusCompleted
}

@Composable
actual fun VideoPlayer(path: String, modifier: Modifier) {
    val screen = remember(path) {
        AVPlayerViewController().also { it.player = AVPlayer(NSURL.fileURLWithPath(path)) }
    }
    DisposableEffect(screen) {
        // Toca mesmo com o iPhone no silencioso, como nos outros apps.
        AVAudioSession.sharedInstance().setCategory(AVAudioSessionCategoryPlayback, null)
        AVAudioSession.sharedInstance().setActive(true, null)
        screen.player?.play()
        onDispose {
            screen.player?.pause()
            screen.player = null
            releaseSound()
        }
    }
    UIKitViewController({ screen }, modifier)
}

@Composable
actual fun rememberSaveVideo(): (path: String) -> Unit = ::saveVideoToGallery
