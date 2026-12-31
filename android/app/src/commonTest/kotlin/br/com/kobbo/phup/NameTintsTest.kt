package br.com.kobbo.phup

import br.com.kobbo.phup.data.GroupInfo
import br.com.kobbo.phup.data.GroupMember
import br.com.kobbo.phup.data.NAME_TINTS
import br.com.kobbo.phup.data.nameTint
import br.com.kobbo.phup.data.nameTints
import br.com.kobbo.phup.ui.NameColors
import kotlin.test.Test
import kotlin.test.assertEquals

class NameTintsTest {
    private fun group(vararg names: String) = GroupInfo(
        names.mapIndexed { at, name -> GroupMember("$at", name, null, admin = false, isMe = name == "Eu", photo = null) },
        iAmAdmin = false, left = false,
    )

    @Test
    fun ninguemRepeteACorEnquantoHaCores() {
        // Os mesmos nomes, com as letras trocadas, dão a mesma soma.
        val tints = group("Ana", "naA", "anA", "Ana", "Eu", "Beto", "Caio", "Lia", "Mari").nameTints()
        assertEquals(NAME_TINTS, tints.size)
        assertEquals(NAME_TINTS, tints.values.toSet().size)
        assertEquals(NAME_TINTS, NameColors.size)
    }

    @Test
    fun aOrdemDaListaNaoMudaAsCores() {
        val one = group("Lia", "Mari", "Beto").nameTints()
        val other = group("Beto", "Lia", "Mari").nameTints()
        assertEquals(listOf(one["0"], one["1"], one["2"]), listOf(other["1"], other["2"], other["0"]))
    }

    @Test
    fun comMaisGenteCadaUmFicaComACorDoNome() {
        val names = (1..20).map { "Pessoa $it" }
        val tints = group(*names.toTypedArray()).nameTints()
        assertEquals(20, tints.size)
        val last = names.sorted().last()
        assertEquals(nameTint(last), tints["${names.indexOf(last)}"])
    }

    /** Os mesmos valores saem de `server/browser/src/lib/tints.ts`. */
    @Test
    fun coresConhecidas() {
        assertEquals(mapOf("0" to 6, "1" to 1, "2" to 2), group("Lia", "Mari", "Beto").nameTints())
    }
}
