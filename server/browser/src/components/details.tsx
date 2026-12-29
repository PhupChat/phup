import { Link2, MessageCircle, Play, Search, Sparkles, Star, X } from "lucide-react"
import { useEffect, useMemo, useRef, useState, type ReactNode } from "react"

import { Audio, Document, isWeb } from "@/components/message"
import { Avatar, Button, IconButton, useFile } from "@/components/ui"
import type { Shown } from "@/components/viewer"
import type { Person, Shared, SharedItem, Shelf } from "@/lib/protocol"
import { act, files, openChat, shared, startChat, tellProblem, useStore, type ChatItem } from "@/lib/store"
import { cn } from "@/lib/utils"
import { duration, shortWhen } from "@/lib/words"

type Tab = Shelf | "groups"

const TABS: { tab: Tab; label: string; empty: string }[] = [
  { tab: "photos", label: "Mídia", empty: "Nenhuma foto ou vídeo nesta conversa ainda." },
  { tab: "audios", label: "Áudios", empty: "Nenhum áudio nesta conversa ainda." },
  { tab: "links", label: "Links", empty: "Nenhum link nesta conversa ainda." },
  { tab: "files", label: "Arquivos", empty: "Nenhum arquivo nesta conversa ainda." },
  { tab: "groups", label: "Grupos", empty: "Vocês não têm grupos em comum." },
]

type Props = {
  chat: ChatItem
  onClose: () => void
  onFind: () => void
  onView: (shown: Shown) => void
  onJump: (message: string) => void
}

/** Quem é a pessoa ou quem está no grupo, e o que já foi mandado na conversa. */
export function Details({ chat, onClose, onFind, onView, onJump }: Props) {
  const photo = useFile("photo", chat.photo ? { text: chat.photo } : null)
  const alone = chat.group || chat.self
  return (
    <aside
      aria-label={`Detalhes de ${chat.name}`}
      onKeyDown={(event) => event.key === "Escape" && onClose()}
      className="absolute inset-0 z-20 flex flex-col overflow-y-auto border-l bg-card xl:static xl:w-96 xl:shrink-0"
    >
      <div className="sticky top-0 z-10 flex items-center gap-2 bg-card px-4 py-3">
        <h2 className="flex-1 text-lg font-semibold">{chat.group ? "Grupo" : chat.self ? "Seus recados" : "Contato"}</h2>
        <IconButton label="Fechar os detalhes" onClick={onClose}>
          <X />
        </IconButton>
      </div>
      <div className="flex flex-col items-center px-6 pt-2 text-center">
        <button
          type="button"
          disabled={!photo}
          aria-label="Ver a foto"
          onClick={() => photo && onView({ url: photo, video: false, name: "foto.jpg", caption: "" })}
          className="rounded-full outline-none focus-visible:ring-3 focus-visible:ring-ring/50"
        >
          <Avatar name={chat.name} photo={chat.photo} className="size-32 text-5xl" />
        </button>
        <h3 className="mt-4 max-w-full font-heading text-2xl font-semibold break-words">{chat.name}</h3>
        <p className="max-w-full break-words text-muted-foreground">
          {chat.group ? peopleIn(chat.people ?? []) : [chat.own_name, chat.username && `@${chat.username}`].filter(Boolean).join(" · ")}
        </p>
        {chat.closed && <p className="mt-2 text-sm text-destructive">{chat.closed}</p>}
        <div className="mt-5 flex flex-wrap justify-center gap-2">
          <Button quiet className="bg-secondary" onClick={onFind}>
            <Search className="size-4" /> Pesquisar
          </Button>
          {!chat.self && (
            <Button quiet className="bg-secondary" aria-pressed={chat.favorite} onClick={() => act("favorite", { chat: chat.id, on: !chat.favorite })}>
              <Star className={cn("size-4", chat.favorite && "fill-current")} /> {chat.favorite ? "Favorito" : "Favoritar"}
            </Button>
          )}
        </div>
      </div>
      {chat.group && <People people={chat.people ?? []} />}
      <Shelves chat={chat} tabs={TABS.filter(({ tab }) => tab !== "groups" || !alone)} onView={onView} onJump={onJump} />
      {chat.group && <p className="px-6 pb-8 text-sm text-muted-foreground">Para mudar o nome, a foto ou quem participa, use o celular.</p>}
    </aside>
  )
}

function peopleIn(people: Person[]) {
  const count = people.filter((person) => !person.agent).length
  const text = count === 1 ? "1 pessoa" : `${count} pessoas`
  return people.some((person) => person.agent) ? `${text} e um agente de IA` : text
}

const Row = "flex w-full items-center gap-3 rounded-2xl px-3 py-2 text-left outline-none focus-visible:ring-2 focus-visible:ring-ring/50 enabled:hover:bg-muted"

