package br.com.kobbo.phup.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.encodeToJsonElement

// O que o celular e a página dizem um ao outro. O outro lado está em server/browser/src/lib/protocol.ts.
// Os dois podem estar em versões diferentes: campos novos precisam de um valor padrão.

/** Um pedido da página. */
@Serializable
internal class Ask(
    val id: Long,
    val action: String,
    val chat: String = "",
    val message: String = "",
    val text: String = "",
    val replyTo: String? = null,
    val everyone: Boolean = false,
    val to: List<String> = emptyList(),
    /** Repetir um envio com a mesma chave não manda duas vezes. */
    val key: String = "",
    /** O que ler de uma mensagem: `file`, `poster` ou `link`. Ou o que listar da conversa: veja [sharedIn]. */
    val part: String = "file",
    val offset: Long = 0,
    val file: AskFile? = null,
    /** Ligar ou desligar uma escolha. */
    val on: Boolean = false,
)

@Serializable
internal class AskFile(
    /** `photo`, `gif` ou `file`. */
    val type: String,
    val name: String,
    val size: Long,
    val width: Int = 0,
    val height: Int = 0,
)

@Serializable
internal class BrowserHello(val nonce: Base64Bytes, val name: String = "")

/** O que o celular conta à página. */
@Serializable
internal sealed interface Tell {
    @Serializable
    @SerialName("me")
    data class Me(val name: String, val username: String?, val photo: String?) : Tell

    @Serializable
    @SerialName("chats")
    class Chats(val list: ListChange) : Tell

    /** Quem está digitando, por conversa. */
    @Serializable
    @SerialName("typing")
    data class Typing(val chats: Map<String, String>) : Tell

    /** As mensagens da conversa aberta na página. */
    @Serializable
    @SerialName("messages")
    class Messages(val chat: String, val list: ListChange, /** Há mais antigas no celular. */ val more: Boolean) : Tell

    /** A resposta de um pedido. Com [error], ele não deu certo. */
    @Serializable
    @SerialName("reply")
    class Reply(val id: Long, val error: String? = null, val value: JsonElement? = null) : Tell

    /** Quanto de um arquivo já chegou ao celular. */
    @Serializable
    @SerialName("received")
    class Received(val id: Long, val size: Long) : Tell
}

/** O que mudou em uma lista: ficam os primeiros [keep], seguidos de [ids]. O conteúdo novo ou alterado vai em [items]. */
@Serializable
internal class ListChange(val keep: Int, val ids: List<String>, val items: Map<String, JsonElement>)

/** Lembra o que a página já tem, para mandar só a diferença. */
internal class ListMirror {
    private var order = emptyList<String>()
    private var items = emptyMap<String, JsonElement>()

    /** `null` se nada mudou. */
    fun update(now: List<Pair<String, JsonElement>>): ListChange? {
        val ids = now.map { it.first }
        val next = now.toMap()
        val changed = next.filter { (id, item) -> items[id] != item }
        val same = order.zip(ids).takeWhile { (old, new) -> old == new }.size
        if (changed.isEmpty() && same == ids.size && same == order.size) return null
        order = ids
        items = next
        return ListChange(same, ids.drop(same), changed)
    }
}

@Serializable
internal class PagePerson(
    val name: String,
    val username: String?,
    val photo: String?,
    val admin: Boolean = false,
    val me: Boolean = false,
    /** Um agente de IA. */
    val agent: Boolean = false,
)

@Serializable
internal class PageChat(
    val name: String,
    val username: String?,
    val photo: String?,
    val group: Boolean,
    val self: Boolean,
    val pinned: Boolean,
    val favorite: Boolean,
    val muted: Boolean,
    /** Uma mensagem nova merece um aviso, pelas escolhas feitas no celular. */
    val alerts: Boolean,
    val hideText: Boolean,
    val unread: Int,
    val firstUnread: String?,
    /** Marcada à mão como não lida, sem mensagem nova. */
    val markedUnread: Boolean = false,
    val preview: String,
    /** A última mensagem é minha. */
    val mine: Boolean,
    val at: Long,
    /** Por que não dá para escrever aqui. */
    val closed: String?,
    /** O nome que a pessoa escolheu, se a lista mostra o da agenda do celular. */
    val ownName: String? = null,
    val people: List<PagePerson> = emptyList(),
)

