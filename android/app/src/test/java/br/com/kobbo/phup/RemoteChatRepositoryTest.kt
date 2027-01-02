package br.com.kobbo.phup

import br.com.kobbo.phup.call.CallCenter
import br.com.kobbo.phup.call.CallException
import br.com.kobbo.phup.call.CallLink
import br.com.kobbo.phup.call.CallPeer
import br.com.kobbo.phup.call.CallRoom
import br.com.kobbo.phup.call.CameraEvents
import br.com.kobbo.phup.call.LinkEvents
import br.com.kobbo.phup.call.MAX_WITH_VIDEO
import br.com.kobbo.phup.call.PeerEvents
import br.com.kobbo.phup.call.Phase
import br.com.kobbo.phup.call.status
import br.com.kobbo.phup.data.AgentDto
import br.com.kobbo.phup.data.AgentStatusDto
import br.com.kobbo.phup.data.ApiException
import br.com.kobbo.phup.data.ApiJson
import br.com.kobbo.phup.data.BackupInfoDto
import br.com.kobbo.phup.data.BrowserApi
import br.com.kobbo.phup.data.CallDirection
import br.com.kobbo.phup.data.CallOutcome
import br.com.kobbo.phup.data.Candidate
import br.com.kobbo.phup.data.ChatApi
import br.com.kobbo.phup.data.ChatDto
import br.com.kobbo.phup.data.AlertSettings
import br.com.kobbo.phup.data.AlertSound
import br.com.kobbo.phup.data.ChatAlerts
import br.com.kobbo.phup.data.ChatList
import br.com.kobbo.phup.data.FOREVER
import br.com.kobbo.phup.data.ChatStore
import br.com.kobbo.phup.data.ClaimDto
import br.com.kobbo.phup.data.Content
import br.com.kobbo.phup.data.Crypto
import br.com.kobbo.phup.data.Delivery
import br.com.kobbo.phup.data.EDIT_WINDOW
import br.com.kobbo.phup.data.EnvelopeDto
import br.com.kobbo.phup.data.EventDto
import br.com.kobbo.phup.data.FileDraft
import br.com.kobbo.phup.data.FILE_PART
import br.com.kobbo.phup.data.FileType
import br.com.kobbo.phup.data.GifKeyDto
import br.com.kobbo.phup.data.KlipySearch
import br.com.kobbo.phup.data.LinkPreview
import br.com.kobbo.phup.data.KeyChange
import br.com.kobbo.phup.data.LinkPreviews
import br.com.kobbo.phup.data.LocalFile
import br.com.kobbo.phup.data.LocalStore
import br.com.kobbo.phup.data.MAX_LINK_PICTURE
import br.com.kobbo.phup.data.MediaFile
import br.com.kobbo.phup.data.MemberDto
import br.com.kobbo.phup.data.Message
import br.com.kobbo.phup.data.PAGE_SIZE
import br.com.kobbo.phup.data.PackageDto
import br.com.kobbo.phup.data.PhoneContact
import br.com.kobbo.phup.data.Place
import br.com.kobbo.phup.data.PositionDto
import br.com.kobbo.phup.data.PushAddress
import br.com.kobbo.phup.data.RelayDto
import br.com.kobbo.phup.data.RemoteChatRepository
import br.com.kobbo.phup.data.RemoteGif
import br.com.kobbo.phup.data.PrivacyDto
import br.com.kobbo.phup.data.ReachDto
import br.com.kobbo.phup.data.ReportBody
import br.com.kobbo.phup.data.ReportDraft
import br.com.kobbo.phup.data.ReportReason
import br.com.kobbo.phup.data.SentDto
import br.com.kobbo.phup.data.SharedContact
import br.com.kobbo.phup.data.Snapshot
import br.com.kobbo.phup.data.videoFileName
import br.com.kobbo.phup.data.StoredBackup
import br.com.kobbo.phup.data.StoredBrowser
import br.com.kobbo.phup.data.StoredChat
import br.com.kobbo.phup.data.StoredMoments
import br.com.kobbo.phup.data.StoredPhoto
import br.com.kobbo.phup.data.StoredScheduled
import br.com.kobbo.phup.data.StoredStyle
import br.com.kobbo.phup.data.UserDto
import br.com.kobbo.phup.data.backupPasswordProblem
import br.com.kobbo.phup.data.formatSize
import br.com.kobbo.phup.data.news
import br.com.kobbo.phup.data.whereabouts
import br.com.kobbo.phup.data.safeFileName
import br.com.kobbo.phup.data.sharedLinks
import br.com.kobbo.phup.data.summary
import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal const val CHAT = "conversa"

internal class MemoryStore : ChatStore {
    private var deviceId: String? = null
    private var crypto = emptyList<KeyChange>()
    private var chats = emptyList<StoredChat>()
    private var uploadedAt = 0L
    private var photos = emptyMap<String, StoredPhoto>()
    private var backup = StoredBackup()
    private var moments = StoredMoments()
    private var scheduled = emptyList<StoredScheduled>()
    private var lists = emptyList<ChatList>()
    private var alerts = AlertSettings()
    var restoring = false

    /** Deixa o banco como uma versão antiga do app o deixaria. */
    fun age(change: (StoredChat) -> StoredChat) {
        chats = chats.map(change)
    }

    override fun saveLists(lists: List<ChatList>) {
        this.lists = lists
    }

    override fun saveAlerts(alerts: AlertSettings) {
        this.alerts = alerts
    }

    private var readReceipts = true

    override fun saveReadReceipts(on: Boolean) {
        readReceipts = on
    }

    private var browsers = emptyList<StoredBrowser>()

    override fun saveBrowsers(browsers: List<StoredBrowser>) {
        this.browsers = browsers
    }

    override fun load() = Snapshot(deviceId, crypto, chats, uploadedAt, photos, backup, moments, scheduled, lists, alerts, browsers, readReceipts)

    override fun saveScheduled(scheduled: List<StoredScheduled>) {
        this.scheduled = scheduled
    }

    override fun saveMoments(moments: StoredMoments) {
        this.moments = moments
    }

    override fun saveBackup(backup: StoredBackup) {
        this.backup = backup
    }

    override fun savePhotos(photos: Map<String, StoredPhoto>) {
        this.photos = photos
    }

    override fun save(before: List<StoredChat>, after: List<StoredChat>, crypto: List<KeyChange>) {
        // O SQLite só regrava o fim da lista e o que mudou no lugar; nada pode sumir ou trocar de posição.
        for (chat in before) {
            val now = after.first { it.id == chat.id }.messages
            check(restoring || now.isEmpty() || chat.messages.map { it.key } == now.take(chat.messages.size).map { it.key })
        }
        val changed = crypto.map { it.key.toList() }.toSet()
        this.crypto = this.crypto.filter { it.key.toList() !in changed } + crypto.filter { it.value != null }
        chats = after
    }

    override fun startDevice(deviceId: String, chats: List<StoredChat>, crypto: List<KeyChange>) {
        this.deviceId = deviceId
        this.crypto = crypto
        this.chats = chats
        uploadedAt = 0
        browsers = emptyList()
    }

    override fun setKeysUploadedAt(time: Long) {
        uploadedAt = time
    }
}

internal class FakeMember(val id: String, var admin: Boolean = false, val joined: Long = 0, val agent: String? = null) {
    var delivered = joined
    var read = joined
    var skipped = joined

    fun toDto() = MemberDto(id, id, id.replaceFirstChar(Char::uppercase), admin, delivered, skipped, joined, agent)
}

internal class FakeChat(val id: String, val group: Boolean, val members: MutableList<FakeMember>) {
    var generation = 0
    var ready = false
    var groupClientId: String? = null
    var lastId = 0L
}

/** As mesmas regras do servidor em Rust. "ana" e "beto" já têm uma conversa a dois. */
internal class FakeServer {
    val queue = mutableListOf<EnvelopeDto>()
    val everything = mutableListOf<EnvelopeDto>()
    val files = mutableMapOf<String, ByteArray>()
    val backups = mutableMapOf<String, ByteArray>()
    val moments = mutableMapOf<String, ByteArray>()

    /** Quem enviou e a última posição, por id. */
    val positions = mutableMapOf<String, Pair<String, PositionDto>>()
    var uploads = 0
    val blocks = mutableSetOf<Pair<String, String>>()
    val reports = mutableListOf<ReportBody>()

    /** Quem desligou a confirmação de leitura. */
    val discreet = mutableSetOf<String>()

    /** As leituras que cada aparelho contou, mesmo as que o servidor descartou. */
    val readsTold = mutableListOf<Pair<String, Long>>()

    /** Quantas mensagens acordariam o aparelho de alguém. */
    var wakes = 0

    /** Quantas vezes o servidor soube que era uma chamada. */
    var rings = 0
    private val waiting = mutableMapOf<String, MutableSet<String>>()
    private val chats = mutableMapOf(CHAT to FakeChat(CHAT, false, mutableListOf(FakeMember("ana"), FakeMember("beto"))))
    private val devices = mutableMapOf<String, FakeApi>()

    val generation get() = chats.getValue(CHAT).generation

    private fun purge() = queue.removeAll { envelope ->
        chats[envelope.chatId]?.members.orEmpty().none { it.id != envelope.senderId && maxOf(it.delivered, it.skipped) < envelope.id }
    }

    private fun FakeChat.expire() {
        ready = false
        generation++
    }

    /** Mais uma conversa a dois. */
    fun pair(first: String, second: String): String {
        val id = "$first-$second"
        chats[id] = FakeChat(id, false, mutableListOf(FakeMember(first), FakeMember(second)))
        return id
    }

    /** Uma pessoa entra em um aparelho, e o anterior dela perde a sessão. */
    fun login(user: String): FakeApi {
        devices.remove(user)?.expire()
        for (chat in chats.values) {
            val member = chat.members.find { it.id == user } ?: continue
            if (chat.lastId > 0) chat.expire()
            member.skipped = chat.lastId
        }
        purge()
        return FakeApi(user).also { devices[user] = it }
    }

    inner class FakeApi(private val user: String) : ChatApi {
        var online = true
        var loseNextReply = false

        /** Dependem de um guardião e ficam de fora do grupo até ele aprovar. */
        var held = emptySet<String>()
        private var expired = false
        private var events: Channel<EventDto>? = null
        val packages = mutableListOf<ByteArray>()
        val push = mutableListOf<PushAddress>()
        private var reserve: ByteArray? = null

        fun drop() {
            online = false
            events?.close()
        }

        fun expire() {
            expired = true
            events?.close()
        }

        fun deliver(event: EventDto) {
            events?.trySend(event)
        }

        private fun check() {
            if (!online) throw IOException()
            if (expired) throw ApiException(401, "unauthorized", "")
        }

        private fun chat(id: String): FakeChat {
            check()
            return chats[id]?.takeIf { chat -> chat.members.any { it.id == user } } ?: throw ApiException(404, "chat_not_found", "")
        }

        private fun FakeChat.others() = members.filter { it.id != user }

        private fun FakeChat.tell(event: EventDto) = others().forEach { devices[it.id]?.deliver(event) }

        private fun FakeChat.toDto() = ChatDto(
            id, group, members.map { it.toDto() }, lastId, generation, ready,
            others().minOfOrNull { it.delivered } ?: 0, if (user in discreet) 0 else others().minOfOrNull { it.read } ?: 0,
        )

        private fun reply() {
            if (loseNextReply) {
                loseNextReply = false
                throw IOException()
            }
        }

        override suspend fun remainingKeys(): Int {
            check()
            return packages.size
        }

        override suspend fun registerPush(address: PushAddress) {
            check()
            push += address
        }

        override suspend fun uploadKeys(keyPackages: List<ByteArray>, lastResort: ByteArray) {
            check()
            packages.clear()
            packages += keyPackages
            reserve = lastResort
        }

        fun ruinKeys() {
            packages.clear()
            reserve = ByteArray(10)
        }

        override suspend fun chats(): List<ChatDto> {
            check()
            return chats.values.filter { chat -> chat.members.any { it.id == user } }.map { it.toDto() }
        }

        override suspend fun createChat(username: String) = chat(CHAT).toDto()

        override suspend fun createGroup(id: String, usernames: List<String>): ChatDto {
            check()
            val chat = chats.getOrPut(id) {
                FakeChat(id, true, (listOf(FakeMember(user, admin = true)) + (usernames - held).map { FakeMember(it) }).toMutableList())
            }
            chat.tell(EventDto.Members(id))
            reply()
            return chat.toDto()
        }

        private fun admin(chatId: String) = chat(chatId).also { chat ->
            if (chat.members.none { it.id == user && it.admin }) throw ApiException(403, "not_admin", "")
        }

        override suspend fun addMembers(chatId: String, usernames: List<String>): ChatDto {
            val chat = admin(chatId)
            chat.members += usernames.map { FakeMember(it, joined = chat.lastId) }
            chat.expire()
            chat.tell(EventDto.Members(chatId))
            return chat.toDto()
        }

        override suspend fun removeMember(chatId: String, userId: String) {
            val chat = if (userId == user) chat(chatId) else admin(chatId)
            val others = chat.others()
            chat.members.removeAll { it.id == userId }
            chat.members.firstOrNull()?.let { if (chat.members.none(FakeMember::admin)) it.admin = true }
            chat.expire()
            purge()
            others.forEach { devices[it.id]?.deliver(EventDto.Members(chatId)) }
        }

        override suspend fun makeAdmin(chatId: String, userId: String) {
            val chat = admin(chatId)
            chat.members.first { it.id == userId }.admin = true
            chat.tell(EventDto.Members(chatId))
        }

        /** O servidor não aceita agentes neste momento. */
        var agentsRefused = false

        override suspend fun agents() = listOf(AgentDto("viagens", "Viagens", "Junta datas e roteiro."))

        override suspend fun addAgent(chatId: String, kind: String): ChatDto {
            if (agentsRefused) throw ApiException(409, "agent_guardian", "Só o guardião pode.")
            val chat = admin(chatId)
            chat.members += FakeMember("agente", joined = chat.lastId, agent = kind)
            chat.expire()
            chat.tell(EventDto.Members(chatId))
            return chat.toDto()
        }

        override suspend fun agent(chatId: String): AgentStatusDto? = null
        override suspend fun calendarLink(chatId: String) = "https://exemplo.com"
        override suspend fun connectCalendar(ticket: String) = CHAT
        override suspend fun disconnectCalendar(chatId: String) = Unit

        override suspend fun claim(chatId: String): ClaimDto {
            val chat = chat(chatId)
            val claimed = chat.others().mapNotNull { member ->
                val device = devices[member.id]
                (device?.packages?.removeFirstOrNull() ?: device?.reserve)?.let { PackageDto(member.id, it) }
            }
            if (claimed.isEmpty()) throw ApiException(409, "peer_without_device", "")
            return ClaimDto(chat.generation + 1, claimed)
        }

        private fun FakeChat.post(kind: String, clientId: String, payload: ByteArray): EnvelopeDto {
            val envelope = EnvelopeDto(everything.size + 1L, id, user, clientId, kind, generation, payload, Long.MAX_VALUE)
            queue += envelope
            everything += envelope
            lastId = envelope.id
            tell(EventDto.Envelope(envelope))
            return envelope
        }

        override suspend fun openGroup(chatId: String, group: Candidate) {
            val chat = chat(chatId)
            if (chat.ready && chat.generation == group.generation && chat.groupClientId == group.clientId) return
            if (chat.generation + 1 != group.generation) throw ApiException(409, "group_taken", "")
            chat.generation = group.generation
            chat.ready = true
            chat.groupClientId = group.clientId
            chat.post("welcome", group.clientId, group.welcome)
            reply()
        }

        override suspend fun envelopes(chatId: String, after: Long): List<EnvelopeDto> {
            val from = maxOf(after, chat(chatId).members.first { it.id == user }.skipped)
            return queue.filter { it.chatId == chatId && it.senderId != user && it.id > from }.take(PAGE_SIZE)
        }

        override suspend fun send(chatId: String, clientId: String, generation: Int, payload: ByteArray, silent: Boolean, call: Boolean): SentDto {
            val chat = chat(chatId)
            if (!chat.ready || chat.generation != generation) throw ApiException(409, "group_stale", "")
            queue.removeAll { it.clientId == clientId && it.generation < generation }
            if (!silent) wakes++
            if (call) rings++
            val envelope = queue.find { it.clientId == clientId } ?: chat.post("message", clientId, payload)
            reply()
            return SentDto(envelope.id, envelope.sentAt)
        }

        override suspend fun uploadFile(chatId: String, fileId: String, data: ByteArray) {
            val chat = chat(chatId)
            uploads++
            files.putIfAbsent(fileId, data)
            waiting.getOrPut(fileId) { chat.others().map { it.id }.toMutableSet() }
            reply()
        }

        override suspend fun downloadFile(chatId: String, fileId: String): ByteArray {
            chat(chatId)
            return files[fileId] ?: throw ApiException(404, "file_gone", "")
        }

        override suspend fun deleteFile(chatId: String, fileId: String) {
            chat(chatId)
            val left = waiting[fileId] ?: return
            left -= user
            if (left.isEmpty()) files -= fileId
        }

        override suspend fun updatePosition(chatId: String, id: String, payload: ByteArray, seconds: Long) {
            val chat = chat(chatId)
            val position = PositionDto(id, chatId, payload)
            positions[id] = user to position
            chat.tell(EventDto.Position(id, chatId, payload))
        }

        override suspend fun gifKey(): GifKeyDto? = null

        override suspend fun positions(): List<PositionDto> {
            check()
            return positions.values.filter { (sender, it) ->
                sender != user && chats[it.chatId]?.members.orEmpty().any { member -> member.id == user }
            }.map { it.second }
        }

        override suspend fun receipt(chatId: String, messageId: Long, read: Boolean) {
            val chat = chat(chatId)
            val member = chat.members.first { it.id == user }
            member.delivered = maxOf(member.delivered, messageId)
            if (read) readsTold += user to messageId
            if (read && user !in discreet) member.read = maxOf(member.read, messageId)
            purge()
            for (other in chat.others()) {
                val rest = chat.members.filter { it.id != other.id }
                val event = EventDto.Receipt(chatId, rest.minOf { it.delivered }, if (other.id in discreet) 0 else rest.minOf { it.read })
                devices[other.id]?.deliver(event)
            }
        }

        override suspend fun reach(chatId: String, messageId: Long) = chat(chatId).others().filter { it.joined < messageId }.map {
            val read = user !in discreet && it.read >= messageId
            ReachDto(it.id, it.delivered >= messageId, 5L.takeIf { _ -> it.delivered >= messageId }, read, 9L.takeIf { read })
        }

        override suspend fun privacy(): PrivacyDto {
            check()
            return PrivacyDto(user !in discreet)
        }

        override suspend fun savePrivacy(privacy: PrivacyDto) {
            check()
            if (privacy.readReceipts) discreet -= user else discreet += user
        }

        override suspend fun uploadMoment(id: String, data: ByteArray) {
            check()
            moments.putIfAbsent(id, data)
            reply()
        }

        override suspend fun downloadMoment(id: String): ByteArray? {
            check()
            return moments[id]
        }

        override suspend fun deleteMoment(id: String) {
            check()
            moments -= id
        }

        override suspend fun backupInfo(): BackupInfoDto? {
            check()
            return backups[user]?.let { BackupInfoDto(it.size, 7) }
        }

        override suspend fun saveBackup(data: ByteArray): BackupInfoDto {
            check()
            backups[user] = data
            return BackupInfoDto(data.size, 7)
        }

        override suspend fun loadBackup(): ByteArray? {
            check()
            return backups[user]
        }

        override suspend fun deleteBackup() {
            check()
            backups -= user
        }

        override suspend fun blocks(): List<UserDto> {
            check()
            return blocks.filter { it.first == user }.map { UserDto(it.second) }
        }

        override suspend fun block(userId: String) {
            check()
            blocks += user to userId
        }

        override suspend fun unblock(userId: String) {
            check()
            blocks -= user to userId
        }

        override suspend fun report(report: ReportBody) {
            check()
            reports += report
        }

        override suspend fun relay(): RelayDto {
            check()
            return RelayDto(listOf("turn:exemplo"), "nome", "senha")
        }

        override suspend fun listen(onOpen: suspend () -> Unit, onEvent: suspend (EventDto) -> Unit) {
            check()
            val channel = Channel<EventDto>(Channel.UNLIMITED)
            events = channel
            onOpen()
            for (event in channel) onEvent(event)
            throw IOException()
        }

        override fun sendTyping(chatId: String) {
            chats.getValue(chatId).tell(EventDto.Typing(chatId, user))
        }
    }
}

