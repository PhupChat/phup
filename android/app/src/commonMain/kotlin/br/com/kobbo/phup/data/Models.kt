package br.com.kobbo.phup.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.jetbrains.compose.resources.DrawableResource

data class Contact(
    val id: String,
    val name: String,
    /** Sem imagem, o app mostra as iniciais. */
    val avatar: DrawableResource?,
    val isGroup: Boolean = false,
    val username: String? = null,
    /** A conversa da pessoa com ela mesma. */
    val isSelf: Boolean = false,
    /** Caminho da foto neste aparelho. */
    val photo: String? = null,
    /** Eu bloqueei. Só em conversas a dois. */
    val blocked: Boolean = false,
    /** A pessoa excluiu a conta. */
    val gone: Boolean = false,
    /** O contato da agenda do celular a que esta pessoa foi vinculada. Com ele, [name] é o nome da agenda. */
    val phone: PhoneContact? = null,
    /** O nome que a própria pessoa escolheu no Phup. */
    val ownName: String? = null,
) {
    /** Acha tanto pelo nome da agenda quanto pelo do Phup. */
    fun matches(query: String) = listOfNotNull(name, ownName, username?.let { "@$it" }).any { it.contains(query.trim(), ignoreCase = true) }

    /** Dá para mandar mensagem e ligar. */
    val reachable get() = !blocked && !gone
}

@Serializable
enum class ReportReason(val label: String) {
    @SerialName("spam")
    Spam("Spam ou golpe"),

    @SerialName("harassment")
    Harassment("Assédio ou ofensa"),

    @SerialName("violence")
    Violence("Ameaça ou violência"),

    @SerialName("sexual")
    Sexual("Conteúdo sexual que não pedi"),

    @SerialName("child_safety")
    ChildSafety("Risco a criança ou adolescente"),

    @SerialName("impersonation")
    Impersonation("Finge ser outra pessoa"),

    @SerialName("other")
    Other("Outro motivo"),
}

class ReportDraft(
    val chatId: String,
    /** Quem é denunciado. Sem ele, quem escreveu a mensagem ou a outra pessoa da conversa. */
    val userId: String?,
    val messageId: String?,
    val reason: ReportReason,
    val details: String,
    /** Mostrar as últimas mensagens da pessoa. */
    val recent: Boolean,
)

sealed interface Content {
    data class Text(val text: String, val link: LinkPreview? = null, val styles: List<StoredStyle> = emptyList()) : Content
    data class Notice(
        val text: String,
        /** Fala de um lugar do grupo. */
        val aboutSpot: Boolean = false,
    ) : Content

    /** Alguém chegou a um lugar do grupo ou saiu dele. */
    data class Pass(
        val who: String,
        val spot: String,
        val arrived: Boolean,
        val time: String,
        val mine: Boolean = false,
        /** O servidor recusou: o grupo não ficou sabendo. */
        val failed: Boolean = false,
    ) : Content {
        val text get() = "$who ${if (arrived) "chegou em" else "saiu de"} $spot" + if (failed) " (o grupo não foi avisado)" else ""
    }
    data object Unreadable : Content

    /** Quem enviou apagou para todos. */
    data object Erased : Content
    data class Audio(val durationMs: Long, val waveform: List<Int>, val file: MediaFile) : Content
    data class Photo(val caption: String, val aspect: Float, val file: MediaFile) : Content
    data class Video(
        val caption: String,
        val aspect: Float,
        val durationMs: Long,
        val size: Long,
        /** Caminho da miniatura, que chega antes do vídeo. */
        val poster: String?,
        val file: MediaFile,
        /** Quanto já subiu ou desceu, de 0 a 1. */
        val progress: Float?,
    ) : Content
    data class Call(val outgoing: Boolean, val outcome: CallOutcome, val durationMs: Long, val video: Boolean = false) : Content

    /** [progress] vai de 0 a 1 enquanto um arquivo grande sobe ou desce. */
    data class File(val name: String, val size: Long, val file: MediaFile, val progress: Float? = null) : Content

    data class Sticker(val file: MediaFile) : Content
    data class Gif(val file: MediaFile, val aspect: Float) : Content
    data class Person(val contact: SharedContact) : Content

