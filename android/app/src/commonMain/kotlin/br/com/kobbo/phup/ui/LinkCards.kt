package br.com.kobbo.phup.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.kobbo.phup.data.Chat
import br.com.kobbo.phup.data.Content
import br.com.kobbo.phup.data.LinkPreview
import br.com.kobbo.phup.data.LinkPreviews
import br.com.kobbo.phup.data.SearchQuery
import br.com.kobbo.phup.data.SharedLink
import br.com.kobbo.phup.data.StoredStyle
import br.com.kobbo.phup.data.blocksOf
import br.com.kobbo.phup.data.findLinks
import br.com.kobbo.phup.data.sharedLinks
import br.com.kobbo.phup.data.siteOf
import br.com.kobbo.phup.media.rememberPhoto
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** Tempo sem mudar o endereço antes de visitar a página, para não buscar um que ainda está sendo escrito. */
private const val TYPING_PAUSE = 600L
private const val FIRST_LINKS = 3

/** Abre um endereço no navegador ou no app dele. */
@Composable
fun rememberOpenLink(): (String) -> Unit {
    val handler = LocalUriHandler.current
    val platform = rememberPlatform()
    return remember(handler, platform) {
        { url ->
            try {
                handler.openUri(url)
            } catch (_: IllegalArgumentException) {
                platform.toast("Nenhum app para abrir este link")
            }
        }
    }
}

/** O texto de uma mensagem com os destaques e as listas dela. */
@Composable
fun StyledText(content: Content.Text, mine: Boolean, onOptions: (() -> Unit)?, query: SearchQuery? = null) {
    val blocks = remember(content.text, content.styles) { blocksOf(content.text, content.styles) }
    if (content.styles.isEmpty() || blocks.isEmpty()) {
        MessageText(content.text, mine, onOptions, query = query)
        return
    }
    Column {
        blocks.forEachIndexed { index, block ->
            val space = if (index == 0) 0.dp else if (block.apart) 10.dp else if (block.marker != null) 4.dp else 2.dp
            if (block.marker == null) {
                MessageText(block.text, mine, onOptions, Modifier.padding(top = space), query, block.styles)
            } else {
                Row(Modifier.padding(top = space), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        block.marker,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (mine) PhupColors.MineAccent else PhupColors.Accent,
                        // Os números de uma lista ficam alinhados pela direita.
                        textAlign = TextAlign.End,
                        modifier = Modifier.widthIn(min = if (block.marker == "•") 10.dp else 20.dp),
                    )
                    MessageText(block.text, mine, onOptions, Modifier.weight(1f, fill = false), query, block.styles)
                }
            }
        }
    }
}

/** O texto de uma mensagem, com os endereços abrindo ao toque. */
@Composable
fun MessageText(
    text: String,
    mine: Boolean,
    onOptions: (() -> Unit)?,
    modifier: Modifier = Modifier,
    /** O que destacar. */
    query: SearchQuery? = null,
    styles: List<StoredStyle> = emptyList(),
) {
    val links = remember(text) { findLinks(text) }
    val style = MaterialTheme.typography.bodyLarge
    val color = if (mine) PhupColors.OnMine else PhupColors.Ink
    val foundStyle = FoundStyle
    val found = remember(text, query) { query?.highlights(text).orEmpty() }
    if (links.isEmpty()) {
        val shown = remember(text, styles, found, foundStyle) {
            buildAnnotatedString {
                append(text)
                addStyles(styles)
                for (part in found) addStyle(foundStyle, part.first, part.last + 1)
            }
        }
        Text(shown, modifier, style = style, color = color)
        return
    }
    val open = rememberOpenLink()
    val options by rememberUpdatedState(onOptions)
    val haptics = LocalHapticFeedback.current
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val accent = if (mine) PhupColors.MineAccent else PhupColors.Accent
    val shown = remember(text, styles, accent, found, foundStyle) {
        buildAnnotatedString {
            append(text)
            addStyles(styles)
            for (link in links) addStyle(SpanStyle(color = accent, textDecoration = TextDecoration.Underline), link.start, link.end)
            for (part in found) addStyle(foundStyle, part.first, part.last + 1)
        }
    }
    Text(
        shown,
        style = style,
        color = color,
        onTextLayout = { layout = it },
        modifier = modifier
            .semantics {
                customActions = links.map { link ->
                    CustomAccessibilityAction("Abrir ${siteOf(link.url)}") {
                        open(link.url)
                        true
                    }
                }
            }
            // Um link do próprio Compose engoliria o toque longo, que abre as opções da mensagem.
            .pointerInput(links) {
                detectTapGestures(
                    onLongPress = {
                        options?.let {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            it()
                        }
                    },
                ) { at -> layout?.letterAt(at)?.let { letter -> links.find { letter in it.start until it.end } }?.let { open(it.url) } }
            },
    )
}

private fun AnnotatedString.Builder.addStyles(styles: List<StoredStyle>) {
    for (part in styles) {
        val style = when (part.look) {
            StoredStyle.BOLD -> SpanStyle(fontWeight = FontWeight.Bold)
            StoredStyle.ITALIC -> SpanStyle(fontStyle = FontStyle.Italic)
            else -> continue
        }
        addStyle(style, part.start, part.end)
    }
}

