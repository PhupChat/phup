package br.com.kobbo.phup.data

import kotlin.io.encoding.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.io.IOException
import kotlinx.serialization.Serializable

/** O que vai dentro da criptografia. */
@Serializable
private class Body(
    val id: String,
    val text: String,
    val sentAt: Long,
    val file: BodyFile? = null,
    /** Quando não é uma mensagem comum. Um valor desconhecido, de uma versão mais nova, é ignorado. */
    val event: String? = null,
    // Toda mensagem de grupo leva o nome dele, que o servidor não conhece. Vale o mais recente.
    val title: String? = null,
    val titleAt: Long = 0,
    /** Foto de perfil ou do grupo, em JPEG. Com [photoAt] e sem foto, ela foi removida. */
    val photo: Base64Bytes? = null,
    val photoAt: Long = 0,
    /** Id da mensagem a apagar, ou do momento de que se fala. */
    val target: String? = null,
    /** Fica fora de [file], que as versões até a 0.10 tentariam mostrar na conversa. */
    val moment: BodyFile? = null,
    val reply: StoredReply? = null,
    val call: CallNote? = null,
    val room: RoomNote? = null,
    // Fora de [file] pelo mesmo motivo. O texto conta às versões até a 1.0 o que elas não sabem mostrar.
    val attachment: BodyFile? = null,
    val location: StoredPlace? = null,
    val gif: RemoteGif? = null,
    val contact: SharedContact? = null,
    /** A prévia de um link do texto, que as versões até a 1.4 ignoram. */
    val link: BodyLink? = null,
    val forwarded: Boolean = false,
    /** Id da mensagem que este texto corrige. As versões até a 1.4 o mostram como uma resposta a ela. */
    val edits: String? = null,
    // As versões até a 1.4 ignoram os destaques do texto e as respostas prontas.
    val styles: List<StoredStyle> = emptyList(),
    val suggestions: List<String> = emptyList(),
    /** Com um [event] de lugar, que as versões até a 1.4 ignoram. */
    val spot: SpotNote? = null,
)

@Serializable
private class BodyLink(
    val url: String,
    val title: String,
    val description: String = "",
    /** Em JPEG. */
    val picture: Base64Bytes? = null,
    val width: Int = 0,
    val height: Int = 0,
)

@Serializable
private class BodyFile(
    val type: String,
    val id: String,
    val key: String,
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Long = 0,
    val waveform: List<Int> = emptyList(),
    val name: String = "",
    val size: Long = 0,
    val parts: Int = 1,
    // Só em vídeos. As versões até a 1.4 ignoram estes campos e mostram um arquivo, que abre no tocador do celular.
    val video: Boolean = false,
    val caption: String = "",
    /** Em JPEG. */
    val poster: Base64Bytes? = null,
)

/**
 * Conversas cifradas de ponta a ponta. O [scope] precisa rodar uma coisa por vez.
 *
 * Toda mudança passa por [commit], que grava mensagens e chaves juntas antes de seguir.
 */
