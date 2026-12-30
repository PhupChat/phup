package br.com.kobbo.phup.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.kobbo.phup.data.Call
import br.com.kobbo.phup.data.CallDirection
import br.com.kobbo.phup.data.Chat
import br.com.kobbo.phup.data.ChatList
import br.com.kobbo.phup.data.ChatRepository
import br.com.kobbo.phup.data.Contact
import br.com.kobbo.phup.data.Content
import br.com.kobbo.phup.data.Delivery
import br.com.kobbo.phup.data.FileDraft
import br.com.kobbo.phup.data.MAX_LISTS
import br.com.kobbo.phup.data.MAX_PINNED
import br.com.kobbo.phup.data.Profile
import br.com.kobbo.phup.data.SearchQuery
import br.com.kobbo.phup.data.nowMillis

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun HomeScreen(
    repository: ChatRepository,
    onOpenChat: (String) -> Unit,
    onOpenMessage: (chat: String, message: String) -> Unit,
    onCall: (String, Boolean) -> Unit,
    /** Pergunta como ligar para a pessoa ou o grupo. */
    onCallOptions: (String) -> Unit = { onCall(it, false) },
    scheme: Scheme,
    onAppearance: () -> Unit,
    onBackup: () -> Unit,
    onGuardian: () -> Unit,
    onAge: () -> Unit,
    onPrivacy: () -> Unit,
    onNewGroup: () -> Unit,
    onMyCode: () -> Unit,
    onBrowsers: () -> Unit,
    onScan: () -> Unit,
    onLogout: (() -> Unit)?,
    /** Sem id, cria uma lista; a conversa já entra marcada. */
    onEditList: (id: String?, chat: String?) -> Unit,
    onOpenMoment: (String) -> Unit,
    /** Sem id, os avisos de todas as conversas. */
    onAlerts: (chat: String?) -> Unit,
    onAbout: () -> Unit = {},
) {
    val chats by repository.chats.collectAsStateWithLifecycle()
    val me by repository.me.collectAsStateWithLifecycle()
    val moments by repository.moments.collectAsStateWithLifecycle()
    val calls by repository.calls.collectAsStateWithLifecycle()
    val typing by repository.typing.collectAsStateWithLifecycle()
    val lists by repository.lists.collectAsStateWithLifecycle()
    val guardian = repository.guardianship?.state?.collectAsStateWithLifecycle()?.value
    var attaching by rememberSaveable { mutableStateOf(false) }
    var newMoment by remember { mutableStateOf<FileDraft?>(null) }
    PhotoSourceSheet(attaching, onDismiss = { attaching = false }, onPhoto = { newMoment = it })
    var optionsFor by rememberSaveable { mutableStateOf<String?>(null) }
    var clearing by rememberSaveable { mutableStateOf<String?>(null) }
    var tab by rememberSaveable { mutableStateOf(Tab.Chats) }
    var picking by rememberSaveable { mutableStateOf(false) }
    val platform = rememberPlatform()
    val backdrop = rememberBackdrop()

    BackHandler(enabled = tab != Tab.Chats) { tab = Tab.Chats }

    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().backdropSource(backdrop)) {
            when (tab) {
                Tab.Chats -> ChatsTab(
                    chats, typing, lists, onOpenChat, onOpenMessage,
                    ageNote = guardian?.takeIf { it.needsDocument }?.let { it.deadlineNote() ?: "Toque para mandar as fotos." },
                    onAge = onAge,
                    onEditList = { id: String? -> onEditList(id, null) }.takeIf { !repository.demo },
                    onOptions = { id: String -> optionsFor = id }.takeIf { !repository.demo },
                    onClear = { id: String -> clearing = id }.takeIf { !repository.demo },
                    onRead = {
                        repository.markRead(it)
                        platform.clearNotifications(it)
                    },
                    onUnread = repository::markUnread,
                    onCamera = { if (repository.demo) platform.notReady() else attaching = true },
                )
                Tab.Moments -> MomentsTab(me, moments, onNew = { if (repository.demo) platform.notReady() else attaching = true }, onOpenMoment)
                Tab.Calls -> CallsTab(calls, onCall)
                Tab.You -> YouTab(me, scheme, onAppearance, repository, onBackup, onGuardian, onPrivacy, onMyCode, onBrowsers, { onAlerts(null) }, onAbout, onLogout, onPhoto = repository::setMyPhoto.takeIf { !repository.demo })
            }
        }
        GlassTabBar(
            backdrop = backdrop,
            selected = tab,
            onSelect = { tab = it },
            onAction = {
                when {
                    tab == Tab.Chats || tab == Tab.Calls -> picking = true
                    tab == Tab.Moments && !repository.demo -> attaching = true
                    else -> platform.notReady()
                }
            },
            dots = setOfNotNull(
                Tab.Moments.takeIf { moments.any { !it.allSeen } },
                Tab.You.takeIf { guardian != null && (guardian.pending > 0 || guardian.needsGuardian || guardian.needsDocument) },
            ),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding(),
        )
        newMoment?.let { photo -> Box(Modifier.imePadding()) { NewMoment(repository, photo) { newMoment = null } } }
    }

    chats.find { it.contact.id == optionsFor }?.let { chat ->
        ChatOptions(
            chat, lists,
            onDismiss = { optionsFor = null },
            onPin = {
                if (!repository.setPinned(chat.contact.id, !chat.pinned)) {
                    platform.toast("Só cabem $MAX_PINNED conversas fixadas. Desafixe uma antes.", long = true)
                }
            },
            onList = { list, inside ->
                repository.saveList(list.copy(chats = if (inside) list.chats + chat.contact.id else list.chats - chat.contact.id))
            },
            onNewList = { onEditList(null, chat.contact.id) },
            onFavorite = { repository.setFavorite(chat.contact.id, !chat.favorite) },
            onMute = { repository.setAlerts(chat.contact.id, chat.alerts.copy(mutedUntil = it)) },
            onAlerts = { onAlerts(chat.contact.id) },
        ) { repository.clearChat(chat.contact.id) }
    }
    chats.find { it.contact.id == clearing }?.let { chat ->
        ClearChatDialog(chat, onDismiss = { clearing = null }) { repository.clearChat(chat.contact.id) }
    }
    if (picking) {
        ContactPicker(
            title = tab.action,
            contacts = chats.map { it.contact }.filterNot { it.isSelf || (tab == Tab.Calls && !repository.demo && (!it.reachable || chats.any { chat -> chat.contact.id == it.id && it.isGroup && (chat.group?.left != false || chat.group.people < 2) })) }.sortedBy { it.name },
            self = if (tab == Tab.Chats && !repository.demo) me else null,
            onSelf = {
                picking = false
                onOpenChat(repository.openSelfChat())
            },
            onNewGroup = {
                picking = false
                onNewGroup()
            },
            onScan = {
                picking = false
                onScan()
            },
            startChat = if (tab == Tab.Chats && !repository.demo) repository::startChat else null,
            onStarted = {
                picking = false
                onOpenChat(it)
            },
            onDismiss = { picking = false },
            onPick = {
                picking = false
                if (tab == Tab.Calls) onCallOptions(it.id) else onOpenChat(it.id)
            },
        )
    }
}