    /** Com [until], ela se atualiza até essa hora, a não ser que a pessoa pare antes. */
    data class Location(
        val place: Place,
        val until: Long = 0,
        val ended: Boolean = false,
        /** Como se chama um lugar parado, e o endereço dele. */
        val name: String = "",
        val address: String = "",
    ) : Content {
        val shared get() = until > 0
        fun isLive(now: Long) = shared && !ended && until > now
    }
}

/** Onde está o arquivo de uma foto ou áudio. */
sealed interface MediaFile {
    data class Ready(val path: String) : MediaFile
    data object Loading : MediaFile

    /** Um GIF da busca, que cada aparelho carrega do lugar de origem. */
    data class Remote(val url: String) : MediaFile

    /** Grande demais para baixar sem perguntar. */
    data object Waiting : MediaFile

    /** Venceu no servidor ou chegou estragado. */
    data object Gone : MediaFile
    data class Demo(val image: DrawableResource? = null) : MediaFile
}

enum class FileType { Photo, Audio, File, Sticker, Gif, Video }

/** Um arquivo pronto para enviar. Quem recebe passa a ser dono do que está no caminho [source]. */
class FileDraft(
    val type: FileType,
    val source: String,
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Long = 0,
    /** Volume ao longo do áudio, de 0 a 100. */
    val waveform: List<Int> = emptyList(),
    /** Só em arquivos. */
    val name: String = "",
    /** Um quadro do vídeo, em JPEG, com até [MAX_LINK_PICTURE] bytes. */
    val poster: ByteArray? = null,
)

fun formatDuration(millis: Long): String = "${millis / 60_000}:${(millis / 1_000 % 60).toString().padStart(2, '0')}"

enum class Delivery { Pending, Failed, Sent, Delivered, Read }

/** Até onde uma mensagem minha chegou para uma pessoa. As horas faltam nas mensagens antigas. */
data class Reach(val contact: Contact, val delivery: Delivery, val deliveredAt: Long? = null, val readAt: Long? = null)

data class Profile(val name: String, val username: String?, val avatar: DrawableResource? = null, val photo: String? = null)

data class Message(
    val id: String,
    val content: Content,
    val time: String,
    val mine: Boolean = false,
    val delivery: Delivery = Delivery.Delivered,
    /** Nome de quem escreveu, só em grupos. */
    val author: String? = null,
    val replyTo: Reply? = null,
    val reactions: List<Reaction> = emptyList(),
    val day: String = "Hoje",
    val sentAt: Long = 0,
    /** Veio de outra conversa. De qual, ninguém fica sabendo. */
    val forwarded: Boolean = false,
    /** O texto mudou depois do envio. */
    val edited: Boolean = false,
    /** Respostas prontas para esta pessoa, enquanto a pergunta está aberta. */
    val suggestions: List<String> = emptyList(),
    /** Quem escreveu, só em grupos. Dois participantes podem ter o mesmo nome. */
    val authorId: String? = null,
    /** Caminho da foto de quem escreveu, só em grupos. */
    val authorPhoto: String? = null,
) {
    /** O que dá para corrigir: o texto ou a legenda de uma foto ou de um vídeo. */
    val editableText
        get() = when (content) {
            is Content.Text -> content.text
            is Content.Photo -> content.caption
            is Content.Video -> content.caption
            else -> ""
        }

    /** O servidor sabe a quem ela chegou. */
    val canShowReach get() = mine && delivery >= Delivery.Sent && content !is Content.Erased

    fun canEdit(now: Long) = mine && !forwarded && delivery != Delivery.Failed && editableText.isNotBlank() && now - sentAt < EDIT_WINDOW

    /** Continua a fala de quem escreveu a [previous]: nem o nome nem a foto se repetem. */
    fun follows(previous: Message?) = previous != null && previous.mine == mine && previous.author == author && previous.authorId == authorId &&
        previous.day == day && previous.content !is Content.Notice && previous.content !is Content.Pass && previous.content !is Content.Call

    /** Um arquivo que não está neste aparelho não tem como seguir, e a localização em tempo real é só para quem a recebeu. */
    val canForward
        get() = when (content) {
            is Content.Text, is Content.Person -> true
            is Content.Photo -> content.file is MediaFile.Ready
            is Content.Audio -> content.file is MediaFile.Ready
            is Content.Video -> content.file is MediaFile.Ready
            is Content.File -> content.file is MediaFile.Ready
            is Content.Sticker -> content.file is MediaFile.Ready
            is Content.Gif -> content.file is MediaFile.Ready || content.file is MediaFile.Remote
            is Content.Location -> !content.shared
            is Content.Notice, is Content.Pass, is Content.Unreadable, is Content.Erased, is Content.Call -> false
        }
}

