package br.com.kobbo.phup.data

import kotlin.io.encoding.Base64
import kotlinx.serialization.Serializable

// A criptografia entre o celular e o navegador ligado a ele. O outro lado está em server/browser/src/lib/cipher.ts.

/** O que o QR code da página leva. O servidor conhece o [id], mas nunca o [secret]. */
class BrowserCode(val id: String, val secret: ByteArray)

private val WebCode = Regex("https://phup\\.com\\.br/web#([0-9a-f-]{36})\\.([A-Za-z0-9_-]{43})")

/** `null` se [text] não é o QR code do Phup no navegador. */
fun browserCodeIn(text: String): BrowserCode? {
    val (id, secret) = WebCode.matchEntire(text.trim())?.destructured ?: return null
    if (!isId(id)) return null
    val bytes = runCatching { Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(secret) }.getOrNull()
    return bytes?.takeIf { it.size == 32 }?.let { BrowserCode(id, it) }
}

/** HKDF-SHA256 (RFC 5869) com 32 bytes de saída, que cabem em uma volta só. */
fun deriveKey(secret: ByteArray, salt: ByteArray, purpose: String): ByteArray =
    hmac(hmac(salt, secret), "phup/navegador/v1/$purpose".encodeToByteArray() + 1)

private fun hmac(key: ByteArray, content: ByteArray): ByteArray {
    val block = (if (key.size > 64) Crypto.sha256(key) else key).copyOf(64)
    fun pad(value: Int) = ByteArray(64) { (block[it].toInt() xor value).toByte() }
    return Crypto.sha256(pad(0x5c) + Crypto.sha256(pad(0x36) + content))
}

/** O primeiro byte de cada pacote. */
internal object Packet {
    /** A página abriu e quer combinar chaves para esta visita. */
    const val HELLO: Byte = 1
    const val WELCOME: Byte = 2
    const val DATA: Byte = 3

    /** O celular não conhece esta visita: a página precisa recomeçar. */
    const val AGAIN: Byte = 4
}

/** O que a página envia ao servidor em [HELLO] e recebe em [WELCOME], fechado com a chave da ligação. */
internal class BrowserDoor(private val id: String, private val key: ByteArray) {
    private val door = deriveKey(key, id.encodeToByteArray(), "abertura")

    fun seal(kind: Byte, plain: ByteArray) = byteArrayOf(kind) + FileCipher.seal(plain, door, "$id/$kind")

    fun open(packet: ByteArray): ByteArray? = FileCipher.open(packet.copyOfRange(1, packet.size), door, "$id/${packet[0]}")

    /** As chaves de uma visita dependem de um número sorteado por cada lado: repetir pacotes antigos não serve para nada. */
    fun visit(fromBrowser: ByteArray, fromPhone: ByteArray) = BrowserVisit(
        incoming = deriveKey(key, fromBrowser + fromPhone, "do-navegador"),
        outgoing = deriveKey(key, fromBrowser + fromPhone, "do-celular"),
        context = id.encodeToByteArray(),
    )
}

/** Cada pacote usa o próximo número da fila. Um que falte, se repita ou troque de lugar não abre. */
internal class BrowserVisit(private val incoming: ByteArray, private val outgoing: ByteArray, private val context: ByteArray) {
    private var received = 0L
    private var sent = 0L

    fun open(packet: ByteArray): ByteArray? =
        Crypto.openAes(packet.copyOfRange(1, packet.size), incoming, nonce(received), context)?.also { received++ }

    fun seal(plain: ByteArray): ByteArray = byteArrayOf(Packet.DATA) + Crypto.sealAes(plain, outgoing, nonce(sent++), context)

    private fun nonce(number: Long) = ByteArray(12) { if (it < 4) 0 else (number shr (8 * (11 - it))).toByte() }
}

private const val LINKING = "ligacao"

@Serializable
internal class BrowserKey(val key: Base64Bytes, val name: String)

/** Leva a chave da ligação à página que mostrou o [code]. Só quem viu o código a abre. */
internal fun BrowserCode.sealKey(key: BrowserKey): ByteArray =
    FileCipher.seal(ApiJson.encodeToString(key).encodeToByteArray(), deriveKey(secret, id.encodeToByteArray(), LINKING), id)
