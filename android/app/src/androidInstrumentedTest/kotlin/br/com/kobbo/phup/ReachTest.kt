package br.com.kobbo.phup

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.kobbo.phup.call.OngoingCall
import br.com.kobbo.phup.data.Chat
import br.com.kobbo.phup.data.ChatRepository
import br.com.kobbo.phup.data.Contact
import br.com.kobbo.phup.data.Content
import br.com.kobbo.phup.data.Delivery
import br.com.kobbo.phup.data.FakeChatRepository
import br.com.kobbo.phup.data.GroupInfo
import br.com.kobbo.phup.data.GroupMember
import br.com.kobbo.phup.data.LocalStore
import br.com.kobbo.phup.data.Message
import br.com.kobbo.phup.data.Reach
import br.com.kobbo.phup.data.nowMillis
import br.com.kobbo.phup.ui.PhupNavigation
import br.com.kobbo.phup.ui.PhupTheme
import br.com.kobbo.phup.ui.PrivacyScreen
import br.com.kobbo.phup.ui.Scheme
import br.com.kobbo.phup.ui.ThemeSettings
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private fun person(name: String) = Contact(name.lowercase(), name, avatar = null)

private class Family(fake: FakeChatRepository) : ChatRepository by fake {
    override val demo = false
    override val chats = MutableStateFlow(
        listOf(
            Chat(
                Contact("familia", "Família", avatar = null, isGroup = true),
                listOf(Message("1", Content.Text("Muito em breve os grupos terão lugares"), "20:22", mine = true, delivery = Delivery.Delivered)),
                "20:22",
                group = GroupInfo(
                    listOf("Eu", "Edson", "Mari", "Veronica").map { GroupMember(it.lowercase(), it, null, admin = false, isMe = it == "Eu", photo = null) },
                    iAmAdmin = false, left = false,
                ),
            ),
        ),
    )

    override suspend fun reach(chatId: String, messageId: String): List<Reach> {
        val now = nowMillis()
        return listOf(
            Reach(person("Edson"), Delivery.Sent),
            Reach(person("Mari"), Delivery.Delivered, deliveredAt = now),
            Reach(person("Veronica"), Delivery.Read, deliveredAt = now, readAt = now),
        )
    }
}

@RunWith(AndroidJUnit4::class)
class ReachTest {
    @get:Rule
    val screen = createAndroidComposeRule<ComponentActivity>()

    private val repository = Family(FakeChatRepository(CoroutineScope(SupervisorJob() + Dispatchers.Main)))
    private val settings = ThemeSettings(object : LocalStore {
        override fun get(key: String) = Scheme.Cloud.name.takeIf { key == "cores" }
        override fun put(key: String, value: String) = Unit
    })

    private fun photo(name: String) {
        screen.waitForIdle()
        Thread.sleep(700)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val shot = instrumentation.uiAutomation.takeScreenshot()
        File(instrumentation.targetContext.getExternalFilesDir(null), "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun top(text: String) = screen.onNodeWithText(text).fetchSemanticsNode().positionInRoot.y

    @Test
    fun aMensagemMostraQuemLeuEQuemRecebeu() {
        val requested = MutableStateFlow<String?>("familia")
        screen.setContent {
            PhupTheme(settings) {
                PhupNavigation(
                    repository, settings, requested, MutableStateFlow(null), MutableStateFlow(null),
                    ongoing = MutableStateFlow(emptyMap<String, OngoingCall>()),
                    onCall = { _, _ -> }, demoCall = { _, _ -> }, onLogout = null, onDeleteAccount = null,
                )
            }
        }
        screen.waitForIdle()
        screen.onNodeWithText("Muito em breve", substring = true).performTouchInput { longClick() }
        screen.waitForIdle()
        screen.onNodeWithText("Dados da mensagem").performClick()
        screen.waitUntil(10_000) { screen.onAllNodes(hasText("Lida por")).fetchSemanticsNodes().isNotEmpty() }
        photo("dados-da-mensagem")
        val order = listOf("Lida por", "Veronica", "Entregue a", "Mari", "Ainda não chegou a", "Edson").map(::top)
        assertEquals(order.sorted(), order)
    }

    @Test
    fun desligaAConfirmacaoDeLeitura() {
        screen.setContent { PhupTheme(settings) { PrivacyScreen(repository, {}, null) } }
        val card = screen.onNode(hasText("Confirmação de leitura") and isToggleable())
        card.assertIsOn()
        photo("privacidade")
        card.performClick()
        screen.waitForIdle()
        card.assertIsOff()
        assertEquals(false, repository.readReceipts.value)
    }
}
