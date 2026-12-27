@file:OptIn(ExperimentalForeignApi::class)

package br.com.kobbo.phup.media

import br.com.kobbo.phup.data.FileType
import br.com.kobbo.phup.data.LocalFile
import br.com.kobbo.phup.data.MAX_PORTRAIT
import br.com.kobbo.phup.data.newId
import br.com.kobbo.phup.data.toByteArray
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Image
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.UIKit.UIColor
import platform.UIKit.UIGraphicsImageRenderer
import platform.UIKit.UIGraphicsImageRendererFormat
import platform.UIKit.UIImagePNGRepresentation

class PicturesTest {
    private fun chosen(bytes: ByteArray, isGif: Boolean) = Chosen(temporaryPlace("teste-${newId()}").apply { writeBytes(bytes) }, isGif)

    private fun png(width: Double, height: Double): ByteArray {
        val format = UIGraphicsImageRendererFormat().apply { setScale(1.0) }
        val image = UIGraphicsImageRenderer(CGSizeMake(width, height), format).imageWithActions { context ->
            UIColor.blueColor.setFill()
            context?.fillRect(CGRectMake(0.0, 0.0, width, height))
        }
        return UIImagePNGRepresentation(image)!!.toByteArray()
    }

    @Test
    fun umaFotoGrandeSaiReduzidaEmJpeg() = runBlocking {
        val chosen = chosen(png(3000.0, 2000.0), isGif = false)
        val draft = toDraft(chosen, PHOTO_SIDE, gifs = true)
        assertEquals(listOf(FileType.Photo, 1600, 1067), listOf(draft.type, draft.width, draft.height))
        val bytes = LocalFile(draft.source).readBytes()
        assertEquals(listOf(0xFF, 0xD8), bytes.take(2).map { it.toInt() and 0xFF })
        val saved = Image.makeFromEncoded(bytes)
        assertEquals(1600 to 1067, saved.width to saved.height)
        assertFalse(chosen.file.exists())
        assertTrue(portrait(draft.source)!!.size <= MAX_PORTRAIT)
        deleteFile(draft.source)
    }

    @Test
    fun umaFotoPequenaNaoCresce() = runBlocking {
        val draft = toDraft(chosen(png(40.0, 30.0), isGif = false), PHOTO_SIDE, gifs = true)
        assertEquals(40 to 30, draft.width to draft.height)
        deleteFile(draft.source)
    }

    @Test
    fun umGifContinuaSeMexendo() = runBlocking {
        val gif = Base64.decode("R0lGODlhCAAGAIEAAP8AAAAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQAFAAAACwAAAAACAAGAAAIDgABCBxIsKDBgwgTDgwIACH5BAEeAAEALAAAAAAIAAYAgQAA/wAAAAAAAAAAAAgOAAEIHEiwoMGDCBMODAgAOw==")
        val draft = toDraft(chosen(gif, isGif = true), PHOTO_SIDE, gifs = true)
        assertEquals(listOf(FileType.Gif, 8, 6), listOf(draft.type, draft.width, draft.height))
        val frames = Frames(gif)
        assertEquals(2, frames.count)
        assertEquals(listOf(200L, 300L), listOf(frames.duration(0), frames.duration(1)))
        assertEquals(8, frames.open(1).width)
        deleteFile(draft.source)
    }

    @Test
    fun oQueNaoEImagemERecusado(): Unit = runBlocking {
        assertFailsWith<FileProblem> { toDraft(chosen(byteArrayOf(1, 2, 3), isGif = false), PHOTO_SIDE, gifs = true) }
    }
}
