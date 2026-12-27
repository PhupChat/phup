package br.com.kobbo.phup.location

import br.com.kobbo.phup.data.ChatRepository
import br.com.kobbo.phup.data.Place
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.flow.Flow
import kotlinx.io.IOException

/** Onde este aparelho está, pelo próprio sistema. */
interface PlaceReader {
    val allowed: Boolean

    /** Falso se a pessoa desligou a localização do celular inteiro. */
    val enabled: Boolean

    /** Só com [allowed]. */
    fun updates(interval: Long): Flow<Place>
}

/** De quanto em quanto tempo ler a posição durante o tempo real. */
const val LIVE_INTERVAL = 10_000L

/** Parado, basta confirmar de vez em quando que a posição ainda vale. */
private const val STILL_INTERVAL = 60_000L
private const val MOVED = 8f

/** Conta a posição às conversas em que a pessoa aparece em tempo real, sem repetir a mesma à toa. */
class PlaceTeller {
    private var sent: Place? = null

    suspend fun tell(repository: ChatRepository, place: Place) {
        val last = sent
        if (last != null && place.distanceTo(last) < MOVED && place.at - last.at < STILL_INTERVAL) return
        try {
            repository.updateLocation(place)
            sent = place
        } catch (_: IOException) {
            // sem rede: a próxima leitura leva a posição mais nova
        }
    }
}

/** Distância em metros, tratando a Terra como uma esfera. */
fun Place.distanceTo(other: Place): Float {
    fun rad(degrees: Double) = degrees * PI / 180
    val half = sin(rad(other.latitude - latitude) / 2).pow(2) +
        cos(rad(latitude)) * cos(rad(other.latitude)) * sin(rad(other.longitude - longitude) / 2).pow(2)
    return (2 * 6_371_000 * asin(sqrt(half.coerceAtMost(1.0)))).toFloat()
}
