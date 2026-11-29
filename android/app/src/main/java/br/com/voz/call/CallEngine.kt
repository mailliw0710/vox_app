package br.com.voz.call

import android.content.Context
import android.util.Log
import br.com.voz.data.IceServerDto
import br.com.voz.data.SignalPayload
import br.com.voz.data.StatsSample
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.util.concurrent.ConcurrentHashMap

/**
 * Motor de midia em modo mesh: uma conexao ponto a ponto por participante.
 *
 * Aguenta bem ate o limite que o servidor impoe. Passando disso o caminho e
 * um SFU, e por isso quem decide o modo e o mediaPlan que vem do servidor,
 * nao o app: trocar de mesh para SFU nao deve exigir novo APK na mao de todos.
 */
class CallEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onLocalSignal: (peerId: Int, payload: SignalPayload) -> Unit,
    private val onPeerStateChanged: (peerId: Int, state: PeerConnection.IceConnectionState) -> Unit,
    private val onStatsSample: (StatsSample) -> Unit,
) {

    private val factory get() = WebRtcFactory.get(context)
    private val peers = ConcurrentHashMap<Int, PeerSession>()

    private var audioSource: AudioSource? = null
    private var localTrack: AudioTrack? = null
    private var iceServers: List<PeerConnection.IceServer> = emptyList()
    private var statsJob: Job? = null

    // Sinal que chega antes de a pessoa atender. Responder sem a faixa local
    // deixava a chamada so de ida: o outro ouvia nada deste lado.
    private val earlySignals = mutableListOf<Pair<Int, SignalPayload>>()

    var micEnabled: Boolean = true
        set(value) {
            field = value
            localTrack?.setEnabled(value)
        }

    private class PeerSession(val connection: PeerConnection) {
        var remoteDescriptionSet = false
        val pendingCandidates = mutableListOf<IceCandidate>()
        var makingOffer = false
    }

    fun setIceServers(servers: List<IceServerDto>) {
        iceServers = servers.map { dto ->
            PeerConnection.IceServer.builder(dto.urls)
                .setUsername(dto.username.orEmpty())
                .setPassword(dto.credential.orEmpty())
                .createIceServer()
        }
    }

    fun start() {
        if (localTrack != null) return
        val source = factory.createAudioSource(WebRtcFactory.audioConstraints())
        audioSource = source
        localTrack = factory.createAudioTrack(LOCAL_TRACK_ID, source).apply { setEnabled(micEnabled) }
        startStatsLoop()
        val queued = earlySignals.toList()
        earlySignals.clear()
        queued.forEach { (peerId, payload) -> handleRemoteSignal(peerId, payload) }
    }

    /**
     * Sincroniza as conexoes com o plano de midia do servidor: cria o que falta,
     * derruba quem saiu. Chamado a cada call.state, entao entrar e sair de uma
     * chamada em grupo no meio nao precisa de codigo especial.
     */
    fun syncPeers(desired: Map<Int, Boolean>) {
        for ((peerId, shouldOffer) in desired) {
            val session = peers.getOrPut(peerId) { createPeer(peerId) }
            if (shouldOffer && !session.makingOffer && session.connection.remoteDescription == null) {
                makeOffer(peerId, session)
            }
        }
        peers.keys.filter { it !in desired.keys }.forEach { closePeer(it) }
    }

    private fun createPeer(peerId: Int): PeerSession {
        val config = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            // Coleta continua e o que permite trocar de wifi para dados no meio
            // da conversa sem derrubar a chamada.
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            keyType = PeerConnection.KeyType.ECDSA
            enableImplicitRollback = true
        }

        val observer = object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate) {
                onLocalSignal(
                    peerId,
                    SignalPayload(
                        kind = "ice",
                        candidate = candidate.sdp,
                        sdpMid = candidate.sdpMid,
                        sdpMLineIndex = candidate.sdpMLineIndex,
                    ),
                )
            }

            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                Log.d(TAG, "peer $peerId ice=$state")
                onPeerStateChanged(peerId, state)
                if (state == PeerConnection.IceConnectionState.FAILED) {
                    // Rede trocou embaixo da chamada. Reiniciar o ICE recupera
                    // sem precisar derrubar e ligar de novo.
                    peers[peerId]?.connection?.restartIce()
                }
            }

            override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) {
                (receiver.track() as? AudioTrack)?.setEnabled(true)
            }

            override fun onTrack(transceiver: RtpTransceiver) {
                (transceiver.receiver.track() as? AudioTrack)?.setEnabled(true)
            }

            override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
            override fun onAddStream(stream: MediaStream) = Unit
            override fun onRemoveStream(stream: MediaStream) = Unit
            override fun onDataChannel(channel: DataChannel) = Unit
            override fun onRenegotiationNeeded() = Unit
        }

        val connection = requireNotNull(factory.createPeerConnection(config, observer)) {
            "nao consegui criar a conexao com o participante $peerId"
        }
        localTrack?.let { connection.addTrack(it, listOf(STREAM_ID)) }
        return PeerSession(connection)
    }

    private fun makeOffer(peerId: Int, session: PeerSession) {
        session.makingOffer = true
        session.connection.createOffer(object : SimpleSdpObserver("createOffer") {
            override fun onCreateSuccess(description: SessionDescription) {
                session.connection.setLocalDescription(object : SimpleSdpObserver("setLocal:offer") {
                    override fun onSetSuccess() {
                        onLocalSignal(peerId, SignalPayload(kind = "offer", sdp = description.description))
                    }
                }, description)
            }

            override fun onCreateFailure(error: String) {
                session.makingOffer = false
                Log.e(TAG, "oferta para $peerId falhou: $error")
            }
        }, MediaConstraints())
    }

    fun handleRemoteSignal(peerId: Int, payload: SignalPayload) {
        if (localTrack == null) {
            earlySignals += peerId to payload
            return
        }
        val session = peers.getOrPut(peerId) { createPeer(peerId) }
        when (payload.kind) {
            "offer" -> {
                val remote = SessionDescription(SessionDescription.Type.OFFER, payload.sdp.orEmpty())
                session.connection.setRemoteDescription(object : SimpleSdpObserver("setRemote:offer") {
                    override fun onSetSuccess() {
                        session.remoteDescriptionSet = true
                        drainCandidates(session)
                        answerTo(peerId, session)
                    }
                }, remote)
            }

            "answer" -> {
                val remote = SessionDescription(SessionDescription.Type.ANSWER, payload.sdp.orEmpty())
                session.connection.setRemoteDescription(object : SimpleSdpObserver("setRemote:answer") {
                    override fun onSetSuccess() {
                        session.remoteDescriptionSet = true
                        session.makingOffer = false
                        drainCandidates(session)
                    }
                }, remote)
            }

            "ice" -> {
                val candidate = IceCandidate(
                    payload.sdpMid.orEmpty(),
                    payload.sdpMLineIndex ?: 0,
                    payload.candidate.orEmpty(),
                )
                // Candidato que chega antes da descricao remota e descartado pelo
                // WebRTC. Guardamos e aplicamos depois.
                if (session.remoteDescriptionSet) session.connection.addIceCandidate(candidate)
                else session.pendingCandidates.add(candidate)
            }

            else -> Log.w(TAG, "sinal desconhecido: ${payload.kind}")
        }
    }

    private fun drainCandidates(session: PeerSession) {
        session.pendingCandidates.forEach { session.connection.addIceCandidate(it) }
        session.pendingCandidates.clear()
    }

    private fun answerTo(peerId: Int, session: PeerSession) {
        session.connection.createAnswer(object : SimpleSdpObserver("createAnswer") {
            override fun onCreateSuccess(description: SessionDescription) {
                session.connection.setLocalDescription(object : SimpleSdpObserver("setLocal:answer") {
                    override fun onSetSuccess() {
                        onLocalSignal(peerId, SignalPayload(kind = "answer", sdp = description.description))
                    }
                }, description)
            }
        }, MediaConstraints())
    }

    private fun closePeer(peerId: Int) {
        peers.remove(peerId)?.connection?.let {
            runCatching { it.close() }
            runCatching { it.dispose() }
        }
    }

    // Instrumentacao desde o primeiro deploy: gargalo se mede, nao se adivinha.
    private fun startStatsLoop() {
        statsJob?.cancel()
        statsJob = scope.launch {
            while (isActive) {
                delay(STATS_INTERVAL_MS)
                val connection = peers.values.firstOrNull()?.connection ?: continue
                connection.getStats { report ->
                    var rtt: Double? = null
                    var jitter: Double? = null
                    var loss: Double? = null
                    var level: Double? = null
                    var relayed = false

                    for (stat in report.statsMap.values) {
                        val m = stat.members
                        when (stat.type) {
                            "candidate-pair" -> if (m["state"] == "succeeded") {
                                (m["currentRoundTripTime"] as? Number)?.let { rtt = it.toDouble() * 1000 }
                            }

                            "local-candidate", "remote-candidate" ->
                                if (m["candidateType"] == "relay") relayed = true

                            "inbound-rtp" -> if (m["kind"] == "audio") {
                                (m["jitter"] as? Number)?.let { jitter = it.toDouble() * 1000 }
                                val lost = (m["packetsLost"] as? Number)?.toDouble() ?: 0.0
                                val received = (m["packetsReceived"] as? Number)?.toDouble() ?: 0.0
                                if (received + lost > 0) loss = lost / (received + lost) * 100
                                (m["audioLevel"] as? Number)?.let { level = it.toDouble() }
                            }
                        }
                    }

                    onStatsSample(
                        StatsSample(
                            rttMs = rtt,
                            jitterMs = jitter,
                            packetLossPct = loss,
                            audioLevel = level,
                            relayed = relayed,
                        )
                    )
                }
            }
        }
    }

    fun stop() {
        earlySignals.clear()
        statsJob?.cancel()
        statsJob = null
        peers.keys.toList().forEach { closePeer(it) }
        localTrack?.let { runCatching { it.dispose() } }
        localTrack = null
        audioSource?.let { runCatching { it.dispose() } }
        audioSource = null
    }

    private open class SimpleSdpObserver(private val label: String) : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) = Unit
        override fun onSetSuccess() = Unit

        override fun onCreateFailure(error: String) {
            Log.e(TAG, "$label falhou: $error")
        }

        override fun onSetFailure(error: String) {
            Log.e(TAG, "$label falhou: $error")
        }
    }

    private companion object {
        const val TAG = "VozCallEngine"
        const val LOCAL_TRACK_ID = "voz_audio"
        const val STREAM_ID = "voz_stream"
        const val STATS_INTERVAL_MS = 5_000L
    }
}
