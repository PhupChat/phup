package br.com.kobbo.phup.call

import android.content.Context
import android.media.AudioAttributes
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import br.com.kobbo.phup.data.RelayDto
import br.com.kobbo.phup.ui.VideoPicture
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import org.webrtc.AudioTrack
import org.webrtc.Camera1Enumerator
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraEnumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpParameters
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule

/** Leva as imagens de uma câmera para quem estiver mostrando. */
class Feed(private val egl: () -> EglBase.Context) : VideoSink, PictureFeed {
    private val screens = CopyOnWriteArraySet<VideoSink>()

    fun add(screen: VideoSink) = screens.add(screen)
    fun remove(screen: VideoSink) = screens.remove(screen)
    override fun onFrame(frame: VideoFrame) = screens.forEach { it.onFrame(frame) }

    @Composable
    override fun Show(mirror: Boolean, corner: Dp, modifier: Modifier) = VideoPicture(egl(), this, mirror, modifier)
}

/** Monta as conexões de som e imagem. O motor é carregado só na primeira chamada. */
class RtcEngine(private val context: Context) : CallPictures {
    /** Por onde a câmera, o vídeo e a tela trocam imagens sem copiar. */
    private val graphics by lazy { EglBase.create() }
    val egl: EglBase.Context get() = graphics.eglBaseContext
    override val mine = Feed(::egl)
    override val theirs = Feed(::egl)

    private val factory by lazy {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
        val voice = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val audio = JavaAudioDeviceModule.builder(context).setAudioAttributes(voice).createAudioDeviceModule()
        PeerConnectionFactory.builder().setAudioDeviceModule(audio)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl, true, false))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl))
            .createPeerConnectionFactory()
    }

    /** O vídeo de cada pessoa de uma chamada em grupo. */
    private val guests = ConcurrentHashMap<String, Feed>()
    override fun feedOf(person: String) = guests.getOrPut(person) { Feed(::egl) }

    fun open(relay: RelayDto, events: PeerEvents): CallPeer = RtcPeer(RtcMedia(context, this, factory, events), relay, events)

    fun openRoom(relay: RelayDto, events: CameraEvents): CallRoom = RtcRoom(RtcMedia(context, this, factory, events), relay)

    fun forgetGuests() = guests.clear()
}

private class RtcPeer private constructor(private val media: RtcMedia, private val link: RtcLink) : CallPeer, CallLink by link {
    constructor(media: RtcMedia, relay: RelayDto, events: PeerEvents) : this(media, media.connect(relay, media.engine.theirs, events))

    override fun mute(muted: Boolean) = media.mute(muted)
    override fun camera(on: Boolean) {
        if (media.camera(on)) link.tellCamera()
    }
    override fun flipCamera() = media.flipCamera()
    override fun close() {
        media.stop()
        link.close()
        media.close()
    }
}

private class RtcRoom(private val media: RtcMedia, private val relay: RelayDto) : CallRoom {
    private val links = mutableSetOf<RtcLink>()
    private var people = 1

    override fun link(person: String, events: LinkEvents): CallLink {
        val link = media.connect(relay, media.engine.feedOf(person), events)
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
        media.stop()
        links.toList().forEach { it.close() }
        links.clear()
        media.close()
        media.engine.forgetGuests()
    }
}