/** Espaço para o fim da lista não ficar preso embaixo da barra de vidro. */
@Composable
fun listPadding(top: Int = 0) = PaddingValues(
    top = top.dp,
    bottom = 78.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
)

// Sem cartões, as linhas vão de um lado ao outro da tela e respiram mais.
val chatAvatar @Composable get() = if (PhupColors.Flat) 52.dp else 42.dp
val chatRowGap @Composable get() = if (PhupColors.Flat) 14.dp else 11.dp
val chatRowPadding @Composable get() = if (PhupColors.Flat) PaddingValues(horizontal = 16.dp, vertical = 10.dp) else PaddingValues(horizontal = 12.dp, vertical = 9.dp)
private val chatRowMargin @Composable get() = if (PhupColors.Flat) PaddingValues() else PaddingValues(start = 12.dp, end = 12.dp, bottom = 6.dp)
private val chatRowShape @Composable get() = if (PhupColors.Flat) RectangleShape else RoundedCornerShape(18.dp)

/** Uma linha de lista dentro de um cartão, sem perder a rolagem eficiente. */
@Composable
fun CardRow(index: Int, count: Int, modifier: Modifier = Modifier, background: Color = Color.White, margin: Dp = 12.dp, content: @Composable () -> Unit) {
    val first = index == 0
    val last = index == count - 1
    val shape = RoundedCornerShape(
        topStart = if (first) 20.dp else 0.dp,
        topEnd = if (first) 20.dp else 0.dp,
        bottomStart = if (last) 20.dp else 0.dp,
        bottomEnd = if (last) 20.dp else 0.dp,
    )
    Box(
        modifier
            .padding(start = margin, end = margin, bottom = if (last) 12.dp else 0.dp)
            .clip(shape)
            .background(background)
            .padding(top = if (first) 4.dp else 0.dp, bottom = if (last) 4.dp else 0.dp),
    ) { content() }
}

