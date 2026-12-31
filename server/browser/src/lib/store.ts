import { useSyncExternalStore } from "react"

import { announce, countInTitle } from "@/lib/alerts"
import { Files } from "@/lib/files"
import { Link, Refusal, type Piece } from "@/lib/link"
import { applyChange, type Chat, type Draft, type Fields, type Found, type Reach, type Shared, type Shelf, type Item, type Me, type Message, type Tell } from "@/lib/protocol"

export type ChatItem = Item<Chat>
export type MessageItem = Item<Message>

/** Algo escrito aqui que o celular ainda não confirmou. */
export type Outgoing = {
  key: string
  chat: string
  text: string
  at: number
  file?: { name: string; photo?: string; progress: number }
  failed?: string
  /** Só no que falhou. */
  again?: () => void
}

export type State = {
  screen: "starting" | "code" | "linked" | "elsewhere"
  code: string | null
  server: boolean
  phone: boolean
  /** O celular já respondeu nesta visita. */
  ready: boolean
  me: Me | null
  /** `null` até o celular contar pela primeira vez. */
  chats: ChatItem[] | null
  typing: Record<string, string>
  open: string | null
  /** As mensagens da conversa aberta. `null` enquanto elas não chegam. */
  messages: MessageItem[] | null
  more: boolean
  /** Onde ficou a primeira não lida quando a conversa abriu. */
  firstUnread: string | null
  /** A mensagem que a tela deve mostrar em destaque. */
  target: string | null
  outgoing: Outgoing[]
  notice: string | null
}

const empty: State = {
  screen: "starting",
  code: null,
  server: false,
  phone: false,
  ready: false,
  me: null,
  chats: null,
  typing: {},
  open: null,
  messages: null,
  more: false,
  firstUnread: null,
  target: null,
  outgoing: [],
  notice: null,
}

let state = empty
const listeners = new Set<() => void>()

function set(change: Partial<State>) {
  state = { ...state, ...change }
  listeners.forEach((listener) => listener())
}

const subscribe = (listener: () => void) => {
  listeners.add(listener)
  return () => listeners.delete(listener)
}

export const useStore = <T,>(pick: (state: State) => T): T => useSyncExternalStore(subscribe, () => pick(state))

let link: Link | undefined
const askLink = <T = void,>(action: string, fields?: Fields, options?: { repeat?: boolean }) =>
  link ? link.ask<T>(action, fields, options) : Promise.reject(new Refusal("Sem conexão."))

export const files = new Files((action, fields) => askLink<Piece>(action, fields))

// Uma aba por vez

/** O celular fala com uma aba só. Abrir outra não toma o lugar da primeira sem a pessoa pedir. */
export function start(take = false) {
  if (!navigator.locks) return begin()
  void navigator.locks
    .request("phup-navegador", take ? { steal: true } : { ifAvailable: true }, async (lock) => {
      if (!lock) return set({ screen: "elsewhere" })
      begin()
      await new Promise(() => undefined)
    })
    .catch(() => {
      link?.stop()
      link = undefined
      files.clear()
      state = empty
      set({ screen: "elsewhere" })
    })
}

function begin() {
  set({ screen: "starting" })
  link = new Link({
    onCode: (code) => set({ screen: "code", code }),
    onLinked: () => set({ screen: "linked", code: null }),
    onUnlinked: () => {
      files.clear()
      state = empty
      set({ screen: "code" })
      countInTitle(0)
    },
    onReach: (server, phone) => set({ server, phone, ready: state.ready && phone, typing: {} }),
    onReady: () => {
      set({ ready: true })
      if (state.open) void askLink("open", { chat: state.open }).catch(() => undefined)
      looking = ""
      look()
    },
    onTell: hear,
  })
}

function hear(message: Exclude<Tell, { type: "reply" | "received" }>) {
  switch (message.type) {
    case "me":
      return set({ me: { name: message.name, username: message.username, photo: message.photo } })
    case "typing":
      return set({ typing: message.chats })
    case "chats": {
      const before = state.chats
      const chats = applyChange(before ?? [], message.list)
      set({ chats })
      if (state.open && !chats.some((chat) => chat.id === state.open)) closeChat()
      if (starting && chats.some((chat) => chat.id === starting)) openChat(starting)
      if (before) announce(before, chats, isWatching, openChat)
      countInTitle(chats.reduce((sum, chat) => sum + (chat.alerts ? chat.unread : 0), 0))
      return markRead()
    }
    case "messages": {
      if (message.chat !== state.open) return
      // Sobrou de antes de a conversa ser aberta de novo: a lista inteira vem a seguir.
      if (message.list.keep > (state.messages?.length ?? 0)) return
      set({ messages: applyChange(state.messages ?? [], message.list), more: message.more })
      return settle()
    }
  }
}

// A conversa aberta

const isWatching = (chat: string) => state.open === chat && document.visibilityState === "visible" && document.hasFocus()

let looking = ""

/** Conta ao celular qual conversa está à vista, para ele não avisar do que a pessoa já está vendo. */
function look() {
  const chat = state.open && isWatching(state.open) ? state.open : ""
  if (chat !== looking && state.ready) {
    looking = chat
    void askLink("look", { chat }, { repeat: false }).catch(() => undefined)
  }
  markRead()
}

let marked = ""

