package br.com.kobbo.phup.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import br.com.kobbo.phup.data.Contact
import br.com.kobbo.phup.data.Place
import br.com.kobbo.phup.location.IosLocator
import br.com.kobbo.phup.location.PlaceReader
import br.com.kobbo.phup.location.distanceTo
import br.com.kobbo.phup.media.AppleMap
import br.com.kobbo.phup.media.mapImage
import org.jetbrains.skia.Image as SkiaImage
import platform.UIKit.UIApplicationOpenSettingsURLString

private class IosLocationAccess(private val locator: IosLocator) : LocationAccess, PlaceReader by locator {
    override val reach = "mesmo com outro app aberto"

    override fun ask() {
        if (!locator.ask()) openAppSettings()
    }

    override fun openAppSettings() = IosPlatform.open(UIApplicationOpenSettingsURLString)
    override fun turnOn() = openAppSettings()
}

@Composable
actual fun rememberLocationAccess(onAnswer: () -> Unit): LocationAccess {
    val answered by rememberUpdatedState(onAnswer)
    return remember { IosLocationAccess(IosLocator { answered() }) }
}

/** O mapa da Apple já traz o crédito escrito nele. */
actual val MAP_CREDIT: String? = null

private class ShownMap(private val map: AppleMap, private val density: Float) : MapControl {
    override val zoom get() = map.zoom
    override val center get() = map.center
    override fun show(place: Place, zoom: Double) = map.show(place, zoom, animated = true)
    override fun point(place: Place) = map.point(place).let { (x, y) -> Offset(x * density, y * density) }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
actual fun MapCanvas(start: Place, onMove: () -> Unit, onDrag: () -> Unit, onReady: (MapControl) -> Unit) {
    val density = LocalDensity.current.density
    val moved by rememberUpdatedState(onMove)
    val dragged by rememberUpdatedState(onDrag)
    val map = remember { AppleMap(start, onMove = { moved() }, onDrag = { dragged() }) }
    UIKitView(
        factory = {
            onReady(ShownMap(map, density))
            map.view
        },
        modifier = Modifier.fillMaxSize(),
        onRelease = { map.close() },
        // O mapa recebe os toques na hora, para arrastar e aproximar com dois dedos.
        properties = UIKitInteropProperties(interactionMode = UIKitInteropInteractionMode.NonCooperative),
    )
}

/** Distância que o ponto pode andar antes de valer a pena desenhar outro mapa. */
private const val STALE = 25f
private const val KEPT = 16

private object MapPictures {
    private val cache = LinkedHashMap<String, ImageBitmap>()

    private fun key(place: Place, width: Int, height: Int) = "${(place.latitude * 10_000).toInt()}/${(place.longitude * 10_000).toInt()}/$width/$height"

    fun ready(place: Place, width: Int, height: Int): ImageBitmap? = cache[key(place, width, height)]

    /** As medidas são em dp. Só pela thread principal. */
    suspend fun draw(place: Place, width: Int, height: Int): ImageBitmap? {
        ready(place, width, height)?.let { return it }
        if (width <= 0 || height <= 0) return null
        val image = mapImage(place, width, height)?.let { SkiaImage.makeFromEncoded(it).toComposeImageBitmap() } ?: return null
        cache[key(place, width, height)] = image
        if (cache.size > KEPT) cache.remove(cache.keys.first())
        return image
    }
}

@Composable
actual fun MapPicture(place: Place, person: Contact?, modifier: Modifier) {
    var drawn by remember { mutableStateOf(place) }
    if (drawn.distanceTo(place) > STALE) drawn = place
    BoxWithConstraints(modifier.background(PhupColors.Note), contentAlignment = Alignment.Center) {
        val width = maxWidth.value.toInt()
        val height = maxHeight.value.toInt()
        val picture by produceState(MapPictures.ready(drawn, width, height), drawn, width, height) {
            MapPictures.draw(drawn, width, height)?.let { value = it }
        }
        picture?.let { Image(it, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        MapMarker(person)
    }
}
