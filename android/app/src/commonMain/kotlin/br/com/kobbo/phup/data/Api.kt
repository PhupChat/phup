package br.com.kobbo.phup.data

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class LoginDto(val token: String, val deviceId: String, val user: UserDto)

/** Um item cifrado da fila: convite para um grupo novo (`welcome`) ou mensagem (`message`). */
@Serializable
class EnvelopeDto(
    val id: Long,
    val chatId: String,
    val senderId: String,
    val clientId: String,
    val kind: String,
    val generation: Int,
    val payload: Base64Bytes,
    val sentAt: Long,
)

@Serializable
data class ChatDto(
    val id: String,
    val group: Boolean,
    /** Todas as pessoas, inclusive a dona desta conta. */
    val members: List<MemberDto>,
    val lastId: Long,
    val generation: Int,
    val ready: Boolean,
    /** Até onde todas as outras pessoas já receberam e leram. */
    val peerDeliveredId: Long,
    val peerReadId: Long,
)

@Serializable
data class PrivacyDto(val readReceipts: Boolean)

/** Até onde uma mensagem chegou para uma pessoa. */
@Serializable
data class ReachDto(
    val userId: String,
    val delivered: Boolean,
    val deliveredAt: Long? = null,
    val read: Boolean,
    val readAt: Long? = null,
)

@Serializable
class PackageDto(val userId: String, val keyPackage: Base64Bytes)

@Serializable
class ClaimDto(val generation: Int, val members: List<PackageDto>)

@Serializable
class BackupInfoDto(val size: Int, val savedAt: Long)

@Serializable
class PositionDto(val id: String, val chatId: String, val payload: Base64Bytes)

@Serializable
private class PositionBody(val payload: Base64Bytes, val seconds: Long)

@Serializable
class GifKeyDto(val url: String, val key: String)

@Serializable
class SentDto(val id: Long, val sentAt: Long)

@Serializable
sealed interface EventDto {
    @Serializable
    @SerialName("envelope")
    class Envelope(val envelope: EnvelopeDto) : EventDto

    @Serializable
    @SerialName("receipt")
    data class Receipt(val chatId: String, val deliveredId: Long, val readId: Long) : EventDto

    @Serializable
    @SerialName("typing")
    data class Typing(val chatId: String, val userId: String) : EventDto

    /** Alguém que mostra onde está se moveu. */
    @Serializable
    @SerialName("position")
    class Position(val id: String, val chatId: String, val payload: Base64Bytes) : EventDto

    /** Alguém entrou, saiu ou passou a administrar o grupo. */
    @Serializable
    @SerialName("members")
    data class Members(val chatId: String) : EventDto

    /** Mudou algo na idade, no guardião ou nos pedidos que ele aprova. */
    @Serializable
    @SerialName("guardian")
    data object Guardian : EventDto

    /** Uma página do Phup no navegador, ligada a este aparelho, abriu ou fechou. */
    @Serializable
    @SerialName("browser")
    data class Browser(val id: String, val online: Boolean) : EventDto

    @Serializable
    @SerialName("browser_data")
    class BrowserData(val id: String, val payload: Base64Bytes) : EventDto
}

/** Um agente de IA pronto. */
@Serializable
data class AgentDto(val kind: String, val name: String, val description: String)

/** O agente de um grupo. */
@Serializable
data class AgentStatusDto(
    val userId: String,
    val description: String,
    /** Dá para ligar o Google Agenda. */
    val calendar: Boolean,
    /** De quem são as agendas já ligadas. */
    val calendars: List<CalendarOwnerDto> = emptyList(),
    /** O que ele vai lembrar ao grupo, do mais próximo ao mais distante. */
    val reminders: List<ReminderDto> = emptyList(),
)

@Serializable
data class ReminderDto(val id: Long, val at: Long, val text: String)

@Serializable
data class CalendarOwnerDto(val id: String, val name: String? = null)