// Conversas

@Composable
private fun AgeNotice(text: String, onClick: () -> Unit) {
    Row(
        Modifier
            .padding(start = 12.dp, end = 12.dp, bottom = 6.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(PhupColors.Note)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(PhupIcons.Clock, contentDescription = null, tint = PhupColors.OnNote, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text("Confirme a sua idade", style = MaterialTheme.typography.titleMedium, color = PhupColors.OnNote)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = PhupColors.OnNote)
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ChatsTab(
    chats: List<Chat>,
    typing: Map<String, String>,
    lists: List<ChatList>,
    onOpenChat: (String) -> Unit,
    onOpenMessage: (chat: String, message: String) -> Unit,
    /** Quem ainda não confirmou a idade vê o prazo no alto da lista. */
    ageNote: String?,
    onAge: () -> Unit,
    onEditList: ((String?) -> Unit)?,
    onOptions: ((String) -> Unit)?,
    onClear: ((String) -> Unit)?,
    onRead: (String) -> Unit,
    onUnread: (String) -> Unit,
    onCamera: () -> Unit,
) {
    var selected by rememberSaveable { mutableStateOf(ALL) }
    val list = lists.find { it.id == selected }
    var query by rememberSaveable { mutableStateOf("") }
    val listed = when {
        list != null -> chats.filter { it.contact.id in list.chats }
        selected == GROUPS -> chats.filter { it.contact.isGroup }
        selected == FAVORITES -> chats.filter { it.favorite }
        else -> chats
    }
    val visible = listed.filter { it.contact.matches(query) }
    val wanted = remember(query) { SearchQuery.of(query) }
    val searching = !wanted.isEmpty
    val result = rememberSearch(listed, wanted)
    BackHandler(enabled = query.isNotEmpty()) { query = "" }

    // Só uma conversa fica aberta por vez, e rolar a lista a fecha.
    val scroll = rememberLazyListState()
    var swiped by remember { mutableStateOf<String?>(null) }
    BackHandler(enabled = swiped != null) { swiped = null }
    LaunchedEffect(scroll.isScrollInProgress) { if (scroll.isScrollInProgress) swiped = null }

    // Lida ou não lida, a conversa muda de lugar. A lista segue a primeira da tela: se foi ela que mudou, iria
    // atrás, e no começo da lista esconderia a que acabou de subir.
    var moving by remember { mutableStateOf<Chat?>(null) }
    if (moving?.let { old -> chats.none { it.contact.id == old.contact.id && it.isUnread == old.isUnread } } == true) {
        SideEffect {
            moving = null
            scroll.requestScrollToItem(scroll.firstVisibleItemIndex, scroll.firstVisibleItemScrollOffset)
        }
    }
    val (pinned, loose) = visible.partition { it.pinned }
    val (unread, others) = loose.partition { it.isUnread }
    val flat = PhupColors.Flat
    val sections = when {
        searching -> listOf("Conversas" to visible)
        // Uma lista só: as fixadas e depois as mais recentes, lidas ou não.
        flat -> listOf("Todas" to pinned + loose)
        else -> listOf("Fixadas" to pinned, "Não lidas" to unread, "Recentes" to others)
    }.filter { it.second.isNotEmpty() }

    TabPage(
        header = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PageTitle("Phup", if (flat) PhupColors.Accent else PhupColors.OnHeader)
                    RoundButton(PhupIcons.Camera, "Novo momento", onCamera, background = if (flat) Color.Transparent else PhupColors.Field)
                }
                SearchField(query, "Buscar pessoas e mensagens") { query = it }
                if (onEditList != null && chats.isNotEmpty()) ListChips(chats, lists, list?.id ?: selected.takeIf { it == GROUPS || it == FAVORITES } ?: ALL, { selected = it }, onEditList)
            }
        },
    ) {
        LazyColumn(Modifier.fillMaxSize(), scroll, contentPadding = listPadding()) {
            if (ageNote != null) item(key = "idade") { AgeNotice(ageNote, onAge) }
            for ((title, group) in sections) {
                // Sem nada por ler, um título só repetiria o óbvio.
                if (searching || (!flat && (unread.isNotEmpty() || pinned.isNotEmpty()))) {
                    item(key = title) { SectionTitle(title, Modifier.animateItem().padding(start = 12.dp, end = 12.dp, top = 4.dp)) }
                }
                items(group, key = { it.contact.id }) { chat ->
                    val id = chat.contact.id
                    val then = { action: (String) -> Unit ->
                        {
                            swiped = null
                            action(id)
                        }
                    }
                    val toggle = then {
                        val first = scroll.layoutInfo.visibleItemsInfo.find { item -> item.index == scroll.firstVisibleItemIndex }
                        moving = chat.takeIf { _ -> scroll.firstVisibleItemIndex == 0 || first?.key == id }
                        if (chat.isUnread) onRead(it) else onUnread(it)
                    }
                    val actions = listOfNotNull(
                        onOptions?.let { SwipeAction(PhupIcons.More, "Ações", PhupColors.Note, PhupColors.OnNote, then(it)) },
                        onClear?.let { SwipeAction(PhupIcons.Trash, if (chat.group?.left == false) "Limpar" else "Apagar", PhupColors.Missed, Color.White, then(it)) },
                    )
                    SwipeRow(
                        open = swiped == id,
                        onOpen = { swiped = if (it) id else null },
                        release = if (chat.isUnread) SwipeRelease(PhupIcons.Ticks, "Lida", toggle) else SwipeRelease(PhupIcons.Chat, "Não lida", toggle),
                        actions = actions,
                        shape = chatRowShape,
                        background = PhupColors.Card,
                        modifier = Modifier.animateItem().padding(chatRowMargin),
                    ) {
                        ChatRow(
                            chat, typing[id],
                            onOptions = onOptions?.let(then),
                            // Quem usa o leitor de tela não desliza: encontra o mesmo no menu de ações.
                            shortcuts = listOfNotNull(
                                (if (chat.isUnread) "Marcar como lida" else "Marcar como não lida") to toggle,
                                onClear?.let { clearLabel(chat) to then(it) },
                            ),
                        ) { if (swiped != null) swiped = null else onOpenChat(id) }
                    }
                }
            }
            if (searching && result.found.isNotEmpty()) {
                item(key = "Mensagens") { SectionTitle("Mensagens", Modifier.animateItem().padding(start = 12.dp, end = 12.dp, top = 4.dp)) }
                items(result.found, key = { "${it.chat.contact.id}/${it.message.id}" }) { found ->
                    Box(
                        Modifier
                            .padding(chatRowMargin)
                            .clip(chatRowShape)
                            .background(PhupColors.Card),
                    ) {
                        FoundRow(found, wanted) { onOpenMessage(found.chat.contact.id, found.message.id) }
                    }
                }
            }
            // Enquanto a busca não termina, ainda não dá para dizer que não há nada.
            if (visible.isEmpty() && (!searching || (result.found.isEmpty() && result.query == wanted))) {
                item {
                    EmptyText(
                        if (chats.isEmpty()) {
                            "Suas conversas aparecem aqui. Toque em + e escreva o usuário de alguém."
                        } else if (listed.isEmpty()) {
                            when {
                                list != null -> "Esta lista está vazia. Toque nela de novo para escolher as conversas."
                                selected == FAVORITES -> "Você não tem mais favoritos. Segure uma conversa para favoritar."
                                else -> "Você ainda não está em nenhum grupo."
                            }
                        } else {
                            "Nenhuma conversa ou mensagem com “${query.trim()}”."
                        },
                    )
                }
            }
        }
    }
}

