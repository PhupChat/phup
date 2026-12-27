@file:OptIn(ExperimentalForeignApi::class)

package br.com.kobbo.phup.call

import br.com.kobbo.phup.data.CallOutcome
import br.com.kobbo.phup.data.ChatRepository
import br.com.kobbo.phup.data.nowMillis
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import objcnames.classes.AVAudioSession as PhoneAudioSession
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionPortBluetoothA2DP
import platform.AVFAudio.AVAudioSessionPortBluetoothHFP
import platform.AVFAudio.AVAudioSessionPortBluetoothLE
import platform.AVFAudio.AVAudioSessionPortCarAudio
import platform.AVFAudio.AVAudioSessionPortDescription
import platform.AVFAudio.AVAudioSessionPortHeadphones
import platform.AVFAudio.AVAudioSessionPortUSBAudio
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.AVAudioSessionRouteChangeReasonKey
import platform.AVFAudio.AVAudioSessionRouteChangeReasonNewDeviceAvailable
import platform.AVFAudio.currentRoute
import platform.CallKit.CXAction
import platform.CallKit.CXAnswerCallAction
import platform.CallKit.CXCallController
import platform.CallKit.CXCallEndedReason
import platform.CallKit.CXCallEndedReasonFailed
import platform.CallKit.CXCallEndedReasonRemoteEnded
import platform.CallKit.CXCallEndedReasonUnanswered
import platform.CallKit.CXCallUpdate
import platform.CallKit.CXEndCallAction
import platform.CallKit.CXHandle
import platform.CallKit.CXHandleTypeGeneric
import platform.CallKit.CXProvider
import platform.CallKit.CXProviderConfiguration
import platform.CallKit.CXProviderDelegateProtocol
import platform.CallKit.CXSetMutedCallAction
import platform.CallKit.CXStartCallAction
import platform.CallKit.CXTransaction
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSUUID
import platform.UIKit.UIDevice
import platform.darwin.NSObject

/**
 * Liga a chamada em andamento ao iPhone, que a trata como uma ligação comum: toca, aparece por cima do
 * bloqueio e continua com o app fechado.
 */
internal class CallHost(private val center: CallCenter, private val repository: Flow<ChatRepository?>) {
    /** A chamada que o iPhone conhece. Uma só, porque [CallCenter] também só tem uma. */
    private class Shown(val chatId: String) {
        val id = NSUUID()

        /** Falso quando o iPhone não a mostra: a pessoa não quer ouvir esta conversa, ou o Não Perturbe barrou. */
        var byPhone = true
        var ringing = false
        var muted = false
        var video = false
        var connecting = false
        var connected = false
        var closed = false
    }

    private val provider by lazy {
        CXProvider(CXProviderConfiguration().apply {
            supportsVideo = true
            maximumCallGroups = 1u
            maximumCallsPerCallGroup = 1u
            supportedHandleTypes = setOf(CXHandleTypeGeneric)
            // Com quem a pessoa fala fica só no Phup.
            includesCallsInRecents = false
        })
    }
    private val controller by lazy { CXCallController() }
    private val actions = Actions()
    private val tone = WaitingTone()
    private var account: ChatRepository? = null
    private var shown: Shown? = null

    /** O som da chamada está ligado. */
    private var sounding = false
    private var speaker = false

    private val _quiet = MutableStateFlow(false)

    /** Uma chamada chegando que só o app mostra. As outras o iPhone já mostra por cima de tudo. */
    val quiet: StateFlow<Boolean> = _quiet.asStateFlow()

    /** Pede as permissões e atende. Vem da tela, que sabe avisar quando falta alguma. */
    var onAnswer: (done: (Boolean) -> Unit) -> Unit = { it(false) }

    fun start(scope: CoroutineScope) {
        provider.setDelegate(actions, null)
        NSNotificationCenter.defaultCenter.addObserverForName(AVAudioSessionRouteChangeNotification, null, NSOperationQueue.mainQueue) { notice ->
            val reason = (notice?.userInfo?.get(AVAudioSessionRouteChangeReasonKey) as? NSNumber)?.unsignedLongValue
            // Conectar um fone no meio da chamada leva o som para ele.
            if (sounding && speaker && reason == AVAudioSessionRouteChangeReasonNewDeviceAvailable && hasHeadset()) center.speaker(false)
        }
        scope.launch(Dispatchers.Main) {
            combine(center.state, repository) { call, account -> call to account }.collect { (call, current) ->
                account = current
                follow(call)
            }
        }
    }

    private fun follow(call: CallState?) {
        val live = call?.takeIf { it.live }
        if (live == null) {
            shown?.let { close(it, call?.outcome) }
            return
        }
        val current = shown ?: Shown(live.contact.id).also {
            shown = it
            present(it, live)
        }
        val talking = live.phase != Phase.Incoming
        if (talking) {
            current.ringing = false
            _quiet.value = false
            if (!current.byPhone && !sounding) sound(on = true, byPhone = false)
        }
        if (speaker != live.speaker) {
            speaker = live.speaker
            if (sounding) callMotor().speaker(speaker)
        }
        // Apaga a tela com o celular na orelha.
        UIDevice.currentDevice.proximityMonitoringEnabled = talking && !live.speaker && !live.camera && !live.theirCamera
        tone.play(sounding && live.phase == Phase.Calling)
        if (current.byPhone) tell(current, live)
    }

