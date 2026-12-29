package br.com.kobbo.phup.media

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import br.com.kobbo.phup.call.hasHeadset
import java.io.File
import java.io.IOException

private class AndroidMicrophone(private val context: Context) : Microphone {
    private var recorder: MediaRecorder? = null

    override fun start(): String? {
        val target = File.createTempFile("audio", ".m4a", context.cacheDir)
        @Suppress("DEPRECATION")
        val new = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()
        try {
            new.setAudioSource(MediaRecorder.AudioSource.MIC)
            new.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            new.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            new.setAudioChannels(1)
            new.setAudioSamplingRate(44_100)
            new.setAudioEncodingBitRate(48_000)
            new.setOutputFile(target.path)
            new.prepare()
            new.start()
        } catch (_: IOException) {
            return fail(new, target)
        } catch (_: RuntimeException) { // microfone ocupado por outro app
            return fail(new, target)
        }
        recorder = new
        return target.path
    }

    private fun fail(recorder: MediaRecorder, target: File): String? {
        recorder.release()
        target.delete()
        return null
    }

    override fun level() = (recorder?.maxAmplitude ?: 0) / 32_767f

    override fun stop(): Boolean {
        val current = recorder ?: return false
        recorder = null
        return try {
            current.stop()
            true
        } catch (_: RuntimeException) { // curta demais para ter conteúdo
            false
        } finally {
            current.release()
        }
    }
}

private class AndroidSpeaker(private val context: Context) : Speaker, SensorEventListener {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val proximity = sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    private val ear = EarScreen(context, "phup:audio")
    private var player: MediaPlayer? = null
    private var path = ""
    private var onEnd: () -> Unit = {}
    private var onInterrupt: () -> Unit = {}

    /** O sensor está ligado: há um áudio tocando fora de uma chamada. */
    private var watching = false

    /** O áudio aberto sai pela saída das chamadas. */
    private var quiet = false

    // Pausa a música de outros apps enquanto o áudio toca.
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(LOUD)
        .setOnAudioFocusChangeListener { if (it < 0) onInterrupt() }
        .build()

    override fun open(path: String, onEnd: () -> Unit, onInterrupt: () -> Unit): Boolean {
        val new = load(path, LOUD) ?: return false
        this.path = path
        this.onEnd = onEnd
        this.onInterrupt = onInterrupt
        quiet = false
        player = new
        return true
    }

    private fun load(path: String, attributes: AudioAttributes): MediaPlayer? {
        val new = MediaPlayer()
        try {
            new.setAudioAttributes(attributes)
            new.setDataSource(path)
            new.prepare()
        } catch (_: IOException) {
            new.release()
            return null
        } catch (_: IllegalStateException) {
            new.release()
            return null
        }
        new.setOnCompletionListener {
            // Um aviso atrasado do tocador já trocado não encerra o novo.
            if (it !== player) return@setOnCompletionListener
            watch(false)
            manager.abandonAudioFocusRequest(focus)
            onEnd()
        }
        return new
    }

    override fun play() {
        manager.requestAudioFocus(focus)
        player?.start()
        // Em uma chamada, o sensor e a saída do som são dela.
        watch(manager.mode == AudioManager.MODE_NORMAL)
        if (!watching) route(near = false)
    }

    override fun pause() {
        player?.pause()
        watch(false)
        manager.abandonAudioFocusRequest(focus)
    }

    override fun close() {
        watch(false)
        player?.release()
        player = null
    }

    override val progress get() = player?.takeIf { it.duration > 0 }?.let { it.currentPosition.toFloat() / it.duration } ?: 0f

    private fun watch(on: Boolean) {
        if (on == watching || proximity == null) return
        watching = on
        // Ao ligar, o sensor conta logo se o celular já está na orelha.
        if (on) sensors.registerListener(this, proximity, SensorManager.SENSOR_DELAY_NORMAL) else sensors.unregisterListener(this)
        ear.set(on && !hasPrivateOutput())
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!watching) return
        // Muitos sensores só têm dois valores: zero e o máximo.
        val near = event.values[0] < minOf(event.sensor.maximumRange, NEAR_CM)
        route(near && manager.mode == AudioManager.MODE_NORMAL && !hasPrivateOutput())
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit

    /** O Android só escolhe a saída ao abrir o áudio: trocar no meio pede abrir de novo e seguir do mesmo ponto. */
    private fun route(near: Boolean) {
        val old = player ?: return
        if (near == quiet) return
        val new = load(path, if (near) QUIET else LOUD) ?: return
        new.seekTo(old.currentPosition.toLong(), MediaPlayer.SEEK_CLOSEST)
        quiet = near
        player = new
        old.release()
        new.start()
    }

    private fun hasPrivateOutput() = hasHeadset(context) ||
        manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }

    private companion object {
        const val NEAR_CM = 5f
        val LOUD = voice(AudioAttributes.USAGE_MEDIA)
        val QUIET = voice(AudioAttributes.USAGE_VOICE_COMMUNICATION)

        fun voice(usage: Int): AudioAttributes =
            AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    }
}

@Composable
actual fun rememberMicrophone(): Microphone {
    val context = LocalContext.current
    return remember { AndroidMicrophone(context) }
}

@Composable
actual fun rememberSpeaker(): Speaker {
    val context = LocalContext.current
    return remember { AndroidSpeaker(context) }
}
