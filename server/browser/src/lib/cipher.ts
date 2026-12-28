// A criptografia entre o navegador e o celular. O outro lado está em BrowserCipher.kt, no app.

import { fromBase64, join, number, random, text, toBase64, utf8, type Bytes } from "@/lib/bytes"

const NONCE = 12

/** O primeiro byte de cada pacote. */
export const HELLO = 1
export const WELCOME = 2
export const DATA = 3
/** O celular não conhece esta visita: é preciso recomeçar. */
export const AGAIN = 4

/** Uma chave que o navegador guarda e usa, mas nunca mostra, nem para o código desta página. */
export const importKey = (raw: Bytes) => crypto.subtle.importKey("raw", raw, "HKDF", false, ["deriveKey"])

const derive = (secret: CryptoKey, salt: Bytes, purpose: string) =>
  crypto.subtle.deriveKey(
    { name: "HKDF", hash: "SHA-256", salt, info: utf8(`phup/navegador/v1/${purpose}`) },
    secret,
    { name: "AES-GCM", length: 256 },
    false,
    ["encrypt", "decrypt"]
  )

const encrypt = async (key: CryptoKey, nonce: Bytes, plain: Bytes, context: string): Promise<Bytes> =>
  new Uint8Array(await crypto.subtle.encrypt({ name: "AES-GCM", iv: nonce, additionalData: utf8(context) }, key, plain))

/** Falha se o conteúdo foi alterado. */
const decrypt = async (key: CryptoKey, nonce: Bytes, sealed: Bytes, context: string): Promise<Bytes> =>
  new Uint8Array(await crypto.subtle.decrypt({ name: "AES-GCM", iv: nonce, additionalData: utf8(context) }, key, sealed))

/** A chave que o celular mandou depois de ler o QR code. Só quem mostrou o código a abre. */
export async function openLetter(id: string, secret: Bytes, sealed: Bytes): Promise<{ key: CryptoKey; name: string }> {
  const lock = await derive(await importKey(secret), utf8(id), "ligacao")
  const letter = JSON.parse(text(await decrypt(lock, sealed.slice(0, NONCE), sealed.slice(NONCE), id)))
  return { key: await importKey(fromBase64(letter.key)), name: letter.name }
}

/** Cada vez que a página encontra o celular, os dois combinam chaves novas. */
export class Visit {
  private readonly nonce = random(16)
  private incoming?: CryptoKey
  private outgoing?: CryptoKey
  private received = 0
  private sent = 0

  constructor(
    private readonly id: string,
    private readonly key: CryptoKey
  ) {}

  get ready() {
    return this.outgoing !== undefined
  }

  private door = () => derive(this.key, utf8(this.id), "abertura")

  async hello(name: string): Promise<Bytes> {
    const nonce = random(NONCE)
    const plain = utf8(JSON.stringify({ nonce: toBase64(this.nonce), name }))
    return join(Uint8Array.of(HELLO), nonce, await encrypt(await this.door(), nonce, plain, `${this.id}/${HELLO}`))
  }

  async welcome(packet: Bytes) {
    const sealed = packet.slice(1)
    const plain = await decrypt(await this.door(), sealed.slice(0, NONCE), sealed.slice(NONCE), `${this.id}/${WELCOME}`)
    const salt = join(this.nonce, fromBase64(JSON.parse(text(plain)).nonce))
    this.incoming = await derive(this.key, salt, "do-celular")
    this.outgoing = await derive(this.key, salt, "do-navegador")
  }

  /** Cada pacote usa o próximo número da fila. Um que falte, se repita ou troque de lugar não abre. */
  open(packet: Bytes): Promise<Bytes> {
    if (!this.incoming) throw new Error("A visita ainda não começou.")
    return decrypt(this.incoming, number(this.received++, NONCE), packet.slice(1), this.id)
  }

  async seal(plain: Bytes): Promise<Bytes> {
    if (!this.outgoing) throw new Error("A visita ainda não começou.")
    return join(Uint8Array.of(DATA), await encrypt(this.outgoing, number(this.sent++, NONCE), plain, this.id))
  }
}
