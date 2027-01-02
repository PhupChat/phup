package br.com.kobbo.phup.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.kobbo.phup.data.ChatRepository
import br.com.kobbo.phup.data.Content
import br.com.kobbo.phup.data.MAX_SPOTS
import br.com.kobbo.phup.data.MAX_SPOT_NAME
import br.com.kobbo.phup.data.MAX_WATCHED_SPOTS
import br.com.kobbo.phup.data.Place
import br.com.kobbo.phup.data.SPOT_SIZES
import br.com.kobbo.phup.data.Spot
import br.com.kobbo.phup.data.SpotTeller
import br.com.kobbo.phup.data.clockTime
import br.com.kobbo.phup.data.localTime
import br.com.kobbo.phup.data.shortDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** A permissão de perceber chegadas e saídas com o app fechado. */
interface PassAccess {
    val ready: Boolean

    /** Como o sistema chama a escolha certa na tela dele. */
    val choice: String

    /** Pergunta ou, se o sistema não pergunta mais, abre as permissões do app. */
    fun ask()
}

/** [onAnswer] avisa que a permissão pode ter mudado. */
@Composable
expect fun rememberPassAccess(onAnswer: () -> Unit): PassAccess

/** Os lugares de um grupo. Cada pessoa decide, em cada um, se avisa. */
@Composable
fun SpotsScreen(repository: ChatRepository, chatId: String, onBack: () -> Unit, onNew: () -> Unit) {
    val chats by repository.chats.collectAsStateWithLifecycle()
    val platform = rememberPlatform()
    var checks by remember { mutableIntStateOf(0) }
    val access = rememberPassAccess { checks++ }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { checks++ } // a pessoa pode voltar das configurações
    val ready = remember(checks) { access.ready }
    var explaining by rememberSaveable { mutableStateOf(false) }
    // O lugar em que a pessoa quis avisar, à espera da permissão.
    var wanted by rememberSaveable { mutableStateOf<String?>(null) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }

    fun tell(id: String, on: Boolean) {
        if (!repository.tellSpot(chatId, id, on)) platform.toast("Você já avisa em $MAX_WATCHED_SPOTS lugares. Desligue um deles antes.", long = true)
    }
    LaunchedEffect(ready, wanted) {
        val id = wanted ?: return@LaunchedEffect
        if (!ready) return@LaunchedEffect
        wanted = null
        tell(id, on = true)
    }

    val chat = chats.find { it.contact.id == chatId } ?: return
    val spots = chat.group?.takeIf { !it.left }?.spots ?: return

    GroupPage("Lugares", onBack) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 12.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Hint("O grupo é avisado quando alguém chega a um destes lugares ou sai dele. Cada pessoa escolhe em quais avisa, e ninguém avisa sem ligar.")
            if (!ready && spots.any { it.telling }) {
                AlertsCard {
                    Text(
                        "O Phup não está conseguindo perceber as suas chegadas e saídas. Nas permissões do app, escolha “${access.choice}” e a localização precisa.",
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    ActionRow(PhupIcons.Pin, "Permitir") { explaining = true }
                }
            }
            spots.forEach { spot ->
                SpotCard(spot, onRemove = { removing = spot.id }) { on ->
                    if (on && !ready) {
                        wanted = spot.id
                        explaining = true
                    } else {
                        tell(spot.id, on)
                    }
                }
            }
            if (spots.size < MAX_SPOTS) {
                AlertsCard { ActionRow(PhupIcons.Plus, "Adicionar lugar", onClick = onNew) }
            }
            Hint("Os lugares e os avisos vão cifrados: só o grupo os vê. O caminho que você faz não sai do celular.")
        }
    }

    if (explaining) {
        PassDialog(
            chat.contact.name, access.choice,
            onDismiss = {
                explaining = false
                wanted = null
            },
        ) {
            explaining = false
            access.ask()
        }
    }
    spots.find { it.id == removing }?.let { spot ->
        ConfirmDialog(
            title = "Tirar ${spot.name}?",
            text = "O lugar some para todo o grupo, e ninguém mais avisa quando chegar ou sair dele.",
            action = "Tirar",
            onDismiss = { removing = null },
        ) { repository.removeSpot(chatId, spot.id) }
    }
}

/** O Google exige esta explicação antes da pergunta do sistema, com estas palavras: localização, para quê e com o app fechado. */
@Composable
private fun PassDialog(group: String, choice: String, onDismiss: () -> Unit, onAgree: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Avisar quando você chegar e sair", style = MaterialTheme.typography.titleLarge) },
        text = {
            Text(
                "O Phup coleta dados de localização para avisar $group quando você chegar aos lugares que escolher ou sair deles, " +
                    "mesmo com o app fechado ou sem uso.\n\n" +
                    "O grupo vê em qual destes lugares você está, e a hora em que chegou ou saiu. Você pode desligar quando quiser.\n\n" +
                    "Nas próximas telas, permita a localização precisa e escolha “$choice”.",
            )
        },
        confirmButton = { TextButton(onAgree) { Text("Continuar") } },
        dismissButton = { TextButton(onDismiss) { Text("Agora não") } },
    )
}

