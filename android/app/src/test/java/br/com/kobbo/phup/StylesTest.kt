package br.com.kobbo.phup

import br.com.kobbo.phup.data.StoredStyle
import br.com.kobbo.phup.data.TextBlock
import br.com.kobbo.phup.data.blocksOf
import br.com.kobbo.phup.data.cleanSuggestions
import org.junit.Assert.assertEquals
import org.junit.Test

class StylesTest {
    private fun style(text: String, look: String, part: String) = text.indexOf(part).let { StoredStyle(look, it, it + part.length) }

    @Test
    fun `cada item da lista vira um bloco com o destaque dele`() {
        val text = "Roteiro 🏖️\n\nLevem:\n• Praia, 9h\n12. Voltar\n\nFim\nmesmo"
        val styles = listOf(
            style(text, StoredStyle.BOLD, "Roteiro 🏖️"),
            style(text, StoredStyle.BOLD, "Praia"),
            style(text, StoredStyle.ITEM, "• Praia, 9h"),
            style(text, StoredStyle.ITEM, "12. Voltar"),
        )
        assertEquals(
            listOf(
                TextBlock(null, "Roteiro 🏖️\n\nLevem:", listOf(StoredStyle(StoredStyle.BOLD, 0, 11)), apart = false),
                TextBlock("•", "Praia, 9h", listOf(StoredStyle(StoredStyle.BOLD, 0, 5)), apart = false),
                TextBlock("12.", "Voltar", emptyList(), apart = false),
                TextBlock(null, "Fim\nmesmo", emptyList(), apart = true),
            ),
            blocksOf(text, styles),
        )
    }

    @Test
    fun `posicoes inventadas nao derrubam o app`() {
        val text = "• a\n• b"
        val wrong = listOf(-1 to 2, 0 to 99, 2 to 2, 5 to 3, 1 to 3, 0 to 2, 0 to 5)
        assertEquals(listOf(text), blocksOf(text, wrong.map { StoredStyle(StoredStyle.ITEM, it.first, it.second) }).map { it.text })
        val twice = listOf(0 to 3, 0 to 3, 4 to 7).map { StoredStyle(StoredStyle.ITEM, it.first, it.second) }
        assertEquals(listOf("a", "b"), blocksOf(text, twice).map { it.text })
        assertEquals(emptyList<TextBlock>(), blocksOf("", emptyList()))
    }

    @Test
    fun `sugestoes cabem em botoes`() {
        assertEquals(listOf("Pode ser", "Não"), cleanSuggestions(listOf(" Pode\nser ", " ", "Não", "Quarta")))
    }
}
