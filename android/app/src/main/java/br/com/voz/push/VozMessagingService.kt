package br.com.voz.push

import android.util.Log
import br.com.voz.VozApp
import br.com.voz.call.TelecomBridge
import br.com.voz.ui.IncomingCallActivity
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Chegada da chamada com o app fechado.
 *
 * A mensagem vem como dados de prioridade alta e sem notificacao propria:
 * quem desenha a tela de chamada e o app, pelo Telecom, e nao a bandeja do
 * sistema. O push so serve para acordar o processo. O estado verdadeiro da
 * chamada continua vindo do servidor pelo socket, que sobe logo em seguida.
 */
class VozMessagingService : FirebaseMessagingService() {

    private val scope = CoroutineScope(Dispatchers.Main)

    override fun onNewToken(token: String) {
        val app = applicationContext as? VozApp ?: return
        scope.launch {
            app.session.savePushToken(token)
            runCatching { app.api.registerDevice(app.devicePayload(token)) }
                .onFailure { Log.w(TAG, "nao consegui registrar o token agora: ${it.message}") }
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val app = applicationContext as? VozApp ?: return
        val data = message.data
        val callId = data["callId"] ?: return

        when (data["type"]) {
            "call.incoming" -> {
                val fromName = data["fromName"] ?: "Chamada"
                val isGroup = data["kind"] == "group"

                // Acorda a sinalizacao para o resto da chamada seguir pelo socket.
                app.callManager.begin()

                TelecomBridge.reportIncoming(applicationContext, callId, fromName)
                IncomingCallActivity.launch(applicationContext, callId, fromName, isGroup)
            }

            "call.cancelled" -> {
                TelecomBridge.reportEnded(callId)
                IncomingCallActivity.dismiss(applicationContext, callId)
            }

            else -> Log.d(TAG, "push ignorado: ${data["type"]}")
        }
    }

    private companion object {
        const val TAG = "VozPush"
    }
}
