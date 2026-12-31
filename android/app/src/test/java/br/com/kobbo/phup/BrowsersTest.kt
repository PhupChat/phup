package br.com.kobbo.phup

import br.com.kobbo.phup.data.ApiJson
import br.com.kobbo.phup.data.BrowserApi
import br.com.kobbo.phup.data.BrowserDto
import br.com.kobbo.phup.data.Content
import br.com.kobbo.phup.data.Crypto
import br.com.kobbo.phup.data.Delivery
import br.com.kobbo.phup.data.EventDto
import br.com.kobbo.phup.data.FileCipher
import br.com.kobbo.phup.data.MediaFile
import br.com.kobbo.phup.data.browserCodeIn
import br.com.kobbo.phup.data.deriveKey
import java.io.File
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val ID = "3f2a7c1e-0000-4000-8000-0000000000aa"

/** O servidor visto pelo celular: guarda as ligações e leva os pacotes à [page]. */
private class FakeLinks : BrowserApi {
    val linked = mutableMapOf<String, ByteArray>()
    var online = true
    var page: ((ByteArray) -> Unit)? = null
    val seen = mutableListOf<ByteArray>()

    override suspend fun browsers() = linked.keys.map { BrowserDto(it, 1, 2) }

    override suspend fun linkBrowser(id: String, payload: ByteArray) {
        if (!online) throw IOException()
        linked[id] = payload
    }

    override suspend fun unlinkBrowser(id: String) {
        linked -= id
    }

    override fun tellBrowser(id: String, payload: ByteArray): Boolean {
        seen += payload
        page?.invoke(payload)
        return online
    }
}

/** O que a página do navegador faz, escrito de novo aqui, para conferir a conversa entre as duas pontas. */
private class Page(private val phone: Phone, private val links: FakeLinks, private val key: ByteArray) {
    private val nonce = Crypto.randomBytes(16)
    private val door = deriveKey(key, ID.encodeToByteArray(), "abertura")
    private var incoming = ByteArray(0)
    private var outgoing = ByteArray(0)
    private var received = 0L
    private var sent = 0L
    private var text = ""
    private var asks = 0L
    val told = mutableListOf<JsonObject>()
    val pieces = mutableListOf<ByteArray>()
    var restarted = false

    init {
        links.page = ::receive
    }

    fun open(name: String = "Firefox no Linux") {
        val hello = """{"nonce":"${Base64.getEncoder().encodeToString(nonce)}","name":"$name"}"""
        deliver(byteArrayOf(1) + FileCipher.seal(hello.encodeToByteArray(), door, "$ID/1"))
    }

    fun deliver(packet: ByteArray) = phone.api.deliver(EventDto.BrowserData(ID, packet))

    private fun number(count: Long) = ByteArray(12).also { all -> for (i in 0..7) all[11 - i] = (count shr (8 * i)).toByte() }

    private fun receive(packet: ByteArray) {
        val content = packet.copyOfRange(1, packet.size)
        when (packet[0].toInt()) {
            2 -> {
                val welcome = ApiJson.parseToJsonElement(FileCipher.open(content, door, "$ID/2")!!.decodeToString()).jsonObject
                val both = nonce + Base64.getDecoder().decode(welcome.text("nonce"))
                outgoing = deriveKey(key, both, "do-navegador")
                incoming = deriveKey(key, both, "do-celular")
            }
            3 -> {
                val plain = Crypto.openAes(content, incoming, number(received++), ID.encodeToByteArray())!!
                if (plain[0].toInt() == 1) {
                    pieces += plain
                    return
                }
                text += plain.decodeToString(1)
                if (plain[0].toInt() == 2) return
                told += ApiJson.parseToJsonElement(text).jsonObject
                text = ""
            }
            4 -> restarted = true
        }
    }

    fun seal(plain: ByteArray) = byteArrayOf(3) + Crypto.sealAes(plain, outgoing, number(sent++), ID.encodeToByteArray())

    fun ask(action: String, vararg fields: Pair<String, Any>): Long {
        val ask = buildJsonObject {
            put("id", ++asks)
            put("action", action)
            for ((name, value) in fields) when (value) {
                is Boolean -> put(name, value)
                is Number -> put(name, value)
                is JsonObject -> put(name, value)
                else -> put(name, value.toString())
            }
        }
        deliver(seal(byteArrayOf(0) + ask.toString().encodeToByteArray()))
        return asks
    }

    fun of(type: String) = told.filter { it.text("type") == type }
    fun reply(id: Long) = of("reply").last { it.getValue("id").jsonPrimitive.long == id }

    /** A lista depois de todas as mudanças contadas até agora. */
    fun list(type: String): List<JsonObject> {
        var ids = emptyList<String>()
        val items = mutableMapOf<String, JsonObject>()
        for (change in of(type).map { it.getValue("list").jsonObject }) {
            ids = ids.take(change.getValue("keep").jsonPrimitive.int) + change.getValue("ids").jsonArray.map { it.jsonPrimitive.content }
            for ((id, item) in change.getValue("items").jsonObject) items[id] = item.jsonObject
        }
        return ids.map(items::getValue)
    }
}

