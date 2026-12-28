import type { Piece } from "@/lib/link"
import { join, text, type Bytes } from "@/lib/bytes"
import { PIECE, type Draft, type Fields } from "@/lib/protocol"

type Ask = (action: string, fields: Fields) => Promise<Piece>

/** Quantos pedaços pedir ao mesmo tempo. */
const AHEAD = 6
/** Quantos arquivos buscar ao mesmo tempo, para as mensagens continuarem passando. */
const MAX_BUSY = 3
/** Quanto guardar na memória, para não buscar de novo o que acabou de ser visto. */
const MAX_KEPT = 200 * 1024 * 1024

const starts = (bytes: Bytes, at: number, mark: string) => text(bytes.subarray(at, at + mark.length)) === mark

/**
 * O tipo sai do conteúdo e só se for um destes. O que alguém manda nunca abre como página, e o nome do
 * arquivo não decide nada.
 */
function typeOf(bytes: Bytes): string {
  if (bytes[0] === 0xff && bytes[1] === 0xd8) return "image/jpeg"
  if (bytes[0] === 0x89 && starts(bytes, 1, "PNG")) return "image/png"
  if (starts(bytes, 0, "GIF8")) return "image/gif"
  if (starts(bytes, 0, "RIFF") && starts(bytes, 8, "WEBP")) return "image/webp"
  if (starts(bytes, 4, "ftypM4A")) return "audio/mp4"
  if (starts(bytes, 4, "ftyp")) return "video/mp4"
  if (bytes[0] === 0x1a && bytes[1] === 0x45 && bytes[2] === 0xdf && bytes[3] === 0xa3) return "video/webm"
  if (starts(bytes, 0, "OggS")) return "audio/ogg"
  return "application/octet-stream"
}

/** Os arquivos que o celular entregou a esta página. Vivem na memória e somem com ela. */
export class Files {
  private readonly kept = new Map<string, { size: number; url: string }>()
  private readonly loading = new Map<string, Promise<string>>()
  private readonly queue: (() => void)[] = []
  private busy = 0

  constructor(private readonly ask: Ask) {}

  /** Um endereço que só vale nesta página. */
  url(action: "photo" | "file", fields: Fields, onProgress?: (part: number) => void): Promise<string> {
    const name = [action, fields.chat, fields.message, fields.part, fields.text].join("/")
    const known = this.kept.get(name)
    if (known) {
      // Volta para o fim da fila de quem sai.
      this.kept.delete(name)
      this.kept.set(name, known)
      return Promise.resolve(known.url)
    }
    const started = this.loading.get(name)
    if (started) return started
    const loading = this.turn(() => this.fetch(action, fields, onProgress))
      .then((blob) => {
        const url = URL.createObjectURL(blob)
        this.keep(name, blob.size, url)
        return url
      })
      .finally(() => this.loading.delete(name))
    this.loading.set(name, loading)
    return loading
  }

  clear() {
    for (const { url } of this.kept.values()) URL.revokeObjectURL(url)
    this.kept.clear()
  }

  private keep(name: string, size: number, url: string) {
    this.kept.set(name, { size, url })
    let total = [...this.kept.values()].reduce((sum, file) => sum + file.size, 0)
    for (const [old, file] of this.kept) {
      if (total <= MAX_KEPT || old === name) break
      this.kept.delete(old)
      URL.revokeObjectURL(file.url)
      total -= file.size
    }
  }

  private async turn<T>(act: () => Promise<T>): Promise<T> {
    if (this.busy >= MAX_BUSY) await new Promise<void>((resolve) => this.queue.push(resolve))
    this.busy++
    try {
      return await act()
    } finally {
      this.busy--
      this.queue.shift()?.()
    }
  }

  private async fetch(action: string, fields: Fields, onProgress?: (part: number) => void): Promise<Blob> {
    const first = await this.ask(action, { ...fields, offset: 0 })
    const parts: Bytes[] = [first.content]
    let done = first.content.length
    const step = first.content.length || PIECE
    const missing: number[] = []
    for (let at = step; at < first.size; at += step) missing.push(at)
    onProgress?.(done / first.size)
    const worker = async () => {
      for (let at = missing.shift(); at !== undefined; at = missing.shift()) {
        const piece = await this.ask(action, { ...fields, offset: at })
        parts[at / step] = piece.content
        done += piece.content.length
        onProgress?.(done / first.size)
      }
    }
    await Promise.all(Array.from({ length: AHEAD }, worker))
    return new Blob(parts, { type: typeOf(join(first.content.subarray(0, 16))) })
  }
}

/** Baixa sem nunca abrir: até uma página HTML vira só um arquivo na pasta de downloads. */
export function saveFile(url: string, name: string) {
  const link = document.createElement("a")
  link.href = url
  link.download = name
  link.click()
}

const MAX_SIDE = 1600

/** Refaz a foto em um tamanho menor. O que a câmera grava junto, como o lugar, não vai. */
export async function shrinkPhoto(file: File): Promise<{ content: Blob; draft: Draft }> {
  const image = await createImageBitmap(file)
  const scale = Math.min(1, MAX_SIDE / Math.max(image.width, image.height))
  const canvas = document.createElement("canvas")
  canvas.width = Math.max(1, Math.round(image.width * scale))
  canvas.height = Math.max(1, Math.round(image.height * scale))
  const context = canvas.getContext("2d")!
  context.fillStyle = "#fff" // o JPEG não tem transparência
  context.fillRect(0, 0, canvas.width, canvas.height)
  context.drawImage(image, 0, 0, canvas.width, canvas.height)
  image.close()
  const content = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, "image/jpeg", 0.85))
  if (!content) throw new Error("A foto não pôde ser lida.")
  return { content, draft: { type: "photo", name: "foto.jpg", size: content.size, width: canvas.width, height: canvas.height } }
}
