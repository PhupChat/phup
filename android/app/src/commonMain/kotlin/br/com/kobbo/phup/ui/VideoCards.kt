package br.com.kobbo.phup.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import br.com.kobbo.phup.data.Content
import br.com.kobbo.phup.data.MediaFile
import br.com.kobbo.phup.data.SearchQuery
import br.com.kobbo.phup.data.formatDuration
import br.com.kobbo.phup.data.formatSize
import br.com.kobbo.phup.media.VideoPlayer
import br.com.kobbo.phup.media.rememberPhoto
import br.com.kobbo.phup.media.rememberSaveVideo

private val Shade = Color.Black.copy(alpha = 0.55f)

/** A miniatura de um vídeo na conversa. Um toque toca ou, se ele for grande, começa a baixar. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun VideoContent(video: Content.Video, mine: Boolean, onOptions: (() -> Unit)?, query: SearchQuery?, onOpen: () -> Unit) {
    val file = video.file
    val label = when (file) {
        is MediaFile.Ready -> "Ver vídeo"
        MediaFile.Waiting -> "Baixar vídeo"
        else -> null
    }
    Box(
        Modifier
            .width(216.dp)
            .aspectRatio(video.aspect.coerceIn(0.7f, 1.8f))
            .clip(RoundedCornerShape(14.dp))
            .background(PhupColors.Ink)
            .combinedClickable(
                role = Role.Button, onClickLabel = label, onLongClickLabel = "Opções", onLongClick = onOptions,
            ) { if (label != null) onOpen() },
        contentAlignment = Alignment.Center,
    ) {
        video.poster?.let { path ->
            val image by rememberPhoto(path, 800)
            image?.let { Image(it, video.caption.ifBlank { "Vídeo" }, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        }
        if (file == MediaFile.Gone) {
            Text(
                "Vídeo não disponível",
                style = MaterialTheme.typography.bodyMedium, color = Color.White,
                modifier = Modifier.clip(CircleShape).background(Shade).padding(horizontal = 12.dp, vertical = 6.dp),
            )
        } else {
            Box(Modifier.size(54.dp).clip(CircleShape).background(Shade), contentAlignment = Alignment.Center) {
                val progress = video.progress
                when {
                    progress != null && progress > 0f -> CircularProgressIndicator(
                        { progress }, Modifier.size(34.dp), color = Color.White, strokeWidth = 3.dp, trackColor = Color.White.copy(alpha = 0.25f),
                    )
                    progress != null || file == MediaFile.Loading -> CircularProgressIndicator(Modifier.size(34.dp), color = Color.White, strokeWidth = 3.dp)
                    else -> Icon(
                        if (file == MediaFile.Waiting) PhupIcons.Download else PhupIcons.Play,
                        contentDescription = null, tint = Color.White, modifier = Modifier.size(26.dp),
                    )
                }
            }
        }
        val detail = listOfNotNull(
            formatDuration(video.durationMs).takeIf { video.durationMs > 0 },
            formatSize(video.size).takeIf { file == MediaFile.Waiting },
        ).joinToString(" · ")
        if (detail.isNotEmpty()) {
            Text(
                detail,
                style = MaterialTheme.typography.labelMedium, color = Color.White,
                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp).clip(CircleShape).background(Shade).padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
    if (video.caption.isNotBlank()) {
        MessageText(video.caption, mine, onOptions, Modifier.width(216.dp).padding(start = 7.dp, end = 7.dp, top = 5.dp), query)
    }
}

/** Um vídeo da conversa em tela cheia. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun VideoViewer(path: String, caption: String, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    LightStatusBarIcons()
    val save = rememberSaveVideo()
    Column(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) { detectTapGestures {} }.statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            RoundButton(PhupIcons.Close, "Fechar vídeo", onClose, tint = Color.White)
            RoundButton(PhupIcons.Download, "Salvar na galeria", { save(path) }, tint = Color.White)
        }
        VideoPlayer(path, Modifier.weight(1f).fillMaxWidth())
        if (caption.isNotBlank()) {
            Text(caption, style = MaterialTheme.typography.bodyLarge, color = Color.White, modifier = Modifier.fillMaxWidth().padding(20.dp))
        }
    }
}

/** Enquanto o vídeo escolhido fica menor. [progress] vai de 0 a 1. */
@Composable
fun PreparingVideo(progress: Float, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Preparando o vídeo", style = MaterialTheme.typography.titleLarge) },
        text = {
            if (progress > 0f) {
                LinearProgressIndicator({ progress }, Modifier.fillMaxWidth(), color = PhupColors.Accent, trackColor = PhupColors.Soft)
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = PhupColors.Accent, trackColor = PhupColors.Soft)
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onCancel) { Text("Cancelar") } },
    )
}