/** Anota o que foi combinado, sem som nenhum. */
internal class FakePeer(private val user: String, private val number: Int, val events: PeerEvents) : CallPeer {
    fun onConnected(on: Boolean) = events.connected(on)
    var camera = false
    val told = mutableListOf<Boolean>()
    val heard = mutableListOf<String>()
    var offers = 0
    var muted = false
    var closed = false

    override suspend fun offer(restart: Boolean) = "oferta-$user-$number-${++offers}"
    override suspend fun answer(offer: String): String {
        if (offer == "estragada") throw CallException("")
        heard += offer
        return "resposta-$user"
    }
    override suspend fun accept(answer: String) {
        heard += answer
    }
    override fun mute(muted: Boolean) {
        this.muted = muted
    }
    override fun camera(on: Boolean) {
        if (on == camera) return
        camera = on
        tellCamera()
    }
    override fun flipCamera() = events.flipped(false)
    override fun tellCamera() {
        told += camera
    }
    override fun close() {
        closed = true
    }
}

/** Uma chamada em grupo sem som. Cada oferta e cada resposta dizem de quem são. */
internal class FakeRoom(private val user: String, val events: CameraEvents) : CallRoom {
    inner class Link(val events: LinkEvents) : CallLink {
        val heard = mutableListOf<String>()
        var offers = 0
        var told = 0
        var closed = false

        override suspend fun offer(restart: Boolean) = "oferta-$user-${++offers}"
        override suspend fun answer(offer: String): String {
            check(!closed)
            heard += offer
            return "resposta-$user"
        }
        override suspend fun accept(answer: String) {
            check(!closed)
            heard += answer
        }
        override fun tellCamera() {
            told++
        }
        override fun close() {
            check(!closed)
            closed = true
        }
    }

    val links = mutableMapOf<String, Link>()
    val open get() = links.filterValues { !it.closed }
    var people = 0
    var muted = false
    var camera = false
    var closed = false

    override fun link(person: String, events: LinkEvents): CallLink {
        check(links[person]?.closed != false)
        return Link(events).also { links[person] = it }
    }
    override fun share(people: Int) {
        this.people = people
    }
    override fun mute(muted: Boolean) {
        this.muted = muted
    }
    override fun camera(on: Boolean) {
        camera = on
    }
    override fun flipCamera() = events.flipped(false)
    override fun close() {
        check(open.isEmpty())
        closed = true
    }
}

internal class MemorySettings : LocalStore {
    private val values = mutableMapOf<String, String>()
    override fun get(key: String) = values[key]
    override fun put(key: String, value: String) {
        values[key] = value
    }
}

