import { BellOff, Check, CheckCheck, LogOut, MessageCirclePlus, Pin, Search, X } from "lucide-react"
import { Dialog } from "radix-ui"
import { useDeferredValue, useEffect, useMemo, useState, type FormEvent } from "react"

import { Avatar, Button, IconButton } from "@/components/ui"
import { Modal } from "@/components/modal"
import { askPermission, canAsk } from "@/lib/alerts"
import type { Found } from "@/lib/protocol"
import { openChat, search, signOut, startChat, useStore, type ChatItem } from "@/lib/store"
import { cn } from "@/lib/utils"
import { plain, shortWhen } from "@/lib/words"

export function ChatList() {
  const me = useStore((state) => state.me)
  const chats = useStore((state) => state.chats)
  const [query, setQuery] = useState("")
  const [dialog, setDialog] = useState<"start" | "leave" | null>(null)
  const found = useFound(query)
  const shown = useMemo(() => {
    const wanted = plain(query.trim())
    return chats?.filter((chat) => !wanted || plain(`${chat.name} ${chat.username ?? ""}`).includes(wanted))
  }, [chats, query])

  return (
    <div className="flex h-full flex-col bg-card">
      <header className="flex items-center gap-3 px-4 pt-4 pb-2">
        <Avatar name={me?.name ?? "Phup"} photo={me?.photo ?? null} className="size-10 text-base" />
        <h1 className="flex-1 truncate text-xl font-semibold">Conversas</h1>
        <IconButton label="Nova conversa" onClick={() => setDialog("start")}>
          <MessageCirclePlus />
        </IconButton>
        <IconButton label="Sair deste navegador" onClick={() => setDialog("leave")}>
          <LogOut />
        </IconButton>
      </header>
      <div className="px-4 py-2">
        <label className="flex h-10 items-center gap-2 rounded-full bg-muted px-4 focus-within:ring-2 focus-within:ring-ring/50">
          <Search className="size-4 text-muted-foreground" />
          <input
            value={query}
            onChange={(event) => setQuery(event.target.value)}
            onKeyDown={(event) => event.key === "Escape" && setQuery("")}
            placeholder="Buscar conversas e mensagens"
            aria-label="Buscar conversas e mensagens"
            className="min-w-0 flex-1 bg-transparent outline-none placeholder:text-muted-foreground"
          />
          {query && (
            <button type="button" aria-label="Limpar a busca" onClick={() => setQuery("")}>
              <X className="size-4 text-muted-foreground" />
            </button>
          )}
        </label>
      </div>
      <Reach />
      <Alerts />
      <nav aria-label="Conversas" className="min-h-0 flex-1 overflow-y-auto px-2 pb-4">
        {!chats && <Loading />}
        {shown?.map((chat) => (
          <ChatRow key={chat.id} chat={chat} />
        ))}
        {chats?.length === 0 && <p className="p-6 text-center text-muted-foreground">Suas conversas aparecem aqui.</p>}
        {found.length > 0 && <h2 className="px-3 pt-5 pb-1 text-sm font-semibold text-muted-foreground">Mensagens</h2>}
        {found.map((item) => (
          <FoundRow key={`${item.chat}/${item.message}`} item={item} chat={chats?.find((chat) => chat.id === item.chat)} />
        ))}
        {query.trim() && shown?.length === 0 && found.length === 0 && <p className="p-6 text-center text-muted-foreground">Nada encontrado.</p>}
      </nav>
      {dialog === "start" && <StartDialog onClose={() => setDialog(null)} />}
      {dialog === "leave" && (
        <Modal title="Sair deste navegador?" onClose={() => setDialog(null)}>
          <p className="text-muted-foreground">As conversas continuam no seu celular. Para voltar a vê-las aqui, será preciso ler um código novo.</p>
          <div className="mt-6 flex justify-end gap-2">
            <Dialog.Close asChild>
              <Button quiet>Cancelar</Button>
            </Dialog.Close>
            <Button onClick={() => void signOut()}>Sair</Button>
          </div>
        </Modal>
      )}
    </div>
  )
}

/** Busca as mensagens no celular, quando a pessoa para de digitar. */
function useFound(query: string): Found[] {
  const [found, setFound] = useState<Found[]>([])
  const text = useDeferredValue(query.trim())
  useEffect(() => {
    let current = true
    if (text.length < 2) {
      setFound([])
      return
    }
    const timer = window.setTimeout(() => {
      search(text).then(
        (found) => current && setFound(found),
        () => undefined
      )
    }, 300)
    return () => {
      current = false
      window.clearTimeout(timer)
    }
  }, [text])
  return found
}

function Reach() {
  const server = useStore((state) => state.server)
  const phone = useStore((state) => state.phone)
  const ready = useStore((state) => state.ready)
  const [slow, setSlow] = useState(false)
  useEffect(() => {
    if (ready) return setSlow(false)
    // Uma troca de rede dura um instante e não precisa de aviso.
    const timer = window.setTimeout(() => setSlow(true), 2_500)
    return () => window.clearTimeout(timer)
  }, [ready])
  if (ready || !slow) return null
  return (
    <div role="status" className="mx-4 mb-2 rounded-2xl bg-[#fff1cf] px-4 py-3 text-sm text-[#5a3f00]">
      <p className="font-semibold">{!server ? "Sem conexão" : phone ? "Falando com o celular..." : "Procurando o seu celular..."}</p>
      <p>
        {!server
          ? "Confira a internet deste computador."
          : "Veja se ele está ligado e com internet. Se demorar, ou se for um iPhone, abra o Phup nele."}
      </p>
    </div>
  )
}

