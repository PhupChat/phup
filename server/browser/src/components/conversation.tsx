import { ArrowDown, ArrowLeft, Paperclip } from "lucide-react"
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type DragEvent } from "react"

import { Composer, type Attached } from "@/components/composer"
import { ForwardDialog, MessageBubble, OutgoingBubble } from "@/components/message"
import { Viewer, type Shown } from "@/components/viewer"
import { Avatar, IconButton } from "@/components/ui"
import { closeChat, loadOlder, openChat, targetShown, useStore, type ChatItem, type MessageItem } from "@/lib/store"
import { dayLabel, sameDay } from "@/lib/words"

/** O que está sendo respondido ou corrigido. */
export type Draft = { kind: "reply" | "edit"; message: MessageItem }

/** Quão perto do fim conta como estar no fim. */
const NEAR = 80

export function Conversation({ id }: { id: string }) {
  const chat = useStore((state) => state.chats?.find((chat) => chat.id === id))
  const messages = useStore((state) => state.messages)
  const [draft, setDraft] = useState<Draft | null>(null)
  const [forwarding, setForwarding] = useState<MessageItem | null>(null)
  const [viewing, setViewing] = useState<Shown | null>(null)
  const [attached, setAttached] = useState<Attached | null>(null)
  const [dragging, setDragging] = useState(false)
  if (!chat) return null

  const drop = (event: DragEvent) => {
    event.preventDefault()
    setDragging(false)
    const file = event.dataTransfer.files[0]
    if (file && !chat.closed) setAttached({ file })
  }
  return (
    <section
      aria-label={`Conversa com ${chat.name}`}
      className="relative flex h-full flex-col bg-wall"
      onDragOver={(event) => {
        if (!event.dataTransfer.types.includes("Files")) return
        event.preventDefault()
        setDragging(true)
      }}
      onDragLeave={(event) => !event.currentTarget.contains(event.relatedTarget as Node | null) && setDragging(false)}
      onDrop={drop}
    >
      <Header chat={chat} />
      <Messages chat={chat} messages={messages} onDraft={setDraft} onForward={setForwarding} onView={setViewing} />
      <Composer chat={chat} draft={draft} onDone={() => setDraft(null)} attached={attached} onAttach={setAttached} />
      {dragging && !chat.closed && (
        <div className="pointer-events-none absolute inset-3 z-30 flex flex-col items-center justify-center gap-3 rounded-3xl border-2 border-dashed border-primary bg-card/95 text-lg font-semibold">
          <Paperclip className="size-8 text-primary" />
          Solte o arquivo para enviar
        </div>
      )}
      {forwarding && <ForwardDialog chat={chat.id} message={forwarding} onClose={() => setForwarding(null)} />}
      {viewing && <Viewer shown={viewing} onClose={() => setViewing(null)} />}
    </section>
  )
}

function Header({ chat }: { chat: ChatItem }) {
  const typing = useStore((state) => state.typing[chat.id])
  const people = chat.people?.map((person) => (person.me ? "você" : person.name)).join(", ")
  const detail = typing ?? (chat.group ? people : chat.self ? "Só você vê esta conversa" : chat.username && `@${chat.username}`)
  return (
    <header className="z-10 flex items-center gap-3 border-b bg-card px-4 py-2.5">
      <IconButton label="Voltar às conversas" className="-ml-2 md:hidden" onClick={closeChat}>
        <ArrowLeft />
      </IconButton>
      <Avatar name={chat.name} photo={chat.photo} className="size-11" />
      <div className="min-w-0">
        <h2 className="truncate text-lg leading-tight font-semibold">{chat.name}</h2>
        {detail && <p className="truncate text-sm text-muted-foreground">{detail}</p>}
      </div>
    </header>
  )
}

type MessagesProps = {
  chat: ChatItem
  messages: MessageItem[] | null
  onDraft: (draft: Draft) => void
  onForward: (message: MessageItem) => void
  onView: (shown: Shown) => void
}