/** Chamadas de uma conta já conectada. */
interface ChatApi {
    suspend fun remainingKeys(): Int
    suspend fun registerPush(address: PushAddress)
    suspend fun uploadKeys(keyPackages: List<ByteArray>, lastResort: ByteArray)
    suspend fun chats(): List<ChatDto>
    suspend fun createChat(username: String): ChatDto
    suspend fun claim(chatId: String): ClaimDto

    /** Repetir com o mesmo [id] não cria outro grupo. */
    suspend fun createGroup(id: String, usernames: List<String>): ChatDto
    suspend fun addMembers(chatId: String, usernames: List<String>): ChatDto
    suspend fun removeMember(chatId: String, userId: String)
    suspend fun makeAdmin(chatId: String, userId: String)

    /** Os agentes de IA que dá para colocar em um grupo. Vazio se o servidor não os oferece. */
    suspend fun agents(): List<AgentDto>
    suspend fun addAgent(chatId: String, kind: String): ChatDto

    /** `null` se o grupo não tem agente. */
    suspend fun agent(chatId: String): AgentStatusDto?

    /** O endereço do Google que começa a ligação da agenda. */
    suspend fun calendarLink(chatId: String): String

    /** Termina a ligação e devolve o id do grupo. */
    suspend fun connectCalendar(ticket: String): String
    suspend fun disconnectCalendar(chatId: String)
    suspend fun openGroup(chatId: String, group: Candidate)
    suspend fun envelopes(chatId: String, after: Long): List<EnvelopeDto>
    /** Com [silent], o servidor não acorda o aparelho de quem recebe. Com [call], ele faz um iPhone fechado tocar. */
    suspend fun send(chatId: String, clientId: String, generation: Int, payload: ByteArray, silent: Boolean, call: Boolean = false): SentDto
    suspend fun uploadFile(chatId: String, fileId: String, data: ByteArray)
    suspend fun downloadFile(chatId: String, fileId: String): ByteArray
    suspend fun deleteFile(chatId: String, fileId: String)

    /** Só a última posição fica no servidor, por [seconds]. */
    suspend fun updatePosition(chatId: String, id: String, payload: ByteArray, seconds: Long)
    suspend fun positions(): List<PositionDto>

    /** `null` se a busca de GIFs não está ligada. */
    suspend fun gifKey(): GifKeyDto?
    suspend fun receipt(chatId: String, messageId: Long, read: Boolean)
    suspend fun reach(chatId: String, messageId: Long): List<ReachDto>

    /** `null` se o servidor é de antes desta escolha. */
    suspend fun privacy(): PrivacyDto?
    suspend fun savePrivacy(privacy: PrivacyDto)

    suspend fun uploadMoment(id: String, data: ByteArray)

    /** `null` se já venceu ou foi apagado. */
    suspend fun downloadMoment(id: String): ByteArray?
    suspend fun deleteMoment(id: String)

    /** `null` se a conta não tem backup. */
    suspend fun backupInfo(): BackupInfoDto?
    suspend fun saveBackup(data: ByteArray): BackupInfoDto
    suspend fun loadBackup(): ByteArray?
    suspend fun deleteBackup()
    suspend fun relay(): RelayDto

    /** Quem eu bloqueei. */
    suspend fun blocks(): List<UserDto>
    suspend fun block(userId: String)
    suspend fun unblock(userId: String)
    suspend fun report(report: ReportBody)

    /** Fica conectado até a conexão cair. Os eventos esperam [onOpen] terminar e chegam um por vez. */
    suspend fun listen(onOpen: suspend () -> Unit, onEvent: suspend (EventDto) -> Unit)
    fun sendTyping(chatId: String)
}

const val PAGE_SIZE = 50

/** Versão dos termos que a tela de entrada pede para aceitar. */
private const val TERMS = "2026-12-28"

@Serializable
private class ErrorBody(val code: String, val message: String)

@Serializable
private class CodeBody(val email: String)

@Serializable
private class VerifyBody(val email: String, val code: String, val device: String, val terms: String)

