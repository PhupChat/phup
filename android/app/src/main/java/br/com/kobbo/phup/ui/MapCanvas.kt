package br.com.kobbo.phup.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import br.com.kobbo.phup.data.Place
import br.com.kobbo.phup.location.Locator
import br.com.kobbo.phup.location.PlaceReader
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

private class AndroidLocationAccess(private val context: Context, private val request: () -> Unit) :
    LocationAccess, PlaceReader by Locator(context) {
    override val reach = "mesmo com o app fechado"

    override fun ask() = request()

    override fun openAppSettings() =
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))

    override fun turnOn() = context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
}

@Composable
actual fun rememberLocationAccess(onAnswer: () -> Unit): LocationAccess {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(RequestMultiplePermissions()) { onAnswer() }
    return remember(context) {
        AndroidLocationAccess(context) {
            permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }
}

actual val MAP_CREDIT: String? = "© OpenStreetMap · OpenMapTiles · OpenFreeMap"

private class ShownMap(private val map: MapLibreMap) : MapControl {
    override val zoom get() = map.cameraPosition.zoom
    override val center get() = map.cameraPosition.target.let { Place(it?.latitude ?: 0.0, it?.longitude ?: 0.0) }

    override fun show(place: Place, zoom: Double) = map.animateCamera(CameraUpdateFactory.newLatLngZoom(place.toLatLng(), zoom))

    override fun point(place: Place) = map.projection.toScreenLocation(place.toLatLng()).let { Offset(it.x, it.y) }
}

@Composable
actual fun MapCanvas(start: Place, onMove: () -> Unit, onDrag: () -> Unit, onReady: (MapControl) -> Unit) {
    val context = LocalContext.current
    val view = remember {
        MapLibre.getInstance(context.applicationContext)
        // Com uma textura, o mapa respeita o que o Compose desenha por cima.
        MapView(context, MapLibreMapOptions.createFromAttributes(context).textureMode(true)).apply {
            onCreate(null)
            getMapAsync { map ->
                map.uiSettings.isLogoEnabled = false
                map.uiSettings.isCompassEnabled = false
                map.uiSettings.isAttributionEnabled = false // está escrita acima do cartão
                map.uiSettings.isTiltGesturesEnabled = false
                map.moveCamera(CameraUpdateFactory.newLatLngZoom(start.toLatLng(), 14.0))
                map.setStyle(Style.Builder().fromUri(MAP_STYLE))
                map.addOnCameraMoveListener { onMove() }
                map.addOnCameraIdleListener { onMove() }
                map.addOnCameraMoveStartedListener { if (it == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) onDrag() }
                onReady(ShownMap(map))
            }
        }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> view.onStart()
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> view.onPause()
                Lifecycle.Event.ON_STOP -> view.onStop()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            // Sair da tela não passa pelos eventos acima.
            if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) view.onPause()
            if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) view.onStop()
            view.onDestroy()
        }
    }
    AndroidView({ view }, Modifier.fillMaxSize()) { it.post(onMove) }
}
