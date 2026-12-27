import AVFoundation
import PhupApp
import UIKit
import WebRTC

/// Empresta ao código comum o som e a imagem das chamadas. As regras de quando usar cada coisa ficam no Kotlin.
final class Chamadas: CallMotor {
    private static let factory: RTCPeerConnectionFactory = {
        RTCInitializeSSL()
        // O WebRTC só mexe no microfone depois que a chamada começa de verdade.
        RTCAudioSession.sharedInstance().useManualAudio = true
        RTCAudioSession.sharedInstance().isAudioEnabled = false
        let configuration = RTCAudioSessionConfiguration.webRTC()
        configuration.category = AVAudioSession.Category.playAndRecord.rawValue
        configuration.categoryOptions = [.allowBluetoothHFP]
        configuration.mode = AVAudioSession.Mode.voiceChat.rawValue
        RTCAudioSessionConfiguration.setWebRTC(configuration)
        return RTCPeerConnectionFactory(encoderFactory: RTCDefaultVideoEncoderFactory(), decoderFactory: RTCDefaultVideoDecoderFactory())
    }()

    func feed() -> NativeFeed { Imagens() }

    func open(mine: NativeFeed) -> CallGear { Aparelhagem(Self.factory, mine: mine as! Imagens) }

    func prepareSound() {
        _ = Self.factory
        configure { try $0.setConfiguration(RTCAudioSessionConfiguration.webRTC()) }
    }

    func sound(on: Bool, byPhone: Bool) {
        let session = RTCAudioSession.sharedInstance()
        if !on { session.isAudioEnabled = false }
        if byPhone {
            // Quem ligou a sessão foi o iPhone; o WebRTC só precisa saber.
            if on {
                session.audioSessionDidActivate(AVAudioSession.sharedInstance())
            } else {
                session.audioSessionDidDeactivate(AVAudioSession.sharedInstance())
            }
        } else {
            configure { try $0.setActive(on) }
        }
        if on { session.isAudioEnabled = true }
    }

    func speaker(on: Bool) {
        configure { try $0.overrideOutputAudioPort(on ? .speaker : .none) }
    }

    /// Sem a mudança pedida, a chamada segue com o som como estava.
    private func configure(_ change: (RTCAudioSession) throws -> Void) {
        let session = RTCAudioSession.sharedInstance()
        session.lockForConfiguration()
        defer { session.unlockForConfiguration() }
        do {
            try change(session)
        } catch {
            NSLog("áudio da chamada: %@", error.localizedDescription)
        }
    }
}

/// Leva as imagens de uma câmera para quem estiver mostrando.
private final class Imagens: NSObject, NativeFeed, RTCVideoRenderer {
    private let lock = NSLock()
    private var screens: [Tela] = []
    private var size = CGSize.zero

    func view() -> UIView {
        let screen = Tela()
        lock.lock()
        screens.append(screen)
        let current = size
        lock.unlock()
        if current != .zero { screen.setSize(current) }
        return screen
    }

    func drop(view: UIView) {
        lock.lock()
        screens.removeAll { $0 === view }
        lock.unlock()
    }

    func mirror(view: UIView, on: Bool) {
        (view as? Tela)?.mirrored = on
    }

    func setSize(_ size: CGSize) {
        lock.lock()
        self.size = size
        let current = screens
        lock.unlock()
        current.forEach { $0.setSize(size) }
    }

    func renderFrame(_ frame: RTCVideoFrame?) {
        lock.lock()
        let current = screens
        lock.unlock()
        current.forEach { $0.picture.renderFrame(frame) }
    }
}

private final class Tela: UIView {
    let picture = RTCMTLVideoView()
    private var shape = CGSize.zero

    var mirrored = false {
        didSet { picture.transform = mirrored ? CGAffineTransform(scaleX: -1, y: 1) : .identity }
    }

    init() {
        super.init(frame: .zero)
        isUserInteractionEnabled = false
        backgroundColor = .black
        addSubview(picture)
    }

    required init?(coder: NSCoder) { nil }