@Serializable
class ReportBody(val userId: String, val chatId: String, val reason: ReportReason, val details: String, val messages: List<ReportedMessage>)

@Serializable
class ReportedMessage(val text: String, val sentAt: Long)

@Serializable
private class DocumentBody(val front: Base64Bytes, val selfie: Base64Bytes, val back: Base64Bytes? = null)

@Serializable
private class WardBody(val code: String, val responsible: Boolean)

@Serializable
private class DecisionBody(val approved: Boolean)

@Serializable
private class ProfileBody(val name: String, val username: String)

@Serializable
private class ChatBody(val username: String)

@Serializable
private class AgentBody(val kind: String)

@Serializable
private class TicketBody(val ticket: String)

@Serializable
private class LinkDto(val url: String)

@Serializable
private class ConnectedDto(val chatId: String)

@Serializable
private class MembersBody(val usernames: List<String>)

@Serializable
private class MessageBody(val clientId: String, val generation: Int, val payload: Base64Bytes, val silent: Boolean, val call: Boolean = false)

@Serializable
private class GroupBody(val clientId: String, val generation: Int, val welcome: Base64Bytes)

@Serializable
private class KeysBody(val keyPackages: List<Base64Bytes>, val lastResort: Base64Bytes)

/** Onde avisar este aparelho. Sem [service], é um endereço do Firebase. */
@Serializable
data class PushAddress(val token: String, val service: String? = null)

@Serializable
private class RemainingDto(val remaining: Int)

@Serializable
private class ReceiptBody(val messageId: Long, val read: Boolean)

@Serializable
private class TypingCommand(val type: String, val chatId: String)

@Serializable
private class SendCommand(
    val type: String,
    val requestId: Long,
    val chatId: String,
    val clientId: String,
    val generation: Int,
    val payload: Base64Bytes,
    val silent: Boolean,
    val call: Boolean = false,
)

@Serializable
private class BrowserCommand(val type: String, val id: String, val payload: Base64Bytes)

@Serializable
private class LinkBody(val payload: Base64Bytes)

/** Com [id], o servidor aceitou; sem ele, recusou. */
@Serializable
private class SendReply(
    val requestId: Long,
    val id: Long? = null,
    val sentAt: Long = 0,
    val status: Int = 500,
    val code: String = "",
    val message: String = "",
)

private class SocketClosed : IOException()

class HttpApi(private val baseUrl: String, private val http: Http, private val token: String? = null) : ChatApi, GuardianApi, BrowserApi {

    /** Só enquanto a conexão está aberta. */
    @Volatile
    private var socket: Socket? = null

    /** Envios pela conexão aberta que esperam resposta. */
    private val waiting = MutableStateFlow(emptyMap<Long, CompletableDeferred<SentDto>>())
    private val nextRequest = MutableStateFlow(1L)

    fun withToken(token: String) = HttpApi(baseUrl, http, token)

    suspend fun requestCode(email: String) {
        call("POST", "/auth/code", encode(CodeBody(email)))
    }

    suspend fun verify(email: String, code: String, device: String): LoginDto =
        decode(call("POST", "/auth/verify", encode(VerifyBody(email, code, device, TERMS))))

    suspend fun updateProfile(name: String, username: String): UserDto =
        decode(call("PUT", "/me", encode(ProfileBody(name, username))))

    suspend fun logout() {
        call("POST", "/auth/logout", "{}")
    }

    suspend fun deleteAccount() {
        call("DELETE", "/account")
    }

    override suspend fun blocks(): List<UserDto> = decode(call("GET", "/blocks"))

    override suspend fun block(userId: String) {
        call("PUT", "/blocks/$userId", "{}")
    }

    override suspend fun unblock(userId: String) {
        call("DELETE", "/blocks/$userId")
    }

    override suspend fun report(report: ReportBody) {
        call("POST", "/reports", encode(report))
    }

    override suspend fun chats(): List<ChatDto> = decode(call("GET", "/chats?groups=true"))

