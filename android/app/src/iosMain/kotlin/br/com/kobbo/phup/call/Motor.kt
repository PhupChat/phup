package br.com.kobbo.phup.call

import br.com.kobbo.phup.data.RelayDto
import kotlin.coroutines.resume
import kotlin.concurrent.Volatile
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSLock
import platform.UIKit.UIView

/** O WebRTC só existe para o Swift, que o empresta por aqui. As regras ficam deste lado. */
interface CallMotor {
    fun feed(): NativeFeed

    /** Um microfone e uma câmera, desligada, cujas imagens também vão para [mine]. */
    fun open(mine: NativeFeed): CallGear

    /** Liga ou desliga o som da chamada. Com [byPhone], o iPhone já cuidou da sessão de áudio. */
    fun sound(on: Boolean, byPhone: Boolean)

    /** Prepara o áudio para uma conversa, sem ligar. */
    fun prepareSound()
    fun speaker(on: Boolean)
}

/** As imagens de uma câmera. */
interface NativeFeed {
    fun view(): UIView
    fun drop(view: UIView)
    fun mirror(view: UIView, on: Boolean)
}

interface CallGear {
    fun connect(urls: List<String>, username: String, password: String, feed: NativeFeed, events: WireEvents): CallWire?
    fun mute(muted: Boolean)

    /** Liga, desliga ou troca a câmera. [done] recebe falso se ela não abriu. */
    fun film(on: Boolean, front: Boolean, done: (Boolean) -> Unit)
    fun close()
}

interface CallWire {
    fun createOffer(restart: Boolean, done: (sdp: String?) -> Unit)
    fun createAnswer(done: (sdp: String?) -> Unit)
    fun setLocal(offer: Boolean, sdp: String, done: (Boolean) -> Unit)
    fun setRemote(offer: Boolean, sdp: String, done: (Boolean) -> Unit)
    fun localSdp(): String?
    fun send(note: String)
    fun limitVideo(bits: Int, shrink: Double)
    fun close()
}

/** Chamado pelo Swift, de qualquer thread. */
interface WireEvents {
    fun connected(on: Boolean)
    fun path(candidate: String)
    fun noteReady()
    fun note(text: String)
}

private var motor: CallMotor? = null

/** O Swift chama uma vez, ao abrir o app. */
fun useCalls(calls: CallMotor) {
    motor = calls
}

internal fun callMotor() = checkNotNull(motor) { "o Swift ainda não emprestou o motor das chamadas" }

/** Monta as conexões de som e imagem. O motor é carregado só na primeira chamada. */
class IosEngine : CallPictures {
    override val mine = IosFeed()
    override val theirs = IosFeed()
    private val guests = mutableMapOf<String, IosFeed>()
    private val lock = NSLock()

    override fun feedOf(person: String): IosFeed {
        lock.lock()
        return guests.getOrPut(person) { IosFeed() }.also { lock.unlock() }
    }

    fun open(relay: RelayDto, events: PeerEvents): CallPeer = IosPeer(this, IosMedia(this, events), relay, events)

    fun openRoom(relay: RelayDto, events: CameraEvents): CallRoom = IosRoom(this, IosMedia(this, events), relay)

    internal fun forgetGuests() {
        lock.lock()
        guests.clear()
        lock.unlock()
    }
}

private class IosPeer private constructor(private val media: IosMedia, private val link: IosLink) : CallPeer, CallLink by link {
    constructor(engine: IosEngine, media: IosMedia, relay: RelayDto, events: PeerEvents) : this(media, media.connect(relay, engine.theirs, events))

    override fun mute(muted: Boolean) = media.mute(muted)
    override fun camera(on: Boolean) {
        if (media.camera(on)) link.tellCamera()
    }
    override fun flipCamera() = media.flipCamera()
    override fun close() {
        link.close()
        media.close()
    }
}

private class IosRoom(private val engine: IosEngine, private val media: IosMedia, private val relay: RelayDto) : CallRoom {
    private val links = mutableSetOf<IosLink>()
    private var people = 1

