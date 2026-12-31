package br.com.kobbo.phup.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import platform.CoreLocation.CLAccuracyAuthorization
import platform.CoreLocation.CLLocationManager
import platform.CoreLocation.CLLocationManagerDelegateProtocol
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedAlways
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedWhenInUse
import platform.CoreLocation.kCLAuthorizationStatusNotDetermined
import platform.UIKit.UIApplicationOpenSettingsURLString
import platform.darwin.NSObject

private const val ALWAYS = "sempre"

/** O iPhone pergunta primeiro sobre o app aberto e só depois, uma única vez, sobre o tempo todo. */
private class PassManager(private val onAnswer: () -> Unit) : NSObject(), CLLocationManagerDelegateProtocol {
    private val manager = CLLocationManager()
    private val asked = Preferences("lugares")
    private var asking = false

    init {
        manager.delegate = this
    }

    private val precise get() = manager.accuracyAuthorization == CLAccuracyAuthorization.CLAccuracyAuthorizationFullAccuracy
    val ready get() = manager.authorizationStatus == kCLAuthorizationStatusAuthorizedAlways && precise

    fun ask() {
        when {
            manager.authorizationStatus == kCLAuthorizationStatusNotDetermined -> {
                asking = true
                manager.requestWhenInUseAuthorization()
            }
            manager.authorizationStatus == kCLAuthorizationStatusAuthorizedWhenInUse && precise && asked.get(ALWAYS) == null -> askAlways()
            else -> IosPlatform.open(UIApplicationOpenSettingsURLString)
        }
    }

    private fun askAlways() {
        asked.put(ALWAYS, "sim")
        manager.requestAlwaysAuthorization()
    }

    override fun locationManagerDidChangeAuthorization(manager: CLLocationManager) {
        if (asking && manager.authorizationStatus != kCLAuthorizationStatusNotDetermined) {
            asking = false
            if (manager.authorizationStatus == kCLAuthorizationStatusAuthorizedWhenInUse && asked.get(ALWAYS) == null) askAlways()
        }
        onAnswer()
    }
}

private class IosPassAccess(onAnswer: () -> Unit) : PassAccess {
    private val manager = PassManager(onAnswer)
    override val ready get() = manager.ready
    override val choice = "Sempre"
    override fun ask() = manager.ask()
}

@Composable
actual fun rememberPassAccess(onAnswer: () -> Unit): PassAccess {
    val answered by rememberUpdatedState(onAnswer)
    return remember { IosPassAccess { answered() } }
}
