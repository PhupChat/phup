package br.com.kobbo.phup.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** Um navegador ligado a este aparelho, como o servidor o conhece. */
@Serializable
class BrowserDto(val id: String, val createdAt: Long, val lastUsedAt: Long, val online: Boolean = false)

/** O que este aparelho guarda de um navegador. O nome quem conta é a página. */
@Serializable
class StoredBrowser(val id: String, val key: Base64Bytes, val name: String = "")

data class BrowserInfo(val id: String, val name: String, val online: Boolean, val lastUsedAt: Long)

interface BrowserApi {
    suspend fun browsers(): List<BrowserDto>
    suspend fun linkBrowser(id: String, payload: ByteArray)
    suspend fun unlinkBrowser(id: String)

    /** `false` se este aparelho está sem conexão. */
    fun tellBrowser(id: String, payload: ByteArray): Boolean
}

/**
 * O Phup no navegador. A página não tem conta nem histórico: ela mostra o que está neste aparelho e pede a
 * ele que envie. O servidor só leva os pacotes, que não sabe abrir.
 *
 * O [scope] roda uma coisa por vez, então nada aqui muda no meio de outra coisa.
 */
class Browsers(
    private val api: BrowserApi,
    private val repository: ChatRepository,
    saved: List<StoredBrowser>,
    private val save: (List<StoredBrowser>) -> Unit,
    /** Onde os arquivos que vêm da página se juntam. */
    private val folder: LocalFile,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
) {
    private val stored = MutableStateFlow(saved)
    private val known = MutableStateFlow(emptyList<BrowserDto>())
    private val open = MutableStateFlow(emptySet<String>())
    private val pages = mutableMapOf<String, Page>()

    /** As chaves dos últimos envios de cada página, que podem se repetir quando a conexão cai. */
    private val done = mutableMapOf<String, ArrayDeque<String>>()

    private val _all = MutableStateFlow(emptyList<BrowserInfo>())

    /** O que mostrar na lista, do mais recente ao mais antigo. */
    val all: StateFlow<List<BrowserInfo>> = _all.asStateFlow()

    private val _active = MutableStateFlow(false)

    /** Há uma página aberta, que precisa deste aparelho conectado. */
    val active: StateFlow<Boolean> = _active.asStateFlow()

    private val _watching = MutableStateFlow(emptyMap<String, String>())

    /** A conversa que a pessoa está olhando em cada página. */
    val watching: StateFlow<Map<String, String>> = _watching.asStateFlow()

    init {
        scope.launch { folder.deleteAll() }
        scope.launch {
            combine(stored, known, open) { stored, known, open ->
                known.mapNotNull { dto ->
                    val name = stored.find { it.id == dto.id }?.name ?: return@mapNotNull null
                    BrowserInfo(dto.id, name.ifEmpty { "Navegador" }, dto.id in open, dto.lastUsedAt)
                }.sortedByDescending { it.lastUsedAt }
            }.collect { _all.value = it }
        }
    }

    /** Liga a página que mostrou o [code]. */
    suspend fun link(code: BrowserCode) = run {
        val key = FileCipher.newKey()
        // Antes de a página existir para o servidor, porque ela fala com este aparelho logo em seguida.
        keep { all -> all.filterNot { it.id == code.id } + StoredBrowser(code.id, key) }
        try {
            api.linkBrowser(code.id, code.sealKey(BrowserKey(key, repository.me.value.name)))
        } catch (e: IOException) {
            keep { all -> all.filterNot { it.id == code.id } }
            throw e
        }
        load()
    }

    suspend fun unlink(id: String) = run {
        api.unlinkBrowser(id)
        forget(id)
    }

    suspend fun refresh() = run { load() }

    private fun forget(id: String) {
        close(id)
        done -= id
        keep { all -> all.filterNot { it.id == id } }
        known.update { all -> all.filterNot { it.id == id } }
    }

    private suspend fun load() {
        val before = stored.value.map { it.id }
        val remote = api.browsers()
        // Sem a chave, que só este aparelho tinha, a página não serve para nada.
        for (lost in remote.filter { dto -> stored.value.none { it.id == dto.id } }) api.unlinkBrowser(lost.id)
        val ids = remote.map { it.id }.toSet()
        for (id in before - ids) forget(id)
        known.value = remote.filter { dto -> stored.value.any { it.id == dto.id } }
    }

    private fun keep(change: (List<StoredBrowser>) -> List<StoredBrowser>) {
        val after = change(stored.value)
        save(after)
        stored.value = after
    }

    internal suspend fun connected() {
        // Quem nunca usou o navegador não precisa de mais um pedido a cada conexão.
        if (stored.value.isNotEmpty()) load()
    }

    /** A conexão caiu: cada página combina chaves de novo quando ela voltar. */
    internal fun disconnected() = pages.keys.toList().plus(open.value).distinct().forEach(::close)

    internal fun changed(id: String, online: Boolean) {
        if (stored.value.none { it.id == id }) return
        if (!online) {
            close(id)
            // A pessoa pode ter saído pela própria página.
            scope.launch {
                try {
                    load()
                } catch (_: IOException) {
                }
            }
            return
        }
        open.update { it + id }
        _active.value = true
    }

    private fun close(id: String) {
        pages.remove(id)?.end()
        open.update { it - id }
        _watching.update { it - id }
        _active.value = open.value.isNotEmpty()
    }

    internal fun receive(id: String, packet: ByteArray) {
        if (packet.isEmpty()) return
        when (packet[0]) {
            Packet.HELLO -> greet(id, packet)
            Packet.DATA -> pages[id]?.takeIf { it.receive(packet) } ?: again(id)
        }
    }

    private fun again(id: String) {
        pages.remove(id)?.end()
        api.tellBrowser(id, byteArrayOf(Packet.AGAIN))
    }

    private fun greet(id: String, packet: ByteArray) {
        val browser = stored.value.find { it.id == id } ?: return
        val door = BrowserDoor(id, browser.key)
        val hello = door.open(packet)
            ?.let { runCatching { ApiJson.decodeFromString<BrowserHello>(it.decodeToString()) }.getOrNull() }
            ?.takeIf { it.nonce.size == 16 } ?: return
        val name = hello.name.filterNot { it.isISOControl() }.trim().take(60)
        if (name != browser.name) keep { all -> all.map { if (it.id == id) StoredBrowser(id, it.key, name) else it } }
        pages.remove(id)?.end()
        val nonce = Crypto.randomBytes(16)
        if (!api.tellBrowser(id, door.seal(Packet.WELCOME, ApiJson.encodeToString(BrowserHello(nonce)).encodeToByteArray()))) return
        changed(id, online = true)
        pages[id] = Page(id, door.visit(hello.nonce, nonce)).also { it.start() }
    }

    /** Uma visita de uma página. */
    private inner class Page(private val id: String, private val visit: BrowserVisit) {
        private val own = CoroutineScope(scope.coroutineContext + Job(scope.coroutineContext[Job]))
        private val chats = ListMirror()
        private var messages = ListMirror()
        private var openChat: String? = null

        /** A mensagem mais antiga que a página mostra. `null` se ela mostra desde o começo. */
        private var oldest: String? = null
        private val uploads = mutableMapOf<Long, Upload>()

        fun start() {
            own.launch {
                repository.me.collect { tell(Tell.Me(it.name, it.username, photoName(it.photo))) }
            }
            own.launch {
                val late = repository.guardianship?.state?.map { it?.late == true } ?: flowOf(false)
                combine(repository.chats, repository.alertSettings, late) { chats, settings, late -> Triple(chats, settings, late) }
                    .collect { (all, settings, late) ->
                        val now = clock()
                        chats.update(all.map { it.contact.id to json(it.toPage(settings, late, now)) })?.let { tell(Tell.Chats(it)) }
                        showMessages(all)
                        delay(PAUSE) // várias mudanças seguidas viram uma só
                    }
            }
            own.launch { repository.typing.collect { tell(Tell.Typing(it)) } }
        }

        fun end() {
            own.coroutineContext[Job]?.cancel()
            uploads.values.forEach { it.file.delete() }
            uploads.clear()
        }

        private fun showMessages(all: List<Chat>) {
            val shown = all.find { it.contact.id == openChat } ?: return
            val start = shown.messages.indexOfFirst { it.id == oldest }.coerceAtLeast(0)
            val change = messages.update(shown.messages.drop(start).map { it.id to json(it.toPage()) }) ?: return
            tell(Tell.Messages(shown.contact.id, change, more = start > 0))
        }

        private fun tell(message: Tell) = send(byteArrayOf(TEXT), ApiJson.encodeToString(message).encodeToByteArray())

        /** Um texto grande vai em pedaços. O primeiro byte de cada um diz se ainda há mais. */
        private fun send(head: ByteArray, content: ByteArray) {
            var from = 0
            do {
                val to = minOf(from + PIECE, content.size)
                val kind = if (to < content.size) byteArrayOf(MORE) else head
                // Se a conexão caiu, a página recomeça do zero.
                if (!api.tellBrowser(id, visit.seal(kind + content.copyOfRange(from, to)))) return
                from = to
            } while (from < content.size)
        }

        /** `false` se o pacote não abre: as duas pontas se desencontraram. */
        fun receive(packet: ByteArray): Boolean {
            val plain = visit.open(packet) ?: return false
            if (plain.isEmpty()) return true
            when (plain[0]) {
                TEXT -> {
                    val ask = runCatching { ApiJson.decodeFromString<Ask>(plain.decodeToString(1)) }.getOrNull() ?: return true
                    own.launch { answer(ask) }
                }
                BYTES -> if (plain.size > 5) receivePiece(numberIn(plain), plain)
            }
            return true
        }

        private suspend fun answer(ask: Ask) {
            val reply = try {
                Tell.Reply(ask.id, value = perform(ask))
            } catch (_: Sent) {
                return
            } catch (e: ApiException) {
                Tell.Reply(ask.id, error = e.message)
            } catch (_: IOException) {
                Tell.Reply(ask.id, error = "Não deu certo no celular. Tente de novo.")
            }
            tell(reply)
        }

        private suspend fun perform(ask: Ask): JsonElement? {
            when (ask.action) {
                "open" -> open(ask)
                "older" -> older(ask.chat)
                "look" -> _watching.update { if (ask.chat.isEmpty()) it - id else it + (id to ask.chat) }
                "read" -> repository.markRead(ask.chat)
                "typing" -> repository.onTyping(ask.chat)
                "send" -> once(ask.key) {
                    writable(ask.chat)
                    repository.send(ask.chat, ask.text.take(MAX_WORDS), ask.replyTo)
                }
                "edit" -> repository.edit(ask.chat, ask.message, ask.text.take(MAX_WORDS))
                "erase" -> repository.eraseMessage(ask.chat, ask.message, ask.everyone)
                "react" -> repository.react(ask.chat, ask.message, ask.text.ifEmpty { null })
                "forward" -> once(ask.key) {
                    ask.to.forEach(::writable)
                    repository.forward(ask.chat, ask.message, ask.to)
                }
                "download" -> repository.download(ask.chat, ask.message)
                "start" -> return json(repository.startChat(ask.text))
                "search" -> return json(search(ask.text, ask.chat))
                "shared" -> return json(shared(ask))
                "reach" -> return json(repository.reach(ask.chat, ask.message).map { it.toPage() })
                "favorite" -> repository.setFavorite(ask.chat, ask.on)
                "photo" -> read(ask, photoNamed(ask.text))
                "file" -> read(ask, find(ask.chat, ask.message)?.pathOf(ask.part))
                "upload" -> upload(ask)
                "stop" -> uploads.remove(ask.id)?.file?.delete()
                else -> throw refusal("Atualize o Phup no celular para fazer isso.")
            }
            return null
        }

        private fun open(ask: Ask) {
            val chat = repository.chats.value.find { it.contact.id == ask.chat } ?: throw refusal("Esta conversa não está mais no celular.")
            val all = chat.messages
            // Até a mensagem pedida, ou até a primeira que a pessoa ainda não leu, com um pouco do que veio antes.
            val wanted = all.indexOfFirst { it.id == ask.message.ifEmpty { chat.firstUnread } }.let { if (it < 0) all.size else it }
            val start = minOf(all.size - WINDOW, wanted - WINDOW / 2).coerceAtLeast(all.size - MAX_WINDOW).coerceAtLeast(0)
            openChat = ask.chat
            oldest = all.getOrNull(start)?.id
            messages = ListMirror()
            // Uma conversa vazia também precisa de resposta.
            if (all.isEmpty()) tell(Tell.Messages(ask.chat, ListChange(0, emptyList(), emptyMap()), more = false))
            showMessages(repository.chats.value)
        }

        private fun older(chatId: String) {
            if (chatId != openChat) return
            val all = repository.chats.value.find { it.contact.id == chatId }?.messages ?: return
            val start = all.indexOfFirst { it.id == oldest }
            if (start <= 0) return
            oldest = all[(start - WINDOW).coerceAtLeast(0)].id
            showMessages(repository.chats.value)
        }

        private fun find(chatId: String, messageId: String) =
            repository.chats.value.find { it.contact.id == chatId }?.messages?.find { it.id == messageId }

        private fun writable(chatId: String) {
            val chat = repository.chats.value.find { it.contact.id == chatId } ?: throw refusal("Esta conversa não está mais no celular.")
            val late = repository.guardianship?.state?.value?.late == true
            chat.toPage(repository.alertSettings.value, late, clock()).closed?.let { throw refusal(it) }
        }

        private fun once(key: String, act: () -> Unit) {
            val past = done.getOrPut(id) { ArrayDeque() }
            if (key in past) return
            act()
            if (key.isNotEmpty()) past.addLast(key)
            if (past.size > MAX_PAST) past.removeFirst()
        }

        /** Em todas as conversas ou, com [chatId], só naquela. */
        private suspend fun search(text: String, chatId: String): List<PageFound> {
            val query = SearchQuery.of(text.take(100))
            val chats = repository.chats.value
            val found = if (chatId.isEmpty()) chats.search(query).take(MAX_FOUND) else chats.filter { it.contact.id == chatId }.search(query).take(MAX_FOUND_IN_CHAT)
            return found.map {
                PageFound(it.chat.contact.id, it.message.id, query.excerpt(it.message).take(200), it.message.author, it.message.sentAt)
            }
        }

        private fun shared(ask: Ask): PageShared {
            val chat = repository.chats.value.find { it.contact.id == ask.chat } ?: throw refusal("Esta conversa não está mais no celular.")
            val next = chat.sharedIn(ask.part).drop(ask.offset.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()).take(MAX_SHARED + 1).toList()
            return PageShared(next.take(MAX_SHARED), more = next.size > MAX_SHARED)
        }

        private fun photoNamed(name: String): String? {
            val chats = repository.chats.value
            val all = sequenceOf(repository.me.value.photo) + chats.asSequence().flatMap { chat ->
                sequenceOf(chat.contact.photo) + chat.group?.members.orEmpty().asSequence().map { it.photo }
            }
            return all.firstOrNull { it != null && photoName(it) == name }
        }

        /** Responde com um pedaço: o número do pedido, o tamanho do arquivo inteiro e os bytes. */
        private fun read(ask: Ask, path: String?) {
            val file = path?.let(::LocalFile)
            val size = file?.length() ?: 0
            if (file == null || size == 0L || ask.offset !in 0..<size) throw refusal("O arquivo não está no celular.")
            val part = file.readPart(ask.offset, minOf(PIECE.toLong(), size - ask.offset).toInt())
            api.tellBrowser(id, visit.seal(byteArrayOf(BYTES) + bytesOf(ask.id, 4) + bytesOf(size, 8) + part))
            throw Sent()
        }

        private fun upload(ask: Ask) {
            val file = ask.file ?: throw refusal("Arquivo inválido.")
            val limit = if (file.type == "file") MAX_FILE else MAX_AUTO_DOWNLOAD
            if (file.size !in 1..limit) throw refusal(if (file.size > limit) "O limite é de ${formatSize(limit)}." else "O arquivo está vazio.")
            writable(ask.chat)
            // Já tinha chegado inteiro, mas a resposta se perdeu.
            if (ask.key in done[id].orEmpty()) return
            if (uploads.size >= MAX_UPLOADS) throw refusal("Espere os outros arquivos terminarem.")
            folder.makeFolders()
            val target = LocalFile(folder, newId())
            target.writeBytes(ByteArray(0))
            uploads[ask.id] = Upload(ask, file, target)
            tell(Tell.Received(ask.id, 0))
            throw Sent()
        }

        private fun receivePiece(number: Long, plain: ByteArray) {
            val upload = uploads[number] ?: return
            val content = plain.copyOfRange(5, plain.size)
            val fits = upload.received + content.size <= upload.about.size
            val kept = fits && try {
                upload.file.continueAt(upload.received, content)
            } catch (_: IOException) {
                false
            }
            if (!kept) {
                uploads.remove(number)
                upload.file.delete()
                tell(Tell.Reply(number, error = "Não deu para guardar o arquivo no celular. Confira o espaço livre."))
                return
            }
            upload.received += content.size
            if (upload.received < upload.about.size) return tell(Tell.Received(number, upload.received))
            uploads.remove(number)
            finish(number, upload)
        }

        private fun finish(number: Long, upload: Upload) {
            val about = upload.about
            val draft = FileDraft(
                type = when (about.type) {
                    "photo" -> FileType.Photo
                    "gif" -> FileType.Gif
                    else -> FileType.File
                },
                source = upload.file.path,
                width = about.width.coerceIn(0, MAX_SIDE),
                height = about.height.coerceIn(0, MAX_SIDE),
                name = safeFileName(about.name),
            )
            try {
                once(upload.ask.key) {
                    writable(upload.ask.chat)
                    repository.sendFile(upload.ask.chat, draft, upload.ask.text.take(MAX_LEGEND), upload.ask.replyTo)
                }
                tell(Tell.Reply(number))
            } catch (e: ApiException) {
                upload.file.delete()
                tell(Tell.Reply(number, error = e.message))
            }
        }
    }

    private class Upload(val ask: Ask, val about: AskFile, val file: LocalFile) {
        var received = 0L
    }

    /** O pedido já teve a sua resposta. */
    private class Sent : Exception()

    private fun refusal(text: String) = ApiException(0, "browser", text)

    /** Roda no lugar certo para mexer no estado, e a falha volta para quem pediu. */
    private suspend fun run(block: suspend () -> Unit) = scope.async {
        try {
            block()
            Result.success(Unit)
        } catch (e: IOException) {
            Result.failure(e)
        }
    }.await().getOrThrow()

    private companion object {
        // O primeiro byte do que vai dentro de cada pacote.
        const val TEXT: Byte = 0
        const val BYTES: Byte = 1
        const val MORE: Byte = 2

        /** O servidor aceita 64 KB por vez, já em base64 e com o resto da mensagem em volta. */
        const val PIECE = 44_000
        const val PAUSE = 60L
        const val WINDOW = 60
        const val MAX_WINDOW = 3_000
        const val MAX_WORDS = 4_000
        const val MAX_LEGEND = 1_000
        const val MAX_FOUND = 50
        const val MAX_FOUND_IN_CHAT = 200
        const val MAX_SHARED = 30
        const val MAX_UPLOADS = 4
        const val MAX_PAST = 300
        const val MAX_SIDE = 20_000

        fun bytesOf(number: Long, count: Int) = ByteArray(count) { (number shr (8 * (count - 1 - it))).toByte() }

        fun numberIn(packet: ByteArray) = (1..4).fold(0L) { all, at -> all shl 8 or (packet[at].toLong() and 0xff) }
    }
}