    override fun link(person: String, events: LinkEvents): CallLink {
        val link = media.connect(relay, engine.feedOf(person), events)
        link.share(people)
        links += link
        return object : CallLink by link {
            override fun close() {
                links -= link
                link.close()
            }
        }
    }

    override fun share(people: Int) {
        this.people = people.coerceAtLeast(1)
        links.forEach { it.share(this.people) }
    }

    override fun mute(muted: Boolean) = media.mute(muted)
    override fun camera(on: Boolean) {
        media.camera(on)
    }
    override fun flipCamera() = media.flipCamera()
    override fun close() {
        links.toList().forEach { it.close() }
        links.clear()
        media.close()
        engine.forgetGuests()
    }
}

/** O microfone e a câmera deste aparelho, que podem alimentar várias conexões ao mesmo tempo. */
private class IosMedia(engine: IosEngine, private val events: CameraEvents) {
    private val gear = callMotor().open(engine.mine.native)
    var filming = false
        private set
    private var front = true
    private var closed = false

    fun connect(relay: RelayDto, feed: IosFeed, events: LinkEvents) = IosLink(gear, this, relay, feed, events)

    fun mute(muted: Boolean) {
        if (!closed) gear.mute(muted)
    }

    /** Verdadeiro se mudou. Se a câmera não abrir, a chamada pede para desligar, e aí o outro lado fica sabendo. */
    fun camera(on: Boolean): Boolean {
        if (closed || on == filming) return false
        filming = on
        gear.film(on, front) { opened -> if (!opened) events.cameraFailed() }
        return true
    }

    fun flipCamera() {
        if (closed || !filming) return
        val other = !front
        front = other
        gear.film(true, other) { opened -> if (opened) events.flipped(other) else events.cameraFailed() }
    }

    fun close() {
        if (closed) return
        closed = true
        gear.close()
    }
}

private class IosLink(gear: CallGear, private val media: IosMedia, relay: RelayDto, feed: IosFeed, private val events: LinkEvents) : CallLink {
    private val paths = Paths()
    private var people = 1
    @Volatile private var connected = false
    @Volatile private var closed = false

    private val wire: CallWire = gear.connect(relay.urls, relay.username, relay.password, feed.native, object : WireEvents {
        override fun connected(on: Boolean) {
            connected = on
            if (on) limitVideo()
            events.connected(on)
        }

        override fun path(candidate: String) = paths.found(candidate)
        override fun noteReady() = events.ready()
        override fun note(text: String) {
            cameraIn(text)?.let(events::theirCamera)
        }
    }) ?: throw CallException("sem conexão")

    override suspend fun offer(restart: Boolean): String =
        publish(offer = true, created { wire.createOffer(restart, it) })

    override suspend fun answer(offer: String): String {
        applied { wire.setRemote(true, offer, it) }
        return publish(offer = false, created { wire.createAnswer(it) })
    }

    override suspend fun accept(answer: String) = applied { wire.setRemote(false, answer, it) }

    private suspend fun publish(offer: Boolean, sdp: String): String {
        paths.restart()
        applied { wire.setLocal(offer, sdp, it) }
        paths.gather()
        return wire.localSdp() ?: throw CallException("sem descrição da conexão")
    }

    override fun tellCamera() {
        if (!closed) wire.send(cameraNote(media.filming))
    }

    /** Quantas pessoas dividem o vídeo que sai daqui. */
    fun share(people: Int) {
        if (people == this.people) return
        this.people = people
        if (connected) limitVideo()
    }

    private fun limitVideo() {
        if (!closed) wire.limitVideo(videoBits(people), videoShrink(people))
    }

    override fun close() {
        if (closed) return
        closed = true
        wire.close()
    }

    private suspend fun created(start: ((String?) -> Unit) -> Unit): String =
        suspendCancellableCoroutine { waiting -> start { waiting.resume(it) } } ?: throw CallException("sem descrição")

    private suspend fun applied(start: ((Boolean) -> Unit) -> Unit) {
        val worked = suspendCancellableCoroutine { waiting -> start { waiting.resume(it) } }
        if (!worked) throw CallException("descrição recusada")
    }
}
