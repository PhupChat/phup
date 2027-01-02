package br.com.kobbo.phup

import br.com.kobbo.phup.data.GroupInfo
import br.com.kobbo.phup.data.GroupMember
import br.com.kobbo.phup.data.Place
import br.com.kobbo.phup.data.Spot
import br.com.kobbo.phup.data.SpotPass
import br.com.kobbo.phup.data.SpotTeller
import br.com.kobbo.phup.data.cluster
import br.com.kobbo.phup.data.fit
import br.com.kobbo.phup.data.status
import br.com.kobbo.phup.data.whereabouts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupMapTest {
    private val hour = 60 * 60_000L

    private fun member(id: String, agent: Boolean = false) = GroupMember(id, id, null, admin = false, isMe = id == "eu", photo = null, isAgent = agent)

    private fun spot(name: String, vararg passes: Pair<String, SpotPass?>) =
        Spot(name, name, Place(-23.5, -46.6), 200, telling = false, passes.map { (id, pass) -> SpotTeller(id, id == "eu", pass, id) }, canRemove = false)

    private fun statuses(vararg spots: Spot, members: List<GroupMember>) =
        GroupInfo(members, iAmAdmin = false, left = false, spots = spots.toList()).whereabouts().associate { it.member.id to it.status(100 * hour) }

    @Test
    fun `cada pessoa aparece onde avisou que esta`() {
        val found = statuses(
            spot("Casa", "eu" to SpotPass(97 * hour, true), "mari" to SpotPass(90 * hour, false), "bia" to SpotPass(99 * hour, true, already = true), "edu" to null),
            spot("Escola", "eu" to SpotPass(96 * hour, false), "mari" to SpotPass(100 * hour - 20 * 60_000, false)),
            members = listOf("eu", "mari", "bia", "edu", "leo").map { member(it) } + member("lia", agent = true),
        )
        assertEquals(
            mapOf(
                "eu" to "Em Casa há 3 h", "mari" to "Saiu de Escola há 20 min", "bia" to "Em Casa",
                "edu" to "Ainda não passou por nenhum lugar", "leo" to "Não avisa em nenhum lugar",
            ),
            found,
        )
    }

    @Test
    fun `sair do lugar de dentro nao e sair do de fora`() {
        val found = statuses(spot("Bairro", "eu" to SpotPass(90 * hour, true)), spot("Casa", "eu" to SpotPass(99 * hour, false)), members = listOf(member("eu")))
        assertEquals("Em Bairro há 10 h", found["eu"])
    }

    @Test
    fun `o mapa abre com todos dentro`() {
        assertNull(fit(emptyList(), 300.0, 400.0))
        val (alone, near) = fit(listOf(Place(-23.5, -46.6)), 300.0, 400.0)!!
        assertEquals(-23.5, alone.latitude, 1e-9)
        assertEquals(15.0, near, 0.0)
        // Com o lugar mais para baixo, o centro do mapa fica ao norte dele.
        val (north, _) = fit(listOf(Place(0.0, 0.0)), 300.0, 400.0, lower = 128.0, closest = 1.0)!!
        assertEquals(41.0, north.latitude, 0.1)
        // Duas pessoas a um quarto do mundo de distância ocupam toda a largura.
        val (center, zoom) = fit(listOf(Place(0.0, -45.0), Place(0.0, 45.0)), 256.0, 400.0)!!
        assertEquals(0.0, center.longitude, 1e-9)
        assertEquals(1.0, zoom, 1e-9)
        val (_, wide) = fit(listOf(Place(-22.7, -47.6), Place(-23.5, -46.6)), 300.0, 400.0)!!
        assertTrue("$wide", wide in 7.0..8.0)
    }

    @Test
    fun `quem ficaria por cima se junta`() {
        assertEquals(listOf(listOf(0, 1), listOf(2)), cluster(listOf(0f to 0f, 10f to 10f, 100f to 0f), 50f))
    }
}
