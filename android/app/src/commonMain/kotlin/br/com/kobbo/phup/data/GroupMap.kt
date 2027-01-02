package br.com.kobbo.phup.data

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.tan

/** O que o grupo sabe de onde alguém está: só os lugares em que a pessoa escolheu avisar. */
data class Whereabouts(
    val member: GroupMember,
    /** Onde a pessoa está ou, se [last] é uma saída, de onde ela saiu por último. */
    val spot: Spot? = null,
    val last: SpotPass? = null,
    val tells: Boolean = false,
) {
    val here get() = spot != null && last?.arrived == true
}

fun GroupInfo.whereabouts(): List<Whereabouts> = members.filterNot { it.isAgent }.map { member ->
    val known = spots.mapNotNull { spot -> spot.tellers.find { it.id == member.id }?.let { spot to it.last } }
    val passes = known.mapNotNull { (spot, last) -> last?.let { spot to it } }
    // Um lugar pode ficar dentro de outro: sair do menor não é sair do maior.
    val best = passes.filter { it.second.arrived }.maxByOrNull { it.second.at } ?: passes.maxByOrNull { it.second.at }
    Whereabouts(member, best?.first, best?.second, known.isNotEmpty())
}

/** O mapa-múndi tem este lado, em dp, no zoom zero. Vale para os dois sistemas. */
private const val WORLD = 512.0

/** O centro e o zoom em que todos os lugares cabem em [width] por [height] dp, com o meio deles [lower] dp abaixo do centro. */
fun fit(places: List<Place>, width: Double, height: Double, lower: Double = 0.0, closest: Double = 15.0): Pair<Place, Double>? {
    if (places.isEmpty() || width <= 0 || height <= 0) return null
    // A altura do mapa cresce perto dos polos: a conta é na projeção, e não em graus.
    fun down(latitude: Double) = ln(tan(PI / 4 + latitude.coerceIn(-85.0, 85.0) * PI / 360)) / (2 * PI)
    val x = places.map { it.longitude / 360 }
    val y = places.map { down(it.latitude) }
    fun zoom(room: Double, span: Double) = if (span <= 0) closest else log2(room / WORLD / span)
    val zoom = minOf(zoom(width, x.max() - x.min()), zoom(height, y.max() - y.min()), closest).coerceAtLeast(1.0)
    val middle = (y.min() + y.max()) / 2 + lower / WORLD / 2.0.pow(zoom)
    return Place((2 * atan(exp(middle * 2 * PI)) - PI / 2) * 180 / PI, (x.min() + x.max()) / 2 * 360) to zoom
}

/** Junta o que apareceria um por cima do outro. Devolve as posições de cada grupo em [points]. */
fun cluster(points: List<Pair<Float, Float>>, reach: Float): List<List<Int>> {
    val groups = mutableListOf<MutableList<Int>>()
    points.forEachIndexed { index, (x, y) ->
        val near = groups.find { group ->
            val (a, b) = points[group.first()]
            (x - a) * (x - a) + (y - b) * (y - b) < reach * reach
        }
        if (near != null) near += index else groups += mutableListOf(index)
    }
    return groups
}

/** "há 3 h". */
fun since(at: Long, now: Long): String {
    val minutes = (now - at).coerceAtLeast(0) / 60_000
    return when {
        minutes < 1 -> "agora"
        minutes < 60 -> "há $minutes min"
        minutes < 48 * 60 -> "há ${minutes / 60} h"
        else -> "há ${minutes / (24 * 60)} dias"
    }
}

fun Whereabouts.status(now: Long): String {
    val last = last
    return when {
        spot == null || last == null -> if (tells) "Ainda não passou por nenhum lugar" else "Não avisa em nenhum lugar"
        !last.arrived -> "Saiu de ${spot.name} ${since(last.at, now)}"
        last.already -> "Em ${spot.name}"
        else -> "Em ${spot.name} ${since(last.at, now)}"
    }
}
