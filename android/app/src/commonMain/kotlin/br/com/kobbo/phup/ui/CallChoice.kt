package br.com.kobbo.phup.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.kobbo.phup.data.ChatRepository
import br.com.kobbo.phup.data.Contact

/**
 * Pergunta como ligar para alguém: pelo Phup ou, com um contato da agenda vinculado, pelo celular.
 * Devolve o que abre a pergunta, com ou sem a opção de vídeo.
 */
@Composable
fun rememberCallChoice(repository: ChatRepository, onPhup: (chatId: String, video: Boolean) -> Unit): (chatId: String, video: Boolean) -> Unit {
    var asking by rememberSaveable { mutableStateOf<String?>(null) }
    var withVideo by rememberSaveable { mutableStateOf(false) }
    // O app pode fechar enquanto a agenda está aberta: o id precisa continuar aqui na volta.
    var linking by rememberSaveable { mutableStateOf<String?>(null) }
    val chats by repository.chats.collectAsStateWithLifecycle()
    val platform = rememberPlatform()
    // Os vínculos antigos não têm número: a pessoa escolhe o contato mais uma vez, e ele fica guardado.
    val link = rememberLinkContact { phone ->
        val id = linking ?: return@rememberLinkContact
        linking = null
        repository.linkPhoneContact(id, phone)
        when (phone.phones.size) {
            0 -> platform.toast("Esse contato não tem número de telefone", long = true)
            1 -> platform.dial(phone.phones.first())
            else -> asking = id
        }
    }

    chats.find { it.contact.id == asking }?.contact?.let { contact ->
        CallChoiceSheet(
            contact, withVideo,
            onDismiss = { asking = null },
            onPhup = { video -> onPhup(contact.id, video) },
            onDial = platform::dial,
            onFindNumber = {
                linking = contact.id
                link()
            },
        )
    }
    return { id, video ->
        withVideo = video
        asking = id
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CallChoiceSheet(
    contact: Contact,
    withVideo: Boolean,
    onDismiss: () -> Unit,
    onPhup: (video: Boolean) -> Unit,
    onDial: (String) -> Unit,
    onFindNumber: () -> Unit,
) {
    fun then(action: () -> Unit): () -> Unit = {
        onDismiss()
        action()
    }
    val phone = contact.phone
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Color.White) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
            val onPhupLabel = if (phone != null) " pelo Phup" else ""
            SourceRow(PhupIcons.Phone, (if (withVideo) "Chamada de voz" else "Ligar") + onPhupLabel, onClick = then { onPhup(false) })
            if (withVideo) SourceRow(PhupIcons.Video, "Chamada de vídeo$onPhupLabel", onClick = then { onPhup(true) })
            if (phone != null) {
                for (number in phone.phones) SourceRow(PhupIcons.Phone, "Ligar pelo celular", number, then { onDial(number) })
                if (phone.phones.isEmpty()) SourceRow(PhupIcons.Phone, "Ligar pelo celular", "Escolha o número na agenda", then(onFindNumber))
            }
        }
    }
}