/** Por quanto tempo dá para corrigir uma mensagem. Depois disso, ninguém reescreve a conversa. */
const val EDIT_WINDOW = 15 * 60_000L

/** Para quantas conversas uma mensagem vai de uma vez. O limite atrapalha correntes e golpes. */
const val MAX_FORWARDS = 5

data class Reply(
    val author: String,
    val text: String,
    /** Mensagem citada, quando ela está nesta conversa. */
    val id: String? = null,
)

data class Reaction(val emoji: String, val name: String, val mine: Boolean)

data class ScheduledMessage(val id: String, val text: String, val sendAt: Long)

data class GroupMember(val id: String, val name: String, val username: String?, val admin: Boolean, val isMe: Boolean, val photo: String?, val isAgent: Boolean = false)

data class GroupInfo(
    /** Quem participa agora, com quem administra primeiro. */
    val members: List<GroupMember>,
    val iAmAdmin: Boolean,
    val left: Boolean,
    val spots: List<Spot> = emptyList(),
) {
    /** O agente de IA do grupo, que lê a conversa no servidor. */
    val agent get() = members.find { it.isAgent }
    val people get() = members.count { !it.isAgent }
}

data class Chat(
    val contact: Contact,
    val messages: List<Message>,
    val listTime: String,
    val unread: Int = 0,
    /** Id da mensagem não lida mais antiga. */
    val firstUnread: String? = null,
    /** A pessoa pediu para vê-la como não lida, mesmo sem mensagem nova. */
    val markedUnread: Boolean = false,
    /** Só em grupos de verdade; os da demonstração não têm participantes. */
    val group: GroupInfo? = null,
    val pinned: Boolean = false,
    val favorite: Boolean = false,
    val alerts: ChatAlerts = ChatAlerts(),
) {
    val isUnread get() = unread > 0 || markedUnread

    val preview: String
        get() {
            val last = messages.lastOrNull() ?: return ""
            val body = last.content.summary()
            return if (last.author != null) "${last.author.substringBefore(' ')}: $body" else body
        }
}

fun Content.summary(): String = when (this) {
    is Content.Text -> text
    is Content.Notice -> text
    is Content.Pass -> "$text às $time"
    is Content.Unreadable -> "Não foi possível abrir esta mensagem"
    is Content.Erased -> "Mensagem apagada"
    is Content.Audio -> "Áudio, ${formatDuration(durationMs)}"
    is Content.Photo -> caption.ifBlank { "Foto" }
    is Content.Video -> caption.ifBlank { "Vídeo" }
    is Content.File -> name
    is Content.Sticker -> "Sticker"
    is Content.Gif -> "GIF"
    is Content.Person -> "Contato: ${contact.name}"
    is Content.Location -> if (shared) "Localização em tempo real" else if (name.isNotEmpty()) "Localização: $name" else "Localização"
    is Content.Call -> "Chamada de ${if (video) "vídeo" else "voz"}" + when (outcome) {
        CallOutcome.Answered -> ", ${formatDuration(durationMs)}"
        CallOutcome.Missed -> if (outgoing) " sem resposta" else " perdida"
        CallOutcome.Declined -> " recusada"
        CallOutcome.Busy -> ": ocupado"
        CallOutcome.Failed -> " não completada"
    }
}

/** Como uma chamada acabou, para quem ligou e para quem recebeu. */
enum class CallOutcome { Answered, Missed, Declined, Busy, Failed }

enum class CallDirection(val label: String) {
    Incoming("Recebida"),
    Outgoing("Feita"),
    Missed("Perdida"),
}

data class Call(
    val contact: Contact,
    val direction: CallDirection,
    val time: String,
    val video: Boolean = false,
)

data class Moment(
    val id: String,
    val photo: MediaFile,
    val caption: String,
    val createdAt: Long,
    val seen: Boolean = false,
    // Só nos meus.
    val viewers: List<Contact> = emptyList(),
    val sending: Boolean = false,
    val failed: Boolean = false,
)

/** Os momentos de uma pessoa, do mais antigo para o mais novo. */
data class MomentGroup(val contact: Contact, val moments: List<Moment>, val mine: Boolean = false) {
    val allSeen get() = mine || moments.all { it.seen }
}

data class AudienceMember(val contact: Contact, val included: Boolean)
