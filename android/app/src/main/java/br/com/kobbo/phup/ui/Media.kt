package br.com.kobbo.phup.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import br.com.kobbo.phup.data.FileDraft
import br.com.kobbo.phup.media.AudioRecorder
import br.com.kobbo.phup.media.importPhoto
import br.com.kobbo.phup.media.MAX_VIDEO_MS
import br.com.kobbo.phup.media.importPicture
import br.com.kobbo.phup.media.importVideo
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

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
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // O Android pode encerrar o app enquanto a câmera está aberta.
    var shot by rememberSaveable { mutableStateOf<String?>(null) }
    var recording by rememberSaveable { mutableStateOf<String?>(null) }
    var preparing by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }

    fun use(uri: Uri, after: () -> Unit = {}) {
        scope.launch {
            val photo = if (gifs) importPicture(context, uri, stickers = false) else importPhoto(context, uri, side)?.let { Result.success(it) }
            after()
            val problem = if (photo == null) "Não foi possível abrir a foto" else photo.exceptionOrNull()?.message
            if (problem != null) Toast.makeText(context, problem, Toast.LENGTH_SHORT).show() else onPhoto(photo!!.getOrThrow())
        }
    }

    fun useVideo(uri: Uri, after: () -> Unit = {}) {
        progress = 0f
        preparing = scope.launch {
            try {
                importVideo(context, uri) { progress = it }
                    .onSuccess { onVideo?.invoke(it) }
                    .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
            } finally {
                preparing = null
                after()
            }
        }
    }

    preparing?.let { PreparingVideo(progress, onCancel = it::cancel) }

    val gallery = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (onVideo != null && context.contentResolver.getType(uri).orEmpty().startsWith("video/")) useVideo(uri) else use(uri)
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val file = shot?.let(::File) ?: return@rememberLauncherForActivityResult
        shot = null
        if (taken) use(Uri.fromFile(file)) { file.delete() } else file.delete()
    }

    val camcorder = rememberLauncherForActivityResult(RecordVideo) { taken ->
        val file = recording?.let(::File) ?: return@rememberLauncherForActivityResult
        recording = null
        if (taken) useVideo(Uri.fromFile(file)) { file.delete() } else file.delete()
    }

    fun shoot() {
        val folder = File(context.cacheDir, "camera").apply { mkdirs() }
        val file = File.createTempFile("foto", ".jpg", folder)
        shot = file.path
        try {
            camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.arquivos", file))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "Este aparelho não tem câmera", Toast.LENGTH_SHORT).show()
        }
    }

    fun record() {
        val folder = File(context.cacheDir, "camera").apply { mkdirs() }
        val file = File.createTempFile("video", ".mp4", folder)
        recording = file.path
        try {
            camcorder.launch(FileProvider.getUriForFile(context, "${context.packageName}.arquivos", file))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "Este aparelho não grava vídeos", Toast.LENGTH_SHORT).show()
        }
    }

    // Por causa do vídeo nas chamadas, o Android passa a exigir a permissão até para abrir o app da câmera.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) shoot() else Toast.makeText(context, "Para tirar fotos, libere a câmera nas configurações do Android.", Toast.LENGTH_LONG).show()
    }
    val videoPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) record() else Toast.makeText(context, "Para gravar vídeos, libere a câmera nas configurações do Android.", Toast.LENGTH_LONG).show()
    }
    fun withCamera(request: ActivityResultLauncher<String>, action: () -> Unit) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            action()
        } else {
            request.launch(Manifest.permission.CAMERA)
        }
    }

    if (!open) return
    SourceSheet(
        onDismiss,
        onGallery = { gallery.launch(PickVisualMediaRequest(if (onVideo != null) PickVisualMedia.ImageAndVideo else PickVisualMedia.ImageOnly)) },
        onCamera = { withCamera(permission, ::shoot) },
        onRecord = if (onVideo != null) ({ withCamera(videoPermission, ::record) }) else null,
        onRemove, more,
    )
}

/** Abre o app da câmera já com o limite de tempo. */
private object RecordVideo : ActivityResultContracts.CaptureVideo() {
    override fun createIntent(context: Context, input: Uri): Intent =
        super.createIntent(context, input).putExtra(MediaStore.EXTRA_DURATION_LIMIT, (MAX_VIDEO_MS / 1_000).toInt())
}

/** Pede o microfone na primeira vez e começa a gravar. */
@Composable
actual fun rememberStartRecording(recorder: AudioRecorder, onStart: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val start = {
        onStart()
        if (!recorder.start()) Toast.makeText(context, "O microfone está ocupado", Toast.LENGTH_SHORT).show()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            start()
        } else {
            Toast.makeText(context, "Libere o microfone nas configurações do app para gravar", Toast.LENGTH_LONG).show()
        }
    }
    return {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) start() else permission.launch(Manifest.permission.RECORD_AUDIO)
    }
}
