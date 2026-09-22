package br.com.voz.call

import android.content.Context
import android.util.Log
import br.com.voz.data.CallDto
import br.com.voz.data.CallerDto
import br.com.voz.data.MediaPlanDto
import br.com.voz.data.Session
import br.com.voz.data.SignalPayload
import br.com.voz.data.VozApi
import br.com.voz.net.ConnectionState
import br.com.voz.net.SignalingClient
import br.com.voz.net.SignalingEvent
import br.com.voz.ui.IncomingCallActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.webrtc.PeerConnection

enum class CallPhase { IDLE, OUTGOING, INCOMING, ACTIVE, ENDED }

data class CallUiState(
    val phase: CallPhase = CallPhase.IDLE,
    val call: CallDto? = null,
    val caller: CallerDto? = null,
    val micMuted: Boolean = false,
    val speakerOn: Boolean = false,
    val mediaConnected: Boolean = false,
    val connection: ConnectionState = ConnectionState.OFFLINE,
    val message: String? = null,
) {
    val title: String
        get() = when {
            call == null -> ""
            call.isGroup -> call.topic ?: "Chamada em grupo"
            else -> caller?.displayName ?: call.participants.firstOrNull()?.displayName.orEmpty()
        }
}

/**
 * Cola entre sinalizacao, midia e o sistema Android.
 *
 * Regra que vale para tudo aqui: quem manda no estado da chamada e o servidor.
 * O app reage ao call.state que chega, nunca inventa um estado local, porque
 * o celular pode ter perdido eventos enquanto estava sem rede ou dormindo.
 */
class CallManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val api: VozApi,
    private val session: Session,
) {

    val signaling = SignalingClient(context, api, session, scope)

    private val audioRouter = AudioRouter(context)

    private val engine = CallEngine(
        context = context,
        scope = scope,
        onLocalSignal = { peerId, payload -> currentCallId?.let { signaling.sendSignal(it, peerId, payload) } },
        onPeerStateChanged = { _, state -> onPeerState(state) },
        onStatsSample = { sample -> currentCallId?.let { signaling.sendStats(it, sample) } },
    )

    private val _state = MutableStateFlow(CallUiState())
    val state: StateFlow<CallUiState> = _state

    private var currentCallId: String? = null
    private var myUserId: Int? = null

    fun begin() {
        scope.launch {
            myUserId = session.userId()
            signaling.start()
            signaling.connection.collect { conn -> _state.update { it.copy(connection = conn) } }
        }
        scope.launch { signaling.events.collect(::onEvent) }
    }

    fun end() {
        signaling.stop()
        engine.stop()
    }

    // ------------------------------------------------------------ entrada

    private fun onEvent(event: SignalingEvent) {
        when (event) {
            is SignalingEvent.Hello -> {
                myUserId = event.user.id
                engine.setIceServers(event.iceServers)
                // Chamada que ficou viva enquanto o app estava fora do ar.
                event.activeCalls.firstOrNull()?.let { adopt(it, MediaPlanDto()) }
            }

            is SignalingEvent.IceServers -> engine.setIceServers(event.servers)

            is SignalingEvent.Incoming -> onIncoming(event)

            is SignalingEvent.State -> {
                event.iceServers?.let { engine.setIceServers(it) }
                adopt(event.call, event.mediaPlan)
            }

            is SignalingEvent.Signal -> {
                if (event.callId == currentCallId) engine.handleRemoteSignal(event.from, event.payload)
                else Log.w(TAG, "sinal de outra chamada ignorado")
            }

            is SignalingEvent.Failure -> onFailure(event)
        }
    }

    private fun onIncoming(event: SignalingEvent.Incoming) {
        // Ja em chamada: recusa como ocupado em vez de deixar tocando a toa.
        if (currentCallId != null && currentCallId != event.call.id) {
            signaling.reject(event.call.id, reason = "busy")
            return
        }
        currentCallId = event.call.id
        _state.update {
            it.copy(phase = CallPhase.INCOMING, call = event.call, caller = event.from, message = null)
        }
        TelecomBridge.reportIncoming(context, event.call.id, event.from.displayName)
        IncomingCallActivity.launch(context, event.call.id, event.from.displayName, event.call.isGroup)
    }

    private fun adopt(call: CallDto, plan: MediaPlanDto) {
        if (currentCallId != null && call.id != currentCallId) return
        currentCallId = call.id
        val me = myUserId

        when (call.state) {
            "ringing" -> {
                val outgoing = call.initiatorId == me
                _state.update {
                    it.copy(
                        phase = if (outgoing) CallPhase.OUTGOING else CallPhase.INCOMING,
                        call = call,
                        message = null,
                    )
                }
                if (outgoing) {
                    startMedia(plan)
                    CallForegroundService.start(context, call.id, titleFor(call), ongoing = false)
                }
            }

            "answered" -> {
                _state.update { it.copy(phase = CallPhase.ACTIVE, call = call) }
                startMedia(plan)
                CallForegroundService.start(context, call.id, titleFor(call), ongoing = true)
                TelecomBridge.reportActive(call.id)
            }

            "ended" -> finish(call, reasonText(call.endReason))
        }
    }

    private fun startMedia(plan: MediaPlanDto) {
        engine.start()
        audioRouter.onCallStarted(_state.value.speakerOn)
        if (plan.mode == "mesh") {
            engine.syncPeers(
                plan.peers.filter { it.state == "joined" || it.state == "ringing" }
                    .associate { it.userId to it.shouldOffer }
            )
        } else {
            Log.w(TAG, "servidor pediu modo ${plan.mode}, ainda sem adaptador neste app")
        }
    }

    private fun finish(call: CallDto?, message: String?) {
        currentCallId = null
        engine.stop()
        audioRouter.onCallEnded()
        CallForegroundService.stop(context)
        TelecomBridge.reportEnded(call?.id)
        _state.update {
            it.copy(phase = CallPhase.ENDED, call = call, mediaConnected = false, message = message)
        }
    }

    private fun onFailure(event: SignalingEvent.Failure) {
        val friendly = when (event.code) {
            "not_a_contact" -> "Voce so liga para quem esta na sua lista."
            "callee_disabled" -> "O acesso dessa pessoa foi desativado."
            "group_too_large" -> "Essa chamada tem gente demais para o limite atual."
            "unauthorized" -> "Sua sessao expirou. Entre de novo."
            "network" -> "Sem conexao com o servidor."
            else -> event.message
        }
        if (event.callId != null && event.callId == currentCallId) finish(_state.value.call, friendly)
        else _state.update { it.copy(message = friendly) }
    }

    private fun onPeerState(state: PeerConnection.IceConnectionState) {
        val connected = state == PeerConnection.IceConnectionState.CONNECTED ||
            state == PeerConnection.IceConnectionState.COMPLETED
        _state.update { it.copy(mediaConnected = connected) }
    }

    // ------------------------------------------------------------- acoes

    fun call(targetIds: List<Int>, group: Boolean) {
        if (currentCallId != null) return
        _state.update { it.copy(phase = CallPhase.OUTGOING, message = null) }
        signaling.startCall(targetIds, group)
    }

    fun answer() {
        val id = currentCallId ?: return
        signaling.answer(id)
    }

    fun reject() {
        val id = currentCallId ?: return
        signaling.reject(id)
        finish(_state.value.call, "Chamada recusada")
    }

    fun hangup() {
        val id = currentCallId ?: return
        signaling.hangup(id)
    }

    fun toggleMic() {
        val muted = !_state.value.micMuted
        engine.micEnabled = !muted
        _state.update { it.copy(micMuted = muted) }
    }

    fun toggleSpeaker() {
        val on = !_state.value.speakerOn
        audioRouter.setSpeaker(on)
        _state.update { it.copy(speakerOn = on) }
    }

    fun dismissMessage() {
        _state.update { it.copy(message = null, phase = if (it.phase == CallPhase.ENDED) CallPhase.IDLE else it.phase) }
    }

    private fun titleFor(call: CallDto): String =
        if (call.isGroup) "Chamada em grupo"
        else call.participants.firstOrNull { it.userId != myUserId }?.displayName ?: "Chamada"

    private fun reasonText(reason: String?): String = when (reason) {
        "timeout" -> "Ninguem atendeu"
        "rejected" -> "Chamada recusada"
        "busy" -> "A pessoa esta em outra chamada"
        "cancelled" -> "Chamada cancelada"
        else -> "Chamada encerrada"
    }

    private companion object {
        const val TAG = "VozCallManager"
    }
}
