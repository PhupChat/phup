package br.com.kobbo.phup

import br.com.kobbo.phup.data.Chat
import br.com.kobbo.phup.data.Contact
import br.com.kobbo.phup.data.Content
import br.com.kobbo.phup.data.LinkPreview
import br.com.kobbo.phup.data.MediaFile
import br.com.kobbo.phup.data.Message
import br.com.kobbo.phup.data.SearchQuery
import br.com.kobbo.phup.data.SharedContact
import br.com.kobbo.phup.data.search
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class SearchTest {
    private fun message(content: Content, id: String = "1", at: Long = 0) = Message(id, content, "10:00", sentAt = at)
    private fun finds(query: String, content: Content) = SearchQuery.of(query).matches(message(content))
    private fun finds(query: String, text: String) = finds(query, Content.Text(text))
    private fun marked(query: String, text: String) = SearchQuery.of(query).highlights(text).map { text.substring(it) }

    @Test
    fun accentsAndCapitalsDoNotMatter() {
        assertTrue(finds("coracao", "Meu CORAÇÃO"))
        assertTrue(finds("CORAÇÃO", "meu coracao"))
        assertTrue(finds("cafe", "um cafe\u0301 quente"))
        assertTrue(finds("αθηνα", "Αθήνα"))
        assertFalse(finds("chá", "café"))
    }

    @Test
    fun everyWordFromItsBeginning() {
        assertTrue(finds("domingo almo", "Vem almoçar no domingo?"))
        assertFalse(finds("domingo jantar", "Vem almoçar no domingo?"))
        assertFalse(finds("ar", "falar"))
        assertTrue(finds("ar", "falar do ar"))
        assertTrue(finds("final", "relatorio_final.pdf"))
        assertTrue(finds("50", "R$ 1500"))
        assertTrue(finds("👋", "Oi👋"))
        assertFalse(finds("  ", "qualquer coisa"))
        assertFalse(finds("", "qualquer coisa"))
    }

    @Test
    fun readsWhatThePersonSees() {
        assertTrue(finds("lugar", Content.Photo("Olha esse lugar", 1f, MediaFile.Loading)))
        assertTrue(finds("contrato", Content.File("Contrato 2026.pdf", 10, MediaFile.Waiting)))
        val bia = Content.Person(SharedContact("Bia Nogueira", listOf("(11) 99887-7766")))
        assertTrue(finds("nogueira", bia))
        assertTrue(finds("99887-77", bia))
        assertTrue(finds("998877766", bia))
        assertTrue(finds("receita", Content.Text("https://exemplo.com", LinkPreview("https://exemplo.com", "Receita de bolo", "", null, 0, 0))))
        assertFalse(finds("apagada", Content.Erased))
        assertFalse(finds("grupo", Content.Notice("Ana criou o grupo.")))
    }

    @Test
    fun marksTheRightLetters() {
        assertEquals(listOf("Coração"), marked("coracao", "👋 Coração!"))
        assertEquals(listOf("cafe\u0301"), marked("cafe", "um cafe\u0301 quente"))
        assertEquals(listOf("pra", "pra"), marked("pra", "foge pra praia"))
        assertEquals(listOf("prai"), marked("pra prai", "a praia"))
        assertEquals(listOf("❤\uFE0F"), marked("❤\uFE0F", "te amo ❤\uFE0F"))
        assertEquals(emptyList(), marked("", "nada"))
    }

    @Test
    fun excerptStartsNearTheMatch() {
        fun excerpt(query: String, content: Content) = SearchQuery.of(query).excerpt(message(content))
        assertEquals("Oi, tudo bem?", excerpt("tudo", Content.Text("Oi, tudo\nbem?")))
        val long = "Uma mensagem comprida que só fala do que interessa bem no fim: praia"
        assertEquals("…interessa bem no fim: praia", excerpt("praia", Content.Text(long)))
        assertEquals("Bia", excerpt("bia", Content.Person(SharedContact("Bia", listOf("190")))))
    }

    @Test
    fun newestFirstAcrossChats() = runBlocking {
        fun chat(id: String, vararg messages: Message) = Chat(Contact(id, id, avatar = null), messages.toList(), "")
        val chats = listOf(
            chat("a", message(Content.Text("praia 1"), "1", 10), message(Content.Text("serra"), "2", 20), message(Content.Text("praia 2"), "3", 30)),
            chat("b", message(Content.Text("Praia 3"), "1", 25)),
        )
        val found = chats.search(SearchQuery.of("praia"))
        assertEquals(listOf("a" to "3", "b" to "1", "a" to "1"), found.map { it.chat.contact.id to it.message.id })
        assertEquals(emptyList(), chats.search(SearchQuery.of("")))
    }

    @Test
    fun editedMessageIsFoundByTheNewText() {
        val before = message(Content.Text("Chego às 8"))
        val after = before.copy(content = Content.Text("Chego às 9"))
        assertTrue(SearchQuery.of("chego 9").matches(after))
        assertFalse(SearchQuery.of("chego 8").matches(after))
    }
}
