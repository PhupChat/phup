export type Bytes = Uint8Array<ArrayBuffer>

const encoder = new TextEncoder()
const decoder = new TextDecoder()

export const utf8 = (text: string): Bytes => encoder.encode(text) as Bytes
export const text = (bytes: Uint8Array) => decoder.decode(bytes)

export function join(...parts: Uint8Array[]): Bytes {
  const all = new Uint8Array(parts.reduce((size, part) => size + part.length, 0))
  let at = 0
  for (const part of parts) {
    all.set(part, at)
    at += part.length
  }
  return all
}

export const random = (size: number): Bytes => crypto.getRandomValues(new Uint8Array(size))

export function toBase64(bytes: Uint8Array): string {
  let binary = ""
  // De uma vez só, um pacote grande passaria do limite de argumentos.
  for (let at = 0; at < bytes.length; at += 8192) binary += String.fromCharCode(...bytes.subarray(at, at + 8192))
  return btoa(binary)
}

export const fromBase64 = (value: string): Bytes => Uint8Array.from(atob(value), (char) => char.charCodeAt(0))

export const toBase64Url = (bytes: Uint8Array) => toBase64(bytes).replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "")

/** Escreve `value` em `count` bytes, do mais para o menos significativo. */
export function number(value: number, count: number): Bytes {
  const bytes = new Uint8Array(count)
  for (let at = count - 1; at >= 0; at--) {
    bytes[at] = value % 256
    value = Math.floor(value / 256)
  }
  return bytes
}

export const readNumber = (bytes: Uint8Array) => bytes.reduce((all, byte) => all * 256 + byte, 0)
