import { Ban, Check, ChevronDown, Clock, Copy, CornerUpLeft, Download, FileText, Forward, Info, MapPin, Pause, Pencil, Phone, Play, Trash2, UserRound } from "lucide-react"
import { DropdownMenu } from "radix-ui"
import { memo, useEffect, useRef, useState, type ReactNode } from "react"

import { Ticks } from "@/components/chat-list"
import type { Draft } from "@/components/conversation"
import { Modal } from "@/components/modal"
import { Avatar, Button, useFile } from "@/components/ui"
import type { Shown } from "@/components/viewer"
import { saveFile } from "@/lib/files"
import type { FileInfo, Style } from "@/lib/protocol"
import { act, files, forward, giveUp, say, sendText, tellProblem, useStore, type ChatItem, type MessageItem, type Outgoing } from "@/lib/store"
import { cn } from "@/lib/utils"
import { blocksOf, clock, duration, fileSize, isBigEmoji, pieces, plain } from "@/lib/words"

const QUICK = ["❤️", "😂", "👍", "😮", "😢", "🙏"]
const EDIT_WINDOW = 15 * 60_000

type Props = {
  chat: ChatItem
  message: MessageItem
  /** Da mesma pessoa que a anterior: o nome não se repete. */
  follows: boolean
  /** De quem escreveu, na primeira mensagem de uma pessoa em um grupo. */
  photo: string | null
  /** A cor do nome de quem escreveu, junto com a foto. */
  tint?: string
  marked: boolean
  onDraft: (draft: Draft) => void
  onForward: (message: MessageItem) => void
  onReach: (message: MessageItem) => void
  onView: (shown: Shown) => void
  onJump: (id: string) => void
}

export const MessageBubble = memo(
  function MessageBubble({ chat, message, follows, photo, tint, marked, onDraft, onForward, onReach, onView, onJump }: Props) {
    const { kind, mine } = message
    if (kind === "notice") return <p className="my-1.5 max-w-lg self-center rounded-2xl bg-card/70 px-4 py-1.5 text-center text-sm text-muted-foreground">{message.text}</p>
    const bare = kind === "sticker" || (kind === "text" && !message.reply && isBigEmoji(message.text))
    const inGroup = chat.group && !mine && !!message.author
    return (
      <div
        className={cn(
          "group relative flex max-w-[85%] flex-col md:max-w-[75%]",
          mine ? "items-end self-end" : "items-start self-start",
          follows ? "mt-0.5" : "mt-2.5",
          inGroup && "pl-10"
        )}
      >
        {inGroup && !follows && <Avatar name={message.author!} photo={photo} tint={tint} className="absolute top-0 left-0 size-8 text-sm" />}
        <div
          className={cn(
            "relative max-w-full rounded-2xl text-[0.95rem] transition-shadow",
            !bare && "px-3 py-2 shadow-xs",
            !bare && (mine ? "rounded-br-md bg-mine" : cn("bg-card", !inGroup ? "rounded-bl-md" : !follows && "rounded-tl-md")),
            marked && "ring-3 ring-primary"
          )}
        >
          {inGroup && !follows && (
            <p className="mb-0.5 text-sm font-semibold dark:brightness-150" style={{ color: tint }}>
              {message.author}
            </p>
          )}
          {message.forwarded && (
            <p className="mb-0.5 flex items-center gap-1 text-xs text-muted-foreground">
              <Forward className="size-3" /> Encaminhada
            </p>
          )}
          {message.reply && <Quote reply={message.reply} onJump={onJump} />}
          <Body chat={chat.id} message={message} big={bare} onView={onView} />
          <Footer message={message} />
          <Actions chat={chat} message={message} onDraft={onDraft} onForward={onForward} onReach={onReach} />
        </div>
        <Reactions chat={chat.id} message={message} />
        {!!message.suggestions?.length && !chat.closed && <Suggestions chat={chat.id} message={message} />}
      </div>
    )
  },
  // Cada mudança na lista refaz os objetos só do que mudou.
  (before, now) =>
    before.message === now.message &&
    before.follows === now.follows &&
    before.photo === now.photo &&
    before.tint === now.tint &&
    before.marked === now.marked &&
    before.chat.closed === now.chat.closed &&
    before.chat.self === now.chat.self
)

