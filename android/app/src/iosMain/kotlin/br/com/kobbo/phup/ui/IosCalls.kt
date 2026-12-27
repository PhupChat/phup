package br.com.kobbo.phup.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.kobbo.phup.call.CallCenter
import br.com.kobbo.phup.call.CallHost
import br.com.kobbo.phup.call.CallPictures
import br.com.kobbo.phup.call.MAX_WITH_VIDEO
import br.com.kobbo.phup.call.Phase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import platform.AVFoundation.AVAuthorizationStatusAuthorized
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.authorizationStatusForMediaType
import platform.AVFoundation.requestAccessForMediaType
import platform.Foundation.NSOperationQueue

private const val NO_CAMERA = "Ninguém vai ver você. Para mudar isso, libere a câmera nos Ajustes do iPhone."
private const val NO_ROOM = "Com mais de $MAX_WITH_VIDEO pessoas, a chamada segue só com voz."

/** A tela da chamada e o que ela pede ao iPhone. Fica por cima das conversas. */
internal class CallStage(
    private val center: CallCenter,
    private val pictures: CallPictures,
    private val host: CallHost,
    private val visible: StateFlow<Boolean>,
) {
    /** A pessoa voltou às conversas sem desligar. */
    private val small = MutableStateFlow(false)

    init {
        host.onAnswer = { done -> answer(center.state.value?.video == true, done) }
    }

    fun call(chatId: String, video: Boolean) = talk(video) { camera ->
        if (camera != null) {
            small.value = false
            center.call(chatId, video, camera)
        }
    }

    private fun answer(camera: Boolean, done: (Boolean) -> Unit = {}) = talk(camera) { filming ->
        if (filming != null) {
            small.value = false
            center.answer(filming)
        }
        done(filming != null)
    }

    private fun camera(on: Boolean) {
        val call = center.state.value ?: return
        when {
            !on -> center.camera(false)
            call.group && !call.fitsVideo -> warn(NO_ROOM)
            call.phase == Phase.Active && !call.canVideo -> warn("${call.contact.name} precisa atualizar o Phup para usar vídeo.")
            else -> ask(AVMediaTypeVideo) { allowed -> if (allowed) center.camera(true) else warn(NO_CAMERA) }
        }
    }

    /** Entrega se a câmera pode aparecer, ou `null` sem o microfone. Sem a câmera a chamada segue, só com a voz deste lado. */
    private fun talk(camera: Boolean, action: (camera: Boolean?) -> Unit) = ask(AVMediaTypeAudio) { heard ->
        when {
            !heard -> {
                warn("Sem o microfone não dá para fazer chamadas. Libere nos Ajustes do iPhone.")
                action(null)
            }
            !camera -> action(false)
            else -> ask(AVMediaTypeVideo) { seen ->
                if (!seen) warn(NO_CAMERA)
                action(seen)
            }
        }
    }

    /** O sistema só pergunta na primeira vez. A resposta pode vir fora da linha das telas. */
    private fun ask(media: String?, answer: (Boolean) -> Unit) {
        if (AVCaptureDevice.authorizationStatusForMediaType(media) == AVAuthorizationStatusAuthorized) return answer(true)
        AVCaptureDevice.requestAccessForMediaType(media) { allowed -> NSOperationQueue.mainQueue.addOperationWithBlock { answer(allowed) } }
    }

    private fun warn(text: String) = IosPlatform.toast(text, long = true)

    /** As conversas, com uma faixa de volta quando a chamada está em andamento por trás. */
    @Composable
    fun Over(content: @Composable () -> Unit) {
        val state by center.state.collectAsStateWithLifecycle()
        val quiet by host.quiet.collectAsStateWithLifecycle()
        val hidden by small.collectAsStateWithLifecycle()
        val seen by visible.collectAsStateWithLifecycle()
        val call = state
        // Enquanto o iPhone toca, é ele quem mostra quem está ligando.
        val open = call != null && !hidden && (call.phase != Phase.Incoming || quiet)
        LaunchedEffect(call == null) { if (call == null) small.value = false }
        LaunchedEffect(call?.cameraFailed == true) {
            if (call?.cameraFailed == true) warn("Não foi possível usar a câmera. Veja se outro app está com ela.")
        }
        LaunchedEffect(call?.crowded == true) { if (call?.crowded == true) warn(NO_ROOM) }
        // A câmera nunca fica ligada sem que a pessoa veja a chamada.
        DisposableEffect(open && seen) {
            center.onScreen(this@CallStage, open && seen)
            onDispose { center.onScreen(this@CallStage, false) }
        }
        Box(Modifier.fillMaxSize()) {
            WithCallBar(center, onOpen = { small.value = false }, incoming = quiet, content)
            if (open) {
                CallScreen(
                    center, pictures, floating = false, onAnswer = ::answer, onCamera = ::camera,
                    onShrink = { small.value = true },
                )
            }
        }
    }
}