/** O app de uma pessoa em um aparelho. */
internal class Phone(
    test: TestScope,
    server: FakeServer,
    user: String,
    device: String,
    val store: MemoryStore = MemoryStore(),
    val api: FakeServer.FakeApi = server.login(user),
    val media: File = createTempDirectory("midia").toFile().apply { deleteOnExit() },
    browserApi: BrowserApi? = null,
) {
    var signedOut = false

    /** Os links que este aparelho visitou, e o que ele achou lá. */
    val visited = mutableListOf<String>()
    var page: suspend (String) -> LinkPreview? = { null }
    val foreground = MutableStateFlow(true)
    val scope = CoroutineScope(test.backgroundScope.coroutineContext + Job(test.backgroundScope.coroutineContext[Job]))
    val repository = RemoteChatRepository(
        api, UserDto(user, user, user), device, store, LocalFile(media.path), foreground, MutableStateFlow(listOf(PushAddress("endereco-$device"), PushAddress("chamadas-$device", "voip"))), scope,
        onUnauthorized = {
            signedOut = true
            scope.cancel()
        },
        clock = { 1_000_000_000L + test.currentTime },
        linkPreviews = LinkPreviews({ visited += it; page(it) }, MemorySettings(), scope),
        browserApi = browserApi,
    )

    val messages get() = chat(CHAT).messages
    val texts get() = texts(CHAT)
    fun chat(id: String) = repository.chats.value.single { it.contact.id == id }
    fun texts(id: String) = chat(id).messages.map { it.content.summary() }

    val rooms = mutableListOf<FakeRoom>()
    val room get() = rooms.last()
    val inCall get() = calls.state.value?.people.orEmpty().filter { it.connected }.map { it.name }.toSet()
    val peers = mutableListOf<FakePeer>()
    val calls = CallCenter(
        scope, flowOf(repository),
        newPeer = { _, events -> FakePeer(user, peers.size, events).also { peers += it } },
        newRoom = { _, events -> FakeRoom(user, events).also { rooms += it } },
        headset = { headset },
        clock = { 1_000_000_000L + test.currentTime },
    )
    var headset = false
    val call get() = calls.state.value!!
    val phase get() = calls.state.value?.phase
    val outcome get() = calls.state.value?.outcome

    fun say(text: String, chat: String = CHAT) = repository.send(chat, text)
}

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteChatRepositoryTest {
    private val server = FakeServer()

    private fun TestScope.phones(): Pair<Phone, Phone> {
        val pair = Phone(this, server, "ana", "a1") to Phone(this, server, "beto", "b1")
        runCurrent()
        return pair
    }

    @Test
    fun `sem confirmacao de leitura ninguem ve nem mostra`() = runTest {
        val (ana, beto) = phones()
        ana.say("antes")
        runCurrent()
        beto.repository.setReadReceipts(false)
        beto.repository.markRead(CHAT)
        runCurrent()
        assertEquals(0, beto.chat(CHAT).unread)
        assertEquals(Delivery.Delivered, ana.messages.single().delivery)
        assertEquals(emptyList<Pair<String, Long>>(), server.readsTold)
        assertEquals(emptyList<EnvelopeDto>(), server.queue)

        // O Beto também não vê que a Ana leu.
        beto.say("oi")
        runCurrent()
        ana.repository.markRead(CHAT)
        runCurrent()
        assertEquals(Delivery.Delivered, beto.messages.last().delivery)
        assertEquals(Delivery.Delivered, beto.repository.reach(CHAT, beto.messages.last().id).single().delivery)

        // Ligada de novo, ele volta a ver. O que ele leu antes não é contado.
        beto.repository.setReadReceipts(true)
        runCurrent()
        assertEquals(Delivery.Read, beto.messages.last().delivery)
        beto.repository.markRead(CHAT)
        runCurrent()
        assertEquals(Delivery.Delivered, ana.messages.first().delivery)
        ana.say("depois")
        runCurrent()
        beto.repository.markRead(CHAT)
        runCurrent()
        assertEquals(Delivery.Read, ana.messages.last().delivery)
    }

    @Test
    fun `quem desliga deixa de ver o que ja tinha visto`() = runTest {
        val (ana, beto) = phones()
        ana.say("oi")
        runCurrent()
        beto.repository.markRead(CHAT)
        runCurrent()
        assertEquals(Delivery.Read, ana.messages.single().delivery)
        ana.repository.setReadReceipts(false)
        runCurrent()
        assertEquals(Delivery.Delivered, ana.messages.single().delivery)

        // A escolha acompanha a conta em outro aparelho.
        val other = Phone(this, server, "ana", "a2", ana.store)
        assertEquals(false, other.repository.readReceipts.value)
        val fresh = Phone(this, server, "ana", "a3")
        runCurrent()
        assertEquals(false, fresh.repository.readReceipts.value)
    }

    @Test
    fun `sem rede a escolha nao muda`() = runTest {
        val (ana, _) = phones()
        ana.api.online = false
        assertTrue(runCatching { ana.repository.setReadReceipts(false) }.exceptionOrNull() is IOException)
        assertEquals(true, ana.repository.readReceipts.value)
    }

    @Test
    fun `mostra a quem a mensagem chegou`() = runTest {
        val (ana, beto) = phones()
        val caio = Phone(this, server, "caio", "c1")
        runCurrent()
        val id = ana.repository.createGroup("Família", listOf("beto", "caio"))
        ana.say("oi", id)
        runCurrent()
        beto.repository.markRead(id)
        runCurrent()
        caio.api.drop()
        ana.say("cadê o Caio?", id)
        runCurrent()

        val (first, second) = ana.chat(id).messages.filter { it.mine }.map { ana.repository.reach(id, it.id) }
        assertEquals(listOf("Beto" to Delivery.Read, "Caio" to Delivery.Delivered), first.map { it.contact.name to it.delivery })
        assertEquals(listOf(9L, null), first.map { it.readAt })
        assertEquals(listOf(Delivery.Delivered, Delivery.Sent), second.map { it.delivery })
    }

    @Test
    fun `conversa nos dois sentidos sem o servidor ver o texto`() = runTest {
        val (ana, beto) = phones()
        ana.say("o segredo do bolo")
        runCurrent()
        beto.say("anotado")
        runCurrent()

        for (phone in listOf(ana, beto)) assertEquals(listOf("o segredo do bolo", "anotado"), phone.texts)
        assertEquals(Delivery.Delivered, ana.messages.first().delivery)
        assertEquals(1, beto.repository.chats.value.single().unread)
        assertEquals(beto.messages.first().id, beto.chat(CHAT).firstUnread)
        beto.repository.markRead(CHAT)
        runCurrent()
        assertEquals(null, beto.chat(CHAT).firstUnread)
        assertEquals(Delivery.Read, ana.messages.first().delivery)
        assertEquals(0, beto.repository.chats.value.single().unread)

        assertEquals(1, server.generation)
        assertEquals(emptyList<EnvelopeDto>(), server.queue)
        assertTrue(server.everything.none { "segredo" in String(it.payload, Charsets.ISO_8859_1) })
        val code = ana.repository.securityCode(CHAT)
        assertNotNull(code)
        assertEquals(code, beto.repository.securityCode(CHAT))
    }

    @Test
    fun `quem depende do guardiao aparece como convidado do grupo`() = runTest {
        val (ana, _) = phones()
        ana.api.held = setOf("leo")
        val id = ana.repository.createGroup("Praia", listOf("beto", "leo"))
        runCurrent()
        assertTrue(ana.texts(id).any { it == "@leo entra no grupo quando o convite for aceito." })
        assertTrue(ana.texts(id).none { "@beto" in it })
    }

    @Test
    fun `mensagem escrita sem rede espera e chega uma vez so`() = runTest {
        val (ana, beto) = phones()
        ana.say("oi")
        runCurrent()
        ana.api.drop()
        ana.say("cheguei")
        runCurrent()
        assertEquals(Delivery.Pending, ana.messages.last().delivery)
        beto.say("cade voce?")
        runCurrent()

        ana.api.online = true
        ana.api.loseNextReply = true // chega ao servidor, mas a resposta se perde
        advanceTimeBy(200_000)

        assertEquals(listOf("oi", "cade voce?", "cheguei"), beto.texts)
        assertEquals(listOf("oi", "cheguei", "cade voce?"), ana.texts)
        assertEquals(Delivery.Delivered, ana.messages[1].delivery)
    }

    @Test
    fun `os dois comecam a conversa ao mesmo tempo`() = runTest {
        val (ana, beto) = phones()
        ana.say("eu primeiro")
        beto.say("nao, eu")
        advanceTimeBy(120_000)
        assertEquals(setOf("eu primeiro", "nao, eu"), ana.texts.toSet())
        assertEquals(setOf("eu primeiro", "nao, eu"), beto.texts.toSet())
        assertEquals(emptyList<EnvelopeDto>(), server.queue)
    }

    @Test
    fun `resposta perdida ao abrir o grupo nao atrapalha`() = runTest {
        val (ana, beto) = phones()
        ana.api.loseNextReply = true
        ana.say("oi")
        advanceTimeBy(120_000)
        assertEquals(listOf("oi"), beto.texts)
        assertEquals(1, server.generation)
    }

    @Test
    fun `troca de aparelho avisa e reenvia o que se perdeu`() = runTest {
        val (ana, beto) = phones()
        ana.say("antiga")
        runCurrent()
        val code = ana.repository.securityCode(CHAT)
        beto.api.drop()
        ana.say("no caminho")
        runCurrent()
        assertEquals(Delivery.Sent, ana.messages.last().delivery)

        val novo = Phone(this, server, "beto", "b2")
        beto.api.online = true
        advanceTimeBy(60_000)
        assertTrue(beto.signedOut)
        ana.say("e agora?")
        advanceTimeBy(120_000)

        // O aparelho novo não tem o histórico, mas recebe o que o antigo não chegou a receber.
        assertEquals(listOf("no caminho", "e agora?"), novo.texts)
        assertTrue(ana.messages.any { it.content is Content.Notice })
        assertNotEquals(code, ana.repository.securityCode(CHAT))
        assertEquals(ana.repository.securityCode(CHAT), novo.repository.securityCode(CHAT))

        novo.say("cheguei")
        runCurrent()
        assertEquals("cheguei", ana.texts.last())
    }

    @Test
    fun `voltar ao mesmo aparelho mantem o historico`() = runTest {
        val (ana, beto) = phones()
        ana.say("oi")
        runCurrent()
        beto.scope.cancel()
        val volta = Phone(this, server, "beto", "b2", store = beto.store)
        runCurrent()
        volta.say("voltei")
        advanceTimeBy(120_000)
        assertEquals(listOf("oi", "voltei"), volta.texts)
        assertEquals("voltei", ana.texts.last())
    }

    @Test
    fun `reabrir o app continua de onde parou`() = runTest {
        val (ana, beto) = phones()
        ana.say("um")
        runCurrent()
        ana.api.drop()
        ana.say("dois")
        runCurrent()
        ana.scope.cancel()

        ana.api.online = true
        val reaberto = Phone(this, server, "ana", "a1", ana.store, ana.api)
        advanceTimeBy(60_000)
        beto.say("tres")
        runCurrent()
        assertEquals(listOf("um", "dois", "tres"), beto.texts)
        assertEquals(listOf("um", "dois", "tres"), reaberto.texts)
        assertEquals(1, server.generation)
    }

    @Test
    fun `recebe varias paginas perdidas em ordem`() = runTest {
        val (ana, beto) = phones()
        ana.say("oi")
        runCurrent()
        beto.api.drop()
        repeat(120) { ana.say("$it") }
        runCurrent()
        beto.api.online = true
        advanceTimeBy(60_000)
        assertEquals(listOf("oi") + List(120) { "$it" }, beto.texts)
        assertEquals(emptyList<EnvelopeDto>(), server.queue)
    }

    @Test
    fun `conteudo adulterado aparece como ilegivel e a conversa se recupera`() = runTest {
        val (ana, beto) = phones()
        ana.say("oi")
        runCurrent()
        val fake = EnvelopeDto(
            server.everything.size + 1L, CHAT, "ana", "x", "message", server.generation, ByteArray(200), 0,
        )
        server.everything += fake
        beto.api.deliver(EventDto.Envelope(fake))
        runCurrent()
        assertTrue(beto.messages.last().content is Content.Unreadable)

        advanceTimeBy(120_000)
        beto.say("nao abriu")
        advanceTimeBy(120_000)
        ana.say("e agora?")
        advanceTimeBy(120_000)
        assertEquals("nao abriu", ana.texts[1])
        assertEquals("e agora?", beto.texts.last())
        assertFalse(ana.messages.any { it.content is Content.Notice })
    }

    @Test
    fun `com o app fechado busca as mensagens uma vez e conta quem escreveu`() = runTest {
        val (ana, beto) = phones()
        assertEquals(listOf(PushAddress("endereco-b1"), PushAddress("chamadas-b1", "voip")), beto.api.push)
        ana.say("oi")
        runCurrent()
        beto.foreground.value = false
        runCurrent()

        ana.say("esta ai?")
        runCurrent()
        assertEquals(listOf("oi"), beto.texts)
        val news = beto.repository.fetch().single()
        assertEquals(listOf("oi", "esta ai?"), news.messages.map { it.content.summary() })
        assertEquals(2, news.unread)
        runCurrent()
        assertEquals(Delivery.Delivered, ana.messages.last().delivery)
        assertEquals(emptyList<Any>(), beto.repository.fetch())

        beto.api.online = false
        assertTrue(runCatching { beto.repository.fetch() }.exceptionOrNull() is IOException)
    }

    private fun photo(content: String) =
        FileDraft(FileType.Photo, File.createTempFile("foto", ".jpg").apply { writeText(content) }.path, 400, 300)

    private fun Phone.file(index: Int) = when (val content = messages[index].content) {
        is Content.Photo -> content.file
        is Content.Audio -> content.file
        else -> error("sem arquivo")
    }

    @Test
    fun `foto e audio chegam cifrados e somem do servidor`() = runTest {
        val (ana, beto) = phones()
        beto.api.drop()
        ana.api.loseNextReply = true // o envio do arquivo é repetido
        ana.repository.sendFile(CHAT, photo("imagem da praia"), " Olha! ")
        val voice = File.createTempFile("voz", ".m4a").apply { writeText("minha voz") }
        ana.repository.sendFile(CHAT, FileDraft(FileType.Audio, voice.path, durationMs = 4_200, waveform = listOf(10, 90)), "")
        advanceTimeBy(60_000)

        assertEquals(listOf(Delivery.Sent, Delivery.Sent), ana.messages.map { it.delivery })
        assertFalse(voice.exists())
        assertEquals(2, server.files.size)
        assertTrue(server.files.values.none { "praia" in String(it, Charsets.ISO_8859_1) })

        beto.api.online = true
        advanceTimeBy(120_000)
        val received = beto.messages[0].content as Content.Photo
        assertEquals("Olha!", received.caption)
        assertEquals(4f / 3, received.aspect)
        assertEquals("imagem da praia", File((received.file as MediaFile.Ready).path).readText())
        assertEquals("Áudio, 0:04", beto.texts[1])
        assertEquals("minha voz", File((beto.file(1) as MediaFile.Ready).path).readText())
        assertEquals(emptyMap<String, ByteArray>(), server.files)
    }

    @Test
    fun `arquivo vencido ou alterado aparece como indisponivel`() = runTest {
        val (ana, beto) = phones()
        beto.api.drop()
        ana.repository.sendFile(CHAT, photo("um"), "")
        ana.repository.sendFile(CHAT, photo("dois"), "")
        advanceTimeBy(60_000)
        val ids = server.files.keys.toList()
        server.files -= ids[0]
        server.files[ids[1]]!![20]++
        beto.api.online = true
        advanceTimeBy(120_000)
        assertEquals(listOf(MediaFile.Gone, MediaFile.Gone), listOf(beto.file(0), beto.file(1)))
        ana.say("e o texto?")
        advanceTimeBy(120_000)
        assertEquals("e o texto?", beto.texts.last())
    }

    @Test
    fun `foto que nao chegou ao aparelho antigo vai para o novo`() = runTest {
        val (ana, beto) = phones()
        ana.say("oi")
        runCurrent()
        beto.api.drop()
        ana.repository.sendFile(CHAT, photo("praia"), "")
        advanceTimeBy(60_000)
        val novo = Phone(this, server, "beto", "b2")
        ana.say("viu?")
        advanceTimeBy(120_000)
        assertEquals(listOf("Foto", "viu?"), novo.texts)
        assertEquals("praia", File((novo.file(0) as MediaFile.Ready).path).readText())
    }

    @Test
    fun `conversa consigo funciona sem rede e nao passa pelo servidor`() = runTest {
        val (ana, beto) = phones()
        ana.say("oi")
        runCurrent()
        val before = server.everything.size
        ana.api.drop()

        // Escrever o próprio usuário também leva para cá.
        val id = ana.repository.startChat(" @Ana ")
        assertEquals(id, ana.repository.openSelfChat())
        ana.repository.send(id, "comprar pão")
        ana.repository.sendFile(id, photo("lista"), "")
        ana.repository.onTyping(id)
        ana.repository.markRead(id)
        runCurrent()
        ana.api.online = true
        advanceTimeBy(120_000)

        ana.scope.cancel()
        val reaberto = Phone(this, server, "ana", "a1", ana.store, ana.api)
        runCurrent()
        for (phone in listOf(ana, reaberto)) {
            val self = phone.repository.chats.value.first { it.contact.isSelf }
            assertEquals(listOf("comprar pão", "Foto"), self.messages.map { it.content.summary() })
            assertEquals(0, self.unread)
        }
        assertEquals(before, server.everything.size)
        assertEquals(emptyMap<String, ByteArray>(), server.files)
        assertEquals(null, ana.repository.securityCode(id))
        beto.say("e aí?")
        runCurrent()
        assertEquals("e aí?", reaberto.repository.chats.value.first { !it.contact.isSelf }.messages.last().content.summary())
    }

    @Test
    fun `troca as chaves depois de uma semana`() = runTest {
        val (ana, beto) = phones()
        ana.say("oi")
        runCurrent()
        advanceTimeBy(8L * 24 * 60 * 60 * 1_000)
        beto.say("sumida!")
        runCurrent()
        ana.say("pois e")
        runCurrent()
        assertEquals(2, server.generation)
        assertEquals(listOf("oi", "sumida!", "pois e"), beto.texts)
        assertEquals(listOf("oi", "sumida!", "pois e"), ana.texts)
    }

    // Grupos

    private suspend fun TestScope.group(vararg people: String): Triple<Phone, Map<String, Phone>, String> {
        val ana = Phone(this, server, "ana", "a1")
        val others = people.associateWith { Phone(this, server, it, "$it-1") }
        runCurrent()
        val id = ana.repository.createGroup(" Praia ", people.toList())
        runCurrent()
        return Triple(ana, others, id)
    }

    @Test
    fun `agente de IA entra junto com o grupo e le o nome dele`() = runTest {
        val ana = Phone(this, server, "ana", "a1")
        val beto = Phone(this, server, "beto", "b1")
        // Para as chaves, o agente é um participante como os outros.
        val agent = Phone(this, server, "agente", "g1")
        runCurrent()
        val id = ana.repository.createGroup("Praia", listOf("beto"), agent = "viagens")
        runCurrent()
        for (phone in listOf(ana, beto)) {
            val group = phone.chat(id).group!!
            assertEquals("agente", group.agent?.id)
            assertEquals(2, group.people)
        }
        assertTrue(ana.texts(id).any { it == "Agente entrou no grupo." })
        assertEquals("Praia", agent.chat(id).contact.name)
        ana.say("oi, agente", id)
        runCurrent()
        assertEquals("oi, agente", agent.texts(id).last())

        ana.repository.removeMember(id, "agente")
        runCurrent()
        assertEquals(null, ana.chat(id).group!!.agent)
    }

    @Test
    fun `agente manda listas, lugares e respostas prontas`() = runTest {
        val ana = Phone(this, server, "ana", "a1")
        val beto = Phone(this, server, "beto", "b1")
        val agent = Phone(this, server, "agente", "g1")
        runCurrent()
        val id = ana.repository.createGroup("Praia", listOf("beto"), agent = "viagens")
        runCurrent()
        // Escreve como o servidor escreve, com o que só um agente manda.
        suspend fun write(phone: Phone, key: String, fields: String) {
            val saved = phone.store.load()
            val chat = saved.chats.single { it.id == id }
            val generation = chat.groups.keys.max()
            val body = """{"id":"$key","sent_at":${1_000_000_000L + currentTime},$fields}"""
            val sealed = Crypto.loadDevice(saved.crypto).encrypt(chat.groups.getValue(generation), body.encodeToByteArray())
            phone.api.send(id, key, generation, sealed, silent = false, call = false)
            runCurrent()
        }
        write(
            agent, "pergunta",
            """"text":"Levem:\n• Água","styles":[{"look":"item","start":7,"end":13},{"look":"novo","start":0,"end":99}],"suggestions":["Eu levo","Eu\nnão"]""",
        )
        val question = ana.chat(id).messages.last()
        assertEquals(Content.Text("Levem:\n• Água", styles = listOf(StoredStyle(StoredStyle.ITEM, 7, 13))), question.content)
        assertEquals(listOf("Eu levo", "Eu não"), question.suggestions)

        // Cada um responde por si.
        ana.repository.send(id, "Eu levo", replyTo = question.id)
        runCurrent()
        assertTrue(ana.chat(id).messages.all { it.suggestions.isEmpty() })
        assertEquals(listOf("Eu levo", "Eu não"), beto.chat(id).messages.first { it.id == "pergunta" }.suggestions)
        // E só de um agente: uma pessoa não põe palavras na boca de ninguém.
        write(ana, "golpe", """"text":"Oi","suggestions":["Aceito"]""")
        assertEquals(listOf("pergunta"), beto.chat(id).messages.filter { it.suggestions.isNotEmpty() }.map { it.id })
        advanceTimeBy(25 * 60 * 60_000L)
        beto.repository.markRead(id)
        runCurrent()
        assertTrue(beto.chat(id).messages.all { it.suggestions.isEmpty() })
    }

    @Test
    fun `lugar com nome aparece com ele e pode ser encaminhado`() = runTest {
        val (ana, beto) = phones()
        ana.say("oi")
        runCurrent()
        val saved = ana.store.load()
        val chat = saved.chats.single { it.id == CHAT }
        val generation = chat.groups.keys.max()
        val body = """{"id":"mapa","text":"Mercado: https://www.openstreetmap.org/","sent_at":1,"location":{"place":{"latitude":-27.5,"longitude":-48.5,"at":1},"name":"Mercado\nPúblico","address":"Rua A, 60"}}"""
        val sealed = Crypto.loadDevice(saved.crypto).encrypt(chat.groups.getValue(generation), body.encodeToByteArray())
        ana.api.send(CHAT, "mapa", generation, sealed, silent = false, call = false)
        runCurrent()
        assertEquals("Localização: Mercado Público", beto.texts.last())
        val notes = beto.repository.openSelfChat()
        beto.repository.forward(CHAT, "mapa", listOf(notes))
        runCurrent()
        val copy = beto.chat(notes).messages.single().content as Content.Location
        assertEquals("Mercado Público" to "Rua A, 60", copy.name to copy.address)
        assertEquals(-27.5, copy.place.latitude, 0.0)
    }

    @Test
    fun `grupo segue sem o agente que nao pode entrar`() = runTest {
        val (ana, beto) = phones()
        ana.api.agentsRefused = true
        val id = ana.repository.createGroup("Praia", listOf("beto"), agent = "viagens")
        runCurrent()
        assertTrue(ana.texts(id).any { it == "O agente de IA não entrou no grupo. Só o guardião pode." })
        ana.say("oi", id)
        runCurrent()
        assertEquals("oi", beto.texts(id).last())

        ana.api.agentsRefused = false
        ana.repository.addAgent(id, "viagens")
        runCurrent()
        assertEquals("agente", beto.chat(id).group!!.agent?.id)
    }

    @Test
    fun `grupo de tres conversa e o servidor nao ve o nome`() = runTest {
        val (ana, others, id) = group("beto", "caio")
        val (beto, caio) = others.values.toList()
        assertTrue(ana.chat(id).group!!.iAmAdmin)
        ana.say("quem leva o gelo?", id)
        runCurrent()
        caio.say("eu levo", id)
        runCurrent()

        assertEquals(listOf("Você criou o grupo “Praia”.", "quem leva o gelo?", "eu levo"), ana.texts(id))
        for (phone in listOf(beto, caio)) {
            assertEquals(
                listOf("Você entrou no grupo.", "Ana criou o grupo “Praia”.", "quem leva o gelo?", "eu levo"),
                phone.texts(id),
            )
            assertEquals("Praia", phone.chat(id).contact.name)
        }
        assertEquals(listOf(null, null, "Ana", "Caio"), beto.chat(id).messages.map { it.author })
        assertEquals(2, beto.chat(id).unread)
        assertTrue(server.everything.none { "Praia" in String(it.payload, Charsets.ISO_8859_1) })
        assertEquals(emptyList<EnvelopeDto>(), server.queue)

        // Os tiques só avançam quando todos avançam.
        val sent = { ana.chat(id).messages.first { it.mine }.delivery }
        assertEquals(Delivery.Delivered, sent())
        beto.repository.markRead(id)
        runCurrent()
        assertEquals(Delivery.Delivered, sent())
        caio.repository.markRead(id)
        runCurrent()
        assertEquals(Delivery.Read, sent())

        val code = beto.repository.securityCode(id, "caio")
        assertNotNull(code)
        assertEquals(code, caio.repository.securityCode(id, "beto"))
        beto.repository.onTyping(id)
        runCurrent()
        assertEquals("Beto está digitando", ana.repository.typing.value[id])
    }

    @Test
    fun `quem entra nao ve o que veio antes e quem sai nao ve o que vem depois`() = runTest {
        val (ana, others, id) = group("beto")
        val beto = others.getValue("beto")
        val caio = Phone(this, server, "caio", "caio-1")
        ana.say("antes", id)
        runCurrent()
        ana.repository.addMembers(id, listOf("caio"))
        runCurrent()
        beto.say("bem-vindo", id)
        runCurrent()
        assertEquals(listOf("Você entrou no grupo.", "bem-vindo"), caio.texts(id))
        assertEquals("Praia", caio.chat(id).contact.name)
        assertEquals(1, caio.chat(id).unread)
        assertTrue("Caio entrou no grupo." in beto.texts(id))

        ana.repository.removeMember(id, "caio")
        runCurrent()
        beto.say("ele ja foi?", id)
        runCurrent()
        assertEquals("ele ja foi?", ana.texts(id).last())
        assertEquals("Você não está mais no grupo.", caio.texts(id).last())
        assertTrue(caio.chat(id).group!!.left)
        assertTrue("Caio saiu do grupo." in beto.texts(id))
        assertFalse(server.everything.last().let { last -> caio.store.load().crypto.any { it.value.contentEquals(last.payload) } })

        // Volta e continua no mesmo histórico, sem o que perdeu.
        ana.repository.addMembers(id, listOf("caio"))
        runCurrent()
        caio.say("voltei", id)
        runCurrent()
        assertEquals("voltei", beto.texts(id).last())
        assertFalse("ele ja foi?" in caio.texts(id))
    }

    @Test
    fun `dois mandam ao mesmo tempo depois de alguem entrar`() = runTest {
        val (ana, others, id) = group("beto", "caio")
        val (beto, caio) = others.values.toList()
        ana.api.drop()
        beto.api.drop()
        runCurrent()
        ana.say("um", id)
        beto.say("dois", id)
        caio.say("tres", id)
        ana.api.online = true
        beto.api.online = true
        advanceTimeBy(200_000)
        for (phone in listOf(ana, beto, caio)) {
            assertEquals(setOf("um", "dois", "tres"), phone.texts(id).takeLast(3).toSet())
        }
        assertEquals(emptyList<EnvelopeDto>(), server.queue)
    }

    @Test
    fun `sair do grupo passa a administracao e guarda o historico`() = runTest {
        val (ana, others, id) = group("beto", "caio")
        val (beto, caio) = others.values.toList()
        ana.say("tchau", id)
        runCurrent()
        assertFalse(beto.chat(id).group!!.iAmAdmin)
        assertTrue(runCatching { beto.repository.removeMember(id, "caio") }.exceptionOrNull() is ApiException)
        ana.repository.leaveGroup(id)
        runCurrent()
        advanceTimeBy(60_000)
        assertEquals(listOf("tchau", "Você saiu do grupo."), ana.texts(id).takeLast(2))
        ana.say("ainda da?", id)
        runCurrent()
        assertTrue(beto.chat(id).group!!.iAmAdmin)
        assertTrue("Ana saiu do grupo." in caio.texts(id))
        assertEquals("Ana", caio.chat(id).messages.first { it.content.summary() == "tchau" }.author)
        beto.repository.renameGroup(id, "Serra")
        caio.say("e agora?", id)
        runCurrent()
        assertEquals("Serra", caio.chat(id).contact.name)
        assertEquals("Praia", ana.chat(id).contact.name)
        assertTrue("Beto mudou o nome do grupo para “Serra”." in caio.texts(id))
        assertFalse("ainda da?" in beto.texts(id))
    }

    @Test
    fun `aparelho novo recebe do grupo so o que perdeu`() = runTest {
        val (ana, others, id) = group("beto", "caio")
        val (beto, caio) = others.values.toList()
        ana.say("vista por todos", id)
        runCurrent()
        caio.api.drop()
        ana.repository.sendFile(id, photo("praia"), "")
        beto.say("perdida", id)
        advanceTimeBy(30_000)
        val novo = Phone(this, server, "caio", "caio-2")
        runCurrent()
        ana.api.drop()
        ana.api.online = true
        beto.api.drop()
        beto.api.online = true
        advanceTimeBy(120_000)

        assertEquals(setOf("Foto", "perdida"), novo.texts(id).drop(1).toSet())
        assertEquals("Praia", novo.chat(id).contact.name)
        val foto = novo.chat(id).messages.first { it.content is Content.Photo }.content as Content.Photo
        assertEquals("praia", File((foto.file as MediaFile.Ready).path).readText())
        assertEquals(1, beto.texts(id).count { it == "Foto" })
        assertEquals(1, ana.texts(id).count { it == "perdida" })
        assertTrue("Caio entrou em outro aparelho. O código de segurança mudou." in beto.texts(id))
        assertEquals(emptyMap<String, ByteArray>(), server.files)
        assertEquals(emptyList<EnvelopeDto>(), server.queue)
    }

    @Test
    fun `chaves estragadas de uma pessoa nao calam o grupo`() = runTest {
        val ana = Phone(this, server, "ana", "a1")
        val beto = Phone(this, server, "beto", "b1")
        val caio = Phone(this, server, "caio", "c1")
        runCurrent()
        caio.api.ruinKeys()
        ana.api.loseNextReply = true
        val names = listOf("beto", "caio")
        assertTrue(runCatching { ana.repository.createGroup("Praia", names) }.exceptionOrNull() is IOException)
        val id = ana.repository.createGroup("Praia", names) // o mesmo pedido, de novo
        runCurrent()
        assertEquals(1, ana.repository.chats.value.count { it.contact.isGroup })
        ana.say("oi", id)
        runCurrent()
        assertEquals("oi", beto.texts(id).last())
    }

    @Test
    fun `conversa gravada pela versao 0_7 continua abrindo`() {
        val saved = """{"id":"x","peer":{"id":"beto","username":"beto","name":"Beto"},"opened_at":1,"synced_id":3,
            "groups":{"1":"aa"},"peer_key":"k","needs_group":false,
            "candidate":{"generation":2,"client_id":"c","group_id":"g","peer_key":"k","welcome":"AAA="}}"""
        val chat = ApiJson.decodeFromString<StoredChat>(saved)
        assertFalse(chat.group)
        assertEquals(listOf("beto"), chat.people)
        assertEquals("k", chat.keyOf("beto"))
        assertEquals("aa", chat.groups[1])
    }

    // Apagar e fotos

    @Test
    fun `apagar para todos some dos dois lados e so vale para as proprias`() = runTest {
        val (ana, beto) = phones()
        ana.say("sem querer")
        ana.repository.sendFile(CHAT, photo("segredo"), "")
        beto.say("vi nada")
        advanceTimeBy(30_000)
        val path = (beto.file(beto.texts.indexOf("Foto")) as MediaFile.Ready).path
        fun Phone.id(text: String) = messages.first { it.content.summary() == text }.id

        ana.repository.eraseMessage(CHAT, ana.id("sem querer"), everyone = true)
        ana.repository.eraseMessage(CHAT, ana.id("Foto"), everyone = true)
        advanceTimeBy(30_000)
        for (phone in listOf(ana, beto)) {
            assertEquals(2, phone.messages.count { it.content is Content.Erased })
            assertTrue("vi nada" in phone.texts)
        }
        assertFalse(File(path).exists())
        assertEquals(1, beto.repository.chats.value.single().messages.count { it.mine })

        // A mensagem do outro só some aqui, mesmo pedindo para todos.
        ana.repository.eraseMessage(CHAT, ana.id("vi nada"), everyone = true)
        runCurrent()
        assertFalse("vi nada" in ana.texts)
        assertTrue("vi nada" in beto.texts)
    }

    @Test
    fun `apagar antes de sair nao manda nada`() = runTest {
        val (ana, beto) = phones()
        ana.say("oi")
        runCurrent()
        ana.api.drop()
        ana.say("melhor nao")
        runCurrent()
        val before = server.everything.size
        ana.repository.eraseMessage(CHAT, ana.messages.last().id, everyone = false)
        ana.api.online = true
        advanceTimeBy(60_000)
        assertEquals(before, server.everything.size)
        assertEquals(listOf("oi"), beto.texts)
        assertEquals(listOf("oi"), ana.texts)
    }

    @Test
    fun `conversa apagada volta quando alguem escreve`() = runTest {
        val (ana, beto) = phones()
        ana.say("um")
        beto.say("dois")
        runCurrent()
        beto.repository.clearChat(CHAT)
        runCurrent()
        assertEquals(0, beto.repository.chats.value.size)
        assertEquals(0, beto.store.load().chats.single().messages.size)
        assertEquals(2, ana.texts.size)

        beto.scope.cancel()
        val reaberto = Phone(this, server, "beto", "b1", beto.store, beto.api)
        runCurrent()
        assertEquals(0, reaberto.repository.chats.value.size)
        ana.say("tres")
        runCurrent()
        assertEquals(listOf("tres"), reaberto.texts)
        assertEquals(1, reaberto.repository.chats.value.single().unread)
        reaberto.repository.clearChat(CHAT)
        runCurrent()
        assertEquals(CHAT, reaberto.repository.startChat("ana"))
        runCurrent()
        assertEquals(emptyList<String>(), reaberto.texts)
    }

    @Test
    fun `mensagem de grupo leva a foto de quem escreveu`() = runTest {
        val (ana, others, id) = group("beto", "caio")
        val (beto, caio) = others.values.toList()
        beto.repository.setMyPhoto("rosto do beto".toByteArray())
        beto.say("cheguei", id)
        runCurrent()
        beto.say("cadê vocês?", id)
        caio.say("na fila", id)
        runCurrent()

        val (first, second, third) = ana.chat(id).messages.takeLast(3)
        assertEquals(listOf("beto", "beto", "caio"), listOf(first, second, third).map { it.authorId })
        assertEquals(listOf("rosto do beto", "rosto do beto", null), listOf(first, second, third).map { it.authorPhoto?.let { path -> File(path).readText() } })
        assertFalse(first.follows(ana.chat(id).messages.dropLast(3).last()))
        assertTrue(second.follows(first))
        assertFalse(third.follows(second))
        // Outra pessoa com o mesmo nome começa a própria fala.
        assertFalse(third.copy(author = second.author).follows(second))
        // As minhas não levam foto.
        assertEquals(null, beto.chat(id).messages.first { it.mine }.authorPhoto)
    }

    @Test
    fun `foto de perfil chega a quem ja conversa e ninguem mais ve`() = runTest {
        val (ana, beto) = phones()
        ana.repository.setMyPhoto("rosto da ana".toByteArray())
        advanceTimeBy(10_000)
        assertEquals(0, server.everything.size)
        fun face(phone: Phone) = phone.chat(CHAT).contact.photo?.let { File(it).readText() }
        beto.say("oi, quem e?")
        runCurrent()
        assertEquals(null, face(beto))

        ana.say("sou eu")
        runCurrent()
        assertEquals("rosto da ana", face(beto))
        assertEquals("rosto da ana", File(ana.repository.me.value.photo!!).readText())
        assertEquals(listOf("oi, quem e?", "sou eu"), beto.texts)
        assertEquals(1, beto.repository.chats.value.single().unread)
        assertTrue(server.everything.none { "rosto" in String(it.payload, Charsets.ISO_8859_1) })
        val sent = server.everything.size
        ana.say("de novo")
        runCurrent()
        assertEquals("a foto vai uma vez só", sent + 1, server.everything.size)

        ana.repository.setMyPhoto("cabelo novo".toByteArray())
        runCurrent()
        assertEquals("cabelo novo", face(beto))
        ana.repository.setMyPhoto(null)
        runCurrent()
        assertEquals(null, face(beto))
        assertEquals(null, ana.repository.me.value.photo)
        ana.repository.setMyPhoto(ByteArray(20_000))
        assertEquals(null, ana.repository.me.value.photo)

        // Um aparelho novo recebe a foto de novo, junto com a próxima mensagem.
        ana.repository.setMyPhoto("voltei".toByteArray())
        runCurrent()
        val novo = Phone(this, server, "beto", "b2")
        runCurrent()
        ana.say("e agora?")
        advanceTimeBy(120_000)
        assertEquals("voltei", face(novo))
    }

    @Test
    fun `foto do grupo aparece para todos e para quem entra`() = runTest {
        val (ana, others, id) = group("beto")
        val beto = others.getValue("beto")
        val caio = Phone(this, server, "caio", "caio-1")
        beto.repository.setGroupPhoto(id, "praia".toByteArray())
        runCurrent()
        fun picture(phone: Phone) = phone.chat(id).contact.photo?.let { File(it).readText() }
        assertEquals("praia", picture(ana))
        assertEquals("Beto mudou a foto do grupo.", ana.texts(id).last())
        assertEquals(0, ana.chat(id).unread)
        ana.repository.addMembers(id, listOf("caio"))
        runCurrent()
        assertEquals("praia", picture(caio))
        assertEquals(listOf("Você entrou no grupo."), caio.texts(id))
        ana.repository.setGroupPhoto(id, null)
        runCurrent()
        for (phone in listOf(ana, beto, caio)) assertEquals(null, picture(phone))

        ana.repository.clearChat(id)
        runCurrent()
        assertEquals(emptyList<String>(), ana.texts(id))
        ana.repository.leaveGroup(id)
        ana.repository.clearChat(id)
        runCurrent()
        assertTrue(ana.repository.chats.value.none { it.contact.id == id })
    }

    // Lugares do grupo

    private val home = Place(-23.5, -46.6)
    private fun Phone.spots(id: String) = chat(id).group!!.spots
    private fun Phone.spot(id: String) = spots(id).single()
    private fun Phone.tellers(id: String) = spot(id).tellers.map { it.name }

    /** O sistema deste aparelho diz onde ele está. */
    private suspend fun Phone.pass(inside: Boolean) = repository.passSpot(repository.watchedSpots.value.single().id, inside)

    @Test
    fun `chegada e saida so avisam por quem escolheu, e o servidor nao ve o lugar`() = runTest {
        val (ana, others, id) = group("beto", "caio")
        val (beto, caio) = others.values.toList()
        ana.repository.addSpot(id, " Casa da vó ", home, 200)
        runCurrent()
        assertEquals("Ana adicionou o lugar “Casa da vó”.", beto.texts(id).last())
        assertEquals("cadastrar um lugar não é novidade para avisar", 0, beto.chat(id).unread)
        for (phone in listOf(ana, beto, caio)) {
            assertEquals(home, phone.spot(id).place)
            assertEquals("ninguém avisa sem pedir", emptyList<String>(), phone.tellers(id))
            assertTrue(phone.repository.watchedSpots.value.isEmpty())
        }

        assertTrue(beto.repository.tellSpot(id, beto.spot(id).id, on = true))
        runCurrent()
        assertEquals(listOf("Você"), beto.tellers(id))
        assertEquals(listOf("Beto"), ana.tellers(id))
        assertEquals(200, beto.repository.watchedSpots.value.single().radius)

        // Já estava lá ao ligar: isso não é uma chegada.
        assertTrue(beto.pass(inside = true))
        assertFalse(beto.pass(inside = true))
        runCurrent()
        assertEquals(0, ana.chat(id).unread)
        assertTrue("mas o grupo vê que ele está lá", ana.spot(id).tellers.single().last!!.let { it.arrived && it.already })
        assertEquals(listOf("beto"), ana.chat(id).group!!.whereabouts().filter { it.here }.map { it.member.id })
        assertTrue(beto.pass(inside = false))
        assertFalse("o sistema pode repetir", beto.pass(inside = false))
        runCurrent()
        assertTrue(ana.texts(id).last().startsWith("Beto saiu de Casa da vó às "))
        assertEquals(1, ana.chat(id).unread)
        assertEquals(1, ana.chat(id).news.size)
        assertFalse(ana.spot(id).tellers.single().last!!.arrived)

        // Com o app fechado, quem acordou o aparelho manda o aviso.
        beto.foreground.value = false
        runCurrent()
        assertTrue(beto.pass(inside = true))
        assertTrue(beto.repository.deliverScheduled())
        runCurrent()
        assertTrue(caio.texts(id).last().startsWith("Beto chegou em Casa da vó às "))
        assertTrue(beto.texts(id).last().startsWith("Você chegou em Casa da vó"))
        assertEquals(0, beto.chat(id).unread)
        assertEquals(listOf(false, true), caio.chat(id).news.map { (it.content as Content.Pass).arrived })

        caio.repository.setAlerts(id, ChatAlerts(skipPasses = true))
        runCurrent()
        assertEquals("quem não quer saber não é avisado", 0, caio.chat(id).unread)
        assertTrue(server.everything.none { "Casa" in String(it.payload, Charsets.ISO_8859_1) })

        beto.foreground.value = true
        beto.repository.tellSpot(id, beto.spot(id).id, on = false)
        runCurrent()
        assertTrue(beto.repository.watchedSpots.value.isEmpty())
        assertFalse(beto.repository.passSpot("$id/${beto.spot(id).id}", inside = false))
        assertEquals(emptyList<String>(), ana.tellers(id))
    }

    @Test
    fun `quem entra conhece os lugares, e so quem pode os tira`() = runTest {
        val (ana, others, id) = group("beto")
        val beto = others.getValue("beto")
        val caio = Phone(this, server, "caio", "caio-1")
        beto.repository.addSpot(id, "Escola", home, 100)
        runCurrent()
        ana.repository.tellSpot(id, ana.spot(id).id, on = true)
        runCurrent()
        ana.pass(inside = false)
        ana.pass(inside = true)
        runCurrent()
        ana.repository.addMembers(id, listOf("caio"))
        runCurrent()
        assertEquals("Escola", caio.spot(id).name)
        assertEquals(listOf("Ana"), caio.tellers(id))
        assertEquals("quem entra vê quem está lá", ana.spot(id).tellers.single().last, caio.spot(id).tellers.single().last)
        assertEquals("a apresentação não aparece", listOf("Você entrou no grupo."), caio.texts(id))
        assertEquals(1, beto.spots(id).size)

        assertFalse(caio.spot(id).canRemove)
        caio.repository.removeSpot(id, caio.spot(id).id)
        runCurrent()
        assertEquals(1, ana.spots(id).size)

        // Quem cadastrou sai, e outra pessoa conta o lugar a quem chega depois.
        beto.repository.leaveGroup(id)
        runCurrent()
        val dora = Phone(this, server, "dora", "dora-1")
        ana.repository.addMembers(id, listOf("dora"))
        runCurrent()
        assertEquals("Escola", dora.spot(id).name)
        assertEquals(listOf("Ana"), dora.tellers(id))

        ana.repository.removeSpot(id, ana.spot(id).id)
        runCurrent()
        for (phone in listOf(ana, caio, dora)) assertTrue(phone.spots(id).isEmpty())
        assertEquals("Ana tirou o lugar “Escola”.", caio.texts(id).last())
        assertTrue(ana.repository.watchedSpots.value.isEmpty())
    }

    @Test
    fun `aparelho novo e quem sai do grupo param de avisar`() = runTest {
        val (ana, others, id) = group("beto", "caio")
        val (beto, caio) = others.values.toList()
        ana.repository.addSpot(id, "Casa", home, 200)
        runCurrent()
        for (phone in listOf(beto, caio)) phone.repository.tellSpot(id, phone.spot(id).id, on = true)
        runCurrent()
        assertEquals(setOf("Beto", "Caio"), ana.tellers(id).toSet())

        // O mesmo banco com outra sessão, como quem sai da conta e entra de novo.
        val novo = Phone(this, server, "beto", "beto-2", beto.store)
        runCurrent()
        ana.say("oi", id)
        advanceTimeBy(60_000)
        assertTrue(novo.repository.watchedSpots.value.isEmpty())
        assertFalse(novo.spot(id).telling)
        assertTrue(novo.texts(id).any { "não avisa mais" in it })
        assertEquals(listOf("Caio"), ana.tellers(id))

        // Um aparelho sem nada guardado também fica conhecendo o lugar.
        val vazio = Phone(this, server, "beto", "beto-3")
        ana.say("oi de novo", id)
        advanceTimeBy(60_000)
        assertEquals("Casa", vazio.spot(id).name)
        assertEquals(listOf("Caio"), vazio.tellers(id))

        caio.repository.leaveGroup(id)
        advanceTimeBy(60_000)
        assertTrue(caio.repository.watchedSpots.value.isEmpty())
        assertEquals(emptyList<String>(), ana.tellers(id))
    }

    /** Fecha o app e o abre de novo neste aparelho, já atualizado. */
    private fun TestScope.update(phone: Phone, user: String, device: String, change: (StoredChat) -> StoredChat): Phone {
        phone.scope.cancel()
        phone.store.age(change)
        return Phone(this, server, user, device, phone.store, phone.api).also { runCurrent() }
    }

    @Test
    fun `quem atualiza o app depois recebe os lugares que ja existiam`() = runTest {
        val (ana, others, id) = group("beto", "caio")
        val (beto, caio) = others.values.toList()
        ana.repository.addSpot(id, "Casa", home, 200)
        runCurrent()
        caio.repository.tellSpot(id, caio.spot(id).id, on = true)
        runCurrent()
        val texts = ana.texts(id)

        // A versão antiga ignorou o lugar e quem avisa nele.
        val novo = update(beto, "beto", "beto-1", { it.copy(spots = emptyList(), spotsAsked = false) })
        assertEquals("Casa", novo.spot(id).name)
        assertEquals(listOf("Caio"), novo.tellers(id))
        assertEquals("o pedido não aparece para ninguém", texts, ana.texts(id))
        assertEquals(0, novo.chat(id).unread)
        assertEquals(1, ana.spots(id).size)
        assertEquals(listOf("Caio"), ana.tellers(id))

        // Abrir de novo não pede outra vez.
        val sent = server.everything.size
        update(novo, "beto", "beto-1") { it }
        assertEquals(sent, server.everything.size)
    }

    @Test
    fun `quem cadastrou responde ao pedido de lugares com o app fechado`() = runTest {
        val (ana, others, id) = group("beto")
        ana.repository.addSpot(id, "Casa", home, 200)
        runCurrent()
        ana.foreground.value = false
        runCurrent()
        val novo = update(others.getValue("beto"), "beto", "beto-1") { it.copy(spots = emptyList(), spotsAsked = false) }
        assertTrue(novo.spots(id).isEmpty())
        assertEquals("o pedido não vira aviso", 0, ana.repository.fetch().size)
        runCurrent()
        assertEquals("Casa", novo.spot(id).name)
    }

    @Test
    fun `quem cadastrou atualiza por ultimo e conta os lugares de novo`() = runTest {
        val (ana, others, id) = group("beto")
        val beto = others.getValue("beto")
        ana.repository.addSpot(id, "Casa", home, 200)
        runCurrent()
        // O pedido de Beto chegou quando o app de Ana ainda não sabia responder.
        val novo = update(beto, "beto", "beto-1") { it.copy(spots = emptyList()) }
        assertTrue(novo.spots(id).isEmpty())
        update(ana, "ana", "a1") { it.copy(spotsAsked = false) }
        assertEquals("Casa", novo.spot(id).name)
    }

    // Backup

    private val password = "cavalo bateria grampo"

    @Test
    fun `aparelho novo recupera o historico com a senha`() = runTest {
        val (ana, others, id) = group("beto")
        val beto = others.getValue("beto")
        ana.say("texto antigo")
        ana.say("do grupo", id)
        runCurrent()
        beto.say("resposta antiga")
        runCurrent()
        ana.repository.sendFile(CHAT, photo("praia"), "Olha")
        ana.repository.setMyPhoto("rosto".toByteArray())
        ana.repository.send(ana.repository.openSelfChat(), "recado")
        advanceTimeBy(30_000)
        ana.repository.enableBackup(password)
        assertTrue(ana.repository.backup.value.enabled)
        val file = String(server.backups.getValue("ana"), Charsets.ISO_8859_1)
        assertTrue(listOf("antig", "recado", "rosto", "cavalo").none { it in file })
        beto.say("depois do backup")
        runCurrent()
        val code = ana.repository.securityCode(CHAT)

        val novo = Phone(this, server, "ana", "a2")
        runCurrent()
        assertTrue(novo.repository.backup.value.offer)
        beto.say("antes de restaurar")
        beto.say("no grupo tambem", id)
        advanceTimeBy(120_000)
        assertEquals(listOf("antes de restaurar"), novo.texts)

        assertFalse(novo.repository.restoreBackup("cavalo bateria grampa"))
        assertFalse(novo.repository.backup.value.enabled)
        novo.store.restoring = true
        assertTrue(novo.repository.restoreBackup(password))
        novo.store.restoring = false
        advanceTimeBy(120_000)

        assertEquals(listOf("texto antigo", "resposta antiga", "Olha", "antes de restaurar"), novo.texts)
        assertEquals(MediaFile.Gone, novo.file(2))
        assertEquals("Praia", novo.chat(id).contact.name)
        assertEquals(listOf("Você criou o grupo “Praia”.", "do grupo", "no grupo tambem"), novo.texts(id))
        assertTrue(novo.chat(id).group!!.iAmAdmin)
        assertEquals("recado", novo.repository.chats.value.first { it.contact.isSelf }.messages.single().content.summary())
        assertEquals("rosto", File(novo.repository.me.value.photo!!).readText())
        assertTrue(novo.repository.backup.value.enabled)
        assertFalse(novo.repository.backup.value.offer)
        assertNotEquals(code, novo.repository.securityCode(CHAT))

        // Nada antigo é mandado de novo, e a conversa segue.
        assertEquals(1, beto.texts.count { it == "texto antigo" })
        novo.say("estou de volta")
        advanceTimeBy(60_000)
        assertEquals("estou de volta", beto.texts.last())
        novo.scope.cancel()
        val reaberto = Phone(this, server, "ana", "a2", novo.store, novo.api)
        runCurrent()
        assertEquals(novo.texts, reaberto.texts)
    }

    @Test
    fun `backup se repete por dia e nunca troca um antigo por um vazio`() = runTest {
        val (ana, beto) = phones()
        ana.say("um")
        runCurrent()
        assertFalse(ana.repository.backup.value.offer)
        ana.repository.enableBackup(password)
        val first = server.backups.getValue("ana")
        ana.say("dois")
        advanceTimeBy(23L * 60 * 60 * 1_000)
        assertTrue(first === server.backups["ana"])
        advanceTimeBy(2L * 60 * 60 * 1_000)
        assertFalse(first === server.backups["ana"])

        ana.repository.changeBackupPassword("outra senha bem longa")
        val last = server.backups.getValue("ana")
        val novo = Phone(this, server, "ana", "a2")
        runCurrent()
        novo.repository.skipRestore()
        advanceTimeBy(3L * 24 * 60 * 60 * 1_000)
        assertTrue(last === server.backups["ana"])
        assertFalse(novo.repository.backup.value.offer)
        assertNotNull(novo.repository.backup.value.remoteAt)
        novo.store.restoring = true
        assertFalse(novo.repository.restoreBackup(password))
        assertTrue(novo.repository.restoreBackup("outra senha bem longa"))
        runCurrent()
        assertEquals(listOf("um", "dois"), novo.texts)

        server.backups["ana"] = last.copyOf().also { it[it.size - 5]++ }
        assertTrue(runCatching { novo.repository.restoreBackup("outra senha bem longa") }.exceptionOrNull() is ApiException)
        novo.repository.disableBackup()
        assertEquals(null, server.backups["ana"])
        assertFalse(novo.repository.backup.value.enabled)
        assertEquals(listOf("um", "dois"), beto.texts)
    }

    @Test
    fun `senha fraca de backup e recusada`() {
        for (weak in listOf("curta", "aaaaaaaaaaaa", "12345678901")) assertNotNull(weak, backupPasswordProblem(weak))
        assertEquals(null, backupPasswordProblem(password))
    }

    // Momentos

    private fun Phone.shown() = repository.moments.value

    @Test
    fun `momento chega cifrado a quem ja conversa e some em um dia`() = runTest {
        val (ana, beto) = phones()
        ana.repository.postMoment(photo("cedo demais"), "")
        runCurrent()
        assertEquals("sem conversa, ninguém recebe", 0, beto.shown().size)
        ana.repository.deleteMoment(ana.shown().single().moments.single().id)
        ana.say("oi")
        runCurrent()
        assertEquals(listOf(true), ana.repository.momentAudience.value.map { it.included })
        val wakes = server.wakes

        ana.api.loseNextReply = true
        ana.repository.postMoment(photo("praia"), " Olha o mar ")
        advanceTimeBy(20_000)
        val group = beto.shown().single()
        val moment = group.moments.single()
        assertEquals("Olha o mar", moment.caption)
        assertEquals("praia", File((moment.photo as MediaFile.Ready).path).readText())
        assertFalse(group.allSeen)
        assertEquals("não acorda ninguém", wakes, server.wakes)
        assertEquals(listOf("oi"), beto.texts)
        assertEquals(1, beto.chat(CHAT).unread)
        assertTrue(server.moments.values.none { "praia" in String(it, Charsets.ISO_8859_1) })
        assertTrue(server.everything.none { "mar" in String(it.payload, Charsets.ISO_8859_1) })

        // Ver não faz quem viu passar a mostrar os próprios momentos a quem publicou.
        beto.repository.markMomentSeen(moment.id)
        runCurrent()
        assertTrue(beto.shown().single().allSeen)
        assertEquals(1, ana.shown().single().moments.single().viewers.size)
        assertEquals(0, beto.repository.momentAudience.value.size)

        advanceTimeBy(25L * 60 * 60 * 1_000)
        assertEquals(0, ana.shown().size)
        assertEquals(0, beto.shown().size)
        assertFalse(File((moment.photo as MediaFile.Ready).path).exists())
    }

    @Test
    fun `apagar um momento tira de todos e quem foi escondido nao recebe`() = runTest {
        val (ana, beto) = phones()
        ana.say("oi")
        runCurrent()
        ana.repository.postMoment(photo("um"), "")
        ana.repository.postMoment(photo("dois"), "")
        advanceTimeBy(10_000)
        assertEquals(2, beto.shown().single().moments.size)
        val first = beto.shown().single().moments.first()
        // Pedir para apagar o momento de outra pessoa não faz nada.
        beto.repository.deleteMoment(first.id)
        runCurrent()
        assertEquals(2, beto.shown().single().moments.size)
        ana.repository.deleteMoment(first.id)
        runCurrent()
        assertEquals(1, beto.shown().single().moments.size)
        assertEquals(1, server.moments.size)
        assertFalse(File((first.photo as MediaFile.Ready).path).exists())

        ana.repository.showMomentsTo(CHAT, false)
        ana.repository.postMoment(photo("tres"), "")
        advanceTimeBy(10_000)
        assertEquals(2, ana.shown().single().moments.size)
        assertEquals(1, beto.shown().single().moments.size)

        // Sem rede: espera e publica depois, sem perder nada ao fechar o app.
        ana.repository.showMomentsTo(CHAT, true)
        ana.api.drop()
        ana.repository.postMoment(photo("quatro"), "")
        runCurrent()
        assertTrue(ana.shown().single().moments.last().sending)
        ana.scope.cancel()
        ana.api.online = true
        val reaberto = Phone(this, server, "ana", "a1", ana.store, ana.api, ana.media)
        advanceTimeBy(60_000)
        assertFalse(reaberto.shown().single().moments.last().sending)
        assertEquals(2, beto.shown().single().moments.size)
    }

    // Responder, reagir e agendar

    @Test
    fun `resposta cita a mensagem e acompanha o que acontece com ela`() = runTest {
        val (ana, beto) = phones()
        ana.say("vamos a praia?")
        runCurrent()
        val id = beto.messages.single().id
        beto.repository.send(CHAT, "bora", replyTo = id)
        runCurrent()
        for ((phone, author) in listOf(ana to "Você", beto to "Ana")) {
            val reply = phone.messages.last().replyTo!!
            assertEquals(listOf(author.lowercase(), "vamos a praia?", id), listOf(reply.author.lowercase(), reply.text, reply.id))
        }
        ana.repository.eraseMessage(CHAT, id, everyone = true)
        runCurrent()
        assertEquals("Mensagem apagada", beto.messages.last().replyTo!!.text)

        // Quem limpou a conversa ainda entende a resposta, pelo texto que veio nela.
        beto.say("levo o gelo")
        runCurrent()
        val ice = ana.messages.last().id
        beto.repository.clearChat(CHAT)
        ana.repository.send(CHAT, "boa", replyTo = ice)
        runCurrent()
        val reply = beto.messages.last().replyTo!!
        assertEquals("levo o gelo", reply.text)
        assertEquals("Você", reply.author)
        assertEquals(null, reply.id)
    }

    @Test
    fun `cada pessoa tem uma reacao por mensagem e nada acorda o aparelho`() = runTest {
        val (ana, others, id) = group("beto", "caio")
        val (beto, caio) = others.values.toList()
        ana.say("passei!", id)
        runCurrent()
        val message = ana.chat(id).messages.last().id
        val wakes = server.wakes
        fun Phone.reactions() = chat(id).messages.first { it.id == message }.reactions.map { "${it.name}:${it.emoji}" }.toSet()
        beto.repository.react(id, message, "🎉")
        caio.repository.react(id, message, "❤️")
        runCurrent()
        assertEquals(setOf("Beto:🎉", "Caio:❤️"), ana.reactions())
        beto.repository.react(id, message, "😂")
        caio.repository.react(id, message, null)
        runCurrent()
        assertEquals(setOf("Beto:😂"), ana.reactions())
        assertEquals(setOf("Você:😂"), beto.reactions())
        assertEquals(setOf("Beto:😂"), caio.reactions())
        assertEquals(wakes, server.wakes)
        assertEquals(0, ana.chat(id).unread)
        beto.repository.react(id, message, "texto que nao devia")
        runCurrent()
        assertEquals(setOf("Beto:😂"), ana.reactions())

        ana.scope.cancel()
        val reaberto = Phone(this, server, "ana", "a1", ana.store, ana.api)
        runCurrent()
        assertEquals(setOf("Beto:😂"), reaberto.reactions())
    }

    @Test
    fun `resposta a um momento cai na conversa`() = runTest {
        val (ana, beto) = phones()
        ana.say("oi")
        runCurrent()
        ana.repository.postMoment(photo("praia"), "Fim de tarde")
        advanceTimeBy(10_000)
        beto.repository.replyToMoment(beto.shown().single().moments.single().id, "que lindo")
        runCurrent()
        assertEquals("que lindo", ana.texts.last())
        assertEquals("Momento: Fim de tarde", ana.messages.last().replyTo!!.text)
        assertEquals("Você", ana.messages.last().replyTo!!.author)
    }

    @Test
    fun `mensagem agendada sai na hora mesmo com o app fechado e uma vez so`() = runTest {
        val (ana, beto) = phones()
        ana.say("oi")
        runCurrent()
        val start = 1_000_000_000L + currentTime
        ana.repository.schedule(CHAT, " parabens! ", start + 3_600_000)
        ana.repository.schedule(CHAT, "cancelada", start + 1_800_000)
        ana.repository.schedule(CHAT, "adiantada", start + 9_000_000)
        runCurrent()
        val waiting = ana.repository.scheduled.value.getValue(CHAT)
        assertEquals(listOf("cancelada", "parabens!", "adiantada"), waiting.map { it.text })
        ana.repository.cancelScheduled(waiting[0].id)
        ana.repository.sendScheduledNow(waiting[2].id)
        advanceTimeBy(3_500_000)
        assertEquals(listOf("oi", "adiantada"), beto.texts)

        // O app é encerrado; o alarme abre de novo, sem tela, e o primeiro envio perde a resposta.
        ana.scope.cancel()
        val acordado = Phone(this, server, "ana", "a1", ana.store, ana.api)
        acordado.foreground.value = false
        assertTrue(acordado.repository.deliverScheduled())
        assertEquals(1, acordado.repository.scheduled.value.size)
        advanceTimeBy(200_000)
        assertEquals("ainda não abriu sozinho", 2, beto.texts.size)
        ana.api.loseNextReply = true
        val first = runCatching { acordado.repository.deliverScheduled() }.getOrDefault(false)
        assertFalse(first)
        assertTrue(acordado.repository.deliverScheduled())
        runCurrent()
        assertEquals(listOf("oi", "adiantada", "parabens!"), beto.texts)
        assertEquals(listOf("oi", "adiantada", "parabens!"), acordado.texts)
        assertEquals(0, acordado.repository.scheduled.value.size)
    }

    private fun TestScope.talk(ana: Phone, beto: Phone) {
        ana.calls.call(CHAT)
        runCurrent()
        beto.calls.answer()
        runCurrent()
        for (phone in listOf(ana, beto)) phone.peers.last().onConnected(true)
        runCurrent()
    }

    @Test
    fun `chamada toca, conecta e fica no historico dos dois`() = runTest {
        val (ana, beto) = phones()
        ana.calls.call(CHAT)
        runCurrent()
        assertEquals(Phase.Calling to Phase.Incoming, ana.phase to beto.phase)
        assertEquals("Ana", beto.calls.state.value!!.contact.name)
        assertEquals(1 to 1, server.wakes to server.rings)
        assertTrue(beto.peers.isEmpty()) // nada se conecta antes de atender

        beto.calls.answer()
        runCurrent()
        assertEquals(listOf("oferta-ana-0-1"), beto.peers.single().heard)
        assertEquals(listOf("resposta-beto"), ana.peers.single().heard)
        assertEquals(Phase.Connecting to Phase.Connecting, ana.phase to beto.phase)
        for (phone in listOf(ana, beto)) phone.peers.single().onConnected(true)
        runCurrent()
        assertEquals(Phase.Active to Phase.Active, ana.phase to beto.phase)
        ana.calls.mute(true)
        advanceTimeBy(83_000)
        runCurrent()
        assertTrue(ana.peers.single().muted)

        beto.calls.hangUp()
        runCurrent()
        assertEquals(CallOutcome.Answered to CallOutcome.Answered, ana.outcome to beto.outcome)
        assertTrue(ana.peers.single().closed && beto.peers.single().closed)
        for (phone in listOf(ana, beto)) assertEquals(listOf("Chamada de voz, 1:23"), phone.texts)
        assertEquals(CallDirection.Outgoing, ana.repository.calls.value.single().direction)
        assertEquals(CallDirection.Incoming, beto.repository.calls.value.single().direction)
        assertEquals(0, beto.chat(CHAT).unread)
        assertTrue(server.everything.none { "oferta" in String(it.payload, Charsets.ISO_8859_1) })

        advanceTimeBy(CallCenter.GOODBYE + 1)
        assertEquals(null to null, ana.phase to beto.phase)
        assertEquals(1, server.wakes)
        ana.say("foi bom falar")
        runCurrent()
        assertEquals("foi bom falar", beto.texts.last())
    }

    @Test
    fun `recusar, desistir e nao atender`() = runTest {
        val (ana, beto) = phones()
        ana.calls.call(CHAT)
        runCurrent()
        beto.calls.hangUp()
        runCurrent()
        assertEquals(CallOutcome.Declined to CallOutcome.Declined, ana.outcome to beto.outcome)
        assertEquals(0, beto.chat(CHAT).unread)

        ana.calls.call(CHAT)
        runCurrent()
        assertEquals(Phase.Incoming, beto.phase)
        ana.calls.hangUp()
        runCurrent()
        assertEquals(CallOutcome.Missed to CallOutcome.Missed, ana.outcome to beto.outcome)
        assertEquals(1, beto.chat(CHAT).unread)
        beto.repository.markRead(CHAT)
        runCurrent()
        assertEquals(0, beto.chat(CHAT).unread)

        ana.calls.call(CHAT)
        advanceTimeBy(CallCenter.NO_ANSWER + 1)
        runCurrent()
        assertEquals(CallOutcome.Missed to CallOutcome.Missed, ana.outcome to beto.outcome)
        assertEquals(listOf("Chamada de voz recusada", "Chamada de voz sem resposta", "Chamada de voz sem resposta"), ana.texts)
        assertEquals(listOf("Chamada de voz recusada", "Chamada de voz perdida", "Chamada de voz perdida"), beto.texts)
        assertEquals(CallDirection.Missed, beto.repository.calls.value.first().direction)
    }

    @Test
    fun `os dois ligam ao mesmo tempo e caem na mesma chamada`() = runTest {
        val (ana, beto) = phones()
        ana.say("oi")
        runCurrent()
        ana.calls.call(CHAT)
        beto.calls.call(CHAT)
        runCurrent()
        assertEquals(Phase.Connecting to Phase.Connecting, ana.phase to beto.phase)
        assertEquals(ana.calls.state.value!!.id, beto.calls.state.value!!.id)
        assertNotEquals(ana.calls.state.value!!.outgoing, beto.calls.state.value!!.outgoing)
        for (phone in listOf(ana, beto)) phone.peers.last().onConnected(true)
        runCurrent()
        ana.calls.hangUp()
        runCurrent()
        for (phone in listOf(ana, beto)) assertEquals(listOf("oi", "Chamada de voz, 0:00"), phone.texts)
    }

    @Test
    fun `quem esta em chamada aparece ocupado`() = runTest {
        val (ana, beto) = phones()
        val caio = Phone(this, server, "caio", "c1")
        runCurrent()
        val other = server.pair("beto", "caio")
        beto.api.deliver(EventDto.Members(other))
        caio.api.deliver(EventDto.Members(other))
        runCurrent()
        talk(ana, beto)
        caio.calls.call(other)
        runCurrent()
        assertEquals(CallOutcome.Busy, caio.outcome)
        assertEquals(Phase.Active to Phase.Active, ana.phase to beto.phase)
        assertEquals(listOf("Chamada de voz perdida"), beto.texts(other))
        assertEquals(1, beto.chat(other).unread)
    }

    @Test
    fun `queda curta se refaz e a longa encerra`() = runTest {
        val (ana, beto) = phones()
        talk(ana, beto)
        for (phone in listOf(ana, beto)) phone.peers.last().onConnected(false)
        runCurrent()
        assertEquals(Phase.Reconnecting to Phase.Reconnecting, ana.phase to beto.phase)
        advanceTimeBy(CallCenter.SHORT_LOSS + 1)
        runCurrent()
        assertEquals("oferta-ana-0-2", beto.peers.single().heard.last())
        assertEquals(2, ana.peers.single().heard.size)
        for (phone in listOf(ana, beto)) phone.peers.last().onConnected(true)
        runCurrent()
        advanceTimeBy(60_000)
        assertEquals(Phase.Active to Phase.Active, ana.phase to beto.phase)

        ana.peers.last().onConnected(false)
        advanceTimeBy(CallCenter.RECOVERY + 1)
        runCurrent()
        assertEquals(CallOutcome.Answered to CallOutcome.Answered, ana.outcome to beto.outcome)
    }

    @Test
    fun `chamada de video avisa quem recebe e so filma com a tela aberta`() = runTest {
        val (ana, beto) = phones()
        ana.calls.onScreen("tela", true)
        beto.calls.onScreen("tela", true)
        ana.calls.call(CHAT, video = true)
        runCurrent()
        assertTrue(ana.call.camera && ana.call.speaker && ana.peers.single().camera)
        assertEquals("Chamada de vídeo", beto.call.status())
        assertTrue(beto.call.video && !beto.call.camera)

        // Atender sem câmera não mostra ninguém por engano.
        beto.calls.answer(camera = false)
        runCurrent()
        assertTrue(!beto.peers.single().camera && beto.call.speaker)
        for (phone in listOf(ana, beto)) phone.peers.single().onConnected(true)
        beto.peers.single().events.theirCamera(true)
        beto.calls.camera(true)
        runCurrent()
        assertTrue(beto.call.theirCamera && beto.call.canVideo && beto.peers.single().camera)

        ana.calls.onScreen("tela", false)
        runCurrent()
        assertEquals(listOf(true, false), ana.peers.single().told)
        ana.peers.single().events.cameraFailed() // o Android a desligou junto com a tela
        ana.calls.onScreen("tela", true)
        runCurrent()
        assertTrue(ana.call.camera && ana.peers.single().camera)
        ana.peers.single().events.cameraFailed()
        runCurrent()
        assertTrue(!ana.call.camera && ana.call.cameraFailed && !ana.peers.single().camera)

        advanceTimeBy(5_000)
        ana.calls.hangUp()
        runCurrent()
        for (phone in listOf(ana, beto)) {
            assertEquals("Chamada de vídeo, 0:05", phone.texts.single())
            assertTrue(phone.repository.calls.value.single().video)
        }
    }

    @Test
    fun `ligar a camera no meio de uma chamada de voz`() = runTest {
        val (ana, beto) = phones()
        beto.headset = true
        for (phone in listOf(ana, beto)) phone.calls.onScreen("tela", true)
        talk(ana, beto)
        assertTrue(!ana.call.video && !ana.call.speaker && !ana.peers.single().camera)
        ana.peers.single().events.theirCamera(true)
        beto.calls.camera(true)
        runCurrent()
        // O som não muda sozinho para quem pode estar com o celular na orelha, nem para quem usa fone.
        assertTrue(ana.call.theirCamera && !ana.call.speaker && !beto.call.speaker)
        ana.calls.camera(true)
        runCurrent()
        assertTrue(ana.call.speaker)
        beto.calls.hangUp()
        runCurrent()
        assertEquals("Chamada de vídeo, 0:00", ana.texts.single())
    }

    @Test
    fun `os dois ligam com video ao mesmo tempo`() = runTest {
        val (ana, beto) = phones()
        for (phone in listOf(ana, beto)) phone.calls.onScreen("tela", true)
        ana.calls.call(CHAT, video = true)
        beto.calls.call(CHAT, video = true)
        runCurrent()
        assertEquals(ana.call.id, beto.call.id)
        for (phone in listOf(ana, beto)) assertTrue(phone.call.video && phone.call.camera && phone.peers.last().camera)
    }

    @Test
    fun `chamada perdida com o app fechado nao toca depois`() = runTest {
        val (ana, beto) = phones()
        beto.foreground.value = false
        beto.api.drop()
        runCurrent()
        ana.calls.call(CHAT)
        runCurrent()
        ana.calls.hangUp()
        runCurrent()
        beto.api.online = true
        val news = beto.repository.fetch()
        runCurrent()
        assertEquals(null, beto.phase)
        assertEquals("Chamada de voz perdida", news.single().messages.last().content.summary())
        assertEquals(1, news.single().unread)

        // Uma que ainda está chamando toca.
        ana.calls.call(CHAT)
        advanceTimeBy(3_000)
        runCurrent()
        beto.repository.fetch()
        runCurrent()
        assertEquals(Phase.Incoming, beto.phase)
    }

    @Test
    fun `sem rede a chamada nao sai, e a desistencia nao toca depois`() = runTest {
        val (ana, beto) = phones()
        ana.api.drop()
        runCurrent()
        ana.calls.call(CHAT)
        runCurrent()
        assertEquals(CallOutcome.Failed, ana.outcome)
        ana.api.online = true
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(null, beto.phase)
        assertEquals(emptyList<String>(), beto.texts)
        assertEquals(listOf("Chamada de voz não completada"), ana.texts)
    }

    /** Um grupo com todo mundo e as chaves já trocadas. */
    private fun TestScope.callGroup(vararg names: String): Pair<String, List<Phone>> {
        val phones = names.map { Phone(this, server, it, "${it}1") }
        runCurrent()
        var id = ""
        phones[0].scope.launch { id = phones[0].repository.createGroup("Praia", names.drop(1)) }
        runCurrent()
        phones[0].say("oi", id)
        runCurrent()
        for (phone in phones.drop(1)) phone.repository.markRead(id)
        runCurrent()
        return id to phones
    }

    /** Liga de verdade as conexões que os dois lados já combinaram. */
    private fun TestScope.connect(phones: List<Phone>) {
        for (phone in phones) phone.rooms.lastOrNull()?.open?.values?.filter { it.heard.isNotEmpty() }?.forEach { it.events.connected(true) }
        runCurrent()
    }

    @Test
    fun `chamada em grupo liga cada par e acaba quando sobra um`() = runTest {
        val (id, phones) = callGroup("ana", "beto", "caio")
        val (ana, beto, caio) = phones
        val wakes = server.wakes
        beto.calls.call(id)
        runCurrent()
        assertEquals(Phase.Calling, beto.phase)
        assertEquals(Phase.Incoming to Phase.Incoming, ana.phase to caio.phase)
        assertEquals("Chamada de voz de Beto", ana.call.status())
        assertEquals("Praia", ana.call.contact.name)

        ana.calls.answer()
        runCurrent()
        connect(phones)
        assertEquals(Phase.Active to Phase.Active, ana.phase to beto.phase)
        caio.calls.answer()
        runCurrent()
        connect(phones)
        assertEquals(setOf("Beto", "Caio"), ana.inCall)
        assertEquals(setOf("Ana", "Caio"), beto.inCall)
        assertEquals(setOf("Ana", "Beto"), caio.inCall)
        // Quem tem o menor id propõe, e ninguém ouve o que era de outro par.
        assertEquals(listOf("resposta-beto"), ana.room.links.getValue("beto").heard)
        assertEquals(listOf("oferta-ana-1"), beto.room.links.getValue("ana").heard)
        assertEquals(listOf("oferta-beto-1"), caio.room.links.getValue("beto").heard)
        assertEquals(2, ana.room.people)
        assertEquals(wakes + 1 to 1, server.wakes to server.rings) // só o convite acorda os aparelhos
        assertTrue(server.everything.none { "oferta" in String(it.payload, Charsets.ISO_8859_1) })

        advanceTimeBy(60_000)
        ana.calls.hangUp()
        runCurrent()
        assertEquals(setOf("Caio"), beto.inCall)
        assertTrue(ana.room.closed && beto.room.links.getValue("ana").closed)
        assertEquals(setOf("beto", "caio"), ana.calls.ongoing.value.getValue(id).people)
        caio.calls.hangUp()
        runCurrent()
        assertEquals(CallOutcome.Answered, beto.outcome)
        for (phone in phones) {
            assertEquals("Chamada de voz, 1:00", phone.texts(id).last())
            assertEquals(0, phone.chat(id).unread)
            assertTrue(phone.calls.ongoing.value.isEmpty())
        }
    }

    @Test
    fun `quem perde ou recusa pode entrar depois`() = runTest {
        val (id, phones) = callGroup("ana", "beto", "caio")
        val (ana, beto, caio) = phones
        ana.calls.call(id)
        runCurrent()
        beto.calls.answer()
        runCurrent()
        connect(phones)
        advanceTimeBy(CallCenter.NO_ANSWER + 1)
        runCurrent()
        assertEquals(CallOutcome.Missed, caio.outcome)
        assertEquals("Chamada de voz perdida", caio.texts(id).last())
        assertEquals(1, caio.chat(id).unread)

        // Muito depois, o grupo ainda sabe da chamada.
        advanceTimeBy(20 * 60_000)
        runCurrent()
        assertEquals(setOf("ana", "beto"), caio.calls.ongoing.value.getValue(id).people)
        caio.calls.call(id)
        runCurrent()
        assertEquals(ana.call.id, caio.call.id)
        connect(phones)
        assertEquals(setOf("Ana", "Beto"), caio.inCall)
        advanceTimeBy(5_000)
        caio.calls.hangUp()
        runCurrent()
        assertEquals("Chamada de voz, 0:05", caio.texts(id).last())
        assertEquals(0, caio.chat(id).unread)
        assertEquals(1, caio.repository.calls.value.size)

        // Sair e voltar soma na mesma chamada.
        advanceTimeBy(CallCenter.GOODBYE + 1)
        caio.calls.call(id)
        runCurrent()
        connect(phones)
        assertEquals(setOf("Beto", "Caio"), ana.inCall)
        advanceTimeBy(5_000)
        caio.calls.hangUp()
        runCurrent()
        assertEquals("Chamada de voz, 0:10", caio.texts(id).last())
    }

    @Test
    fun `duas pessoas chamam o grupo ao mesmo tempo`() = runTest {
        val (id, phones) = callGroup("ana", "beto", "caio")
        val (ana, beto, caio) = phones
        ana.calls.call(id)
        beto.calls.call(id)
        runCurrent()
        connect(phones)
        assertEquals(ana.call.id, beto.call.id)
        assertEquals(Phase.Active to Phase.Active, ana.phase to beto.phase)
        assertEquals(Phase.Incoming to ana.call.id, caio.phase to caio.call.id)
        caio.calls.answer()
        runCurrent()
        connect(phones)
        assertEquals(setOf("Ana", "Beto"), caio.inCall)
    }

    @Test
    fun `ninguem do grupo atende, e quem chamou desiste`() = runTest {
        val (id, phones) = callGroup("ana", "beto", "caio")
        val (ana, beto, caio) = phones
        ana.calls.call(id)
        runCurrent()
        beto.calls.hangUp()
        runCurrent()
        assertEquals(Phase.Calling to Phase.Incoming, ana.phase to caio.phase)
        ana.calls.hangUp()
        runCurrent()
        assertEquals(CallOutcome.Missed to CallOutcome.Missed, ana.outcome to caio.outcome)
        assertEquals("Chamada de voz recusada", beto.texts(id).last())
        assertTrue(caio.calls.ongoing.value.isEmpty())

        // Sem rede, nada sai, nem depois.
        advanceTimeBy(CallCenter.GOODBYE + 1)
        ana.api.drop()
        runCurrent()
        ana.calls.call(id)
        runCurrent()
        assertEquals(CallOutcome.Failed, ana.outcome)
        ana.api.online = true
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(null to null, beto.phase to caio.phase)
    }

    @Test
    fun `quem some da chamada volta sozinho ou sai dela`() = runTest {
        val (id, phones) = callGroup("ana", "beto", "caio")
        val (ana, beto, caio) = phones
        ana.calls.call(id)
        runCurrent()
        for (phone in listOf(beto, caio)) phone.calls.answer()
        runCurrent()
        connect(phones)
        ana.room.open.getValue("caio").events.connected(false)
        caio.room.open.getValue("ana").events.connected(false)
        advanceTimeBy(CallCenter.SHORT_LOSS + 1)
        runCurrent()
        assertEquals(Phase.Active, ana.phase) // o Beto segue ouvindo
        assertEquals("oferta-ana-2", caio.room.open.getValue("ana").heard.last())
        connect(phones)
        assertEquals(setOf("Beto", "Caio"), ana.inCall)

        // O aparelho do Caio desligou de repente.
        caio.api.drop()
        caio.scope.cancel()
        ana.room.open.getValue("caio").events.connected(false)
        beto.room.open.getValue("caio").events.connected(false)
        advanceTimeBy(CallCenter.RECOVERY + 1)
        runCurrent()
        assertEquals(listOf("Beto"), ana.call.people.map { it.name })
        assertEquals(1, ana.room.people)
        assertEquals(Phase.Active to Phase.Active, ana.phase to beto.phase)
    }

    @Test
    fun `quem sai do grupo sai da chamada`() = runTest {
        val (id, phones) = callGroup("ana", "beto", "caio")
        val (ana, beto, caio) = phones
        ana.calls.call(id)
        runCurrent()
        for (phone in listOf(beto, caio)) phone.calls.answer()
        runCurrent()
        connect(phones)
        ana.scope.launch { ana.repository.removeMember(id, "caio") }
        runCurrent()
        assertEquals(setOf("Beto"), ana.inCall)
        assertEquals(setOf("Ana"), beto.inCall)
        assertTrue(ana.room.links.getValue("caio").closed && beto.room.links.getValue("caio").closed)
        assertTrue(caio.room.closed)
        assertEquals(Phase.Ended, caio.phase)
    }

    @Test
    fun `o video do grupo tem limite de pessoas`() = runTest {
        val (id, phones) = callGroup("ana", "beto", "caio", "duda", "enzo")
        for (phone in phones) phone.calls.onScreen("tela", true)
        phones[0].calls.call(id, video = true)
        runCurrent()
        val inside = phones.take(MAX_WITH_VIDEO)
        for (phone in inside.drop(1)) phone.calls.answer(camera = true)
        runCurrent()
        connect(phones)
        assertTrue(inside.all { it.room.camera && it.call.speaker && it.inCall.size == 3 })
        val enzo = phones.last()
        enzo.calls.answer()
        runCurrent()
        assertEquals("A chamada já está cheia", enzo.call.status())
        assertTrue(enzo.rooms.isEmpty())

        // Se alguém entra mesmo assim, o vídeo dá lugar à voz.
        inside.forEach { it.calls.hangUp() }
        advanceTimeBy(CallCenter.NO_ANSWER)
        runCurrent()
        phones[0].calls.call(id)
        runCurrent()
        for (phone in inside.drop(1)) phone.calls.answer()
        runCurrent()
        connect(phones)
        phones[0].calls.camera(true)
        enzo.calls.answer()
        runCurrent()
        connect(phones)
        assertEquals(4, phones[0].inCall.size)
        assertTrue(!phones[0].room.camera && !phones[0].call.camera && phones[0].call.crowded)
        phones[1].calls.camera(true)
        runCurrent()
        assertFalse(phones[1].call.camera)
    }

    @Test
    fun `bloquear vale no aparelho e volta do servidor`() = runTest {
        val (_, beto) = phones()
        beto.repository.setBlocked(CHAT, true)
        runCurrent()
        assertTrue(beto.chat(CHAT).contact.blocked)
        assertEquals(setOf("beto" to "ana"), server.blocks)
        // Outro aparelho da mesma conta fica sabendo pelo servidor.
        val other = Phone(this, server, "beto", "b2")
        runCurrent()
        assertTrue(other.chat(CHAT).contact.blocked)
        other.repository.setBlocked(CHAT, false)
        runCurrent()
        assertTrue(other.chat(CHAT).contact.reachable)
        assertTrue(server.blocks.isEmpty())
    }

    @Test
    fun `denuncia leva so as mensagens da outra pessoa e so quando se escolhe`() = runTest {
        val (ana, beto) = phones()
        repeat(7) { ana.say("ofensa $it") }
        runCurrent()
        beto.say("para com isso")
        runCurrent()
        val report = { message: String?, recent: Boolean -> ReportDraft(CHAT, null, message, ReportReason.Harassment, "", recent) }
        beto.repository.report(report(null, false))
        beto.repository.report(report(null, true))
        beto.repository.report(report(beto.chat(CHAT).messages.find { it.content.summary() == "ofensa 1" }!!.id, false))
        assertEquals(listOf("ana", "ana", "ana"), server.reports.map { it.userId })
        assertEquals(
            listOf(emptyList(), (2..6).map { "ofensa $it" }, listOf("ofensa 1")),
            server.reports.map { sent -> sent.messages.map { it.text } },
        )
    }

    private fun document(name: String, bytes: ByteArray) =
        FileDraft(FileType.File, File.createTempFile("documento", null).apply { writeBytes(bytes) }.path, name = name)

    @Test
    fun `arquivo grande vai em partes e continua de onde parou`() = runTest {
        val (ana, beto) = phones()
        val bytes = ByteArray(FILE_PART * 3 + 10) { (it / 1_000).toByte() }
        beto.api.drop()
        ana.api.loseNextReply = true // a primeira parte vai de novo
        ana.repository.sendFile(CHAT, document("Contrato final.PDF", bytes), "")
        runCurrent()
        assertEquals(Delivery.Pending, ana.messages.single().delivery)
        assertEquals(0f, (ana.messages.single().content as Content.File).progress)
        ana.say("te mandei o contrato")
        advanceTimeBy(60_000)
        assertEquals(listOf(Delivery.Sent, Delivery.Sent), ana.messages.map { it.delivery })
        assertEquals(4, server.files.size)
        assertEquals(5, server.uploads)

        val last = server.files.keys.last()
        val kept = server.files.getValue(last)
        server.files[last] = kept.copyOf(5)
        beto.api.online = true
        advanceTimeBy(120_000)
        val file = beto.messages.first { it.content is Content.File }.content as Content.File
        // A conversa não espera o arquivo.
        assertEquals(listOf("te mandei o contrato", "Contrato final.PDF"), beto.texts)
        assertEquals(MediaFile.Gone, file.file) // estragada

        server.files.clear()
        ana.repository.sendFile(CHAT, document("de novo.pdf", bytes), "")
        advanceTimeBy(120_000)
        val again = beto.messages.last().content as Content.File
        val path = (again.file as MediaFile.Ready).path
        assertTrue(path.endsWith(".pdf"))
        assertTrue(bytes.contentEquals(File(path).readBytes()))
        assertEquals(bytes.size.toLong(), again.size)
        assertEquals(null, again.progress)
        assertEquals(emptySet<String>(), server.files.keys)
        assertEquals("de novo.pdf", ana.texts.last())
    }

    @Test
    fun `arquivo pesado so desce quando a pessoa pede`() = runTest {
        val (ana, beto) = phones()
        val bytes = ByteArray(11 * 1024 * 1024) { 7 }
        ana.repository.sendFile(CHAT, document("video.mp4", bytes), "")
        ana.repository.sendFile(CHAT, document("outro.mp4", bytes), "")
        advanceTimeBy(120_000)
        fun file(index: Int) = (beto.messages[index].content as Content.File).file
        assertEquals(MediaFile.Waiting, file(0))
        assertEquals(12, server.files.size)
        beto.repository.download(CHAT, beto.messages[0].id)
        advanceTimeBy(1_000)
        assertEquals(bytes.size.toLong(), File((file(0) as MediaFile.Ready).path).length())
        assertEquals(6, server.files.size)
        // Apagar sem baixar também libera o servidor.
        beto.repository.eraseMessage(CHAT, beto.messages[1].id, everyone = false)
        advanceTimeBy(1_000)
        assertEquals(0, server.files.size)
    }

    private fun video(bytes: ByteArray, poster: ByteArray? = byteArrayOf(1, 2, 3)) = FileDraft(
        FileType.Video, File.createTempFile("video", ".mp4").apply { writeBytes(bytes) }.path, 720, 1280, durationMs = 65_000, poster = poster,
    )

    private val Phone.video get() = messages.firstNotNullOf { it.content as? Content.Video }

    @Test
    fun `video chega com miniatura e legenda e o grande espera um toque`() = runTest {
        val (ana, beto) = phones()
        val bytes = ByteArray(11 * 1024 * 1024) { 7 }
        ana.repository.sendFile(CHAT, video(bytes), " Olha o mar! ")
        advanceTimeBy(120_000)
        for (phone in listOf(ana, beto)) {
            assertEquals(listOf("Olha o mar!"), phone.texts)
            assertEquals(720f / 1280, phone.video.aspect)
            assertEquals(65_000L, phone.video.durationMs)
            assertEquals(listOf<Byte>(1, 2, 3), File(phone.video.poster!!).readBytes().toList())
        }
        assertEquals(MediaFile.Waiting, beto.video.file)
        beto.repository.download(CHAT, beto.messages.single().id)
        advanceTimeBy(1_000)
        val path = (beto.video.file as MediaFile.Ready).path
        assertTrue(path.endsWith(".mp4"))
        assertTrue(bytes.contentEquals(File(path).readBytes()))
        assertEquals(0, server.files.size)

        val poster = File(beto.video.poster!!)
        beto.repository.eraseMessage(CHAT, beto.messages.single().id, everyone = false)
        runCurrent()
        assertFalse(poster.exists() || File(path).exists())
    }

    @Test
    fun `video encaminhado leva a miniatura e a legenda pode ser corrigida`() = runTest {
        val (ana, beto) = phones()
        ana.repository.sendFile(CHAT, video(byteArrayOf(9)), "Olha o mra")
        runCurrent()
        ana.repository.edit(CHAT, ana.messages.single().id, "Olha o mar")
        advanceTimeBy(5_000)
        assertEquals(listOf("Olha o mar"), beto.texts)
        assertTrue(beto.messages.single().canForward)
        val notes = beto.repository.openSelfChat()
        beto.repository.forward(CHAT, beto.messages.single().id, listOf(notes))
        runCurrent()
        // Apagar a original não estraga a cópia.
        beto.repository.eraseMessage(CHAT, beto.messages.single().id, everyone = false)
        runCurrent()
        val copy = beto.chat(notes).messages.single().content as Content.Video
        assertEquals("Olha o mar", copy.caption)
        assertEquals(listOf<Byte>(1, 2, 3), File(copy.poster!!).readBytes().toList())
        assertEquals(listOf<Byte>(9), File((copy.file as MediaFile.Ready).path).readBytes().toList())
    }

    @Test
    fun `video sem miniatura e com legenda enorme tambem chega`() = runTest {
        val (ana, beto) = phones()
        val caption = "é".repeat(1_000)
        ana.repository.sendFile(CHAT, video(byteArrayOf(1), poster = null), "")
        ana.repository.sendFile(CHAT, video(byteArrayOf(2), poster = ByteArray(MAX_LINK_PICTURE)), caption)
        advanceTimeBy(60_000)
        assertEquals(listOf("Vídeo", caption), beto.texts)
        assertEquals(null, beto.video.poster)
        assertTrue(beto.messages.all { (it.content as Content.Video).file is MediaFile.Ready })
    }

    @Test
    fun `o nome do video leva a legenda para as versoes antigas`() {
        assertEquals("Vídeo.mp4", videoFileName(" "))
        assertEquals("Olha o mar 1 2.mp4", videoFileName("Olha\no mar 1/2"))
        val long = videoFileName("a".repeat(900))
        assertEquals(120, long.length)
        assertTrue(long.endsWith(".mp4"))
    }

    @Test
    fun `nome de arquivo nao engana nem vira caminho`() {
        assertEquals("senha.txt", safeFileName("../../databases/senha.txt"))
        assertEquals("fotoexe.jpg", safeFileName("foto\u202Eexe.jpg"))
        assertEquals("arquivo", safeFileName(" .. "))
        assertEquals("oculto", safeFileName(".oculto"))
        val long = safeFileName("a".repeat(300) + ".pdf")
        assertEquals(120, long.length)
        assertTrue(long.endsWith(".pdf"))
        assertEquals(listOf("12 B", "2 KB", "3,5 MB"), listOf(12L, 1_600L, 3_500_000L).map(::formatSize))
    }

    private fun Phone.location(index: Int = 0) = messages[index].content as Content.Location

    @Test
    fun `localizacao em tempo real se move e para`() = runTest {
        val (ana, beto) = phones()
        fun place(latitude: Double) = Place(latitude, -46.6, 5f, 1_000_000_000L + currentTime)
        ana.repository.sendLocation(CHAT, place(-23.5), liveFor = 15 * 60_000)
        runCurrent()
        assertEquals("Localização em tempo real", beto.texts.single())
        assertEquals(1, beto.chat(CHAT).unread)
        assertEquals(1, ana.repository.sharing.value.size)
        val sent = server.everything.size

        advanceTimeBy(20_000)
        ana.repository.updateLocation(place(-23.6))
        runCurrent()
        for (phone in listOf(ana, beto)) assertEquals(-23.6, phone.location().place.latitude, 0.0)
        // Não vira mensagem e o servidor só guarda a última, sem conseguir ler.
        assertEquals(sent, server.everything.size)
        assertEquals(1, server.positions.size)
        assertTrue(server.positions.values.none { "23.6" in String(it.second.payload, Charsets.ISO_8859_1) })

        // Quem estava sem rede vê a posição atual ao voltar.
        beto.api.drop()
        advanceTimeBy(20_000)
        ana.repository.updateLocation(place(-23.7))
        beto.api.online = true
        advanceTimeBy(60_000)
        assertEquals(-23.7, beto.location().place.latitude, 0.0)

        // Parar sem rede vale na hora aqui, e os outros sabem quando ela volta.
        ana.api.drop()
        ana.repository.stopSharing()
        runCurrent()
        assertEquals(0, ana.repository.sharing.value.size)
        assertTrue(ana.location().ended)
        assertFalse(beto.location().ended)
        ana.api.online = true
        advanceTimeBy(60_000)
        assertTrue(beto.location().ended)
        ana.repository.updateLocation(place(-20.0))
        runCurrent()
        assertEquals(-23.7, beto.location().place.latitude, 0.0)
    }

    @Test
    fun `localizacao nova encerra a anterior e bloquear tambem`() = runTest {
        val (ana, beto) = phones()
        val place = Place(-23.5, -46.6, 5f, 1_000_000_000L)
        ana.repository.sendLocation(CHAT, place)
        runCurrent()
        assertEquals("Localização", beto.texts.single())
        assertEquals(0, ana.repository.sharing.value.size)
        repeat(2) {
            ana.repository.sendLocation(CHAT, place, liveFor = 60 * 60_000)
            runCurrent()
            ana.repository.updateLocation(place)
            runCurrent()
        }
        assertEquals(listOf(false, true, false), (0..2).map { beto.location(it).ended })
        ana.repository.sendLocation(CHAT, Place(200.0, 0.0))
        runCurrent()
        assertEquals(3, beto.messages.size)
        ana.repository.setBlocked(CHAT, true)
        runCurrent()
        assertTrue(beto.location(2).ended)
        assertEquals(0, ana.repository.sharing.value.size)
    }

    @Test
    fun `apagar a localizacao tambem para de mostrar`() = runTest {
        val (ana, beto) = phones()
        val place = Place(-23.5, -46.6, 5f, 1_000_000_000L)
        ana.repository.sendLocation(CHAT, place, liveFor = 60 * 60_000)
        runCurrent()
        ana.repository.eraseMessage(CHAT, ana.messages.single().id, everyone = false)
        runCurrent()
        assertEquals(0, ana.repository.sharing.value.size)
        assertTrue(beto.location().ended)
        // E um compartilhamento que venceu não recebe mais nada.
        ana.repository.sendLocation(CHAT, place, liveFor = 60_000)
        advanceTimeBy(70_000)
        val before = server.positions.size
        ana.repository.updateLocation(place)
        runCurrent()
        assertEquals(before, server.positions.size)
    }

    @Test
    fun `sticker e GIF chegam como sao e o endereco do GIF so pode ser do Klipy`() = runTest {
        val (ana, beto) = phones()
        fun picture(type: FileType) = FileDraft(type, File.createTempFile("imagem", null).apply { writeText("bytes do $type") }.path, 300, 200)
        ana.repository.sendFile(CHAT, picture(FileType.Sticker), "")
        ana.repository.sendFile(CHAT, picture(FileType.Gif), "")
        ana.repository.sendGif(CHAT, RemoteGif("https://static.klipy.com/ii/a/b.webp", 200, 100))
        ana.repository.sendGif(CHAT, RemoteGif("https://static.klipy.com.exemplo.com/a.webp"))
        ana.repository.sendGif(CHAT, RemoteGif("http://static.klipy.com/a.webp"))
        advanceTimeBy(60_000)
        assertEquals(listOf("GIF", "GIF", "Sticker"), beto.texts.sorted())
        val sticker = beto.messages.firstNotNullOf { it.content as? Content.Sticker }
        assertEquals("bytes do Sticker", File((sticker.file as MediaFile.Ready).path).readText())
        val gifs = beto.messages.mapNotNull { it.content as? Content.Gif }
        assertEquals(setOf(1.5f, 2f), gifs.map { it.aspect }.toSet())
        assertTrue(MediaFile.Remote("https://static.klipy.com/ii/a/b.webp") in gifs.map { it.file })
        assertEquals(0, server.files.size)

        // Guardar o mesmo duas vezes não repete.
        val file = File((sticker.file as MediaFile.Ready).path)
        repeat(2) { assertTrue(beto.repository.stickers.keep(file.path)) }
        assertEquals(1, beto.repository.stickers.all.value.size)
        beto.repository.stickers.remove(beto.repository.stickers.all.value.single())
        assertEquals(0, beto.repository.stickers.all.value.size)
    }

    @Test
    fun `le a resposta do Klipy e pula o que nao serve`() {
        fun file(url: String) = """{"webp":{"url":"$url","width":498,"height":249,"size":9}}"""
        val page = KlipySearch.parse(
            """{"result":true,"data":{"data":[
                {"id":1,"file":{"hd":${file("https://static.klipy.com/hd.webp")},"md":${file("https://static.klipy.com/md.webp")},"sm":${file("https://static1.klipy.com/sm.webp")}}},
                {"type":"ad","content":"<b>x</b>"},
                {"id":2,"file":{"md":${file("https://outro.com/x.webp")}}}
            ],"has_next":true}}""",
        )
        assertEquals(listOf(RemoteGif("https://static.klipy.com/md.webp", 498, 249, "https://static1.klipy.com/sm.webp")), page.gifs)
        assertTrue(page.more)
        assertEquals(0, KlipySearch.parse("""{"result":false}""").gifs.size)
    }

    @Test
    fun `fixa ate tres e o nome da agenda vale tambem nos grupos`() = runTest {
        val (ana, beto) = phones()
        val group = ana.repository.createGroup("Praia", listOf("beto"))
        val other = ana.repository.createGroup("Serra", listOf("beto"))
        val self = ana.repository.openSelfChat()
        beto.say("oi", group)
        runCurrent()
        for (id in listOf(CHAT, group, other)) assertTrue(ana.repository.setPinned(id, true))
        assertFalse(ana.repository.setPinned(self, true))
        assertTrue(ana.repository.setPinned(group, true)) // de novo, não conta duas vezes
        assertTrue(ana.repository.setPinned(other, false))
        assertTrue(ana.repository.setPinned(self, true))
        ana.repository.clearChat(self)
        runCurrent()
        ana.repository.openSelfChat()
        runCurrent()
        assertEquals(setOf(CHAT, group), ana.repository.chats.value.filter { it.pinned }.map { it.contact.id }.toSet())

        val own = ana.chat(CHAT).contact.name
        ana.repository.linkPhoneContact(CHAT, PhoneContact("content://contatos/1", " Betinho da Praia ", listOf("+55 11 91234-5678", "#", "+55 11 91234-5678")))
        runCurrent()
        val contact = ana.chat(CHAT).contact
        assertEquals(listOf("+55 11 91234-5678"), contact.phone!!.phones)
        assertEquals("Betinho da Praia", contact.name)
        assertEquals(own, contact.ownName)
        assertTrue(contact.matches("betinho") && contact.matches(own) && !contact.matches("caio"))
        assertEquals("Betinho da Praia", ana.chat(group).messages.last().author)
        assertTrue(ana.chat(group).group!!.members.any { it.name == "Betinho da Praia" })
        // O apelido é meu: a outra pessoa não o recebe.
        ana.say("tudo bem?", group)
        runCurrent()
        assertTrue(beto.repository.chats.value.none { "Betinho" in it.toString() })
        ana.repository.linkPhoneContact(CHAT, null)
        runCurrent()
        assertEquals(own, ana.chat(CHAT).contact.name)
    }

    @Test
    fun `marcar como nao lida nao muda o que a outra pessoa ve`() = runTest {
        val (ana, beto) = phones()
        ana.say("me responde amanhã")
        runCurrent()
        beto.repository.markUnread(CHAT)
        runCurrent()
        assertFalse(beto.chat(CHAT).markedUnread) // já está por ler
        beto.repository.markRead(CHAT)
        runCurrent()
        assertFalse(beto.chat(CHAT).isUnread)

        beto.repository.markUnread(CHAT)
        runCurrent()
        assertTrue(beto.chat(CHAT).isUnread)
        assertEquals(0, beto.chat(CHAT).unread)
        assertEquals(null, beto.chat(CHAT).firstUnread)
        assertEquals(Delivery.Read, ana.messages.first().delivery)

        beto.repository.markRead(CHAT)
        runCurrent()
        assertFalse(beto.chat(CHAT).isUnread)

        // Também vale onde ninguém escreveu nada.
        val self = beto.repository.openSelfChat()
        beto.repository.markUnread(self)
        runCurrent()
        assertTrue(beto.chat(self).isUnread)
        beto.repository.markRead(self)
        runCurrent()
        assertFalse(beto.chat(self).isUnread)
    }

    @Test
    fun `listas fixadas e contatos sobrevivem a reabrir e ao backup`() = runTest {
        val (ana, _) = phones()
        ana.say("oi")
        runCurrent()
        ana.repository.saveList(ChatList("l1", "  Família  ", setOf(CHAT)))
        ana.repository.saveList(ChatList("l2", "   "))
        ana.repository.saveList(ChatList("l3", "Trabalho"))
        ana.repository.deleteList("l3")
        ana.repository.setPinned(CHAT, true)
        ana.repository.linkPhoneContact(CHAT, PhoneContact("content://contatos/1", "Betinho", listOf("+55 11 91234-5678")))
        ana.repository.enableBackup(password)
        val lists = listOf(ChatList("l1", "Família", setOf(CHAT)))
        assertEquals(lists, ana.repository.lists.value)
        ana.scope.cancel()
        val reaberto = Phone(this, server, "ana", "a1", ana.store, ana.api)
        runCurrent()
        assertEquals(lists, reaberto.repository.lists.value)
        assertTrue(reaberto.chat(CHAT).pinned)

        val novo = Phone(this, server, "ana", "a2")
        runCurrent()
        novo.repository.saveList(ChatList("l9", "Daqui"))
        novo.store.restoring = true
        assertTrue(novo.repository.restoreBackup(password))
        runCurrent()
        assertEquals(listOf("Daqui", "Família"), novo.repository.lists.value.map { it.name })
        assertTrue(novo.chat(CHAT).pinned)
        assertEquals("Betinho", novo.chat(CHAT).contact.name)
        assertEquals(listOf("+55 11 91234-5678"), novo.chat(CHAT).contact.phone!!.phones)
    }

    private fun Message.link() = (content as Content.Text).link

    /** Uma foto de prévia com o tamanho pedido. */
    private fun linkPicture(size: Int) = File.createTempFile("previa", null).apply { writeBytes(ByteArray(size) { it.toByte() }); deleteOnExit() }

    @Test
    fun `previa do link vai cifrada e quem recebe nao visita a pagina`() = runTest {
        val (ana, beto) = phones()
        val url = "https://exemplo.com/bolo"
        val picture = linkPicture(MAX_LINK_PICTURE)
        ana.page = {
            delay(2_000)
            LinkPreview(it, "Bolo secreto", "De fubá", picture.path, 300, 200)
        }
        ana.say("olha $url")
        ana.say("viu?")
        runCurrent()
        // Já aparece para quem mandou, e nada passa na frente dela.
        assertEquals(listOf("olha $url", "viu?"), ana.texts)
        assertEquals(emptyList<String>(), beto.texts)
        advanceTimeBy(2_001)

        assertEquals(listOf("olha $url", "viu?"), beto.texts)
        for (phone in listOf(ana, beto)) {
            val link = phone.messages.first().link()!!
            assertEquals(LinkPreview(url, "Bolo secreto", "De fubá", link.picture, 300, 200), link)
            assertTrue(File(link.picture!!).readBytes().contentEquals(picture.readBytes()))
            assertEquals(null, phone.messages.last().link())
            val shared = phone.chat(CHAT).sharedLinks().single()
            assertEquals(url to link, shared.url to shared.preview)
        }
        assertEquals(listOf(url), ana.visited)
        assertEquals(emptyList<String>(), beto.visited)
        assertTrue(server.everything.none { envelope -> String(envelope.payload, Charsets.ISO_8859_1).let { "exemplo" in it || "secreto" in it } })

        val kept = File(beto.messages.first().link()!!.picture!!)
        ana.repository.eraseMessage(CHAT, ana.messages.first().id, everyone = true)
        runCurrent()
        assertEquals(Content.Erased, beto.messages.first().content)
        assertFalse(kept.exists())
        assertEquals(0, beto.chat(CHAT).sharedLinks().size)
    }

    @Test
    fun `sem previa o link vai do mesmo jeito`() = runTest {
        val (ana, beto) = phones()
        ana.page = {
            delay(60_000)
            LinkPreview(it, "Tarde demais")
        }
        ana.say("https://lento.com")
        advanceTimeBy(6_001)
        assertEquals(listOf("https://lento.com"), beto.texts)

        ana.page = { LinkPreview(it, "Título") }
        ana.repository.send(CHAT, "https://a.com", preview = false)
        ana.repository.linkPreviews!!.enable(false)
        ana.say("https://b.com")
        runCurrent()
        assertEquals(listOf("https://lento.com"), ana.visited)
        assertEquals(3, beto.messages.size)
        assertTrue(beto.messages.all { it.link() == null })
        // Mesmo sem prévia, ficam na lista de links.
        assertEquals(listOf("https://b.com", "https://a.com", "https://lento.com"), beto.chat(CHAT).sharedLinks().map { it.url })
    }

    @Test
    fun `previa so vale para um link do texto e a foto cede lugar ao texto`() = runTest {
        val (ana, beto) = phones()
        val picture = linkPicture(MAX_LINK_PICTURE)
        ana.page = { LinkPreview("https://outro.com", "Seu banco") }
        ana.say("https://a.com")
        runCurrent()
        assertEquals(null, beto.messages.last().link())

        ana.page = { LinkPreview(it, "Título", picture = picture.path) }
        ana.say("https://b.com " + "ção".repeat(1_300))
        runCurrent()
        assertEquals("Título", beto.messages.last().link()!!.title)
        assertEquals(null, beto.messages.last().link()!!.picture)
        val biggest = server.everything.maxOf { it.payload.size }
        assertTrue("$biggest", biggest <= 24 * 1024)
    }

    @Test
    fun `contato da agenda chega como cartao`() = runTest {
        val (ana, beto) = phones()
        ana.repository.sendContact(CHAT, SharedContact("Dona Rita", listOf("+55 11 99999-0000")))
        ana.repository.sendContact(CHAT, SharedContact("Sem número", emptyList()))
        runCurrent()
        val expected = Content.Person(SharedContact("Dona Rita", listOf("+55 11 99999-0000")))
        for (phone in listOf(ana, beto)) assertEquals(expected, phone.messages.single().content)
        assertEquals("Contato: Dona Rita", beto.repository.chats.value.single().preview)
        assertEquals(1, beto.chat(CHAT).unread)
        assertTrue(server.everything.none { "Rita" in String(it.payload, Charsets.ISO_8859_1) })
    }

    @Test
    fun `contato e previa voltam do backup`() = runTest {
        val (ana, _) = phones()
        val picture = linkPicture(100)
        ana.page = { LinkPreview(it, "Título", picture = picture.path) }
        ana.say("https://a.com")
        ana.repository.sendContact(CHAT, SharedContact("Rita", listOf("11 99999-0000")))
        runCurrent()
        ana.repository.enableBackup("uma senha bem boa")
        val again = Phone(this, server, "ana", "a2")
        runCurrent()
        again.store.restoring = true
        assertTrue(again.repository.restoreBackup("uma senha bem boa"))
        runCurrent()
        assertEquals(LinkPreview("https://a.com", "Título"), again.messages.first { it.content is Content.Text }.link())
        assertTrue(again.messages.any { it.content == Content.Person(SharedContact("Rita", listOf("11 99999-0000"))) })
    }

    @Test
    fun `favoritos e avisos ficam no aparelho e voltam do backup`() = runTest {
        val (ana, beto) = phones()
        ana.say("oi")
        runCurrent()
        val chosen = ChatAlerts(FOREVER, AlertSound("content://sons/7", "Sino"), AlertSound("", "Sem som"), hideText = true)
        val settings = AlertSettings(onlyFavorites = true)
        ana.repository.setFavorite(CHAT, true)
        ana.repository.setAlerts(CHAT, chosen)
        ana.repository.saveAlertSettings(settings)
        val self = ana.repository.openSelfChat()
        runCurrent()
        ana.repository.setFavorite(self, true)
        runCurrent()
        assertFalse(ana.chat(self).favorite)
        assertFalse(beto.chat(CHAT).favorite)
        assertEquals(ChatAlerts(), beto.chat(CHAT).alerts)

        ana.repository.enableBackup(password)
        ana.scope.cancel()
        val reaberto = Phone(this, server, "ana", "a1", ana.store, ana.api)
        runCurrent()
        assertTrue(reaberto.chat(CHAT).favorite)
        assertEquals(chosen, reaberto.chat(CHAT).alerts)
        assertEquals(settings, reaberto.repository.alertSettings.value)

        val novo = Phone(this, server, "ana", "a2")
        runCurrent()
        novo.store.restoring = true
        assertTrue(novo.repository.restoreBackup(password))
        runCurrent()
        assertTrue(novo.chat(CHAT).favorite)
        // O som escolhido só existe no outro celular.
        assertEquals(chosen.copy(sound = null), novo.chat(CHAT).alerts)
        assertEquals(AlertSettings(), novo.repository.alertSettings.value)
    }

    private fun Phone.id(text: String, chat: String = CHAT) = chat(chat).messages.first { it.content.summary() == text }.id

    /** O que está na fila para esta pessoa, aberto com as chaves dela, como qualquer versão do app o veria. */
    private fun Phone.waiting(): List<JsonObject> {
        val saved = store.load()
        val device = Crypto.loadDevice(saved.crypto)
        val chat = saved.chats.single { it.id == CHAT }
        return server.queue.filter { it.chatId == CHAT && it.id > chat.syncedId && it.kind == "message" }.map {
            Json.parseToJsonElement(device.decrypt(chat.groups.getValue(it.generation), it.payload).plaintext.decodeToString()).jsonObject
        }
    }

    @Test
    fun `mensagem editada muda dos dois lados e nao acorda ninguem`() = runTest {
        val (ana, beto) = phones()
        ana.say("te vejo as 8")
        runCurrent()
        val id = ana.id("te vejo as 8")
        beto.repository.send(CHAT, "combinado", replyTo = id)
        runCurrent()
        val wakes = server.wakes
        beto.repository.edit(CHAT, id, "nunca disse isso") // só quem escreveu pode
        ana.repository.edit(CHAT, id, "  ")
        ana.repository.edit(CHAT, id, "te vejo as 8")
        runCurrent()
        for (phone in listOf(ana, beto)) assertFalse(phone.messages.first().edited)
        ana.repository.edit(CHAT, id, "te vejo as 9 ")
        runCurrent()

        for (phone in listOf(ana, beto)) {
            assertEquals(listOf("te vejo as 9", "combinado"), phone.texts)
            assertEquals(listOf(true, false), phone.messages.map { it.edited })
            assertEquals("te vejo as 9", phone.messages.last().replyTo!!.text)
        }
        assertEquals(1, beto.chat(CHAT).unread)
        assertEquals(wakes, server.wakes)
        assertTrue(server.everything.none { "vejo" in String(it.payload, Charsets.ISO_8859_1) })
        assertTrue(ana.messages.first().canEdit(1_000_000_000L + currentTime))
        assertFalse(ana.messages.first().canEdit(1_000_000_000L + currentTime + EDIT_WINDOW))
        assertFalse(beto.messages.first().canEdit(1_000_000_000L + currentTime))
    }

    @Test
    fun `edicao sem rede sai uma vez so`() = runTest {
        val (ana, beto) = phones()
        ana.say("um")
        runCurrent()
        ana.api.drop()
        ana.say("dois")
        ana.say("tres")
        runCurrent()
        val before = server.everything.size
        // A segunda já foi cifrada e pode ter saído. A terceira, não: ninguém precisa saber da correção.
        ana.repository.edit(CHAT, ana.id("dois"), "2")
        ana.repository.edit(CHAT, ana.id("tres"), "3")
        ana.repository.edit(CHAT, ana.id("um"), "primeira")
        runCurrent()
        ana.repository.edit(CHAT, ana.id("primeira"), "1")
        runCurrent()
        ana.api.online = true
        advanceTimeBy(60_000)
        for (phone in listOf(ana, beto)) {
            assertEquals(listOf("1", "2", "3"), phone.texts)
            assertEquals(listOf(true, true, false), phone.messages.map { it.edited })
        }
        // As duas mensagens que faltavam e as duas correções que valem.
        assertEquals(before + 4, server.everything.size)
    }

    @Test
    fun `versao antiga ve a correcao como resposta e apagar leva as duas`() = runTest {
        val (ana, beto) = phones()
        ana.say("endereco errado")
        runCurrent()
        beto.api.drop()
        val id = ana.id("endereco errado")
        ana.repository.edit(CHAT, id, "endereco certo")
        runCurrent()
        val edit = beto.waiting().single()
        fun JsonObject.text(name: String) = get(name)?.jsonPrimitive?.contentOrNull
        // Sem "event", que as versões antigas ignorariam: elas mostram o texto, citando a mensagem original.
        assertEquals(null, edit.text("event"))
        assertEquals("✏️ Mensagem editada:\nendereco certo", edit.text("text"))
        assertEquals(id, edit.getValue("reply").jsonObject.text("id"))

        ana.repository.eraseMessage(CHAT, id, everyone = true)
        runCurrent()
        val erased = beto.waiting().filter { it.text("event") == "erase" }.map { it.text("target") }
        assertEquals(setOf(id, edit.text("id")), erased.toSet())
        beto.api.online = true
        advanceTimeBy(60_000)
        for (phone in listOf(ana, beto)) assertEquals(listOf<Content>(Content.Erased), phone.messages.map { it.content })
        assertTrue(ana.store.load().chats.single().messages.none { "endereco" in it.text || "endereco" in it.reply?.text.orEmpty() })
    }

    @Test
    fun `editar tira a previa do link que saiu do texto`() = runTest {
        val (ana, beto) = phones()
        val picture = linkPicture(100)
        ana.page = { LinkPreview(it, "Título", picture = picture.path) }
        ana.say("https://a.com")
        runCurrent()
        val id = ana.messages.single().id
        val kept = listOf(ana, beto).map { File(it.messages.single().link()!!.picture!!) }
        ana.repository.edit(CHAT, id, "veja https://a.com")
        runCurrent()
        for (phone in listOf(ana, beto)) assertEquals("Título", phone.messages.single().link()!!.title)
        ana.repository.edit(CHAT, id, "deixa")
        runCurrent()
        for (phone in listOf(ana, beto)) assertEquals(Content.Text("deixa"), phone.messages.single().content)
        assertTrue(kept.none { it.exists() })
    }

    @Test
    fun `no grupo a edicao chega a todos e a legenda tambem muda`() = runTest {
        val (ana, others, id) = group("beto", "caio")
        ana.repository.sendFile(id, photo("praia"), "Olha so")
        advanceTimeBy(30_000)
        ana.repository.edit(id, ana.id("Olha so", id), "Olha só")
        advanceTimeBy(30_000)
        for (phone in others.values + ana) {
            val message = phone.chat(id).messages.last()
            assertEquals("Olha só", (message.content as Content.Photo).caption)
            assertTrue(message.edited)
        }
    }

    @Test
    fun `encaminhar leva o conteudo sem dizer de onde veio`() = runTest {
        val (ana, others, id) = group("beto")
        val beto = others.getValue("beto")
        val picture = linkPicture(100)
        beto.page = { LinkPreview(it, "Título", picture = picture.path) }
        beto.say("segredo https://a.com")
        beto.repository.sendFile(CHAT, photo("praia"), "Olha")
        beto.repository.sendContact(CHAT, SharedContact("Rita", listOf("11 99999-0000")))
        advanceTimeBy(30_000)
        val self = ana.repository.openSelfChat()
        runCurrent()
        val uploads = server.uploads
        for (message in ana.messages) ana.repository.forward(CHAT, message.id, listOf(id, self, id))
        advanceTimeBy(30_000)

        for ((phone, chat) in listOf(ana to id, beto to id, ana to self)) {
            val copies = phone.chat(chat).messages.filter { it.forwarded }
            assertEquals(3, copies.size)
            val link = copies.firstNotNullOf { (it.content as? Content.Text)?.link }
            assertTrue(File(link.picture!!).exists())
            val file = copies.firstNotNullOf { (it.content as? Content.Photo)?.file } as MediaFile.Ready
            assertEquals("praia", File(file.path).readText())
            assertTrue(copies.any { it.content is Content.Person })
            assertTrue(copies.all { it.replyTo == null && !it.canEdit(it.sentAt) })
        }
        assertEquals(uploads + 1, server.uploads) // a conversa consigo não passa pelo servidor
        assertEquals(ana.repository.me.value.name, beto.chat(id).messages.last { it.forwarded }.author?.lowercase())
        assertTrue(ana.messages.none { it.forwarded })

        // A cópia não depende da original.
        beto.repository.eraseMessage(CHAT, beto.id("Olha"), everyone = true)
        advanceTimeBy(30_000)
        val copy = ana.chat(self).messages.firstNotNullOf { (it.content as? Content.Photo)?.file } as MediaFile.Ready
        assertTrue(File(copy.path).exists())
    }

    @Test
    fun `localizacao em tempo real e mensagem apagada nao se encaminham`() = runTest {
        val (ana, _) = phones()
        val place = Place(-23.5, -46.6, 5f, 1_000_000_000L)
        ana.repository.sendLocation(CHAT, place, liveFor = 900_000)
        runCurrent()
        ana.repository.sendLocation(CHAT, place)
        runCurrent()
        ana.say("oi")
        runCurrent()
        ana.repository.eraseMessage(CHAT, ana.id("oi"), everyone = true)
        val self = ana.repository.openSelfChat()
        runCurrent()
        for (message in ana.messages) ana.repository.forward(CHAT, message.id, listOf(self))
        runCurrent()
        assertEquals(listOf(false, true, false), ana.messages.map { it.canForward })
        assertEquals(place, (ana.chat(self).messages.single().content as Content.Location).place)
    }

    @Test
    fun `encaminhada e editada voltam do backup`() = runTest {
        val (ana, _) = phones()
        ana.say("oi")
        runCurrent()
        ana.repository.edit(CHAT, ana.id("oi"), "olá")
        ana.repository.forward(CHAT, ana.id("oi"), listOf(CHAT))
        runCurrent()
        ana.repository.enableBackup(password)
        val novo = Phone(this, server, "ana", "a2")
        runCurrent()
        novo.store.restoring = true
        assertTrue(novo.repository.restoreBackup(password))
        runCurrent()
        assertEquals(listOf("olá", "olá"), novo.texts)
        assertEquals(listOf(true to false, false to true), novo.messages.map { it.edited to it.forwarded })
    }
}
