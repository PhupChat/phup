import { fromBase64, join, number, random, readNumber, text, toBase64, toBase64Url, utf8, type Bytes } from "@/lib/bytes"
import { AGAIN, DATA, openLetter, Visit, WELCOME } from "@/lib/cipher"
import { browserName } from "@/lib/device"
import { BYTES, MORE, PIECE, TEXT, type Draft, type Fields, type Notice, type Tell } from "@/lib/protocol"
import * as saved from "@/lib/saved"

/** Um pedido que não deu certo, com um texto pronto para mostrar. */
export class Refusal extends Error {}

export type Piece = { size: number; content: Bytes }

type Asked = {
  action: string
  fields: Fields
  /** Pode ser repetido depois de uma queda sem fazer nada duas vezes. */
  repeat: boolean
  resolve: (value: unknown) => void
  reject: (error: Refusal) => void
  /** Quanto o celular já guardou de um arquivo enviado. */
  onReceived?: (size: number) => void
}

export type Events = {
  /** O texto do QR code, ou `null` enquanto não há um que possa ser lido. */
  onCode: (code: string | null) => void
  /** Há um celular ligado a esta página. */
  onLinked: () => void
  onUnlinked: () => void
  /** A página está falando com o servidor, e o celular também. */
  onReach: (server: boolean, phone: boolean) => void
  /** Uma visita nova começou: o celular vai contar tudo de novo. */
  onReady: () => void
  onTell: (message: Exclude<Tell, { type: "reply" | "received" }>) => void
}

/** Se o celular não responde ao cumprimento, algo se perdeu no caminho. */
const GREETING = 8_000
/** De quanto em quanto tempo pedir ao servidor que acorde o celular, com a página à vista. */
const CALL = 20_000
/** Quantos pacotes de um arquivo podem estar a caminho ao mesmo tempo. */
const AHEAD = 4

/** A conversa com o celular, que passa pelo servidor. */
export class Link {
  private socket?: WebSocket
  private link?: saved.Saved
  /** O código que está na tela, à espera de um celular. */
  private code?: { id: string; token: string; secret: Bytes }
  private visit?: Visit
  private stopped = false
  private phone = false
  private wait = 1_000
  private retry?: number
  private greeting?: number
  private readonly calling: number
  private lastId = 0
  private readonly asked = new Map<number, Asked>()
  /** Os pedaços de um texto que ainda não chegou inteiro. */
  private words: Bytes[] = []
  // O WebCrypto responde depois, e os pacotes não podem trocar de ordem.
  private incoming: Promise<unknown> = Promise.resolve()
  private outgoing: Promise<unknown> = Promise.resolve()

  constructor(private readonly events: Events) {
    window.addEventListener("online", this.hurry)
    document.addEventListener("visibilitychange", this.hurry)
    this.calling = window.setInterval(this.call, CALL)
    void this.start()
  }

  private async start() {
    try {
      this.link = await saved.load()
    } catch {
      // Uma janela anônima pode não ter onde guardar: a ligação vale até fechar a página.
    }
    if (this.link) this.events.onLinked()
    this.connect()
  }

  /** Outra aba tomou o lugar desta. */
  stop() {
    this.stopped = true
    window.clearTimeout(this.retry)
    window.clearTimeout(this.greeting)
    window.clearInterval(this.calling)
    window.removeEventListener("online", this.hurry)
    document.removeEventListener("visibilitychange", this.hurry)
    this.socket?.close()
  }

  private connect() {
    if (this.stopped || this.socket) return
    const socket = new WebSocket(`${location.origin.replace("http", "ws")}/v1/browser`)
    this.socket = socket
    socket.onopen = () => {
      if (this.link) return this.say({ type: "resume", id: this.link.id, token: this.link.token })
      this.code = {
        id: crypto.randomUUID(),
        token: toBase64Url(random(32)),
        secret: random(32),
      }
      this.say({ type: "wait", id: this.code.id, token: this.code.token })
    }
    socket.onmessage = (event) => {
      const notice: Notice = JSON.parse(event.data)
      this.incoming = this.incoming.then(() => (this.socket === socket ? this.hear(notice) : undefined)).catch(console.error)
    }
    socket.onclose = () => {
      if (this.socket !== socket) return
      this.socket = undefined
      this.leave()
      this.phone = false
      this.events.onReach(false, false)
      if (!this.link) this.events.onCode(null)
      this.reconnect()
    }
  }

  private reconnect() {
    if (this.stopped) return
    window.clearTimeout(this.retry)
    this.retry = window.setTimeout(() => {
      // Ninguém está olhando para o código: um novo só aparece quando a página voltar à vista.
      if (!this.link && document.hidden) return
      this.connect()
    }, this.wait)
    this.wait = Math.min(this.wait * 2, 30_000)
  }

  private readonly hurry = () => {
    if (document.hidden) return
    this.call()
    if (this.stopped || this.socket) return
    this.wait = 1_000
    window.clearTimeout(this.retry)
    this.connect()
  }

  private readonly call = () => {
    if (this.link && this.socket?.readyState === WebSocket.OPEN && !this.phone && !document.hidden) this.say({ type: "call" })
  }

  private say(message: object) {
    if (this.socket?.readyState === WebSocket.OPEN) this.socket.send(JSON.stringify(message))
  }

  private async hear(notice: Notice) {
    switch (notice.type) {
      case "waiting":
        this.wait = 1_000
        if (this.code) this.events.onCode(`https://phup.com.br/web#${this.code.id}.${toBase64Url(this.code.secret)}`)
        break
      case "linked": {
        if (!this.code) return
        const { id, token, secret } = this.code
        const letter = await openLetter(id, secret, fromBase64(notice.payload))
        this.code = undefined
        this.link = { id, token, key: letter.key }
        await saved.save(this.link).catch(() => undefined)
        this.events.onLinked()
        break
      }
      case "phone":
        this.wait = 1_000
        this.phone = notice.online
        this.leave()
        this.events.onReach(true, notice.online)
        if (notice.online) await this.greet()
        break
      case "data":
        await this.receive(fromBase64(notice.payload))
        break
      case "unlinked":
        await this.unlinked()
        break
    }
  }