@Serializable
internal class PageReply(val author: String, val text: String, val id: String?)

@Serializable
internal class PageReaction(val emoji: String, val name: String, val mine: Boolean)

@Serializable
internal class PageFile(
    /** `ready`, `loading`, `waiting`, `gone` ou `remote`. */
    val state: String,
    val url: String? = null,
    val name: String = "",
    val size: Long = 0,
    val aspect: Float = 1f,
    val durationMs: Long = 0,
    val waveform: List<Int> = emptyList(),
    val poster: Boolean = false,
    val progress: Float? = null,
)

@Serializable
internal class PageLink(val url: String, val title: String, val description: String, val picture: Boolean, val aspect: Float)

@Serializable
internal class PagePlace(val latitude: Double, val longitude: Double, val until: Long, val ended: Boolean, val name: String = "", val address: String = "")

@Serializable
internal class PageMessage(
    val kind: String,
    val mine: Boolean,
    /** O que está escrito ou, no que não é texto, um resumo. */
    val text: String,
    val author: String?,
    val at: Long,
    val delivery: String,
    val reply: PageReply? = null,
    val reactions: List<PageReaction> = emptyList(),
    val forwarded: Boolean = false,
    val edited: Boolean = false,
    val editable: Boolean = false,
    val forwardable: Boolean = false,
    val file: PageFile? = null,
    val link: PageLink? = null,
    val place: PagePlace? = null,
    val phones: List<String> = emptyList(),
    val styles: List<StoredStyle> = emptyList(),
    val suggestions: List<String> = emptyList(),
)

/** Até onde uma mensagem chegou para uma pessoa: `sent`, `delivered` ou `read`. */
@Serializable
internal class PageReach(val name: String, val photo: String?, val delivery: String, val deliveredAt: Long?, val readAt: Long?)

internal fun Reach.toPage() = PageReach(contact.name, contact.photo?.let(::photoName), delivery.name.lowercase(), deliveredAt, readAt)

@Serializable
internal class PageFound(val chat: String, val message: String, val excerpt: String, val author: String?, val at: Long)

/** Algo já mandado na conversa. Em [link], o endereço, que pode ser um de vários da mesma mensagem. */
@Serializable
internal class PageSharedItem(val id: String, val message: PageMessage, val link: PageLink? = null)

@Serializable
internal class PageShared(val items: List<PageSharedItem>, /** Há mais antigos no celular. */ val more: Boolean)

/** As fotos e os vídeos, os áudios, os arquivos ou os links da conversa, do mais novo para o mais antigo. */
internal fun Chat.sharedIn(shelf: String): Sequence<PageSharedItem> {
    fun of(wanted: (Content) -> Boolean) =
        messages.asReversed().asSequence().filter { wanted(it.content) }.map { PageSharedItem(it.id, it.toPage()) }
    return when (shelf) {
        "photos" -> of { it is Content.Photo && it.file is MediaFile.Ready || it is Content.Video && it.file is MediaFile.Ready }
        "audios" -> of { it is Content.Audio && it.file is MediaFile.Ready }
        "files" -> of { it is Content.File && it.file != MediaFile.Gone }
        "links" -> sharedLinks().asSequence().map {
            val shown = it.preview
            val link = PageLink(it.url, shown?.title.orEmpty(), shown?.description.orEmpty(), shown?.picture != null, 1f)
            PageSharedItem(it.message.id, it.message.toPage(), link)
        }
        else -> emptySequence()
    }
}

/** Uma foto vai pelo nome do arquivo, que muda junto com ela. A página nunca vê um caminho deste aparelho. */
internal fun photoName(path: String?) = path?.substringAfterLast('/')

internal fun Chat.toPage(settings: AlertSettings, late: Boolean, now: Long) = PageChat(
    name = contact.name,
    username = contact.username,
    photo = photoName(contact.photo),
    group = contact.isGroup,
    self = contact.isSelf,
    pinned = pinned,
    favorite = favorite,
    muted = alerts.isMuted(now),
    alerts = settings.allows(this, now),
    hideText = alerts.hideText,
    unread = unread,
    firstUnread = firstUnread,
    markedUnread = markedUnread,
    preview = preview.take(MAX_PREVIEW),
    mine = messages.lastOrNull()?.mine == true,
    at = messages.lastOrNull()?.sentAt ?: 0,
    closed = when {
        contact.isSelf -> null
        group?.left == true -> "Você não está mais neste grupo."
        contact.gone -> "Esta conta foi excluída."
        contact.blocked -> "Você bloqueou esta pessoa. Desbloqueie no celular para conversar."
        late -> "Confirme a sua idade no celular para voltar a escrever."
        else -> null
    },
    ownName = contact.ownName.takeIf { contact.phone != null && it != contact.name },
    people = group?.members.orEmpty().map { PagePerson(it.name, it.username, photoName(it.photo), it.admin, it.isMe, it.isAgent) },
)

