package br.com.kobbo.phup.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import br.com.kobbo.phup.data.ApiJson
import br.com.kobbo.phup.res.Res
import br.com.kobbo.phup.res.phup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.painterResource

/** Um projeto de código aberto que vai dentro do app. */
@Serializable
class OpenSource(
    @SerialName("nome") val name: String,
    /** Vazia quando o projeto não numera ou vem dentro de outro. */
    @SerialName("versao") val version: String,
    @SerialName("licenca") val license: String,
    /** Onde está a licença em [OpenSources.texts]: muitos projetos usam a mesma. */
    @SerialName("texto") val text: Int,
    @SerialName("site") val site: String,
    /** "android", "iphone" ou "todos". */
    @SerialName("onde") val where: String,
) {
    val detail get() = if (version.isEmpty()) license else "$version · $license"
}

/** A lista que android/licencas/gerar.py monta. */
@Serializable
class OpenSources(@SerialName("projetos") val projects: List<OpenSource>, @SerialName("textos") val texts: List<String>) {
    /** Só o que está neste celular. */
    fun on(iphone: Boolean) = OpenSources(projects.filter { it.where != if (iphone) "android" else "iphone" }, texts)
}

@OptIn(ExperimentalResourceApi::class)
suspend fun loadOpenSources(iphone: Boolean): OpenSources = withContext(Dispatchers.Default) {
    ApiJson.decodeFromString<OpenSources>(Res.readBytes("files/licencas.json").decodeToString()).on(iphone)
}

@Composable
private fun rememberOpenSources(): OpenSources? {
    val iphone = rememberPlatform().app.iphone
    val loaded by produceState<OpenSources?>(null) { value = loadOpenSources(iphone) }
    return loaded
}

/** O que ajuda a entender um problema, para colar em uma mensagem. */
fun AppInfo.summary() = "Phup $version ($build), $system, $device"

@Composable
fun AboutScreen(onBack: () -> Unit, onLicenses: () -> Unit) {
    val platform = rememberPlatform()
    val app = platform.app
    GroupPage("Sobre o Phup", onBack) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 12.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                painterResource(Res.drawable.phup),
                contentDescription = null,
                tint = PhupColors.HeaderIcon,
                modifier = Modifier.align(Alignment.CenterHorizontally).size(80.dp),
            )
            Column {
                SectionTitle("Este aplicativo")
                Column(Modifier.clip(CardShape).background(PhupColors.Card).padding(vertical = 4.dp)) {
                    Fact("Versão", app.version)
                    Fact("Compilação", app.build)
                    Fact("Sistema", app.system)
                    Fact("Aparelho", app.device)
                    ActionRow(PhupIcons.Copy, "Copiar estas informações") {
                        platform.copy(app.summary())
                        platform.toast("Copiado")
                    }
                }
            }
            Column {
                SectionTitle("Como ele funciona")
                Column(Modifier.clip(CardShape).background(PhupColors.Card).padding(vertical = 4.dp)) {
                    Fact("Mensagens", "Ponta a ponta, com MLS (RFC 9420)")
                    Fact("Fotos e arquivos", "AES-256-GCM, uma chave para cada")
                    Fact("Chamadas", "WebRTC, com DTLS-SRTP")
                    Fact("Backup", "AES-256-GCM, com Argon2id na senha")
                    Fact("Telas", "Kotlin e Compose Multiplatform")
                    Fact("Criptografia", "Rust, com OpenMLS")
                }
            }
            Column(Modifier.clip(CardShape).background(PhupColors.Card).padding(vertical = 4.dp)) {
                Setting(PhupIcons.File, "Códigos abertos", onClick = onLicenses)
                Setting(PhupIcons.Link, "Site do Phup") { platform.openPage("") }
            }
        }
    }
}

/** O leitor de tela lê o nome e o valor juntos. */
@Composable
private fun Fact(name: String, value: String) {
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.heightIn(min = 40.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, style = MaterialTheme.typography.titleMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = PhupColors.Muted, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun pagePadding() = PaddingValues(
    bottom = 4.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
)

@Composable
fun LicensesScreen(onBack: () -> Unit, onOpen: (index: Int) -> Unit) {
    val sources = rememberOpenSources()
    GroupPage("Códigos abertos", onBack) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding()) {
            item {
                Text(
                    "O Phup usa o trabalho destes projetos. Toque em um para ver a licença dele.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = PhupColors.OnHeaderMuted,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp),
                )
            }
            val projects = sources?.projects.orEmpty()
            itemsIndexed(projects) { index, project ->
                CardRow(index, projects.size, background = PhupColors.Card) {
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpen(index) }.padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(project.name, style = MaterialTheme.typography.titleMedium)
                            Text(project.detail, style = MaterialTheme.typography.bodyMedium, color = PhupColors.Muted)
                        }
                        Icon(PhupIcons.Chevron, contentDescription = null, tint = PhupColors.Muted, modifier = Modifier.size(15.dp))
                    }
                }
            }
        }
    }
}

/** A licença como o autor a publicou, quase sempre em inglês. [index] é o lugar do projeto na lista. */
@Composable
fun LicenseScreen(index: Int, onBack: () -> Unit) {
    val sources = rememberOpenSources()
    val project = sources?.projects?.getOrNull(index)
    val openLink = rememberOpenLink()
    // Há licenças com dezenas de páginas: cada parágrafo é um item, e só os visíveis são desenhados.
    val paragraphs = remember(project) { project?.let { sources?.texts?.get(it.text)?.split("\n\n") }.orEmpty() }
    GroupPage(project?.name.orEmpty(), onBack) {
        if (project == null) return@GroupPage
        LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding()) {
            item {
                Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp).clip(CardShape).background(PhupColors.Card).padding(vertical = 4.dp)) {
                    if (project.version.isNotEmpty()) Fact("Versão", project.version)
                    Fact("Licença", project.license)
                    ActionRow(PhupIcons.Link, "Página do projeto") { openLink(project.site) }
                }
            }
            itemsIndexed(paragraphs) { place, paragraph ->
                CardRow(place, paragraphs.size, background = PhupColors.Card) {
                    SelectionContainer {
                        Text(paragraph, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp))
                    }
                }
            }
        }
    }
}
