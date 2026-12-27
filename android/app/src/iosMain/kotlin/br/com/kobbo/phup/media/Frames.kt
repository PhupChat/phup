package br.com.kobbo.phup.media

import br.com.kobbo.phup.data.LocalFile
import br.com.kobbo.phup.data.MAX_AUTO_DOWNLOAD
import br.com.kobbo.phup.data.changedAt
import br.com.kobbo.phup.data.diskDispatcher
import br.com.kobbo.phup.data.idFromName
import br.com.kobbo.phup.data.isKlipy
import br.com.kobbo.phup.data.newId
import br.com.kobbo.phup.data.nowMillis
import br.com.kobbo.phup.data.publicWeb
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image

/** Uma imagem que pode ter vários quadros, abertos um de cada vez para caber na memória. */
internal class Frames(bytes: ByteArray) {
    private val codec = Codec.makeFromData(Data.makeFromBytes(bytes))
    private val bitmap = Bitmap().apply { allocPixels(codec.imageInfo) }
    val count = codec.frameCount.coerceAtLeast(1)

    /** Quanto tempo o quadro fica na tela. Um GIF sem essa conta anda no ritmo dos navegadores. */
    fun duration(frame: Int): Long = codec.getFrameInfo(frame).duration.toLong().let { if (it < 20) 100 else it }

    fun open(frame: Int): Image {
        codec.readPixels(bitmap, frame)
        return Image.makeFromBitmap(bitmap)
    }
}

/** Os GIFs da busca que este aparelho já viu, em uma pasta que o iPhone pode limpar. */
internal object RemotePictures {
    private const val LIMIT = 80L * 1024 * 1024
    private val turns = Semaphore(6)

    /** Vem direto do Klipy, sem nada que diga de quem é a conta. */
    suspend fun get(url: String): ByteArray = withContext(diskDispatcher) {
        if (!isKlipy(url)) throw IOException("endereço não permitido")
        val folder = temporaryPlace("gifs").apply { makeFolders() }
        val target = LocalFile(folder, idFromName(url))
        if (target.exists()) {
            target.changedAt = nowMillis()
            return@withContext target.readBytes()
        }
        val reply = turns.withPermit { publicWeb.execute("GET", url, emptyMap(), null) }
        if (reply.status != 200) throw IOException("GIF: ${reply.status}")
        if (reply.body.size > MAX_AUTO_DOWNLOAD) throw IOException("GIF grande demais")
        val temporary = LocalFile(folder, "novo-${newId()}")
        temporary.writeBytes(reply.body)
        temporary.moveTo(target)
        var total = 0L
        for (file in folder.list().sortedByDescending { it.changedAt }) {
            total += file.length()
            if (total > LIMIT) file.delete()
        }
        reply.body
    }
}
