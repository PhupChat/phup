import type { Person } from "@/lib/protocol"

/** As cores dos nomes em um grupo. A lista e a conta são as mesmas do app (`NameTints.kt`), para as cores baterem. */
const TINTS = ["#1550c8", "#a8420f", "#0c7569", "#8a3ab0", "#b3245f", "#4b6b12", "#00708c", "#7d5c00"]

const own = (name: string) => name.split("").reduce((all, char) => all + char.charCodeAt(0), 0) % TINTS.length

/** Cada um fica com a cor do próprio nome ou, se outro já a tem, com a próxima livre. Quem já saiu fica com a do nome. */
export function nameTint(people: Person[], author: string) {
  const taken = new Set<number>()
  const others = people.filter((person) => !person.me).map((person) => person.name)
  for (const name of others.sort()) {
    const free = TINTS.map((_, at) => (own(name) + at) % TINTS.length).find((at) => !taken.has(at)) ?? own(name)
    if (name === author) return TINTS[free]
    taken.add(free)
  }
  return TINTS[own(author)]
}
