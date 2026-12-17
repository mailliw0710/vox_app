package br.com.voz.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import br.com.voz.data.CallDto
import br.com.voz.data.CallerDto
import br.com.voz.data.IceServerDto
import br.com.voz.data.LimitsDto
import br.com.voz.data.MediaPlanDto
import br.com.voz.data.Session
import br.com.voz.data.SignalPayload
import br.com.voz.data.StatsSample
import br.com.voz.data.UserDto
import br.com.voz.data.VozApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

sealed interface SignalingEvent {
    data class Hello(
        val user: UserDto,
        val iceServers: List<IceServerDto>,
        val limits: LimitsDto,
        val activeCalls: List<CallDto>,
        /** Quem esta online agora; dai em diante chegam so as mudancas. */
        val online: List<Int> = emptyList(),
    ) : SignalingEvent

    data class Incoming(val call: CallDto, val from: CallerDto, val mediaPlan: MediaPlanDto) : SignalingEvent
    data class State(val call: CallDto, val mediaPlan: MediaPlanDto, val iceServers: List<IceServerDto>?) : SignalingEvent
    data class Signal(val callId: String, val from: Int, val payload: SignalPayload) : SignalingEvent
    data class IceServers(val servers: List<IceServerDto>) : SignalingEvent
    data class Failure(val code: String, val message: String, val callId: String?) : SignalingEvent
    /** Lista de grupos mudou no servidor: quem mostra a lista recarrega. */
    data object GroupsChanged : SignalingEvent
    data class Presence(val userId: Int, val online: Boolean) : SignalingEvent
    /** Chegou, foi aceito ou recusado um pedido de contato: recarregar a lista. */
    data object ContactsChanged : SignalingEvent
}

enum class ConnectionState { OFFLINE, CONNECTING, ONLINE }

/**
 * Socket de sinalizacao com reconexao propria.
 *
 * Em rede movel o socket morre sem aviso o tempo todo: o aparelho troca de
 * celula, sai do wifi, dorme. Por isso nada aqui assume que estar conectado
 * agora significa continuar conectado. Ao reconectar mandamos "sync" e o
 * servidor devolve o estado verdadeiro das chamadas, em vez de confiarmos
 * no que tinha na memoria do app.
 */
