package br.com.kobbo.phup.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** O que a busca lê em uma mensagem. Sem `else`, para um tipo novo não ficar de fora sem ninguém notar. */
val Content.searchable: List<String>
    get() = when (this) {
        is Content.Text -> listOfNotNull(text, link?.title)
        is Content.Photo -> listOf(caption)
        is Content.Video -> listOf(caption)
        is Content.File -> listOf(name)
        // O número também sem espaços nem traços, como muita gente escreve.
        is Content.Person -> listOf(contact.name) + contact.phones + contact.phones.map { phone -> phone.filter { it.isDigit() } }
        is Content.Location -> listOf(name, address).filter { it.isNotEmpty() }
        is Content.Audio, is Content.Call, is Content.Erased, is Content.Gif,
        is Content.Notice, is Content.Pass, is Content.Sticker, is Content.Unreadable -> emptyList()
    }

/**
 * O que a pessoa procura. Uma mensagem serve se tem o começo de todas as palavras, em qualquer ordem,
 * sem contar acentos nem maiúsculas.
 */
data class SearchQuery(private val terms: List<String>) {
    val isEmpty get() = terms.isEmpty()

    fun matches(message: Message): Boolean {
        if (isEmpty) return false
        val texts = message.content.searchable.map { plain(it) }
        return terms.all { term -> texts.any { it.placeOf(term, 0) >= 0 } }
    }

    /** Os trechos encontrados em [text], em ordem e sem se sobrepor. */
    fun highlights(text: String): List<IntRange> {
        val origins = mutableListOf<Int>()
        val plain = plain(text, origins)
        val found = terms.flatMap { term ->
            generateSequence(plain.placeOf(term, 0).takeIf { it >= 0 }) { last -> plain.placeOf(term, last + 1).takeIf { it >= 0 } }.map { at ->
                val last = at + term.length - 1
                // Até a letra seguinte, para levar junto o acento que alguns teclados escrevem separado.
                val end = (origins.getOrNull(last + 1) ?: text.length).coerceAtLeast(origins[last] + 1)
                origins[at] until end
            }
        }.sortedBy { it.first }
        return found.fold(emptyList()) { merged, next ->
            val previous = merged.lastOrNull()
            if (previous == null || next.first > previous.last) merged + listOf(next)
            else merged.dropLast(1) + listOf(previous.first..maxOf(previous.last, next.last))
        }
    }

    /** O pedaço da mensagem que mostra o que foi encontrado, em uma linha. */
    fun excerpt(message: Message): String {
        val texts = message.content.searchable
        val text = (texts.firstOrNull { highlights(it).isNotEmpty() } ?: texts.firstOrNull().orEmpty()).replace('\n', ' ')
        val start = highlights(text).firstOrNull()?.first ?: 0
        if (start <= LEAD) return text
        val space = text.indexOf(' ', start - LEAD)
        return "…" + text.substring(if (space in 0 until start) space + 1 else start)
    }

    companion object {
        /** Quanto do texto aparece antes do que foi encontrado. */
        private const val LEAD = 24

        fun of(text: String) = SearchQuery(plain(text).split(' ', '\n').filter { it.isNotEmpty() }.distinct())
    }
}

class Found(val chat: Chat, val message: Message)

/** As mensagens que servem, da mais nova para a mais antiga. */
suspend fun List<Chat>.search(query: SearchQuery): List<Found> {
    if (query.isEmpty) return emptyList()
    return flatMap { chat ->
        currentCoroutineContext().ensureActive()
        chat.messages.asReversed().filter(query::matches).map { Found(chat, it) }
    }.sortedByDescending { it.message.sentAt }
}

/** Onde [term] aparece a partir de [from]. Letras só valem no começo de uma palavra; o resto, em qualquer lugar. */
private fun String.placeOf(term: String, from: Int): Int {
    var at = indexOf(term, from)
    while (at > 0 && term[0].isLetter() && this[at - 1].isLetterOrDigit()) at = indexOf(term, at + 1)
    return at
}

/** Quase tudo o que se escreve em português cabe aqui, e separar os acentos letra a letra é lento. */
private val common = Array(0x250) { withoutAccents(it.toChar().lowercase()) }

/** Em minúsculas e sem acentos. [origins] recebe de que lugar de [text] veio cada letra. */
private fun plain(text: String, origins: MutableList<Int>? = null) = buildString(text.length) {
    text.forEachIndexed { index, letter ->
        val before = length
        when {
            letter.code < common.size -> append(common[letter.code])
            letter.isSurrogate() -> append(letter)
            else -> append(withoutAccents(letter.lowercase()))
        }
        if (origins != null) repeat(length - before) { origins += index }
    }
}
