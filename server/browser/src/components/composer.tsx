import { Paperclip, SendHorizontal, Smile, X } from "lucide-react"
import { Popover } from "radix-ui"
import { useEffect, useLayoutEffect, useRef, useState } from "react"

import type { Draft } from "@/components/conversation"
import { Modal } from "@/components/modal"
import { Button, IconButton } from "@/components/ui"
import { shrinkPhoto } from "@/lib/files"
import type { Draft as FileDraft } from "@/lib/protocol"
import { act, sendFile, sendText, typing, type ChatItem } from "@/lib/store"
import { fileSize } from "@/lib/words"

export type Attached = { file: File }

const MAX_TEXT = 4_000
const MAX_CAPTION = 1_000
const MAX_FILE = 100 * 1024 * 1024

/** O que ficou escrito em cada conversa, até a página fechar. */
const drafts = new Map<string, string>()

type Props = { chat: ChatItem; draft: Draft | null; onDone: () => void; attached: Attached | null; onAttach: (attached: Attached | null) => void }

export function Composer({ chat, draft, onDone, attached, onAttach }: Props) {
  const [text, setText] = useState(drafts.get(chat.id) ?? "")
  const field = useRef<HTMLTextAreaElement>(null)
  const picker = useRef<HTMLInputElement>(null)
  const editing = draft?.kind === "edit" ? draft.message : null

  useEffect(() => {
    if (editing) setText(editing.text)
    field.current?.focus()
  }, [draft, editing])
  useEffect(() => {
    if (!editing) drafts.set(chat.id, text)
  }, [chat.id, editing, text])
  useLayoutEffect(() => {
    const element = field.current
    if (!element) return
    element.style.height = "auto"
    element.style.height = `${Math.min(element.scrollHeight, 160)}px`
  }, [text])

  if (chat.closed) return <p className="border-t bg-card px-6 py-5 text-center text-muted-foreground">{chat.closed}</p>

  const cancel = () => {
    if (editing) setText("")
    onDone()
  }
  const submit = () => {
    const words = text.trim()
    if (!words) return
    if (editing) act("edit", { chat: chat.id, message: editing.id, text: words })
    else sendText(chat.id, words, draft?.message.id)
    setText("")
    onDone()
  }
  const insert = (emoji: string) => {
    const element = field.current
    const [from, to] = element ? [element.selectionStart, element.selectionEnd] : [text.length, text.length]
    setText(text.slice(0, from) + emoji + text.slice(to))
    requestAnimationFrame(() => element?.setSelectionRange(from + emoji.length, from + emoji.length))
  }

  return (
    <footer className="bg-wall px-3 pb-3 md:px-8">
      <div className="mx-auto max-w-4xl rounded-3xl bg-card shadow-sm">
        {draft && (
          <div className="flex items-center gap-3 border-b px-5 py-2">
            <div className="min-w-0 flex-1 border-l-3 border-primary pl-3 text-sm">
              <p className="font-semibold text-primary">
                {editing ? "Editando mensagem" : `Respondendo a ${draft.message.mine ? "você" : (draft.message.author ?? chat.name)}`}
              </p>
              <p className="truncate text-muted-foreground">{draft.message.text || "Foto"}</p>
            </div>
            <IconButton label={editing ? "Cancelar edição" : "Cancelar resposta"} onClick={cancel}>
              <X />
            </IconButton>
          </div>
        )}
        <div className="flex items-end gap-1 p-1.5">
          <Emojis onPick={insert} />
          <IconButton label="Enviar foto ou arquivo" disabled={editing !== null} onClick={() => picker.current?.click()}>
            <Paperclip />
          </IconButton>
          <input
            ref={picker}
            type="file"
            hidden
            aria-label="Escolher foto ou arquivo"
            onChange={(event) => {
              const file = event.target.files?.[0]
              event.target.value = "" // para poder escolher o mesmo arquivo de novo
              if (file) onAttach({ file })
            }}
          />
          <textarea
            ref={field}
            rows={1}
            value={text}
            maxLength={MAX_TEXT}
            placeholder="Mensagem"
            aria-label="Mensagem"
            onChange={(event) => {
              setText(event.target.value)
              if (!editing) typing(chat.id)
            }}
            onKeyDown={(event) => {
              if (event.key === "Escape" && draft) cancel()
              // O Enter que confirma um acento ou um ideograma não envia.
              if (event.key !== "Enter" || event.shiftKey || event.nativeEvent.isComposing) return
              event.preventDefault()
              submit()
            }}
            onPaste={(event) => {
              const file = event.clipboardData.files[0]
              if (!file || editing) return
              event.preventDefault()
              onAttach({ file })
            }}
            className="max-h-40 min-h-10 flex-1 resize-none bg-transparent px-2 py-2 outline-none placeholder:text-muted-foreground"
          />
          <IconButton
            label={editing ? "Salvar" : "Enviar"}
            disabled={!text.trim()}
            onClick={submit}
            className="bg-primary text-primary-foreground hover:bg-primary/90 hover:text-primary-foreground"
          >
            <SendHorizontal />
          </IconButton>
        </div>
      </div>
      {attached && (
        <AttachDialog
          file={attached.file}
          onClose={() => onAttach(null)}
          onSend={(content, file, caption) => {
            sendFile(chat.id, content, file, caption, draft?.kind === "reply" ? draft.message.id : undefined)
            onAttach(null)
            onDone()
          }}
        />
      )}
    </footer>
  )
}