function Quote({ reply, onJump }: { reply: NonNullable<MessageItem["reply"]>; onJump: (id: string) => void }) {
  return (
    <button
      type="button"
      disabled={!reply.id}
      onClick={() => reply.id && onJump(reply.id)}
      className="mb-1.5 block w-full rounded-lg border-l-3 border-primary bg-foreground/5 px-2.5 py-1.5 text-left text-sm"
    >
      <span className="block font-semibold text-primary">{reply.author}</span>
      <span className="line-clamp-2 break-words text-muted-foreground">{reply.text}</span>
    </button>
  )
}

function Footer({ message }: { message: MessageItem }) {
  return (
    <p className="mt-0.5 flex items-center justify-end gap-1 text-xs text-muted-foreground">
      {message.edited && <span>Editada</span>}
      <span>{clock(message.at)}</span>
      {message.mine && message.delivery === "pending" && <Clock aria-label="Enviando" className="size-3" />}
      {message.mine && message.delivery === "failed" && <span className="font-semibold text-destructive">Não enviada</span>}
      {message.mine && <Ticks delivery={message.delivery} />}
    </p>
  )
}

function Reactions({ chat, message }: { chat: string; message: MessageItem }) {
  if (!message.reactions?.length) return null
  const all = Map.groupBy(message.reactions, (reaction) => reaction.emoji)
  return (
    <div className="z-1 -mt-1.5 flex flex-wrap gap-1 px-2">
      {[...all].map(([emoji, people]) => {
        const mine = people.some((reaction) => reaction.mine)
        const names = people.map((reaction) => (reaction.mine ? "Você" : reaction.name)).join(", ")
        return (
          <button
            key={emoji}
            type="button"
            title={names}
            aria-label={`${emoji}: ${names}`}
            aria-pressed={mine}
            onClick={() => act("react", { chat, message: message.id, text: mine ? "" : emoji })}
            className={cn("rounded-full border bg-card px-2 py-0.5 text-sm shadow-xs", mine && "border-primary")}
          >
            {emoji}
            {people.length > 1 && <span className="ml-1 text-xs text-muted-foreground">{people.length}</span>}
          </button>
        )
      })}
    </div>
  )
}

export function Words({ text, styles = [] }: { text: string; styles?: Style[] }) {
  return (
    <span data-words className="break-words whitespace-pre-wrap">
      {pieces(text, styles).map((piece, at) => {
        const look = cn(piece.bold && "font-semibold", piece.italic && "italic")
        return piece.url ? (
          <a key={at} href={piece.url} target="_blank" rel="noopener noreferrer" className={cn("text-primary underline underline-offset-2", look)}>
            {piece.text}
          </a>
        ) : look ? (
          <span key={at} className={look}>
            {piece.text}
          </span>
        ) : (
          piece.text
        )
      })}
    </span>
  )
}

/** Um texto com listas e destaques. */
function Styled({ text, styles }: { text: string; styles: Style[] }) {
  return blocksOf(text, styles).map(({ marker, apart, ...block }, at) => (
    <div key={at} className={cn("flex gap-1.5", at > 0 && (apart ? "mt-2.5" : "mt-1"))}>
      {marker && <span className={cn("shrink-0 text-right font-semibold text-primary", marker === "•" ? "min-w-2.5" : "min-w-5")}>{marker}</span>}
      <div className="min-w-0">
        <Words {...block} />
      </div>
    </div>
  ))
}