    /** Conta ao iPhone o que mudou no app. */
    private fun tell(current: Shown, call: CallState) {
        if (call.video != current.video) {
            current.video = call.video
            provider.reportCallWithUUID(current.id, update(call))
        }
        if (call.muted != current.muted) {
            current.muted = call.muted
            request(CXSetMutedCallAction(current.id, call.muted)) {}
        }
        if (!call.outgoing) return
        if (call.phase == Phase.Connecting && !current.connecting) {
            current.connecting = true
            provider.reportOutgoingCallWithUUID(current.id, startedConnectingAtDate = null)
        }
        if (call.activeSince != null && !current.connected) {
            current.connected = true
            provider.reportOutgoingCallWithUUID(current.id, connectedAtDate = null)
        }
    }

    private fun present(new: Shown, call: CallState) {
        new.video = call.video
        if (call.phase != Phase.Incoming) {
            val start = CXStartCallAction(new.id, CXHandle(CXHandleTypeGeneric, new.chatId))
            start.video = call.video
            request(start) { worked ->
                if (worked) provider.reportCallWithUUID(new.id, update(call)) else alone(new)
            }
            return
        }
        new.ringing = true
        val chat = account?.chats?.value?.find { it.contact.id == new.chatId }
        if (chat != null && account?.alertSettings?.value?.rings(chat, nowMillis()) == false) return alone(new)
        provider.reportNewIncomingCallWithUUID(new.id, update(call)) { error -> onMain { if (error != null) alone(new) } }
    }

    /** O iPhone não vai cuidar desta: o app faz tudo sozinho. */
    private fun alone(call: Shown) {
        if (shown !== call) return
        call.byPhone = false
        if (call.ringing) _quiet.value = true else if (!sounding) sound(on = true, byPhone = false)
    }

    private fun update(call: CallState) = CXCallUpdate().apply {
        remoteHandle = CXHandle(CXHandleTypeGeneric, call.contact.id)
        localizedCallerName = call.contact.name
        hasVideo = call.video
        supportsHolding = false
        supportsGrouping = false
        supportsUngrouping = false
        supportsDTMF = false
    }

    private fun close(old: Shown, outcome: CallOutcome?) {
        shown = null
        _quiet.value = false
        tone.play(false)
        speaker = false
        UIDevice.currentDevice.proximityMonitoringEnabled = false
        if (!old.byPhone) {
            sound(on = false, byPhone = false)
        } else if (!old.closed) {
            val reason: CXCallEndedReason = when (outcome) {
                CallOutcome.Missed -> CXCallEndedReasonUnanswered
                CallOutcome.Failed -> CXCallEndedReasonFailed
                else -> CXCallEndedReasonRemoteEnded
            }
            provider.reportCallWithUUID(old.id, endedAtDate = null, reason = reason)
        }
    }

    private fun sound(on: Boolean, byPhone: Boolean) {
        if (on == sounding) return
        sounding = on
        if (on && !byPhone) callMotor().prepareSound()
        callMotor().sound(on, byPhone)
        if (on) callMotor().speaker(speaker)
        tone.play(on && center.state.value?.phase == Phase.Calling)
    }

    private fun request(action: CXAction, done: (Boolean) -> Unit) =
        controller.requestTransaction(CXTransaction(action)) { error -> onMain { done(error == null) } }

    private fun onMain(action: () -> Unit) = NSOperationQueue.mainQueue.addOperationWithBlock(action)

    /** O que a pessoa faz na tela do iPhone, no fone ou no carro. Chega na thread principal. */
    private inner class Actions : NSObject(), CXProviderDelegateProtocol {
        override fun providerDidReset(provider: CXProvider) {
            shown?.closed = true
            center.hangUp()
            sound(on = false, byPhone = true)
        }

        override fun provider(provider: CXProvider, performStartCallAction: CXStartCallAction) {
            callMotor().prepareSound()
            performStartCallAction.fulfill()
        }

        override fun provider(provider: CXProvider, performAnswerCallAction: CXAnswerCallAction) {
            callMotor().prepareSound()
            onAnswer { allowed ->
                if (allowed) {
                    performAnswerCallAction.fulfill()
                } else {
                    performAnswerCallAction.fail()
                    center.hangUp()
                }
            }
        }

        override fun provider(provider: CXProvider, performEndCallAction: CXEndCallAction) {
            shown?.takeIf { it.id == performEndCallAction.callUUID }?.let {
                it.closed = true
                center.hangUp()
            }
            performEndCallAction.fulfill()
        }

        override fun provider(provider: CXProvider, performSetMutedCallAction: CXSetMutedCallAction) {
            shown?.muted = performSetMutedCallAction.muted
            center.mute(performSetMutedCallAction.muted)
            performSetMutedCallAction.fulfill()
        }

        @ObjCSignatureOverride
        override fun provider(provider: CXProvider, didActivateAudioSession: PhoneAudioSession) = sound(on = true, byPhone = true)

        @ObjCSignatureOverride
        override fun provider(provider: CXProvider, didDeactivateAudioSession: PhoneAudioSession) = sound(on = false, byPhone = true)
    }
}

private val HEADSETS = setOf(
    AVAudioSessionPortHeadphones,
    AVAudioSessionPortBluetoothA2DP,
    AVAudioSessionPortBluetoothHFP,
    AVAudioSessionPortBluetoothLE,
    AVAudioSessionPortUSBAudio,
    AVAudioSessionPortCarAudio,
)

internal fun hasHeadset() = AVAudioSession.sharedInstance().currentRoute.outputs.any { (it as AVAudioSessionPortDescription).portType in HEADSETS }
