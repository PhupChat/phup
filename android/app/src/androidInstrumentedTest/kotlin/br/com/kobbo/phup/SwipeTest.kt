package br.com.kobbo.phup

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.kobbo.phup.data.ChatRepository
import br.com.kobbo.phup.data.FakeChatRepository
import br.com.kobbo.phup.data.LocalStore
import br.com.kobbo.phup.ui.HomeScreen
import br.com.kobbo.phup.ui.PhupTheme
import br.com.kobbo.phup.ui.Scheme
import br.com.kobbo.phup.ui.ThemeSettings
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** As conversas fictícias, com o menu e o apagar que a demonstração não oferece. */
private class Swipable(fake: FakeChatRepository) : ChatRepository by fake {
    override val demo = false
    val cleared = mutableListOf<String>()
    override fun clearChat(chatId: String) {
        cleared += chatId
    }
}

@RunWith(AndroidJUnit4::class)
class SwipeTest {
    @get:Rule
    val screen = createAndroidComposeRule<ComponentActivity>()

    private val repository = Swipable(FakeChatRepository(CoroutineScope(SupervisorJob() + Dispatchers.Main)))
    private val opened = mutableListOf<String>()

    private fun unread(id: String) = repository.chats.value.first { it.contact.id == id }.unread
    private fun row(preview: String) = screen.onNode(hasText(preview, substring = true))

    private fun photo(name: String) {
        screen.waitForIdle()
        Thread.sleep(700)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val shot = instrumentation.uiAutomation.takeScreenshot()
        File(instrumentation.targetContext.getExternalFilesDir(null), "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Before
    fun abreAsConversas() {
        val store = object : LocalStore {
            override fun get(key: String): String? = null
            override fun put(key: String, value: String) = Unit
        }
        screen.setContent {
            PhupTheme(ThemeSettings(store)) {
                HomeScreen(
                    repository = repository,
                    onOpenChat = { opened += it },
                    onOpenMessage = { _, _ -> },
                    onCall = { _, _ -> },
                    scheme = Scheme.Sky,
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

    @Test
    fun paraADireitaMarcaComoLida() {
        // Um puxão curto não basta.
        row(BIA).performTouchInput {
            down(centerLeft + Offset(width * .2f, 0f))
            repeat(6) { moveBy(Offset(8.dp.toPx(), 0f)) }
            up()
        }
        screen.waitForIdle()
        assertEquals(2, unread("bia"))

        row(BIA).performTouchInput {
            down(centerLeft + Offset(width * .2f, 0f))
            repeat(10) { moveBy(Offset(14.dp.toPx(), 0f)) }
        }
        photo("deslizar-lida")
        row(BIA).performTouchInput { up() }
        screen.waitForIdle()
        assertEquals(0, unread("bia"))
        assertEquals(1, unread("trilha"))
        assertEquals(emptyList<String>(), opened)
    }

    @Test
    fun paraADireitaUmaLidaViraNaoLida() {
        fun marked() = repository.chats.value.first { it.contact.id == "mae" }.markedUnread
        fun pull() = row(MAE).performTouchInput {
            down(centerLeft + Offset(width * .2f, 0f))
            repeat(10) { moveBy(Offset(14.dp.toPx(), 0f)) }
        }
        pull()
        photo("deslizar-nao-lida")
        row(MAE).performTouchInput { up() }
        screen.waitForIdle()
        assertTrue(marked())
        assertEquals(0, unread("mae"))
        screen.onNodeWithContentDescription("Marcada como não lida", useUnmergedTree = true).assertIsDisplayed()
        photo("marcada-nao-lida")

        // O mesmo gesto desfaz.
        pull()
        row(MAE).performTouchInput { up() }
        screen.waitForIdle()
        assertFalse(marked())
        assertEquals(emptyList<String>(), opened)
    }

    @Test
    fun paraAEsquerdaMostraAsAcoes() {
        row(BIA).performTouchInput { swipeLeft() }
        photo("deslizar-acoes")
        assertEquals(2, unread("bia"))
        // Com a linha aberta, um gesto longo para a direita só a fecha.
        row(BIA).performTouchInput { swipeRight(startX = 0f, endX = width * .8f) }
        screen.waitForIdle()
        screen.onNodeWithText("Ações").assertDoesNotExist()
        assertEquals(2, unread("bia"))

        // Abrir uma fecha a outra, e um toque na conversa aberta não entra nela.
        row(BIA).performTouchInput { swipeLeft() }
        row(MAE).performTouchInput { swipeLeft() }
        screen.onNodeWithText("Ações").assertExists()
        row(BIA).performClick()
        screen.waitForIdle()
        screen.onNodeWithText("Ações").assertDoesNotExist()
        assertEquals(emptyList<String>(), opened)

        row(BIA).performTouchInput { swipeLeft() }
        screen.onNodeWithText("Ações").performClick()
        screen.onNodeWithText("Fixar no topo").assertExists()
    }

    @Test
    fun apagarPedeConfirmacao() {
        row(BIA).performTouchInput { swipeLeft() }
        screen.onNodeWithText("Apagar").performClick()
        screen.onNodeWithText("Apagar conversa?").assertExists()
        photo("deslizar-apagar")
        assertEquals(emptyList<String>(), repository.cleared)
        screen.onNodeWithText("Cancelar").performClick()
        screen.waitForIdle()
        assertEquals(emptyList<String>(), repository.cleared)

        row(BIA).performTouchInput { swipeLeft() }
        screen.onNodeWithText("Apagar").performClick()
        screen.onNodeWithText("Apagar").performClick()
        screen.waitForIdle()
        assertEquals(listOf("bia"), repository.cleared)
    }

    private companion object {
        const val BIA = "Levo a canga"
        const val MAE = "Chego pro almoço"
    }
}