/** `null` no espaço vazio depois do fim de uma linha. */
private fun TextLayoutResult.letterAt(at: Offset): Int? {
    val line = getLineForVerticalPosition(at.y)
    if (at.x < getLineLeft(line) || at.x > getLineRight(line)) return null
    // A posição devolvida é a do cursor, que pode ficar depois da letra tocada.
    val cursor = getOffsetForPosition(at)
    return if (cursor > getLineStart(line) && at.x < getHorizontalPosition(cursor, usePrimaryDirection = true)) cursor - 1 else cursor
}

/** A prévia dentro do balão, acima do texto. */
@Composable
fun LinkCard(link: LinkPreview, mine: Boolean, onOptions: (() -> Unit)?) {
    val open = rememberOpenLink()
    val wide = link.picture != null && link.width >= link.height * 1.3f
    Column(
        Modifier
            .padding(bottom = 6.dp)
            .width(250.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (mine) PhupColors.Quote else PhupColors.Note)
            .combinedClickable(
                role = Role.Button, onClickLabel = "Abrir link",
                onLongClickLabel = "Opções", onLongClick = onOptions,
            ) { open(link.url) },
    ) {
        val ink = if (mine) PhupColors.OnMine else PhupColors.OnNote
        if (wide) LinkPicture(link, Modifier.fillMaxWidth().aspectRatio((link.width.toFloat() / link.height.coerceAtLeast(1)).coerceIn(1.3f, 2.2f)))
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (link.picture != null && !wide) LinkPicture(link, Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)))
            Column(Modifier.weight(1f)) {
                Text(link.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (link.description.isNotEmpty()) {
                    Text(link.description, style = MaterialTheme.typography.labelMedium, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                // O endereço de verdade, e não o nome que a página diz ter.
                Text(siteOf(link.url), style = MaterialTheme.typography.labelMedium, color = if (mine) PhupColors.MineMuted else PhupColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun LinkPicture(link: LinkPreview, modifier: Modifier) {
    val image by rememberPhoto(link.picture ?: return, 480)
    Box(modifier.background(PhupColors.Soft)) {
        image?.let { Image(it, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

/** O link do texto que está sendo escrito. */
class DraftLink {
    var preview by mutableStateOf<LinkPreview?>(null)
        internal set

    /** A pessoa tirou a prévia deste link. */
    var dismissed by mutableStateOf(false)
        internal set
}

/** Busca a prévia enquanto a pessoa escreve. Se ela enviar antes, a mensagem espera por ela. */
@Composable
fun rememberDraftLink(previews: LinkPreviews?, text: () -> String): DraftLink {
    val draft = remember { DraftLink() }
    val enabled = previews?.enabled?.collectAsStateWithLifecycle()?.value == true
    LaunchedEffect(previews, enabled) {
        snapshotFlow { if (enabled) findLinks(text()).firstOrNull()?.url else null }.collectLatest { url ->
            draft.preview = null
            draft.dismissed = false
            if (url == null) return@collectLatest
            delay(TYPING_PAUSE)
            draft.preview = previews?.read(url)
        }
    }
    return draft
}

/** A prévia que vai junto, acima do campo de mensagem. */
@Composable
fun LinkBar(link: LinkPreview, onDismiss: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .shadow(3.dp, RoundedCornerShape(16.dp))
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White)
            .padding(start = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LinkThumbnail(link, 40.dp)
        LinkLines(link.title, siteOf(link.url), Modifier.weight(1f).padding(vertical = 7.dp))
        RoundButton(PhupIcons.Close, "Enviar sem a prévia", onDismiss, tint = PhupColors.Muted)
    }
}

@Composable
private fun LinkThumbnail(link: LinkPreview?, size: Dp) {
    val frame = Modifier.size(size).clip(RoundedCornerShape(10.dp))
    if (link?.picture != null) {
        LinkPicture(link, frame)
    } else {
        Box(frame.background(PhupColors.Soft), contentAlignment = Alignment.Center) {
            Icon(PhupIcons.Link, contentDescription = null, tint = PhupColors.Accent, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun LinkLines(title: String, detail: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = PhupColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Um link já mandado, com quem mandou e quando. */
@Composable
fun SharedLinkRow(link: SharedLink, who: String?) {
    val open = rememberOpenLink()
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "Abrir link") { open(link.url) }.padding(horizontal = 20.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LinkThumbnail(link.preview, 48.dp)
        LinkLines(
            link.preview?.title ?: link.url.substringAfter("://"),
            listOfNotNull(siteOf(link.url), who, link.message.day).joinToString(" · "),
            Modifier.weight(1f),
        )
    }
}

/** Os links de um grupo, na página dele. */
@Composable
fun SharedLinks(chat: Chat) {
    val links = remember(chat.messages) { chat.sharedLinks() }
    var shown by rememberSaveable { mutableIntStateOf(FIRST_LINKS) }
    if (links.isEmpty()) return
    Column {
        SectionTitle(if (links.size == 1) "1 link" else "${links.size} links")
        Column(Modifier.clip(CardShape).background(PhupColors.Card).padding(vertical = 4.dp)) {
            links.take(shown).forEach { SharedLinkRow(it, if (it.message.mine) "Você" else it.message.author?.substringBefore(' ')) }
            if (links.size > shown) TextButton({ shown += 20 }, Modifier.align(Alignment.CenterHorizontally)) { Text("Ver mais links") }
        }
    }
}
