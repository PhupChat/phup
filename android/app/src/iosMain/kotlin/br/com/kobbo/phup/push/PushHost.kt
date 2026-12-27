@file:OptIn(ExperimentalForeignApi::class)

package br.com.kobbo.phup.push

import br.com.kobbo.phup.call.CallCenter
import br.com.kobbo.phup.call.CallHost
import br.com.kobbo.phup.data.Chat
import br.com.kobbo.phup.data.ChatRepository
import br.com.kobbo.phup.data.PushAddress
import br.com.kobbo.phup.data.nowMillis
import br.com.kobbo.phup.ui.Preferences
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.get
import kotlinx.cinterop.reinterpret
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException
import platform.Foundation.NSData
import platform.PushKit.PKPushCredentials
import platform.PushKit.PKPushPayload
import platform.PushKit.PKPushRegistry
import platform.PushKit.PKPushRegistryDelegateProtocol
import platform.PushKit.PKPushType
import platform.PushKit.PKPushTypeVoIP
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionBadge
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNNotification
import platform.UserNotifications.UNNotificationPresentationOptionNone
import platform.UserNotifications.UNNotificationPresentationOptions
import platform.UserNotifications.UNNotificationResponse
import platform.UserNotifications.UNUserNotificationCenter
import platform.UserNotifications.UNUserNotificationCenterDelegateProtocol
import platform.darwin.NSObject
import platform.darwin.dispatch_get_main_queue

/**
 * Acordado pela Apple, que só diz que chegou algo ou que alguém está ligando. A mensagem vem do nosso
 * servidor, cifrada, e é aberta aqui.
 */