    override suspend fun createChat(username: String): ChatDto = decode(call("POST", "/chats", encode(ChatBody(username))))

    override suspend fun remainingKeys(): Int = decode<RemainingDto>(call("GET", "/keys")).remaining

    override suspend fun registerPush(address: PushAddress) {
        call("PUT", "/push", encode(address))
    }

    override suspend fun uploadKeys(keyPackages: List<ByteArray>, lastResort: ByteArray) {
        call("PUT", "/keys", encode(KeysBody(keyPackages, lastResort)))
    }

    override suspend fun claim(chatId: String): ClaimDto = decode(call("POST", "/chats/$chatId/claim", "{}"))

    override suspend fun createGroup(id: String, usernames: List<String>): ChatDto =
        decode(call("PUT", "/groups/$id", encode(MembersBody(usernames))))

    override suspend fun addMembers(chatId: String, usernames: List<String>): ChatDto =
        decode(call("POST", "/groups/$chatId/members", encode(MembersBody(usernames))))

    override suspend fun removeMember(chatId: String, userId: String) {
        call("DELETE", "/groups/$chatId/members/$userId")
    }

    override suspend fun makeAdmin(chatId: String, userId: String) {
        call("PUT", "/groups/$chatId/members/$userId/admin", "{}")
    }

    // Um servidor anterior aos agentes responde que o endereço não existe.
    override suspend fun agents(): List<AgentDto> = orNull { decode<List<AgentDto>>(call("GET", "/agents")) }.orEmpty()

    override suspend fun addAgent(chatId: String, kind: String): ChatDto =
        decode(call("PUT", "/groups/$chatId/agent", encode(AgentBody(kind))))

    override suspend fun agent(chatId: String): AgentStatusDto? = orNull { decode(call("GET", "/groups/$chatId/agent")) }

    override suspend fun calendarLink(chatId: String): String =
        decode<LinkDto>(call("POST", "/groups/$chatId/agent/calendar", "{}")).url

    override suspend fun connectCalendar(ticket: String): String =
        decode<ConnectedDto>(call("POST", "/calendar", encode(TicketBody(ticket)))).chatId

    override suspend fun disconnectCalendar(chatId: String) {
        call("DELETE", "/groups/$chatId/agent/calendar")
    }

    override suspend fun openGroup(chatId: String, group: Candidate) {
        call("POST", "/chats/$chatId/group", encode(GroupBody(group.clientId, group.generation, group.welcome)))
    }

    override suspend fun envelopes(chatId: String, after: Long): List<EnvelopeDto> =
        decode(call("GET", "/chats/$chatId/messages?after=$after"))

    /**
     * Vai pela conexão que já está aberta: um pedido HTTP depois de um tempo parado precisa refazer a
     * conexão segura, o que passa de um segundo em redes lentas. Sem resposta, repete por HTTP; o
     * id é o mesmo, então a mensagem não duplica.
     */
    override suspend fun send(chatId: String, clientId: String, generation: Int, payload: ByteArray, silent: Boolean, call: Boolean): SentDto =
        sendBySocket(SendCommand("send", nextRequest.getAndUpdate { it + 1 }, chatId, clientId, generation, payload, silent, call))
            ?: sendByHttp(chatId, MessageBody(clientId, generation, payload, silent, call))

    private suspend fun sendBySocket(command: SendCommand): SentDto? {
        val open = socket ?: return null
        val answer = CompletableDeferred<SentDto>()
        waiting.update { it + (command.requestId to answer) }
        return try {
            if (open.send(encode(command))) withTimeoutOrNull(SOCKET_WAIT) { answer.await() } else null
        } catch (_: SocketClosed) {
            null
        } finally {
            waiting.update { it - command.requestId }
        }
    }

