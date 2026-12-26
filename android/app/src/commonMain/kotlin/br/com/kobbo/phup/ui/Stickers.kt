package br.com.kobbo.phup.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.kobbo.phup.data.ChatRepository
import br.com.kobbo.phup.data.FileDraft
import br.com.kobbo.phup.media.MovingPicture
import br.com.kobbo.phup.media.deleteFile
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private const val STICKER_SIDE = 512

/** O que muda de um celular para o outro ao mexer com stickers. */
interface StickerStudio {
    /** Os que vêm no app, em ordem. */
    fun pack(): List<String>

    /** Uma cópia, pronta para enviar. */
    suspend fun copy(source: String): FileDraft?

    /** Grava o desenho e devolve o caminho. */
    suspend fun write(picture: ImageBitmap): String?
}

@Composable
expect fun rememberStickerStudio(): StickerStudio

/** Abre a galeria. O fundo transparente fica. [onPick] recebe `null` se a imagem não abriu. */
@Composable
expect fun rememberPickForSticker(onPick: (ImageBitmap?) -> Unit): () -> Unit

/** Os stickers do app e os da pessoa, prontos para enviar. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun StickerGrid(repository: ChatRepository, modifier: Modifier, onSend: (FileDraft) -> Unit) {
    val platform = rememberPlatform()
    val studio = rememberStickerStudio()
    val scope = rememberCoroutineScope()
    val mine by repository.stickers.all.collectAsStateWithLifecycle()
    val pack = remember(studio) { studio.pack() }
    var removing by remember { mutableStateOf<String?>(null) }
    var making by remember { mutableStateOf<ImageBitmap?>(null) }
    val pick = rememberPickForSticker { picture ->
        making = picture
        if (picture == null) platform.toast("Não foi possível abrir a imagem")
    }
    val send = { source: String -> scope.launch { studio.copy(source)?.let(onSend) } }
    LazyVerticalGrid(
        GridCells.Adaptive(78.dp), modifier.padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) { GridTitle("Meus stickers") }
        item {
            Column(
                Modifier.aspectRatio(1f).clip(RoundedCornerShape(16.dp)).background(PhupColors.Soft)
                    .clickable(role = Role.Button) { pick() },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(PhupIcons.Plus, contentDescription = null, tint = PhupColors.Accent)
                Text("Criar", style = MaterialTheme.typography.labelMedium, color = PhupColors.Accent)
            }
        }
        items(mine, key = { it }) { path ->
            MovingPicture(
                path, "Meu sticker",
                Modifier.aspectRatio(1f).clip(RoundedCornerShape(12.dp)).combinedClickable(
                    role = Role.Button, onLongClickLabel = "Remover", onLongClick = { removing = path },
                ) { send(path) },
            )
        }
        item(span = { GridItemSpan(maxLineSpan) }) { GridTitle("Phup") }
        items(pack, key = { it }) { source ->
            MovingPicture(source, stickerName(source), Modifier.aspectRatio(1f).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { send(source) })
        }
    }
    removing?.let { path ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remover dos meus stickers?", style = MaterialTheme.typography.titleLarge) },
            text = { Text("Ele continua nas conversas em que já foi enviado.", style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton({
                    scope.launch { repository.stickers.remove(path) }
                    removing = null
                }) { Text("Remover") }
            },
            dismissButton = { TextButton({ removing = null }) { Text("Cancelar") } },
        )
    }
    making?.let { picture ->
        StickerMaker(picture, onDismiss = { making = null }) { sticker ->
            making = null
            scope.launch {
                val path = studio.write(sticker)
                val kept = path != null && repository.stickers.keep(path)
                path?.let(::deleteFile)
                if (!kept) platform.toast("Não foi possível guardar o sticker")
            }
        }
    }
}

/** "01-boa-noite.webp" vira "Sticker boa noite". */
private fun stickerName(source: String) = "Sticker " + source.substringAfterLast('/').substringBeforeLast('.').substringAfter('-').replace('-', ' ')

private enum class Cut(val label: String) { Circle("Círculo"), Square("Quadrado"), Whole("Inteira") }

/** O recorte escolhido, em 512 por 512, com a borda branca de adesivo. */
private fun ImageBitmap.cut(cut: Cut): ImageBitmap {
    val out = ImageBitmap(STICKER_SIDE, STICKER_SIDE)
    val canvas = Canvas(out)
    val side = STICKER_SIDE.toFloat()
    val scale = side / if (cut == Cut.Whole) max(width, height) else min(width, height)
    val picture = Paint().apply { filterQuality = FilterQuality.High }
    val draw = {
        val size = IntSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
        val corner = IntOffset((STICKER_SIDE - size.width) / 2, (STICKER_SIDE - size.height) / 2)
        canvas.drawImageRect(this, dstOffset = corner, dstSize = size, paint = picture)
    }
    if (cut == Cut.Whole) {
        draw()
        return out
    }
    val white = Paint().apply {
        color = Color.White
        isAntiAlias = true
    }
    fun shape(border: Float) {
        if (cut == Cut.Circle) {
            canvas.drawCircle(Offset(side / 2, side / 2), side / 2 - border, white)
        } else {
            val corner = 94 - border
            canvas.drawRoundRect(border, border, side - border, side - border, corner, corner, white)
        }
    }
    shape(2f)
    // A foto só aparece onde a forma de dentro foi desenhada.
    canvas.saveLayer(Rect(0f, 0f, side, side), Paint())
    shape(16f)
    picture.blendMode = BlendMode.SrcIn
    draw()
    canvas.restore()
    return out
}

@Composable
private fun StickerMaker(picture: ImageBitmap, onDismiss: () -> Unit, onDone: (ImageBitmap) -> Unit) {
    var cut by remember { mutableStateOf(if (picture.hasAlpha) Cut.Whole else Cut.Circle) }
    val result = remember(picture, cut) { picture.cut(cut) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Novo sticker", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.clip(RoundedCornerShape(20.dp)).background(PhupColors.ChatBackground).padding(16.dp)) {
                    Image(result.asImageImageBitmap(), "Como o sticker fica", Modifier.size(190.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Cut.entries.forEach {
                        Text(
                            it.label,
                            Modifier
                                .clip(CircleShape)
                                .background(if (cut == it) PhupColors.Action else PhupColors.Soft)
                                .clickable(role = Role.RadioButton) { cut = it }
                                .semantics { selected = cut == it }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            style = MaterialTheme.typography.labelLarge,
                            color = if (cut == it) PhupColors.OnAction else PhupColors.Accent,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton({ onDone(result) }) { Text("Guardar") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancelar") } },
    )
}
