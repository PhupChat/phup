@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package br.com.kobbo.phup.data

import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocPointerTo
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSISOLatin1StringEncoding
import platform.Foundation.NSMutableData
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionResponseAllow
import platform.Foundation.NSURLSessionResponseDisposition
import platform.Foundation.NSURLSessionTask
import platform.Foundation.appendData
import platform.Foundation.create
import platform.Foundation.setValue
import platform.darwin.NSObject
import platform.posix.AF_INET
import platform.posix.AF_INET6
import platform.posix.SOCK_STREAM
import platform.posix.addrinfo
import platform.posix.freeaddrinfo
import platform.posix.getaddrinfo

/**
 * Abre a página como um navegador sem memória: sem cookies e sem dizer quem é a conta. Só fala HTTPS
 * e só com endereços públicos, para um link não alcançar o roteador ou outro aparelho da casa.
 */
class IosLinkReader(
    /** Onde ficam as fotos das prévias até a mensagem sair. */
    private val folder: LocalFile,
    private val shrink: (ByteArray) -> SmallPicture?,
) : LinkReader {
    init {
        folder.deleteAll()
    }

    override suspend fun read(url: String): LinkPreview? = withContext(diskDispatcher) {
        try {
            NSURL.URLWithString(url)?.let { visit(url, it) }
        } catch (_: IOException) {
            null
        }
    }

    private suspend fun visit(url: String, address: NSURL): LinkPreview? {
        val (at, reply) = open(address) { type -> if (type.startsWith("image/")) MAX_PICTURE else MAX_PAGE } ?: return null
        if (reply.type.startsWith("image/")) return shrink(reply.whole())?.let { preview(url, siteOf(url), "", it) }
        if (reply.type.isNotEmpty() && reply.type !in PAGES) return null
        val page = readPage(textOf(reply.bytes)) ?: return null
        val picture = page.picture?.let { NSURL.URLWithString(it, at) }?.let { from ->
            // Sem a foto, a prévia ainda vale.
            try {
                open(from) { MAX_PICTURE }?.second?.whole()?.let(shrink)
            } catch (_: IOException) {
                null
            }
        }
        return preview(url, page.title, page.description, picture)
    }

    private fun preview(url: String, title: String, description: String, picture: SmallPicture?): LinkPreview {
        val file = picture?.let {
            folder.makeFolders()
            LocalFile(folder, newId()).apply { writeBytes(it.jpeg) }
        }
        return LinkPreview(url, title, description, file?.path, picture?.width ?: 0, picture?.height ?: 0)
    }

    /** Segue os desvios um por um, para conferir cada endereço. */
    private suspend fun open(from: NSURL, limit: (type: String) -> Int): Pair<NSURL, Reply>? {
        var address = from
        repeat(MAX_REDIRECTS) {
            val text = address.absoluteString ?: return null
            val secure = when (address.scheme?.lowercase()) {
                "https" -> address
                "http" -> NSURL.URLWithString("https" + text.drop(4).replace(Regex("^(://[^/:]+):80(?=/|$)"), "$1")) ?: return null
                else -> return null
            }
            val host = secure.host?.trim('[', ']') ?: return null
            if (!isPublicName(host) || !leadsOutside(host)) return null
            val reply = fetch(secure, limit)
            if (reply.status in 200..299) return secure to reply
            if (reply.status !in 300..399) return null
            address = reply.location?.let { NSURL.URLWithString(it, secure) }?.absoluteURL ?: return null
        }
        return null
    }

    companion object {
        private const val MAX_REDIRECTS = 5
        private const val MAX_PAGE = 1_500_000
        private const val MAX_PICTURE = 5_000_000
        private val PAGES = setOf("text/html", "application/xhtml+xml")
    }
}

private class Reply(val status: Int, val type: String, val location: String?, val bytes: ByteArray, private val cut: Boolean) {
    /** Metade de uma foto não serve. */
    fun whole(): ByteArray = if (cut) throw IOException("foto grande demais") else bytes
}