class RemoteChatRepository(
    private val api: ChatApi,
    private val user: UserDto,
    deviceId: String,
    private val store: ChatStore,
    /** Pasta das fotos e áudios desta conta. */
    private val media: LocalFile,
    private val foreground: StateFlow<Boolean>,
    /** Onde o servidor avisa este aparelho. O iPhone tem um endereço a mais, só para as chamadas. */
    private val pushAddresses: StateFlow<List<PushAddress>>,
    private val scope: CoroutineScope,
    private val onUnauthorized: () -> Unit,
    /** Muda quando o aparelho passa para outra rede. */
    private val network: StateFlow<Long> = MutableStateFlow(0),
    private val clock: () -> Long = ::nowMillis,
    override val guardianship: Guardianship? = null,
    override val linkPreviews: LinkPreviews? = null,
    browserApi: BrowserApi? = null,
) : ChatRepository {

    override val demo = false

    /** As conversas mudam uma de cada vez, venha o pedido da tela ou do servidor. */
    private val turn = Turn()

    private val device: CryptoDevice
    private var keysUploadedAt: Long
    private val stored: MutableStateFlow<List<StoredChat>>

    /** Por id da pessoa ou do grupo. */
    private val photos: MutableStateFlow<Map<String, StoredPhoto>>
    private var storedBackup: StoredBackup
    private val storedMoments: MutableStateFlow<StoredMoments>
    private val storedScheduled: MutableStateFlow<List<StoredScheduled>>
    private val _lists: MutableStateFlow<List<ChatList>>
    private val _alertSettings: MutableStateFlow<AlertSettings>
    private val _readReceipts: MutableStateFlow<Boolean>
    private val savedBrowsers: List<StoredBrowser>

    init {
        val saved = store.load()
        photos = MutableStateFlow(saved.photos)
        storedBackup = saved.backup
        storedMoments = MutableStateFlow(saved.moments)
        storedScheduled = MutableStateFlow(saved.scheduled)
        _lists = MutableStateFlow(saved.lists)
        _alertSettings = MutableStateFlow(saved.alerts)
        _readReceipts = MutableStateFlow(saved.readReceipts)
        savedBrowsers = if (saved.deviceId == deviceId) saved.browsers else emptyList()
        if (saved.deviceId == deviceId) {
            device = Crypto.loadDevice(saved.crypto)
            keysUploadedAt = saved.keysUploadedAt
            stored = MutableStateFlow(saved.chats)
        } else {
            device = Crypto.createDevice(user.id, deviceId)
            keysUploadedAt = 0
            val chats = saved.chats.map { chat ->
                chat.copy(
                    groups = emptyMap(),
                    candidate = null,
                    needsGroup = true,
                    broken = false,
                    spots = chat.spots.map { it.quiet() },
                    messages = chat.messages.map { if (it.pending) it.with(payload = null) else it } +
                        if (chat.spots.any { it.telling }) listOf(notice(STOPPED_TELLING)) else emptyList(),
                )
            }
            store.startDevice(deviceId, chats, device.takeChanges())
            stored = MutableStateFlow(chats)
        }
    }

    override val me: StateFlow<Profile> = photos
        .map { toProfile() }
        .stateIn(scope, SharingStarted.Eagerly, toProfile())

    override val chats: StateFlow<List<Chat>> = combine(stored, photos, _readReceipts) { all, _, _ -> toChats(all.filterNot { it.hidden }) }
        .stateIn(scope, SharingStarted.Eagerly, toChats(stored.value.filterNot { it.hidden }))

    override val calls: StateFlow<List<Call>> = combine(stored, photos) { _, _ -> toCalls() }
        .stateIn(scope, SharingStarted.Eagerly, toCalls())

    override val moments: StateFlow<List<MomentGroup>> = combine(stored, photos, storedMoments) { _, _, _ -> toMoments() }
        .stateIn(scope, SharingStarted.Eagerly, toMoments())

    override val momentAudience: StateFlow<List<AudienceMember>> = combine(stored, photos, storedMoments) { _, _, _ -> toAudience() }
        .stateIn(scope, SharingStarted.Eagerly, toAudience())

    override val scheduled: StateFlow<Map<String, List<ScheduledMessage>>> = storedScheduled
        .map(::toScheduled)
        .stateIn(scope, SharingStarted.Eagerly, toScheduled(storedScheduled.value))

    override val sharing: StateFlow<List<LiveShare>> = stored.map(::toSharing).stateIn(scope, SharingStarted.Eagerly, toSharing(stored.value))

    override val watchedSpots: StateFlow<List<WatchedSpot>> = stored.map(::toWatched).stateIn(scope, SharingStarted.Eagerly, toWatched(stored.value))

    private val _typing = MutableStateFlow(emptyMap<String, String>())
    override val typing = _typing.asStateFlow()
    private val typingTimeouts = HashMap<String, Job>()
    private var lastTypingSent = 0L
    private val registeredPush = mutableSetOf<PushAddress>()
    private val _backup = MutableStateFlow(BackupStatus(storedBackup.key != null, storedBackup.savedAt))
    override val backup = _backup.asStateFlow()
    private val backingUp = Mutex()
    private val syncing = Mutex()
    private val flushing = Mutex()

    /** Repetir a criação depois de uma falha de rede não pode criar dois grupos. */
    private var newGroupId = newId()
    private val outbox = Channel<Unit>(Channel.CONFLATED)

    /** Mensagens que já aparecem aqui, mas esperam a prévia do link para sair. Se o app fechar antes, elas saem sem. */
    private val previewing = MutableStateFlow(emptySet<String>())
    private val downloads = Channel<Unit>(Channel.CONFLATED)
    private val posts = Channel<Unit>(Channel.CONFLATED)
    private val signals = Channel<CallSignal>(Channel.UNLIMITED)
    override val callSignals = signals.receiveAsFlow()

    /** Sinais recebidos que ainda não foram entregues, com a hora em que passaram pelo servidor. */
    private val arriving = mutableListOf<Pair<CallSignal, Long>>()

    private val rooms = Channel<RoomSignal>(Channel.UNLIMITED)
    override val roomSignals = rooms.receiveAsFlow()
    private val arrivingRooms = mutableListOf<RoomSignal>()

    override val browsers = browserApi?.let {
        Browsers(it, this, savedBrowsers, store::saveBrowsers, LocalFile(media, "do-navegador"), scope, clock)
    }

    init {
        scope.launch { pushAddresses.collect { attempt { registerPush() } } }
        // Em uma rede nova, a conexão antiga já morreu: refaz na hora, sem esperar ela dar sinal disso.
        scope.launch { combine(foreground, network) { on, id -> on to id }.collectLatest { (on, _) -> if (on) stayConnected() } }
        scope.launch { foreground.collectLatest { if (it) repeatBackup() } }
        scope.launch { work(outbox, ::flush) }
        scope.launch { work(downloads, ::downloadAll) }
        scope.launch { work(posts, ::publishMoments) }
        scope.launch { foreground.collectLatest { if (it) expireMoments() } }
        scope.launch { foreground.collectLatest { if (it) watchSchedule() } }
    }

    /** Repete [task] a cada [signal]. Se ela devolve `false`, tenta de novo com espera crescente. */
    private suspend fun work(signal: Channel<Unit>, task: suspend () -> Boolean) {
        var wait = FIRST_RETRY
        while (true) {
            foreground.first { it }
            val done = task()
            val signaled = if (done) {
                signal.receive()
                true
            } else {
                withTimeoutOrNull(wait) { signal.receive() } != null
            }
            wait = if (signaled) FIRST_RETRY else (wait * 2).coerceAtMost(LAST_RETRY)
        }
    }

    override fun send(chatId: String, text: String, replyTo: String?, preview: Boolean) {
        val body = text.trim()
        if (body.isEmpty()) return
        val reply = replyTo?.let { quote(chatId, it) }
        val message = StoredMessage(newId(), Kind.Text, mine = true, body, clock(), reply = reply)
        val previews = linkPreviews?.takeIf { preview && it.enabled.value }
        val url = if (previews != null) findLinks(body).firstOrNull()?.url else null
        if (url != null) previewing.update { it + message.key }
        enqueue(chatId, message)
        if (url != null) scope.launch {
            try {
                withTimeoutOrNull(PREVIEW_WAIT) { previews?.read(url) }?.let { keepPreview(chatId, message, it) }
            } finally {
                previewing.update { it - message.key }
                outbox.trySend(Unit)
            }
        }
    }

    private fun keepPreview(chatId: String, message: StoredMessage, preview: LinkPreview) {
        val picture = try {
            preview.picture?.let { LocalFile(it).readBytes() }?.takeIf { it.size <= MAX_LINK_PICTURE }
        } catch (_: IOException) {
            null
        }
        val link = StoredLink(preview.url, preview.title, preview.description, width = preview.width, height = preview.height)
        commit(chatId) { c ->
            // Ela pode ter sido apagada ou corrigida enquanto a página abria.
            c.change(message.key) { if (it.kind == Kind.Text && it.mentions(link)) it.with(link = link.copy(picture = keepPicture(it, picture))) else it }
        }
    }

    private fun StoredMessage.mentions(link: StoredLink) = findLinks(text).any { it.url == link.url }

    /** A foto pequena que veio dentro da mensagem: a de um link ou a miniatura de um vídeo. */
    private fun linkPicture(message: StoredMessage) = LocalFile(media, "link-${mediaFile(message).name}")

    /** `false` se não há foto ou espaço para ela. */
    private fun keepPicture(message: StoredMessage, jpeg: ByteArray?): Boolean {
        if (jpeg == null) return false
        return try {
            media.makeFolders()
            linkPicture(message).writeBytes(jpeg)
            true
        } catch (_: IOException) {
            false
        }
    }

    override fun sendContact(chatId: String, contact: SharedContact, replyTo: String?) {
        val clean = contact.cleaned() ?: return
        val reply = replyTo?.let { quote(chatId, it) }
        enqueue(chatId, StoredMessage(newId(), Kind.Contact, mine = true, ApiJson.encodeToString(clean), clock(), reply = reply))
    }

    private fun quote(chatId: String, messageId: String): StoredReply? {
        val chat = find(chatId) ?: return null
        val message = chat.messages.find { it.key == messageId } ?: return null
        val author = if (message.mine) user.id else message.author ?: chat.peer?.id.orEmpty()
        return StoredReply(messageId, author, toContent(chat, message).summary().take(MAX_QUOTE))
    }

    override fun edit(chatId: String, messageId: String, text: String) {
        val body = text.trim()
        if (body.isEmpty()) return
        scope.launch {
            val chat = find(chatId)?.takeIf { !it.left } ?: return@launch
            val message = chat.messages.find { it.key == messageId && it.mine && it.canEdit && !it.failed && it.text != body } ?: return@launch
            if (chat.isSelf || message.untouched) {
                commit(chatId) { c -> c.change(messageId) { it.rewritten(body, edited = chat.isSelf) } }
                return@launch
            }
            val request = StoredMessage(newId(), Kind.EditRequest, mine = true, body, clock(), reply = quote(chatId, messageId))
            commit(chatId) { c ->
                val changed = c.change(messageId) { it.rewritten(body, edited = true) }
                // Uma correção que nem saiu daqui não vale mais.
                changed.copy(messages = changed.messages.map { if (it.corrects(messageId) && it.untouched) it.erased(Kind.Hidden) else it } + request)
            }
            outbox.trySend(Unit)
        }
    }

    private fun StoredMessage.corrects(messageId: String) = mine && kind == Kind.EditRequest && reply?.id == messageId

    /** A prévia só fica se o link dela continuar no texto. */
    private fun StoredMessage.rewritten(text: String, edited: Boolean): StoredMessage {
        val changed = with(text = text, edited = edited)
        val stale = link?.takeIf { !changed.mentions(it) } ?: return changed
        if (stale.picture) linkPicture(this).delete()
        return changed.with(link = null)
    }

    override fun forward(chatId: String, messageId: String, to: List<String>) {
        scope.launch {
            val message = find(chatId)?.messages?.find { it.key == messageId } ?: return@launch
            for (id in to.distinct().take(MAX_FORWARDS)) {
                if (find(id)?.let { it.left || it.blocked || it.gone } != false) continue
                enqueue(id, copyOf(message) ?: return@launch)
            }
        }
    }

    /** Uma mensagem nova com o mesmo conteúdo. O arquivo ganha outra chave, para as duas conversas não terem nada em comum no servidor. */
    private fun copyOf(message: StoredMessage): StoredMessage? {
        val place = message.place
        val file = message.file
        if (!message.isPlain || (place != null && place.until > 0) || (file != null && !file.ready)) return null
        val copy = StoredMessage(
            newId(), message.kind, mine = true,
            text = if (place != null) ApiJson.encodeToString(StoredPlace(place.place, name = place.name, address = place.address)) else message.text,
            sentAt = clock(),
            styles = message.styles,
            file = file?.copy(
                id = newId(), key = Base64.encode(FileCipher.newKey()),
                uploaded = false, done = 0, received = 0, wanted = true,
                parts = if (message.kind.isAttachment) partsOf(file.size) else 1,
            ),
            forwarded = true,
        )
        if (file != null) {
            try {
                mediaFile(message).copyTo(mediaFile(copy))
            } catch (_: IOException) {
                mediaFile(copy).delete()
                return null // sem espaço no aparelho
            }
        }
        val picture = try {
            linkPicture(message).takeIf { message.link?.picture == true || file?.poster == true }?.readBytes()
        } catch (_: IOException) {
            null
        }
        val kept = keepPicture(copy, picture)
        return copy.with(link = message.link?.copy(picture = kept), file = copy.file?.copy(poster = kept))
    }

    override fun react(chatId: String, messageId: String, emoji: String?) {
        scope.launch {
            val chat = find(chatId)?.takeIf { !it.left } ?: return@launch
            val message = chat.messages.find { it.key == messageId && it.canReact } ?: return@launch
            if (message.reactions[user.id] == emoji) return@launch
            commit(chatId) { c -> c.change(messageId, message.mine) { it.reacted(user.id, emoji) } }
            if (chat.isSelf) return@launch
            tell(listOf(chatId), Kind.Reaction, emoji.orEmpty(), StoredReply(messageId))
        }
    }

    private val StoredMessage.canReact get() = isPlain

    private fun StoredMessage.reacted(userId: String, emoji: String?) =
        with(reactions = if (emoji.isNullOrEmpty()) reactions - userId else reactions + (userId to emoji))

    private fun enqueue(chatId: String, message: StoredMessage) = scope.launch {
        commit(chatId) { it.copy(messages = it.messages + if (it.isSelf) message.with(serverId = 0) else message, hidden = false) }
        outbox.trySend(Unit)
    }

    override fun sendFile(chatId: String, draft: FileDraft, caption: String, replyTo: String?) {
        val attached = draft.type != FileType.Photo && draft.type != FileType.Audio
        val message = StoredMessage(
            reply = replyTo?.let { quote(chatId, it) },
            key = newId(),
            kind = when (draft.type) {
                FileType.Photo -> Kind.Photo
                FileType.Audio -> Kind.Audio
                FileType.File, FileType.Video -> Kind.File
                FileType.Sticker -> Kind.Sticker
                FileType.Gif -> Kind.Gif
            },
            mine = true,
            text = caption.trim(),
            sentAt = clock(),
            file = StoredFile(
                id = newId(),
                key = Base64.encode(FileCipher.newKey()),
                width = draft.width,
                height = draft.height,
                durationMs = draft.durationMs,
                waveform = draft.waveform,
                ready = true,
                name = if (draft.type == FileType.Video) VIDEO_NAME else draft.name,
                size = if (attached) LocalFile(draft.source).length() else 0,
                parts = if (attached) partsOf(LocalFile(draft.source).length()) else 1,
                video = draft.type == FileType.Video,
            ),
        )
        scope.launch {
            try {
                media.makeFolders()
                keep(LocalFile(draft.source), mediaFile(message))
            } catch (_: IOException) {
                return@launch // sem espaço no aparelho
            }
            val poster = keepPicture(message, draft.poster?.takeIf { it.size <= MAX_LINK_PICTURE })
            enqueue(chatId, message.with(file = message.file?.copy(poster = poster)))
        }
    }

    /** Um arquivo grande só muda de lugar, sem ocupar o dobro do espaço. */
    private fun keep(source: LocalFile, target: LocalFile) {
        if (source.moveTo(target)) return
        source.copyTo(target)
        source.delete()
    }

    /**
     * O nome vem de um resumo do id, que a outra pessoa escolhe: ele nunca vira caminho.
     * Só a extensão de um arquivo fica, para os outros apps reconhecerem o tipo.
     */
    private fun mediaFile(message: StoredMessage): LocalFile {
        val name = idFromName("${message.mine}/${message.key}")
        val extension = if (message.kind == Kind.File) fileExtension(message.file?.name.orEmpty()) else ""
        return LocalFile(media, if (extension.isEmpty()) name else "$name.$extension")
    }

    /** Onde um arquivo se junta enquanto desce. */
    private fun partialFile(message: StoredMessage) = LocalFile(media, "baixando-${mediaFile(message).name}")

    /** Apaga o arquivo daqui e, se ele nem tinha descido, também do servidor. */
    private fun discard(chatId: String, message: StoredMessage) {
        if (message.link?.picture == true || message.file?.poster == true) linkPicture(message).delete()
        val file = message.file ?: return
        mediaFile(message).delete()
        partialFile(message).delete()
        if (message.mine || file.ready || file.gone) return
        scope.launch { release(chatId, file) }
    }

    private suspend fun release(chatId: String, file: StoredFile) = attempt {
        repeat(file.parts) { api.deleteFile(chatId, file.partId(it)) }
    }

    override val stickers = StickerFolder(LocalFile(media, "stickers"))

    override fun sendGif(chatId: String, gif: RemoteGif, replyTo: String?) {
        if (!gif.isValid) return
        val reply = replyTo?.let { quote(chatId, it) }
        enqueue(chatId, StoredMessage(newId(), Kind.Gif, mine = true, ApiJson.encodeToString(gif), clock(), reply = reply))
    }

    override suspend fun gifSearch() = inScope { api.gifKey() }?.let { KlipySearch(it.url, it.key) }

    override fun download(chatId: String, messageId: String) {
        scope.launch {
            commit(chatId) { c -> c.change(messageId, mine = false) { it.with(file = it.file?.copy(wanted = true)) } }
            downloads.trySend(Unit)
        }
    }

    // Localização

    private fun toSharing(all: List<StoredChat>) = all.filter { !it.isSelf && !it.left }.flatMap { chat ->
        val now = clock()
        chat.messages.filter { it.mine && it.kind == Kind.Location && !it.failed }.mapNotNull { message ->
            message.place?.takeIf { it.isLive(now) }?.let { LiveShare(chat.id, message.key, it.until) }
        }
    }

    override fun sendLocation(chatId: String, place: Place, liveFor: Long?, replyTo: String?) {
        if (!place.isValid) return
        val reply = replyTo?.let { quote(chatId, it) }
        val now = clock()
        val stored = if (liveFor == null || chatId == StoredChat.SELF) {
            StoredPlace(place)
        } else {
            val key = Base64.encode(FileCipher.newKey())
            StoredPlace(place, now + liveFor.coerceIn(60_000, MAX_LIVE), newId(), key)
        }
        scope.launch {
            if (stored.until > 0) endSharing(chatId)
            enqueue(chatId, StoredMessage(newId(), Kind.Location, mine = true, ApiJson.encodeToString(stored), now, reply = reply))
        }
    }

    private fun changePlace(chatId: String, messageId: String, mine: Boolean, change: (StoredPlace) -> StoredPlace) = commit(chatId) { c ->
        c.change(messageId, mine) { message -> message.place?.let { message.with(text = ApiJson.encodeToString(change(it))) } ?: message }
    }

    override suspend fun updateLocation(place: Place) = inScope {
        var failure: IOException? = null
        for (share in toSharing(stored.value).takeIf { place.isValid }.orEmpty()) {
            changePlace(share.chatId, share.messageId, mine = true) { it.copy(place = place) }
            try {
                tellPlace(share.chatId, share.messageId)
            } catch (e: IOException) {
                failure = e // as outras conversas ainda podem receber
            }
        }
        failure?.let { throw it }
        Unit
    }

    /** Põe no servidor a posição atual da mensagem, ou o aviso de que ela acabou. */
    private suspend fun tellPlace(chatId: String, messageId: String) {
        val shown = find(chatId)?.messages?.find { it.mine && it.key == messageId }?.place ?: return
        tellPlace(chatId, shown)
        if (shown.untold) changePlace(chatId, messageId, mine = true) { it.copy(untold = false) }
    }

    private suspend fun tellPlace(chatId: String, shown: StoredPlace) {
        val left = (shown.until - clock() + 999) / 1_000
        if (left <= 0) return
        val update = ApiJson.encodeToString(PlaceUpdate(shown.place, shown.ended)).encodeToByteArray()
        try {
            api.updatePosition(chatId, shown.id, FileCipher.seal(update, Base64.decode(shown.key), shown.id), left)
        } catch (e: ApiException) {
            // Já venceu no servidor, ou a conversa não existe mais para esta conta: não há a quem contar.
            if (e.status != 409 && e.status != 404) throw e
        }
    }

    override fun stopSharing(chatId: String?) {
        scope.launch {
            val chats = if (chatId != null) listOf(chatId) else toSharing(stored.value).map { it.chatId }.distinct()
            chats.forEach { endSharing(it) }
        }
    }

    /** Para na hora neste aparelho e conta aos outros assim que houver rede. */
    private fun endSharing(chatId: String) {
        val shares = toSharing(stored.value).filter { it.chatId == chatId }
        for (share in shares) {
            changePlace(chatId, share.messageId, mine = true) { it.copy(ended = true, untold = true) }
            scope.launch { attempt { tellPlace(chatId, share.messageId) } }
        }
    }

    /** O que parou sem rede. */
    private suspend fun tellEnded() {
        for (chat in stored.value) {
            for (message in chat.messages) {
                if (message.mine && message.kind == Kind.Location && message.place?.untold == true) tellPlace(chat.id, message.key)
            }
        }
    }

    private suspend fun refreshPlaces() {
        val now = clock()
        val expected = stored.value.any { chat -> chat.messages.any { !it.mine && it.kind == Kind.Location && it.place?.isLive(now) == true } }
        if (expected) api.positions().forEach { receivePlace(it.chatId, it.id, it.payload) }
    }

    private fun receivePlace(chatId: String, id: String, payload: ByteArray) {
        val message = find(chatId)?.messages?.find { !it.mine && it.kind == Kind.Location && it.place?.id == id } ?: return
        val shown = message.place!!
        val update = FileCipher.open(payload, Base64.decode(shown.key), id)
            ?.let { runCatching { ApiJson.decodeFromString<PlaceUpdate>(it.decodeToString()) }.getOrNull() }
            ?.takeIf { it.place.isValid } ?: return
        // O servidor poderia repetir uma posição antiga.
        if (shown.ended || update.place.at < shown.place.at) return
        changePlace(chatId, message.key, mine = false) { it.copy(place = update.place, ended = update.ended) }
    }

    /** O id entra no endereço do servidor. */
    private fun StoredPlace.isValid(sentAt: Long): Boolean = place.isValid && (
        until == 0L || until - sentAt <= MAX_LIVE + 10 * 60_000 &&
            runCatching { isId(id) && Base64.decode(key).size == 32 }.getOrDefault(false)
        )

    // Lugares do grupo

    private fun toWatched(all: List<StoredChat>) = all.filterNot { it.left }.flatMap { chat ->
        chat.spots.filter { it.telling }.map { WatchedSpot("${chat.id}/${it.id}", it.place, it.radius) }
    }

    /** Muda o lugar e conta ao grupo na mesma gravação. */
    private fun StoredChat.telling(kind: Kind, note: SpotNote) =
        copy(messages = messages + StoredMessage(newId(), kind, mine = true, ApiJson.encodeToString(note), clock()))

    override fun addSpot(chatId: String, name: String, place: Place, radius: Int) {
        val note = SpotNote(newId(), name, place, radius, user.id).cleaned()?.takeIf { it.isPlace } ?: return
        commit(chatId) { chat ->
            if (!chat.group || chat.left || chat.spots.size >= MAX_SPOTS) return@commit chat
            chat.copy(spots = chat.spots + StoredSpot(note.id, note.name, place, radius, user.id), spotsSent = chat.spotsSent + chat.devices())
                .telling(Kind.SpotAdded, note)
        }
        outbox.trySend(Unit)
    }

    override fun removeSpot(chatId: String, spotId: String) {
        commit(chatId) { chat ->
            val spot = chat.spots.find { it.id == spotId && !chat.left && (it.owner == user.id || chat.admin) } ?: return@commit chat
            chat.withoutSpot(spotId).telling(Kind.SpotRemoved, spot.note())
        }
        outbox.trySend(Unit)
    }

    override fun tellSpot(chatId: String, spotId: String, on: Boolean): Boolean {
        val full = turn.hold {
            if (on && toWatched(stored.value).size >= MAX_WATCHED_SPOTS) return@hold true
            commit(chatId) { chat ->
                val spot = chat.spots.find { it.id == spotId && it.telling != on && !chat.left } ?: return@commit chat
                chat.changeSpot(spotId) { it.quiet().copy(telling = on, passes = it.passes - user.id) }.telling(Kind.SpotTelling, spot.note(on))
            }
            false
        }
        outbox.trySend(Unit)
        return !full
    }

    override suspend fun passSpot(id: String, inside: Boolean) = inScope {
        val (chatId, spotId) = id.split('/').takeIf { it.size == 2 } ?: return@inScope false
        var tells = false
        commit(chatId) { chat ->
            val spot = chat.spots.find { it.id == spotId && it.telling && it.inside != inside && !chat.left } ?: return@commit chat
            if (spot.inside == null) {
                // A primeira leitura não é uma chegada, mas o grupo passa a ver que a pessoa está lá.
                val first = chat.changeSpot(spotId) { it.copy(inside = inside, passes = if (inside) it.passes + (user.id to SpotPass(clock(), true, already = true)) else it.passes) }
                tells = inside
                return@commit if (inside) first.telling(Kind.SpotTelling, first.spots.first { it.id == spotId }.telling(user.id)) else first
            }
            tells = true
            chat.changeSpot(spotId) { it.copy(inside = inside, passes = it.passes + (user.id to SpotPass(clock(), inside))) }
                .telling(if (inside) Kind.SpotArrived else Kind.SpotLeft, spot.note())
        }
        if (tells) outbox.trySend(Unit)
        tells
    }

    private fun StoredChat.changeSpot(id: String, change: (StoredSpot) -> StoredSpot) = copy(spots = spots.map { if (it.id == id) change(it) else it })

    private fun StoredChat.withoutSpot(id: String) = copy(spots = spots.filterNot { it.id == id }, spotsGone = (spotsGone - id + id).takeLast(50))

    private fun StoredChat.forgetInSpots(people: Set<String>) = if (people.isEmpty()) this else copy(spots = spots.map { it.without(people) }, spotsSent = spotsSent - people)

    /** O aparelho atual de cada pessoa do grupo. */
    private fun StoredChat.devices() = people.mapNotNull { id -> keyOf(id)?.let { id to it } }.toMap()

    /** Conta os lugares a quem entrou no grupo ou trocou de aparelho. */
    private fun StoredChat.introduceSpots(): StoredChat {
        val now = devices()
        if (!group || left || spots.isEmpty() || now.all { (id, key) -> spotsSent[id] == key }) return this
        val here = people + user.id
        // Cada lugar é contado por uma pessoa só: quem o cadastrou ou, se ela saiu, alguém que todos calculam igual.
        val spare = here.filter { id -> members.none { it.id == id && it.agent != null } }.min()
        return spots.fold(copy(spotsSent = spotsSent + now)) { chat, spot ->
            val shown = if ((spot.owner.takeIf { it in here } ?: spare) == user.id) chat.telling(Kind.SpotShown, spot.introduction()) else chat
            if (spot.telling) shown.telling(Kind.SpotTelling, spot.telling(user.id)) else shown
        }
    }

    /**
     * Uma vez em cada grupo que já existia quando o app foi atualizado. Pede os lugares a quem já os conhece e conta
     * de novo os daqui: quem atualizou antes pode ter pedido quando este aparelho ainda não sabia responder.
     */
    private fun StoredChat.catchUpSpots(): StoredChat {
        if (!group || left || spotsAsked) return this
        outbox.trySend(Unit)
        return copy(spotsAsked = true, spotsSent = emptyMap(), messages = messages + StoredMessage(newId(), Kind.SpotAsk, mine = true, "", clock()))
            .introduceSpots()
    }

    /** Há uma resposta a um pedido de lugares esperando para sair. */
    private var spotsOwed = false

    private fun StoredChat.answerSpots(asker: String): StoredChat {
        if (spots.isEmpty()) return this
        spotsOwed = true
        outbox.trySend(Unit)
        return copy(spotsSent = spotsSent - asker).introduceSpots()
    }

    /** `null` se o que chegou não vale, e então não aparece. */
    private fun spotsFor(chat: StoredChat, sender: String, message: StoredMessage): StoredChat? {
        val note = message.spot ?: return null
        val known = chat.spots.find { it.id == note.id }
        return when (message.kind) {
            Kind.SpotAdded, Kind.SpotShown -> {
                // Além do limite, porque duas pessoas podem cadastrar ao mesmo tempo.
                if (known != null || note.id in chat.spotsGone || !note.isPlace || chat.spots.size >= 2 * MAX_SPOTS) return null
                val owner = if (message.kind == Kind.SpotAdded) sender else note.owner
                // Quem avisa pode ter contado isso antes de o lugar chegar aqui.
                val told = chat.messages.filter { !it.mine && it.author in chat.people && it.kind == Kind.SpotTelling && it.spot?.id == note.id }
                told.fold(chat.copy(spots = chat.spots + StoredSpot(note.id, note.name, note.place!!, note.radius, owner))) { all, one -> all.toldBy(one.author!!, one) }
            }
            Kind.SpotRemoved -> {
                val allowed = known != null && (known.owner == sender || chat.members.any { it.id == sender && it.admin })
                if (allowed) chat.withoutSpot(note.id) else null
            }
            Kind.SpotTelling -> chat.toldBy(sender, message)
            else -> {
                val pass = SpotPass(message.sentAt, message.kind == Kind.SpotArrived)
                if (note.name.isEmpty()) return null
                chat.changeSpot(note.id) { spot ->
                    if (sender in spot.tellers && pass.at >= (spot.passes[sender]?.at ?: 0)) spot.copy(passes = spot.passes + (sender to pass)) else spot
                }
            }
        }
    }

    /** Alguém começou a avisar em um lugar, ou parou. */
    private fun StoredChat.toldBy(sender: String, message: StoredMessage): StoredChat {
        val note = message.spot ?: return this
        return changeSpot(note.id) { spot ->
            if (!note.on) return@changeSpot spot.without(setOf(sender))
            val here = SpotPass(minOf(note.here, message.sentAt), arrived = true, note.already)
            val news = note.here > 0 && here.at >= (spot.passes[sender]?.at ?: 0)
            spot.copy(tellers = spot.tellers + sender, passes = if (news) spot.passes + (sender to here) else spot.passes)
        }
    }

    override fun markRead(chatId: String) {
        scope.launch {
            if (find(chatId)?.markedUnread == true) commit(chatId) { it.copy(markedUnread = false) }
            val last = find(chatId)?.messages?.filter { !it.mine }?.maxOfOrNull { it.serverId ?: 0 } ?: return@launch
            if (last > find(chatId)!!.readId) commit(chatId) { it.copy(readId = last) }
            attempt { acknowledge(chatId) }
        }
    }

    override fun markUnread(chatId: String) = commit(chatId) { if (it.unread > 0) it else it.copy(markedUnread = true) }

    override fun onTyping(chatId: String) {
        if (chatId == StoredChat.SELF) return
        val now = clock()
        if (now - lastTypingSent < 3_000) return
        lastTypingSent = now
        api.sendTyping(chatId)
    }

    override fun openSelfChat(): String {
        commitAll { all ->
            if (all.any { it.isSelf }) {
                all.map { if (it.isSelf) it.copy(hidden = false) else it }
            } else {
                all + StoredChat(StoredChat.SELF, user, openedAt = clock())
            }
        }
        return StoredChat.SELF
    }

    override suspend fun startChat(username: String): String {
        if (username.trim().removePrefix("@").equals(user.username, ignoreCase = true)) return openSelfChat()
        val chat = api.createChat(username)
        addChat(chat)
        commit(chat.id) { it.copy(hidden = false) }
        return chat.id
    }

    // Organizar

    override fun setPinned(chatId: String, pinned: Boolean): Boolean = turn.hold {
        if (pinned && stored.value.count { it.pinnedAt > 0 && it.id != chatId } >= MAX_PINNED) return false
        commit(chatId) { it.copy(pinnedAt = if (pinned) clock() else 0) }
        true
    }

    override val lists: StateFlow<List<ChatList>> get() = _lists

    override fun saveList(list: ChatList) = keepLists { all ->
        val clean = list.copy(name = list.name.trim().take(MAX_LIST_NAME))
        when {
            clean.name.isEmpty() -> all
            all.any { it.id == clean.id } -> all.map { if (it.id == clean.id) clean else it }
            else -> (all + clean).take(MAX_LISTS)
        }
    }

    override fun deleteList(id: String) = keepLists { all -> all.filter { it.id != id } }

    private fun keepLists(change: (List<ChatList>) -> List<ChatList>) = turn.hold {
        val after = change(_lists.value)
        store.saveLists(after)
        _lists.value = after
    }

    override fun linkPhoneContact(chatId: String, phone: PhoneContact?) {
        val name = phone?.name?.trim()?.take(60)
        if (phone != null && name.isNullOrEmpty()) return
        val numbers = phone?.let { SharedContact(it.name, it.phones).cleaned() }?.phones.orEmpty()
        commit(chatId) { if (it.group || it.isSelf) it else it.copy(phone = phone?.copy(name = name!!, phones = numbers)) }
    }

    override fun setFavorite(chatId: String, favorite: Boolean) = commit(chatId) { if (it.isSelf) it else it.copy(favorite = favorite) }

    override fun setAlerts(chatId: String, alerts: ChatAlerts) = commit(chatId) { if (it.isSelf) it else it.copy(alerts = alerts) }

    override val alertSettings: StateFlow<AlertSettings> get() = _alertSettings

    override fun saveAlertSettings(settings: AlertSettings) = turn.hold {
        store.saveAlerts(settings)
        _alertSettings.value = settings
    }

    /** O nome da agenda, pelo id da pessoa. Vale também nos grupos. */
    private fun phoneNames() = stored.value.mapNotNull { chat -> chat.phone?.let { phone -> chat.peer?.id?.let { it to phone.name } } }.toMap()

    override suspend fun createGroup(title: String, usernames: List<String>, agent: String?): String {
        val chat = syncing.withLock {
            api.createGroup(newGroupId, usernames).also {
                addChat(it, invited = false)
                tellWaiting(it, usernames)
                if (agent != null) invite(agent, it.id)
            }
        }
        newGroupId = newId()
        announce(chat.id, Kind.GroupCreated, title)
        return chat.id
    }

    override suspend fun addMembers(chatId: String, usernames: List<String>) {
        syncing.withLock {
            val chat = api.addMembers(chatId, usernames)
            sync(chat)
            tellWaiting(chat, usernames)
        }
        // Já abre as chaves novas e conta o nome do grupo a quem entrou.
        find(chatId)?.let { announce(chatId, Kind.GroupTitle, it.title) }
    }

    /** Quem depende de um guardião só entra no grupo depois que ele aprova. */
    private fun tellWaiting(chat: ChatDto, usernames: List<String>) {
        val inside = chat.members.mapNotNull { it.username?.lowercase() }.toSet()
        val waiting = usernames.map { it.trim().removePrefix("@").lowercase() }.filter { it !in inside }
        if (waiting.isEmpty()) return
        val names = waiting.joinToString(", ") { "@$it" }
        val text = if (waiting.size == 1) "$names entra no grupo quando o convite for aceito." else "Entram no grupo quando o convite for aceito: $names."
        commit(chat.id) { it.copy(messages = it.messages + notice(text)) }
    }

    /** Junto com um grupo novo. Se o agente não puder entrar, o grupo já existe e segue sem ele. */
    private suspend fun invite(agent: String, chatId: String) {
        val problem = try {
            sync(api.addAgent(chatId, agent))
            return
        } catch (e: ApiException) {
            e.message.orEmpty()
        } catch (_: IOException) {
            "Tente de novo nos dados do grupo."
        }
        commit(chatId) { it.copy(messages = it.messages + notice("O agente de IA não entrou no grupo. $problem".trim())) }
    }

    override suspend fun agents() = api.agents()

    override suspend fun addAgent(chatId: String, kind: String) {
        syncing.withLock { sync(api.addAgent(chatId, kind)) }
        // Já abre as chaves novas e conta o nome do grupo ao agente.
        find(chatId)?.let { announce(chatId, Kind.GroupTitle, it.title) }
    }

    override suspend fun agent(chatId: String) = api.agent(chatId)

    override suspend fun calendarLink(chatId: String) = api.calendarLink(chatId)

    override suspend fun connectCalendar(ticket: String) = api.connectCalendar(ticket)

    override suspend fun disconnectCalendar(chatId: String) = api.disconnectCalendar(chatId)

    override suspend fun removeMember(chatId: String, userId: String) {
        api.removeMember(chatId, userId)
        sync()
    }

    override suspend fun makeAdmin(chatId: String, userId: String) {
        api.makeAdmin(chatId, userId)
        sync()
    }

    override suspend fun leaveGroup(chatId: String) = syncing.withLock {
        api.removeMember(chatId, user.id)
        commit(chatId) { it.leave("Você saiu do grupo.") }
    }

    override fun renameGroup(chatId: String, title: String) = announce(chatId, Kind.GroupRenamed, title)

    override fun setGroupPhoto(chatId: String, jpeg: ByteArray?) {
        if (!keepPhoto(chatId, jpeg, nextPhotoAt(chatId))) return
        val version = photos.value.getValue(chatId)
        commit(chatId) { it.copy(groupPhotoMine = true, groupPhotoSent = it.versions(version)) }
        val text = if (jpeg == null) REMOVED else ""
        enqueue(chatId, StoredMessage(newId(), Kind.GroupPhoto, mine = true, text, clock()))
    }

    override fun setMyPhoto(jpeg: ByteArray?) {
        if (!keepPhoto(user.id, jpeg, nextPhotoAt(user.id))) return
        // Quem nunca recebeu nada desta conta não precisa saber como ela é.
        commitAll { all -> all.map { if (it.hasMyWords) it.introduce() else it } }
        outbox.trySend(Unit)
    }

    private fun nextPhotoAt(id: String) = maxOf(clock(), (photos.value[id]?.at ?: 0) + 1)

    /** Guarda a foto se ela for mais nova que a atual. */
    private fun keepPhoto(id: String, jpeg: ByteArray?, at: Long): Boolean = turn.hold {
        val old = photos.value[id]
        if (at <= (old?.at ?: 0) || (jpeg != null && jpeg.size > MAX_PORTRAIT)) return false
        val name = if (jpeg == null) "" else "retrato-${newId()}"
        if (jpeg != null) {
            try {
                media.makeFolders()
                LocalFile(media, name).writeBytes(jpeg)
            } catch (_: IOException) {
                return false // sem espaço no aparelho
            }
        }
        val all = photos.value + (id to StoredPhoto(name, at))
        store.savePhotos(all)
        photos.value = all
        if (!old?.file.isNullOrEmpty()) LocalFile(media, old!!.file).delete()
        true
    }

    private fun photoPath(id: String) = photos.value[id]?.file?.takeIf { it.isNotEmpty() }?.let { LocalFile(media, it).path }

    /** A versão da foto junto com o aparelho: quem troca de aparelho precisa receber de novo. */
    private fun StoredChat.versions(photo: StoredPhoto) =
        people.mapNotNull { id -> keyOf(id)?.let { id to "${photo.at}/$it" } }.toMap()

    /** Põe na fila as fotos que alguém da conversa ainda não tem. */
    private fun StoredChat.introduce(): StoredChat {
        if (isSelf || left) return this
        var chat = this
        fun add(kind: Kind, text: String) {
            chat = chat.copy(messages = chat.messages + StoredMessage(newId(), kind, mine = true, text, clock()))
        }
        photos.value[user.id]?.let { versions(it) }?.let {
            if (it.any { (id, version) -> photoSent[id] != version }) {
                add(Kind.Profile, "")
                chat = chat.copy(photoSent = it)
            }
        }
        if (group && groupPhotoMine) {
            photos.value[id]?.let { versions(it) }?.let {
                if (it.any { (id, version) -> groupPhotoSent[id] != version }) {
                    add(Kind.GroupTitle, title)
                    chat = chat.copy(groupPhotoSent = it)
                }
            }
        }
        return chat
    }

    override fun eraseMessage(chatId: String, messageId: String, everyone: Boolean) {
        scope.launch {
            val chat = find(chatId) ?: return@launch
            val message = chat.messages.find { it.key == messageId } ?: return@launch
            val forAll = everyone && message.mine && !chat.isSelf && !chat.left
            if (toSharing(listOf(chat)).any { it.messageId == messageId }) quit(chatId, message)
            // Uma versão antiga mostra cada correção como uma mensagem, que precisa sumir junto.
            val shown = if (forAll) chat.messages.filter { it.corrects(messageId) && !it.untouched }.map { it.key } else emptyList()
            commit(chatId) { c ->
                val erased = c.change(messageId, message.mine) { it.erased(if (forAll) Kind.Erased else Kind.Hidden) }
                if (!forAll) erased else erased.copy(messages = erased.messages.map { if (it.corrects(messageId)) it.erased(Kind.Hidden) else it })
            }
            discard(chatId, message)
            // O que nunca saiu daqui não precisa ser apagado em mais nenhum lugar.
            if (forAll && (message.serverId != null || message.payload != null)) {
                for (id in shown + messageId) enqueue(chatId, StoredMessage(newId(), Kind.EraseRequest, mine = true, id, clock()))
            }
        }
    }

    /** A mensagem vai sumir daqui, então o aviso de que acabou não pode depender dela. */
    private fun quit(chatId: String, message: StoredMessage) {
        val shown = message.place ?: return
        scope.launch { attempt { tellPlace(chatId, shown.copy(ended = true)) } }
    }

    override fun clearChat(chatId: String) {
        scope.launch {
            val old = find(chatId) ?: return@launch
            val shares = toSharing(listOf(old)).map { it.messageId }
            old.messages.forEach { if (it.key in shares) quit(chatId, it) }
            commit(chatId) { it.copy(messages = emptyList(), markedUnread = false, hidden = !it.group || it.left, pinnedAt = if (!it.group || it.left) 0 else it.pinnedAt) }
            old.messages.forEach { discard(chatId, it) }
        }
    }

    /** Muda o nome do grupo aqui e conta aos outros em uma mensagem cifrada. */
    private fun announce(chatId: String, kind: Kind, title: String) {
        val name = title.trim().take(MAX_TITLE)
        commit(chatId) { if (kind == Kind.GroupTitle) it else it.copy(title = name, titleAt = clock()) }
        enqueue(chatId, StoredMessage(newId(), kind, mine = true, name, clock()))
    }

    override fun securityCode(chatId: String, userId: String?): String? {
        val chat = find(chatId)?.takeIf { !it.isSelf } ?: return null
        val person = userId ?: chat.peer?.id ?: return null
        return chat.keyOf(person)?.let { device.safetyNumber(person, it) }
    }

    // Conexão

    private suspend fun stayConnected() {
        var wait = 1_000L
        while (true) {
            try {
                attempt {
                    api.listen(
                        onOpen = {
                            registerPush()
                            publishKeys()
                            sync()
                            attempt { guardianship?.refresh() }
                            attempt { tellEnded() }
                            attempt { lookForBackup() }
                            attempt { browsers?.connected() }
                            wait = 1_000L
                            outbox.trySend(Unit)
                        },
                        onEvent = ::onEvent,
                    )
                }
            } finally {
                browsers?.disconnected()
            }
            delay(wait)
            wait = (wait * 2).coerceAtMost(30_000L)
        }
    }

    private suspend fun registerPush() {
        for (address in pushAddresses.value - registeredPush) {
            api.registerPush(address)
            // Um endereço novo toma o lugar do antigo do mesmo tipo.
            registeredPush.removeAll { it.service == address.service }
            registeredPush += address
        }
    }

    override suspend fun fetch(): List<Chat> {
        // A falha volta como valor: uma exceção dentro do `async` derrubaria o escopo inteiro.
        val result = scope.async {
            val before = stored.value.associate { it.id to it.syncedId }
            try {
                sync()
            } catch (e: ApiException) {
                if (e.status != 401) return@async Result.failure(e)
                onUnauthorized()
            } catch (e: IOException) {
                return@async Result.failure(e)
            }
            // Com o app fechado, só assim quem pediu os lugares não espera esta pessoa abrir o Phup.
            if (spotsOwed) attempt { spotsOwed = !flush() }
            val news = stored.value.filter { chat ->
                chat.unread > 0 && chat.messages.any { chat.isNews(it) && (it.serverId ?: 0) > (before[chat.id] ?: 0) }
            }
            Result.success(toChats(news))
        }
        return result.await().getOrThrow()
    }

    /** Deixa chaves públicas no servidor para outras pessoas conseguirem abrir conversas. */
    private suspend fun publishKeys() {
        val fresh = clock() - keysUploadedAt < KEYS_MAX_AGE
        if (fresh && api.remainingKeys() >= KEYS_MINIMUM) return
        val packages = turn.hold {
            val packages = device.keyPackages(KEYS_BATCH) to device.lastResortKeyPackage()
            // As partes secretas são gravadas antes de alguém poder usar as públicas.
            store.save(stored.value, stored.value, device.takeChanges())
            packages
        }
        api.uploadKeys(packages.first, packages.second)
        keysUploadedAt = clock()
        store.setKeysUploadedAt(keysUploadedAt)
    }

    /** Busca o que mudou enquanto o app esteve desconectado. */
    private suspend fun sync() = syncing.withLock {
        val known = stored.value.filter { it.group && !it.left }.map { it.id }
        // Antes de confirmar qualquer coisa: a escolha pode ter sido feita em outro aparelho.
        api.privacy()?.let { applyReadReceipts(it.readReceipts) }
        val remote = api.chats()
        val blocked = try {
            api.blocks().map { it.id }.toSet()
        } catch (e: ApiException) {
            if (e.status != 404) throw e
            null // servidor de antes do bloqueio
        }
        for (chat in remote) {
            sync(chat)
            if (blocked != null && !chat.group) commit(chat.id) { it.copy(blocked = it.peer?.id in blocked) }
        }
        for (id in known - remote.map { it.id }.toSet()) {
            commit(id) { if (it.left) it else it.leave("Você não está mais no grupo.") }
        }
        attempt { refreshPlaces() }
    }

    private suspend fun sync(remote: ChatDto) {
        addChat(remote)
        // Antes das mensagens, que podem ser de quem acabou de entrar.
        commit(remote.id) { it.updatePeople(remote) }
        while (true) {
            val from = find(remote.id)!!.syncedId
            if (from >= remote.lastId) break
            val page = api.envelopes(remote.id, after = from)
            page.forEach(::receive)
            if (page.size < PAGE_SIZE) break
        }
        releaseCalls()
        commit(remote.id) { local ->
            var chat = local.copy(
                peerDeliveredId = maxOf(local.peerDeliveredId, remote.peerDeliveredId),
                peerReadId = maxOf(local.peerReadId, remote.peerReadId),
            )
            val mine = chat.candidate
            if (mine != null && remote.ready && mine.generation == remote.generation) {
                chat = chat.adopt(mine) // o servidor aceitou, mas a resposta se perdeu
            }
            if (chat.group) chat = chat.requeueLost(remote.members.filter { it.id != user.id })
            if (remote.ready) {
                chat.copy(needsGroup = remote.generation !in chat.groups)
            } else {
                if (chat.candidate != null && chat.candidate.generation <= remote.generation) chat = chat.dropCandidate()
                if (!chat.group) chat = chat.requeueUndelivered()
                chat.copy(needsGroup = true)
            }.catchUpSpots()
        }
        acknowledge(remote.id)
    }

    private fun toStored(member: MemberDto) = StoredMember(member.id, member.username, member.name, member.admin, agent = member.agent)

    private fun StoredChat.updatePeople(remote: ChatDto): StoredChat {
        val others = remote.members.filter { it.id != user.id }
        if (!group) {
            val same = others.find { it.id == peer?.id } ?: return this
            return copy(peer = UserDto(same.id, same.username, same.name))
        }
        val now = others.map(::toStored)
        val ids = now.map { it.id }.toSet()
        val gone = members.filter { it.id !in ids }
        val notices = buildList {
            if (left) add("Você voltou ao grupo.")
            now.filter { it.id !in people }.forEach { add("${it.label} entrou no grupo.") }
            gone.filter { it.active }.forEach { add("${it.label} saiu do grupo.") }
        }
        return copy(
            members = now + gone.map { it.copy(active = false, admin = false) },
            admin = remote.members.any { it.id == user.id && it.admin },
            left = false,
            hidden = hidden && !left,
            messages = messages + notices.map(::notice),
        ).forgetInSpots(gone.map { it.id }.toSet())
    }

    /** O histórico fica; as chaves, não. */
    private fun StoredChat.leave(reason: String): StoredChat {
        val chat = dropCandidate()
        chat.groups.values.forEach { crypto { device.deleteGroup(it) } }
        return chat.copy(
            groups = emptyMap(),
            left = true,
            admin = false,
            spots = emptyList(),
            spotsSent = emptyMap(),
            needsGroup = true,
            broken = false,
            messages = messages.map {
                val shown = if (it.mine) it.place else null
                val message = if (shown != null && shown.until > 0) it.with(text = ApiJson.encodeToString(shown.copy(ended = true))) else it
                if (message.pending) message.with(failed = true, payload = null) else message
            } + notice(reason),
        )
    }

    private fun notice(text: String) =
        StoredMessage(newId(), Kind.Notice, mine = false, text, clock())

    private suspend fun onEvent(event: EventDto) {
        when (event) {
            is EventDto.Envelope -> {
                val envelope = event.envelope
                if (find(envelope.chatId) == null) {
                    sync() // alguém abriu uma conversa nova
                } else {
                    receive(envelope)
                    releaseCalls()
                    stopTyping(envelope.chatId)
                    attempt { acknowledge(envelope.chatId) }
                }
                outbox.trySend(Unit)
            }
            is EventDto.Receipt -> commit(event.chatId) {
                it.copy(
                    peerDeliveredId = maxOf(it.peerDeliveredId, event.deliveredId),
                    peerReadId = maxOf(it.peerReadId, event.readId),
                )
            }
            is EventDto.Typing -> {
                typingTimeouts.remove(event.chatId)?.cancel()
                val chat = find(event.chatId) ?: return
                val label = if (chat.group) "${chat.named(phoneNames()).nameOf(event.userId).substringBefore(' ')} está digitando" else "digitando"
                _typing.update { it + (event.chatId to label) }
                typingTimeouts[event.chatId] = scope.launch {
                    delay(5_000)
                    _typing.update { it - event.chatId }
                }
            }
            is EventDto.Position -> receivePlace(event.chatId, event.id, event.payload)
            is EventDto.Members -> {
                sync()
                outbox.trySend(Unit)
            }
            EventDto.Guardian -> attempt { guardianship?.refresh() }
            is EventDto.Browser -> browsers?.changed(event.id, event.online)
            is EventDto.BrowserData -> browsers?.receive(event.id, event.payload)
        }
    }

    private fun stopTyping(chatId: String) {
        typingTimeouts.remove(chatId)?.cancel()
        _typing.update { it - chatId }
    }

    /** Conta ao servidor o que já está guardado aqui; só então ele apaga da fila. */
    private suspend fun acknowledge(chatId: String) {
        val chat = find(chatId)?.takeIf { !it.left } ?: return
        val shows = _readReceipts.value
        if (shows && chat.readId > chat.ackedReadId) {
            api.receipt(chatId, chat.readId, read = true)
            commit(chatId) { it.copy(ackedReadId = maxOf(it.ackedReadId, chat.readId), ackedId = maxOf(it.ackedId, chat.readId)) }
        }
        if (chat.syncedId > (if (shows) maxOf(chat.ackedId, chat.readId) else chat.ackedId)) {
            api.receipt(chatId, chat.syncedId, read = false)
            commit(chatId) { it.copy(ackedId = maxOf(it.ackedId, chat.syncedId)) }
        }
    }

    // Receber

    private fun receive(envelope: EnvelopeDto) = commit(envelope.chatId) { chat ->
        if (envelope.id <= chat.syncedId || (!chat.group && envelope.senderId != chat.peer?.id)) return@commit chat
        val opened = when (envelope.kind) {
            "welcome" -> chat.join(envelope)
            "message" -> chat.open(envelope)
            else -> chat
        }
        opened.copy(syncedId = envelope.id)
    }

    private fun StoredChat.join(envelope: EnvelopeDto): StoredChat {
        val group = crypto { device.joinGroup(envelope.payload, envelope.senderId, pair = !group) }
            ?: return copy(needsGroup = true, broken = true)
        val chat = if (candidate != null && candidate.generation <= envelope.generation) dropCandidate() else this
        return chat.withGroup(envelope.generation, group.id, group.members.associate { it.userId to it.key })
    }

    private fun StoredChat.open(envelope: EnvelopeDto): StoredChat {
        if (messages.any { !it.mine && it.key == envelope.clientId }) return this // reenvio
        val chat = if (candidate?.generation == envelope.generation) adopt(candidate) else this
        val body = chat.groups[envelope.generation]
            ?.let { group -> crypto { device.decrypt(group, envelope.payload) } }
            ?.takeIf { it.sender == envelope.senderId }
            ?.let { runCatching { ApiJson.decodeFromString<Body>(it.plaintext.decodeToString()) }.getOrNull() }
            ?.takeIf { it.id == envelope.clientId && it.file?.isValid() != false }
        val attachment = body?.attachment?.takeIf { body.event == null && body.file == null && it.isValid("file", "sticker", "gif") && (it.type == "file" || it.size <= MAX_AUTO_DOWNLOAD) }
        val file = body?.file ?: attachment
        val video = attachment?.takeIf { it.video && it.type == "file" }
        val edits = body?.edits?.takeIf { body.event == null && file == null }
        val location = body?.location?.takeIf { body.event == null && edits == null && file == null && it.isValid(envelope.sentAt) }
        val gif = body?.gif?.takeIf { body.event == null && edits == null && file == null && location == null && it.isValid }
        val contact = body?.contact?.takeIf { body.event == null && edits == null && file == null && location == null && gif == null }?.cleaned()
        val spot = body?.spot?.takeIf { body.event != null }?.cleaned()
        val plainText = body != null && body.event == null && edits == null && file == null && location == null && gif == null && contact == null
        if (file != null) downloads.trySend(Unit)
        val opened = StoredMessage(
            key = envelope.clientId,
            kind = when {
                body == null -> Kind.Unreadable
                body.event != null -> EVENTS.entries.find { it.value == body.event }?.key
                    ?.takeIf { it.allowedIn(group) } ?: Kind.Hidden
                edits != null -> Kind.EditRequest
                location != null -> Kind.Location
                gif != null -> Kind.Gif
                contact != null -> Kind.Contact
                file == null -> Kind.Text
                attachment != null -> when (attachment.type) {
                    "sticker" -> Kind.Sticker
                    "gif" -> Kind.Gif
                    else -> Kind.File
                }
                file.type == "photo" -> Kind.Photo
                else -> Kind.Audio
            },
            mine = false,
            text = if (location != null) ApiJson.encodeToString(location.received()) else if (gif != null) ApiJson.encodeToString(gif) else if (contact != null) ApiJson.encodeToString(contact) else if (spot != null) ApiJson.encodeToString(spot) else if (attachment != null) video?.caption.orEmpty().take(MAX_CAPTION) else if (body?.event == EVENTS[Kind.Reaction]) body?.text.orEmpty() else body?.target ?: body?.text.orEmpty(),
            reply = if (body?.event == null) body?.reply?.cut() else null,
            author = envelope.senderId.takeIf { group },
            forwarded = body?.event == null && body?.forwarded == true,
            sentAt = minOf(body?.sentAt ?: envelope.sentAt, envelope.sentAt),
            serverId = envelope.id,
            styles = if (plainText) body.styles.within(body.text) else emptyList(),
            suggestions = if (plainText && chat.members.any { it.id == envelope.senderId && it.agent != null }) cleanSuggestions(body.suggestions) else emptyList(),
            file = file?.let {
                StoredFile(
                    it.id, it.key, it.width, it.height,
                    durationMs = it.durationMs.coerceIn(0, 60 * 60 * 1_000L),
                    waveform = it.waveform.take(60).map { level -> level.coerceIn(0, 100) },
                    name = if (video != null) VIDEO_NAME else if (attachment != null) safeFileName(it.name) else "",
                    size = if (attachment != null) it.size else 0,
                    parts = if (attachment != null) it.parts else 1,
                    wanted = attachment == null || it.size <= MAX_AUTO_DOWNLOAD,
                    video = video != null,
                )
            },
        )
        val placed = if (opened.kind.isSpot) spotsFor(chat, envelope.senderId, opened) else chat
        val message = when {
            placed == null -> opened.erased(Kind.Hidden)
            opened.kind == Kind.Text -> opened.with(link = body?.link?.let { receiveLink(opened, it) })
            video != null -> opened.with(file = opened.file?.copy(poster = keepPicture(opened, video.poster?.takeIf { it.size in 1..MAX_LINK_PICTURE })))
            else -> opened
        }
        // Um horário no futuro impediria qualquer mudança de nome depois desta.
        val titleAt = minOf(body?.titleAt ?: 0, envelope.sentAt)
        val photoAt = minOf(body?.photoAt ?: 0, envelope.sentAt)
        val newGroupPhoto = (message.kind == Kind.GroupPhoto || message.kind == Kind.GroupTitle) && keepPhoto(id, body?.photo, photoAt)
        if (message.kind == Kind.Profile) keepPhoto(envelope.senderId, body?.photo, photoAt)
        when (message.kind) {
            Kind.Moment -> receiveMoment(envelope.senderId, message, body?.moment, body?.text.orEmpty())
            Kind.MomentSeen -> changeMoment(message.text) {
                val known = it.author == user.id && id in it.audience && envelope.senderId !in it.viewers
                if (known) it.copy(viewers = it.viewers + envelope.senderId) else it
            }
            Kind.CallOffer, Kind.CallAnswer, Kind.CallEnd -> body?.call?.takeIf { it.id.length in 1..64 }?.let { note ->
                val step = CallStep.entries[message.kind.ordinal - Kind.CallOffer.ordinal]
                arriving += CallSignal(id, step, note, envelope.id) to envelope.sentAt
            }
            Kind.CallInvite, Kind.CallTalk -> body?.room
                ?.takeIf { it.id.length in 1..64 && it.link.length <= 64 && (it.action == RoomStep.Ring) == (message.kind == Kind.CallInvite) }
                ?.let { arrivingRooms += RoomSignal(id, envelope.senderId, it, envelope.id, envelope.sentAt) }
            Kind.MomentErased -> keepMoments { all -> all.copy(all = all.all.filterNot { it.id == message.text && it.author == envelope.senderId }) }
            else -> Unit
        }
        val messages = when (message.kind) {
            Kind.EditRequest -> editFor(chat, edits, message)
            Kind.EraseRequest -> eraseFor(chat, message)
            Kind.Reaction -> reactFor(chat, body?.target, envelope.senderId, message.text)
            else -> chat.messages
        }
        val renamed = group && !body?.title.isNullOrBlank() && titleAt > chat.titleAt
        return chat.copy(
            title = if (renamed) body!!.title!!.take(MAX_TITLE) else chat.title,
            titleAt = if (renamed) titleAt else chat.titleAt,
            groupPhotoMine = chat.groupPhotoMine && !newGroupPhoto,
            hidden = chat.hidden && !chat.isNews(message),
            // O texto de uma correção já está no lugar certo: aqui fica só a marca de que ela chegou.
            messages = messages + if (message.kind == Kind.EditRequest) message.erased(Kind.Hidden) else message,
            spots = placed?.spots ?: chat.spots,
            spotsGone = placed?.spotsGone ?: chat.spotsGone,
            needsGroup = chat.needsGroup || body == null,
            broken = chat.broken || body == null,
        ).let { if (message.kind == Kind.SpotAsk) it.answerSpots(envelope.senderId) else it }
    }

    /** Só vale para um endereço que está no texto: a prévia não pode falar de um lugar e o link levar a outro. */
    private fun receiveLink(message: StoredMessage, link: BodyLink): StoredLink? {
        val title = oneLine(link.title, MAX_LINK_TITLE)
        if (title.isEmpty() || findLinks(message.text).none { it.url == link.url }) return null
        val picture = keepPicture(message, link.picture?.takeIf { it.size in 1..MAX_LINK_PICTURE })
        return StoredLink(link.url, title, oneLine(link.description, MAX_LINK_DESCRIPTION), picture, link.width, link.height)
    }

    private fun StoredPlace.received() =
        copy(untold = false, name = if (until == 0L) oneLine(name, MAX_PLACE_NAME) else "", address = if (until == 0L) oneLine(address, MAX_PLACE_ADDRESS) else "")

    private fun StoredReply.cut() = copy(id = id.take(64), author = author.take(64), text = text.take(MAX_QUOTE))

    private fun reactFor(chat: StoredChat, target: String?, userId: String, emoji: String): List<StoredMessage> {
        // Só emoji: um texto aqui apareceria onde não deve.
        if (emoji.length > MAX_EMOJI || emoji.any { it.isLetterOrDigit() || it.isWhitespace() || it.isISOControl() }) return chat.messages
        return chat.messages.map { if (it.key == target && it.canReact) it.reacted(userId, emoji) else it }
    }

    /** Cada pessoa só corrige o que ela mesma escreveu. */
    private fun editFor(chat: StoredChat, target: String?, request: StoredMessage): List<StoredMessage> {
        val text = request.text.removePrefix(EDIT_LABEL).trim()
        if (text.isEmpty()) return chat.messages
        return chat.messages.map {
            if (!it.mine && it.key == target && it.author == request.author && it.canEdit) it.rewritten(text, edited = true) else it
        }
    }

    /** Cada pessoa só apaga o que ela mesma escreveu. */
    private fun eraseFor(chat: StoredChat, request: StoredMessage) = chat.messages.map {
        val matches = !it.mine && it.key == request.text && it.author == request.author &&
            (it.isPlain || it.kind == Kind.Unreadable)
        if (!matches) return@map it
        discard(chat.id, it)
        it.erased(Kind.Erased)
    }

    /** O id entra no endereço do servidor, e a chave precisa ter o tamanho certo. */
    private fun BodyFile.isValid(vararg types: String = arrayOf("photo", "audio")) = runCatching {
        type in types && size in 0..MAX_FILE && parts in 1..MAX_PARTS && isId(id) && Base64.decode(key).size == 32
    }.getOrDefault(false)

    /** Baixa e abre o que falta, uma parte por vez. Devolve `false` se precisa tentar de novo. */
    private suspend fun downloadAll(): Boolean {
        while (true) {
            // O que é pequeno passa na frente, mesmo que chegue no meio de um arquivo grande.
            val (chat, message) = stored.value
                .flatMap { chat -> chat.messages.filter { it.missingFile }.map { chat to it } }
                .minByOrNull { (_, message) -> message.file!!.parts } ?: break
            if (!downloadPart(chat.id, message, message.file!!)) return false
            if (unauthorized) return true
        }
        return downloadMoments()
    }

    /** A sessão acabou no meio dos downloads. */
    private var unauthorized = false

    private suspend fun downloadPart(chatId: String, message: StoredMessage, file: StoredFile): Boolean {
        val sealed = try {
            api.downloadFile(chatId, file.partId(file.done))
        } catch (e: ApiException) {
            if (e.status == 401) {
                unauthorized = true
                onUnauthorized()
                return true
            }
            if (e.status != 404) return false
            null
        } catch (_: IOException) {
            return false
        }
        val plain = sealed?.let { FileCipher.open(it, Base64.decode(file.key), file.partId(file.done)) }
        val partial = partialFile(message)
        var next = file.copy(gone = true)
        if (plain != null) {
            try {
                media.makeFolders()
                next = if (partial.continueAt(file.received, plain)) {
                    file.copy(done = file.done + 1, received = file.received + plain.size)
                } else {
                    file.copy(done = 0, received = 0) // o que já tinha descido se perdeu
                }
                val whole = next.done == next.parts
                if (message.kind.isAttachment && (next.received > next.size || (whole && next.received != next.size))) {
                    next = file.copy(gone = true)
                } else if (whole) {
                    if (!partial.moveTo(mediaFile(message))) return false
                    next = next.copy(ready = true)
                }
            } catch (_: IOException) {
                return false // sem espaço: a cópia do servidor continua lá
            }
        }
        if (find(chatId)?.messages?.any { !it.mine && it.key == message.key && it.missingFile } != true) {
            mediaFile(message).delete() // apagada enquanto baixava
            partial.delete()
            release(chatId, file)
            return true
        }
        commit(chatId) { c -> c.change(message.key, mine = false) { it.with(file = next) } }
        if (next.gone) partial.delete()
        if (next.ready) release(chatId, file)
        return true
    }

    // Grupos

    private fun StoredChat.adopt(candidate: Candidate) =
        copy(candidate = null).withGroup(candidate.generation, candidate.groupId, candidate.keys)

    private fun StoredChat.dropCandidate(): StoredChat {
        candidate?.let { crypto { device.deleteGroup(it.groupId) } }
        return copy(candidate = null)
    }

    private fun StoredChat.withGroup(generation: Int, groupId: String, keys: Map<String, String>): StoredChat {
        val all = groups + (generation to groupId)
        val kept = all.keys.sorted().takeLast(2).toSet()
        all.filterKeys { it !in kept }.values.forEach { old -> crypto { device.deleteGroup(old) } }
        // Alguém que entrou e saiu enquanto este aparelho estava desligado: não some da história.
        val strangers = if (group) keys.keys - members.map { it.id }.toSet() else emptySet()
        val moved = keys.filter { (id, key) -> keyOf(id).let { it != null && it != key } }.keys
        val notices = strangers.map { "Alguém que já saiu também participou do grupo." } +
            moved.map { "${nameOf(it)} entrou em outro aparelho. O código de segurança mudou." }
        val chat = copy(
            groups = all.filterKeys { it in kept },
            peerKeys = peerKeys + keys,
            groupSince = clock(),
            sentInGroup = 0,
            needsGroup = false,
            broken = false,
            members = members + strangers.map { StoredMember(it, active = false) },
        )
        // Em grupo, o reenvio espera o servidor dizer o que cada pessoa perdeu.
        return (if (moved.isEmpty() || group) chat else chat.requeueUndelivered())
            .let { it.copy(messages = it.messages + notices.map(::notice)) }
            // Em outro aparelho, a pessoa não avisa mais até ligar de novo.
            .forgetInSpots(moved)
            .introduceSpots()
    }

    /** Devolve `false` se outro grupo tomou a vez e a conversa precisa ser conferida. */
    private suspend fun openGroup(chatId: String): Boolean {
        val chat = find(chatId)!!
        if (chat.candidate == null) {
            val claimed = api.claim(chatId)
            // Só entra quem aparece na tela como participante.
            if (!chat.people.containsAll(claimed.members.map { it.userId })) return false
            val invited = claimed.members.map { Invitee(it.userId, it.keyPackage) }
                .let { all -> if (chat.group) all.filter(device::accepts) else all }
            commit(chatId) {
                val new = device.createGroup(invited)
                it.copy(
                    candidate = Candidate(
                        claimed.generation, newId(), new.group.id,
                        new.group.members.associate { member -> member.userId to member.key }, new.welcome,
                    ),
                )
            }
        }
        val candidate = find(chatId)?.candidate ?: return true
        try {
            api.openGroup(chatId, candidate)
        } catch (e: ApiException) {
            if (e.code != "group_taken") throw e
            commit(chatId) { if (it.candidate == candidate) it.dropCandidate() else it }
            return false
        }
        commit(chatId) { if (it.candidate == candidate) it.adopt(candidate) else it }
        return true
    }

    // Enviar

    /** Envia a fila em ordem. Devolve `false` se precisa tentar de novo. */
    private suspend fun flush(): Boolean = flushing.withLock { flushChats() }

    /** Um arquivo grande sobe aos poucos, e entre uma parte e outra saem as demais mensagens. */
    private suspend fun flushChats(): Boolean {
        while (true) {
            val done = flushMessages()
            val (chat, message) = stored.value.sortedByDescending { it.lastActivity }
                .firstNotNullOfOrNull { chat -> chat.nextUpload()?.let { chat to it } } ?: return done
            try {
                upload(chat.id, message, message.file!!)
            } catch (e: ApiException) {
                if (e.status == 401) onUnauthorized()
                return e.status == 401
            } catch (_: IOException) {
                return false
            }
        }
    }

    private val StoredMessage.uploading get() = pending && (kind == Kind.File || kind == Kind.Gif) && file?.uploaded == false

    private fun StoredChat.nextUpload() = if (left || people.isEmpty()) null else messages.firstOrNull { it.uploading }

    private suspend fun flushMessages(): Boolean {
        var done = true
        // A conversa em uso primeiro: ela não espera por outra que está com problema.
        for (id in stored.value.sortedByDescending { it.lastActivity }.map { it.id }) {
            try {
                if (!flush(id)) done = false
            } catch (e: ApiException) {
                if (e.status == 401) {
                    onUnauthorized()
                    return true
                }
                done = false // a outra pessoa pode estar sem aparelho; as demais conversas seguem
            } catch (_: IOException) {
                return false
            } catch (_: CryptoException) {
                done = false // chaves recusadas: nada sai até o servidor entregar as certas
            }
        }
        return done
    }

    private suspend fun flush(chatId: String): Boolean {
        repeat(MAX_CONFLICTS) {
            if (sendAll(chatId)) return true
            sync()
        }
        return false
    }

    /** Devolve `false` se as chaves da conversa mudaram no servidor. */
    private suspend fun sendAll(chatId: String): Boolean {
        while (true) {
            val chat = find(chatId) ?: return true
            if (chat.left || chat.people.isEmpty()) return true // espera alguém entrar
            // Uma chamada não espera na fila atrás de uma foto.
            val message = chat.messages.firstOrNull { it.pending && it.kind.isCallNote }
                ?: chat.messages.firstOrNull { it.pending && !it.uploading }?.takeIf { it.key !in previewing.value }
            // Um grupo recém-aberto que já falhou espera um pouco, para os dois lados não trocarem chaves sem parar.
            val repair = chat.broken && clock() - chat.groupSince > REPAIR_INTERVAL
            if (message == null && !repair) return true

            val worn = chat.sentInGroup >= GROUP_MAX_MESSAGES || clock() - chat.groupSince > GROUP_MAX_AGE
            if (chat.needsGroup || worn || chat.candidate != null) {
                if (!openGroup(chatId)) return false
                continue
            }
            if (message == null) return true

            val file = message.file
            if (file != null && !file.uploaded) {
                upload(chatId, message, file)
                continue
            }

            val generation = chat.generation
            val payload = message.payload?.takeIf { message.generation == generation } ?: run {
                val body = ApiJson.encodeToString(message.toBody(chat)).encodeToByteArray().takeIf { it.size <= MAX_WITH_PICTURE || (message.link == null && message.file?.poster != true) }
                    ?: ApiJson.encodeToString(message.toBody(chat, picture = false)).encodeToByteArray()
                val sealed = device.encrypt(chat.groups.getValue(generation), body)
                commit(chatId) { c ->
                    c.change(message.key) { it.with(payload = sealed, generation = generation) }
                        .copy(sentInGroup = c.sentInGroup + 1)
                }
                sealed
            }
            try {
                val call = message.kind == Kind.CallOffer || message.kind == Kind.CallInvite
                val sent = api.send(chatId, message.key, generation, payload, silent = message.kind.isSilent && !call, call = call)
                commit(chatId) { c ->
                    val done = c.change(message.key) {
                        val kept = if (it.kind.isCallNote) it.erased(it.kind) else it
                        kept.with(serverId = sent.id, payload = null)
                    }
                    // Avisar que vi um momento não conta como conversar com a pessoa.
                    if (message.kind.isSilent) done else done.copy(wrote = true).introduce()
                }
            } catch (e: ApiException) {
                if (e.code == "group_stale") return false
                failOrRetry(chatId, message, e)
            }
        }
    }

    private suspend fun upload(chatId: String, message: StoredMessage, file: StoredFile) {
        val plain = try {
            readPart(message, file)
        } catch (_: IOException) { // o arquivo não está mais aqui
            commit(chatId) { c -> c.change(message.key) { it.with(failed = true) } }
            return
        }
        val id = file.partId(file.done)
        try {
            api.uploadFile(chatId, id, FileCipher.seal(plain, Base64.decode(file.key), id))
            val done = file.done + 1
            commit(chatId) { c -> c.change(message.key) { it.with(file = it.file?.copy(done = done, uploaded = done >= file.parts)) } }
        } catch (e: ApiException) {
            failOrRetry(chatId, message, e)
        }
    }

    private fun readPart(message: StoredMessage, file: StoredFile): ByteArray {
        if (file.parts == 1) return mediaFile(message).readBytes()
        val start = file.done.toLong() * FILE_PART
        return mediaFile(message).readPart(start, minOf(FILE_PART.toLong(), file.size - start).toInt())
    }

    /** Erros passageiros voltam para a fila; se o servidor recusou de vez, insistir não adianta. */
    private fun failOrRetry(chatId: String, message: StoredMessage, e: ApiException) {
        if (e.status !in 400..499 || e.status in listOf(401, 408, 429)) throw e
        commit(chatId) { c -> c.change(message.key) { it.with(failed = true, payload = null) } }
    }

    private fun StoredMessage.toBody(chat: StoredChat, picture: Boolean = true): Body {
        val portrait = when (kind) {
            Kind.Profile -> user.id
            Kind.GroupPhoto, Kind.GroupTitle -> chat.id
            else -> null
        }
        val moment = if (kind == Kind.Moment) storedMoments.value.all.find { it.id == text } else null
        val shown = place?.copy(untold = false)
        if (shown != null) {
            // As versões até a 1.0 mostram só este texto.
            val link = "https://www.openstreetmap.org/?mlat=${shown.place.latitude}&mlon=${shown.place.longitude}#map=16/${shown.place.latitude}/${shown.place.longitude}"
            return Body(
                key, "Localização: $link", sentAt, location = shown, reply = reply, forwarded = forwarded,
                title = chat.title.takeIf { chat.group && it.isNotEmpty() }, titleAt = chat.titleAt,
            )
        }
        val gif = gif
        if (gif != null) {
            return Body(
                key, "GIF: ${gif.url}", sentAt, gif = gif, reply = reply, forwarded = forwarded,
                title = chat.title.takeIf { chat.group && it.isNotEmpty() }, titleAt = chat.titleAt,
            )
        }
        val contact = contact
        if (contact != null) {
            return Body(
                key, "Contato: ${contact.name}\n${contact.phones.joinToString("\n")}", sentAt, contact = contact, reply = reply, forwarded = forwarded,
                title = chat.title.takeIf { chat.group && it.isNotEmpty() }, titleAt = chat.titleAt,
            )
        }
        if (kind.isSpot) {
            return Body(key, "", sentAt, event = EVENTS[kind], spot = spot, title = chat.title.takeIf { it.isNotEmpty() }, titleAt = chat.titleAt)
        }
        if (kind.isAttachment && file != null) {
            val (type, label) = when (kind) {
                Kind.Sticker -> "sticker" to "Sticker"
                Kind.Gif -> "gif" to "GIF"
                else -> "file" to if (file.video) "Vídeo" else "Arquivo: ${file.name}"
            }
            val poster = linkPicture(this).takeIf { picture && file.poster && it.exists() }?.readBytes()
            return Body(
                key, "$label\nAtualize o Phup para abrir.", sentAt, reply = reply, forwarded = forwarded,
                attachment = BodyFile(
                    type, file.id, file.key, file.width, file.height, file.durationMs,
                    name = if (file.video) videoFileName(text) else file.name, size = file.size, parts = file.parts,
                    video = file.video, caption = text.takeIf { file.video }.orEmpty(), poster = poster,
                ),
                title = chat.title.takeIf { chat.group && it.isNotEmpty() }, titleAt = chat.titleAt,
            )
        }
        val shownText = when {
            kind == Kind.EditRequest -> EDIT_LABEL + text
            kind == Kind.EraseRequest || kind.isMoment || kind.isCallNote -> moment?.caption.orEmpty()
            else -> text
        }
        return Body(
            key, shownText, moment?.createdAt ?: sentAt,
            file?.let {
                val type = if (kind == Kind.Photo) "photo" else "audio"
                BodyFile(type, it.id, it.key, it.width, it.height, it.durationMs, it.waveform)
            },
            event = EVENTS[kind],
            title = chat.title.takeIf { chat.group && it.isNotEmpty() },
            titleAt = chat.titleAt,
            photo = portrait?.let(::photoPath)?.let(::LocalFile)?.takeIf { it.exists() }?.readBytes(),
            photoAt = portrait?.let { photos.value[it]?.at } ?: 0,
            target = if (kind == Kind.Reaction) reply?.id else text.takeIf { kind == Kind.EraseRequest || kind.isMoment },
            reply = reply.takeIf { kind != Kind.Reaction },
            // Se ele já venceu ou foi apagado, a mensagem segue vazia, e quem recebe a ignora.
            moment = moment?.let { BodyFile("photo", it.id, it.key, it.width, it.height) },
            // Já enviado uma vez, ele fica vazio: a chamada de antes não toca de novo em um aparelho novo.
            call = text.takeIf { kind.isCallNote && !kind.isRoomNote && it.isNotEmpty() }?.let { ApiJson.decodeFromString<CallNote>(it) },
            room = text.takeIf { kind.isRoomNote && it.isNotEmpty() }?.let { ApiJson.decodeFromString<RoomNote>(it) },
            link = link?.let {
                val jpeg = linkPicture(this).takeIf { file -> picture && it.picture && file.exists() }?.readBytes()
                BodyLink(it.url, it.title, it.description, jpeg, it.width, it.height)
            },
            styles = styles,
            forwarded = forwarded,
            edits = reply?.id.takeIf { kind == Kind.EditRequest },
        )
    }

    // Momentos

    private fun momentFile(id: String) = LocalFile(media, "momento-" + idFromName(id))

    private fun keepMoments(change: (StoredMoments) -> StoredMoments) = turn.hold {
        val before = storedMoments.value
        val after = change(before)
        if (after == before) return@hold
        store.saveMoments(after)
        storedMoments.value = after
        val left = after.all.map { it.id }.toSet()
        before.all.filter { it.id !in left }.forEach { momentFile(it.id).delete() }
    }

    private fun changeMoment(id: String, change: (StoredMoment) -> StoredMoment) =
        keepMoments { all -> all.copy(all = all.all.map { if (it.id == id) change(it) else it }) }

    private suspend fun expireMoments() {
        while (true) {
            keepMoments { all -> all.copy(all = all.all.filter { clock() - it.createdAt < DAY }) }
            delay(60_000)
        }
    }

    private fun audience() = stored.value.filter { !it.group && !it.isSelf && !it.blocked && !it.gone && it.hasMyWords }

    override fun showMomentsTo(chatId: String, show: Boolean) =
        keepMoments { it.copy(hiddenFrom = if (show) it.hiddenFrom - chatId else it.hiddenFrom + chatId) }

    override fun postMoment(draft: FileDraft, caption: String) {
        scope.launch {
            val id = newId()
            try {
                media.makeFolders()
                keep(LocalFile(draft.source), momentFile(id))
            } catch (_: IOException) {
                return@launch // sem espaço no aparelho
            }
            keepMoments { all ->
                val moment = StoredMoment(
                    id, user.id, Base64.encode(FileCipher.newKey()), caption.trim(),
                    draft.width, draft.height, clock(), ready = true, seen = true,
                    audience = audience().map { it.id } - all.hiddenFrom,
                )
                all.copy(all = all.all + moment)
            }
            posts.trySend(Unit)
        }
    }

    /** Sobe as fotos novas e só então conta às pessoas. Devolve `false` se precisa tentar de novo. */
    private suspend fun publishMoments(): Boolean {
        for (moment in storedMoments.value.all.filter { it.author == user.id && !it.uploaded && !it.failed }) {
            val plain = momentFile(moment.id).takeIf { it.exists() }?.readBytes()
            try {
                if (plain != null) api.uploadMoment(moment.id, FileCipher.seal(plain, Base64.decode(moment.key), moment.id))
            } catch (e: ApiException) {
                if (e.status == 401) {
                    onUnauthorized()
                    return true
                }
                if (e.code != "moments_full") return false
                changeMoment(moment.id) { it.copy(failed = true) }
                continue
            } catch (_: IOException) {
                return false
            }
            if (storedMoments.value.all.none { it.id == moment.id }) { // apagado durante o envio
                attempt { api.deleteMoment(moment.id) }
                continue
            }
            tell(moment.audience, Kind.Moment, moment.id)
            changeMoment(moment.id) { it.copy(uploaded = true) }
        }
        return true
    }

    /** Manda algo que não aparece como mensagem. */
    private fun tell(chatIds: List<String>, kind: Kind, text: String, reply: StoredReply? = null) {
        val to = chatIds.toSet()
        commitAll { all ->
            all.map { chat ->
                if (chat.id !in to) return@map chat
                chat.copy(messages = chat.messages + StoredMessage(newId(), kind, mine = true, text, clock(), reply = reply))
            }
        }
        outbox.trySend(Unit)
    }

    override fun deleteMoment(id: String) {
        scope.launch {
            val moment = storedMoments.value.all.find { it.id == id && it.author == user.id } ?: return@launch
            keepMoments { all -> all.copy(all = all.all - moment) }
            if (!moment.uploaded) return@launch
            tell(moment.audience, Kind.MomentErased, id)
            attempt { api.deleteMoment(id) } // sem rede, ele vence sozinho no servidor
        }
    }

    override fun markMomentSeen(id: String) {
        scope.launch {
            val moment = storedMoments.value.all.find { it.id == id && !it.seen } ?: return@launch
            changeMoment(id) { it.copy(seen = true) }
            tell(stored.value.filter { !it.group && it.peer?.id == moment.author }.map { it.id }, Kind.MomentSeen, id)
        }
    }

    override fun replyToMoment(id: String, text: String) {
        val body = text.trim()
        val moment = storedMoments.value.all.find { it.id == id } ?: return
        val chat = stored.value.find { !it.group && it.peer?.id == moment.author } ?: return
        if (body.isEmpty()) return
        val reply = StoredReply(id, moment.author, moment.caption.take(MAX_QUOTE), moment = true)
        enqueue(chat.id, StoredMessage(newId(), Kind.Text, mine = true, body, clock(), reply = reply))
    }

    // Segurança

    override suspend fun setBlocked(chatId: String, blocked: Boolean) = inScope {
        val peer = find(chatId)?.peer?.id
        if (peer != null) {
            if (blocked) { // antes, porque depois nada mais chega à pessoa
                val live = toSharing(stored.value).filter { it.chatId == chatId }
                endSharing(chatId)
                live.forEach { attempt { tellPlace(chatId, it.messageId) } }
            }
            if (blocked) api.block(peer) else api.unblock(peer)
            commit(chatId) { it.copy(blocked = blocked) }
        }
    }

    override val readReceipts: StateFlow<Boolean> get() = _readReceipts

    override suspend fun setReadReceipts(on: Boolean) = inScope {
        // Uma sincronização no meio poderia trazer a escolha antiga de volta.
        syncing.withLock {
            api.savePrivacy(PrivacyDto(on))
            applyReadReceipts(on)
        }
        if (on) attempt { sync() } // o que os outros leram enquanto estava desligada
    }

    private fun applyReadReceipts(on: Boolean) {
        if (on == _readReceipts.value) return
        // O que foi lido com ela desligada não é contado depois.
        if (on) commitAll { all -> all.map { it.copy(ackedReadId = maxOf(it.ackedReadId, it.readId)) } }
        store.saveReadReceipts(on)
        _readReceipts.value = on
    }

    override suspend fun reach(chatId: String, messageId: String): List<Reach> = inScope {
        val chat = find(chatId)?.takeIf { !it.isSelf } ?: return@inScope emptyList()
        val message = chat.messages.find { it.mine && it.key == messageId }?.serverId ?: return@inScope emptyList()
        val named = chat.named(phoneNames())
        api.reach(chatId, message).map {
            Reach(
                contact = if (chat.group) Contact(it.userId, named.nameOf(it.userId), avatar = null, photo = photoPath(it.userId)) else toContact(chat),
                delivery = if (it.read) Delivery.Read else if (it.delivered) Delivery.Delivered else Delivery.Sent,
                deliveredAt = it.deliveredAt,
                readAt = it.readAt,
            )
        }
    }

    override suspend fun report(report: ReportDraft) = inScope {
        val chat = find(report.chatId)
        val target = chat?.messages?.find { it.key == report.messageId }
        val userId = report.userId ?: target?.author ?: chat?.peer?.id
        if (chat != null && userId != null) {
            val shown = when {
                target != null -> listOf(target)
                report.recent -> chat.messages
                    .filter { !it.mine && (it.author ?: chat.peer?.id) == userId && it.isPlain }
                    .takeLast(5)
                else -> emptyList()
            }
            api.report(ReportBody(userId, chat.id, report.reason, report.details, shown.map { ReportedMessage(it.evidence(), it.sentAt) }))
        }
    }

    /** Fotos e áudios não vão junto, para ninguém espalhar uma imagem de abuso ao denunciar. */
    private fun StoredMessage.evidence() = when (kind) {
        Kind.Photo -> "[foto] $text"
        Kind.Audio -> "[áudio]"
        Kind.File -> if (file?.video == true) "[vídeo] $text" else "[arquivo] ${file?.name}"
        Kind.Location -> "[localização]"
        Kind.Contact -> "[contato] ${contact?.let { "${it.name}: ${it.phones.joinToString()}" }.orEmpty()}"
        Kind.Sticker -> "[sticker]"
        Kind.Gif -> "[GIF] ${gif?.url.orEmpty()}"
        else -> text
    }.take(MAX_EVIDENCE)

    // Chamadas

    override fun sendCallSignal(chatId: String, step: CallStep, note: CallNote) {
        scope.launch {
            val offers = find(chatId)?.messages.orEmpty().filter { it.pending && it.kind == Kind.CallOffer && it.payload == null }
            val unsent = offers.find { ApiJson.decodeFromString<CallNote>(it.text).id == note.id }
            if (step == CallStep.End && unsent != null) {
                // O convite nem saiu daqui: a outra pessoa não precisa saber da desistência.
                commit(chatId) { c -> c.change(unsent.key) { it.with(failed = true) } }
                return@launch
            }
            val kind = Kind.entries[Kind.CallOffer.ordinal + step.ordinal]
            commit(chatId) {
                it.copy(messages = it.messages + StoredMessage(newId(), kind, mine = true, ApiJson.encodeToString(note), clock()))
            }
            outbox.trySend(Unit)
        }
    }

    override fun sendRoomNote(chatId: String, note: RoomNote) {
        scope.launch {
            if (note.action == RoomStep.Leave) {
                // O que ainda não saiu daqui não vale mais. Se nem a entrada saiu, ninguém precisa saber da saída.
                val unsent = find(chatId)?.messages.orEmpty()
                    .filter { it.pending && it.kind.isRoomNote && it.payload == null }
                    .associateWith { ApiJson.decodeFromString<RoomNote>(it.text) }
                    .filterValues { it.id == note.id }
                commit(chatId) { c -> unsent.keys.fold(c) { all, old -> all.change(old.key) { it.with(failed = true) } } }
                if (unsent.values.any { it.action == RoomStep.Ring || it.action == RoomStep.Join }) return@launch
            }
            val kind = if (note.action == RoomStep.Ring) Kind.CallInvite else Kind.CallTalk
            commit(chatId) {
                it.copy(messages = it.messages + StoredMessage(newId(), kind, mine = true, ApiJson.encodeToString(note), clock()))
            }
            outbox.trySend(Unit)
        }
    }

    override suspend fun relay() = inScope { api.relay() }

    override fun recordCall(chatId: String, id: String, outgoing: Boolean, record: CallRecord, startedAt: Long, serverId: Long) {
        commit(chatId) { chat ->
            val known = chat.messages.find { it.key == id }
            if (known != null) {
                // Em um grupo dá para entrar depois de perder o toque, ou sair e voltar: os tempos se somam.
                val before = known.callRecord
                if (!chat.group || before == null || record.outcome != CallOutcome.Answered) return@commit chat
                val total = record.copy(durationMs = before.durationMs + record.durationMs, video = before.video || record.video)
                return@commit chat.copy(messages = chat.messages.map { if (it.key == id) it.with(text = ApiJson.encodeToString(total)) else it })
            }
            val message = StoredMessage(id, Kind.Call, outgoing, ApiJson.encodeToString(record), startedAt, serverId)
            chat.copy(messages = chat.messages + message, hidden = false)
        }
    }

    /** Entrega o que chegou junto. O convite de uma chamada que já acabou vira só uma perdida. */
    private fun releaseCalls() {
        releaseRooms()
        val all = turn.hold { arriving.toList().also { arriving.clear() } }
        val ended = all.filter { it.first.step == CallStep.End }.map { it.first.note.id }.toSet()
        for ((signal, sentAt) in all) {
            val late = signal.note.id in ended || clock() - sentAt > CALL_FRESH
            if (signal.step == CallStep.Offer && late) {
                recordCall(signal.chatId, signal.note.id, outgoing = false, CallRecord(CallOutcome.Missed, video = signal.note.video), minOf(sentAt, clock()), signal.serverId)
            } else {
                signals.trySend(signal)
            }
        }
    }

    private fun releaseRooms() {
        val all = turn.hold { arrivingRooms.toList().also { arrivingRooms.clear() } }
        // Quem sobrou em cada chamada, ao fim do que chegou junto.
        val inside = mutableMapOf<String, MutableSet<String>>()
        for (signal in all) {
            val people = inside.getOrPut(signal.note.id) { mutableSetOf() }
            if (signal.note.action == RoomStep.Leave) people -= signal.from else people += signal.from
        }
        for (it in all) {
            val late = clock() - it.sentAt > CALL_FRESH || inside.getValue(it.note.id).isEmpty()
            rooms.trySend(RoomSignal(it.chatId, it.from, it.note, it.serverId, minOf(it.sentAt, clock()), late))
        }
    }

    private fun toCalls(): List<Call> = stored.value.flatMap { chat -> chat.messages.filter { it.kind == Kind.Call }.map { chat to it } }
        .asReversed() // no empate, a última registrada
        .sortedByDescending { it.second.sentAt }
        .take(MAX_CALLS)
        .mapNotNull { (chat, message) ->
            val record = message.callRecord ?: return@mapNotNull null
            val direction = when {
                message.mine -> CallDirection.Outgoing
                record.outcome == CallOutcome.Missed -> CallDirection.Missed
                else -> CallDirection.Incoming
            }
            Call(toContact(chat), direction, "${day(message.sentAt).lowercase()}, ${time(message.sentAt)}", record.video)
        }

    // Agendar

    private fun toScheduled(all: List<StoredScheduled>) = all.sortedBy { it.sendAt }
        .groupBy({ it.chatId }, { ScheduledMessage(it.id, it.text, it.sendAt) })

    private fun keepScheduled(change: (List<StoredScheduled>) -> List<StoredScheduled>) = turn.hold {
        val after = change(storedScheduled.value)
        store.saveScheduled(after)
        storedScheduled.value = after
    }

    override fun schedule(chatId: String, text: String, sendAt: Long, replyTo: String?) {
        val body = text.trim()
        if (body.isEmpty()) return
        val reply = replyTo?.let { quote(chatId, it) }
        keepScheduled { it + StoredScheduled(newId(), chatId, body, sendAt, reply) }
    }

    override fun cancelScheduled(id: String) = keepScheduled { all -> all.filterNot { it.id == id } }

    override fun sendScheduledNow(id: String) {
        keepScheduled { all -> all.map { if (it.id == id) it.copy(sendAt = clock()) else it } }
        scope.launch { sendDue() }
    }

    /** Põe na fila o que já venceu. O id é o mesmo, então um corte no meio não duplica a mensagem. */
    private fun sendDue() {
        val now = clock()
        for (due in storedScheduled.value.filter { it.sendAt <= now }.sortedBy { it.sendAt }) {
            commit(due.chatId) { chat ->
                if (chat.messages.any { it.key == due.id }) return@commit chat
                val message = StoredMessage(
                    due.id, Kind.Text, mine = true, due.text, now,
                    serverId = if (chat.isSelf) 0 else null,
                    failed = chat.left, // saiu do grupo antes da hora
                    reply = due.reply,
                )
                chat.copy(messages = chat.messages + message, hidden = false)
            }
            cancelScheduled(due.id)
            outbox.trySend(Unit)
        }
    }

    private suspend fun watchSchedule() {
        while (true) {
            sendDue()
            val next = storedScheduled.value.minOfOrNull { it.sendAt } ?: Long.MAX_VALUE
            delay((next - clock()).coerceIn(500, 15_000))
        }
    }

    override suspend fun deliverScheduled(): Boolean = inScope {
        sendDue()
        flush()
        stored.value.none { chat -> chat.messages.any { it.pending && !it.kind.isSilent } }
    }

    private fun receiveMoment(author: String, message: StoredMessage, file: BodyFile?, caption: String) {
        if (file == null || !file.isValid() || file.id != message.text) return
        val moment = StoredMoment(file.id, author, file.key, caption.take(1_000), file.width, file.height, message.sentAt)
        if (clock() - moment.createdAt >= DAY) return
        keepMoments { all ->
            val full = all.all.count { it.author == author } >= MAX_MOMENTS
            if (full || all.all.any { it.id == moment.id }) all else all.copy(all = all.all + moment)
        }
        downloads.trySend(Unit)
    }

    private suspend fun downloadMoments(): Boolean {
        for (moment in storedMoments.value.all.filter { it.author != user.id && !it.ready }) {
            val sealed = try {
                api.downloadMoment(moment.id)
            } catch (e: ApiException) {
                if (e.status == 401) onUnauthorized()
                return e.status == 401
            } catch (_: IOException) {
                return false
            }
            val plain = sealed?.let { FileCipher.open(it, Base64.decode(moment.key), moment.id) }
            if (plain == null) {
                keepMoments { all -> all.copy(all = all.all.filterNot { it.id == moment.id }) }
                continue
            }
            try {
                media.makeFolders()
                momentFile(moment.id).writeBytes(plain)
            } catch (_: IOException) {
                return false // sem espaço
            }
            changeMoment(moment.id) { it.copy(ready = true) }
            if (storedMoments.value.all.none { it.id == moment.id }) momentFile(moment.id).delete()
        }
        return true
    }

    private fun toAudience() = audience().map { AudienceMember(toContact(it), it.id !in storedMoments.value.hiddenFrom) }
        .sortedBy { it.contact.name.lowercase() }

    private fun toMoments(): List<MomentGroup> {
        val contacts = stored.value.filter { !it.group && !it.isSelf && !it.blocked && !it.gone }.associate { it.peer?.id to toContact(it) }
        val groups = storedMoments.value.all.groupBy { it.author }.mapNotNull { (author, list) ->
            val mine = author == user.id
            val contact = if (mine) {
                Contact(MY_MOMENTS, user.name.orEmpty(), avatar = null, photo = photoPath(user.id))
            } else {
                contacts[author] ?: return@mapNotNull null
            }
            val shown = list.sortedBy { it.createdAt }.map { moment ->
                Moment(
                    id = moment.id,
                    photo = if (moment.ready) MediaFile.Ready(momentFile(moment.id).path) else MediaFile.Loading,
                    caption = moment.caption,
                    createdAt = moment.createdAt,
                    seen = moment.seen,
                    viewers = moment.viewers.mapNotNull { contacts[it] },
                    sending = mine && !moment.uploaded && !moment.failed,
                    failed = moment.failed,
                )
            }
            MomentGroup(contact, shown, mine)
        }
        return groups.sortedWith(compareByDescending<MomentGroup> { it.mine }.thenByDescending { it.moments.last().createdAt })
    }

    // Backup

    private suspend fun repeatBackup() {
        while (true) {
            if (storedBackup.key != null && clock() - storedBackup.savedAt >= DAY) attempt { saveBackup(storedBackup) }
            delay(BACKUP_CHECK)
        }
    }

    /** Em um aparelho sem backup próprio, vê uma vez se a conta tem uma cópia para restaurar. */
    private suspend fun lookForBackup() {
        if (storedBackup.key != null || _backup.value.remoteAt != null) return
        val remote = api.backupInfo()
        if (remote != null) {
            _backup.update { it.copy(remoteAt = remote.savedAt, offer = !storedBackup.decided) }
        } else if (!storedBackup.decided) {
            keepBackup(StoredBackup(decided = true))
        }
    }

    private fun keepBackup(backup: StoredBackup) {
        store.saveBackup(backup)
        storedBackup = backup
        val on = backup.key != null
        _backup.update { BackupStatus(on, backup.savedAt, it.remoteAt.takeIf { !on }, it.offer && !backup.decided) }
    }

    /** Só passa a valer neste aparelho depois que o servidor confirma. */
    private suspend fun saveBackup(backup: StoredBackup) = backingUp.withLock {
        val key = backup.key ?: return@withLock
        val content = BackupContent(clock(), stored.value.map { it.toBackup() }, portraitsForBackup(), _lists.value)
        val file = BackupFile.seal(backup.header!!, key, user.id, content)
        if (file.size > BackupFile.MAX_SIZE) throw ApiException(413, "backup_too_big", "O histórico passou do tamanho que o servidor aceita.")
        api.saveBackup(file)
        keepBackup(StoredBackup(key, backup.header, content.createdAt, decided = true))
    }

    /** A própria foto e as dos grupos. As das outras pessoas chegam de novo com as mensagens delas. */
    private fun portraitsForBackup(): Map<String, BackupPhoto> {
        val ids = stored.value.filter { it.group }.map { it.id } + user.id
        return ids.mapNotNull { id ->
            val file = photoPath(id)?.let(::LocalFile)?.takeIf { it.exists() } ?: return@mapNotNull null
            id to BackupPhoto(photos.value.getValue(id).at, file.readBytes())
        }.toMap()
    }

    override suspend fun enableBackup(password: String) = lockAndSave(FileCipher.newKey(), password)

    override suspend fun changeBackupPassword(password: String) = lockAndSave(storedBackup.key ?: FileCipher.newKey(), password)

    private suspend fun lockAndSave(key: ByteArray, password: String) {
        val header = withContext(Dispatchers.Default) { BackupFile.lock(key, password, user.id) }
        inScope { saveBackup(StoredBackup(key, header)) }
    }

    override suspend fun backupNow() = inScope { saveBackup(storedBackup) }

    override suspend fun disableBackup() = inScope {
        api.deleteBackup()
        keepBackup(StoredBackup(decided = true))
    }

    override fun skipRestore() {
        _backup.update { it.copy(offer = false) }
        scope.launch { if (!storedBackup.decided) keepBackup(StoredBackup(decided = true)) }
    }

    override suspend fun restoreBackup(password: String): Boolean {
        val file = inScope { api.loadBackup() } ?: throw ApiException(404, "backup_not_found", "Não há mais backup nesta conta.")
        val (key, content) = withContext(Dispatchers.Default) {
            val key = BackupFile.unlock(file, password, user.id) ?: return@withContext null
            key to (BackupFile.open(file, key, user.id) ?: throw ApiException(422, "backup_damaged", "A cópia está danificada e não abre."))
        } ?: return false
        inScope {
            commitAll { all ->
                val local = all.associateBy { it.id }
                val old = content.chats.map { it.restore(local[it.chat.id]) }
                val merged = all.filter { chat -> old.none { it.id == chat.id } } + old
                // Juntar os dois lados pode passar do limite: ficam as fixadas há mais tempo.
                val pinned = merged.filter { it.pinnedAt > 0 }.sortedBy { it.pinnedAt }.take(MAX_PINNED).map { it.id }
                merged.map { if (it.pinnedAt > 0 && it.id !in pinned) it.copy(pinnedAt = 0) else it }
            }
            keepLists { mergeLists(it, content.lists) }
            content.photos.forEach { (id, photo) -> keepPhoto(id, photo.jpeg, photo.at) }
            keepBackup(StoredBackup(key, BackupFile.header(file), content.createdAt, decided = true))
            // Confere com o servidor em que grupos esta conta ainda está.
            attempt { sync() }
            outbox.trySend(Unit)
        }
        return true
    }

    /** O histórico antigo vem antes do que já chegou neste aparelho. */
    private fun BackupChat.restore(local: StoredChat?): StoredChat {
        val history = messages.mapNotNull { it.toStored() }
        if (local == null) return chat.copy(messages = history)
        val here = local.messages.filter { it.kind != Kind.Notice }
        val known = here.map { it.mine to it.key }.toSet()
        val moved = local.peerKeys.filter { (id, key) -> chat.keyOf(id).let { it != null && it != key } }.keys
        val renamed = chat.titleAt > local.titleAt
        return local.copy(
            openedAt = chat.openedAt,
            messages = history.filter { (it.mine to it.key) !in known } +
                moved.map { notice("${local.nameOf(it)} entrou em outro aparelho. O código de segurança mudou.") } + here,
            syncedId = maxOf(local.syncedId, chat.syncedId),
            readId = maxOf(local.readId, chat.readId),
            ackedId = maxOf(local.ackedId, chat.ackedId),
            ackedReadId = maxOf(local.ackedReadId, chat.ackedReadId),
            peerDeliveredId = maxOf(local.peerDeliveredId, chat.peerDeliveredId),
            peerReadId = maxOf(local.peerReadId, chat.peerReadId),
            wrote = local.wrote || chat.hasMyWords,
            peerKey = chat.peerKey,
            peerKeys = chat.peerKeys + local.peerKeys,
            members = local.members + chat.members.filter { old -> local.members.none { it.id == old.id } }
                .map { it.copy(active = false, admin = false) },
            title = if (renamed) chat.title else local.title,
            titleAt = maxOf(chat.titleAt, local.titleAt),
            hidden = chat.hidden && here.isEmpty(),
            groupPhotoMine = chat.groupPhotoMine,
            pinnedAt = if (local.pinnedAt > 0) local.pinnedAt else chat.pinnedAt,
            phone = local.phone ?: chat.phone,
            favorite = local.favorite || chat.favorite,
            alerts = if (local.alerts == ChatAlerts()) chat.alerts else local.alerts,
            spots = local.spots + chat.spots.filter { old -> old.id !in local.spotsGone && local.spots.none { it.id == old.id } },
            spotsGone = local.spotsGone,
        )
    }

    /** Roda no lugar certo para mexer no estado. A falha volta como valor, como em [fetch]. */
    private suspend fun <T> inScope(block: suspend () -> T): T = scope.async {
        try {
            Result.success(block())
        } catch (e: IOException) {
            if (e is ApiException && e.status == 401) onUnauthorized()
            Result.failure(e)
        }
    }.await().getOrThrow()

    // Estado

    private fun find(chatId: String) = stored.value.find { it.id == chatId }

    private fun addChat(remote: ChatDto, invited: Boolean = true) = commitAll { all ->
        if (all.any { it.id == remote.id }) return@commitAll all
        val others = remote.members.filter { it.id != user.id }
        all + if (remote.group) {
            StoredChat(
                id = remote.id,
                openedAt = clock(),
                group = true,
                members = others.map(::toStored),
                admin = remote.members.any { it.id == user.id && it.admin },
                messages = if (invited) listOf(notice("Você entrou no grupo.")) else emptyList(),
                spotsAsked = true, // quem já estava no grupo os conta a quem chega
            )
        } else {
            val peer = others.single()
            StoredChat(remote.id, UserDto(peer.id, peer.username, peer.name), openedAt = clock())
        }
    }

    private fun commit(chatId: String, change: (StoredChat) -> StoredChat) =
        commitAll { all -> all.map { if (it.id == chatId) change(it) else it } }

    private fun commitAll(change: (List<StoredChat>) -> List<StoredChat>) = turn.hold {
        val before = stored.value
        val after = change(before)
        store.save(before, after, device.takeChanges())
        stored.value = after
    }

    /** `null` se o conteúdo não abriu, por erro ou por má-fé de quem enviou. */
    private fun <T> crypto(block: () -> T): T? = try {
        block()
    } catch (_: CryptoException) {
        null
    }

    /** Falhas de rede se resolvem na próxima sincronização; só a sessão encerrada pede ação. */
    private suspend fun attempt(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: ApiException) {
            if (e.status == 401) onUnauthorized()
        } catch (_: IOException) {
        }
    }

    // Mostrar na tela

    private fun toProfile() = Profile(user.name.orEmpty(), user.username, photo = photoPath(user.id))

    private fun toChats(all: List<StoredChat>, names: Map<String, String> = phoneNames()): List<Chat> = all
        .sortedByDescending { it.lastActivity }
        .map { original ->
            val chat = original.named(names)
            val question = chat.openQuestion(clock())
            val messages = chat.messages.filter { !it.kind.isSilent }.map {
                val message = toMessage(chat, it)
                if (it.key == question) message.copy(suggestions = it.suggestions) else message
            }
            Chat(
                contact = toContact(original),
                messages = messages,
                listTime = messages.lastOrNull()?.sentAt
                    ?.let { if (day(it) == "Hoje") time(it) else day(it) }.orEmpty(),
                unread = chat.unread,
                firstUnread = chat.firstUnread,
                markedUnread = chat.markedUnread,
                group = if (chat.group) toGroupInfo(chat) else null,
                pinned = chat.pinnedAt > 0,
                favorite = chat.favorite,
                alerts = chat.alerts,
            )
        }

    private fun toContact(chat: StoredChat): Contact = when {
        chat.isSelf -> Contact(chat.id, "${user.name.orEmpty()} (você)", avatar = null, isSelf = true, photo = photoPath(user.id))
        chat.group -> {
            val names = chat.named(phoneNames()).members.filter { it.active }.joinToString { it.label.substringBefore(' ') }
            Contact(chat.id, chat.title.ifEmpty { names }.ifEmpty { "Grupo" }, avatar = null, isGroup = true, photo = photoPath(chat.id))
        }
        else -> Contact(
            chat.id, chat.phone?.name ?: chat.peer?.run { name ?: username }.orEmpty(), avatar = null,
            username = chat.peer?.username, photo = chat.peer?.id?.takeIf { !chat.gone }?.let(::photoPath),
            blocked = chat.blocked, gone = chat.gone, phone = chat.phone, ownName = chat.peer?.name,
        )
    }

    private fun toGroupInfo(chat: StoredChat): GroupInfo {
        val others = chat.members.filter { it.active }.map { GroupMember(it.id, it.label, it.username, it.admin, isMe = false, photoPath(it.id), isAgent = it.agent != null) }
        val mine = GroupMember(user.id, user.name.orEmpty(), user.username, chat.admin, isMe = true, photoPath(user.id))
        val all = if (chat.left) others else others + mine
        return GroupInfo(
            all.sortedWith(compareByDescending<GroupMember> { it.admin }.thenBy { it.name.lowercase() }),
            chat.admin,
            chat.left,
            chat.spots.map { spot ->
                val tellers = chat.members.filter { it.active && it.id in spot.tellers }.map { SpotTeller(it.label, isMe = false, spot.passes[it.id], it.id) }
                val me = if (spot.telling) listOf(SpotTeller("Você", isMe = true, spot.passes[user.id], user.id)) else emptyList()
                Spot(spot.id, spot.name, spot.place, spot.radius, spot.telling, me + tellers, canRemove = chat.admin || spot.owner == user.id)
            },
        )
    }

    private fun toContent(chat: StoredChat, message: StoredMessage): Content {
        val who = if (message.mine) "Você" else message.author?.let(chat::nameOf)
        return when (message.kind) {
            Kind.Text -> Content.Text(
                message.text,
                message.link?.let {
                    val picture = if (it.picture) linkPicture(message).path else null
                    LinkPreview(it.url, it.title, it.description, picture, it.width, it.height)
                },
                message.styles,
            )
            Kind.Contact -> message.contact?.let { Content.Person(it) } ?: Content.Unreadable
            Kind.Notice -> Content.Notice(message.text)
            Kind.GroupCreated -> Content.Notice("$who criou o grupo “${message.text.take(MAX_TITLE)}”.")
            Kind.GroupRenamed -> Content.Notice("$who mudou o nome do grupo para “${message.text.take(MAX_TITLE)}”.")
            Kind.GroupPhoto -> Content.Notice("$who ${if (message.text == REMOVED) "removeu" else "mudou"} a foto do grupo.")
            Kind.SpotAdded -> Content.Notice("$who adicionou o lugar “${message.spot?.name.orEmpty()}”.", aboutSpot = true)
            Kind.SpotRemoved -> Content.Notice("$who tirou o lugar “${message.spot?.name.orEmpty()}”.", aboutSpot = true)
            Kind.SpotArrived, Kind.SpotLeft ->
                Content.Pass(who.orEmpty(), message.spot?.name.orEmpty(), message.kind == Kind.SpotArrived, time(message.sentAt), message.mine, message.failed)
            Kind.Erased -> Content.Erased
            Kind.Call -> message.callRecord?.let { Content.Call(message.mine, it.outcome, it.durationMs, it.video) } ?: Content.Unreadable
            Kind.Photo -> message.file!!.let {
                val aspect = if (it.width > 0 && it.height > 0) it.width.toFloat() / it.height else 1f
                Content.Photo(message.text, aspect, message.toMediaFile())
            }
            Kind.Audio -> Content.Audio(message.file!!.durationMs, message.file.waveform, message.toMediaFile())
            Kind.File -> message.file!!.let {
                val moving = it.parts > 1 && (if (message.mine) message.pending && !it.uploaded else message.missingFile)
                val progress = if (moving) it.done.toFloat() / it.parts else null
                if (it.video) {
                    val poster = if (it.poster) linkPicture(message).path else null
                    Content.Video(message.text, aspectOf(it.width, it.height), it.durationMs, it.size, poster, message.toMediaFile(), progress)
                } else {
                    Content.File(it.name, it.size, message.toMediaFile(), progress)
                }
            }
            Kind.Sticker -> Content.Sticker(message.toMediaFile())
            Kind.Gif -> message.gif?.let { Content.Gif(MediaFile.Remote(it.url), it.aspect) }
                ?: message.file?.let { Content.Gif(message.toMediaFile(), aspectOf(it.width, it.height)) }
                ?: Content.Unreadable
            Kind.Location -> message.place?.let { Content.Location(it.place.copy(at = minOf(it.place.at, clock())), it.until, it.ended, it.name, it.address) }
                ?: Content.Unreadable
            else -> Content.Unreadable
        }
    }

    /** Mostra o que está aqui, se estiver: o texto que veio na citação é só a palavra de quem respondeu. */
    private fun toReply(chat: StoredChat, reply: StoredReply): Reply {
        val quoted = chat.messages.find { it.key == reply.id && !it.kind.isSilent }
        val author = if (quoted == null) reply.author else if (quoted.mine) user.id else quoted.author ?: chat.peer?.id
        val name = if (author == user.id) "Você" else chat.nameOf(author.orEmpty())
        val text = when {
            reply.moment -> if (reply.text.isEmpty()) "Momento" else "Momento: ${reply.text}"
            quoted != null -> toContent(chat, quoted).summary()
            else -> reply.text
        }
        return Reply(name, text, quoted?.key)
    }

    private fun toMessage(chat: StoredChat, message: StoredMessage): Message {
        val event = message.kind.isEvent
        val who = if (message.mine) "Você" else message.author?.let(chat::nameOf)
        return Message(
            id = message.key,
            content = toContent(chat, message),
            time = time(message.sentAt),
            mine = message.mine && !event,
            author = who.takeIf { !message.mine && !event },
            authorId = message.author.takeIf { !message.mine && !event },
            authorPhoto = message.author?.takeIf { !message.mine && !event }?.let(::photoPath),
            delivery = when {
                message.failed -> Delivery.Failed
                message.serverId == null -> Delivery.Pending
                message.serverId <= chat.peerReadId && _readReceipts.value -> Delivery.Read
                message.serverId <= chat.peerDeliveredId -> Delivery.Delivered
                else -> Delivery.Sent
            },
            day = day(message.sentAt),
            sentAt = message.sentAt,
            replyTo = message.reply?.let { toReply(chat, it) },
            reactions = message.reactions.map { (id, emoji) ->
                Reaction(emoji, if (id == user.id) "Você" else chat.nameOf(id), mine = id == user.id)
            },
            forwarded = message.forwarded,
            edited = message.edited,
        )
    }

    private fun StoredMessage.toMediaFile(): MediaFile = when {
        file!!.ready -> MediaFile.Ready(mediaFile(this).path)
        file.gone -> MediaFile.Gone
        !file.wanted -> MediaFile.Waiting
        else -> MediaFile.Loading
    }

    private fun time(millis: Long) = clockTime(millis)

    private fun day(millis: Long): String {
        val today = localTime(clock()).date
        val date = localTime(millis).date
        return when {
            date >= today -> "Hoje"
            date == today.minus(1, DateTimeUnit.DAY) -> "Ontem"
            date > today.minus(7, DateTimeUnit.DAY) -> WEEK[date.dayOfWeek.isoDayNumber - 1]
            else -> "${date.shortDate()}/${(date.year % 100).toString().padStart(2, '0')}"
        }
    }

    private companion object {
        /** Como cada tipo aparece dentro da mensagem cifrada. */
        val EVENTS = mapOf(
            Kind.GroupCreated to "created",
            Kind.GroupRenamed to "renamed",
            Kind.GroupPhoto to "photo",
            Kind.GroupTitle to "title",
            Kind.Profile to "profile",
            Kind.EraseRequest to "erase",
            Kind.Reaction to "reaction",
            Kind.CallOffer to "call_offer",
            Kind.CallAnswer to "call_answer",
            Kind.CallEnd to "call_end",
            Kind.CallInvite to "call_invite",
            Kind.CallTalk to "call_talk",
            Kind.SpotAdded to "spot_added",
            Kind.SpotRemoved to "spot_removed",
            Kind.SpotArrived to "spot_arrived",
            Kind.SpotLeft to "spot_left",
            Kind.SpotShown to "spot_shown",
            Kind.SpotTelling to "spot_telling",
            Kind.SpotAsk to "spot_ask",
            Kind.Moment to "moment",
            Kind.MomentSeen to "moment_seen",
            Kind.MomentErased to "moment_erased",
        )
        const val REMOVED = "removida"
        const val STOPPED_TELLING = "Neste aparelho, você não avisa mais quando chega ou sai dos lugares do grupo. Para voltar a avisar, ligue em Lugares."

        /** Vem antes do texto corrigido, para quem está em uma versão antiga. Quem recebe o tira: ele não pode mudar. */
        const val EDIT_LABEL = "✏️ Mensagem editada:\n"

        const val FIRST_RETRY = 5_000L
        const val LAST_RETRY = 60_000L
        const val MAX_CONFLICTS = 5
        const val DAY = 24 * 60 * 60 * 1_000L

        // Trocar as chaves de tempos em tempos limita o que um vazamento alcança.
        const val GROUP_MAX_AGE = 7 * DAY
        const val GROUP_MAX_MESSAGES = 500
        const val REPAIR_INTERVAL = 60_000L

        const val MY_MOMENTS = "meus"
        const val MAX_MOMENTS = 30
        const val MAX_CALLS = 100
        const val MAX_EVIDENCE = 4_000

        /** Mais velho que isso, quem ligou já desistiu. */
        const val CALL_FRESH = 60_000L
        const val MAX_QUOTE = 140
        const val MAX_PLACE_NAME = 100
        const val MAX_PLACE_ADDRESS = 200

        /** O campo da legenda já para aqui. */
        const val MAX_CAPTION = 1_000

        /** Quanto uma mensagem espera a página do link abrir. */
        const val PREVIEW_WAIT = 6_000L

        /** O servidor aceita 24 KB, e a criptografia ocupa um pouco. Acima disto, a prévia vai sem a foto. */
        const val MAX_WITH_PICTURE = 22_000
        const val MAX_EMOJI = 24
        const val MAX_PARTS = 400
        const val BACKUP_CHECK = 15 * 60 * 1_000L

        const val KEYS_BATCH = 30
        const val KEYS_MINIMUM = 10
        const val KEYS_MAX_AGE = 30 * DAY

        val WEEK = listOf("Seg.", "Ter.", "Qua.", "Qui.", "Sex.", "Sáb.", "Dom.")
    }
}
