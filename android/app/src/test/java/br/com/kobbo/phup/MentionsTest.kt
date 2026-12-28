package br.com.kobbo.phup

import br.com.kobbo.phup.data.mentionStart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MentionsTest {
    @Test
    fun `o arroba oferece o agente enquanto pode ser o nome dele`() {
        for ((text, start) in listOf("@" to 0, "@li" to 0, "oi @L" to 3, "ei, @" to 4)) {
            assertEquals(text, start, mentionStart(text, text.length, "Lia"))
        }
        for (text in listOf("", "oi", "ana@", "@lia", "@lia ", "@beto", "@ oi")) {
            assertNull(text, mentionStart(text, text.length, "Lia"))
        }
    }

    @Test
    fun `so conta o que vem antes do cursor`() {
        assertEquals(0, mentionStart("@l depois", 2, "Lia"))
        assertNull(mentionStart("oi @l", 2, "Lia"))
    }
}