/** Um toque envia a resposta pronta. */
function Suggestions({ chat, message }: { chat: string; message: MessageItem }) {
  return (
    <div className="mt-1.5 flex flex-wrap gap-2">
      {message.suggestions?.map((text) => (
        <button
          key={text}
          type="button"
          onClick={() => sendText(chat, text, message.id)}
          className="min-h-10 rounded-full border-[1.5px] border-primary bg-card px-4 py-1.5 text-left text-sm font-semibold text-primary outline-none hover:bg-accent focus-visible:ring-3 focus-visible:ring-ring/50"
        >
          {text}
        </button>
      ))}
    </div>
  )
}

function Body({ chat, message, big, onView }: { chat: string; message: MessageItem; big: boolean; onView: (shown: Shown) => void }) {
  const { kind, text, file } = message
  switch (kind) {
    case "text":
      return (
        <>
          {message.link && <LinkCard chat={chat} message={message.id} link={message.link} />}
          {big ? <span className="text-5xl leading-tight">{text}</span> : message.styles?.length ? <Styled text={text} styles={message.styles} /> : <Words text={text} />}
        </>
      )
    case "photo":
    case "gif":
    case "sticker":
    case "video":
      return (
        <>
          {file && <Picture chat={chat} message={message} file={file} onView={onView} />}
          {(kind === "photo" || kind === "video") && text && (
            <p className="mt-1.5">
              <Words text={text} />
            </p>
          )}
        </>
      )
    case "audio":
      return file ? <Audio chat={chat} message={message.id} file={file} /> : null
    case "file":
      return file ? <Document chat={chat} message={message.id} file={file} /> : null
    case "location":
      return message.place ? <Place text={text} place={message.place} /> : null
    case "person":
      return (
        <Line icon={<UserRound />}>
          <p className="font-semibold">{text}</p>
          {message.phones?.map((phone) => (
            <p key={phone} className="text-sm text-muted-foreground select-all">
              {phone}
            </p>
          ))}
        </Line>
      )
    case "call":
      return (
        <Line icon={<Phone />}>
          <p>{text}</p>
        </Line>
      )
    default:
      return (
        <p className="flex items-center gap-1.5 text-muted-foreground italic">
          <Ban className="size-4 shrink-0" />
          {text}
        </p>
      )
  }
}

const Line = ({ icon, children }: { icon: ReactNode; children: ReactNode }) => (
  <div className="flex min-w-48 items-center gap-3 py-1 [&>span>svg]:size-5">
    <span className="flex size-10 shrink-0 items-center justify-center rounded-full bg-primary/12 text-primary">{icon}</span>
    <div className="min-w-0">{children}</div>
  </div>
)

const GONE = "Não está mais disponível"