type Prepared = { content: Blob; draft: FileDraft; url?: string }

function AttachDialog({ file, onClose, onSend }: { file: File; onClose: () => void; onSend: (content: Blob, draft: FileDraft, caption: string) => void }) {
  const [prepared, setPrepared] = useState<Prepared | null>(null)
  const [caption, setCaption] = useState("")
  const problem = file.size === 0 ? "Este arquivo está vazio." : file.size > MAX_FILE ? `O limite é de ${fileSize(MAX_FILE)}.` : null

  useEffect(() => {
    if (problem) return
    let current = true
    let url: string | undefined
    const asFile = (): Prepared => ({ content: file, draft: { type: "file", name: file.name || "arquivo", size: file.size } })
    const prepare = /^image\/(jpeg|png|webp|avif)$/.test(file.type) ? shrinkPhoto(file).catch(asFile) : Promise.resolve(asFile())
    void prepare.then((ready: Prepared) => {
      if (!current) return
      if (ready.draft.type === "photo") url = URL.createObjectURL(ready.content)
      setPrepared({ ...ready, url })
    })
    return () => {
      current = false
      if (url) URL.revokeObjectURL(url)
    }
  }, [file, problem])

  const photo = prepared?.draft.type === "photo"
  return (
    <Modal title={photo ? "Enviar foto" : "Enviar arquivo"} onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          if (prepared) onSend(prepared.content, prepared.draft, photo ? caption.trim() : "")
        }}
      >
        {prepared?.url ? (
          <img src={prepared.url} alt="" className="mx-auto max-h-80 rounded-2xl" />
        ) : (
          <div className="rounded-2xl bg-muted px-4 py-5">
            <p className="font-semibold break-words">{file.name}</p>
            <p className="text-sm text-muted-foreground">{fileSize(file.size)}</p>
          </div>
        )}
        {photo && (
          <input
            autoFocus
            value={caption}
            onChange={(event) => setCaption(event.target.value)}
            maxLength={MAX_CAPTION}
            placeholder="Legenda"
            aria-label="Legenda"
            className="mt-4 h-11 w-full rounded-xl border border-input bg-background px-4 outline-none focus:border-ring focus:ring-3 focus:ring-ring/30"
          />
        )}
        {problem && (
          <p role="alert" className="mt-3 text-sm text-destructive">
            {problem}
          </p>
        )}
        <div className="mt-6 flex justify-end">
          <Button type="submit" disabled={!prepared || problem !== null}>
            Enviar
          </Button>
        </div>
      </form>
    </Modal>
  )
}

const EMOJIS = [
  ..."😀😁😂🤣😊😇🙂😉😍🥰😘😋😜🤪🤔🤨😐🙄😏😴🤒🥵🥶🤯🥳😎🤓😕😟😮😳🥺😢😭😱😤😡🤬👻💩🙈".matchAll(/./gu),
  ..."👍👎👏🙌🙏🤝💪👋🤙👌🤞🔥✨🎉🎂🎁⭐🌈🌞🌙☕🍕🍺🍷⚽🏆🚗🏠💡📷📌✅❌❓❗💰🎵💬💔💙".matchAll(/./gu),
].map((match) => match[0])

function Emojis({ onPick }: { onPick: (emoji: string) => void }) {
  return (
    <Popover.Root>
      <Popover.Trigger asChild>
        <IconButton label="Emojis">
          <Smile />
        </IconButton>
      </Popover.Trigger>
      <Popover.Portal>
        <Popover.Content side="top" align="start" sideOffset={8} className="z-30 grid grid-cols-10 gap-0.5 rounded-2xl bg-popover p-2 shadow-lg outline-none">
          {["❤️", ...EMOJIS].map((emoji) => (
            <button key={emoji} type="button" onClick={() => onPick(emoji)} className="size-9 rounded-lg text-xl outline-none hover:bg-accent focus-visible:bg-accent">
              {emoji}
            </button>
          ))}
        </Popover.Content>
      </Popover.Portal>
    </Popover.Root>
  )
}
