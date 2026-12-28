package br.com.kobbo.phup.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import br.com.kobbo.phup.data.AgentDto
import br.com.kobbo.phup.data.AgentStatusDto
import br.com.kobbo.phup.data.ApiException
import br.com.kobbo.phup.data.ChatRepository
import br.com.kobbo.phup.data.Contact
import br.com.kobbo.phup.data.GroupMember
import kotlinx.io.IOException

private val Ticket = Regex("phup://agenda/([0-9a-f]{64})/?")

/** O bilhete da página que liga o Google Agenda, ou `null` se o endereço é outro. */
fun calendarTicketIn(address: String): String? = Ticket.matchEntire(address.trim())?.groupValues?.get(1)

/** O que a pessoa precisa saber antes de colocar um agente. */
const val AGENT_NOTICE = "O agente lê tudo o que for escrito no grupo depois que ele entrar, mesmo quando ninguém o chama. " +
    "Para isso, as mensagens passam pelo servidor do Phup e pela Vultr, empresa que roda a IA. Conte ao grupo. " +
    "Quem administra pode tirá-lo quando quiser."

/** Os agentes prontos. Vazio enquanto não chegam, ou se o servidor não os oferece. */
@Composable
fun rememberAgents(repository: ChatRepository): List<AgentDto> {
    val agents by produceState(emptyList<AgentDto>(), repository) {
        if (repository.demo) return@produceState
        try {
            value = repository.agents()
        } catch (_: ApiException) {
            // Sem a lista, a opção não aparece.
        } catch (_: IOException) {
        }
    }
    return agents
}

@Composable
fun AgentChoices(agents: List<AgentDto>, chosen: String?, onChoose: (String?) -> Unit) {
    Column(Modifier.clip(CardShape).background(Color.White).padding(vertical = 4.dp)) {
        agents.forEach { agent ->
            PersonChoice(Contact(agent.kind, agent.name, avatar = null), agent.kind == chosen, detail = agent.description) {
                onChoose(agent.kind.takeIf { _ -> it })
            }
        }
        if (chosen != null) {
            Text(
                AGENT_NOTICE,
                style = MaterialTheme.typography.bodyMedium,
                color = PhupColors.Muted,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
fun AddAgentScreen(repository: ChatRepository, chatId: String, onBack: () -> Unit) {
    val agents = rememberAgents(repository)
    val request = rememberRequest()
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    GroupPage("Agente de IA", onBack) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Um agente participa da conversa, lembra do que foi combinado e avisa por conta própria. Cada grupo pode ter um.",
                style = MaterialTheme.typography.bodyMedium,
                color = PhupColors.OnHeaderMuted,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            if (agents.isNotEmpty()) {
                AgentChoices(agents, chosen) {
                    request.clearError()
                    chosen = it
                }
            }
        }
        Column(
            Modifier.background(Color.White, SheetShape).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            request.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = PhupColors.Missed) }
            PhupButton("Colocar no grupo", enabled = chosen != null, busy = request.busy) {
                val kind = chosen ?: return@PhupButton
                request.run {
                    repository.addAgent(chatId, kind)
                    onBack()
                }
            }
        }
    }
}

/** O que um agente faz e as agendas que ele lê. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentSheet(repository: ChatRepository, chatId: String, agent: GroupMember, myId: String?, canManage: Boolean, onDismiss: () -> Unit) {
    val request = rememberRequest()
    val browser = LocalUriHandler.current
    var status by remember { mutableStateOf<AgentStatusDto?>(null) }
    var removing by rememberSaveable { mutableStateOf(false) }
    var connecting by rememberSaveable { mutableStateOf(false) }
    // Também ao voltar do navegador, onde a agenda é ligada.
    LifecycleResumeEffect(chatId) {
        request.run { status = repository.agent(chatId) }
        onPauseOrDispose {}
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Color.White) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(agent.name, style = MaterialTheme.typography.titleLarge)
                status?.let { Text(it.description, style = MaterialTheme.typography.bodyMedium) }
                Text(
                    "É uma inteligência artificial e pode errar. Lê o que é escrito no grupo, mas não abre fotos, áudios nem arquivos.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = PhupColors.Muted,
                )
                status?.calendars?.takeIf { it.isNotEmpty() }?.let { calendars ->
                    Text(
                        "Agendas ligadas: " + calendars.joinToString(", ") { if (it.id == myId) "a sua" else it.name.orEmpty() },
                        style = MaterialTheme.typography.bodyMedium,
                        color = PhupColors.Muted,
                    )
                }
                request.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = PhupColors.Missed) }
            }
            if (request.busy) {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = PhupColors.Accent)
                }
            } else {
                status?.let { current ->
                    if (current.calendars.any { it.id == myId }) {
                        ActionRow(PhupIcons.Clock, "Desligar minha agenda") {
                            request.run {
                                repository.disconnectCalendar(chatId)
                                status = repository.agent(chatId)
                            }
                        }
                    } else if (current.calendar) {
                        ActionRow(PhupIcons.Clock, "Ligar minha agenda") { connecting = true }
                    }
                }
                if (canManage) ActionRow(PhupIcons.Trash, "Remover do grupo", danger = true) { removing = true }
            }
        }
    }
    if (connecting) {
        ConfirmDialog(
            title = "Ligar o Google Agenda?",
            text = "O agente vai ler o título, o horário e o local dos seus compromissos e pode falar deles para todo o grupo. " +
                "O que você marcou como particular aparece só como ocupado. Ele não muda nada na agenda. O navegador vai abrir para você entrar no Google.",
            action = "Continuar",
            onDismiss = { connecting = false },
        ) { browser.openUri(repository.calendarLink(chatId)) }
    }
    if (removing) {
        ConfirmDialog(
            title = "Remover ${agent.name}?",
            text = "Ele para de ler o grupo, e a memória e os lembretes dele são apagados.",
            action = "Remover",
            onDismiss = { removing = false },
        ) {
            repository.removeMember(chatId, agent.id)
            onDismiss()
        }
    }
}

/** A volta do navegador. Só termina se a pessoa confirmar, porque qualquer site pode abrir este endereço. */
@Composable
fun ConnectCalendarDialog(ticket: String, repository: ChatRepository, onDismiss: () -> Unit, onConnected: (String) -> Unit) {
    val request = rememberRequest()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ligar sua agenda ao grupo?", style = MaterialTheme.typography.titleLarge) },
        text = {
            Text(
                request.error ?: "O agente de IA do grupo vai poder ler os seus compromissos. Você desliga quando quiser, nos dados do grupo.",
                color = if (request.error != null) PhupColors.Missed else PhupColors.Ink,
            )
        },
        confirmButton = {
            TextButton({ request.run { onConnected(repository.connectCalendar(ticket)) } }, enabled = !request.busy) {
                Text("Ligar agenda", color = PhupColors.Accent)
            }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancelar", color = PhupColors.Accent) } },
    )
}
