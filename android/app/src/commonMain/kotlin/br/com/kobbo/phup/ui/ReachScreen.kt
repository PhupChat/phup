package br.com.kobbo.phup.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import br.com.kobbo.phup.data.ChatRepository
import br.com.kobbo.phup.data.Delivery
import br.com.kobbo.phup.data.Reach
import br.com.kobbo.phup.data.clockTime
import br.com.kobbo.phup.data.localTime
import br.com.kobbo.phup.data.nowMillis
import br.com.kobbo.phup.data.shortDate
import kotlinx.coroutines.delay
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.minus
import kotlinx.io.IOException

/** Em um grupo, o servidor só avisa quando a última pessoa lê: com a tela aberta, ela pergunta de novo. */
private const val REFRESH = 10_000L

/** "Hoje às 12:02", "Ontem às 18:00" ou "05/09 às 09:30". */
private fun reachedAt(at: Long): String {
    val date = localTime(at).date
    val today = localTime(nowMillis()).date
    val day = when (date) {
        today -> "Hoje"
        today.minus(1, DateTimeUnit.DAY) -> "Ontem"
        else -> date.shortDate()
    }
    return "$day às ${clockTime(at)}"
}

/** A quem uma mensagem minha chegou, quem a leu e quando. */
@Composable
fun ReachScreen(repository: ChatRepository, chatId: String, messageId: String, onBack: () -> Unit) {
    val chats by repository.chats.collectAsStateWithLifecycle()
    val shows by repository.readReceipts.collectAsStateWithLifecycle()
    val chat = chats.find { it.contact.id == chatId } ?: return
    val message = chat.messages.find { it.id == messageId } ?: return
    var people by remember { mutableStateOf<List<Reach>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(message.delivery, shows) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                try {
                    people = repository.reach(chatId, messageId)
                    problem = null
                } catch (_: IOException) {
                    problem = "Sem conexão. Confira a internet para ver quem recebeu."
                }
                delay(REFRESH)
            }
        }
    }
    GroupPage("Dados da mensagem", onBack) {
        Column(
            Modifier.fillMaxSize().background(PhupColors.ChatBackground).verticalScroll(rememberScrollState()).navigationBarsPadding().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StillBubble(message, chat.contact) { repository.stopSharing(chatId) }
            val all = people
            when {
                all == null -> Note(problem ?: "Carregando...")
                chat.group == null -> all.firstOrNull()?.let { person ->
                    if (shows) Moment("Lida", Delivery.Read, person.delivery == Delivery.Read, person.readAt)
                    Moment("Entregue", Delivery.Delivered, person.delivery >= Delivery.Delivered, person.deliveredAt)
                }
                else -> {
                    People("Lida por", Delivery.Read, all) { it.readAt }
                    People("Entregue a", Delivery.Delivered, all) { it.deliveredAt }
                    People("Ainda não chegou a", Delivery.Sent, all) { null }
                }
            }
            if (all != null) {
                problem?.let { Note(it) }
                Note(
                    if (shows) {
                        "Quem desligou a confirmação de leitura aparece só como entregue."
                    } else {
                        "Você desligou a confirmação de leitura, então não vê quem leu. Para mudar, abra Você > Privacidade."
                    },
                )
            }
        }
    }
}

@Composable
private fun Note(text: String) = Text(
    text,
    style = MaterialTheme.typography.bodyMedium,
    color = PhupColors.Muted,
    modifier = Modifier.padding(horizontal = 8.dp),
)

@Composable
private fun CardTitle(title: String, delivery: Delivery, detail: String? = null) = Row(
    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
    horizontalArrangement = Arrangement.spacedBy(10.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = PhupColors.Muted)
    }
    Ticks(delivery, read = PhupColors.Accent, delivered = PhupColors.Muted)
}

/** Em uma conversa a dois: se já aconteceu e quando. */
@Composable
private fun Moment(title: String, delivery: Delivery, done: Boolean, at: Long?) = Column(Modifier.clip(CardShape).background(PhupColors.Card)) {
    CardTitle(title, delivery, if (!done) "Ainda não" else if (at != null) reachedAt(at) else "Sem o horário")
}

/** Cada pessoa aparece só no ponto mais adiantado a que chegou. */
@Composable
private fun People(title: String, delivery: Delivery, all: List<Reach>, time: (Reach) -> Long?) {
    val people = all.filter { it.delivery == delivery }.sortedWith(compareBy({ time(it) ?: Long.MAX_VALUE }, { it.contact.name.lowercase() }))
    if (people.isEmpty()) return
    Column(Modifier.fillMaxWidth().clip(CardShape).background(PhupColors.Card).padding(bottom = 6.dp)) {
        CardTitle(title, delivery)
        people.forEach { person ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(person.contact, 40.dp)
                Column(Modifier.weight(1f)) {
                    Text(person.contact.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    time(person)?.let { Text(reachedAt(it), style = MaterialTheme.typography.bodyMedium, color = PhupColors.Muted) }
                }
            }
        }
    }
}
