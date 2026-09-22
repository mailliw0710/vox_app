package br.com.voz.call

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.util.Log
import java.util.concurrent.ConcurrentHashMap

/**
 * Integracao com o Telecom do proprio Android em modo self-managed.
 *
 * E o que faz a ligacao aparecer na tela bloqueada como chamada de verdade,
 * respeitar o "nao perturbe", pausar a musica e conviver com uma ligacao normal
 * chegando ao mesmo tempo. Sem isso o app vira uma notificacao qualquer que o
 * usuario perde no meio das outras.
 */
class VozConnectionService : ConnectionService() {

    override fun onCreateIncomingConnection(
        handle: PhoneAccountHandle?,
        request: ConnectionRequest?,
    ): Connection {
        val callId = request?.extras?.getString(EXTRA_CALL_ID).orEmpty()
        val name = request?.extras?.getString(EXTRA_CALLER_NAME) ?: "Chamada"
        return VozConnection(callId).apply {
            setCallerDisplayName(name, TelecomManager.PRESENTATION_ALLOWED)
            setAddress(Uri.fromParts(PhoneAccount.SCHEME_SIP, callId, null), TelecomManager.PRESENTATION_ALLOWED)
            setRinging()
            TelecomBridge.register(callId, this)
        }
    }

    override fun onCreateOutgoingConnection(
        handle: PhoneAccountHandle?,
        request: ConnectionRequest?,
    ): Connection {
        val callId = request?.extras?.getString(EXTRA_CALL_ID).orEmpty()
        val name = request?.extras?.getString(EXTRA_CALLER_NAME) ?: "Chamada"
        return VozConnection(callId).apply {
            setCallerDisplayName(name, TelecomManager.PRESENTATION_ALLOWED)
            setDialing()
            TelecomBridge.register(callId, this)
        }
    }

    override fun onCreateIncomingConnectionFailed(handle: PhoneAccountHandle?, request: ConnectionRequest?) {
        Log.w(TAG, "Telecom recusou a chamada recebida. Caindo para a tela propria.")
    }

    companion object {
        const val TAG = "VozTelecom"
        const val EXTRA_CALL_ID = "br.com.voz.CALL_ID"
        const val EXTRA_CALLER_NAME = "br.com.voz.CALLER_NAME"
    }
}

class VozConnection(private val callId: String) : Connection() {

    init {
        connectionProperties = PROPERTY_SELF_MANAGED
        connectionCapabilities = CAPABILITY_MUTE or CAPABILITY_SUPPORT_HOLD or CAPABILITY_HOLD
        audioModeIsVoip = true
    }

    override fun onAnswer() {
        TelecomBridge.actions?.onAnswer(callId)
        setActive()
    }

    override fun onReject() {
        TelecomBridge.actions?.onReject(callId)
        setDisconnected(DisconnectCause(DisconnectCause.REJECTED))
        destroy()
    }

    override fun onDisconnect() {
        TelecomBridge.actions?.onHangup(callId)
        setDisconnected(DisconnectCause(DisconnectCause.LOCAL))
        destroy()
    }

    override fun onAbort() {
        TelecomBridge.actions?.onHangup(callId)
        setDisconnected(DisconnectCause(DisconnectCause.CANCELED))
        destroy()
    }
}

/**
 * Ponte entre o CallManager e o Telecom. Existe porque o ConnectionService e
 * instanciado pelo sistema, nao por nos, e precisa achar o resto do app.
 */
object TelecomBridge {

    interface Actions {
        fun onAnswer(callId: String)
        fun onReject(callId: String)
        fun onHangup(callId: String)
    }

    var actions: Actions? = null

    private val connections = ConcurrentHashMap<String, VozConnection>()
    private var accountHandle: PhoneAccountHandle? = null

    fun register(callId: String, connection: VozConnection) {
        connections[callId] = connection
    }

    /** Registra a conta de chamada uma vez. Sem isso o Telecom recusa tudo. */
    fun ensureAccount(context: Context): PhoneAccountHandle? {
        accountHandle?.let { return it }
        val telecom = context.getSystemService(TelecomManager::class.java) ?: return null
        val handle = PhoneAccountHandle(ComponentName(context, VozConnectionService::class.java), "voz")
        val account = PhoneAccount.builder(handle, "Voz")
            .setCapabilities(PhoneAccount.CAPABILITY_SELF_MANAGED)
            .setShortDescription("Ligacoes do app Voz")
            .addSupportedUriScheme(PhoneAccount.SCHEME_SIP)
            .build()
        return runCatching {
            telecom.registerPhoneAccount(account)
            accountHandle = handle
            handle
        }.onFailure { Log.w(VozConnectionService.TAG, "conta de chamada recusada: ${it.message}") }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    fun reportIncoming(context: Context, callId: String, callerName: String) {
        val handle = ensureAccount(context) ?: return
        val telecom = context.getSystemService(TelecomManager::class.java) ?: return
        val extras = Bundle().apply {
            putParcelable(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS, Uri.fromParts(PhoneAccount.SCHEME_SIP, callId, null))
            putBundle(
                TelecomManager.EXTRA_INCOMING_CALL_EXTRAS,
                Bundle().apply {
                    putString(VozConnectionService.EXTRA_CALL_ID, callId)
                    putString(VozConnectionService.EXTRA_CALLER_NAME, callerName)
                },
            )
            putString(VozConnectionService.EXTRA_CALL_ID, callId)
            putString(VozConnectionService.EXTRA_CALLER_NAME, callerName)
        }
        runCatching { telecom.addNewIncomingCall(handle, extras) }
            .onFailure { Log.w(VozConnectionService.TAG, "addNewIncomingCall falhou: ${it.message}") }
    }

    fun reportActive(callId: String) {
        connections[callId]?.setActive()
    }

    fun reportEnded(callId: String?) {
        if (callId == null) {
            connections.values.forEach { it.setDisconnected(DisconnectCause(DisconnectCause.REMOTE)); it.destroy() }
            connections.clear()
            return
        }
        connections.remove(callId)?.let {
            it.setDisconnected(DisconnectCause(DisconnectCause.REMOTE))
            it.destroy()
        }
    }
}
