package br.com.kobbo.phup.data

/** O nome sem o "(IA)", como as pessoas o chamam. */
val GroupMember.callName get() = name.removeSuffix("(IA)").trim()

/** Onde começa o @ que a pessoa está escrevendo antes de [cursor], se ele ainda pode virar [name]. */
fun mentionStart(text: CharSequence, cursor: Int, name: String): Int? {
    val at = text.take(cursor).lastIndexOf('@')
    if (at < 0 || (at > 0 && text[at - 1].isLetterOrDigit())) return null
    val typed = text.substring(at + 1, cursor)
    return at.takeIf { typed.length < name.length && withoutAccents(name).startsWith(withoutAccents(typed), ignoreCase = true) }
}
