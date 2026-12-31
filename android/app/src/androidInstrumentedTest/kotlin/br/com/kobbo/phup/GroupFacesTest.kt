package br.com.kobbo.phup

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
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
import br.com.kobbo.phup.ui.ChatScreen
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

private class OneGroup(fake: FakeChatRepository, chat: Chat) : ChatRepository by fake {
    override val demo = false
    override val chats = MutableStateFlow(listOf(chat))
}

@RunWith(AndroidJUnit4::class)
class GroupFacesTest {
    @get:Rule
    val screen = createAndroidComposeRule<ComponentActivity>()

    private val target = InstrumentationRegistry.getInstrumentation().targetContext

    /** Um rosto desenhado, no lugar da foto que a pessoa escolheu. */
    private fun face(): String {
        val picture = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        Canvas(picture).apply {
            drawColor(Color.rgb(0x2F, 0x6F, 0x7E))
            drawCircle(160f, 135f, 62f, paint.apply { color = Color.rgb(0xF3, 0xC6, 0xA5) })
            drawCircle(160f, 330f, 120f, paint.apply { color = Color.rgb(0xFF, 0xB6, 0x27) })
        }
        val file = File(target.cacheDir, "rosto.jpg")
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        return file.path
    }

    private fun left(text: String) = screen.onNodeWithText(text).fetchSemanticsNode().positionInRoot.x

    @Test
    fun aFotoFicaSoNaPrimeiraMensagemDeCadaPessoa() {
        val face = face()
        fun says(id: String, text: String, author: String?) = Message(
            id, Content.Text(text), "10:0$id", mine = author == null, author = author,
            authorId = author?.lowercase(), authorPhoto = face.takeIf { author == "Mari" },
        )
        val chat = Chat(
            Contact("familia", "Família", avatar = null, isGroup = true),
            listOf(
                says("1", "Bom dia, família!", "Mari"),
                says("2", "Hoje é ano novo e vamos cear em uma festa", "Mari"),
                says("3", "Que horas a gente sai?", null),
                says("4", "Anotado, o jantar de hoje em casa está cancelado", "Lia"),
                says("5", "Sexta às 10h eu lembro vocês de decidir o jantar", "Lia"),
                says("6", "Às 20h", "Mari"),
            ),
            "10:06",
            group = GroupInfo(
                listOf(
                    GroupMember("eu", "Você", null, admin = true, isMe = true, photo = null),
                    GroupMember("lia", "Lia", null, admin = false, isMe = false, photo = null, isAgent = true),
                    GroupMember("mari", "Mari", null, admin = false, isMe = false, photo = face),
                ),
                iAmAdmin = true, left = false,
            ),
        )
        val repository = OneGroup(FakeChatRepository(CoroutineScope(SupervisorJob() + Dispatchers.Main)), chat)
        val saved = mutableMapOf("cores" to Scheme.Cloud.name)
        val settings = ThemeSettings(object : LocalStore {
            override fun get(key: String): String? = saved[key]
            override fun put(key: String, value: String) {
                saved[key] = value
            }
        })
        screen.setContent {
            PhupTheme(settings) {
                ChatScreen(
                    repository, "familia",
                    onBack = {}, onCall = { _, _ -> }, onMap = {},
                    ongoing = MutableStateFlow(emptyMap()),
                    openAt = null, onAge = {}, onDetails = {},
                )
            }
        }
        screen.waitForIdle()
        Thread.sleep(700)
        val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(target.getExternalFilesDir(null), "grupo-fotos.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }

        // Mari falou em dois momentos, e a Lia em um.
        assertEquals(2, screen.onAllNodes(hasTestTag("foto de Mari")).fetchSemanticsNodes().size)
        assertEquals(1, screen.onAllNodes(hasTestTag("foto de Lia")).fetchSemanticsNodes().size)
        assertEquals(2, screen.onAllNodesWithText("Mari").fetchSemanticsNodes().size)
        // A continuação segue alinhada com a primeira, à direita da foto.
        assertEquals(left("Bom dia, família!"), left("Hoje é ano novo e vamos cear em uma festa"), 1f)
        val photo = screen.onAllNodes(hasTestTag("foto de Mari")).fetchSemanticsNodes().first()
        assertTrue(photo.positionInRoot.x + photo.size.width <= left("Bom dia, família!"))
    }
}
