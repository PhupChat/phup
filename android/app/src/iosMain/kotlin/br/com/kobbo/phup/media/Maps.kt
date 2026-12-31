@file:OptIn(ExperimentalForeignApi::class)

package br.com.kobbo.phup.media

import br.com.kobbo.phup.data.Place
import br.com.kobbo.phup.data.toByteArray
import kotlin.coroutines.resume
import kotlin.math.log2
import kotlin.math.pow
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.CoreLocation.CLLocationCoordinate2DMake
import platform.MapKit.MKCoordinateRegionMake
import platform.MapKit.MKCoordinateSpanMake
import platform.MapKit.MKMapSnapshotOptions
import platform.MapKit.MKMapSnapshotter
import platform.MapKit.MKMapView
import platform.MapKit.MKMapViewDelegateProtocol
import platform.UIKit.UIEdgeInsetsMake
import platform.UIKit.UIGestureRecognizer
import platform.UIKit.UIGestureRecognizerStateBegan
import platform.UIKit.UIGestureRecognizerStateChanged
import platform.UIKit.UIGestureRecognizerStateEnded
import platform.UIKit.UIImagePNGRepresentation
import platform.UIKit.UIScreen
import platform.UIKit.UIView
import platform.darwin.NSObject

/** O mapa mundi inteiro cabe em um quadrado deste lado no zoom zero, como nos mapas do Android. */
private const val WORLD = 512.0

private fun region(place: Place, zoom: Double, width: Double) = MKCoordinateRegionMake(
    CLLocationCoordinate2DMake(place.latitude, place.longitude),
    // A largura decide o zoom, e a altura se ajusta a ela.
    MKCoordinateSpanMake(0.0, 360 * width / WORLD / 2.0.pow(zoom)),
)

/** O mapa da Apple, para arrastar e aproximar. */
internal class AppleMap(start: Place, private val onMove: () -> Unit, private val onDrag: () -> Unit) {
    private val answers = object : NSObject(), MKMapViewDelegateProtocol {
        override fun mapViewDidChangeVisibleRegion(mapView: MKMapView) = onMove()

        override fun mapView(mapView: MKMapView, regionWillChangeAnimated: Boolean) {
            if (touched()) onDrag()
        }
    }

    private val map = MKMapView(CGRectMake(0.0, 0.0, 0.0, 0.0)).apply {
        pitchEnabled = false
        rotateEnabled = false
        showsCompass = false
        // O crédito da Apple fica acima do cartão com o nome da pessoa.
        layoutMargins = UIEdgeInsetsMake(0.0, 12.0, 110.0, 12.0)
    }
    val view: UIView get() = map

    init {
        map.delegate = answers
        show(start, 14.0, animated = false)
    }

    private val width get() = map.bounds.useContents { size.width }.takeIf { it > 0 } ?: UIScreen.mainScreen.bounds.useContents { size.width }

    val zoom get() = log2(360 * width / WORLD / map.region.useContents { span.longitudeDelta })

    /** O mesmo ponto que [show] põe no meio, e que as margens do crédito não deslocam. */
    val center get() = map.region.useContents { Place(center.latitude, center.longitude) }

    fun show(place: Place, zoom: Double, animated: Boolean) = map.setRegion(region(place, zoom, width), animated)

    fun point(place: Place): Pair<Float, Float> =
        map.convertCoordinate(CLLocationCoordinate2DMake(place.latitude, place.longitude), toPointToView = map).useContents { x.toFloat() to y.toFloat() }

    /** Os gestos ficam em uma parte de dentro do mapa. */
    private fun touched() = (map.subviews.firstOrNull() as? UIView)?.gestureRecognizers.orEmpty().any {
        (it as UIGestureRecognizer).state in setOf(UIGestureRecognizerStateBegan, UIGestureRecognizerStateChanged, UIGestureRecognizerStateEnded)
    }

    fun close() {
        map.delegate = null
    }
}

/** Uma imagem parada do mapa, em PNG, ou `null` sem rede. */
internal suspend fun mapImage(place: Place, width: Int, height: Int): ByteArray? = suspendCancellableCoroutine { result ->
    val options = MKMapSnapshotOptions()
    options.size = CGSizeMake(width.toDouble(), height.toDouble())
    options.region = region(place, 15.0, width.toDouble())
    val shotter = MKMapSnapshotter(options)
    shotter.startWithCompletionHandler { snapshot, _ ->
        if (result.isActive) result.resume(snapshot?.image?.let(::UIImagePNGRepresentation)?.toByteArray())
    }
    result.invokeOnCancellation { shotter.cancel() }
}
