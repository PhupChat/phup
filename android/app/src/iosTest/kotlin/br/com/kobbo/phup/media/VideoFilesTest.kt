@file:OptIn(ExperimentalForeignApi::class)

package br.com.kobbo.phup.media

import br.com.kobbo.phup.data.FileType
import br.com.kobbo.phup.data.LocalFile
import br.com.kobbo.phup.data.MAX_LINK_PICTURE
import br.com.kobbo.phup.data.newId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.coroutines.runBlocking
import platform.posix.getenv

class VideoFilesTest {
    /** Três segundos em 1920 por 1080, gravados com o celular em pé e com o lugar da gravação. */
    private fun beach(): LocalFile {
        val original = LocalFile(getenv("PHUP_VIDEO")!!.toKString())
        return temporaryPlace("teste-${newId()}.mov").also { original.copyTo(it) }
    }

    private fun LocalFile.mentions(text: String) = readBytes().decodeToString().contains(text)

    @Test
    fun umVideoGrandeSaiMenorESemOLugar(): Unit = runBlocking {
        val source = beach()
        assertTrue(source.mentions("-23.5505"))
        val draft = videoDraft(source)
        val file = LocalFile(draft.source)
        assertEquals(listOf(FileType.Video, 720, 1280), listOf(draft.type, draft.width, draft.height))
        assertTrue(draft.durationMs in 2_900..3_200, "${draft.durationMs} ms")
        assertTrue(file.length() <= VIDEO_BITRATE * 4 / 8, "${file.length()} bytes")
        assertFalse(file.mentions("-23.5505"))
        assertTrue(draft.poster!!.size in 1..MAX_LINK_PICTURE)
        assertFalse(source.exists())
        file.delete()
    }

    /** Com pouco espaço, o vídeo perde qualidade, e nunca o fim. */
    @Test
    fun oLimiteDeTamanhoNaoCortaOFim(): Unit = runBlocking {
        val draft = videoDraft(beach(), bitrate = { 150_000 })
        val file = LocalFile(draft.source)
        println("limite de 56250 bytes: ${file.length()} bytes, ${draft.width}x${draft.height}, ${draft.durationMs} ms")
        assertTrue(draft.durationMs >= 2_500)
        file.delete()
    }

    @Test
    fun oQueNaoEVideoERecusado(): Unit = runBlocking {
        val source = temporaryPlace("teste-${newId()}.mov").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        assertFailsWith<FileProblem> { videoDraft(source) }
        assertFalse(source.exists())
    }
}
