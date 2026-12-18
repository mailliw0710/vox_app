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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
    /** Quem esta falando agora, na chamada em grupo pelo SFU. */
    val speakingIds: Set<Int> = emptySet(),
    /** Quem sou eu, para a tela de chamada achar "o outro" na ligacao individual. */
    val selfId: Int? = null,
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

    private val tones = CallTones(context)

    private val engine = CallEngine(
        context = context,
        scope = scope,
        onLocalSignal = { peerId, payload -> currentCallId?.let { signaling.sendSignal(it, peerId, payload) } },
        onPeerStateChanged = { _, state -> onPeerState(state) },
        onStatsSample = { sample -> currentCallId?.let { signaling.sendStats(it, sample) } },
    )

    private val sfu = SfuSession(
        context = context,
        scope = scope,
        onConnectedChanged = { connected -> _state.update { it.copy(mediaConnected = connected) } },
        onSpeakersChanged = { ids -> _state.update { it.copy(speakingIds = ids) } },
        onLost = { message ->
            currentCallId?.let { signaling.hangup(it) }
            finish(_state.value.call, message)
        },
    )

    private val _online = MutableStateFlow<Set<Int>>(emptySet())

    /** Quem esta com o app conectado agora. Vem no hello e se atualiza sozinho. */
    val online: StateFlow<Set<Int>> = _online

    private val _contactsVersion = MutableStateFlow(0)

    /** Sobe quando chega, e aceito ou recusado um pedido de contato. */
    val contactsVersion: StateFlow<Int> = _contactsVersion

    private val _groupsVersion = MutableStateFlow(0)

    /** Sobe a cada aviso do servidor de que a lista de grupos mudou. */
    val groupsVersion: StateFlow<Int> = _groupsVersion

    private val _state = MutableStateFlow(CallUiState())
    val state: StateFlow<CallUiState> = _state

    private var currentCallId: String? = null
    private var myUserId: Int? = null
    private var listening = false
    private var audioActive = false

    // Chamada que ja fechou aqui nao volta: o servidor continua mandando o
    // estado de um grupo para quem saiu, e isso reabria a tela da chamada.
    private val closedCalls = mutableSetOf<String>()

    // Grupo que a pessoa acabou de pedir para entrar. A sala pode ser a mesma
    // chamada de onde ela saiu ha pouco, que esta em closedCalls.
    private var joiningGroupId: Int? = null

    // Chamada cujo convite ja abriu a tela de chamada recebida aqui. Sem isso,
    // cada call.state que chega enquanto o convite toca abriria a tela de novo.
    private val ringingShown = mutableSetOf<String>()

    // Chamada em que o estado do microfone ja foi avisado ao servidor. Quem
    // entra ja no mudo precisa avisar uma vez, logo que estiver dentro.
    private var muteSyncedCallId: String? = null

    /** Chamado quando o servidor recusa a sessao. Quem decide o que fazer e o VozApp. */
    var onUnauthorized: (() -> Unit)? = null

    /**
     * Pode ser chamado a cada login. Os coletores sobem uma vez so: antes, cada
     * login novo empilhava mais um, e o mesmo evento era tratado em dobro.
     */
    fun begin() {
        if (!listening) {
            listening = true
            scope.launch { signaling.connection.collect { conn -> _state.update { it.copy(connection = conn) } } }
            scope.launch { signaling.events.collect(::onEvent) }
            scope.launch { _state.map(::toneFor).distinctUntilChanged().collect(tones::play) }
        }
        scope.launch {
            myUserId = session.userId()
            signaling.start()
        }
    }

    /** Sair da conta. Sem parar o socket aqui, o proximo login nao reconectava. */
    fun end() {
        signaling.stop()
        engine.stop()
        sfu.leave()
        tones.stop()
        myUserId = null
        ringingShown.clear()
        _online.value = emptySet()
        _state.update { CallUiState() }
    }

    // ------------------------------------------------------------ entrada

    private fun onEvent(event: SignalingEvent) {
        when (event) {
            is SignalingEvent.Hello -> {
                myUserId = event.user.id
                engine.setIceServers(event.iceServers)
                _online.value = event.online.toSet()
                // Chamada que ficou viva enquanto o app estava fora do ar chega
                // logo depois pela resposta do "sync", ja com o plano de midia.
                // Adotar aqui, sem plano, abria o microfone no modo errado.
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

            SignalingEvent.GroupsChanged -> _groupsVersion.update { it + 1 }

            SignalingEvent.ContactsChanged -> _contactsVersion.update { it + 1 }

            is SignalingEvent.Presence ->
                _online.update { if (event.online) it + event.userId else it - event.userId }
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
        ringingShown += event.call.id
        TelecomBridge.reportIncoming(context, event.call.id, event.from.displayName)
        IncomingCallActivity.launch(context, event.call.id, event.from.displayName, event.call.isGroup)
    }

    /**
     * O convite ainda esta tocando deste lado. Numa chamada em grupo a chamada
     * vira "answered" no servidor quando o primeiro convidado atende, mas quem
     * ainda nao atendeu continua tocando: segura em INCOMING e abre a tela de
     * chamada recebida, se ela ainda nao estiver aberta (app morto e aceso pelo
     * push cai aqui, sem nunca ter recebido o call.incoming).
     */
    private fun ringIncoming(call: CallDto) {
        val from = call.participants.firstOrNull { it.userId == call.initiatorId }
        val name = from?.displayName ?: titleFor(call)
        _state.update {
            it.copy(
                phase = CallPhase.INCOMING,
                call = call,
                caller = it.caller ?: from?.let { p ->
                    CallerDto(
                        id = p.userId,
                        displayName = p.displayName,
                        username = p.username,
                        avatarVersion = p.avatarVersion,
                    )
                },
                message = null,
            )
        }
        if (!ringingShown.add(call.id)) return
        TelecomBridge.reportIncoming(context, call.id, name)
        IncomingCallActivity.launch(context, call.id, name, call.isGroup)
    }

    private fun adopt(call: CallDto, plan: MediaPlanDto) {
        if (currentCallId != null && call.id != currentCallId) return
        val rejoining = call.isRoom && call.groupId != null && call.groupId == joiningGroupId
        if (call.id in closedCalls) {
            if (!rejoining) return
            closedCalls -= call.id
        }
        if (rejoining) joiningGroupId = null
        currentCallId = call.id
        val me = myUserId
        _state.update { it.copy(selfId = me) }

        // Sai do grupo e os outros continuam: para mim a chamada acabou.
        val mine = call.participants.firstOrNull { it.userId == me }
        if (call.state != "ended" && mine != null && mine.state in LEFT_STATES) {
            finish(call, null)
            return
        }

        when (call.state) {
            "ringing" -> {
                if (call.initiatorId != me) {
                    ringIncoming(call)
                    return
                }
                _state.update { it.copy(phase = CallPhase.OUTGOING, call = call, message = null) }
                startMedia(plan)
                CallForegroundService.start(context, call.id, titleFor(call), ongoing = false)
            }

            "answered" -> {
                // Chamada em grupo: outro convidado atendeu primeiro e a chamada
                // ja esta "answered", mas o meu convite continua tocando. Entrar
                // como ativo aqui abria o microfone antes de atender e, pior,
                // engolia o atender: a tela de chamada recebida se fechava sozinha
                // e o call.answer nunca saia. Eu ficava "ringing" no servidor para
                // sempre, e como o app so oferece para quem esta "joined", quem
                // tem id menor que o meu nunca me mandava a oferta. Era a chamada
                // de tres em que um dos lados nao ouvia o ultimo a entrar.
                if (mine?.state == "ringing") {
                    ringIncoming(call)
                    return
                }
                _state.update { it.copy(phase = CallPhase.ACTIVE, call = call) }
                if (muteSyncedCallId != call.id && mine?.state == "joined") {
                    muteSyncedCallId = call.id
                    if (_state.value.micMuted) signaling.setMuted(call.id, true)
                }
                startMedia(plan)
                CallForegroundService.start(context, call.id, titleFor(call), ongoing = true)
                TelecomBridge.reportActive(call.id)
            }

            "ended" -> finish(call, reasonText(call.endReason))
        }
    }

    private fun startMedia(plan: MediaPlanDto) {
        // Chega um call.state a cada mudanca. O audio do aparelho so e
        // preparado na primeira, senao o modo anterior se perdia no fim.
        if (!audioActive) {
            audioActive = true
            // Para o toque ANTES de fixar a saida de audio. O toque recebido e um
            // Ringtone num coletor separado; se ele parar depois que a chamada fica
            // ativa, a parada rouba a rota e o viva-voz nao pegava em quem recebia a
            // ligacao (em quem ligava o "tuu" ja era no canal de voz, por isso pegava).
            tones.stop()
            audioRouter.onCallStarted(_state.value.speakerOn)
        }
        when (plan.mode) {
            "mesh" -> {
                engine.start()
                // Oferta so para quem ja atendeu. Oferecer a quem ainda esta
                // tocando fazia o outro lado responder sem microfone, e a voz
                // dele nunca chegava; com o app fechado a oferta ainda se perdia.
                engine.syncPeers(
                    plan.peers.filter { it.state == "joined" || it.state == "ringing" }
                        .associate { it.userId to (it.shouldOffer && it.state == "joined") }
                )
            }

            "sfu" -> {
                val url = plan.url
                val token = plan.token
                if (url != null && token != null) sfu.join(url, token, plan.room ?: currentCallId.orEmpty())
            }

            else -> Log.w(TAG, "servidor pediu modo ${plan.mode}, que este app nao conhece")
        }
    }

    private fun finish(call: CallDto?, message: String?) {
        (call?.id ?: currentCallId)?.let {
            closedCalls += it
            ringingShown -= it
        }
        currentCallId = null
        engine.stop()
        sfu.leave()
        if (audioActive) {
            audioActive = false
            audioRouter.onCallEnded()
        }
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
            // O servidor diz quantas pessoas cabem de verdade; trocar por um
            // texto generico escondia o numero de quem precisa de linha maior.
            "group_too_large" -> event.message
            "unauthorized" -> "Sua sessao expirou. Entre de novo."
            "group_not_found" -> "Este grupo nao existe mais."
            "network" -> "Sem conexao com o servidor."
            else -> event.message
        }
        joiningGroupId = null
        if (event.code == "unauthorized" && event.callId == null) {
            onUnauthorized?.invoke()
            return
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

    /**
     * Entra na sala de voz do grupo. Nao toca para ninguem: quem quiser, entra.
     * Sala com senha pede a senha; quem criou o grupo e a administracao entram
     * sem ela, e o servidor e quem confere.
     */
    fun joinGroup(groupId: Int, password: String? = null) {
        if (currentCallId != null) {
            _state.update { it.copy(message = "Saia da chamada atual antes de entrar no grupo.") }
            return
        }
        joiningGroupId = groupId
        _state.update { it.copy(message = null) }
        signaling.joinGroup(groupId, password)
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
        sfu.micEnabled = !muted
        currentCallId?.let { signaling.setMuted(it, muted) }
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

    private fun toneFor(state: CallUiState): CallTones.Mode = when {
        state.phase == CallPhase.INCOMING -> CallTones.Mode.RINGTONE
        state.phase == CallPhase.OUTGOING && state.call?.state == "ringing" -> CallTones.Mode.RINGBACK
        else -> CallTones.Mode.NONE
    }

    private fun titleFor(call: CallDto): String =
        if (call.isRoom) call.topic ?: "Grupo"
        else if (call.isGroup) "Chamada em grupo"
        else call.participants.firstOrNull { it.userId != myUserId }?.displayName ?: "Chamada"

    private fun reasonText(reason: String?): String = when (reason) {
        "timeout" -> "Ninguem atendeu"
        "rejected" -> "Chamada recusada"
        "busy" -> "A pessoa esta em outra chamada"
        "cancelled" -> "Chamada cancelada"
        "group_deleted" -> "O grupo foi apagado"
        else -> "Chamada encerrada"
    }

    private companion object {
        const val TAG = "VozCallManager"
        val LEFT_STATES = setOf("left", "rejected", "missed")
    }
}
