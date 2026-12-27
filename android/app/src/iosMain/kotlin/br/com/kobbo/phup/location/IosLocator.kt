@file:OptIn(ExperimentalForeignApi::class)

package br.com.kobbo.phup.location

import br.com.kobbo.phup.data.ChatRepository
import br.com.kobbo.phup.data.LiveShare
import br.com.kobbo.phup.data.Place
import br.com.kobbo.phup.data.nowMillis
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreLocation.CLAuthorizationStatus
import platform.CoreLocation.CLLocation
import platform.CoreLocation.CLLocationManager
import platform.CoreLocation.CLLocationManagerDelegateProtocol
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedAlways
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedWhenInUse
import platform.CoreLocation.kCLAuthorizationStatusNotDetermined
import platform.CoreLocation.kCLLocationAccuracyBest
import platform.Foundation.NSError
import platform.Foundation.timeIntervalSinceNow
import platform.darwin.NSObject

/** Onde este aparelho está, pelo próprio iPhone. Nasce na thread principal, que é onde as respostas chegam. */
internal class IosLocator(private val onAnswer: () -> Unit = {}) : PlaceReader {
    private val manager = CLLocationManager()
    private val permission = object : NSObject(), CLLocationManagerDelegateProtocol {
        override fun locationManagerDidChangeAuthorization(manager: CLLocationManager) = onAnswer()
    }

    init {
        manager.delegate = permission
    }

    private val status: CLAuthorizationStatus get() = manager.authorizationStatus
    override val allowed get() = status == kCLAuthorizationStatusAuthorizedWhenInUse || status == kCLAuthorizationStatusAuthorizedAlways

    // Com ela desligada, o iPhone nega a permissão e conta isso por [allowed].
    override val enabled = true

    /** Falso se a pessoa já recusou: aí o iPhone não pergunta de novo. */
    fun ask(): Boolean {
        if (status != kCLAuthorizationStatusNotDetermined) return false
        manager.requestWhenInUseAuthorization()
        return true
    }

    override fun updates(interval: Long): Flow<Place> = read(background = false)

    /** Com [background], segue lendo fora da tela, com o aviso azul do iPhone. Precisa começar com o app aberto. */
    fun read(background: Boolean): Flow<Place> = callbackFlow {
        val reading = Reading(background) { trySend(it) }
        reading.start()
        awaitClose { reading.stop() }
    }.conflate().flowOn(Dispatchers.Main)
}

/** O iPhone guarda só uma referência fraca a quem escuta, então os dois vivem juntos. */
private class Reading(private val background: Boolean, private val onPlace: (Place) -> Unit) : NSObject(), CLLocationManagerDelegateProtocol {
    private val manager = CLLocationManager()

    fun start() {
        manager.delegate = this
        manager.desiredAccuracy = kCLLocationAccuracyBest
        if (background) {
            manager.allowsBackgroundLocationUpdates = true
            manager.showsBackgroundLocationIndicator = true
            manager.pausesLocationUpdatesAutomatically = false
        }
        manager.startUpdatingLocation()
    }

    fun stop() {
        manager.stopUpdatingLocation()
        manager.delegate = null
    }

    override fun locationManager(manager: CLLocationManager, didUpdateLocations: List<*>) {
        (didUpdateLocations.lastOrNull() as? CLLocation)?.toPlace()?.takeIf { it.isValid }?.let(onPlace)
    }

    // Sem sinal, ele continua tentando sozinho.
    override fun locationManager(manager: CLLocationManager, didFailWithError: NSError) = Unit
}

private fun CLLocation.toPlace(): Place = coordinate.useContents {
    // Uma margem negativa quer dizer que a posição não vale.
    val margin = horizontalAccuracy
    Place(if (margin < 0) Double.NaN else latitude, longitude, margin.toFloat(), nowMillis() + (timestamp.timeIntervalSinceNow * 1_000).toLong().coerceAtMost(0))
}

/** Mantém em dia a localização em tempo real, também com o app fora da tela. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class LocationHost(private val repository: Flow<ChatRepository?>) {
    private val teller = PlaceTeller()

    /** Até quando a pessoa aparece em alguma conversa. */
    val until: Flow<Long> = repository.flatMapLatest { it?.sharing ?: flowOf(emptyList()) }
        .map { shares -> shares.maxOfOrNull(LiveShare::until) ?: 0 }.distinctUntilChanged()

    fun start(scope: CoroutineScope) {
        scope.launch(Dispatchers.Main) {
            val locator = IosLocator()
            combine(repository, until) { account, end -> account to end }.collectLatest { (account, end) ->
                val left = end - nowMillis()
                if (account == null || left <= 0) return@collectLatest
                if (!locator.allowed) {
                    account.stopSharing()
                    return@collectLatest
                }
                withTimeoutOrNull(left) { locator.read(background = true).collect { teller.tell(account, it) } }
            }
        }
    }
}