function Picture({ chat, message, file, onView }: { chat: string; message: MessageItem; file: FileInfo; onView: (shown: Shown) => void }) {
  const video = message.kind === "video"
  const ready = file.state === "ready"
  const loaded = useFile("file", video ? (file.poster ? { chat, message: message.id, part: "poster" } : null) : ready ? { chat, message: message.id } : null)
  const [progress, setProgress] = useState<number | null>(null)
  // Um GIF que ainda está no Klipy vem de lá, como no app.
  const url = loaded ?? (file.state === "remote" && file.url?.startsWith("https://") ? file.url : null)
  const aspect = Math.min(Math.max(file.aspect ?? 1, 0.5), 2.2)
  const small = message.kind === "sticker"

  const open = async () => {
    if (!ready) return file.state === "waiting" ? act("download", { chat, message: message.id }) : undefined
    if (!video) {
      if (url && !small) onView({ url, video, name: "foto.jpg", caption: message.text })
      return
    }
    try {
      setProgress(0)
      onView({ url: await files.url("file", { chat, message: message.id }, setProgress), video, name: "video.mp4", caption: message.text })
    } catch (error) {
      tellProblem(error)
    } finally {
      setProgress(null)
    }
  }
  const label = { photo: "Foto", video: "Vídeo", gif: "GIF", sticker: "Sticker" }[message.kind as string] ?? ""
  const note =
    progress !== null ? `${Math.round(progress * 100)}%`
    : file.state === "gone" ? GONE
    : file.state === "loading" ? (file.progress != null ? `${Math.round(file.progress * 100)}% no celular` : "Chegando ao celular...")
    : file.state === "waiting" ? `Baixar${file.size ? ` (${fileSize(file.size)})` : ""}`
    : null
  return (
    <button
      type="button"
      aria-label={note ? `${label}: ${note}` : `Abrir ${label}`}
      onClick={() => void open()}
      className={cn("relative block max-w-full overflow-hidden rounded-xl outline-none focus-visible:ring-3 focus-visible:ring-ring", small ? "w-36" : "bg-foreground/8")}
      style={small ? { aspectRatio: 1 } : { aspectRatio: aspect, width: aspect < 1 ? 340 * aspect : 340 }}
    >
      {url && <img src={url} alt="" className={cn("size-full", small ? "object-contain" : "object-cover")} />}
      {video && !note && (
        <span className="absolute inset-0 flex items-center justify-center">
          <span className="flex size-14 items-center justify-center rounded-full bg-black/55 text-white">
            <Play className="ml-0.5 size-6 fill-current" />
          </span>
        </span>
      )}
      {video && !!file.duration_ms && <span className="absolute bottom-2 left-2 rounded-full bg-black/55 px-2 text-xs leading-5 text-white">{duration(file.duration_ms)}</span>}
      {note && (
        <span className="absolute inset-0 flex items-center justify-center p-3">
          <span className="rounded-full bg-black/55 px-3 py-1.5 text-center text-sm text-white">{note}</span>
        </span>
      )}
    </button>
  )
}

/** O áudio que está tocando: outro que comece o faz parar. */
let playing: HTMLAudioElement | null = null

export function Audio({ chat, message, file }: { chat: string; message: string; file: FileInfo }) {
  const player = useRef<HTMLAudioElement | null>(null)
  const [state, setState] = useState<"stopped" | "loading" | "playing">("stopped")
  const [at, setAt] = useState(0)
  const total = file.duration_ms || 1
  useEffect(() => () => player.current?.pause(), [])

  const toggle = async () => {
    if (state === "playing") return player.current?.pause()
    if (file.state === "waiting") return act("download", { chat, message })
    if (file.state !== "ready") return
    try {
      if (!player.current) {
        setState("loading")
        const audio = new window.Audio(await files.url("file", { chat, message }))
        audio.onplay = () => setState("playing")
        audio.onpause = () => setState("stopped")
        audio.onended = () => setAt(0)
        audio.ontimeupdate = () => setAt(audio.currentTime * 1_000)
        player.current = audio
      }
      playing?.pause()
      playing = player.current
      await player.current.play()
    } catch (error) {
      setState("stopped")
      tellProblem(error)
    }
  }
  const bars = file.waveform?.length ? file.waveform : Array<number>(36).fill(30)
  const highest = Math.max(...bars, 1)
  return (
    <div className="flex w-64 max-w-full items-center gap-3 py-1">
      <button
        type="button"
        aria-label={state === "playing" ? "Pausar" : "Ouvir"}
        disabled={state === "loading" || file.state === "gone"}
        onClick={() => void toggle()}
        className="flex size-11 shrink-0 items-center justify-center rounded-full bg-primary text-primary-foreground outline-none focus-visible:ring-3 focus-visible:ring-ring/50 disabled:opacity-50"
      >
        {state === "playing" ? <Pause className="size-5 fill-current" /> : <Play className="ml-0.5 size-5 fill-current" />}
      </button>
      <div className="min-w-0 flex-1">
        <div
          aria-hidden
          className="flex h-8 cursor-pointer items-center gap-0.5"
          onClick={(event) => {
            const box = event.currentTarget.getBoundingClientRect()
            if (player.current) player.current.currentTime = (((event.clientX - box.left) / box.width) * total) / 1_000
          }}
        >
          {bars.map((bar, index) => (
            <span
              key={index}
              className={cn("flex-1 rounded-full", index / bars.length < at / total ? "bg-primary" : "bg-foreground/25")}
              style={{ height: `${Math.max(12, (bar / highest) * 100)}%` }}
            />
          ))}
        </div>
        <p className="text-xs text-muted-foreground">
          {file.state === "gone" ? GONE : file.state === "loading" ? "Chegando ao celular..." : duration(at > 0 ? at : total)}
        </p>
      </div>
    </div>
  )
}