/** O microfone e a câmera deste aparelho, que podem alimentar várias conexões ao mesmo tempo. */
private class RtcMedia(
    private val context: Context,
    val engine: RtcEngine,
    private val factory: PeerConnectionFactory,
    private val events: CameraEvents,
) {
    private val source = factory.createAudioSource(MediaConstraints())
    val track: AudioTrack = factory.createAudioTrack("voz", source)

    // A imagem entra em toda chamada, vazia até alguém ligar a câmera. Assim, ligar no meio da conversa não exige combinar nada.
    private val pictures = factory.createVideoSource(false)
    val pictureTrack: VideoTrack = factory.createVideoTrack("video", pictures).apply { addSink(engine.mine) }
    private var camera: CameraVideoCapturer? = null
    private var cameraFrames: SurfaceTextureHelper? = null
    var filming = false
        private set
    private var front = true
    private var closed = false

    fun connect(relay: RelayDto, feed: Feed, events: LinkEvents) = RtcLink(factory, this, relay, feed, events)

    fun mute(muted: Boolean) {
        if (!closed) track.setEnabled(!muted)
    }

    /** Verdadeiro se mudou. */
    fun camera(on: Boolean): Boolean {
        if (closed || on == filming) return false
        if (on) {
            if (!openCamera()) {
                events.cameraFailed()
                return false
            }
            camera?.startCapture(WIDTH, HEIGHT, FRAMES)
        } else {
            stopCamera()
        }
        filming = on
        return true
    }

    private fun openCamera(): Boolean {
        if (camera != null) return true
        val cameras = cameras()
        val name = cameras.deviceNames.run { find(cameras::isFrontFacing) ?: firstOrNull() } ?: return false
        val opened = cameras.createCapturer(name, CameraObserver()) ?: return false
        val frames = SurfaceTextureHelper.create("camera", engine.egl) ?: return false
        opened.initialize(frames, context, pictures.capturerObserver)
        camera = opened
        cameraFrames = frames
        front = cameras.isFrontFacing(name)
        events.flipped(front)
        return true
    }

    private fun cameras(): CameraEnumerator = if (Camera2Enumerator.isSupported(context)) Camera2Enumerator(context) else Camera1Enumerator(true)

    private fun stopCamera() = try {
        camera?.stopCapture()
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
    }

    fun flipCamera() {
        if (closed || !filming) return
        val cameras = cameras()
        // A primeira de cada lado é a principal; as outras costumam ser grande-angular ou zoom.
        val other = cameras.deviceNames.find { cameras.isFrontFacing(it) != front } ?: return
        camera?.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFront: Boolean) {
                front = isFront
                events.flipped(isFront)
            }

            override fun onCameraSwitchError(error: String?) = Unit
        }, other)
    }

    /** A câmera para antes de as conexões fecharem, e o resto só depois. */
    fun stop() {
        if (!closed) stopCamera()
    }

    fun close() {
        if (closed) return
        closed = true
        camera?.dispose()
        cameraFrames?.dispose()
        pictureTrack.dispose()
        pictures.dispose()
        track.dispose()
        source.dispose()
    }

    private inner class CameraObserver : CameraVideoCapturer.CameraEventsHandler {
        override fun onCameraError(error: String?) = events.cameraFailed()
        override fun onCameraDisconnected() = events.cameraFailed()
        override fun onCameraFreezed(error: String?) = events.cameraFailed()
        override fun onCameraOpening(name: String?) = Unit
        override fun onFirstFrameAvailable() = Unit
        override fun onCameraClosed() = Unit
    }

    private companion object {
        const val WIDTH = 1280
        const val HEIGHT = 720
        const val FRAMES = 30
    }
}