function markRead() {
  const chat = state.chats?.find((chat) => chat.id === state.open)
  if (!chat || !state.ready || !isWatching(chat.id)) return
  // Já lida: marcá-la de novo como não lida é outro pedido.
  if (!chat.unread && !chat.marked_unread) return void (marked = "")
  // O celular leva um instante para zerar a conta: a mesma mensagem não precisa de dois pedidos.
  const mark = `${chat.id}/${chat.at}/${chat.unread}`
  if (mark === marked) return
  marked = mark
  void askLink("read", { chat: chat.id }).catch(() => undefined)
}

for (const event of ["focus", "blur"]) window.addEventListener(event, look)
document.addEventListener("visibilitychange", look)

export function openChat(id: string, message?: string) {
  if (state.open === id && !message) return
  if (state.open === id && state.messages?.some((item) => item.id === message)) return set({ target: message })
  const chat = state.chats?.find((chat) => chat.id === id)
  if (!chat) return
  starting = null
  // Na mesma conversa, o que está à vista fica até o resto chegar.
  if (state.open === id) set({ firstUnread: null, target: message })
  else set({ open: id, messages: null, more: false, firstUnread: message ? null : chat.first_unread, target: message ?? null })
  askLink("open", { chat: id, message }).then(() => {
    if (!message || state.open !== id || state.target !== message || state.messages?.some((item) => item.id === message)) return
    set({ target: null })
    say("Esta mensagem é antiga demais para aparecer aqui. Veja no celular.")
  }, tellProblem)
  look()
}

export function closeChat() {
  set({ open: null, messages: null, firstUnread: null, target: null })
  look()
}

export const targetShown = () => set({ target: null })

let loadingOlder = false

export async function loadOlder() {
  if (loadingOlder || !state.open || !state.more) return
  loadingOlder = true
  await askLink("older", { chat: state.open }).catch(() => undefined)
  loadingOlder = false
}

// Agir

let noticeTimer = 0

export function say(notice: string | null) {
  window.clearTimeout(noticeTimer)
  set({ notice })
  if (notice) noticeTimer = window.setTimeout(() => set({ notice: null }), 5_000)
}

export const tellProblem = (error: unknown) => say(error instanceof Refusal ? error.message : "Algo deu errado. Tente de novo.")

/** Pede algo ao celular e, se não der certo, mostra o motivo. */
export const act = (action: string, fields: Fields) => void askLink(action, fields).catch(tellProblem)

export const search = (text: string) => askLink<Found[]>("search", { text })
/** Um celular com uma versão anterior busca em todas as conversas. */
export const searchIn = async (chat: string, text: string) => (await askLink<Found[]>("search", { chat, text })).filter((found) => found.chat === chat)
export const shared = (chat: string, part: Shelf, offset: number) => askLink<Shared>("shared", { chat, part, offset })

export const reach = (chat: string, message: string) => askLink<Reach[]>("reach", { chat, message })

/** A conversa pedida, que chega pela lista um instante depois da resposta. */
let starting: string | null = null

export async function startChat(username: string) {
  const id = await askLink<string>("start", { text: username })
  if (state.chats?.some((chat) => chat.id === id)) openChat(id)
  else starting = id
}

let typedAt = 0

export function typing(chat: string) {
  if (!state.ready || Date.now() - typedAt < 3_000) return
  typedAt = Date.now()
  void askLink("typing", { chat }, { repeat: false }).catch(() => undefined)
}

/** O celular já guardou, mas a lista de mensagens chega um instante depois da resposta. */
let settled: string[] = []

function settle() {
  if (settled.length === 0) return
  drop(settled)
  settled = []
}

function drop(keys: string[]) {
  for (const item of state.outgoing) if (keys.includes(item.key) && item.file?.photo) URL.revokeObjectURL(item.file.photo)
  set({ outgoing: state.outgoing.filter((item) => !keys.includes(item.key)) })
}

const update = (key: string, change: (item: Outgoing) => Partial<Outgoing>) =>
  set({ outgoing: state.outgoing.map((item) => (item.key === key ? { ...item, ...change(item) } : item)) })

function follow(item: Outgoing, send: () => Promise<void>) {
  const attempt = () => {
    update(item.key, () => ({ failed: undefined }))
    send().then(
      () => {
        settled.push(item.key)
        window.setTimeout(settle, 400)
      },
      (error) => update(item.key, () => ({ failed: error instanceof Refusal ? error.message : "Não foi enviada.", again: attempt }))
    )
  }
  set({ outgoing: [...state.outgoing, item] })
  attempt()
}

export const giveUp = (key: string) => drop([key])

export function sendText(chat: string, text: string, reply_to?: string) {
  const key = crypto.randomUUID()
  follow({ key, chat, text, at: Date.now() }, () => askLink("send", { chat, text, reply_to, key }))
}

export function sendFile(chat: string, content: Blob, draft: Draft, text: string, reply_to?: string) {
  const key = crypto.randomUUID()
  const photo = draft.type === "file" ? undefined : URL.createObjectURL(content)
  follow({ key, chat, text, at: Date.now(), file: { name: draft.name, photo, progress: 0 } }, () =>
    link
      ? link.upload(content, { chat, text, reply_to, key, file: draft }, (progress) =>
          update(key, (item) => ({ file: item.file && { ...item.file, progress } }))
        )
      : Promise.reject(new Refusal("Sem conexão."))
  )
}

export const forward = (chat: string, message: string, to: string[]) => askLink("forward", { chat, message, to, key: crypto.randomUUID() })

export const signOut = () => link?.signOut()

/** Sair agora perderia o que ainda não chegou ao celular. */
window.addEventListener("beforeunload", (event) => {
  if (state.outgoing.some((item) => !item.failed && !settled.includes(item.key))) event.preventDefault()
})
