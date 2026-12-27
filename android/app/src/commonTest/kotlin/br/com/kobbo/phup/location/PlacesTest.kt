package br.com.kobbo.phup.location

import br.com.kobbo.phup.data.Place
import kotlin.test.Test
import kotlin.test.assertEquals

class PlacesTest {
    private val se = Place(-23.5505, -46.6333)

    @Test
    fun umaQuadra() = assertEquals(111.2f, se.distanceTo(Place(-23.5495, -46.6333)), 0.5f)

    @Test
    fun outraCidade() = assertEquals(361_000f, se.distanceTo(Place(-22.9068, -43.1729)), 2_000f)

    @Test
    fun oMesmoLugar() = assertEquals(0f, se.distanceTo(se))
}