function Messages({ chat, messages, onDraft, onForward, onView }: MessagesProps) {
  const more = useStore((state) => state.more)
  const firstUnread = useStore((state) => state.firstUnread)
  const target = useStore((state) => state.target)
  const all = useStore((state) => state.outgoing)
  const outgoing = useMemo(() => all.filter((item) => item.chat === chat.id), [all, chat.id])
  const box = useRef<HTMLDivElement>(null)
  /** Onde a leitura estava antes desta mudança: no fim, ou a esta distância dele. */
  const place = useRef<{ atEnd: boolean; first?: string; fromEnd: number }>({ atEnd: true, fromEnd: 0 })
  const [away, setAway] = useState(false)
  const [marked, setMarked] = useState<string | null>(null)
  const loaded = messages !== null

  const remember = useCallback(() => {
    const element = box.current
    if (!element) return
    const fromEnd = element.scrollHeight - element.scrollTop
    const atEnd = fromEnd - element.clientHeight < NEAR
    place.current = { ...place.current, atEnd, fromEnd }
    setAway(!atEnd)
    if (element.scrollTop < 400) void loadOlder()
  }, [])

  // Mensagens que chegam por cima não podem empurrar o que a pessoa está lendo.
  useLayoutEffect(() => {
    const element = box.current
    if (!element || !messages) return
    const first = messages[0]?.id
    if (place.current.atEnd) element.scrollTop = element.scrollHeight
    else if (first !== place.current.first) element.scrollTop = element.scrollHeight - place.current.fromEnd
    place.current = { ...place.current, first, fromEnd: element.scrollHeight - element.scrollTop }
  }, [messages, outgoing])

  // Escrever leva ao fim da conversa.
  const last = outgoing.at(-1)?.key
  useLayoutEffect(() => {
    if (last && box.current) box.current.scrollTop = box.current.scrollHeight
  }, [last])

  // O campo de mensagem cresce e a janela muda de tamanho: quem estava no fim continua nele.
  useEffect(() => {
    const element = box.current
    if (!element) return
    const observer = new ResizeObserver(() => {
      if (place.current.atEnd) element.scrollTop = element.scrollHeight
    })
    observer.observe(element)
    return () => observer.disconnect()
  }, [])

  useLayoutEffect(() => {
    if (!loaded) return
    const divider = document.getElementById("nao-lidas")
    if (divider && !target) divider.scrollIntoView({ block: "center" })
    remember()
    // Só ao abrir.
  }, [loaded])

  useEffect(() => {
    if (!target || !messages?.some((message) => message.id === target)) return
    document.getElementById(`m-${target}`)?.scrollIntoView({ block: "center" })
    setMarked(target)
    targetShown()
    remember()
  }, [target, messages, remember])
  useEffect(() => {
    if (!marked) return
    const timer = window.setTimeout(() => setMarked(null), 1_800)
    return () => window.clearTimeout(timer)
  }, [marked])

  return (
    <div className="relative min-h-0 flex-1">
      <div ref={box} onScroll={remember} tabIndex={-1} className="h-full overflow-y-auto outline-none [overflow-anchor:none]">
        <div className="mx-auto flex min-h-full max-w-4xl flex-col justify-end gap-0.5 px-4 py-4 md:px-8">
          {!messages && <p className="m-auto animate-pulse text-muted-foreground">Buscando as mensagens...</p>}
          {messages && more && <p className="py-3 text-center text-sm text-muted-foreground">Buscando as mais antigas...</p>}
          {messages?.length === 0 && outgoing.length === 0 && <p className="m-auto text-muted-foreground">Nenhuma mensagem ainda.</p>}
          {messages?.map((message, at) => {
            const before = messages[at - 1]
            const newDay = !before || !sameDay(before.at, message.at)
            const follows = !newDay && before.mine === message.mine && before.author === message.author && before.kind !== "notice" && firstUnread !== message.id
            return (
              <div key={message.id} id={`m-${message.id}`} className="flex flex-col">
                {newDay && <Divider text={dayLabel(message.at)} />}
                {firstUnread === message.id && <Divider id="nao-lidas" text="Mensagens não lidas" strong />}
                <MessageBubble
                  chat={chat}
                  message={message}
                  follows={follows}
                  marked={marked === message.id}
                  onDraft={onDraft}
                  onForward={onForward}
                  onView={onView}
                  onJump={(id) => openChat(chat.id, id)}
                />
              </div>
            )
          })}
          {messages && outgoing.map((item) => <OutgoingBubble key={item.key} item={item} />)}
        </div>
      </div>
      {away && (
        <IconButton
          label="Ir para a última mensagem"
          className="absolute right-5 bottom-3 bg-card shadow-md"
          onClick={() => box.current?.scrollTo({ top: box.current.scrollHeight, behavior: "smooth" })}
        >
          <ArrowDown />
        </IconButton>
      )}
    </div>
  )
}

function Divider({ text, id, strong }: { text: string; id?: string; strong?: boolean }) {
  return (
    <p id={id} className="my-3 self-center rounded-full bg-card px-3.5 py-1 text-sm shadow-xs">
      <span className={strong ? "font-semibold text-primary" : "text-muted-foreground"}>{text}</span>
    </p>
  )
}