@Composable
private fun SpotCard(spot: Spot, onRemove: () -> Unit, onTell: (Boolean) -> Unit) {
    AlertsCard {
        MapPicture(spot.place, person = null, Modifier.padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth().height(110.dp).clip(RoundedCornerShape(14.dp)))
        Row(Modifier.padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(spot.name, style = MaterialTheme.typography.titleMedium)
                val lines = if (spot.tellers.isEmpty()) listOf("Ninguém avisa aqui ainda") else spot.tellers.map { it.line() }
                lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = PhupColors.Muted) }
            }
            if (spot.canRemove) RoundButton(PhupIcons.Trash, "Tirar ${spot.name}", onRemove, tint = PhupColors.Muted)
        }
        SwitchRow(PhupIcons.Bell, "Avisar quando eu chegar ou sair", null, spot.telling, onTell)
    }
}

@Composable
private fun SpotTeller.line(): String {
    val last = last ?: return if (isMe) "Você avisa" else "$name avisa"
    val date = localTime(last.at).date
    if (last.already && last.arrived) return if (isMe) "Você está aqui" else "$name está aqui"
    val day = if (date == localTime(rememberNow()).date) "" else "em ${date.shortDate()} "
    return "$name ${if (last.arrived) "chegou" else "saiu"} ${day}às ${clockTime(last.at)}"
}

/** Onde o mapa abre se não há nada melhor: o Brasil inteiro. */
internal val Brazil = Place(-14.2, -51.9)

/** Arrasta o mapa até o lugar ficar no meio do círculo. */
@Composable
fun NewSpotScreen(repository: ChatRepository, chatId: String, onBack: () -> Unit) {
    val chats by repository.chats.collectAsStateWithLifecycle()
    val chat = chats.find { it.contact.id == chatId && it.group?.left == false } ?: return
    var checks by remember { mutableIntStateOf(0) }
    val locator = rememberLocationAccess { checks++ }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { checks++ }
    val allowed = remember(checks) { locator.allowed && locator.enabled }
    var name by rememberSaveable { mutableStateOf("") }
    var radius by rememberSaveable { mutableIntStateOf(SPOT_SIZES[1]) }
    var map by remember { mutableStateOf<MapControl?>(null) }
    var frame by remember { mutableIntStateOf(0) }
    var searching by remember { mutableStateOf(true) }
    // Um lugar do qual já se falou na conversa é um bom começo.
    val start = remember { chat.messages.firstNotNullOfOrNull { (it.content as? Content.Location)?.place } }

    LaunchedEffect(map, allowed, searching) {
        val ready = map ?: return@LaunchedEffect
        if (!searching) return@LaunchedEffect
        val here = if (allowed) withTimeoutOrNull(10_000) { locator.updates(2_000).first() } else null
        if (here != null) ready.show(here, 16.0) else if (start == null) ready.show(Brazil, 3.5)
        searching = false
    }

    Box(Modifier.fillMaxSize().background(PhupColors.Note)) {
        MapCanvas(start ?: Brazil, onMove = { frame++ }, onDrag = { searching = false }) { map = it }
        map?.let { ready ->
            // O meio e a borda do lugar, medidos no próprio mapa para o círculo ter o tamanho certo em qualquer zoom.
            val (point, edge) = remember(frame, radius) {
                val center = ready.center
                val north = center.copy(latitude = (center.latitude + radius / 111_320.0).coerceAtMost(90.0))
                ready.point(center) to ready.point(north)
            }
            val color = PhupColors.Accent
            Canvas(Modifier.fillMaxSize()) {
                val size = (point - edge).getDistance()
                drawCircle(color.copy(alpha = 0.18f), size, point)
                drawCircle(color, size, point, style = Stroke(2.dp.toPx()))
                drawCircle(Color.White, 7.dp.toPx(), point)
                drawCircle(color, 5.dp.toPx(), point)
            }
        }
        RoundButton(
            PhupIcons.Back, "Voltar", onBack,
            Modifier.statusBarsPadding().padding(10.dp).shadow(4.dp, CircleShape), background = Color.White, tint = PhupColors.Accent,
        )
        Column(
            Modifier.align(Alignment.BottomCenter).imePadding().navigationBarsPadding().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                Text(
                    MAP_CREDIT.orEmpty(),
                    if (MAP_CREDIT == null) Modifier else Modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.8f)).padding(horizontal = 8.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = PhupColors.Ink,
                )
                RoundButton(
                    PhupIcons.Target, "Ir para onde estou",
                    {
                        when {
                            allowed -> searching = true
                            !locator.allowed -> locator.ask()
                            else -> locator.turnOn()
                        }
                    },
                    Modifier.shadow(4.dp, CircleShape), background = Color.White, tint = PhupColors.Accent,
                )
            }
            Column(
                Modifier.fillMaxWidth().shadow(6.dp, RoundedCornerShape(20.dp)).background(Color.White, RoundedCornerShape(20.dp)).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Arraste o mapa até o lugar ficar dentro do círculo.", style = MaterialTheme.typography.bodyMedium, color = PhupColors.Muted)
                PhupField(name, { name = it.take(MAX_SPOT_NAME) }, "Nome do lugar", placeholder = "Casa, escola, trabalho…", capitalization = KeyboardCapitalization.Sentences)
                Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SPOT_SIZES.forEach { size ->
                        val chosen = size == radius
                        Box(
                            Modifier.weight(1f).clip(CircleShape).background(if (chosen) PhupColors.Accent else PhupColors.Soft)
                                .selectable(chosen, role = Role.RadioButton) { radius = size }.padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) { Text("$size m", style = MaterialTheme.typography.labelLarge, color = if (chosen) Color.White else PhupColors.Accent) }
                    }
                }
                PhupButton("Salvar lugar", enabled = name.isNotBlank() && map != null, busy = false) {
                    map?.let { repository.addSpot(chatId, name, it.center, radius) }
                    onBack()
                }
            }
        }
    }
}