class PushHost internal constructor(
    private val repository: Flow<ChatRepository?>,
    private val host: CallHost,
    private val calls: CallCenter,
    private val addresses: MutableStateFlow<List<PushAddress>>,
    private val visible: StateFlow<Boolean>,
    private val connected: StateFlow<Boolean>,
    private val onOpen: (String) -> Unit,
) {
    private val notices = Notices()
    private val callPushes = CallPushes()
    private val preferences = Preferences("avisos")
    private var registry: PKPushRegistry? = null
    private lateinit var scope: CoroutineScope

    private val _waking = MutableStateFlow(false)

    /** Buscando uma chamada com o app fora da tela. */
    internal val waking: StateFlow<Boolean> = _waking.asStateFlow()

    internal fun start(scope: CoroutineScope) {
        this.scope = scope
        UNUserNotificationCenter.currentNotificationCenter().delegate = notices
        // A Apple entrega a chamada logo que o app abre, e só a quem já a espera.
        registry = PKPushRegistry(dispatch_get_main_queue()).also {
            it.delegate = callPushes
            it.desiredPushTypes = setOf(PKPushTypeVoIP)
        }
        scope.launch { visible.collect { if (it) Alerts.clearGeneric() } }
        scope.launch { repository.collectLatest(::count) }
        watchApprovals()
        watchMessages()
    }

    /** Vem do Swift, que recebe o endereço do iPhone. */
    fun registerDevice(token: String) = register(PushAddress(token, "apns"))

    private fun register(address: PushAddress) = addresses.update { all -> all.filterNot { it.service == address.service } + address }

    /** O iPhone só pergunta na primeira vez. */
    internal fun askPermission() = UNUserNotificationCenter.currentNotificationCenter()
        .requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound or UNAuthorizationOptionBadge) { _, _ -> }

    /** Chegou um aviso com o app fora da tela. O iPhone dá uns 30 segundos até [done], e já tocou. */
    fun wake(done: () -> Unit) {
        scope.launch {
            // Conectado, quem mostra as mensagens é [watchMessages].
            if (!connected.value) repository.first()?.let { replaceGeneric(it) }
            launch(Dispatchers.Main) { done() }
        }
    }

    private suspend fun replaceGeneric(account: ChatRepository) {
        val chats = withTimeoutOrNull(18_000) { fetch(account) }
        val asked = withTimeoutOrNull(5_000) {
            try {
                account.guardianship?.refresh()?.pending
            } catch (_: IOException) {
                null
            }
        }
        if (visible.value) return
        // Sem conseguir buscar, o aviso de que chegou algo é melhor que nada.
        if (chats != null) {
            Alerts.clearGeneric()
            chats.filter { account.allows(it) }.forEach { Alerts.show(it, sound = false) }
        }
        if (asked != null && asked > seenApprovals(asked)) Alerts.showApprovals(asked, sound = false)
    }

    private suspend fun fetch(account: ChatRepository): List<Chat>? = try {
        account.fetch()
    } catch (_: IOException) {
        null
    }

    private fun ChatRepository.allows(chat: Chat) = alertSettings.value.allows(chat, nowMillis())

    /** Alguém está ligando, e o iPhone já toca. Falta saber quem. */
    private fun findCall() {
        _waking.value = true
        scope.launch {
            val account = repository.first()
            if (account != null) withTimeoutOrNull(20_000) { fetch(account) }
            // A chamada passa da conversa para [CallCenter] logo depois de chegar.
            withTimeoutOrNull(3_000) { calls.state.first { it != null } }
            launch(Dispatchers.Main) {
                if (calls.state.value?.live != true) host.giveUp()
                _waking.value = false
            }
        }
    }

    private suspend fun count(account: ChatRepository?) {
        if (account == null) {
            Alerts.clearAll()
            Alerts.count(0)
        } else {
            account.chats.map { chats -> chats.sumOf { it.unread } }.collect { Alerts.count(it) }
        }
    }

    /** Durante uma chamada o app segue conectado, e então o servidor não avisa das mensagens. */
    private fun watchMessages() = scope.launch {
        combine(repository, connected, visible) { account, on, shown -> account.takeIf { on && !shown } }.collectLatest { account ->
            if (account == null) return@collectLatest
            val known = account.chats.value.associate { it.contact.id to it.unread }.toMutableMap()
            account.chats.collect { chats ->
                for (chat in chats) {
                    if (chat.unread > (known[chat.contact.id] ?: 0) && account.allows(chat)) Alerts.show(chat, sound = true)
                    known[chat.contact.id] = chat.unread
                }
            }
        }
    }

    /** Com o app aberto, o guardião já vê os pedidos: só os que vierem depois viram aviso. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun watchApprovals() {
        val state = repository.flatMapLatest { it?.guardianship?.state ?: flowOf(null) }
        scope.launch {
            combine(state, visible) { current, shown -> current?.pending.takeIf { shown } }.collect { if (it != null) seenApprovals(it) }
        }
    }

    /** Guarda quantos pedidos a pessoa já conhece e devolve quantos ela conhecia. */
    private fun seenApprovals(pending: Int): Int {
        if (pending == 0) Alerts.clearApprovals()
        val before = preferences.get(APPROVALS)?.toIntOrNull() ?: 0
        if (before != pending) preferences.put(APPROVALS, pending.toString())
        return before
    }

    private inner class Notices : NSObject(), UNUserNotificationCenterDelegateProtocol {
        /** Com o app na tela, a própria conversa mostra o que chegou. */
        override fun userNotificationCenter(
            center: UNUserNotificationCenter,
            willPresentNotification: UNNotification,
            withCompletionHandler: (UNNotificationPresentationOptions) -> Unit,
        ) = withCompletionHandler(UNNotificationPresentationOptionNone)

        override fun userNotificationCenter(
            center: UNUserNotificationCenter,
            didReceiveNotificationResponse: UNNotificationResponse,
            withCompletionHandler: () -> Unit,
        ) {
            Alerts.placeOf(didReceiveNotificationResponse.notification.request.identifier)?.let(onOpen)
            withCompletionHandler()
        }
    }

    private inner class CallPushes : NSObject(), PKPushRegistryDelegateProtocol {
        override fun pushRegistry(registry: PKPushRegistry, didUpdatePushCredentials: PKPushCredentials, forType: PKPushType) =
            register(PushAddress(didUpdatePushCredentials.token.toHex(), "voip"))

        override fun pushRegistry(
            registry: PKPushRegistry,
            didReceiveIncomingPushWithPayload: PKPushPayload,
            forType: PKPushType,
            withCompletionHandler: () -> Unit,
        ) {
            host.expect()
            findCall()
            withCompletionHandler()
        }
    }

    private companion object {
        const val APPROVALS = "pedidos"
    }
}

private fun NSData.toHex(): String {
    val start = bytes?.reinterpret<kotlinx.cinterop.UByteVar>() ?: return ""
    return (0 until length.toInt()).joinToString("") { start[it].toString(16).padStart(2, '0') }
}
