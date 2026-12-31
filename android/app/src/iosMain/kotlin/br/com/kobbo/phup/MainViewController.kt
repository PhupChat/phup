package br.com.kobbo.phup

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.ComposeUIViewController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.kobbo.phup.call.CallCenter
import br.com.kobbo.phup.call.CallHost
import br.com.kobbo.phup.call.IosEngine
import br.com.kobbo.phup.call.hasHeadset
import br.com.kobbo.phup.data.AccountState
import br.com.kobbo.phup.data.Accounts
import br.com.kobbo.phup.data.ChatRepository
import br.com.kobbo.phup.data.FakeChatRepository
import br.com.kobbo.phup.data.HttpApi
import br.com.kobbo.phup.data.IosAccountStorage
import br.com.kobbo.phup.data.IosLinkReader
import br.com.kobbo.phup.data.LinkPreviews
import br.com.kobbo.phup.data.LocalFile
import br.com.kobbo.phup.data.PushAddress
import br.com.kobbo.phup.data.UrlSessionTransport
import br.com.kobbo.phup.data.nowMillis
import br.com.kobbo.phup.data.watchNetwork
import br.com.kobbo.phup.location.LocationHost
import br.com.kobbo.phup.location.SpotHost
import br.com.kobbo.phup.media.linkPicture
import br.com.kobbo.phup.media.temporaryPlace
import br.com.kobbo.phup.push.PushHost
import br.com.kobbo.phup.ui.CallStage
import br.com.kobbo.phup.ui.DemoCallScreen
import br.com.kobbo.phup.ui.LoginScreen
import br.com.kobbo.phup.ui.Notices
import br.com.kobbo.phup.ui.PhupNavigation
import br.com.kobbo.phup.ui.PhupTheme
import br.com.kobbo.phup.ui.Preferences
import br.com.kobbo.phup.ui.SignUpScreen
import br.com.kobbo.phup.ui.ThemeSettings
import br.com.kobbo.phup.ui.calendarTicketIn
import br.com.kobbo.phup.ui.personIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationState
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIViewController

/**
 * Tudo o que vive enquanto o app está aberto. Sem [server], ele abre com dados fictícios.
 * Com [folder], a conta fica separada da que o app usa: os testes põem duas pessoas para conversar.
 */
class PhupPhone(server: String?, folder: String? = null) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** O iPhone também abre o app fora da tela, para uma chamada ou uma mensagem. */
    private val visible = MutableStateFlow(UIApplication.sharedApplication.applicationState != UIApplicationState.UIApplicationStateBackground)
    private val addresses = MutableStateFlow(emptyList<PushAddress>())

    /** Durante uma chamada ou a localização em tempo real o app segue conectado, mesmo fora da tela. */
    private val connected = MutableStateFlow(visible.value)
    internal val theme = ThemeSettings(Preferences("aparencia"))
    internal val demo by lazy { FakeChatRepository(scope) }
    val accounts: Accounts? = server?.takeIf { it.isNotEmpty() }?.let {
        Accounts(
            if (folder == null) IosAccountStorage() else IosAccountStorage(LocalFile(folder)),
            HttpApi(it.trimEnd('/'), UrlSessionTransport()), connected,
            pushAddresses = addresses, network = watchNetwork(), scope = scope,
            linkPreviews = LinkPreviews(IosLinkReader(temporaryPlace("links"), ::linkPicture), Preferences("links"), scope),
        )
    }

    private val repository = accounts?.state?.map { (it as? AccountState.Ready)?.repository } ?: flowOf(null)
    private val pictures = IosEngine()
    val calls = CallCenter(
        CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1)), repository,
        pictures::open, pictures::openRoom, headset = ::hasHeadset,
    )

    /** O iPhone só conhece as chamadas da conta do app. */
    private val host = CallHost(calls, repository).also { if (folder == null && accounts != null) it.start(scope) }
    private val location = LocationHost(repository).also { if (folder == null && accounts != null) it.start(scope) }

    private val spots = SpotHost(repository).also { if (folder == null && accounts != null) it.start(scope) }

    /** Existe mesmo sem tela: é ela quem atende uma chamada com o app fechado. */
    internal val stage = CallStage(calls, pictures, host, visible)
    val push = PushHost(repository, host, calls, addresses, visible, connected) { requestedChat.value = it }
        .also { if (folder == null && accounts != null) it.start(scope) }

    init {
        scope.launch {
            combine(visible, calls.state, location.until, push.waking) { shown, call, until, waking -> shown || call != null || until > nowMillis() || waking }
                .collect { connected.value = it }
        }
        val center = NSNotificationCenter.defaultCenter
        for (name in listOf(UIApplicationWillEnterForegroundNotification, UIApplicationDidBecomeActiveNotification)) {
            center.addObserverForName(name, null, NSOperationQueue.mainQueue) { visible.value = true }
        }
        center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue) { visible.value = false }
    }

    /** Um endereço do Phup aberto fora do app, como o botão da página de uma pessoa. */
    fun follow(address: String) {
        requestedPerson.value = personIn(address)
        requestedCalendar.value = calendarTicketIn(address)
    }

    /** A tela que o app mostra. */
    fun screen(): UIViewController = ComposeUIViewController {
        PhupTheme(theme) {
            Box(Modifier.fillMaxSize()) {
                Root(this@PhupPhone)
                Notices()
            }
        }
    }
}

@Composable
private fun Root(phone: PhupPhone) {
    val accounts = phone.accounts ?: return Screens(phone, phone.demo, onLogout = null, onDeleteAccount = null)
    val state by accounts.state.collectAsStateWithLifecycle()
    when (val current = state) {
        is AccountState.SignedOut -> LoginScreen(accounts, current.notice)
        AccountState.MissingProfile -> SignUpScreen(accounts)
        // Outra conta, outra navegação: nada da sessão anterior sobra na tela.
        is AccountState.Ready -> key(current) {
            LaunchedEffect(Unit) { phone.push.askPermission() }
            Screens(phone, current.repository, accounts::logout, accounts::deleteAccount)
        }
    }
}

private val requestedChat = MutableStateFlow<String?>(null)
private val requestedPerson = MutableStateFlow<String?>(null)
private val requestedCalendar = MutableStateFlow<String?>(null)

@Composable
private fun Screens(phone: PhupPhone, repository: ChatRepository, onLogout: (() -> Unit)?, onDeleteAccount: (suspend () -> Unit)?) {
    phone.stage.Over {
        PhupNavigation(
            repository, phone.theme, requestedChat, requestedPerson, requestedCalendar, phone.calls.ongoing,
            onCall = phone.stage::call,
            demoCall = { id, onEnd -> DemoCallScreen(phone.demo, id, onEnd) },
            onLogout = onLogout, onDeleteAccount = onDeleteAccount,
        )
    }
}