function Alerts() {
  const [asking, setAsking] = useState(canAsk)
  if (!asking) return null
  return (
    <div className="mx-4 mb-2 flex items-center gap-2 rounded-2xl bg-secondary py-1.5 pr-1.5 pl-4 text-sm text-secondary-foreground">
      <p className="flex-1">Quer ser avisado das mensagens novas?</p>
      <Button quiet className="h-9 px-3" onClick={() => void askPermission().then(() => setAsking(false))}>
        Ativar
      </Button>
      <IconButton label="Agora não" className="size-9" onClick={() => setAsking(false)}>
        <X />
      </IconButton>
    </div>
  )
}

const Loading = () => (
  <div aria-label="Buscando as conversas" className="animate-pulse">
    {[0, 1, 2, 3, 4].map((at) => (
      <div key={at} className="flex items-center gap-3 px-3 py-2.5">
        <div className="size-12 rounded-full bg-muted" />
        <div className="flex-1 space-y-2">
          <div className="h-3.5 w-1/3 rounded bg-muted" />
          <div className="h-3 w-2/3 rounded bg-muted" />
        </div>
      </div>
    ))}
  </div>
)

function ChatRow({ chat }: { chat: ChatItem }) {
  const open = useStore((state) => state.open === chat.id)
  const typing = useStore((state) => state.typing[chat.id])
  return (
    <button
      type="button"
      onClick={() => openChat(chat.id)}
      aria-current={open || undefined}
      className={cn(
        "flex w-full items-center gap-3 rounded-2xl px-3 py-2.5 text-left outline-none focus-visible:ring-2 focus-visible:ring-ring/50",
        open ? "bg-accent" : "hover:bg-muted"
      )}
    >
      <Avatar name={chat.name} photo={chat.photo} />
      <span className="min-w-0 flex-1">
        <span className="flex items-baseline gap-2">
          <span className="flex-1 truncate font-semibold">{chat.name}</span>
          {chat.at > 0 && <span className={cn("text-xs", chat.unread ? "font-semibold text-primary" : "text-muted-foreground")}>{shortWhen(chat.at)}</span>}
        </span>
        <span className="flex items-center gap-2 text-sm text-muted-foreground">
          <span className={cn("flex-1 truncate", typing && "text-primary")}>{typing ?? chat.preview}</span>
          {chat.muted && <BellOff aria-label="Silenciada" className="size-3.5" />}
          {chat.pinned && <Pin aria-label="Fixada" className="size-3.5" />}
          {chat.unread > 0 && (
            <span
              className={cn(
                "min-w-5 rounded-full px-1.5 text-center text-xs leading-5 font-semibold",
                chat.muted ? "bg-muted-foreground/30 text-foreground" : "bg-primary text-primary-foreground"
              )}
            >
              {chat.unread}
            </span>
          )}
        </span>
      </span>
    </button>
  )
}

function FoundRow({ item, chat }: { item: Found; chat?: ChatItem }) {
  if (!chat) return null
  return (
    <button
      type="button"
      onClick={() => openChat(item.chat, item.message)}
      className="w-full rounded-2xl px-3 py-2 text-left outline-none hover:bg-muted focus-visible:ring-2 focus-visible:ring-ring/50"
    >
      <span className="flex items-baseline gap-2">
        <span className="flex-1 truncate font-semibold">{chat.name}</span>
        <span className="text-xs text-muted-foreground">{shortWhen(item.at)}</span>
      </span>
      <span className="line-clamp-2 text-sm text-muted-foreground">
        {item.author && `${item.author}: `}
        {item.excerpt}
      </span>
    </button>
  )
}

function StartDialog({ onClose }: { onClose: () => void }) {
  const [name, setName] = useState("")
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const chats = useStore((state) => state.chats)
  const [started, setStarted] = useState<string | null>(null)

  // A conversa nova chega pela lista, um instante depois da resposta.
  useEffect(() => {
    if (!started || !chats?.some((chat) => chat.id === started)) return
    openChat(started)
    onClose()
  }, [started, chats, onClose])

  const submit = async (event: FormEvent) => {
    event.preventDefault()
    setBusy(true)
    setError(null)
    try {
      setStarted(await startChat(name.trim()))
    } catch (error) {
      setError((error as Error).message)
      setBusy(false)
    }
  }
  return (
    <Modal title="Nova conversa" onClose={onClose}>
      <form onSubmit={submit}>
        <label className="block">
          <span className="text-muted-foreground">Nome de usuário da pessoa</span>
          <input
            autoFocus
            required
            value={name}
            onChange={(event) => setName(event.target.value)}
            placeholder="@usuario"
            autoComplete="off"
            className="mt-2 h-11 w-full rounded-xl border border-input bg-background px-4 outline-none focus:border-ring focus:ring-3 focus:ring-ring/30"
          />
        </label>
        {error && (
          <p role="alert" className="mt-2 text-sm text-destructive">
            {error}
          </p>
        )}
        <div className="mt-6 flex justify-end">
          <Button type="submit" disabled={busy || !name.trim()}>
            {busy ? "Abrindo..." : "Abrir conversa"}
          </Button>
        </div>
      </form>
    </Modal>
  )
}

/** Os mesmos sinais do app: enviada, entregue e lida. */
export function Ticks({ delivery }: { delivery: string }) {
  if (delivery === "sent") return <Check aria-label="Enviada" className="size-4" />
  if (delivery === "delivered") return <CheckCheck aria-label="Entregue" className="size-4" />
  if (delivery === "read") return <CheckCheck aria-label="Lida" className="size-4 text-primary" />
  return null
}
