import icon from "@/icone.svg"
import type { Chat, Item } from "@/lib/protocol"

export const canAsk = () => "Notification" in window && Notification.permission === "default"

export const askPermission = () => Notification.requestPermission()

/** Avisa das mensagens novas, seguindo as escolhas de notificação feitas no celular. */
export function announce(before: Item<Chat>[], now: Item<Chat>[], isWatching: (id: string) => boolean, open: (id: string) => void) {
  if (!("Notification" in window) || Notification.permission !== "granted") return
  const known = new Map(before.map((chat) => [chat.id, chat.unread]))
  for (const chat of now) {
    if (chat.unread <= (known.get(chat.id) ?? 0) || !chat.alerts || chat.mine || isWatching(chat.id)) continue
    const notification = new Notification(chat.name, {
      body: chat.hide_text ? "Nova mensagem" : chat.preview,
      tag: chat.id,
      icon,
    })
    notification.onclick = () => {
      window.focus()
      open(chat.id)
      notification.close()
    }
  }
}

export function countInTitle(unread: number) {
  document.title = unread > 0 ? `(${unread}) Phup` : "Phup"
}