private fun clearLabel(chat: Chat) = when {
    chat.group?.left == false -> "Limpar mensagens"
    chat.group != null -> "Apagar grupo"
    else -> "Apagar conversa"
}

@Composable
fun ClearChatDialog(chat: Chat, onDismiss: () -> Unit, onClear: () -> Unit) {
    val inGroup = chat.group?.left == false
    ConfirmDialog(
        title = "${clearLabel(chat)}?",
        text = "As mensagens, fotos e áudios somem deste aparelho, e não dá para recuperar." +
            when {
                chat.contact.isSelf -> ""
                inGroup -> " Você continua no grupo, e as outras pessoas ficam com as cópias delas."
                chat.group != null -> " As outras pessoas ficam com as cópias delas."
                else -> " A outra pessoa fica com a cópia dela."
            },
        action = if (inGroup) "Limpar" else "Apagar",
        onDismiss = onDismiss,
    ) { onClear() }
}

/** Aparece ao segurar uma conversa da lista. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatOptions(
    chat: Chat,
    lists: List<ChatList>,
    onDismiss: () -> Unit,
    onPin: () -> Unit,
    onList: (ChatList, inside: Boolean) -> Unit,
    onNewList: () -> Unit,
    onFavorite: () -> Unit,
    onMute: (until: Long) -> Unit,
    onAlerts: () -> Unit,
    onClear: () -> Unit,
) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    var muting by rememberSaveable { mutableStateOf(false) }
    var confirming by rememberSaveable { mutableStateOf(false) }
    if (confirming) {
        ClearChatDialog(chat, onDismiss, onClear)
        return
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Color.White) {
        Text(
            chat.contact.name,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
            if (choosing) {
                lists.forEach { list ->
                    val inside = chat.contact.id in list.chats
                    Row(
                        Modifier.fillMaxWidth().toggleable(inside, role = Role.Checkbox) { onList(list, it) }.heightIn(min = 48.dp).padding(start = 16.dp, end = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(PhupIcons.Lists, contentDescription = null, tint = PhupColors.Accent, modifier = Modifier.size(20.dp))
                        Text(list.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        Checkbox(inside, onCheckedChange = null, colors = CheckboxDefaults.colors(checkedColor = PhupColors.Accent))
                    }
                }
                if (lists.size < MAX_LISTS) {
                    ActionRow(PhupIcons.Plus, "Nova lista") {
                        onDismiss()
                        onNewList()
                    }
                }
                return@Column
            }
            if (muting) {
                MuteChoices {
                    onMute(it)
                    onDismiss()
                }
                return@Column
            }
            ActionRow(PhupIcons.Thumbtack, if (chat.pinned) "Desafixar" else "Fixar no topo") {
                onPin()
                onDismiss()
            }
            if (!chat.contact.isSelf) {
                ActionRow(if (chat.favorite) PhupIcons.StarFilled else PhupIcons.Star, if (chat.favorite) "Tirar dos favoritos" else "Favoritar") {
                    onFavorite()
                    onDismiss()
                }
                if (chat.alerts.isMuted(nowMillis())) {
                    ActionRow(PhupIcons.Bell, "Voltar a avisar") {
                        onMute(0)
                        onDismiss()
                    }
                } else {
                    ActionRow(PhupIcons.BellOff, "Silenciar") { muting = true }
                }
                ActionRow(PhupIcons.Bell, "Personalizar notificações") {
                    onDismiss()
                    onAlerts()
                }
            }
            ActionRow(PhupIcons.Lists, "Listas") { choosing = true }
            ActionRow(PhupIcons.Trash, clearLabel(chat), danger = true) { confirming = true }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRow(chat: Chat, typing: String?, onOptions: (() -> Unit)?, shortcuts: List<Pair<String, () -> Unit>>, onClick: () -> Unit) {
    val last = chat.messages.lastOrNull()
    val unread = chat.isUnread
    val muted = chat.alerts.isMuted(nowMillis())
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(onLongClickLabel = "Opções", onLongClick = onOptions, onClick = onClick)
            .semantics {
                customActions = shortcuts.map { (label, action) ->
                    CustomAccessibilityAction(label) {
                        action()
                        true
                    }
                }
            }
            .padding(chatRowPadding),
        horizontalArrangement = Arrangement.spacedBy(chatRowGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(chat.contact, chatAvatar)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    chat.contact.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (chat.favorite) Icon(PhupIcons.StarFilled, contentDescription = "Favorita", tint = PhupColors.Accent, modifier = Modifier.size(13.dp))
                if (muted) Icon(PhupIcons.BellOff, contentDescription = "Silenciada", tint = PhupColors.Muted, modifier = Modifier.size(14.dp))
                if (chat.pinned) Icon(PhupIcons.Thumbtack, contentDescription = "Fixada", tint = PhupColors.Muted, modifier = Modifier.size(14.dp))
                Text(
                    chat.listTime,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (unread) PhupColors.Accent else PhupColors.Muted,
                )
            }
            Row(
                Modifier.heightIn(min = 19.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (typing == null && last?.mine == true && last.content !is Content.Erased && !chat.contact.isSelf) {
                    Ticks(last.delivery, read = PhupColors.Accent, delivered = PhupColors.Muted)
                }
                if (typing != null) {
                    TypingLabel(typing, PhupColors.Accent, Modifier.weight(1f))
                } else {
                    Text(
                        chat.preview,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (unread) PhupColors.Ink else PhupColors.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (unread) UnreadBadge(chat.unread, quiet = muted)
            }
        }
    }
}

@Composable
fun Ticks(delivery: Delivery, read: Color, delivered: Color) {
    val (icon, label) = when (delivery) {
        Delivery.Pending -> PhupIcons.Clock to "Enviando"
        Delivery.Failed -> PhupIcons.Alert to "Não enviada"
        Delivery.Sent -> PhupIcons.Tick to "Enviada"
        Delivery.Delivered -> PhupIcons.Ticks to "Entregue"
        Delivery.Read -> PhupIcons.Ticks to "Lida"
    }
    Icon(
        icon,
        contentDescription = label,
        tint = if (delivery == Delivery.Read) read else delivered,
        modifier = Modifier.size(16.dp),
    )
}

/** Sem número, é uma conversa marcada à mão como não lida. */
@Composable
private fun UnreadBadge(count: Int, quiet: Boolean) {
    if (count == 0) {
        Box(
            Modifier
                .padding(horizontal = 3.dp)
                .size(13.dp)
                .clip(CircleShape)
                .background(if (quiet) PhupColors.Muted else PhupColors.Badge)
                .semantics { contentDescription = "Marcada como não lida" },
        )
        return
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .heightIn(min = 19.dp)
            .widthIn(min = 19.dp)
            .clip(CircleShape)
            .background(if (quiet) PhupColors.Muted else PhupColors.Badge)
            .padding(horizontal = 6.dp),
    ) {
        Text("$count", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = if (quiet) Color.White else PhupColors.OnBadge)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ContactPicker(
    title: String,
    contacts: List<Contact>,
    self: Profile?,
    onSelf: () -> Unit,
    onNewGroup: () -> Unit,
    onScan: () -> Unit,
    startChat: (suspend (String) -> String)?,
    onStarted: (String) -> Unit,
    onDismiss: () -> Unit,
    onPick: (Contact) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Color.White) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        if (startChat != null) UsernameField(startChat, onStarted)
        LazyColumn {
            if (self != null) {
                item(key = "código") { PickerAction(PhupIcons.Code, "Ler QR code", "Abre a conversa com quem mostrar o código", onScan) }
                item(key = "grupo") { PickerAction(PhupIcons.People, "Novo grupo", "Até 50 pessoas", onNewGroup) }
                item(key = "você") {
                    Row(
                        Modifier.fillMaxWidth().clickable(onClick = onSelf).padding(horizontal = 20.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MyAvatar(self, 42)
                        Column {
                            Text("${self.name} (você)", style = MaterialTheme.typography.titleMedium)
                            Text("Recados para você", style = MaterialTheme.typography.bodyMedium, color = PhupColors.Muted)
                        }
                    }
                }
            }
            items(contacts, key = { it.id }) { contact ->
                Row(
                    Modifier.fillMaxWidth().clickable { onPick(contact) }.padding(horizontal = 20.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(contact, 42.dp)
                    Text(contact.name, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

@Composable
private fun PickerAction(icon: ImageVector, title: String, detail: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(42.dp).clip(RoundedCornerShape(14.dp)).background(PhupColors.Soft),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = PhupColors.Accent, modifier = Modifier.size(22.dp))
        }
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = PhupColors.Muted)
        }
    }
}

@Composable
private fun UsernameField(startChat: suspend (String) -> String, onStarted: (String) -> Unit) {
    var username by rememberSaveable { mutableStateOf("") }
    val request = rememberRequest()
    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PhupField(username, { username = it }, "Usuário da pessoa", placeholder = "@usuario", error = request.error)
        PhupButton("Abrir conversa", enabled = username.isNotBlank(), busy = request.busy) {
            request.run { onStarted(startChat(username)) }
        }
    }
}

// Chamadas

@Composable
private fun CallsTab(calls: List<Call>, onCall: (String, Boolean) -> Unit) {
    TabPage(header = { PageTitle("Chamadas") }) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = listPadding()) {
            if (calls.isEmpty()) item { EmptyText("Suas chamadas aparecem aqui. Toque no botão ao lado das abas para ligar para alguém.") }
            itemsIndexed(calls) { index, call ->
                val missed = call.direction == CallDirection.Missed
                val kind = call.direction.label
                CardRow(index, calls.size, margin = if (PhupColors.Flat) 4.dp else 12.dp) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 12.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(chatRowGap),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(call.contact, chatAvatar)
                        Column(Modifier.weight(1f)) {
                            Text(
                                call.contact.name,
                                style = MaterialTheme.typography.titleMedium,
                                color = if (missed) PhupColors.Missed else PhupColors.Ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "$kind, ${call.time}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (missed) PhupColors.Missed else PhupColors.Muted,
                            )
                        }
                        RoundButton(
                            icon = if (call.video) PhupIcons.Video else PhupIcons.Phone,
                            label = "${if (call.video) "Chamada de vídeo com" else "Ligar para"} ${call.contact.name}",
                            onClick = { onCall(call.contact.id, call.video) },
                            background = PhupColors.Soft,
                            tint = PhupColors.Accent,
                        )
                    }
                }
            }
        }
    }
}

