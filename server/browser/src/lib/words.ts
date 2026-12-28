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

/** Só emojis, e poucos: aparecem grandes. */
export const isBigEmoji = (text: string) => /^(\p{Extended_Pictographic}|\p{Emoji_Component}){1,12}$/u.test(text) && !/^[\d#*]+$/.test(text) && [...new Intl.Segmenter().segment(text)].length <= 3
