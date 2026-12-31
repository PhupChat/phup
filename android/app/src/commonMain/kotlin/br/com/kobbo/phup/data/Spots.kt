package br.com.kobbo.phup.data

import kotlinx.serialization.Serializable

/** Quantos lugares um grupo pode ter. */
const val MAX_SPOTS = 10

/** O iPhone vigia até 20 lugares por app, somando todos os grupos. */
const val MAX_WATCHED_SPOTS = 20
const val MAX_SPOT_NAME = 40

/** Tamanhos de lugar, em metros. Com menos de 100, o celular erra as chegadas. */
val SPOT_SIZES = listOf(100, 200, 500)

/** O que viaja cifrado sobre um lugar do grupo. O servidor não fica sabendo que ele existe. */
@Serializable
data class SpotNote(
    val id: String,
    val name: String = "",
    // Só ao apresentar o lugar.
    val place: Place? = null,
    val radius: Int = 0,
    /** Id de quem o cadastrou. */
    val owner: String = "",
    /** Quem envia passou a avisar, ou parou, quando chega e sai. */
    val on: Boolean = false,
) {
    val isPlace get() = place?.isValid == true && radius in 100..2_000 && name.isNotEmpty()

    fun cleaned() = if (isId(id)) copy(name = oneLine(name, MAX_SPOT_NAME), owner = owner.take(64)) else null
}

/** A última vez que alguém chegou a um lugar ou saiu dele. */
@Serializable
data class SpotPass(val at: Long, val arrived: Boolean)

/** Um lugar do grupo, como fica guardado neste aparelho. */
@Serializable
data class StoredSpot(
    val id: String,
    val name: String,
    val place: Place,
    val radius: Int,
    val owner: String,
    /** Esta pessoa escolheu avisar o grupo. Começa sempre desligado, inclusive em um aparelho novo. */
    val telling: Boolean = false,
    /** Se este aparelho está lá. `null` até a primeira leitura, que não vira aviso. */
    val inside: Boolean? = null,
    /** Ids das outras pessoas que avisam. */
    val tellers: Set<String> = emptySet(),
    val passes: Map<String, SpotPass> = emptyMap(),
) {
    fun without(people: Set<String>) =
        if (people.none { it in tellers || it in passes }) this else copy(tellers = tellers - people, passes = passes - people)

    fun quiet() = copy(telling = false, inside = null)

    fun note(on: Boolean = false) = SpotNote(id, name, on = on)

    fun introduction() = SpotNote(id, name, place, radius, owner)
}

/** Um lugar que este aparelho vigia. O [id] é único entre todos os grupos. */
data class WatchedSpot(val id: String, val place: Place, val radius: Int)

/** Quem avisa em um lugar, e a última chegada ou saída. */
data class SpotTeller(val name: String, val isMe: Boolean, val last: SpotPass?)

/** Um lugar do grupo, pronto para mostrar. */
data class Spot(
    val id: String,
    val name: String,
    val place: Place,
    val radius: Int,
    val telling: Boolean,
    val tellers: List<SpotTeller>,
    /** Quem cadastrou e quem administra o grupo podem tirar. */
    val canRemove: Boolean,
)
