package br.com.kobbo.phup.data

/** Quantas cores há para os nomes em um grupo. As cores ficam em `ui/Theme.kt` e, na página, em `lib/tints.ts`. */
const val NAME_TINTS = 8

/**
 * A cor do nome de cada participante, pelo id. Cada um fica com a que sai do próprio nome ou, se outro já a tem, com a
 * próxima livre: até [NAME_TINTS] pessoas, ninguém repete. O Phup no navegador faz a mesma conta em `lib/tints.ts`.
 */
fun GroupInfo.nameTints(): Map<String, Int> {
    val taken = mutableSetOf<Int>()
    return members.filterNot { it.isMe }.sortedWith(compareBy({ it.name }, { it.id })).associate { member ->
        val own = nameTint(member.name)
        val tint = (0 until NAME_TINTS).map { (own + it) % NAME_TINTS }.firstOrNull { it !in taken } ?: own
        taken += tint
        member.id to tint
    }
}

/** A cor que sai só do nome, para quem já não está no grupo. */
fun nameTint(name: String) = name.sumOf { it.code } % NAME_TINTS
