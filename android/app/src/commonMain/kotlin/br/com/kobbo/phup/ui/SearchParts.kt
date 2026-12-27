package br.com.kobbo.phup.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import br.com.kobbo.phup.data.Chat
import br.com.kobbo.phup.data.Found
import br.com.kobbo.phup.data.Message
import br.com.kobbo.phup.data.SearchQuery
import br.com.kobbo.phup.data.search
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Tempo sem escrever antes de percorrer o histórico. */
private const val TYPING_PAUSE = 150L

@Composable
fun SearchField(query: String, hint: String, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    BasicTextField(
        value = query,
        onValueChange = { onChange(it.take(100)) },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = if (PhupColors.DarkHeader) Color.White else PhupColors.Ink),
        cursorBrush = SolidColor(PhupColors.HeaderIcon),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions { keyboard?.hide() },
        modifier = modifier.fillMaxWidth().semantics { contentDescription = hint },
    ) { field ->
        Row(
            Modifier.heightIn(min = 40.dp).clip(CircleShape).background(PhupColors.Field).padding(start = 13.dp, end = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(PhupIcons.Search, contentDescription = null, tint = PhupColors.OnHeaderMuted, modifier = Modifier.size(18.dp))
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyLarge, color = PhupColors.OnHeaderMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                field()
            }
            if (query.isNotEmpty()) RoundButton(PhupIcons.Close, "Limpar busca", { onChange("") }, size = 32.dp, tint = PhupColors.OnHeaderMuted)
        }
    }
}

private fun AnnotatedString.Builder.mark(text: String, query: SearchQuery, style: SpanStyle) {
    val start = length
    append(text)
    for (part in query.highlights(text)) addStyle(style, start + part.first, start + part.last + 1)
}

/** O fundo do que foi encontrado dentro de um balão. */
val FoundStyle @Composable get() = SpanStyle(color = PhupColors.OnBadge, background = PhupColors.Badge)

// Em todas as conversas

/** O que foi encontrado, e para qual busca: enquanto a pessoa escreve, o resultado ainda é o anterior. */
class SearchResult(val query: SearchQuery, val found: List<Found>)

@Composable
fun rememberSearch(chats: List<Chat>, query: SearchQuery): SearchResult {
    val latest by rememberUpdatedState(chats)
    return produceState(SearchResult(SearchQuery.of(""), emptyList()), query) {
        if (!query.isEmpty) delay(TYPING_PAUSE)
        snapshotFlow { latest }.collect { all ->
            value = SearchResult(query, withContext(Dispatchers.Default) { all.search(query) })
        }
    }.value
}

@Composable
fun FoundRow(found: Found, query: SearchQuery, onClick: () -> Unit) {
    val message = found.message
    val contact = found.chat.contact
    val who = when {
        contact.isSelf -> null
        message.mine -> "Você"
        else -> message.author?.substringBefore(' ')
    }
    val style = SpanStyle(color = PhupColors.Accent, fontWeight = FontWeight.Bold)
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "Ver na conversa", onClick = onClick).padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(contact, 42.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(contact.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (message.day == "Hoje") message.time else message.day, style = MaterialTheme.typography.labelMedium, color = PhupColors.Muted)
            }
            Text(
                remember(message, query, who, style) {
                    buildAnnotatedString {
                        if (who != null) append("$who: ")
                        mark(query.excerpt(message), query, style)
                    }
                },
                style = MaterialTheme.typography.bodyMedium,
                color = PhupColors.Muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// Dentro de uma conversa

class ChatSearch(text: String? = null) {
    /** `null` com a busca fechada. */
    var text by mutableStateOf(text)

    /** Ids do que foi encontrado, da mais nova para a mais antiga. `null` enquanto não há resposta. */
    var matches by mutableStateOf<List<String>?>(null)
        internal set

    /** A mensagem em destaque. */
    var current by mutableStateOf<String?>(null)
        internal set

    val open get() = text != null
    val position get() = matches?.indexOf(current) ?: -1

    fun move(by: Int) {
        matches?.getOrNull(position + by)?.let { current = it }
    }

    fun close() {
        text = null
        matches = null
        current = null
    }
}

/** [messages] vem da mais nova para a mais antiga. */
@Composable
fun rememberChatSearch(messages: List<Message>): ChatSearch {
    val search = rememberSaveable(saver = Saver<ChatSearch, String>({ it.text }, { ChatSearch(it) })) { ChatSearch() }
    val latest by rememberUpdatedState(messages)
    val query = search.query
    LaunchedEffect(query) {
        if (query.isEmpty) {
            search.matches = null
            search.current = null
            return@LaunchedEffect
        }
        delay(TYPING_PAUSE)
        snapshotFlow { latest }.collect { all ->
            val matches = withContext(Dispatchers.Default) { all.filter(query::matches).map { it.id } }
            search.matches = matches
            if (search.current !in matches) search.current = matches.firstOrNull()
        }
    }
    return search
}

val ChatSearch.query @Composable get() = remember(text) { SearchQuery.of(text.orEmpty()) }

/** Fica no lugar do nome da pessoa enquanto a busca está aberta. */
@Composable
fun ChatSearchField(search: ChatSearch, modifier: Modifier = Modifier) {
    val field = remember { FocusRequester() }
    LaunchedEffect(Unit) { field.requestFocus() }
    Row(
        modifier.fillMaxWidth().statusBarsPadding().padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundButton(PhupIcons.Back, "Fechar busca", search::close)
        SearchField(search.text.orEmpty(), "Buscar nesta conversa", Modifier.weight(1f).focusRequester(field)) { search.text = it }
    }
}

/** Fica no lugar do campo de mensagem: quantas são e os botões para ir de uma a outra. */
@Composable
fun ChatSearchBar(search: ChatSearch, modifier: Modifier = Modifier) {
    val matches = search.matches
    val position = search.position
    Box(modifier.fillMaxWidth().navigationBarsPadding().padding(10.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .shadow(3.dp, RoundedCornerShape(24.dp))
                .clip(RoundedCornerShape(24.dp))
                .background(Color.White)
                .heightIn(min = 48.dp)
                .padding(start = 18.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                when {
                    matches == null -> "Escreva o que você procura"
                    matches.isEmpty() -> "Nenhuma mensagem encontrada"
                    else -> "${position + 1} de ${matches.size}"
                },
                style = MaterialTheme.typography.bodyLarge,
                color = PhupColors.Muted,
                modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (!matches.isNullOrEmpty()) {
                val faint = PhupColors.Muted.copy(alpha = 0.4f)
                RoundButton(PhupIcons.Up, "Mensagem anterior", { search.move(1) }, tint = if (position < matches.lastIndex) PhupColors.Accent else faint)
                RoundButton(PhupIcons.Down, "Próxima mensagem", { search.move(-1) }, tint = if (position > 0) PhupColors.Accent else faint)
            }
        }
    }
}