private class RtcLink(
    factory: PeerConnectionFactory,
    private val media: RtcMedia,
    relay: RelayDto,
    private val feed: Feed,
    private val events: LinkEvents,
) : CallLink {
    private val paths = Paths()
    private val connection: PeerConnection
    private val notes: DataChannel?
    private var received: VideoTrack? = null
    private val video: RtpSender
    @Volatile private var people = 1
    @Volatile private var connected = false
    @Volatile private var closed = false

    init {
        val servers = relay.urls.map {
            PeerConnection.IceServer.builder(it).setUsername(relay.username).setPassword(relay.password).createIceServer()
        }
        val config = PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            // Na primeira chamada, o Android pode demorar a contar que redes existem. E, no meio de uma
            // conversa, a troca do Wi-Fi pelo 4G abre um caminho novo sem precisar combinar nada.
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        connection = factory.createPeerConnection(config, Observer()) ?: throw CallException("sem conexão")
        connection.addTrack(media.track, listOf("phup"))
        video = connection.addTrack(media.pictureTrack, listOf("phup"))
        // Os dois lados abrem o mesmo canal, por número. As versões sem vídeo não o conhecem e seguem só com a voz.
        notes = connection.createDataChannel("avisos", DataChannel.Init().apply {
            negotiated = true
            id = 0
        })
        notes?.registerObserver(NoteObserver(notes))
    }

    override suspend fun offer(restart: Boolean): String {
        val wanted = MediaConstraints()
        if (restart) wanted.mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
        return publish(created { connection.createOffer(it, wanted) })
    }

    override suspend fun answer(offer: String): String {
        applied { connection.setRemoteDescription(it, SessionDescription(SessionDescription.Type.OFFER, offer)) }
        return publish(created { connection.createAnswer(it, MediaConstraints()) })
    }

    override suspend fun accept(answer: String) =
        applied { connection.setRemoteDescription(it, SessionDescription(SessionDescription.Type.ANSWER, answer)) }

    private suspend fun publish(description: SessionDescription): String {
        paths.restart()
        applied { connection.setLocalDescription(it, description) }
        paths.gather()
        return connection.localDescription?.description ?: throw CallException("sem descrição da conexão")
    }

    override fun tellCamera() {
        if (closed || notes?.state() != DataChannel.State.OPEN) return
        val note = cameraNote(media.filming).toByteArray()
        notes.send(DataChannel.Buffer(ByteBuffer.wrap(note), false))
    }

    /** Quantas pessoas dividem o vídeo que sai daqui. */
    fun share(people: Int) {
        if (people == this.people) return
        this.people = people
        if (connected) limitVideo()
    }

    private fun limitVideo() {
        if (closed) return
        val wanted = video.parameters ?: return
        wanted.degradationPreference = RtpParameters.DegradationPreference.BALANCED
        for (encoding in wanted.encodings) {
            encoding.maxBitrateBps = videoBits(people)
            encoding.scaleResolutionDownBy = videoShrink(people)
        }
        video.parameters = wanted
    }

    override fun close() {
        if (closed) return
        closed = true
        received?.removeSink(feed)
        notes?.unregisterObserver()
        notes?.dispose()
        connection.dispose()
    }

    private suspend fun created(start: (SdpObserver) -> Unit): SessionDescription = suspendCancellableCoroutine { waiting ->
        start(object : SdpObserver {
            override fun onCreateSuccess(description: SessionDescription) = waiting.resume(description)
            override fun onCreateFailure(error: String?) = waiting.resumeWithException(CallException(error.orEmpty()))
            override fun onSetSuccess() = Unit
            override fun onSetFailure(error: String?) = Unit
        })
    }

    private suspend fun applied(start: (SdpObserver) -> Unit): Unit = suspendCancellableCoroutine { waiting ->
        start(object : SdpObserver {
            override fun onSetSuccess() = waiting.resume(Unit)
            override fun onSetFailure(error: String?) = waiting.resumeWithException(CallException(error.orEmpty()))
            override fun onCreateSuccess(description: SessionDescription) = Unit
            override fun onCreateFailure(error: String?) = Unit
        })
    }

    private inner class Observer : PeerConnection.Observer {
        override fun onConnectionChange(state: PeerConnection.PeerConnectionState) {
            when (state) {
                PeerConnection.PeerConnectionState.CONNECTED -> {
                    connected = true
                    limitVideo()
                    events.connected(true)
                }
                PeerConnection.PeerConnectionState.DISCONNECTED, PeerConnection.PeerConnectionState.FAILED -> events.connected(false)
                else -> Unit
            }
        }

        override fun onIceCandidate(candidate: IceCandidate) {
            paths.found(candidate.sdp)
        }

        override fun onTrack(transceiver: RtpTransceiver) {
            val video = transceiver.receiver.track() as? VideoTrack ?: return
            if (received != null) return
            received = video
            video.addSink(feed)
        }

        override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
        override fun onAddStream(stream: MediaStream) = Unit
        override fun onRemoveStream(stream: MediaStream) = Unit
        override fun onDataChannel(channel: DataChannel) = Unit
        override fun onRenegotiationNeeded() = Unit
    }

    private inner class NoteObserver(private val channel: DataChannel) : DataChannel.Observer {
        override fun onStateChange() {
            if (channel.state() == DataChannel.State.OPEN) events.ready()
        }

        override fun onMessage(buffer: DataChannel.Buffer) {
            if (buffer.data.remaining() > MAX_NOTE) return
            val text = ByteArray(buffer.data.remaining()).also(buffer.data::get).decodeToString()
            cameraIn(text)?.let(events::theirCamera)
        }

        override fun onBufferedAmountChange(previous: Long) = Unit
    }
}
