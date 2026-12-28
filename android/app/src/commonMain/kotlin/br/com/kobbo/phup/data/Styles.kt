package br.com.kobbo.phup.data

import kotlinx.serialization.Serializable

// Por enquanto, só os agentes de IA mandam destaques e respostas prontas. O outro lado está em
// server/src/agents/style.rs.

/** Um trecho com destaque. Um [look] desconhecido, de uma versão mais nova, é ignorado. */
@Serializable
data class StoredStyle(val look: String, val start: Int, val end: Int) {
    companion object {
        const val BOLD = "bold"
        const val ITALIC = "italic"

        /** Uma linha de lista, com o marcador no começo. */
        const val ITEM = "item"
    }
}

/** Um parágrafo ou um item de lista. */
data class TextBlock(
    /** "•" ou "1.", só em listas. */
    val marker: String?,
    val text: String,
    val styles: List<StoredStyle>,
    /** Há uma linha em branco antes dele. */
    val apart: Boolean,
)

/** Os destaques que cabem em [text]. Quem envia pode ter mandado qualquer coisa. */
fun List<StoredStyle>.within(text: String) = take(MAX_STYLES).filter { it.start in 0 until it.end && it.end <= text.length }

/** Separa os itens de lista do resto, para cada um ter o recuo dele. */
fun blocksOf(text: String, styles: List<StoredStyle>): List<TextBlock> {
    val valid = styles.within(text)
    val (items, looks) = valid.partition { it.look == StoredStyle.ITEM }
    val blocks = mutableListOf<TextBlock>()
    var blanks = 0

    fun add(from: Int, to: Int, marker: String?) {
        val inside = looks.mapNotNull {
            val start = maxOf(it.start, from) - from
            val end = minOf(it.end, to) - from
            if (start < end) StoredStyle(it.look, start, end) else null
        }
        blocks += TextBlock(marker, text.substring(from, to), inside, apart = blanks > 1 && blocks.isNotEmpty())
        blanks = 0
    }

    fun addParagraph(from: Int, to: Int) {
        var start = from
        while (start < to && text[start] == '\n') start++
        blanks += start - from
        var end = to
        while (end > start && text[end - 1] == '\n') end--
        if (start == end) return
        add(start, end, marker = null)
        blanks = to - end
    }

    var at = 0
    for (item in items.sortedBy { it.start }) {
        val line = item.start >= at && (item.start == 0 || text[item.start - 1] == '\n') && (item.end == text.length || text[item.end] == '\n')
        val space = text.indexOf(' ', item.start)
        if (!line || space !in item.start + 1..item.start + MAX_MARKER || space + 1 >= item.end) continue
        addParagraph(at, item.start)
        add(space + 1, item.end, marker = text.substring(item.start, space))
        at = item.end
    }
    addParagraph(at, text.length)
    return blocks
}

/** As respostas prontas de uma mensagem, sem o que não cabe em um botão. */
fun cleanSuggestions(all: List<String>): List<String> =
    all.take(MAX_SUGGESTIONS).map { oneLine(it, MAX_SUGGESTION) }.filter { it.isNotEmpty() }.distinct()

/**
 * A mensagem do agente cujas respostas prontas ainda servem: a última pergunta dele, até esta pessoa escrever
 * algo ou passar um dia. Cada um responde por si, então a resposta de outra pessoa não a encerra.
 */
fun StoredChat.openQuestion(now: Long): String? {
    val agents = members.filter { it.active && it.agent != null }.map { it.id }
    if (left || agents.isEmpty()) return null
    for (message in messages.asReversed()) {
        if (!message.isPlain) continue
        if (message.mine || now - message.sentAt > QUESTION_TIME) return null
        if (message.author !in agents) continue
        return message.key.takeIf { message.suggestions.isNotEmpty() }
    }
    return null
}

private const val MAX_STYLES = 300
private const val MAX_MARKER = 3
private const val MAX_SUGGESTIONS = 3
private const val MAX_SUGGESTION = 60
private const val QUESTION_TIME = 24 * 60 * 60 * 1_000L