function People({ people }: { people: Person[] }) {
  const [opening, setOpening] = useState(false)
  const talk = (username: string) => {
    setOpening(true)
    startChat(username)
      .catch(tellProblem)
      .finally(() => setOpening(false))
  }
  return (
    <section aria-label="Pessoas" className="mt-6 px-3">
      <h3 className="px-3 pb-1 font-semibold text-muted-foreground">Pessoas</h3>
      {people.map((person, at) => (
        <button
          key={person.username ?? at}
          type="button"
          disabled={opening || person.me || person.agent || !person.username}
          title={person.me || person.agent ? undefined : `Conversar com ${person.name}`}
          onClick={() => person.username && talk(person.username)}
          className={Row}
        >
          <Avatar name={person.name} photo={person.photo} className="size-10 text-base" />
          <span className="min-w-0 flex-1">
            <span className="block truncate font-semibold">{person.me ? "Você" : person.name}</span>
            {person.username && !person.agent && <span className="block truncate text-sm text-muted-foreground">@{person.username}</span>}
          </span>
          {person.admin && <span className="text-sm text-primary">Admin</span>}
          {person.agent && (
            <span className="flex items-center gap-1 text-sm text-primary">
              <Sparkles className="size-3.5" /> Agente de IA
            </span>
          )}
        </button>
      ))}
    </section>
  )
}

type ShelvesProps = Pick<Props, "chat" | "onView" | "onJump"> & { tabs: typeof TABS }

function Shelves({ chat, tabs, onView, onJump }: ShelvesProps) {
  const [tab, setTab] = useState<Tab>("photos")
  const empty = tabs.find((item) => item.tab === tab)?.empty
  return (
    <section aria-label="O que já foi mandado" className="mt-6 flex-1 pb-6">
      <div role="tablist" className="flex gap-1 overflow-x-auto border-b px-4">
        {tabs.map((item) => (
          <button
            key={item.tab}
            type="button"
            role="tab"
            aria-selected={tab === item.tab}
            onClick={() => setTab(item.tab)}
            className={cn(
              "-mb-px shrink-0 border-b-3 px-2 py-2 text-sm font-semibold outline-none focus-visible:bg-accent",
              tab === item.tab ? "border-primary text-primary" : "border-transparent text-muted-foreground hover:text-foreground"
            )}
          >
            {item.label}
          </button>
        ))}
      </div>
      <div role="tabpanel" className="p-3">
        {tab === "groups" ? (
          <CommonGroups chat={chat} empty={empty} />
        ) : (
          <ShelfOf key={tab} chat={chat} shelf={tab} empty={empty} onView={onView} onJump={onJump} />
        )}
      </div>
    </section>
  )
}

const Note = ({ children }: { children: ReactNode }) => <p className="px-3 py-6 text-center text-muted-foreground">{children}</p>

function CommonGroups({ chat, empty }: { chat: ChatItem; empty?: string }) {
  const chats = useStore((state) => state.chats)
  const groups = useMemo(
    () => chats?.filter((other) => chat.username && other.people?.some((person) => person.me) && other.people.some((person) => person.username === chat.username)),
    [chats, chat.username]
  )
  if (!groups?.length) return <Note>{empty}</Note>
  return groups.map((group) => (
    <button key={group.id} type="button" onClick={() => openChat(group.id)} className={Row}>
      <Avatar name={group.name} photo={group.photo} className="size-10 text-base" />
      <span className="min-w-0">
        <span className="block truncate font-semibold">{group.name}</span>
        <span className="block text-sm text-muted-foreground">{peopleIn(group.people ?? [])}</span>
      </span>
    </button>
  ))
}

type ShelfProps = Pick<Props, "chat" | "onView" | "onJump"> & { shelf: Shelf; empty?: string }

function ShelfOf({ chat, shelf, empty, onView, onJump }: ShelfProps) {
  const [list, setList] = useState<Shared | null>(null)
  const [problem, setProblem] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  // Uma mensagem nova pode trazer algo para cá.
  useEffect(() => {
    let current = true
    shared(chat.id, shelf, 0).then(
      (list) => current && setList(list),
      (error: Error) => current && setProblem(error.message)
    )
    return () => {
      current = false
    }
  }, [chat.id, chat.at, shelf])

  const loadMore = async () => {
    if (!list) return
    setBusy(true)
    try {
      const next = await shared(chat.id, shelf, list.items.length)
      setList((now) => (now === list ? { items: [...list.items, ...next.items], more: next.more } : now))
    } catch (error) {
      tellProblem(error)
    } finally {
      setBusy(false)
    }
  }

  if (problem) return <Note>{problem}</Note>
  if (!list) return <Note>Buscando...</Note>
  if (list.items.length === 0) return <Note>{empty}</Note>
  return (
    <>
      <div className={shelf === "photos" ? "grid grid-cols-3 gap-1.5" : "space-y-1"}>
        {list.items.map((item, at) =>
          shelf === "photos" ? (
            <Tile key={item.id} chat={chat.id} item={item} onView={onView} />
          ) : (
            <Entry key={`${item.id}/${at}`} item={item} chat={chat} onJump={onJump}>
              {shelf === "links" ? (
                item.link && <SharedLink chat={chat.id} item={item} />
              ) : shelf === "audios" ? (
                <Audio chat={chat.id} message={item.id} file={item.message.file!} />
              ) : (
                <Document chat={chat.id} message={item.id} file={item.message.file!} />
              )}
            </Entry>
          )
        )}
      </div>
      {list.more && (
        <div className="mt-3 flex justify-center">
          <Button quiet disabled={busy} onClick={() => void loadMore()}>
            {busy ? "Buscando..." : "Ver mais antigos"}
          </Button>
        </div>
      )}
    </>
  )
}

