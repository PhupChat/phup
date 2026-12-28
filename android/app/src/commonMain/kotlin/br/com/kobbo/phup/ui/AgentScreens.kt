package br.com.kobbo.phup.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import br.com.kobbo.phup.data.AgentDto
import br.com.kobbo.phup.data.AgentStatusDto
import br.com.kobbo.phup.data.ApiException
import br.com.kobbo.phup.data.ChatRepository
import br.com.kobbo.phup.data.Contact
import br.com.kobbo.phup.data.GroupMember
import br.com.kobbo.phup.data.ReminderDto
import br.com.kobbo.phup.data.callName
import br.com.kobbo.phup.data.mentionStart
import kotlinx.io.IOException

private val Ticket = Regex("phup://agenda/([0-9a-f]{64})/?")

/** O bilhete da página que liga o Google Agenda, ou `null` se o endereço é outro. */
fun calendarTicketIn(address: String): String? = Ticket.matchEntire(address.trim())?.groupValues?.get(1)

/** O que a pessoa precisa saber antes de colocar um agente. */
const val AGENT_NOTICE = "O agente lê tudo o que for escrito e pode ver as fotos do grupo depois que ele entrar, mesmo quando ninguém o chama. " +
    "Para isso, as mensagens e as fotos passam pelo servidor do Phup e pela Vultr, empresa que roda a IA. Conte ao grupo. " +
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

/** Oferece o agente quando a pessoa escreve @. */
@Composable
fun MentionBar(agent: GroupMember, draft: TextFieldState) {
    val name = agent.callName
    if (mentionStart(draft.text, draft.selection.max, name) == null) return
    Row(
        Modifier
            .clip(CircleShape)
            .background(Color.White)
            .clickable(role = Role.Button) {
                val end = draft.selection.max
                val start = mentionStart(draft.text, end, name) ?: return@clickable
                draft.edit {
                    replace(start, end, "@$name ")
                    placeCursorBeforeCharAt(start + name.length + 2)
                }
            }
            .heightIn(min = 48.dp)
            .padding(start = 6.dp, end = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(Contact(agent.id, agent.name, avatar = null, photo = agent.photo), 34.dp)
        Text("@$name", style = MaterialTheme.typography.titleMedium)
        Text("Agente de IA", style = MaterialTheme.typography.bodyMedium, color = PhupColors.Muted)
    }
}

/** Respostas prontas à pergunta de um agente. Um toque envia. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SuggestionButtons(suggestions: List<String>, onChoose: (String) -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        suggestions.forEach { text ->
            Box(
                Modifier
                    .clip(CircleShape)
                    .background(Color.White)
                    .border(1.5.dp, PhupColors.Accent, CircleShape)
                    .clickable(role = Role.Button, onClickLabel = "Enviar") { onChoose(text) }
                    .heightIn(min = 44.dp)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) { Text(text, style = MaterialTheme.typography.titleSmall, color = PhupColors.Accent) }
        }
    }
}

/** O que o agente vai lembrar ao grupo. */
@Composable
private fun AgentReminders(reminders: List<ReminderDto>, agent: GroupMember) {
    var all by rememberSaveable { mutableStateOf(false) }
    Column {
        SectionTitle("Lembretes")
        Column(Modifier.clip(CardShape).background(Color.White).padding(vertical = 4.dp)) {
            (if (all) reminders else reminders.take(FIRST_REMINDERS)).forEach { reminder ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Icon(PhupIcons.Bell, contentDescription = null, tint = PhupColors.Accent, modifier = Modifier.padding(top = 2.dp).size(20.dp))
                    Column {
                        Text(reminder.text, style = MaterialTheme.typography.titleMedium)
                        Text(scheduleLabel(reminder.at), style = MaterialTheme.typography.bodyMedium, color = PhupColors.Muted)
                    }
                }
            }
            if (!all && reminders.size > FIRST_REMINDERS) ActionRow(PhupIcons.Down, "Ver todos (${reminders.size})") { all = true }
            Text(
                if (reminders.isEmpty()) "Nenhum marcado. Na conversa, peça a ${agent.callName} para lembrar o grupo de algo."
                else "${agent.callName} avisa no grupo na hora marcada. Para mudar ou cancelar, é só pedir na conversa.",
                style = MaterialTheme.typography.bodyMedium,
                color = PhupColors.Muted,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}

private const val FIRST_REMINDERS = 5

/** Os lembretes do agente e as agendas que ele lê, com a opção de ligar ou desligar a desta pessoa. */
@Composable
fun AgentDetails(repository: ChatRepository, chatId: String, agent: GroupMember, myId: String?) {
    val request = rememberRequest()
    val browser = LocalUriHandler.current
    var status by remember(agent.id) { mutableStateOf<AgentStatusDto?>(null) }
    var connecting by rememberSaveable { mutableStateOf(false) }
    // Também ao voltar do navegador, onde a agenda é ligada.
    LifecycleResumeEffect(chatId, agent.id) {
        request.run { status = repository.agent(chatId) }
        onPauseOrDispose {}
    }
    val current = status
    if (current == null && request.error == null) return
    val calendars = current?.calendars.orEmpty()
    if (current != null) AgentReminders(current.reminders, agent)
    Column {
        SectionTitle("Google Agenda")
        Column(Modifier.clip(CardShape).background(Color.White).padding(vertical = 4.dp)) {
            when {
                current == null -> ActionRow(PhupIcons.Clock, "Tentar de novo") {
                    request.run { status = repository.agent(chatId) }
                }
                calendars.any { it.id == myId } -> ActionRow(PhupIcons.Clock, "Desligar minha agenda") {
                    request.run {
                        repository.disconnectCalendar(chatId)
                        status = repository.agent(chatId)
                    }
                }
                current.calendar -> ActionRow(PhupIcons.Clock, "Ligar minha agenda") { connecting = true }
            }
            Text(
                request.error ?: when {
                    calendars.isNotEmpty() ->
                        "Agendas ligadas: " + calendars.joinToString(", ") { if (it.id == myId) "a sua" else it.name.orEmpty() }
                    current?.calendar == true -> "Com ela ligada, ${agent.callName} avisa o grupo dos seus compromissos."
                    else -> "O Google Agenda ainda não está configurado no servidor do Phup."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (request.error != null) PhupColors.Missed else PhupColors.Muted,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )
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
}

/** O que um agente faz e como falar com ele. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentSheet(repository: ChatRepository, chatId: String, agent: GroupMember, canManage: Boolean, onDismiss: () -> Unit) {
    var removing by rememberSaveable { mutableStateOf(false) }
    val status by produceState<AgentStatusDto?>(null, chatId) {
        try {
            value = repository.agent(chatId)
        } catch (_: ApiException) {
            // Sem a descrição, o resto ainda serve.
        } catch (_: IOException) {
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Color.White) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(agent.name, style = MaterialTheme.typography.titleLarge)
                status?.let { Text(it.description, style = MaterialTheme.typography.bodyMedium) }
                Text(
                    "Para chamar, escreva @${agent.callName} no grupo. É uma inteligência artificial e pode errar. " +
                        "Lê o que é escrito e pode ver as fotos do grupo, mas não abre áudios, vídeos nem arquivos.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = PhupColors.Muted,
                )
            }
            if (canManage) ActionRow(PhupIcons.Trash, "Remover do grupo", danger = true) { removing = true }
        }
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