export function Document({ chat, message, file }: { chat: string; message: string; file: FileInfo }) {
  const [progress, setProgress] = useState<number | null>(null)
  const name = file.name || "arquivo"
  const open = async () => {
    if (progress !== null || file.state === "gone" || file.state === "loading") return
    if (file.state !== "ready") return act("download", { chat, message })
    try {
      setProgress(0)
      saveFile(await files.url("file", { chat, message }, setProgress), name)
    } catch (error) {
      tellProblem(error)
    } finally {
      setProgress(null)
    }
  }
  const size = file.size ? fileSize(file.size) : ""
  const note =
    progress !== null ? `Baixando, ${Math.round(progress * 100)}%`
    : file.state === "gone" ? GONE
    : file.state === "loading" ? "Chegando ao celular..."
    : file.state === "waiting" ? `Baixar no celular${size && `, ${size}`}`
    : size
  return (
    <button type="button" onClick={() => void open()} aria-label={`Baixar ${name}`} className="flex w-72 max-w-full items-center gap-3 py-1 text-left">
      <span className="flex size-11 shrink-0 items-center justify-center rounded-xl bg-primary/12 text-primary">
        <FileText className="size-5" />
      </span>
      <span className="min-w-0 flex-1">
        <span className="line-clamp-2 font-semibold break-words">{name}</span>
        <span className="block text-sm text-muted-foreground">{note}</span>
      </span>
      <Download className="size-5 shrink-0 text-muted-foreground" />
    </button>
  )
}

function Place({ text, place }: { text: string; place: NonNullable<MessageItem["place"]> }) {
  const where = `${place.latitude},${place.longitude}`
  return (
    <Line icon={<MapPin />}>
      <p className="font-semibold">{place.name || text}</p>
      {place.address && <p className="text-sm text-muted-foreground">{place.address}</p>}
      {place.until > 0 && <p className="text-sm text-muted-foreground">{place.ended ? "Encerrada" : `Até ${clock(place.until)}`}</p>}
      <a
        href={`https://www.openstreetmap.org/?mlat=${place.latitude}&mlon=${place.longitude}#map=16/${where.replace(",", "/")}`}
        target="_blank"
        rel="noopener noreferrer"
        className="text-sm text-primary underline underline-offset-2"
      >
        Ver no mapa
      </a>
    </Line>
  )
}

export const isWeb = (url: string) => /^https?:\/\//i.test(url)

function LinkCard({ chat, message, link }: { chat: string; message: string; link: NonNullable<MessageItem["link"]> }) {
  const picture = useFile("file", link.picture ? { chat, message, part: "link" } : null)
  if (!isWeb(link.url)) return null
  return (
    <a href={link.url} target="_blank" rel="noopener noreferrer" className="mb-1.5 block w-80 max-w-full overflow-hidden rounded-xl bg-foreground/5">
      {link.picture && (
        <span className="block bg-foreground/8" style={{ aspectRatio: Math.min(Math.max(link.aspect, 1), 2.2) }}>
          {picture && <img src={picture} alt="" className="size-full object-cover" />}
        </span>
      )}
      <span className="block px-3 py-2">
        <span className="line-clamp-2 font-semibold">{link.title}</span>
        {link.description && <span className="line-clamp-2 text-sm text-muted-foreground">{link.description}</span>}
      </span>
    </a>
  )
}

