import { ChatList } from "@/components/chat-list"
import { Conversation } from "@/components/conversation"
import { Code, Elsewhere, OnPhone, Starting } from "@/components/welcome"
import { onPhone } from "@/lib/device"
import { useStore } from "@/lib/store"
import { cn } from "@/lib/utils"

export function App() {
  const screen = useStore((state) => state.screen)
  if (onPhone) return <OnPhone />
  if (screen === "starting") return <Starting />
  if (screen === "elsewhere") return <Elsewhere />
  if (screen === "code") return <Code />
  return <Chats />
}

function Chats() {
  const open = useStore((state) => state.open)
  const notice = useStore((state) => state.notice)
  return (
    <div className="flex h-dvh overflow-hidden">
      {/* Em uma janela estreita, uma coisa de cada vez. */}
      <div className={cn("w-full shrink-0 border-r md:w-88 lg:w-96", open && "max-md:hidden")}>
        <ChatList />
      </div>
      <main className={cn("min-w-0 flex-1", !open && "max-md:hidden")}>{open ? <Conversation key={open} id={open} /> : <Nothing />}</main>
      <div role="status" className="pointer-events-none fixed inset-x-0 bottom-24 z-50 flex justify-center px-4">
        {notice && <p className="rounded-xl bg-foreground px-4 py-2.5 text-sm text-background shadow-lg">{notice}</p>}
      </div>
    </div>
  )
}

function Nothing() {
  return (
    <div className="flex h-full flex-col items-center justify-center gap-2 bg-wall px-8 text-center">
      <h2 className="text-2xl font-semibold">Phup no navegador</h2>
      <p className="max-w-sm text-muted-foreground">
        Escolha uma conversa. Elas continuam só no seu celular, que precisa ficar ligado e com internet.
      </p>
    </div>
  )
}
