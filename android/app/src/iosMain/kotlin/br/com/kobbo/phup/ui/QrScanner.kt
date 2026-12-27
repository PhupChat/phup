package br.com.kobbo.phup.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitView
import br.com.kobbo.phup.media.Scanner
import kotlinx.coroutines.launch
import platform.AVFoundation.AVAuthorizationStatusAuthorized
import platform.AVFoundation.AVAuthorizationStatusNotDetermined
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.authorizationStatusForMediaType
import platform.AVFoundation.requestAccessForMediaType
import platform.UIKit.UIApplicationOpenSettingsURLString

/** Mudar a permissão nos Ajustes fecha o app, então basta conferir ao abrir. */
@Composable
actual fun QrCamera(modifier: Modifier, onRead: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val permission = remember { AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo) }
    // `null` enquanto a pessoa não responde.
    var granted by remember {
        mutableStateOf(if (permission == AVAuthorizationStatusNotDetermined) null else permission == AVAuthorizationStatusAuthorized)
    }
    LaunchedEffect(Unit) {
        // A resposta pode vir fora da linha das telas.
        if (granted == null) AVCaptureDevice.requestAccessForMediaType(AVMediaTypeVideo) { answer -> scope.launch { granted = answer } }
    }
    when (granted) {
        true -> CameraPicture(modifier, onRead)
        false -> CameraNotice("Para ler um QR code, libere a câmera nos Ajustes do iPhone.", modifier) {
            IosPlatform.open(UIApplicationOpenSettingsURLString)
        }
        null -> CameraNotice("", modifier)
    }
}

@Composable
private fun CameraNotice(text: String, modifier: Modifier, onSettings: (() -> Unit)? = null) {
    Column(
        modifier.background(PhupColors.Card).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = PhupColors.Ink, textAlign = TextAlign.Center)
        if (onSettings != null) TextButton(onSettings) { Text("Abrir Ajustes", color = PhupColors.Accent) }
    }
}

@Composable
private fun CameraPicture(modifier: Modifier, onRead: (String) -> Unit) {
    val read by rememberUpdatedState(onRead)
    val scanner = remember { Scanner { read(it) } }
    var working by remember { mutableStateOf(true) }
    DisposableEffect(scanner) {
        working = scanner.start()
        onDispose { scanner.stop() }
    }
    if (working) UIKitView({ scanner.view }, modifier) else CameraNotice("Não foi possível abrir a câmera deste aparelho.", modifier)
}
