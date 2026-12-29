import { Download, MessageCircle, X } from "lucide-react"
import { Dialog } from "radix-ui"

import { IconButton } from "@/components/ui"
import { saveFile } from "@/lib/files"

export type Shown = { url: string; video: boolean; name: string; caption: string; message?: string }

/** Uma foto ou um vídeo em tela cheia. */
export function Viewer({ shown, onClose, onJump }: { shown: Shown; onClose: () => void; onJump: (message: string) => void }) {
  return (
    <Dialog.Root open onOpenChange={(open) => !open && onClose()}>
      <Dialog.Portal>
        <Dialog.Content aria-describedby={undefined} className="fixed inset-0 z-50 flex flex-col bg-black/92 text-white outline-none">
          <Dialog.Title className="sr-only">{shown.video ? "Vídeo" : "Foto"}</Dialog.Title>
          <div className="flex justify-end gap-1 p-3">
            {shown.message && (
              <IconButton
                label="Ver na conversa"
                className="text-white hover:bg-white/15 hover:text-white"
                onClick={() => {
                  onClose()
                  onJump(shown.message!)
                }}
              >
                <MessageCircle />
              </IconButton>
            )}
            <IconButton label="Baixar" className="text-white hover:bg-white/15 hover:text-white" onClick={() => saveFile(shown.url, shown.name)}>
              <Download />
            </IconButton>
            <Dialog.Close asChild>
              <IconButton label="Fechar" className="text-white hover:bg-white/15 hover:text-white">
                <X />
              </IconButton>
            </Dialog.Close>
          </div>
          <div className="flex min-h-0 flex-1 items-center justify-center px-4 pb-4" onClick={(event) => event.target === event.currentTarget && onClose()}>
            {shown.video ? (
              <video src={shown.url} controls autoPlay className="max-h-full max-w-full" />
            ) : (
              <img src={shown.url} alt={shown.caption || "Foto"} className="max-h-full max-w-full object-contain" />
            )}
          </div>
          {shown.caption && <p className="px-6 pb-5 text-center">{shown.caption}</p>}
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  )
}
