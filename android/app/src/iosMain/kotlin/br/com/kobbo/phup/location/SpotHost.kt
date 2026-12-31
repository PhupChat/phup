@file:OptIn(ExperimentalForeignApi::class)

package br.com.kobbo.phup.location

import br.com.kobbo.phup.data.ChatRepository
import br.com.kobbo.phup.data.WatchedSpot
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException
import platform.CoreLocation.CLCircularRegion
import platform.CoreLocation.CLLocationCoordinate2DMake
import platform.CoreLocation.CLLocationManager
import platform.CoreLocation.CLLocationManagerDelegateProtocol
import platform.CoreLocation.CLRegion
import platform.CoreLocation.CLRegionState
import platform.UIKit.UIApplication
import platform.UIKit.UIBackgroundTaskInvalid
import platform.darwin.NSObject

/** Pede ao iPhone que vigie os lugares em que a pessoa avisa. Ele abre o app em cada chegada ou saída. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class SpotHost(private val repository: Flow<ChatRepository?>) {
    private lateinit var scope: CoroutineScope
    private var fences: Fences? = null

    fun start(scope: CoroutineScope) {
        this.scope = scope
        // O iPhone entrega a chegada que abriu o app só a quem já a espera.
        scope.launch(Dispatchers.Main) {
            val fences = Fences(::pass).also { fences = it }
            repository.flatMapLatest { it?.watchedSpots ?: flowOf(emptyList()) }.collect(fences::watch)
        }
    }

    private fun pass(id: String, inside: Boolean) {
        val app = UIApplication.sharedApplication
        var task = UIBackgroundTaskInvalid
        fun finish() {
            if (task == UIBackgroundTaskInvalid) return
            app.endBackgroundTask(task)
            task = UIBackgroundTaskInvalid
        }
        task = app.beginBackgroundTaskWithExpirationHandler(::finish)
        scope.launch {
            try {
                val account = repository.first()
                if (account?.passSpot(id, inside) == true) withTimeoutOrNull(25_000) { while (!deliver(account)) delay(3_000) }
            } finally {
                // Sem rede nesse tempo, o aviso sai quando o app voltar a se conectar.
                withContext(Dispatchers.Main) { finish() }
            }
        }
    }

    private suspend fun deliver(account: ChatRepository) = try {
        account.deliverScheduled()
    } catch (_: IOException) {
        false
    }
}

/** O iPhone guarda os lugares mesmo com o app fechado, e a cada abertura conta de novo onde o aparelho está. */
private class Fences(private val onPass: (id: String, inside: Boolean) -> Unit) : NSObject(), CLLocationManagerDelegateProtocol {
    private val manager = CLLocationManager()

    init {
        manager.delegate = this
    }

    private val watched get() = manager.monitoredRegions.filterIsInstance<CLCircularRegion>()

    fun watch(spots: List<WatchedSpot>) {
        val kept = watched.filter { region -> spots.any { region.matches(it) } }
        (watched - kept.toSet()).forEach { manager.stopMonitoringForRegion(it) }
        kept.forEach { manager.requestStateForRegion(it) }
        for (spot in spots.filter { spot -> kept.none { it.matches(spot) } }) {
            val center = CLLocationCoordinate2DMake(spot.place.latitude, spot.place.longitude)
            manager.startMonitoringForRegion(CLCircularRegion(center = center, radius = spot.radius.toDouble(), identifier = spot.id))
        }
    }

    private fun CLCircularRegion.matches(spot: WatchedSpot) = identifier == spot.id && radius == spot.radius.toDouble() &&
        center.useContents { latitude == spot.place.latitude && longitude == spot.place.longitude }

    @ObjCSignatureOverride
    override fun locationManager(manager: CLLocationManager, didStartMonitoringForRegion: CLRegion) =
        manager.requestStateForRegion(didStartMonitoringForRegion)

    @ObjCSignatureOverride
    override fun locationManager(manager: CLLocationManager, didEnterRegion: CLRegion) = onPass(didEnterRegion.identifier, true)

    @ObjCSignatureOverride
    override fun locationManager(manager: CLLocationManager, didExitRegion: CLRegion) = onPass(didExitRegion.identifier, false)

    override fun locationManager(manager: CLLocationManager, didDetermineState: CLRegionState, forRegion: CLRegion) {
        when (didDetermineState) {
            CLRegionState.CLRegionStateInside -> onPass(forRegion.identifier, true)
            CLRegionState.CLRegionStateOutside -> onPass(forRegion.identifier, false)
            else -> Unit // ainda não sabe
        }
    }
}