private suspend fun fetch(address: NSURL, limit: (type: String) -> Int): Reply {
    val request = NSMutableURLRequest.requestWithURL(address).apply {
        setValue("Mozilla/5.0 (compatible; Phup)", "User-Agent")
        setValue("pt-BR,pt;q=0.9,en;q=0.5", "Accept-Language")
    }
    val memoryless = NSURLSessionConfiguration.ephemeralSessionConfiguration.apply {
        HTTPShouldSetCookies = false
        URLCache = null
        timeoutIntervalForResource = 8.0
    }
    return suspendCancellableCoroutine { reply ->
        val session = NSURLSession.sessionWithConfiguration(memoryless, Download(limit, reply), null)
        val task = session.dataTaskWithRequest(request)
        reply.invokeOnCancellation { task.cancel() }
        task.resume()
        // A sessão se desfaz quando a tarefa acabar.
        session.finishTasksAndInvalidate()
    }
}

/** Junta a resposta até o limite. O que passa dele nem é baixado. */
private class Download(private val limitFor: (String) -> Int, private val reply: CancellableContinuation<Reply>) :
    NSObject(), NSURLSessionDataDelegateProtocol {
    private val content = NSMutableData()
    private var response: NSHTTPURLResponse? = null
    private var limit = 0
    private var cut = false

    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        willPerformHTTPRedirection: NSHTTPURLResponse,
        newRequest: NSURLRequest,
        completionHandler: (NSURLRequest?) -> Unit,
    ) = completionHandler(null)

    override fun URLSession(
        session: NSURLSession,
        dataTask: NSURLSessionDataTask,
        didReceiveResponse: NSURLResponse,
        completionHandler: (NSURLSessionResponseDisposition) -> Unit,
    ) {
        response = didReceiveResponse as? NSHTTPURLResponse
        limit = limitFor(didReceiveResponse.MIMEType.orEmpty().lowercase())
        completionHandler(NSURLSessionResponseAllow)
    }

    override fun URLSession(session: NSURLSession, dataTask: NSURLSessionDataTask, didReceiveData: NSData) {
        if (cut) return
        content.appendData(didReceiveData)
        if (content.length.toLong() > limit) {
            cut = true
            dataTask.cancel()
        }
    }

    override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) {
        if (!reply.isActive) return
        val head = response ?: task.response as? NSHTTPURLResponse
        if (head == null || (didCompleteWithError != null && !cut)) {
            reply.resumeWithException(IOException("página indisponível"))
        } else {
            reply.resume(
                Reply(head.statusCode.toInt(), head.MIMEType.orEmpty().lowercase(), head.valueForHTTPHeaderField("Location"), content.toByteArray(), cut),
            )
        }
    }
}

/** Uma página que não está em UTF-8 quase sempre está no alfabeto antigo da Europa ocidental. */
private fun textOf(bytes: ByteArray): String {
    val data = bytes.toNSData()
    val declared = Regex("charset=[\"']?([A-Za-z0-9_-]+)", RegexOption.IGNORE_CASE)
        .find(bytes.decodeToString(0, minOf(bytes.size, 2_048)))?.groupValues?.get(1)?.lowercase()
    val old = declared != null && (declared.startsWith("iso-8859") || declared.startsWith("windows-125"))
    if (!old) return bytes.decodeToString()
    return NSString.create(data, NSISOLatin1StringEncoding)?.toString() ?: bytes.decodeToString()
}

/** Se todos os endereços do nome ficam fora da rede da pessoa. */
private fun leadsOutside(host: String): Boolean = memScoped {
    val hints = alloc<addrinfo>().apply { ai_socktype = SOCK_STREAM }
    val first = allocPointerTo<addrinfo>()
    if (getaddrinfo(host, null, hints.ptr, first.ptr) != 0) return false
    try {
        val addresses = generateSequence(first.value) { it.pointed.ai_next }.mapNotNull { entry ->
            val address: CPointer<ByteVar> = entry.pointed.ai_addr?.reinterpret() ?: return@mapNotNull null
            when (entry.pointed.ai_family) {
                AF_INET -> (address + 4)?.readBytes(4)
                AF_INET6 -> (address + 8)?.readBytes(16)
                else -> null
            }
        }.toList()
        addresses.isNotEmpty() && addresses.all(::isPublicAddress)
    } finally {
        freeaddrinfo(first.value)
    }
}
