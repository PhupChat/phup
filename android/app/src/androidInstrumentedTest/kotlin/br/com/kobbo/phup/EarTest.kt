package br.com.kobbo.phup

import android.hardware.display.DisplayManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.PowerManager
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.kobbo.phup.media.Speaker
import br.com.kobbo.phup.media.rememberSpeaker
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val RATE = 8_000
private const val SECONDS = 60

/** Durante os testes, `testar-no-emulador.sh` leva o aparelho à orelha e o tira dela sem parar. */
@RunWith(AndroidJUnit4::class)
class EarTest {
    @get:Rule
    val screen = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val audio = context.getSystemService(AudioManager::class.java)

    /** Um minuto de silêncio. */
    private fun silence() = File.createTempFile("silencio", ".wav", context.cacheDir).apply {
        val size = RATE * 2 * SECONDS
        val head = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        head.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray())
        head.putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
        head.put("data".toByteArray()).putInt(size)
        writeBytes(head.array() + ByteArray(size))
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val limit = System.currentTimeMillis() + 20_000
        while (!condition()) {
            assertTrue("não aconteceu: $what", System.currentTimeMillis() < limit)
            Thread.sleep(50)
        }
    }

    private fun sounds(usage: Int) = audio.activePlaybackConfigurations.any { it.audioAttributes.usage == usage }

    private fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return result!!.getOrThrow()
    }

    @Test
    fun oAudioMudaDeSaidaNaOrelhaESegueDoMesmoPonto() {
        lateinit var speaker: Speaker
        screen.setContent { speaker = rememberSpeaker() }
        screen.waitForIdle()
        assertTrue(onMain { speaker.open(silence().path, onEnd = {}, onInterrupt = {}) })
        onMain { speaker.play() }
        try {
            // Se o aparelho já começa na orelha, o áudio troca de saída ainda no zero: a conta só vale depois de ele andar no som alto.
            waitFor("som alto") { sounds(AudioAttributes.USAGE_MEDIA) && onMain { speaker.progress } > 0f }
            waitFor("som na orelha") { sounds(AudioAttributes.USAGE_VOICE_COMMUNICATION) }
            if (context.getSystemService(PowerManager::class.java).isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
                val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
                waitFor("tela apagada") { display.state == Display.STATE_OFF }
            }
            val before = onMain { speaker.progress }
            assertTrue("recomeçou do início", before > 0f)
            waitFor("som alto de novo") { sounds(AudioAttributes.USAGE_MEDIA) && !sounds(AudioAttributes.USAGE_VOICE_COMMUNICATION) }
            waitFor("áudio seguindo") { onMain { speaker.progress } > before }
        } finally {
            onMain { speaker.close() }
        }
    }
}
