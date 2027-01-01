package br.com.kobbo.phup

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.kobbo.phup.data.Chat
import br.com.kobbo.phup.data.ChatRepository
import br.com.kobbo.phup.data.Contact
import br.com.kobbo.phup.data.Content
import br.com.kobbo.phup.data.FakeChatRepository
import br.com.kobbo.phup.data.GroupInfo
import br.com.kobbo.phup.data.GroupMember
import br.com.kobbo.phup.data.LocalStore
import br.com.kobbo.phup.data.Message
import br.com.kobbo.phup.data.Place
import br.com.kobbo.phup.data.Spot
import br.com.kobbo.phup.data.SpotPass
import br.com.kobbo.phup.data.SpotTeller
import br.com.kobbo.phup.ui.ChatScreen
import br.com.kobbo.phup.ui.GroupMapScreen
import br.com.kobbo.phup.ui.NewSpotScreen
import br.com.kobbo.phup.ui.PhupTheme
import br.com.kobbo.phup.ui.SpotsScreen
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

private class GroupWithSpots(fake: FakeChatRepository, chat: Chat) : ChatRepository by fake {
    override val demo = false
    override val chats = MutableStateFlow(listOf(chat))
    val told = mutableListOf<Pair<String, Boolean>>()
    val added = mutableListOf<Pair<String, Int>>()

    override fun tellSpot(chatId: String, spotId: String, on: Boolean): Boolean {
        told += spotId to on
        return true
    }

    override fun addSpot(chatId: String, name: String, place: Place, radius: Int) {
        added += name to radius
    }
}

@RunWith(AndroidJUnit4::class)
class SpotsTest {
    @get:Rule
    val screen = createAndroidComposeRule<ComponentActivity>()

    private val target = InstrumentationRegistry.getInstrumentation().targetContext

    private fun photograph(name: String, wait: Long) {
        screen.waitForIdle()
        Thread.sleep(wait) // o mapa vem da internet
        // O teste só redesenha quando alguém pede: sem isto, as fotos ficariam onde estavam no meio do movimento do mapa.
        repeat(2) {
            screen.waitForIdle()
            Thread.sleep(1_500)
        }
        val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(target.getExternalFilesDir(null), "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun settings() = ThemeSettings(object : LocalStore {
        private val saved = mutableMapOf<String, String>()
        override fun get(key: String): String? = saved[key]
        override fun put(key: String, value: String) {
            saved[key] = value
        }
    })

    /** Um rosto desenhado, no lugar da foto que a pessoa escolheu. */
    private fun face(name: String, background: Int): String {
        val picture = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        Canvas(picture).apply {
            drawColor(background)
            drawCircle(160f, 135f, 62f, paint.apply { color = Color.rgb(0xF3, 0xC6, 0xA5) })
            drawCircle(160f, 330f, 120f, paint.apply { color = Color.rgb(0xFF, 0xB6, 0x27) })
        }
        val file = File(target.cacheDir, "$name.jpg")
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        return file.path
    }

    @Test
    fun oMapaMostraQuemEstaEmCadaLugar() {
        val now = System.currentTimeMillis()
        fun teller(id: String, name: String, arrived: Boolean, hours: Long) = SpotTeller(name, id == "eu", SpotPass(now - hours * 60 * 60_000L, arrived), id)
        val chat = Chat(
            Contact("familia", "Família", avatar = null, isGroup = true), emptyList(), "12:34",
            group = GroupInfo(
                listOf(
                    GroupMember("eu", "Talita", null, admin = true, isMe = true, photo = face("talita", Color.rgb(0x2F, 0x6F, 0x7E))),
                    GroupMember("mari", "Mari", null, admin = false, isMe = false, photo = face("mari", Color.rgb(0xC2, 0x18, 0x5B))),
                    GroupMember("edu", "Edu", null, admin = false, isMe = false, photo = null),
                    GroupMember("bia", "Bia", null, admin = false, isMe = false, photo = face("bia", Color.rgb(0x6B, 0x8E, 0x23))),
                    GroupMember("leo", "Leo", null, admin = false, isMe = false, photo = null),
                ),
                iAmAdmin = true, left = false,
                spots = listOf(
                    Spot("vo", "Casa da vó", Place(-22.7253, -47.6492), 200, telling = true, listOf(teller("eu", "Você", true, 14), teller("mari", "Mari", true, 15), teller("edu", "Edu", true, 20)), canRemove = true),
                    Spot("casa", "Casa", Place(-23.5505, -46.6333), 100, telling = false, listOf(teller("bia", "Bia", true, 20)), canRemove = true),
                    Spot("escola", "Escola", Place(-23.1857, -46.8978), 100, telling = false, listOf(teller("bia", "Bia", false, 25)), canRemove = true),
                ),
            ),
        )
        val repository = GroupWithSpots(FakeChatRepository(CoroutineScope(SupervisorJob() + Dispatchers.Main)), chat)
        val settings = settings()
        var opened = false
        screen.setContent { PhupTheme(settings) { GroupMapScreen(repository, "familia", onBack = {}, onSpots = { opened = true }, onNew = {}) } }
        photograph("lugares-mapa", 8_000)
        // Cada lugar tem as suas pessoas, e o que está vazio também aparece.
        screen.onNodeWithTag("no mapa: Casa da vó, Você, Mari, Edu").assertExists()
        screen.onNodeWithTag("no mapa: Casa, Bia").assertExists()
        screen.onNodeWithTag("no mapa: Escola").assertExists()
        screen.onNodeWithText("Você chegou há 14 h").assertExists()

        screen.onNodeWithText("Bia").performScrollTo().performClick()
        photograph("lugares-mapa-perto", 6_000)
        screen.onNodeWithText("Bia chegou há 20 h").assertExists()
        screen.onNodeWithText("Não avisa em nenhum lugar").assertExists()
        screen.onNodeWithText("Lugares e avisos").performScrollTo().performClick()
        screen.waitForIdle()
        assertEquals(true, opened)
    }