    /// Pode vir de qualquer thread.
    func setSize(_ size: CGSize) {
        picture.setSize(size)
        DispatchQueue.main.async {
            self.shape = size
            self.setNeedsLayout()
        }
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        // Com o espelho, mudar o quadro direto daria um resultado indefinido.
        picture.bounds = CGRect(origin: .zero, size: bounds.size)
        picture.center = CGPoint(x: bounds.midX, y: bounds.midY)
        guard shape.width > 0, shape.height > 0, bounds.width > 0, bounds.height > 0 else { return }
        // Um vídeo deitado em uma tela em pé perderia quase tudo no corte.
        let difference = (shape.width / shape.height) / (bounds.width / bounds.height)
        picture.videoContentMode = (0.55...1.8).contains(difference) ? .scaleAspectFill : .scaleAspectFit
    }
}

/// O microfone e a câmera deste aparelho.
private final class Aparelhagem: CallGear {
    private let factory: RTCPeerConnectionFactory
    private let mine: Imagens
    private let voice: RTCAudioTrack
    private let video: RTCVideoTrack
    private let camera: RTCCameraVideoCapturer

    init(_ factory: RTCPeerConnectionFactory, mine: Imagens) {
        self.factory = factory
        self.mine = mine
        voice = factory.audioTrack(with: factory.audioSource(with: nil), trackId: "voz")
        // A imagem entra em toda chamada, vazia até alguém ligar a câmera. Assim, ligar no meio da conversa não exige combinar nada.
        let pictures = factory.videoSource()
        video = factory.videoTrack(with: pictures, trackId: "video")
        camera = RTCCameraVideoCapturer(delegate: pictures)
        video.add(mine)
    }

    func connect(urls: [String], username: String, password: String, feed: NativeFeed, events: WireEvents) -> CallWire? {
        let configuration = RTCConfiguration()
        configuration.iceServers = urls.map { RTCIceServer(urlStrings: [$0], username: username, credential: password) }
        configuration.sdpSemantics = .unifiedPlan
        configuration.bundlePolicy = .maxBundle
        configuration.rtcpMuxPolicy = .require
        // A troca do Wi-Fi pelo 4G abre um caminho novo sem precisar combinar nada.
        configuration.continualGatheringPolicy = .gatherContinually
        let link = Ligacao(feed: feed as! Imagens, events: events)
        return link.open(factory, configuration, voice: voice, video: video) ? link : nil
    }

    func mute(muted: Bool) {
        voice.isEnabled = !muted
    }

    func film(on: Bool, front: Bool, done: @escaping (KotlinBoolean) -> Void) {
        guard on else {
            camera.stopCapture { done(KotlinBoolean(value: true)) }
            return
        }
        let position: AVCaptureDevice.Position = front ? .front : .back
        let cameras = RTCCameraVideoCapturer.captureDevices()
        guard let device = cameras.first(where: { $0.position == position }) ?? cameras.first,
            let format = Self.format(device)
        else {
            done(KotlinBoolean(value: false))
            return
        }
        camera.startCapture(with: device, format: format, fps: 30) { done(KotlinBoolean(value: $0 == nil)) }
    }

    /// O menor formato que chega a 1280 por 720 em 30 quadros. Sem nenhum, o maior que houver.
    private static func format(_ device: AVCaptureDevice) -> AVCaptureDevice.Format? {
        func size(_ format: AVCaptureDevice.Format) -> Int {
            let side = CMVideoFormatDescriptionGetDimensions(format.formatDescription)
            return Int(side.width) * Int(side.height)
        }
        let all = RTCCameraVideoCapturer.supportedFormats(for: device)
            .filter { $0.videoSupportedFrameRateRanges.contains { $0.minFrameRate <= 30 && $0.maxFrameRate >= 30 } }
        return all.filter { size($0) >= 1280 * 720 }.min { size($0) < size($1) } ?? all.max { size($0) < size($1) }
    }

    func close() {
        camera.stopCapture()
        video.remove(mine)
    }
}

/// A conexão com o aparelho de outra pessoa.
private final class Ligacao: NSObject, CallWire {
    private let feed: Imagens
    private let events: WireEvents
    private var connection: RTCPeerConnection?
    private var notes: RTCDataChannel?
    private var sending: RTCRtpSender?
    private var received: RTCVideoTrack?

    init(feed: Imagens, events: WireEvents) {
        self.feed = feed
        self.events = events
    }

