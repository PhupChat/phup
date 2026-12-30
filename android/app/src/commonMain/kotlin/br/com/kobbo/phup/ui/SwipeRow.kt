package br.com.kobbo.phup.ui

import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class SwipeAction(val icon: ImageVector, val label: String, val background: Color, val color: Color, val onClick: () -> Unit)

/** O que acontece ao soltar a linha puxada para a direita. */
class SwipeRelease(val icon: ImageVector, val label: String, val onRelease: () -> Unit)

private val ACTION_WIDTH = 76.dp
private val RELEASE_REACH = 92.dp

/** Onde a linha está: à esquerda de zero aparecem os botões, à direita o que acontece ao soltar. */
private class SwipePosition(private val scope: CoroutineScope) {
    var offset by mutableFloatStateOf(0f)
    private var goal = 0f
    private var moving: Job? = null

    fun hold() {
        moving?.cancel()
        goal = Float.NaN
    }

    fun settle(target: Float, velocity: Float = 0f) {
        if (goal == target) return
        moving?.cancel()
        goal = target
        val from = offset
        // Um gesto rápido não passa do ponto e mostra o outro lado.
        moving = scope.launch { animate(from, target, velocity) { value, _ -> offset = value.coerceIn(minOf(from, target), maxOf(from, target)) } }
    }
}

/**
 * Uma linha que desliza. Para a direita, [release] acontece ao soltar, e a linha volta sozinha.
 * Para a esquerda, a linha para aberta e mostra [actions], que esperam um toque.
 */
@Composable
fun SwipeRow(
    open: Boolean,
    onOpen: (Boolean) -> Unit,
    release: SwipeRelease,
    actions: List<SwipeAction>,
    shape: Shape,
    background: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val position = remember { SwipePosition(scope) }
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val width = with(density) { ACTION_WIDTH.toPx() } * actions.size
    val reach = with(density) { RELEASE_REACH.toPx() }
    val fling = with(density) { 400.dp.toPx() }
    val side by remember { derivedStateOf { position.offset.compareTo(0f) } }
    val ready by remember(reach) { derivedStateOf { position.offset >= reach } }

    LaunchedEffect(open, width) { position.settle(if (open) -width else 0f) }

    // Ao soltar, a conversa já muda de estado, mas o aviso embaixo dela continua o mesmo até a linha voltar.
    var shown by remember { mutableStateOf(release) }

    // Fechar uma linha aberta com um gesto longo não pode mudar a conversa.
    var furthest by remember { mutableFloatStateOf(0f) }
    val dragging = rememberDraggableState { delta ->
        val before = position.offset
        position.offset = (before + delta).coerceIn(-width, furthest)
        if (before < reach && position.offset >= reach) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }
    Box(
        modifier
            .clip(shape)
            .draggable(
                dragging, Orientation.Horizontal,
                onDragStarted = {
                    furthest = if (!open) reach * 1.3f else 0f
                    shown = release
                    position.hold()
                    if (!open) onOpen(false) // fecha a outra que estiver aberta
                },
                onDragStopped = { velocity ->
                    val opens = position.offset < 0 && when {
                        velocity < -fling -> true
                        velocity > fling -> false
                        else -> position.offset < -width / 2
                    }
                    if (position.offset >= reach) shown.onRelease()
                    position.settle(if (opens) -width else 0f, velocity)
                    onOpen(opens)
                },
            ),
    ) {
        // Escondidos, os botões seriam lidos por quem usa o leitor de tela.
        if (side < 0) {
            Row(Modifier.matchParentSize(), horizontalArrangement = Arrangement.End) {
                actions.forEach { action ->
                    Column(
                        Modifier
                            .width(ACTION_WIDTH)
                            .fillMaxHeight()
                            .background(action.background)
                            .clickable(role = Role.Button, onClick = action.onClick),
                        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(action.icon, contentDescription = null, tint = action.color, modifier = Modifier.size(21.dp))
                        Text(action.label, style = MaterialTheme.typography.labelMedium, color = action.color, maxLines = 1)
                    }
                }
            }
        } else if (side > 0) {
            val color = if (ready) Color.White else PhupColors.OnNote
            Row(
                Modifier.matchParentSize().background(if (ready) PhupColors.Accent else PhupColors.Note).padding(start = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(shown.icon, contentDescription = null, tint = color, modifier = Modifier.size(21.dp))
                Text(shown.label, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1)
            }
        }
        Box(
            Modifier
                .offset { IntOffset(position.offset.roundToInt(), 0) }
                .clip(shape)
                .background(background),
        ) { content() }
    }
}