export const quotable = (message: MessageItem) => !["call", "erased", "unreadable"].includes(message.kind) && message.delivery !== "pending" && message.delivery !== "failed"

function Actions({ chat, message, onDraft, onForward, onReach }: Pick<Props, "chat" | "message" | "onDraft" | "onForward" | "onReach">) {
  const canQuote = quotable(message) && !chat.closed
  const copy = message.text && ["text", "photo", "video"].includes(message.kind)
  const canReach = message.mine && !chat.self && !["call", "erased", "notice"].includes(message.kind) && ["sent", "delivered", "read"].includes(message.delivery)
  const erase = (everyone: boolean) => act("erase", { chat: chat.id, message: message.id, everyone })
  const item = "flex cursor-default items-center gap-3 rounded-lg px-3 py-2 outline-none data-highlighted:bg-accent [&_svg]:size-4"
  return (
    <DropdownMenu.Root>
      <DropdownMenu.Trigger asChild>
        <button
          type="button"
          aria-label="Opções da mensagem"
          className="absolute top-1 right-1 flex size-7 items-center justify-center rounded-full bg-card text-muted-foreground opacity-0 shadow-sm outline-none group-hover:opacity-100 focus-visible:opacity-100 focus-visible:ring-2 focus-visible:ring-ring data-[state=open]:opacity-100"
        >
          <ChevronDown className="size-4" />
        </button>
      </DropdownMenu.Trigger>
      <DropdownMenu.Portal>
        {/* O foco volta ao campo de mensagem quando a pessoa vai responder ou editar. */}
        <DropdownMenu.Content align="end" sideOffset={4} onCloseAutoFocus={(event) => event.preventDefault()} className="z-30 min-w-52 rounded-2xl bg-popover p-1.5 shadow-lg">
          {canQuote && (
            <div className="flex justify-between px-1 pb-1">
              {QUICK.map((emoji) => {
                const mine = message.reactions?.some((reaction) => reaction.mine && reaction.emoji === emoji)
                return (
                  <DropdownMenu.Item
                    key={emoji}
                    aria-label={mine ? `Tirar ${emoji}` : `Reagir com ${emoji}`}
                    onSelect={() => act("react", { chat: chat.id, message: message.id, text: mine ? "" : emoji })}
                    className={cn("flex size-9 cursor-default items-center justify-center rounded-full text-xl outline-none data-highlighted:bg-accent", mine && "bg-secondary")}
                  >
                    {emoji}
                  </DropdownMenu.Item>
                )
              })}
            </div>
          )}
          {canQuote && (
            <DropdownMenu.Item className={item} onSelect={() => onDraft({ kind: "reply", message })}>
              <CornerUpLeft /> Responder
            </DropdownMenu.Item>
          )}
          {copy && (
            <DropdownMenu.Item className={item} onSelect={() => void navigator.clipboard.writeText(message.text).then(() => say("Texto copiado"), tellProblem)}>
              <Copy /> Copiar
            </DropdownMenu.Item>
          )}
          {message.forwardable && (
            <DropdownMenu.Item className={item} onSelect={() => onForward(message)}>
              <Forward /> Encaminhar
            </DropdownMenu.Item>
          )}
          {message.editable && !chat.closed && Date.now() - message.at < EDIT_WINDOW && (
            <DropdownMenu.Item className={item} onSelect={() => onDraft({ kind: "edit", message })}>
              <Pencil /> Editar
            </DropdownMenu.Item>
          )}
          {canReach && (
            <DropdownMenu.Item className={item} onSelect={() => onReach(message)}>
              <Info /> Dados da mensagem
            </DropdownMenu.Item>
          )}
          <DropdownMenu.Item className={cn(item, "text-destructive")} onSelect={() => erase(false)}>
            <Trash2 /> Apagar para mim
          </DropdownMenu.Item>
          {message.mine && !chat.self && message.kind !== "call" && message.kind !== "erased" && (
            <DropdownMenu.Item className={cn(item, "text-destructive")} onSelect={() => erase(true)}>
              <Trash2 /> Apagar para todos
            </DropdownMenu.Item>
          )}
        </DropdownMenu.Content>
      </DropdownMenu.Portal>
    </DropdownMenu.Root>
  )
}

