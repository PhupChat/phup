package br.com.kobbo.phup.call

import br.com.kobbo.phup.data.ApiJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

/** O que os aparelhos contam um ao outro pela própria conexão, já cifrada. */
@Serializable
private class PeerNote(val camera: Boolean = false)

internal fun cameraNote(on: Boolean) = ApiJson.encodeToString(PeerNote(on))

/** Se a câmera do outro lado está ligada, ou `null` se o recado for de uma versão mais nova. */
internal fun cameraIn(note: String): Boolean? = try {
    if (note.length > MAX_NOTE) null else ApiJson.decodeFromString<PeerNote>(note).camera
} catch (_: SerializationException) {
    null
}

/** Que caminhos até este aparelho já apareceram. O do nosso servidor costuma ser o último. */
internal class Paths {
    private enum class Best { None, Direct, Relay }

    private val best = MutableStateFlow(Best.None)

    fun restart() {
        best.value = Best.None
    }

    fun found(candidate: String) {
        if (" typ relay" in candidate) best.value = Best.Relay else best.compareAndSet(Best.None, Best.Direct)
    }

    /** Os dois lados trocam todos os caminhos de uma vez, em uma mensagem só, e por isso vale esperar um pouco. */
    suspend fun gather() {
        withTimeoutOrNull(GATHERING) { best.first { it == Best.Relay } }
        withTimeoutOrNull(NETWORK) { best.first { it != Best.None } } ?: throw CallException("sem rede")
    }
}

/** Sem um teto, o vídeo gastaria toda a rede móvel e o nosso repasse. */
internal fun videoBits(people: Int) = MAX_BITS / people

/** Cada pessoa recebe uma cópia comprimida à parte, e um quadro menor alivia o processador. */
internal fun videoShrink(people: Int) = if (people == 1) 1.0 else if (people == 2) 1.5 else 2.0

/** O maior recado aceito pela conexão. */
internal const val MAX_NOTE = 1_024
private const val MAX_BITS = 1_200_000
private const val GATHERING = 3_000L
private const val NETWORK = 5_000L