// Você

@Composable
fun MyAvatar(me: Profile, size: Int) = Avatar(Contact("eu", me.name, me.avatar, photo = me.photo), size.dp)

@Composable
fun EmptyText(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        color = PhupColors.OnHeaderMuted,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 32.dp),
    )
}

@Composable
private fun YouTab(
    me: Profile,
    scheme: Scheme,
    onAppearance: () -> Unit,
    repository: ChatRepository,
    onBackup: () -> Unit,
    onGuardian: () -> Unit,
    onPrivacy: () -> Unit,
    onMyCode: () -> Unit,
    onBrowsers: () -> Unit,
    onAlerts: () -> Unit,
    onAbout: () -> Unit,
    onLogout: (() -> Unit)?,
    onPhoto: ((ByteArray?) -> Unit)?,
) {
    var changingPhoto by rememberSaveable { mutableStateOf(false) }
    if (onPhoto != null) PortraitSheet(changingPhoto, me.photo != null, onDismiss = { changingPhoto = false }, onPhoto)
    val backup by repository.backup.collectAsStateWithLifecycle()
    val guardian = repository.guardianship?.state?.collectAsStateWithLifecycle()?.value
    val alerts by repository.alertSettings.collectAsStateWithLifecycle()
    val browsers = repository.browsers?.all?.collectAsStateWithLifecycle()?.value
    var leaving by rememberSaveable { mutableStateOf(false) }
    val platform = rememberPlatform()
    TabPage(
        header = {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.clip(CircleShape).clickable(enabled = onPhoto != null, onClickLabel = "Mudar a foto") { changingPhoto = true }) {
                    MyAvatar(me, 60)
                }
                Column {
                    PageTitle(me.name)
                    Text(me.username?.let { "@$it" } ?: "Escrevendo, respondo logo", style = MaterialTheme.typography.bodyLarge, color = PhupColors.OnHeaderMuted)
                }
            }
        },
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(listPadding()).padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.clip(CardShape).background(Color.White).padding(vertical = 4.dp)) {
                if (onPhoto != null) Setting(PhupIcons.Camera, "Foto de perfil") { changingPhoto = true }
                if (me.username != null) Setting(PhupIcons.Code, "Meu QR code", onClick = onMyCode)
                if (browsers != null) Setting(PhupIcons.Computer, "Phup no navegador", if (browsers.any { it.online }) "Aberto" else "", onBrowsers)
                Setting(PhupIcons.Palette, "Aparência", scheme.label, onAppearance)
                if (!repository.demo) Setting(PhupIcons.Storage, "Backup", if (backup.enabled) "Ligado" else "Desligado", onBackup)
                Setting(PhupIcons.Bell, "Notificações", if (alerts.onlyFavorites) "Só favoritos" else "", onAlerts)
                if (guardian?.available == true) Setting(PhupIcons.People, "Idade e guardião", guardian.summary, onGuardian)
                Setting(PhupIcons.Shield, "Privacidade", onClick = onPrivacy)
            }
            Column(Modifier.clip(CardShape).background(Color.White).padding(vertical = 4.dp)) {
                Setting(PhupIcons.Help, "Ajuda") { platform.askForHelp() }
                Setting(PhupIcons.Plus, "Convidar amigos") { platform.inviteFriends(me.username) }
                Setting(PhupIcons.Info, "Sobre o Phup", "Versão ${platform.app.version}", onAbout)
                if (onLogout != null) Setting(PhupIcons.Exit, "Sair") { leaving = true }
            }
        }
    }
    if (leaving && onLogout != null) {
        LogoutDialog(backup.enabled, repository::backupNow, onDismiss = { leaving = false }, onLogout)
    }
}