/** O que foi escrito aqui e ainda não chegou ao celular. */
export function OutgoingBubble({ item }: { item: Outgoing }) {
  return (
    <div className="mt-0.5 flex max-w-[85%] flex-col items-end self-end md:max-w-[75%]">
      <div className="max-w-full rounded-2xl rounded-br-md bg-mine px-3 py-2 text-[0.95rem] opacity-80 shadow-xs">
        {item.file?.photo && <img src={item.file.photo} alt="" className="mb-1.5 max-h-80 max-w-full rounded-xl" />}
        {item.file && !item.file.photo && <p className="font-semibold break-words">{item.file.name}</p>}
        {item.text && <Words text={item.text} />}
        <p className="mt-0.5 flex items-center justify-end gap-1 text-xs text-muted-foreground">
          {item.file && !item.failed && `${Math.round(item.file.progress * 100)}% `}
          <Clock aria-label="Esperando o celular" className="size-3" />
        </p>
      </div>
      {item.failed && (
        <p role="alert" className="mt-1 text-right text-sm text-destructive">
          {item.failed}{" "}
          <button type="button" className="font-semibold underline" onClick={item.again}>
            Tentar de novo
          </button>{" "}
          <button type="button" className="font-semibold underline" onClick={() => giveUp(item.key)}>
            Descartar
          </button>
        </p>
      )}
    </div>
  )
}

const MAX_FORWARD = 5

export function ForwardDialog({ chat, message, onClose }: { chat: string; message: MessageItem; onClose: () => void }) {
  const chats = useStore((state) => state.chats) ?? []
  const [query, setQuery] = useState("")
  const [chosen, setChosen] = useState<string[]>([])
  const wanted = plain(query.trim())
  const shown = chats.filter((item) => !item.closed && plain(item.name).includes(wanted))
  const send = () => {
    forward(chat, message.id, chosen).then(() => say("Mensagem encaminhada"), tellProblem)
    onClose()
  }
  return (
    <Modal title="Encaminhar" onClose={onClose}>
      <input
        autoFocus
        value={query}
        onChange={(event) => setQuery(event.target.value)}
        placeholder="Buscar conversas"
        aria-label="Buscar conversas"
        className="h-11 w-full rounded-xl border border-input bg-background px-4 outline-none focus:border-ring focus:ring-3 focus:ring-ring/30"
      />
      <div className="my-3 max-h-80 overflow-y-auto">
        {shown.map((item) => {
          const on = chosen.includes(item.id)
          return (
            <button
              key={item.id}
              type="button"
              role="checkbox"
              aria-checked={on}
              disabled={!on && chosen.length >= MAX_FORWARD}
              onClick={() => setChosen(on ? chosen.filter((id) => id !== item.id) : [...chosen, item.id])}
              className="flex w-full items-center gap-3 rounded-xl px-2 py-2 text-left hover:bg-muted disabled:opacity-50"
            >
              <Avatar name={item.name} photo={item.photo} className="size-10 text-base" />
              <span className="flex-1 truncate font-semibold">{item.name}</span>
              <span className={cn("flex size-6 items-center justify-center rounded-full border-2", on ? "border-primary bg-primary text-primary-foreground" : "border-input")}>
                {on && <Check className="size-4" />}
              </span>
            </button>
          )
        })}
      </div>
      <div className="flex items-center justify-between gap-4">
        <p className="text-sm text-muted-foreground">Até {MAX_FORWARD} conversas</p>
        <Button disabled={chosen.length === 0} onClick={send}>
          Encaminhar
        </Button>
      </div>
    </Modal>
  )
}