    /** `true` se era a resposta de um envio. Ela não pode esperar na fila dos eventos, que fazem pedidos. */
    private fun answer(text: String): Boolean {
        if (!text.startsWith("{\"type\":\"sent\"") && !text.startsWith("{\"type\":\"refused\"")) return false
        val reply = try {
            ApiJson.decodeFromString<SendReply>(text)
        } catch (_: IllegalArgumentException) {
            return true
        }
        val request = waiting.value[reply.requestId] ?: return true
        if (reply.id != null) {
            request.complete(SentDto(reply.id, reply.sentAt))
        } else {
            request.completeExceptionally(ApiException(reply.status, reply.code, reply.message))
        }
        return true
    }

    private suspend fun sendByHttp(chatId: String, message: MessageBody): SentDto =
        decode(call("POST", "/chats/$chatId/messages", encode(message)))

    override suspend fun uploadFile(chatId: String, fileId: String, data: ByteArray) {
        file("PUT", "/chats/$chatId/files/$fileId", data)
    }

    override suspend fun downloadFile(chatId: String, fileId: String): ByteArray =
        file("GET", "/chats/$chatId/files/$fileId")

    override suspend fun deleteFile(chatId: String, fileId: String) {
        call("DELETE", "/chats/$chatId/files/$fileId")
    }

    override suspend fun updatePosition(chatId: String, id: String, payload: ByteArray, seconds: Long) {
        call("PUT", "/chats/$chatId/positions/$id", encode(PositionBody(payload, seconds)))
    }

    override suspend fun positions(): List<PositionDto> = decode(call("GET", "/positions"))

    override suspend fun gifKey(): GifKeyDto? = orNull { decode(call("GET", "/gifs")) }

    override suspend fun receipt(chatId: String, messageId: Long, read: Boolean) {
        call("POST", "/chats/$chatId/receipt", encode(ReceiptBody(messageId, read)))
    }

    override suspend fun reach(chatId: String, messageId: Long): List<ReachDto> =
        decode(call("GET", "/chats/$chatId/receipts/$messageId"))

    override suspend fun privacy(): PrivacyDto? = orNull { decode(call("GET", "/privacy")) }

    override suspend fun savePrivacy(privacy: PrivacyDto) {
        call("PUT", "/privacy", encode(privacy))
    }

    override suspend fun uploadMoment(id: String, data: ByteArray) {
        file("PUT", "/moments/$id", data)
    }

    override suspend fun downloadMoment(id: String): ByteArray? = orNull { file("GET", "/moments/$id") }

    override suspend fun deleteMoment(id: String) {
        call("DELETE", "/moments/$id")
    }

    override suspend fun backupInfo(): BackupInfoDto? = orNull { decode(call("GET", "/backup/info")) }

    override suspend fun saveBackup(data: ByteArray): BackupInfoDto =
        decode(file("PUT", "/backup", data).decodeToString())

    override suspend fun loadBackup(): ByteArray? = orNull { file("GET", "/backup") }

    override suspend fun deleteBackup() {
        call("DELETE", "/backup")
    }

    override suspend fun relay(): RelayDto = decode(call("GET", "/calls/relay"))

    override suspend fun guardian(): GuardianStatusDto = decode(call("GET", "/guardian"))

    /** A leitura demora, então espera tanto quanto um arquivo. */
    override suspend fun sendDocument(front: ByteArray, back: ByteArray?, selfie: ByteArray) {
        execute("POST", "/age", encode(DocumentBody(front, selfie, back)).encodeToByteArray(), JSON, slow = true)
    }

    override suspend fun guardianCode(): GuardianCodeDto = decode(call("POST", "/guardian/code", "{}"))

    override suspend fun leaveGuardian() {
        call("DELETE", "/guardian")
    }

    override suspend fun wards(): List<WardDto> = decode(call("GET", "/wards"))

    override suspend fun addWard(code: String) {
        call("POST", "/wards", encode(WardBody(code, responsible = true)))
    }

    override suspend fun removeWard(id: String) {
        call("DELETE", "/wards/$id")
    }

    override suspend fun approvals(wardId: String): List<ApprovalDto> = decode(call("GET", "/wards/$wardId"))

