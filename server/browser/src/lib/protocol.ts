// O que a página e o celular dizem um ao outro. O outro lado está em BrowserMessages.kt, no app.
// Os dois podem estar em versões diferentes. O celular não manda o que está no valor padrão: por isso os `?`.

export type Fields = {
  chat?: string
  message?: string
  text?: string
  reply_to?: string
  everyone?: boolean
  to?: string[]
  /** Repetir um envio com a mesma chave não manda duas vezes. */
  key?: string
  part?: Part | Shelf
  offset?: number
  file?: Draft
  on?: boolean
}

/** O que listar de uma conversa. */
export type Shelf = "photos" | "audios" | "links" | "files"

/** O que ler de uma mensagem. */
export type Part = "file" | "poster" | "link"

export type Draft = { type: "photo" | "gif" | "file"; name: string; size: number; width?: number; height?: number }

/** O que mudou em uma lista: ficam os primeiros `keep`, seguidos de `ids`. */
export type Change<T> = { keep: number; ids: string[]; items: Record<string, T> }

export type Me = { name: string; username: string | null; photo: string | null }

export type Person = { name: string; username: string | null; photo: string | null; admin?: boolean; me?: boolean; agent?: boolean }

export type Chat = {
  name: string
  username: string | null
  photo: string | null
  group: boolean
  self: boolean
  pinned: boolean
  favorite: boolean
  muted: boolean
  /** Uma mensagem nova merece um aviso, pelas escolhas feitas no celular. */
  alerts: boolean
  hide_text: boolean
  unread: number
  first_unread: string | null
  /** Marcada à mão como não lida, sem mensagem nova. Falta nas versões mais antigas do app. */
  marked_unread?: boolean
  preview: string
  mine: boolean
  at: number
  /** Por que não dá para escrever aqui. */
  closed: string | null
  /** O nome que a pessoa escolheu, se a lista mostra o da agenda do celular. */
  own_name?: string | null
  people?: Person[]
}

export type FileInfo = {
  state: "ready" | "loading" | "waiting" | "gone" | "remote"
  url?: string | null
  name?: string
  size?: number
  aspect?: number
  duration_ms?: number
  waveform?: number[]
  poster?: boolean
  progress?: number | null
}

export type Kind =
  | "text" | "notice" | "unreadable" | "erased" | "audio" | "photo" | "video"
  | "call" | "file" | "sticker" | "gif" | "person" | "location"

/** Um trecho com destaque. Um `look` desconhecido, de uma versão mais nova, é ignorado. */
export type Style = { look: string; start: number; end: number }

export type LinkInfo = { url: string; title: string; description: string; picture: boolean; aspect: number }

export type Message = {
  styles?: Style[]
  /** Respostas prontas à pergunta de um agente de IA. */
  suggestions?: string[]
  kind: Kind
  mine: boolean
  /** O que está escrito ou, no que não é texto, um resumo. */
  text: string
  author: string | null
  at: number
  delivery: "pending" | "sent" | "delivered" | "read" | "failed"
  reply?: { author: string; text: string; id: string | null } | null
  reactions?: { emoji: string; name: string; mine: boolean }[]
  forwarded?: boolean
  edited?: boolean
  editable?: boolean
  forwardable?: boolean
  file?: FileInfo | null
  link?: LinkInfo | null
  place?: { latitude: number; longitude: number; until: number; ended: boolean; name?: string; address?: string } | null
  phones?: string[]
}

/** Até onde uma mensagem chegou para uma pessoa. */
export type Reach = { name: string; photo: string | null; delivery: "sent" | "delivered" | "read"; delivered_at: number | null; read_at: number | null }

export type Found = { chat: string; message: string; excerpt: string; author: string | null; at: number }

export type SharedItem = { id: string; message: Message; link?: LinkInfo | null }

export type Shared = { items: SharedItem[]; more: boolean }

export type Tell =
  | ({ type: "me" } & Me)
  | { type: "chats"; list: Change<Chat> }
  | { type: "typing"; chats: Record<string, string> }
  | { type: "messages"; chat: string; list: Change<Message>; more: boolean }
  | { type: "reply"; id: number; error?: string | null; value?: unknown }
  | { type: "received"; id: number; size: number }

/** O que o servidor diz à página. */
export type Notice =
  | { type: "waiting" }
  | { type: "linked"; payload: string }
  | { type: "phone"; online: boolean }
  | { type: "data"; payload: string }
  | { type: "unlinked" }

// O primeiro byte do que vai dentro de cada pacote.
export const TEXT = 0
export const BYTES = 1
/** Um texto que continua no próximo pacote. */
export const MORE = 2

/** Quanto cabe em um pacote. */
export const PIECE = 44_000

export const applyChange = <T,>(before: Item<T>[], change: Change<T>): Item<T>[] => {
  const known = new Map(before.map((item) => [item.id, item]))
  const now = (id: string) => (id in change.items ? { id, ...change.items[id] } : known.get(id))
  const ids = [...before.slice(0, change.keep).map((item) => item.id), ...change.ids]
  return ids.map(now).filter((item) => item !== undefined)
}

export type Item<T> = T & { id: string }