class SignalingClient(
    private val context: Context,
    private val api: VozApi,
    private val session: Session,
    private val scope: CoroutineScope,
) {

    private val json: Json get() = api.json
    // Lido e escrito tambem pelas threads do OkHttp.
    @Volatile
    private var socket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var attempt = 0
    private val wantConnection = AtomicBoolean(false)

    // Acoes do usuario que nao podem se perder se o socket ainda nao abriu:
    // atender, recusar, desligar, ligar, entrar no grupo. O aparelho aceso
    // pelo push mostra a tela da chamada antes de o socket conectar, e um
    // "atender" tocado nesse instante caia no vazio: a chamada ficava tocando
    // para sempre e so desligar e ligar de novo resolvia. Todas essas acoes
    // carregam clientEventId, entao reenviar depois de conectar nao duplica nada.
    private val pending = ConcurrentLinkedQueue<String>()

    private val _events = MutableSharedFlow<SignalingEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<SignalingEvent> = _events

    private val _connection = MutableStateFlow(ConnectionState.OFFLINE)
    val connection: StateFlow<ConnectionState> = _connection

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            // Rede voltou: nao espera o backoff terminar, tenta na hora.
            if (wantConnection.get() && _connection.value != ConnectionState.ONLINE) {
                attempt = 0
                scope.launch { connectNow() }
            }
        }
    }

    fun start() {
        if (wantConnection.getAndSet(true)) return
        runCatching {
            connectivity?.registerNetworkCallback(
                NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
                networkCallback,
            )
        }
        scope.launch { connectNow() }
    }

    fun stop() {
        wantConnection.set(false)
        reconnectJob?.cancel()
        runCatching { connectivity?.unregisterNetworkCallback(networkCallback) }
        socket?.close(1000, "saindo")
        socket = null
        pending.clear()
        _connection.value = ConnectionState.OFFLINE
    }

    private suspend fun connectNow() {
        if (!wantConnection.get()) return
        // Ja tem socket abrindo ou aberto: nao abre outro. O onAvailable da rede
        // dispara logo no registro, junto com o start(), e as duas tentativas
        // se derrubavam em loop.
        if (socket != null && _connection.value != ConnectionState.OFFLINE) return
        val token = session.token() ?: return
        val old = socket
        socket = null
        old?.close(1000, "reconectando")
        _connection.value = ConnectionState.CONNECTING

        val request = Request.Builder().url(api.webSocketUrl(token)).build()
        val created = api.httpClient.newWebSocket(request, Listener())
        socket = created
    }

    private fun scheduleReconnect() {
        if (!wantConnection.get()) return
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            val backoffMs = minOf(30_000L, 1_000L * (1L shl minOf(attempt, 5)))
            attempt += 1
            delay(backoffMs)
            connectNow()
        }
    }

    /**
     * Um listener por socket. Eventos de um socket que ja foi trocado sao
     * ignorados: antes o listener era um so, e o "fechou" do socket antigo
     * mandava reconectar, o que fechava o novo, que mandava reconectar de novo.
     * O resultado era a faixa de "Reconectando" que nunca saia da tela.
     */
    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (webSocket !== socket) return
            attempt = 0
            _connection.value = ConnectionState.ONLINE
            send("sync")
            // Esvazia o que o usuario pediu enquanto o socket ainda abria.
            flushPending()
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (webSocket !== socket) return
            val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
            dispatch(root)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (webSocket !== socket) return
            Log.w(TAG, "socket caiu: ${t.message}")
            _connection.value = ConnectionState.OFFLINE
            scheduleReconnect()
        }

        // O servidor pediu para fechar: responde, senao a conexao fica meio aberta.
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (webSocket !== socket) return
            _connection.value = ConnectionState.OFFLINE
            if (code == 4001) {
                // token invalido: reconectar em loop so gasta bateria
                wantConnection.set(false)
                scope.launch { _events.emit(SignalingEvent.Failure("unauthorized", "Sessao expirada.", null)) }
                return
            }
            scheduleReconnect()
        }
    }

    private fun dispatch(root: JsonObject) {
        val type = root["type"]?.jsonPrimitive?.content ?: return
        scope.launch {
            runCatching {
                when (type) {
                    "hello" -> _events.emit(
                        SignalingEvent.Hello(
                            user = decode(root, "user"),
                            iceServers = decodeList(root, "iceServers"),
                            limits = root["limits"]?.let { json.decodeFromJsonElement(LimitsDto.serializer(), it) } ?: LimitsDto(),
                            activeCalls = decodeList(root, "activeCalls"),
                            online = decodeList(root, "online"),
                        )
                    )

                    "presence" -> _events.emit(
                        SignalingEvent.Presence(
                            userId = root["userId"]!!.jsonPrimitive.content.toInt(),
                            online = root["online"]!!.jsonPrimitive.content.toBoolean(),
                        )
                    )

                    "call.incoming" -> _events.emit(
                        SignalingEvent.Incoming(
                            call = decode(root, "call"),
                            from = decode(root, "from"),
                            mediaPlan = mediaPlan(root),
                        )
                    )

                    "call.state" -> _events.emit(
                        SignalingEvent.State(
                            call = decode(root, "call"),
                            mediaPlan = mediaPlan(root),
                            iceServers = root["iceServers"]?.let { decodeList(root, "iceServers") },
                        )
                    )

                    "signal" -> _events.emit(
                        SignalingEvent.Signal(
                            callId = root["callId"]!!.jsonPrimitive.content,
                            from = root["from"]!!.jsonPrimitive.content.toInt(),
                            payload = decode(root, "signal"),
                        )
                    )

                    "ice.servers" -> _events.emit(SignalingEvent.IceServers(decodeList(root, "iceServers")))

                    // "sync" chega como lista de pares call/mediaPlan: o estado
                    // verdadeiro depois de uma queda de rede.
                    "sync" -> root["calls"]?.let { element ->
                        json.decodeFromJsonElement(ListSerializer(SyncEntry.serializer()), element)
                            .forEach { _events.emit(SignalingEvent.State(it.call, it.mediaPlan, null)) }
                    }

                    "error" -> _events.emit(
                        SignalingEvent.Failure(
                            code = root["error"]?.jsonPrimitive?.content ?: "erro",
                            message = root["message"]?.jsonPrimitive?.content ?: "Falha na chamada.",
                            callId = root["callId"]?.jsonPrimitive?.content,
                        )
                    )

                    "groups.changed" -> _events.emit(SignalingEvent.GroupsChanged)

                    "contacts.changed" -> _events.emit(SignalingEvent.ContactsChanged)

                    "pong" -> Unit
                    else -> Log.d(TAG, "tipo ignorado: $type")
                }
            }.onFailure { Log.w(TAG, "falha lendo mensagem $type: ${it.message}") }
        }
    }

    @Serializable
    private data class SyncEntry(val call: CallDto, val mediaPlan: MediaPlanDto = MediaPlanDto())

    // Serializer explicito de proposito: a versao reificada depende de um import
    // proprio e, sem ele, o compilador resolve para a sobrecarga errada.
    private inline fun <reified T> decode(root: JsonObject, key: String): T =
        json.decodeFromJsonElement(serializer<T>(), root[key]!!)

    private inline fun <reified T> decodeList(root: JsonObject, key: String): List<T> =
        root[key]?.let { json.decodeFromJsonElement(ListSerializer(serializer<T>()), it) } ?: emptyList()

    private fun mediaPlan(root: JsonObject): MediaPlanDto =
        root["mediaPlan"]?.let { json.decodeFromJsonElement(MediaPlanDto.serializer(), it) } ?: MediaPlanDto()

    // --------------------------------------------------------------- envio

    private fun send(type: String, queued: Boolean = false, build: JsonObjectBuilder.() -> Unit = {}) {
        val payload = buildJsonObject {
            put("type", type)
            build()
        }
        val text = payload.toString()
        if (socket?.send(text) == true) return
        if (queued) {
            pending.add(text)
            Log.w(TAG, "mensagem $type na fila ate o socket abrir")
            // Garante que existe uma tentativa de conexao em curso para
            // esvaziar a fila; connectNow nao abre um segundo socket a toa.
            if (wantConnection.get()) scope.launch { connectNow() }
        } else {
            Log.w(TAG, "mensagem $type nao saiu, socket indisponivel")
        }
    }

    /** Reenvia, em ordem, o que ficou na fila enquanto o socket estava fora. */
    private fun flushPending() {
        val s = socket ?: return
        while (true) {
            val next = pending.peek() ?: break
            if (s.send(next)) pending.poll() else break
        }
    }

    /** clientEventId torna a acao idempotente: reenvio depois de queda nao duplica nada. */
    fun startCall(targets: List<Int>, group: Boolean, clientEventId: String = UUID.randomUUID().toString()) =
        send("call.start", queued = true) {
            put("kind", if (group) "group" else "direct")
            put("clientEventId", clientEventId)
            putJsonArray("targets") { targets.forEach { add(it) } }
        }

    fun answer(callId: String, clientEventId: String = UUID.randomUUID().toString()) = send("call.answer", queued = true) {
        put("callId", callId)
        put("clientEventId", clientEventId)
    }

    fun reject(callId: String, reason: String = "rejected", clientEventId: String = UUID.randomUUID().toString()) =
        send("call.reject", queued = true) {
            put("callId", callId)
            put("reason", reason)
            put("clientEventId", clientEventId)
        }

    fun hangup(callId: String, clientEventId: String = UUID.randomUUID().toString()) = send("call.hangup", queued = true) {
        put("callId", callId)
        put("clientEventId", clientEventId)
    }

    fun sendSignal(callId: String, to: Int, payload: SignalPayload) = send("signal") {
        put("callId", callId)
        put("to", to)
        put("signal", json.encodeToJsonElement(SignalPayload.serializer(), payload))
    }

    fun sendStats(callId: String, sample: StatsSample) = send("stats") {
        put("callId", callId)
        put("sample", json.encodeToJsonElement(StatsSample.serializer(), sample))
    }

    fun joinGroup(groupId: Int, password: String? = null, clientEventId: String = UUID.randomUUID().toString()) =
        send("group.join", queued = true) {
            put("groupId", groupId)
            put("clientEventId", clientEventId)
            if (password != null) put("password", password)
        }

    /** Avisa a chamada que o microfone foi desligado ou ligado, para os outros verem. */
    fun setMuted(callId: String, muted: Boolean) = send("call.mute") {
        put("callId", callId)
        put("muted", muted)
    }

    fun requestSync() = send("sync")

    private companion object {
        const val TAG = "VozSignaling"
    }
}
