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
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import br.com.kobbo.phup.data.FileDraft
import br.com.kobbo.phup.media.AudioRecorder
import br.com.kobbo.phup.media.importPhoto
import br.com.kobbo.phup.media.MAX_VIDEO_MS
import br.com.kobbo.phup.media.PHOTO_SIDE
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
    val shoot = rememberCamera(ActivityResultContracts.TakePicture(), ".jpg", "Este aparelho não tem câmera", "tirar fotos") { file ->
        use(Uri.fromFile(file)) { file.delete() }
    }
    val record = rememberCamera(RecordVideo, ".mp4", "Este aparelho não grava vídeos", "gravar vídeos") { file ->
        useVideo(Uri.fromFile(file)) { file.delete() }
    }

    if (!open) return
    SourceSheet(
        onDismiss,
        onGallery = { gallery.launch(PickVisualMediaRequest(if (onVideo != null) PickVisualMedia.ImageAndVideo else PickVisualMedia.ImageOnly)) },
        onCamera = shoot,
        onRecord = record.takeIf { onVideo != null },
        onRemove, more,
    )
}

/** Abre o app da câmera, com a permissão pedida na primeira vez. [onTaken] recebe o arquivo e o apaga. */
@Composable
private fun rememberCamera(
    contract: ActivityResultContract<Uri, Boolean>,
    extension: String,
    missing: String,
    purpose: String,
    onTaken: (File) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    // O Android pode encerrar o app enquanto a câmera está aberta.
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(contract) { taken ->
        val file = pending?.let(::File) ?: return@rememberLauncherForActivityResult
        pending = null
        if (taken) onTaken(file) else file.delete()
    }

    fun open() {
        val folder = File(context.cacheDir, "camera").apply { mkdirs() }
        val file = File.createTempFile("camera", extension, folder)
        pending = file.path
        try {
            camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.arquivos", file))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, missing, Toast.LENGTH_SHORT).show()
        }
    }

    // Por causa do vídeo nas chamadas, o Android passa a exigir a permissão até para abrir o app da câmera.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) open() else Toast.makeText(context, "Para $purpose, libere a câmera nas configurações do Android.", Toast.LENGTH_LONG).show()
    }
    return {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            open()
        } else {
            permission.launch(Manifest.permission.CAMERA)
        }
    }
}

@Composable
actual fun rememberTakeSelfie(onPhoto: (FileDraft) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val deliver by rememberUpdatedState(onPhoto)
    return rememberCamera(TakeSelfie, ".jpg", "Este aparelho não tem câmera", "tirar a selfie") { file ->
        scope.launch {
            val photo = importPhoto(context, Uri.fromFile(file), PHOTO_SIDE)
            file.delete()
            if (photo != null) deliver(photo) else Toast.makeText(context, "Não foi possível abrir a foto", Toast.LENGTH_SHORT).show()
        }
    }
}

/** O Android não tem um pedido oficial da câmera da frente: cada app de câmera lê um destes, ou nenhum. */
private object TakeSelfie : ActivityResultContracts.TakePicture() {
    override fun createIntent(context: Context, input: Uri): Intent =
        super.createIntent(context, input)
            .putExtra("android.intent.extras.CAMERA_FACING", 1)
            .putExtra("android.intent.extras.LENS_FACING_FRONT", 1)
            .putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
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
