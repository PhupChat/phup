@file:OptIn(ExperimentalForeignApi::class)

package br.com.kobbo.phup.call

import br.com.kobbo.phup.data.toNSData
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import kotlinx.io.writeIntLe
import kotlinx.io.writeShortLe
import kotlinx.io.writeString
import platform.AVFAudio.AVAudioPlayer

/** O "tuu, tuu" de quem espera atenderem, igual ao do telefone no Brasil: 425 Hz, um segundo a cada cinco. */
internal class WaitingTone {
    private var player: AVAudioPlayer? = null

    fun play(on: Boolean) {
        if (on == (player != null)) return
        player?.stop()
        player = if (on) AVAudioPlayer(waitingWave().toNSData(), null).apply {
            numberOfLoops = -1
            volume = 0.4f
            play()
        } else {
            null
        }
    }
}

private const val RATE = 8_000

internal fun waitingWave(): ByteArray {
    val size = RATE * 5 * 2
    return Buffer().apply {
        writeString("RIFF")
        writeIntLe(36 + size)
        writeString("WAVEfmt ")
        writeIntLe(16)
        writeShortLe(1) // sem compressão
        writeShortLe(1) // um canal
        writeIntLe(RATE)
        writeIntLe(RATE * 2)
        writeShortLe(2)
        writeShortLe(16)
        writeString("data")
        writeIntLe(size)
        for (i in 0 until RATE * 5) {
            writeShortLe(if (i < RATE) (sin(2 * PI * 425 * i / RATE) * 12_000).roundToInt().toShort() else 0)
        }
    }.readByteArray()
}
