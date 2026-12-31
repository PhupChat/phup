import { useEffect, useState } from "react"

import { Ticks } from "@/components/chat-list"
import { Modal } from "@/components/modal"
import { Avatar } from "@/components/ui"
import { Refusal } from "@/lib/link"
import type { Reach } from "@/lib/protocol"
import { reach, type ChatItem, type MessageItem } from "@/lib/store"
import { clock, dayLabel } from "@/lib/words"

const when = (at: number) => `${dayLabel(at)} às ${clock(at)}`

/** A quem a mensagem chegou, quem a leu e quando. */
export function ReachDialog({ chat, message, onClose }: { chat: ChatItem; message: MessageItem; onClose: () => void }) {
  const [people, setPeople] = useState<Reach[] | null>(null)
  const [problem, setProblem] = useState<string | null>(null)
  useEffect(() => {
    let open = true
    reach(chat.id, message.id).then(
      (found) => open && setPeople(found),
      (error: unknown) => open && setProblem(error instanceof Refusal ? error.message : "Algo deu errado. Tente de novo.")
    )
    return () => void (open = false)
  }, [chat.id, message.id])
  const one = chat.group ? undefined : people?.[0]
  return (
    <Modal title="Dados da mensagem" onClose={onClose}>
      <p className="mb-4 line-clamp-3 rounded-2xl bg-mine px-3 py-2 break-words">{message.text}</p>
      {!people && <p className="text-muted-foreground">{problem ?? "Carregando..."}</p>}
      {one && (
        <>
          <Step title="Lida" delivery="read" done={one.delivery === "read"} at={one.read_at} />
          <Step title="Entregue" delivery="delivered" done={one.delivery !== "sent"} at={one.delivered_at} />
        </>
      )}
      {people && chat.group && (
        <>
          <People title="Lida por" delivery="read" people={people} />
          <People title="Entregue a" delivery="delivered" people={people} />
          <People title="Ainda não chegou a" delivery="sent" people={people} />
        </>
      )}
      {people && <p className="mt-4 text-sm text-muted-foreground">Quem desligou a confirmação de leitura aparece só como entregue. Se você desligou a sua, também não vê quem leu.</p>}
    </Modal>
  )
}

function Step({ title, delivery, done, at }: { title: string; delivery: Reach["delivery"]; done: boolean; at: number | null }) {
  return (
    <div className="flex items-center gap-3 py-2">
      <div className="flex-1">
        <h3 className="font-semibold">{title}</h3>
        <p className="text-sm text-muted-foreground">{!done ? "Ainda não" : at ? when(at) : "Sem o horário"}</p>
      </div>
      <Ticks delivery={delivery} />
    </div>
  )
}

/** Cada pessoa aparece só no ponto mais adiantado a que chegou. */
function People({ title, delivery, people }: { title: string; delivery: Reach["delivery"]; people: Reach[] }) {
  const time = (person: Reach) => (delivery === "read" ? person.read_at : delivery === "delivered" ? person.delivered_at : null)
  const shown = people.filter((person) => person.delivery === delivery).sort((a, b) => (time(a) ?? Infinity) - (time(b) ?? Infinity) || a.name.localeCompare(b.name))
  if (!shown.length) return null
  return (
    <section className="mt-3">
      <h3 className="flex items-center justify-between font-semibold">
        {title}
        <Ticks delivery={delivery} />
      </h3>
      {shown.map((person, index) => (
        <div key={index} className="flex items-center gap-3 py-1.5">
          <Avatar name={person.name} photo={person.photo} className="size-10 text-base" />
          <div className="min-w-0">
            <p className="truncate font-semibold">{person.name}</p>
            {time(person) && <p className="text-sm text-muted-foreground">{when(time(person)!)}</p>}
          </div>
        </div>
      ))}
    </section>
  )
}
