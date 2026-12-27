package br.com.kobbo.phup.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import br.com.kobbo.phup.data.Contact
import br.com.kobbo.phup.data.MAX_FORWARDS

/** Escolhe as conversas que vão receber a cópia de uma mensagem. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ForwardSheet(contacts: List<Contact>, onDismiss: () -> Unit, onForward: (List<String>) -> Unit) {
    val platform = rememberPlatform()
    var query by rememberSaveable { mutableStateOf("") }
    var chosen by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val shown = contacts.filter { it.matches(query) }
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Color.White) {
        Column(Modifier.fillMaxHeight(0.9f).imePadding().navigationBarsPadding()) {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Encaminhar para", style = MaterialTheme.typography.titleLarge)
                PhupField(query, { query = it }, "Buscar conversa")
            }
            LazyColumn(Modifier.weight(1f).padding(vertical = 6.dp)) {
                items(shown, key = { it.id }) { contact ->
                    val detail = if (contact.isGroup) "Grupo" else if (contact.isSelf) "Recados para você" else contact.username?.let { "@$it" }
                    PersonChoice(contact, contact.id in chosen, detail) { on ->
                        when {
                            !on -> chosen = chosen - contact.id
                            chosen.size < MAX_FORWARDS -> chosen = chosen + contact.id
                            else -> platform.toast("Dá para encaminhar para até $MAX_FORWARDS conversas por vez")
                        }
                    }
                }
                if (shown.isEmpty()) {
                    item {
                        Text(
                            "Nenhuma conversa encontrada.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = PhupColors.Muted,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            }
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                PhupButton(if (chosen.size > 1) "Encaminhar para ${chosen.size} conversas" else "Encaminhar", enabled = chosen.isNotEmpty(), busy = false) {
                    onForward(chosen)
                }
            }
        }
    }
}