    override suspend fun decide(wardId: String, approvalId: String, approved: Boolean) {
        call("PUT", "/wards/$wardId/approvals/$approvalId", encode(DecisionBody(approved)))
    }

    // Um servidor anterior ao navegador responde que o endereço não existe.
    override suspend fun browsers(): List<BrowserDto> = orNull { decode<List<BrowserDto>>(call("GET", "/browsers")) }.orEmpty()

    override suspend fun linkBrowser(id: String, payload: ByteArray) {
        call("PUT", "/browsers/$id", encode(LinkBody(payload)))
    }

    override suspend fun unlinkBrowser(id: String) {
        call("DELETE", "/browsers/$id")
    }

    override fun tellBrowser(id: String, payload: ByteArray): Boolean =
        socket?.send(encode(BrowserCommand("browser", id, payload))) ?: false

    private inline fun <T> orNull(block: () -> T): T? = try {
        block()
    } catch (e: ApiException) {
        if (e.status == 404) null else throw e
    }

    override suspend fun listen(onOpen: suspend () -> Unit, onEvent: suspend (EventDto) -> Unit) {
        val frames = Channel<String?>(Channel.UNLIMITED) // null avisa que a conexão abriu
        val listener = object : SocketListener {
            override fun onOpen(socket: Socket) {
                this@HttpApi.socket = socket
                frames.trySend(null)
            }

            override fun onMessage(text: String) {
                if (!answer(text)) frames.trySend(text)
            }

            override fun onClosed(status: Int?, cause: Throwable?) {
                closed()
                frames.close(
                    when {
                        status == 401 -> ApiException(401, "unauthorized", "Sua sessão terminou.")
                        cause != null -> IOException(cause)
                        else -> null
                    },
                )
            }
        }
        val opened = http.open("$baseUrl/v1/ws", headers, listener)
        try {
            for (frame in frames) {
                if (frame == null) {
                    onOpen()
                } else {
                    val event = try {
                        ApiJson.decodeFromString<EventDto>(frame)
                    } catch (_: IllegalArgumentException) {
                        continue // evento de uma versão mais nova do servidor
                    }
                    onEvent(event)
                }
            }
        } finally {
            closed()
            opened.close()
        }
    }

    private fun closed() {
        socket = null
        waiting.value.values.forEach { it.completeExceptionally(SocketClosed()) }
    }

    override fun sendTyping(chatId: String) {
        socket?.send(encode(TypingCommand("typing", chatId)))
    }

    private val headers = if (token != null) mapOf("Authorization" to "Bearer $token") else emptyMap()

    private suspend fun call(method: String, path: String, body: String? = null): String =
        execute(method, path, body?.encodeToByteArray(), JSON).decodeToString()

    /** Fotos e áudios levam mais tempo que o resto em redes lentas. */
    private suspend fun file(method: String, path: String, data: ByteArray? = null): ByteArray =
        execute(method, path, data, "application/octet-stream", slow = true)

    private suspend fun execute(method: String, path: String, body: ByteArray?, type: String, slow: Boolean = false): ByteArray {
        val sent = if (body != null) headers + ("Content-Type" to type) else headers
        val reply = http.execute(method, "$baseUrl/v1$path", sent, body, slow)
        if (reply.status !in 200..299) throw apiException(reply.status, reply.body.decodeToString())
        return reply.body
    }

    private fun apiException(status: Int, body: String): ApiException {
        val error = runCatching { ApiJson.decodeFromString<ErrorBody>(body) }.getOrNull()
        return ApiException(status, error?.code.orEmpty(), error?.message ?: "O servidor não respondeu direito. Tente de novo.")
    }

    private inline fun <reified T> encode(value: T) = ApiJson.encodeToString(value)

    private inline fun <reified T> decode(text: String): T = try {
        ApiJson.decodeFromString(text)
    } catch (e: IllegalArgumentException) { // JSON ou base64 inválido
        throw IOException(e)
    }

    companion object {
        private const val SOCKET_WAIT = 4_000L
        private const val JSON = "application/json"
    }
}