  private async unlinked() {
    this.link = undefined
    this.leave()
    for (const [, asked] of this.asked) asked.reject(new Refusal("Este navegador foi desconectado."))
    this.asked.clear()
    await saved.forget().catch(() => undefined)
    this.events.onUnlinked()
    this.socket?.close()
  }

  /** Sair por aqui: o celular é avisado pelo servidor. */
  async signOut() {
    this.say({ type: "unlink" })
    await this.unlinked()
  }

  // A visita

  private leave() {
    window.clearTimeout(this.greeting)
    this.visit = undefined
    this.words = []
    for (const [id, asked] of this.asked) {
      if (asked.repeat) continue
      this.asked.delete(id)
      asked.reject(new Refusal("A conexão com o celular caiu. Tente de novo."))
    }
  }

  private async greet() {
    if (!this.link) return
    this.leave()
    const visit = new Visit(this.link.id, this.link.key)
    this.visit = visit
    this.greeting = window.setTimeout(() => {
      if (this.visit === visit && !visit.ready) void this.greet()
    }, GREETING)
    this.sendPacket(await visit.hello(browserName()))
  }

  private sendPacket(packet: Bytes) {
    this.say({ type: "data", payload: toBase64(packet) })
  }

  private async receive(packet: Bytes) {
    const visit = this.visit
    if (packet[0] === AGAIN) return this.greet()
    if (!visit) return
    if (packet[0] === WELCOME && !visit.ready) {
      try {
        await visit.welcome(packet)
      } catch {
        return // resposta a um cumprimento anterior
      }
      window.clearTimeout(this.greeting)
      this.events.onReady()
      for (const [id, asked] of this.asked) this.sendAsk(id, asked)
    } else if (packet[0] === DATA && visit.ready) {
      let plain: Bytes
      try {
        plain = await visit.open(packet)
      } catch {
        return this.greet()
      }
      this.read(plain)
    }
  }

  private read(plain: Bytes) {
    if (plain[0] === BYTES) {
      const id = readNumber(plain.subarray(1, 5))
      const asked = this.asked.get(id)
      this.asked.delete(id)
      asked?.resolve({ size: readNumber(plain.subarray(5, 13)), content: plain.slice(13) } satisfies Piece)
      return
    }
    // Uma letra pode se partir entre dois pacotes, então os bytes se juntam antes de virar texto.
    this.words.push(plain.slice(1))
    if (plain[0] === MORE) return
    if (plain[0] !== TEXT) return
    const message: Tell = JSON.parse(text(join(...this.words)))
    this.words = []
    if (message.type === "reply") {
      const asked = this.asked.get(message.id)
      this.asked.delete(message.id)
      if (message.error) asked?.reject(new Refusal(message.error))
      else asked?.resolve(message.value)
    } else if (message.type === "received") {
      this.asked.get(message.id)?.onReceived?.(message.size)
    } else {
      this.events.onTell(message)
    }
  }

  private seal(plain: Bytes) {
    const visit = this.visit
    this.outgoing = this.outgoing
      .then(async () => {
        if (!visit?.ready || this.visit !== visit) return
        const packet = await visit.seal(plain)
        if (this.visit === visit) this.sendPacket(packet)
      })
      .catch(console.error)
  }

  private sendAsk(id: number, { action, fields }: Pick<Asked, "action" | "fields">) {
    this.seal(join(Uint8Array.of(TEXT), utf8(JSON.stringify({ id, action, ...fields }))))
  }

  /** Pede algo ao celular. Se ele está fora do ar, o pedido espera por ele. */
  ask<T = void>(action: string, fields: Fields = {}, options: { repeat?: boolean } = {}): Promise<T> {
    return new Promise<unknown>((resolve, reject) => {
      const id = ++this.lastId
      const asked = { action, fields, repeat: options.repeat ?? true, resolve, reject }
      if (!this.visit?.ready && !asked.repeat) return reject(new Refusal("O celular está fora do ar."))
      this.asked.set(id, asked)
      if (this.visit?.ready) this.sendAsk(id, asked)
    }) as Promise<T>
  }

  /** Manda um arquivo em pedaços, sem encher o caminho: o próximo sai quando o celular guarda um anterior. */
  upload(content: Blob, fields: Fields & { file: Draft }, onProgress: (part: number) => void): Promise<void> {
    return new Promise<unknown>((resolve, reject) => {
      if (!this.visit?.ready) return reject(new Refusal("O celular está fora do ar."))
      const id = ++this.lastId
      let next = 0
      const onReceived = (size: number) => {
        onProgress(size / content.size)
        while (next < content.size && next < size + AHEAD * PIECE) {
          const part = content.slice(next, next + PIECE)
          next += PIECE
          sending = sending.then(async () => {
            const bytes = new Uint8Array(await part.arrayBuffer())
            if (this.asked.has(id)) this.seal(join(Uint8Array.of(BYTES), number(id, 4), bytes))
          })
          sending.catch(() => {
            this.asked.delete(id)
            this.sendAsk(id, { action: "stop", fields: {} })
            reject(new Refusal("Não deu para ler o arquivo."))
          })
        }
      }
      let sending = Promise.resolve()
      const asked = { action: "upload", fields, repeat: false, resolve, reject, onReceived }
      this.asked.set(id, asked)
      this.sendAsk(id, asked)
    }) as Promise<void>
  }
}