private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
private val JsonObject.error get() = get("error")?.takeIf { it != JsonNull }?.jsonPrimitive?.content

@OptIn(ExperimentalCoroutinesApi::class)
class BrowsersTest {
    private val server = FakeServer()
    private val links = FakeLinks()
    private val secret = ByteArray(32) { it.toByte() }
    private val code = "https://phup.com.br/web#$ID.${Base64.getUrlEncoder().withoutPadding().encodeToString(secret)}"

    private suspend fun TestScope.linked(): Triple<Phone, Phone, Page> {
        val ana = Phone(this, server, "ana", "a1", browserApi = links)
        val beto = Phone(this, server, "beto", "b1")
        runCurrent()
        ana.repository.browsers!!.link(browserCodeIn(code)!!)
        val sealed = FileCipher.open(links.linked.getValue(ID), deriveKey(secret, ID.encodeToByteArray(), "ligacao"), ID)!!
        val letter = ApiJson.parseToJsonElement(sealed.decodeToString()).jsonObject
        assertEquals("ana", letter.text("name"))
        val page = Page(ana, links, Base64.getDecoder().decode(letter.text("key")))
        page.open()
        advanceTimeBy(100)
        return Triple(ana, beto, page)
    }

    @Test
    fun `so o codigo da pagina do phup serve`() {
        assertArrayEquals(secret, browserCodeIn(" $code ")!!.secret)
        assertEquals(ID, browserCodeIn(code)!!.id)
        for (bad in listOf("", "https://phup.com.br/ana", code.dropLast(1), code + "A", code.replace("phup.com.br", "phup.com.br.golpe.com"), code.replace("https", "http")))
            assertNull(bad, browserCodeIn(bad))
    }

    @Test
    fun `a chave derivada e a mesma que o navegador calcula`() {
        // Calculado com o WebCrypto.
        assertEquals("d1eea67f8f2bb18b30f5d557c258f77209f6c53f36c3257ccc41b9a6bb1f5c31", deriveKey(secret, "sal".encodeToByteArray(), "abertura").joinToString("") { "%02x".format(it) })
    }

    @Test
    fun `a pagina mostra as conversas e escreve pelo celular`() = runTest {
        val (ana, beto, page) = linked()
        assertEquals("Firefox no Linux", ana.repository.browsers!!.all.value.single().name)
        assertTrue(ana.repository.browsers!!.active.value)
        beto.say("oi, ana")
        advanceTimeBy(200)
        val chat = page.list("chats").single()
        assertEquals("oi, ana", chat.text("preview"))
        assertEquals("1", chat.text("unread"))

        page.ask("open", "chat" to CHAT)
        page.ask("read", "chat" to CHAT)
        val ask = page.ask("send", "chat" to CHAT, "text" to "oi, do computador", "key" to "k1")
        page.ask("send", "chat" to CHAT, "text" to "oi, do computador", "key" to "k1")
        advanceTimeBy(1_000)
        assertNull(page.reply(ask).error)
        assertEquals(listOf("oi, ana", "oi, do computador"), beto.texts)
        assertEquals(Delivery.Read, beto.messages.first().delivery)

        beto.repository.markRead(CHAT)
        advanceTimeBy(100)
        val mine = page.ask("reach", "chat" to CHAT, "message" to ana.messages.last { it.mine }.id)
        advanceTimeBy(100)
        val person = page.reply(mine).getValue("value").jsonArray.single().jsonObject
        assertEquals("Beto" to "read", person.text("name") to person.text("delivery"))
        assertEquals(9L, person.getValue("read_at").jsonPrimitive.long)
        val shown = page.list("messages")
        assertEquals(listOf("oi, ana", "oi, do computador"), shown.map { it.text("text") })
        assertEquals(listOf("false", "true"), shown.map { it.text("mine") })
        assertEquals("0", page.list("chats").single().text("unread"))
        assertTrue(links.seen.none { "computador" in String(it, Charsets.ISO_8859_1) })

        page.ask("look", "chat" to CHAT)
        runCurrent()
        assertEquals(mapOf(ID to CHAT), ana.repository.browsers!!.watching.value)
    }

    @Test
    fun `mensagens antigas vem aos poucos`() = runTest {
        val (ana, _, page) = linked()
        repeat(130) { ana.say("n$it") }
        advanceTimeBy(5_000)
        page.ask("open", "chat" to CHAT)
        advanceTimeBy(100)
        assertEquals("n70", page.list("messages").first().text("text"))
        assertEquals("true", page.of("messages").last().text("more"))
        page.ask("older", "chat" to CHAT)
        page.ask("older", "chat" to CHAT)
        advanceTimeBy(100)
        assertEquals(130, page.list("messages").size)
        assertEquals("false", page.of("messages").last().text("more"))
    }

