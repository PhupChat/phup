package br.com.kobbo.phup.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.kobbo.phup.data.BrowserCode
import br.com.kobbo.phup.data.BrowserInfo
import br.com.kobbo.phup.data.Browsers
import br.com.kobbo.phup.data.browserCodeIn
import br.com.kobbo.phup.data.clockTime
import br.com.kobbo.phup.data.localTime
import br.com.kobbo.phup.data.shortDate

private val BrowserInfo.status: String
    get() = if (online) "Aberto agora" else "Usado em ${localTime(lastUsedAt).date.shortDate()} às ${clockTime(lastUsedAt)}"

/** Os navegadores que mostram as conversas deste celular. */
@Composable
fun BrowsersScreen(browsers: Browsers, onBack: () -> Unit, onLink: () -> Unit) {
    val all by browsers.all.collectAsStateWithLifecycle()
    var leaving by remember { mutableStateOf<BrowserInfo?>(null) }
    val request = rememberRequest()
    LaunchedEffect(Unit) { request.run { browsers.refresh() } }
    GroupPage("Phup no navegador", onBack) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 12.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                Modifier.fillMaxWidth().clip(CardShape).background(PhupColors.Card).padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Abra phup.com.br/web no computador e leia o código que aparece lá.", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "As conversas continuam só neste celular. O navegador as mostra enquanto o celular estiver ligado e com internet. " +
                        "No iPhone, o Phup também precisa estar aberto.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = PhupColors.Muted,
                )
                PhupButton("Conectar um navegador", enabled = true, busy = false, onClick = onLink)
            }
            request.error?.let { Text(it, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium, color = PhupColors.OnHeader) }
            if (all.isNotEmpty()) {
                Column(Modifier.fillMaxWidth().clip(CardShape).background(PhupColors.Card).padding(vertical = 6.dp)) {
                    for (browser in all) BrowserRow(browser) { leaving = browser }
                }
            }
        }
    }
    leaving?.let { browser ->
        ConfirmDialog(
            title = "Desconectar ${browser.name}?",
            text = "As conversas somem desse navegador. Para voltar, é preciso ler um código de novo.",
            action = "Desconectar",
            onDismiss = { leaving = null },
        ) { browsers.unlink(browser.id) }
    }
}

@Composable
private fun BrowserRow(browser: BrowserInfo, onLeave: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(PhupIcons.Computer, contentDescription = null, tint = PhupColors.Accent, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text(browser.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(browser.status, style = MaterialTheme.typography.bodyMedium, color = PhupColors.Muted)
        }
        TextButton(onLeave) { Text("Desconectar", color = PhupColors.Missed) }
    }
}

/** Ler o código da página. Quem o liga vê as conversas, então a pessoa confirma que o código é dela. */
@Composable
fun LinkBrowserScreen(browsers: Browsers, onBack: () -> Unit) {
    var last by remember { mutableStateOf<String?>(null) }
    var found by remember { mutableStateOf<BrowserCode?>(null) }
    GroupPage("Conectar um navegador", onBack) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            QrCamera(Modifier.widthIn(max = 420.dp).fillMaxWidth().aspectRatio(1f).clip(CardShape)) { text ->
                // A câmera lê o mesmo código várias vezes por segundo.
                if (found == null && text != last) {
                    last = text
                    found = browserCodeIn(text)
                }
            }
            Text(
                if (last != null && last?.let(::browserCodeIn) == null) "Este não é o código do Phup no navegador. Ele aparece em phup.com.br/web."
                else "Abra phup.com.br/web no computador e aponte para o código que aparece lá.",
                style = MaterialTheme.typography.bodyLarge,
                color = PhupColors.OnHeader,
                textAlign = TextAlign.Center,
            )
        }
    }
    found?.let { code ->
        val request = rememberRequest()
        val cancel = {
            found = null
            last = null
        }
        AlertDialog(
            onDismissRequest = cancel,
            title = { Text("Conectar este navegador?", style = MaterialTheme.typography.titleLarge) },
            text = {
                Text(
                    request.error ?: ("Ele vai mostrar as suas conversas e escrever em seu nome. " +
                        "Continue só se foi você quem abriu a página, em um computador em que confia. Se alguém mandou este código, cancele."),
                    color = if (request.error != null) PhupColors.Missed else PhupColors.Ink,
                )
            },
            confirmButton = {
                TextButton(
                    {
                        request.run {
                            browsers.link(code)
                            onBack()
                        }
                    },
                    enabled = !request.busy,
                ) { Text("Conectar", color = PhupColors.Accent) }
            },
            dismissButton = { TextButton(cancel) { Text("Cancelar", color = PhupColors.Accent) } },
        )
    }
}