    @Test
    fun ninguemAvisaSemLigarNemSemEntenderPorQue() {
        val now = System.currentTimeMillis()
        val school = Place(-23.5614, -46.6559)
        val chat = Chat(
            Contact("familia", "Família", avatar = null, isGroup = true),
            listOf(
                Message("1", Content.Notice("Mari adicionou o lugar Escola", aboutSpot = true), "07:02", mine = false),
                Message("2", Content.Pass("Mari", "Escola", arrived = true, time = "07:21"), "07:21", mine = false),
                Message("3", Content.Text("Cheguei, a prova é na segunda aula"), "07:22", mine = false, author = "Mari", authorId = "mari"),
                Message("4", Content.Pass("Mari", "Escola", arrived = false, time = "12:34"), "12:34", mine = false),
            ),
            "12:34",
            group = GroupInfo(
                listOf(
                    GroupMember("eu", "Você", null, admin = true, isMe = true, photo = null),
                    GroupMember("mari", "Mari", null, admin = false, isMe = false, photo = null),
                ),
                iAmAdmin = true, left = false,
                spots = listOf(
                    Spot("escola", "Escola", school, 200, telling = false, listOf(SpotTeller("Mari", false, SpotPass(now, false))), canRemove = true),
                    Spot("casa", "Casa", Place(-23.5505, -46.6333), 100, telling = true, listOf(SpotTeller("Você", true, null)), canRemove = false),
                ),
            ),
        )
        val repository = GroupWithSpots(FakeChatRepository(CoroutineScope(SupervisorJob() + Dispatchers.Main)), chat)
        var page by mutableStateOf("conversa")
        val settings = settings()
        screen.setContent {
            PhupTheme(settings) {
                when (page) {
                    "conversa" -> ChatScreen(
                        repository, "familia",
                        onBack = {}, onCall = { _, _ -> }, onMap = {},
                        ongoing = MutableStateFlow(emptyMap()),
                        openAt = null, onAge = {}, onSpots = { page = "lugares" }, onDetails = {},
                    )
                    "lugares" -> SpotsScreen(repository, "familia", onBack = {}) { page = "novo" }
                    else -> NewSpotScreen(repository, "familia") { page = "lugares" }
                }
            }
        }
        photograph("lugares-conversa", 700)

        // O aviso na conversa leva aos lugares.
        screen.onNodeWithText("Mari saiu de Escola", substring = true).performClick()
        screen.waitForIdle()
        photograph("lugares", 6_000)

        // Sem a permissão, ligar explica antes de perguntar, e desistir não liga nada.
        screen.onAllNodesWithText("Avisar quando eu chegar ou sair")[0].performClick()
        screen.onNodeWithText("Avisar quando você chegar e sair").assertExists()
        photograph("lugares-explicacao", 700)
        screen.onNodeWithText("Agora não").performClick()
        screen.waitForIdle()
        assertEquals(emptyList<Pair<String, Boolean>>(), repository.told)

        // Parar de avisar não depende de permissão nenhuma.
        screen.onAllNodesWithText("Avisar quando eu chegar ou sair")[1].performClick()
        screen.waitForIdle()
        assertEquals(listOf("casa" to false), repository.told)

        screen.runOnUiThread { page = "novo" }
        screen.waitForIdle()
        screen.onNodeWithText("Salvar lugar").assertIsNotEnabled()
        screen.onNodeWithText("Nome do lugar").performTextInput("Natação")
        screen.onNodeWithText("500 m").performClick()
        photograph("lugares-novo", 6_000)
        screen.onNodeWithText("Salvar lugar").performClick()
        screen.waitForIdle()
        assertEquals(listOf("Natação" to 500), repository.added)
    }
}
