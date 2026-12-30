package br.com.kobbo.phup

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.kobbo.phup.data.ChatRepository
import br.com.kobbo.phup.data.FakeChatRepository
import br.com.kobbo.phup.data.LocalStore
import br.com.kobbo.phup.ui.AppearanceScreen
import br.com.kobbo.phup.ui.ChatScreen
import br.com.kobbo.phup.ui.HomeScreen
import br.com.kobbo.phup.ui.PhupTheme
import br.com.kobbo.phup.ui.Scheme
import br.com.kobbo.phup.ui.ThemeSettings
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** As conversas fictícias, com as listas e as ações que a demonstração não oferece. */
private class Listed(fake: FakeChatRepository) : ChatRepository by fake {
    override val demo = false
}

@RunWith(AndroidJUnit4::class)
class AppearanceTest {
    @get:Rule
    val screen = createAndroidComposeRule<ComponentActivity>()

    private fun photo(name: String) {
        screen.waitForIdle()
        Thread.sleep(700)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val shot = instrumentation.uiAutomation.takeScreenshot()
        File(instrumentation.targetContext.getExternalFilesDir(null), "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun top(name: String) = screen.onNodeWithText(name).fetchSemanticsNode().positionInRoot.y

    @Test
    fun nuvemMostraUmaListaSoSemCartoes() {
        val saved = mutableMapOf<String, String>()
        val store = object : LocalStore {
            override fun get(key: String): String? = saved[key]
            override fun put(key: String, value: String) {
                saved[key] = value
            }
        }
        val settings = ThemeSettings(store)
        val repository = Listed(FakeChatRepository(CoroutineScope(SupervisorJob() + Dispatchers.Main)))
        var place by mutableStateOf("aparencia")
        screen.setContent {
            PhupTheme(settings) {
                when (place) {
                    "aparencia" -> AppearanceScreen(settings) {}
                    "conversa" -> ChatScreen(
                        repository, "bia",
                        onBack = {}, onCall = { _, _ -> }, onMap = {},
                        ongoing = MutableStateFlow(emptyMap()),
                        openAt = null, onAge = {}, onDetails = {},
                    )
                    else -> HomeScreen(
                        repository = repository,
                        onOpenChat = {},
                        onOpenMessage = { _, _ -> },
                        onCall = { _, _ -> },
                        scheme = Scheme.Cloud,
                        onAppearance = {},
                        onBackup = {},
                        onGuardian = {},
                        onAge = {},
                        onPrivacy = {},
                        onNewGroup = {},
                        onMyCode = {},
                        onBrowsers = {},
                        onScan = {},
                        onLogout = null,
                        onEditList = { _, _ -> },
                        onOpenMoment = {},
                        onAlerts = {},
                    )
                }
            }
        }
        screen.onNodeWithText("Nuvem").performScrollTo().performClick()
        screen.waitForIdle()
        assertEquals(Scheme.Cloud, ThemeSettings(store).scheme.value)
        photo("nuvem-aparencia")

        place = "inicio"
        screen.waitForIdle()
        photo("nuvem-conversas")
        screen.onNodeWithText("Não lidas").assertDoesNotExist()
        screen.onNodeWithText("Recentes").assertDoesNotExist()
        // Rafa tem mensagem por ler, mas a da Mãe é mais nova.
        assertTrue(top("Mãe") < top("Rafa Lima"))

        screen.onNode(hasText("Chego pro almoço", substring = true)).performTouchInput { swipeLeft() }
        photo("nuvem-deslizar")

        screen.onNode(hasSetTextAction()).performTextInput("praia")
        screen.waitUntil(10_000) { screen.onAllNodes(hasText("Mensagens")).fetchSemanticsNodes().isNotEmpty() }
        photo("nuvem-busca")
        screen.onNode(hasSetTextAction()).performTextClearance()

        for (tab in listOf("Chamadas", "Momentos", "Você")) {
            screen.onNodeWithText(tab).performClick()
            photo("nuvem-${mapOf("Chamadas" to "chamadas", "Momentos" to "momentos")[tab] ?: "voce"}")
        }

        place = "conversa"
        photo("nuvem-conversa")
    }
}
