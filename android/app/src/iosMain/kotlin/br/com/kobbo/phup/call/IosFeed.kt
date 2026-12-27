package br.com.kobbo.phup.call

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView

/** As imagens de uma câmera, desenhadas pelo WebRTC. A parte em Swift só nasce quando é preciso. */
class IosFeed : PictureFeed {
    internal val native by lazy { callMotor().feed() }

    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    override fun Show(mirror: Boolean, corner: Dp, modifier: Modifier) {
        UIKitView(
            factory = {
                native.view().apply {
                    // O recorte das telas não alcança o que o sistema desenha por baixo delas.
                    layer.cornerRadius = corner.value.toDouble()
                    clipsToBounds = true
                }
            },
            modifier = modifier,
            update = { native.mirror(it, mirror) },
            onRelease = native::drop,
            // Os toques são dos botões e da tela, nunca do vídeo.
            properties = UIKitInteropProperties(interactionMode = null, isNativeAccessibilityEnabled = false),
        )
    }
}
