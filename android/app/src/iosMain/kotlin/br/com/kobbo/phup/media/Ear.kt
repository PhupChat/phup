package br.com.kobbo.phup.media

import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIDevice
import platform.UIKit.UIDeviceProximityStateDidChangeNotification

/**
 * Percebe o celular na orelha. Enquanto percebe, o iPhone apaga a tela sozinho, para o rosto não tocar em nada.
 * O sensor é um só, dividido entre a chamada e o áudio de uma conversa. Usado na thread principal.
 */
internal object Ear {
    private val device get() = UIDevice.currentDevice

    var call = false
        set(value) {
            field = value
            update()
        }
    var audio = false
        set(value) {
            field = value
            update()
        }

    val near get() = device.proximityState

    init {
        NSNotificationCenter.defaultCenter.addObserverForName(UIDeviceProximityStateDidChangeNotification, null, NSOperationQueue.mainQueue) { update() }
    }

    private fun update() {
        val wanted = call || audio
        // Desligar com o celular ainda na orelha acenderia a tela contra o rosto: espera ele sair.
        if (wanted || !near) device.proximityMonitoringEnabled = wanted
    }
}