/** Quem mandou e quando, com o caminho para a mensagem. */
function Entry({ item, chat, onJump, children }: { item: SharedItem; chat: ChatItem; onJump: (message: string) => void; children: ReactNode }) {
  const { message } = item
  const who = chat.self ? "" : `${message.mine ? "Você" : (message.author ?? chat.name)}, `
  return (
    <div className="rounded-2xl px-3 py-2 hover:bg-muted">
      <div className="flex items-center justify-between gap-2 text-sm text-muted-foreground">
        <span className="truncate">
          {who}
          {shortWhen(message.at)}
        </span>
        <IconButton label="Ver na conversa" className="-mr-1 size-8" onClick={() => onJump(item.id)}>
          <MessageCircle className="size-4!" />
        </IconButton>
      </div>
      {children}
    </div>
  )
}

/** Uma foto ou um vídeo. Só vem do celular quando está perto de aparecer. */
function Tile({ chat, item, onView }: { chat: string; item: SharedItem; onView: (shown: Shown) => void }) {
  const box = useRef<HTMLButtonElement>(null)
  const [near, setNear] = useState(false)
  const [progress, setProgress] = useState<number | null>(null)
  const video = item.message.kind === "video"
  const picture = useFile("file", near && (!video || item.message.file?.poster) ? { chat, message: item.id, part: video ? "poster" : undefined } : null)

  useEffect(() => {
    const observer = new IntersectionObserver(([entry]) => entry.isIntersecting && setNear(true), { rootMargin: "200px" })
    if (box.current) observer.observe(box.current)
    return () => observer.disconnect()
  }, [])

  const open = async () => {
    if (progress !== null) return
    const shown = { video, name: video ? "video.mp4" : "foto.jpg", caption: item.message.text, message: item.id }
    try {
      setProgress(0)
      onView({ ...shown, url: await files.url("file", { chat, message: item.id }, setProgress) })
    } catch (error) {
      tellProblem(error)
    } finally {
      setProgress(null)
    }
  }
  return (
    <button
      ref={box}
      type="button"
      aria-label={`${video ? "Vídeo" : "Foto"}, ${shortWhen(item.message.at)}`}
      onClick={() => void open()}
      className="relative aspect-square overflow-hidden rounded-lg bg-muted outline-none focus-visible:ring-3 focus-visible:ring-ring"
    >
      {picture && <img src={picture} alt="" className="size-full object-cover" />}
      {video && (
        <span className="absolute bottom-1.5 left-1.5 flex items-center gap-1 rounded-full bg-black/55 px-1.5 text-xs leading-5 text-white">
          <Play className="size-3 fill-current" />
          {duration(item.message.file?.duration_ms ?? 0)}
        </span>
      )}
      {video && progress !== null && (
        <span className="absolute inset-0 flex items-center justify-center bg-black/40 text-sm font-semibold text-white">{Math.round(progress * 100)}%</span>
      )}
    </button>
  )
}

function SharedLink({ chat, item }: { chat: string; item: SharedItem }) {
  const link = item.link!
  const picture = useFile("file", link.picture ? { chat, message: item.id, part: "link" } : null)
  if (!isWeb(link.url)) return null
  return (
    <a href={link.url} target="_blank" rel="noopener noreferrer" className="flex items-center gap-3 py-1">
      <span className="flex size-12 shrink-0 items-center justify-center overflow-hidden rounded-xl bg-primary/12 text-primary">
        {picture ? <img src={picture} alt="" className="size-full object-cover" /> : <Link2 className="size-5" />}
      </span>
      <span className="min-w-0">
        {link.title && <span className="line-clamp-2 font-semibold break-words">{link.title}</span>}
        <span className="block truncate text-sm text-primary">{link.url.replace(/^https?:\/\/(www\.)?/i, "")}</span>
      </span>
    </a>
  )
}
