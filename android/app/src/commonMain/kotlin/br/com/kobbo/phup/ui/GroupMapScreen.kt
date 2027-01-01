package br.com.kobbo.phup.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.kobbo.phup.data.ChatRepository
import br.com.kobbo.phup.data.Contact
import br.com.kobbo.phup.data.Content
import br.com.kobbo.phup.data.GroupMember
import br.com.kobbo.phup.data.MAX_SPOTS
import br.com.kobbo.phup.data.Place
import br.com.kobbo.phup.data.Spot
import br.com.kobbo.phup.data.Whereabouts
import br.com.kobbo.phup.data.cluster
import br.com.kobbo.phup.data.fit
import br.com.kobbo.phup.data.since
import br.com.kobbo.phup.data.status
import br.com.kobbo.phup.data.whereabouts
import kotlin.math.roundToInt

/** Um ponto do mapa: um lugar do grupo, com quem está nele, ou alguém que mostra onde está em tempo real. */
private class MapPoint(val id: String, val place: Place, val spot: Spot?, val people: List<Whereabouts>)

// O espaço que as fotos, o balão e o botão de voltar tomam acima de um lugar, e o que sobra embaixo, em dp.
private const val TOP = 250.0
private const val BOTTOM = 40.0

private fun GroupMember.asContact() = Contact(id, name, avatar = null, photo = photo)
private val GroupMember.shownName get() = if (isMe) "Você" else name

/** Os lugares do grupo em um mapa, com a foto de quem está em cada um. */
@Composable
fun GroupMapScreen(repository: ChatRepository, chatId: String, onBack: () -> Unit, onSpots: () -> Unit, onNew: () -> Unit) {
    val chats by repository.chats.collectAsStateWithLifecycle()
    val now = rememberNow()
    val chat = chats.find { it.contact.id == chatId } ?: return
    val group = chat.group?.takeIf { !it.left } ?: return

    val everyone = remember(group) { group.whereabouts() }
    // Quem mostra a localização em tempo real aparece onde está, e não no lugar.
    val live = chat.messages.mapNotNull { message ->
        val location = (message.content as? Content.Location)?.takeIf { it.shared && it.isLive(now) } ?: return@mapNotNull null
        val person = everyone.find { if (message.mine) it.member.isMe else it.member.id == message.authorId } ?: return@mapNotNull null
        person.member.id to location.place
    }.toMap()
    val points = group.spots.map { spot -> MapPoint(spot.id, spot.place, spot, everyone.filter { it.here && it.spot?.id == spot.id && it.member.id !in live }) } +
        everyone.filter { it.member.id in live }.map { MapPoint(it.member.id, live.getValue(it.member.id), spot = null, listOf(it)) }

    val latest = points.filter { point -> point.people.isNotEmpty() }.maxByOrNull { point -> point.people.maxOf { it.last?.at ?: 0 } }?.id
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val shown = selected?.takeIf { id -> points.any { it.id == id } } ?: latest
    var map by remember { mutableStateOf<MapControl?>(null) }
    var frame by remember { mutableIntStateOf(0) }
    /** O mapa mostra todos, até a pessoa mexer nele. */
    var whole by remember { mutableStateOf(true) }

    fun goTo(point: MapPoint) {
        selected = point.id
        whole = false
        map?.let { it.show(point.place, maxOf(it.zoom, 15.0)) }
    }

    Column(Modifier.fillMaxSize().background(Color.White)) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clipToBounds().background(PhupColors.Note)) {
            val width = maxWidth.value.toDouble()
            val height = maxHeight.value.toDouble()
            val places = points.map { it.place }
            LaunchedEffect(map, places, whole, width, height) {
                val ready = map ?: return@LaunchedEffect
                // As fotos ficam acima do ponto, e por isso sobra mais espaço em cima.
                if (whole) fit(places, width - 150, (height - TOP - BOTTOM).coerceAtLeast(60.0), lower = (TOP - BOTTOM) / 2)?.let { (center, zoom) -> ready.show(center, zoom) } ?: ready.show(Brazil, 3.5)
            }
            MapCanvas(places.firstOrNull() ?: Brazil, onMove = { frame++ }, onDrag = { whole = false }) { map = it }
            map?.let { ready ->
                val reach = with(LocalDensity.current) { 64.dp.toPx() }
                val spots = remember(frame, places) { places.map { ready.point(it) } }
                cluster(spots.map { it.x to it.y }, reach).forEach { indexes ->
                    val together = indexes.map { points[it] }
                    val open = together.any { it.id == shown }
                    // O balão e a ponta seguem o lugar escolhido, se ele está entre os que se juntaram.
                    val anchor = indexes.find { points[it].id == shown } ?: indexes.first()
                    val lift = with(LocalDensity.current) { 15.dp.roundToPx() }
                    key(points[indexes.first()].id) {
                        var size by remember { mutableStateOf(IntSize.Zero) }
                        GroupMarker(
                            together, open, now,
                            Modifier
                                .zIndex(if (open) 1f else 0f)
                                .offset { IntOffset(spots[anchor].x.roundToInt() - size.width / 2, spots[anchor].y.roundToInt() - size.height + lift) }
                                .onSizeChanged { size = it }
                                .clickable(interactionSource = null, indication = null, onClickLabel = "Aproximar") { goTo(points[anchor]) },
                        )
                    }
                }
            }
            RoundButton(
                PhupIcons.Back, "Voltar", onBack,
                Modifier.zIndex(2f).statusBarsPadding().padding(10.dp).shadow(4.dp, CircleShape), background = Color.White, tint = PhupColors.Accent,
            )
            Row(
                Modifier.zIndex(2f).align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    MAP_CREDIT.orEmpty(),
                    if (MAP_CREDIT == null) Modifier else Modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.8f)).padding(horizontal = 8.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = PhupColors.Ink,
                )
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!whole && points.isNotEmpty()) {
                        RoundButton(PhupIcons.Target, "Ver todos", { whole = true }, Modifier.shadow(4.dp, CircleShape), background = Color.White, tint = PhupColors.Accent)
                    }
                    if (group.spots.size < MAX_SPOTS) {
                        RoundButton(PhupIcons.Plus, "Adicionar lugar", onNew, Modifier.shadow(4.dp, CircleShape), background = Color.White, tint = PhupColors.Accent)
                    }
                }
            }
        }
        Column(
            Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState()).navigationBarsPadding().padding(vertical = 10.dp),
        ) {
            Text(
                chat.contact.name, Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (group.spots.isEmpty()) {
                Text(
                    "Adicione lugares como casa, escola e trabalho, para ver aqui quem está em cada um.",
                    Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodyMedium, color = PhupColors.Muted,
                )
            } else {
                // Primeiro quem aparece no mapa, depois quem saiu de algum lugar.
                everyone.sortedWith(compareByDescending<Whereabouts> { it.member.id in live || it.here }.thenByDescending { it.last?.at ?: 0 }).forEach { person ->
                    val point = points.find { point -> point.people.any { it.member.id == person.member.id } }
                    PersonRow(person, if (person.member.id in live) "Em tempo real" else person.status(now), point?.let { { goTo(it) } })
                }
            }
            val silent = everyone.none { it.member.isMe && it.tells }
            ActionRow(
                PhupIcons.Bell,
                if (group.spots.isEmpty()) "Lugares do grupo" else if (silent) "Aparecer aqui e avisar o grupo" else "Lugares e avisos",
                onClick = onSpots,
            )
        }
    }
}