@Composable
private fun LogoutDialog(hasBackup: Boolean, backupNow: suspend () -> Unit, onDismiss: () -> Unit, onLogout: () -> Unit) {
    val request = rememberRequest()
    val failed = request.error != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sair do Phup?", style = MaterialTheme.typography.titleLarge) },
        text = {
            Text(
                when {
                    failed -> "Não deu para atualizar o backup: ${request.error} Se sair assim, você perde o que chegou depois da última cópia."
                    hasBackup -> "As conversas serão apagadas deste aparelho. Antes, o Phup atualiza o backup, e você pode restaurar as mensagens de texto ao entrar de novo."
                    else -> "Suas conversas ficam só neste aparelho e serão apagadas. Não dá para recuperar depois. Para guardá-las, ligue o backup antes de sair."
                },
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (!hasBackup || failed) {
                        onLogout()
                    } else {
                        request.run {
                            backupNow()
                            onLogout()
                        }
                    }
                },
                enabled = !request.busy,
            ) { Text(if (failed) "Sair mesmo assim" else "Sair e apagar", color = PhupColors.Missed) }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancelar") } },
    )
}

@Composable
fun Setting(icon: ImageVector, title: String, value: String = "", onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = PhupColors.Accent, modifier = Modifier.size(20.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium, color = PhupColors.Muted)
        Icon(PhupIcons.Chevron, contentDescription = null, tint = PhupColors.Muted, modifier = Modifier.size(15.dp))
    }
}
