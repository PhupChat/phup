import type { Style } from "@/lib/protocol"

const time = new Intl.DateTimeFormat("pt-BR", { hour: "2-digit", minute: "2-digit" })
const weekday = new Intl.DateTimeFormat("pt-BR", { weekday: "long" })
const shortDate = new Intl.DateTimeFormat("pt-BR", { day: "2-digit", month: "2-digit", year: "2-digit" })
const longDate = new Intl.DateTimeFormat("pt-BR", { day: "numeric", month: "long", year: "numeric" })

const midnight = (at: number) => new Date(at).setHours(0, 0, 0, 0)
/** Quantos dias atrás, contando pela virada da meia-noite. */
const daysAgo = (at: number) => Math.round((midnight(Date.now()) - midnight(at)) / 86_400_000)

export const clock = (at: number) => time.format(at)
export const sameDay = (a: number, b: number) => midnight(a) === midnight(b)

export function shortWhen(at: number): string {
  const days = daysAgo(at)
  if (days <= 0) return clock(at)
  if (days === 1) return "Ontem"
  return days < 7 ? weekday.format(at).split("-")[0] : shortDate.format(at)
}

export function dayLabel(at: number): string {
  const days = daysAgo(at)
  if (days <= 0) return "Hoje"
  if (days === 1) return "Ontem"
  return days < 7 ? weekday.format(at) : longDate.format(at)
}

export const duration = (millis: number) => `${Math.floor(millis / 60_000)}:${String(Math.floor(millis / 1_000) % 60).padStart(2, "0")}`

export function fileSize(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${Math.round(bytes / 1024)} KB`
  return `${(bytes / 1024 / 1024).toLocaleString("pt-BR", { maximumFractionDigits: 1 })} MB`
}

/** Sem acentos nem maiúsculas, para "jose" achar "José". */
export const plain = (text: string) => text.normalize("NFD").replace(/\p{M}/gu, "").toLowerCase()

export type Span = { text: string; url?: string }

/** Separa os endereços do resto. Só http e https viram link. */
export function spans(text: string): Span[] {
  const all: Span[] = []
  let from = 0
  for (const match of text.matchAll(/https?:\/\/[^\s<>"]+/gi)) {
    // A pontuação do fim da frase não faz parte do endereço.
    const url = match[0].replace(/[.,;:!?)\]}'"]+$/, "")
    if (match.index > from) all.push({ text: text.slice(from, match.index) })
    all.push({ text: url, url })
    from = match.index + url.length
  }
  if (from < text.length) all.push({ text: text.slice(from) })
  return all
}

export type Block = { marker?: string; text: string; styles: Style[]; apart: boolean }

/** Separa os itens de lista do resto, para cada um ter o recuo dele. O celular já conferiu as posições. */
export function blocksOf(text: string, styles: Style[]): Block[] {
  const blocks: Block[] = []
  const looks = styles.filter((style) => style.look !== "item")
  let blanks = 0
  const add = (from: number, to: number, marker?: string) => {
    const inside = looks
      .map((style) => ({ look: style.look, start: Math.max(style.start, from) - from, end: Math.min(style.end, to) - from }))
      .filter((style) => style.start < style.end)
    blocks.push({ marker, text: text.slice(from, to), styles: inside, apart: blanks > 1 && blocks.length > 0 })
    blanks = 0
  }
  const addParagraph = (from: number, to: number) => {
    while (from < to && text[from] === "\n") {
      from++
      blanks++
    }
    let end = to
    while (end > from && text[end - 1] === "\n") end--
    if (from === end) return
    add(from, end)
    blanks = to - end
  }
  let at = 0
  for (const item of styles.filter((style) => style.look === "item").sort((a, b) => a.start - b.start)) {
    const space = text.indexOf(" ", item.start)
    if (item.start < at || space < 0 || space + 1 >= item.end) continue
    addParagraph(at, item.start)
    add(space + 1, item.end, text.slice(item.start, space))
    at = item.end
  }
  addParagraph(at, text.length)
  return blocks
}

export type Piece = Span & { bold: boolean; italic: boolean }

/** Os trechos de um texto, cortados onde muda o destaque ou começa um endereço. */
export function pieces(text: string, styles: Style[]): Piece[] {
  let from = 0
  return spans(text).flatMap((span) => {
    const [start, end] = [from, from + span.text.length]
    from = end
    const edges = styles.flatMap((style) => [style.start, style.end]).filter((edge) => edge > start && edge < end)
    const cuts = [...new Set([start, ...edges, end])].sort((a, b) => a - b)
    const has = (look: string, at: number) => styles.some((style) => style.look === look && style.start <= at && at < style.end)
    return cuts.slice(1).map((cut, index) => ({
      text: text.slice(cuts[index], cut),
      url: span.url,
      bold: has("bold", cuts[index]),
      italic: has("italic", cuts[index]),
    }))
  })
}

/** Só emojis, e poucos: aparecem grandes. */
export const isBigEmoji = (text: string) => /^(\p{Extended_Pictographic}|\p{Emoji_Component}){1,12}$/u.test(text) && !/^[\d#*]+$/.test(text) && [...new Intl.Segmenter().segment(text)].length <= 3

/** Onde começa e acaba cada trecho de `text` que a busca do celular teria achado: o começo de uma palavra. */
export function matches(text: string, query: string): [number, number][] {
  const origins: number[] = []
  let flat = ""
  let at = 0
  for (const letter of text) {
    const simple = plain(letter)
    for (let index = 0; index < simple.length; index++) origins.push(at)
    flat += simple
    at += letter.length
  }
  origins.push(text.length)
  const found: [number, number][] = []
  for (const term of new Set(plain(query).split(/\s+/).filter(Boolean))) {
    const inWord = /^\p{L}/u.test(term)
    for (let from = flat.indexOf(term); from >= 0; from = flat.indexOf(term, from + 1)) {
      if (inWord && from > 0 && /[\p{L}\p{N}]/u.test(flat[from - 1])) continue
      found.push([origins[from], origins[from + term.length]])
    }
  }
  return found
}
