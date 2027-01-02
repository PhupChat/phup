package br.com.kobbo.phup.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.savedstate.read
import br.com.kobbo.phup.call.OngoingCall
import br.com.kobbo.phup.data.ChatRepository
import br.com.kobbo.phup.data.nowMillis
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** No lugar do id de uma conversa: o aviso leva à tela do guardião. */
const val GUARDIAN_NOTICE = "guardiao"

/** O mesmo, para a tela dos navegadores ligados. */
const val BROWSERS_NOTICE = "navegadores"

private fun NavBackStackEntry.text(name: String): String? = arguments?.read { getStringOrNull(name) }

@Composable
fun PhupNavigation(
    repository: ChatRepository,
    settings: ThemeSettings,
    requestedChat: MutableStateFlow<String?>,
    requestedPerson: MutableStateFlow<String?>,
    /** O bilhete da página que liga o Google Agenda a um agente. */
    requestedCalendar: MutableStateFlow<String?>,
    /** As chamadas em andamento nos grupos. */
    ongoing: StateFlow<Map<String, OngoingCall>>,
    onCall: (chatId: String, video: Boolean) -> Unit,
    /** A chamada de faz de conta da demonstração. */
    demoCall: @Composable (chatId: String, onEnd: () -> Unit) -> Unit,
    onLogout: (() -> Unit)?,
    onDeleteAccount: (suspend () -> Unit)?,
) {
    val nav = rememberNavController()
    val openChat = { id: String -> nav.navigate("chat/$id") { launchSingleTop = true } }
    val openAlerts = { id: String -> nav.navigate("alerts/$id") { launchSingleTop = true } }
    val guardian = repository.guardianship?.state?.collectAsStateWithLifecycle()?.value
    val openAge = { nav.navigate("age") { launchSingleTop = true } }
    val callOnPhup = { id: String, video: Boolean ->
        when {
            repository.demo -> nav.navigate("call/$id") { launchSingleTop = true }
            guardian?.late == true -> openAge()
            else -> onCall(id, video)
        }
    }
    val askHowToCall = rememberCallChoice(repository, callOnPhup)
    // O celular não faz chamada de vídeo com o número: só a de voz tem o que escolher.
    val openCall = { id: String, video: Boolean ->
        val linked = repository.chats.value.any { it.contact.id == id && it.contact.phone != null }
        if (linked && !video) askHowToCall(id, false) else callOnPhup(id, video)
    }

    val scheme by settings.scheme.collectAsStateWithLifecycle()
    val requested by requestedChat.collectAsStateWithLifecycle()

    NavHost(nav, startDestination = "home") {
        composable("home") {
            HomeScreen(
                repository = repository,
                onOpenChat = openChat,
                onOpenMessage = { chat, message -> nav.navigate("chat/$chat?message=$message") { launchSingleTop = true } },
                onCall = openCall,
                onCallOptions = { askHowToCall(it, true) },
                scheme = scheme,
                onAppearance = { nav.navigate("appearance") { launchSingleTop = true } },
                onBackup = { nav.navigate("backup") { launchSingleTop = true } },
                onGuardian = { nav.navigate("guardian") { launchSingleTop = true } },
                onAge = openAge,
                onPrivacy = { nav.navigate("privacy") { launchSingleTop = true } },
                onNewGroup = { nav.navigate("newgroup") { launchSingleTop = true } },
                onMyCode = { nav.navigate("code") { launchSingleTop = true } },
                onBrowsers = { nav.navigate("browsers") { launchSingleTop = true } },
                onScan = { nav.navigate("scan") { launchSingleTop = true } },
                onLogout = onLogout,
                onEditList = { id, chat -> nav.navigate("list/${id ?: "nova"}?chat=${chat ?: "-"}") { launchSingleTop = true } },
                onOpenMoment = { nav.navigate("moment/$it") { launchSingleTop = true } },
                onAlerts = { id -> if (id == null) nav.navigate("alerts") { launchSingleTop = true } else openAlerts(id) },
                onAbout = { nav.navigate("about") { launchSingleTop = true } },
            )
        }
        composable("list/{id}?chat={chat}") { entry ->
            ListScreen(
                repository,
                entry.text("id")?.takeIf { it != "nova" },
                entry.text("chat")?.takeIf { it != "-" },
                nav::popBackStack,
            )
        }
        composable("code") {
            val me by repository.me.collectAsStateWithLifecycle()
            MyCodeScreen(me, nav::popBackStack) { nav.navigate("scan") { launchSingleTop = true } }
        }
        composable("scan") {
            ScanScreen(repository::startChat, nav::popBackStack) { nav.navigate("chat/$it") { popUpTo("home") } }
        }
        repository.browsers?.let { browsers ->
            composable("browsers") {
                BrowsersScreen(browsers, nav::popBackStack) { nav.navigate("browsers/scan") { launchSingleTop = true } }
            }
            composable("browsers/scan") { LinkBrowserScreen(browsers, nav::popBackStack) }
        }
        composable("alerts") { AlertsScreen(repository, nav::popBackStack, openAlerts) }
        composable("alerts/{id}") { entry ->
            ChatAlertsScreen(repository, entry.text("id").orEmpty(), nav::popBackStack)
        }
        composable("privacy") { PrivacyScreen(repository, nav::popBackStack, onDeleteAccount) }
        repository.guardianship?.let { guardianship ->
            composable("guardian") {
                GuardianScreen(
                    guardianship, nav::popBackStack,
                    onAge = openAge,
                    onWard = { nav.navigate("ward/$it") { launchSingleTop = true } },
                )
            }
            composable("age") { AgeScreen(guardianship, nav::popBackStack) }
            composable("ward/{id}") { entry ->
                WardScreen(guardianship, entry.text("id").orEmpty(), nav::popBackStack)
            }
        }
        composable("about") {
            AboutScreen(nav::popBackStack) { nav.navigate("licenses") { launchSingleTop = true } }
        }
        composable("licenses") {
            LicensesScreen(nav::popBackStack) { nav.navigate("licenses/$it") { launchSingleTop = true } }
        }
        composable("licenses/{index}") { entry ->
            LicenseScreen(entry.text("index")?.toIntOrNull() ?: 0, nav::popBackStack)
        }
        composable("appearance") { AppearanceScreen(settings, nav::popBackStack) }
        composable("chat/{id}?message={message}", listOf(navArgument("message") { defaultValue = "-" })) { entry ->
            val id = entry.text("id").orEmpty()
            ChatScreen(
                repository, id, nav::popBackStack, openCall,
                onMap = { nav.navigate("map/$id/$it") { launchSingleTop = true } },
                ongoing = ongoing,
                openAt = entry.text("message")?.takeIf { it != "-" },
                onAge = openAge,
                onSpots = { nav.navigate("groupmap/$id") { launchSingleTop = true } },
                onReach = { nav.navigate("reach/$id/$it") { launchSingleTop = true } },
            ) {
                val group = repository.chats.value.any { it.contact.id == id && it.contact.isGroup }
                nav.navigate(if (group) "group/$id" else "contact/$id") { launchSingleTop = true }
            }
        }
        composable("reach/{id}/{message}") { entry ->
            ReachScreen(repository, entry.text("id").orEmpty(), entry.text("message").orEmpty(), nav::popBackStack)
        }
        composable("map/{id}/{message}") { entry ->
            MapScreen(
                repository,
                entry.text("id").orEmpty(),
                entry.text("message").orEmpty(),
                nav::popBackStack,
            )
        }
        composable("contact/{id}") { entry ->
            val id = entry.text("id").orEmpty()
            ContactScreen(
                repository = repository,
                chatId = id,
                onBack = nav::popBackStack,
                onOpenChat = { nav.navigate("chat/$it") { popUpTo("home") } },
                onCall = { video -> openCall(id, video) },
                onAlerts = { openAlerts(id) },
                onClear = {
                    nav.popBackStack("home", inclusive = false)
                    repository.clearChat(id)
                },
            )
        }
        composable("backup") {
            BackupScreen(repository, nav::popBackStack) { nav.navigate("restore") { launchSingleTop = true } }
        }
        composable("restore") { RestoreScreen(repository, nav::popBackStack) }
        // Fora de "group/": no iPhone, um endereço com {id} ganha de um exato, e abriria os dados de um grupo que não existe.
        composable("newgroup") {
            NewGroupScreen(repository, nav::popBackStack) { nav.navigate("chat/$it") { popUpTo("home") } }
        }
        composable("group/{id}") { entry ->
            val id = entry.text("id").orEmpty()
            GroupInfoScreen(
                repository = repository,
                chatId = id,
                onBack = nav::popBackStack,
                onAlerts = { openAlerts(id) },
                onSpots = { nav.navigate("groupmap/$id") { launchSingleTop = true } },
                onAdd = { nav.navigate("group/$id/add") { launchSingleTop = true } },
                onAddAgent = { nav.navigate("group/$id/agent") { launchSingleTop = true } },
                onOpenChat = { nav.navigate("chat/$it") { popUpTo("home") } },
            )
        }
        composable("groupmap/{id}") { entry ->
            val id = entry.text("id").orEmpty()
            GroupMapScreen(
                repository, id, nav::popBackStack,
                onSpots = { nav.navigate("spots/$id") { launchSingleTop = true } },
                onNew = { nav.navigate("newspot/$id") { launchSingleTop = true } },
            )
        }
        composable("spots/{id}") { entry ->
            val id = entry.text("id").orEmpty()
            SpotsScreen(repository, id, nav::popBackStack) { nav.navigate("newspot/$id") { launchSingleTop = true } }
        }
        composable("newspot/{id}") { entry ->
            NewSpotScreen(repository, entry.text("id").orEmpty(), nav::popBackStack)
        }
        composable("group/{id}/add") { entry ->
            AddPeopleScreen(repository, entry.text("id").orEmpty(), nav::popBackStack)
        }
        composable("group/{id}/agent") { entry ->
            AddAgentScreen(repository, entry.text("id").orEmpty(), nav::popBackStack)
        }
        composable("call/{id}") { entry ->
            demoCall(entry.text("id").orEmpty()) { nav.popBackStack() }
        }
        composable("moment/{id}") { entry ->
            MomentScreen(repository, entry.text("id").orEmpty()) { nav.popBackStack("home", inclusive = false) }
        }
    }

    val backup by repository.backup.collectAsStateWithLifecycle()
    LaunchedEffect(backup.offer) {
        if (backup.offer) nav.navigate("restore") { launchSingleTop = true }
    }

    // Quem precisa de um guardião não conversa sem ele: a tela que resolve isso abre sozinha.
    LaunchedEffect(guardian?.needsGuardian) {
        if (guardian?.needsGuardian == true) nav.navigate("guardian") { launchSingleTop = true }
    }

    // O prazo da idade pode acabar com o app aberto.
    val checking = rememberRequest()
    LaunchedEffect(guardian?.dueAt) {
        val due = guardian?.dueAt ?: return@LaunchedEffect
        if (guardian.late) return@LaunchedEffect
        delay((due - nowMillis()).coerceAtLeast(0) + 1_000)
        checking.run { repository.guardianship?.refresh() }
    }
    LaunchedEffect(guardian?.late) { if (guardian?.late == true) openAge() }

    val person by requestedPerson.collectAsStateWithLifecycle()
    person?.takeIf { !repository.demo }?.let { username ->
        key(username) {
            OpenPersonDialog(username, repository::startChat, onDismiss = { requestedPerson.value = null }) {
                requestedPerson.value = null
                nav.navigate("chat/$it") { popUpTo("home") }
            }
        }
    }

    val calendar by requestedCalendar.collectAsStateWithLifecycle()
    calendar?.takeIf { !repository.demo }?.let { ticket ->
        key(ticket) {
            ConnectCalendarDialog(ticket, repository, onDismiss = { requestedCalendar.value = null }) {
                requestedCalendar.value = null
                nav.navigate("group/$it") { launchSingleTop = true }
            }
        }
    }

    // Depois do NavHost, que precisa existir para a navegação funcionar.
    LaunchedEffect(requested) {
        val id = requested ?: return@LaunchedEffect
        requestedChat.value = null
        if (id == GUARDIAN_NOTICE) {
            if (repository.guardianship != null) nav.navigate("guardian") { launchSingleTop = true }
            return@LaunchedEffect
        }
        if (id == BROWSERS_NOTICE) {
            if (repository.browsers != null) nav.navigate("browsers") { launchSingleTop = true }
            return@LaunchedEffect
        }
        if (repository.chats.value.none { it.contact.id == id }) return@LaunchedEffect
        nav.navigate("chat/$id") {
            popUpTo("home")
            launchSingleTop = true
        }
    }
}
