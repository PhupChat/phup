package br.com.kobbo.phup

import android.net.Uri
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.activity.ComponentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.kobbo.phup.data.FileType
import br.com.kobbo.phup.data.MAX_LINK_PICTURE
import br.com.kobbo.phup.media.VIDEO_BITRATE
import br.com.kobbo.phup.media.importVideo
import br.com.kobbo.phup.ui.VideoViewer
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoFilesTest {
    @get:Rule
    val screen = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** Três segundos em 1920 por 1080, gravados com o celular em pé e com o lugar da gravação. */
    private fun beach() = File.createTempFile("praia", ".mov", context.cacheDir).apply {
        InstrumentationRegistry.getInstrumentation().context.assets.open("praia.mov").use { input -> outputStream().use { input.copyTo(it) } }
    }

    private fun File.mentions(text: String) = text in readBytes().toString(Charsets.ISO_8859_1)

    @Test
    fun umVideoGrandeSaiMenorESemOLugar() {
        val source = beach()
        assertTrue(source.mentions("-23.5505"))
        val steps = mutableListOf<Float>()
        val draft = runBlocking { importVideo(context, Uri.fromFile(source)) { steps += it } }.getOrThrow()
        val file = File(draft.source)
        assertEquals(listOf(FileType.Video, 720, 1280), listOf(draft.type, draft.width, draft.height))
        assertTrue("${draft.durationMs} ms", draft.durationMs in 2_900..3_200)
        assertTrue("${file.length()} bytes", file.length() <= VIDEO_BITRATE * 4 / 8)
        assertFalse(file.mentions("-23.5505"))
        assertTrue(draft.poster!!.size in 1..MAX_LINK_PICTURE)
        assertTrue(steps.all { it in 0f..1f })

        // O resultado abre no tocador do app.
        screen.setContent { VideoViewer(file.path, "Olha o mar!") {} }
        screen.onNodeWithContentDescription("Fechar vídeo").assertExists()
        Thread.sleep(1_500)
        val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(context.getExternalFilesDir(null), "video.png").outputStream().use { shot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun oQueNaoEVideoERecusado() {
        val file = File.createTempFile("falso", ".mp4", context.cacheDir).apply { writeText("isto não é um vídeo") }
        assertTrue(runBlocking { importVideo(context, Uri.fromFile(file)) {} }.isFailure)
    }
}