@Composable
private fun PersonRow(person: Whereabouts, status: String, onClick: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick)).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(person.member.asContact(), 42.dp)
        Column(Modifier.weight(1f)) {
            Text(person.member.shownName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(status, style = MaterialTheme.typography.bodyMedium, color = PhupColors.Muted)
        }
    }
}

private const val FACES = 4

/** As fotos de quem está ali, sobre o ícone do lugar. A ponta de baixo é que marca o ponto. */
@Composable
private fun GroupMarker(points: List<MapPoint>, open: Boolean, now: Long, modifier: Modifier) {
    val people = points.flatMap { it.people }
    val spots = points.mapNotNull { it.spot }
    Column(modifier.testTag("no mapa: " + (spots.map { it.name } + people.map { it.member.shownName }).joinToString()), horizontalAlignment = Alignment.CenterHorizontally) {
        if (open || people.isEmpty()) Bubble(points, people, now)
        if (people.isNotEmpty()) {
            val faces = if (people.size > FACES) people.take(FACES - 1) else people
            Column(verticalArrangement = Arrangement.spacedBy((-8).dp), horizontalAlignment = Alignment.CenterHorizontally) {
                val cells: List<Whereabouts?> = faces + if (people.size > FACES) listOf(null) else emptyList()
                cells.chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
                        row.forEach { person ->
                            Box(Modifier.shadow(3.dp, CircleShape).background(Color.White, CircleShape).padding(3.dp)) {
                                if (person != null) {
                                    Avatar(person.member.asContact(), 50.dp)
                                } else {
                                    Box(Modifier.size(50.dp).clip(CircleShape).background(PhupColors.Soft), contentAlignment = Alignment.Center) {
                                        Text("+${people.size - faces.size}", style = MaterialTheme.typography.titleMedium, color = PhupColors.Accent)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        Box(
            Modifier.offset(y = if (people.isEmpty()) 0.dp else (-4).dp).shadow(3.dp, CircleShape).background(Color.White, CircleShape).padding(5.dp),
        ) { Icon(spots.firstOrNull()?.icon ?: PhupIcons.Target, contentDescription = null, tint = PhupColors.Accent, modifier = Modifier.size(20.dp)) }
    }
}

private val Spot.icon get() = if (name.split(' ').any { it.equals("casa", ignoreCase = true) }) PhupIcons.House else PhupIcons.Pin

@Composable
private fun Bubble(points: List<MapPoint>, people: List<Whereabouts>, now: Long) {
    val title = points.mapNotNull { it.spot?.name }.joinToString().ifEmpty { people.joinToString { it.member.shownName } }
    // De quem chegou por último, como notícia. Quem já estava lá ao ligar o aviso não chegou.
    val news = people.filter { it.here && it.last?.already == false }.maxByOrNull { it.last!!.at }
    val detail = when {
        points.all { it.spot == null } -> "Em tempo real"
        news != null -> "${news.member.shownName} chegou ${since(news.last!!.at, now)}"
        else -> null
    }
    Column(
        Modifier.padding(bottom = 4.dp).widthIn(max = 200.dp).shadow(4.dp, RoundedCornerShape(12.dp)).background(Color.White, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = PhupColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = PhupColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
