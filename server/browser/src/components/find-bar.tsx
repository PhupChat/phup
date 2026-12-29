import { ChevronDown, ChevronUp, Search, X } from "lucide-react"
import { useEffect, useState } from "react"

import { IconButton } from "@/components/ui"
import type { Found } from "@/lib/protocol"
import { openChat, searchIn, tellProblem } from "@/lib/store"

/** O celular para de contar aqui. */
const MOST = 200

/** A pesquisa em uma conversa. Vai da mensagem mais nova para a mais antiga. */
export function FindBar({ chat, query, onQuery, onClose }: { chat: string; query: string; onQuery: (query: string) => void; onClose: () => void }) {
  const [found, setFound] = useState<Found[] | null>(null)
  const [at, setAt] = useState(0)
  const text = query.trim()

  useEffect(() => {
    setFound(null)
    if (!text) return
    let current = true
    // Espera a pessoa parar de digitar.
    const timer = window.setTimeout(() => {
      searchIn(chat, text).then((found) => {
        if (!current) return
        setFound(found)
        setAt(0)
        if (found[0]) openChat(chat, found[0].message)
      }, tellProblem)
    }, 300)
    return () => {
      current = false
      window.clearTimeout(timer)
    }
  }, [chat, text])

  const go = (next: number) => {
    if (!found?.[next]) return
    setAt(next)
    openChat(chat, found[next].message)
  }
  const count = !text ? "" : !found ? "Buscando..." : found.length === 0 ? "Nada encontrado" : `${at + 1} de ${found.length}${found.length >= MOST ? "+" : ""}`
  return (
    <div role="search" className="z-10 flex items-center gap-1 border-b bg-card px-4 py-1.5">
      <Search className="size-4 shrink-0 text-muted-foreground" />
      <input
        autoFocus
        value={query}
        onChange={(event) => onQuery(event.target.value)}
        onKeyDown={(event) => {
          if (event.key === "Escape") onClose()
          if (event.key === "Enter") go(at + (event.shiftKey ? -1 : 1))
        }}
        placeholder="Pesquisar nesta conversa"
        aria-label="Pesquisar nesta conversa"
        className="h-10 min-w-0 flex-1 bg-transparent px-2 outline-none placeholder:text-muted-foreground"
      />
      <span role="status" className="shrink-0 px-2 text-sm text-muted-foreground">
        {count}
      </span>
      <IconButton label="Mais antiga" disabled={!found?.[at + 1]} onClick={() => go(at + 1)}>
        <ChevronUp />
      </IconButton>
      <IconButton label="Mais nova" disabled={!found?.[at - 1]} onClick={() => go(at - 1)}>
        <ChevronDown />
      </IconButton>
      <IconButton label="Fechar a pesquisa" onClick={onClose}>
        <X />
      </IconButton>
    </div>
  )
}