    func open(_ factory: RTCPeerConnectionFactory, _ configuration: RTCConfiguration, voice: RTCAudioTrack, video: RTCVideoTrack) -> Bool {
        guard let new = factory.peerConnection(with: configuration, constraints: Self.constraints(), delegate: self) else { return false }
        connection = new
        new.add(voice, streamIds: ["phup"])
        sending = new.add(video, streamIds: ["phup"])
        // Os dois lados abrem o mesmo canal, por número. As versões sem vídeo não o conhecem e seguem só com a voz.
        let channel = RTCDataChannelConfiguration()
        channel.isNegotiated = true
        channel.channelId = 0
        notes = new.dataChannel(forLabel: "avisos", configuration: channel)
        notes?.delegate = self
        return true
    }

    private static func constraints(_ wanted: [String: String]? = nil) -> RTCMediaConstraints {
        RTCMediaConstraints(mandatoryConstraints: wanted, optionalConstraints: nil)
    }

    func createOffer(restart: Bool, done: @escaping (String?) -> Void) {
        guard let connection else { return done(nil) }
        connection.offer(for: Self.constraints(restart ? ["IceRestart": "true"] : nil)) { description, _ in done(description?.sdp) }
    }

    func createAnswer(done: @escaping (String?) -> Void) {
        guard let connection else { return done(nil) }
        connection.answer(for: Self.constraints()) { description, _ in done(description?.sdp) }
    }

    func setLocal(offer: Bool, sdp: String, done: @escaping (KotlinBoolean) -> Void) {
        guard let connection else { return done(KotlinBoolean(value: false)) }
        connection.setLocalDescription(RTCSessionDescription(type: offer ? .offer : .answer, sdp: sdp)) { done(KotlinBoolean(value: $0 == nil)) }
    }

    func setRemote(offer: Bool, sdp: String, done: @escaping (KotlinBoolean) -> Void) {
        guard let connection else { return done(KotlinBoolean(value: false)) }
        connection.setRemoteDescription(RTCSessionDescription(type: offer ? .offer : .answer, sdp: sdp)) { done(KotlinBoolean(value: $0 == nil)) }
    }

    func localSdp() -> String? { connection?.localDescription?.sdp }

    func send(note: String) {
        guard let notes, notes.readyState == .open else { return }
        notes.sendData(RTCDataBuffer(data: Data(note.utf8), isBinary: false))
    }

    func limitVideo(bits: Int32, shrink: Double) {
        guard let sending else { return }
        let wanted = sending.parameters
        wanted.degradationPreference = NSNumber(value: RTCDegradationPreference.balanced.rawValue)
        for encoding in wanted.encodings {
            encoding.maxBitrateBps = NSNumber(value: bits)
            encoding.scaleResolutionDownBy = NSNumber(value: shrink)
        }
        sending.parameters = wanted
    }

    func close() {
        received?.remove(feed)
        received = nil
        notes?.delegate = nil
        notes?.close()
        notes = nil
        sending = nil
        connection?.close()
        connection = nil
    }
}

extension Ligacao: RTCPeerConnectionDelegate {
    func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCPeerConnectionState) {
        switch newState {
        case .connected: events.connected(on: true)
        case .disconnected, .failed: events.connected(on: false)
        default: break
        }
    }

    func peerConnection(_ peerConnection: RTCPeerConnection, didGenerate candidate: RTCIceCandidate) {
        events.path(candidate: candidate.sdp)
    }

    func peerConnection(_ peerConnection: RTCPeerConnection, didStartReceivingOn transceiver: RTCRtpTransceiver) {
        guard received == nil, let video = transceiver.receiver.track as? RTCVideoTrack else { return }
        received = video
        video.add(feed)
    }

    func peerConnection(_ peerConnection: RTCPeerConnection, didChange stateChanged: RTCSignalingState) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didAdd stream: RTCMediaStream) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didRemove stream: RTCMediaStream) {}
    func peerConnectionShouldNegotiate(_ peerConnection: RTCPeerConnection) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceConnectionState) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceGatheringState) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didRemove candidates: [RTCIceCandidate]) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didOpen dataChannel: RTCDataChannel) {}
}

extension Ligacao: RTCDataChannelDelegate {
    func dataChannelDidChangeState(_ dataChannel: RTCDataChannel) {
        if dataChannel.readyState == .open { events.noteReady() }
    }

    func dataChannel(_ dataChannel: RTCDataChannel, didReceiveMessageWith buffer: RTCDataBuffer) {
        guard buffer.data.count <= 1_024, let text = String(data: buffer.data, encoding: .utf8) else { return }
        events.note(text: text)
    }
}