private const val MAX_PREVIEW = 160

internal fun Message.toPage(): PageMessage {
    val content = content
    val file = when (content) {
        is Content.Photo -> content.file.toPage(aspect = content.aspect)
        is Content.Video -> content.file.toPage(
            aspect = content.aspect, durationMs = content.durationMs, size = content.size, poster = content.poster != null, progress = content.progress,
        )
        is Content.Audio -> content.file.toPage(durationMs = content.durationMs, waveform = content.waveform)
        is Content.File -> content.file.toPage(name = content.name, size = content.size, progress = content.progress)
        is Content.Sticker -> content.file.toPage()
        is Content.Gif -> content.file.toPage(aspect = content.aspect)
        else -> null
    }
    return PageMessage(
        kind = when (content) {
            is Content.Text -> "text"
            is Content.Notice, is Content.Pass -> "notice"
            is Content.Unreadable -> "unreadable"
            is Content.Erased -> "erased"
            is Content.Audio -> "audio"
            is Content.Photo -> "photo"
            is Content.Video -> "video"
            is Content.Call -> "call"
            is Content.File -> "file"
            is Content.Sticker -> "sticker"
            is Content.Gif -> "gif"
            is Content.Person -> "person"
            is Content.Location -> "location"
        },
        mine = mine,
        text = when (content) {
            is Content.Photo -> content.caption
            is Content.Video -> content.caption
            is Content.Person -> content.contact.name
            else -> content.summary()
        },
        author = author,
        at = sentAt,
        delivery = delivery.name.lowercase(),
        reply = replyTo?.let { PageReply(it.author, it.text, it.id) },
        reactions = reactions.map { PageReaction(it.emoji, it.name, it.mine) },
        forwarded = forwarded,
        edited = edited,
        editable = canEdit(sentAt),
        forwardable = canForward,
        file = file,
        link = (content as? Content.Text)?.link?.let { PageLink(it.url, it.title, it.description, it.picture != null, aspectOf(it.width, it.height)) },
        place = (content as? Content.Location)?.let { PagePlace(it.place.latitude, it.place.longitude, it.until, it.ended, it.name, it.address) },
        phones = (content as? Content.Person)?.contact?.phones.orEmpty(),
        styles = (content as? Content.Text)?.styles.orEmpty(),
        suggestions = suggestions,
    )
}

private fun MediaFile.toPage(
    name: String = "",
    size: Long = 0,
    aspect: Float = 1f,
    durationMs: Long = 0,
    waveform: List<Int> = emptyList(),
    poster: Boolean = false,
    progress: Float? = null,
) = PageFile(
    state = when (this) {
        is MediaFile.Ready -> "ready"
        MediaFile.Loading -> "loading"
        MediaFile.Waiting -> "waiting"
        is MediaFile.Remote -> "remote"
        MediaFile.Gone, is MediaFile.Demo -> "gone"
    },
    url = (this as? MediaFile.Remote)?.url,
    name = name, size = size, aspect = aspect, durationMs = durationMs, waveform = waveform, poster = poster, progress = progress,
)

/** O arquivo deste aparelho que faz parte da mensagem. O caminho sai do que está guardado, nunca do que a página pediu. */
internal fun Message.pathOf(part: String): String? = when (part) {
    "file" -> when (val content = content) {
        is Content.Photo -> content.file
        is Content.Video -> content.file
        is Content.Audio -> content.file
        is Content.File -> content.file
        is Content.Sticker -> content.file
        is Content.Gif -> content.file
        else -> null
    }.let { (it as? MediaFile.Ready)?.path }
    "poster" -> (content as? Content.Video)?.poster
    "link" -> (content as? Content.Text)?.link?.picture
    else -> null
}

internal inline fun <reified T> json(value: T): JsonElement = ApiJson.encodeToJsonElement(value)