    @Test
    fun `detalhes, favorito e busca em uma conversa`() = runTest {
        val (ana, beto, page) = linked()
        repeat(32) { beto.say("veja https://exemplo.com/$it") }
        beto.say("Amanhã no sábado?")
        advanceTimeBy(5_000)

        val links = page.ask("shared", "chat" to CHAT, "part" to "links")
        val rest = page.ask("shared", "chat" to CHAT, "part" to "links", "offset" to 30)
        val none = page.ask("shared", "chat" to CHAT, "part" to "photos")
        val lost = page.ask("shared", "chat" to "outra", "part" to "links")
        advanceTimeBy(100)
        fun shared(id: Long) = page.reply(id).getValue("value").jsonObject
        fun urls(id: Long) = shared(id).getValue("items").jsonArray.map { it.jsonObject.getValue("link").jsonObject.text("url") }
        assertEquals("true", shared(links).text("more"))
        assertEquals((31 downTo 2).map { "https://exemplo.com/$it" }, urls(links))
        assertEquals("false", shared(rest).text("more"))
        assertEquals(listOf("https://exemplo.com/1", "https://exemplo.com/0"), urls(rest))
        assertEquals(0, shared(none).getValue("items").jsonArray.size)
        assertNotNull(page.reply(lost).error)

        page.ask("favorite", "chat" to CHAT, "on" to true)
        advanceTimeBy(500)
        assertEquals("true", page.list("chats").single().text("favorite"))

        val here = page.ask("search", "text" to "sabado", "chat" to CHAT)
        val elsewhere = page.ask("search", "text" to "sabado", "chat" to "outra")
        advanceTimeBy(100)
        assertEquals(ana.messages.last().id, page.reply(here).getValue("value").jsonArray.single().jsonObject.text("message"))
        assertEquals(0, page.reply(elsewhere).getValue("value").jsonArray.size)
    }

    @Test
    fun `arquivo vai e volta em pedacos`() = runTest {
        val (ana, beto, page) = linked()
        val bytes = Crypto.randomBytes(100_000)
        val about = buildJsonObject {
            put("type", "file")
            put("name", "../nota.pdf")
            put("size", bytes.size)
        }
        val upload = page.ask("upload", "chat" to CHAT, "key" to "k", "file" to about)
        runCurrent()
        for (part in bytes.toList().chunked(44_000)) {
            page.deliver(page.seal(byteArrayOf(1, 0, 0, 0, upload.toByte()) + part.toByteArray()))
            runCurrent()
        }
        advanceTimeBy(5_000)
        assertNull(page.reply(upload).error)
        val file = beto.messages.single().content as Content.File
        assertFalse("/" in file.name)
        val path = (file.file as? MediaFile.Ready)?.path
        if (path != null) assertArrayEquals(bytes, File(path).readBytes())

        page.ask("open", "chat" to CHAT)
        page.ask("file", "chat" to CHAT, "message" to ana.messages.single().id, "offset" to 88_000)
        advanceTimeBy(100)
        val piece = page.pieces.single()
        assertEquals(100_000, piece.copyOfRange(5, 13).fold(0) { all, byte -> all * 256 + (byte.toInt() and 0xff) })
        assertArrayEquals(bytes.copyOfRange(88_000, 100_000), piece.copyOfRange(13, piece.size))
        val lost = page.ask("file", "chat" to CHAT, "message" to "/etc/passwd")
        runCurrent()
        assertNotNull(page.reply(lost).error)
    }

    @Test
    fun `pacote repetido ou alterado nao faz nada e a visita recomeca`() = runTest {
        val (_, beto, page) = linked()
        val ask = """{"id":9,"action":"send","chat":"$CHAT","text":"uma vez"}"""
        val packet = page.seal(byteArrayOf(0) + ask.encodeToByteArray())
        page.deliver(packet)
        runCurrent()
        page.deliver(packet)
        advanceTimeBy(1_000)
        assertEquals(listOf("uma vez"), beto.texts)
        assertTrue(page.restarted)
    }

    @Test
    fun `quem sai pela pagina ou pelo celular some da lista`() = runTest {
        val (ana, _, _) = linked()
        val browsers = ana.repository.browsers!!
        links.linked.clear()
        ana.api.deliver(EventDto.Browser(ID, online = false))
        runCurrent()
        assertEquals(emptyList<Any>(), browsers.all.value)
        assertFalse(browsers.active.value)

        browsers.link(browserCodeIn(code)!!)
        runCurrent()
        assertEquals(1, browsers.all.value.size)
        browsers.unlink(ID)
        runCurrent()
        assertEquals(emptySet<String>(), links.linked.keys)
        assertEquals(emptyList<Any>(), browsers.all.value)
        Page(ana, links, ByteArray(32)).open()
        runCurrent()
        assertFalse(browsers.active.value)
    }

    @Test
    fun `aparelho novo nao herda os navegadores`() = runTest {
        val (ana, _, _) = linked()
        ana.api.drop()
        links.linked.clear()
        val other = Phone(this, server, "ana", "a2", store = ana.store, browserApi = links)
        runCurrent()
        assertEquals(emptyList<Any>(), other.repository.browsers!!.all.value)
        links.linked[ID] = ByteArray(0)
        other.repository.browsers!!.refresh()
        assertEquals(emptySet<String>(), links.linked.keys)
    }
}
