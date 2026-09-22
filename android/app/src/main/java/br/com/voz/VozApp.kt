package br.com.voz

import android.app.Application
import android.os.Build
import android.util.Log
import br.com.voz.call.CallForegroundService
import br.com.voz.call.CallManager
import br.com.voz.call.TelecomBridge
import br.com.voz.data.DevicePayload
import br.com.voz.data.Session
import br.com.voz.data.VozApi
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.Dispatchers

class VozApp : Application() {

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    lateinit var session: Session
        private set
    lateinit var api: VozApi
        private set
    lateinit var callManager: CallManager
        private set

    override fun onCreate() {
        super.onCreate()
        session = Session(this)
        api = VozApi(session)
        callManager = CallManager(this, scope, api, session)

        CallForegroundService.ensureChannel(this)
        TelecomBridge.ensureAccount(this)

        // O ConnectionService e criado pelo sistema e precisa chegar no CallManager.
        TelecomBridge.actions = object : TelecomBridge.Actions {
            override fun onAnswer(callId: String) = callManager.answer()
            override fun onReject(callId: String) = callManager.reject()
            override fun onHangup(callId: String) = callManager.hangup()
        }

        scope.launch {
            if (session.token() != null) {
                callManager.begin()
                refreshPushToken()
            }
        }
    }

    fun devicePayload(pushToken: String?) = DevicePayload(
        pushToken = pushToken,
        platform = "android",
        model = "${Build.MANUFACTURER} ${Build.MODEL}",
        appVersion = BuildConfig.VERSION_NAME,
    )

    /**
     * Sem google-services.json o Firebase nao inicializa. Isso nao pode derrubar
     * o app: significa apenas que a chamada so chega com o socket vivo.
     */
    fun refreshPushToken() {
        if (!BuildConfig.PUSH_ENABLED) {
            Log.i(TAG, "build sem Firebase: push desligado")
            return
        }
        runCatching {
            FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                scope.launch {
                    session.savePushToken(token)
                    runCatching { api.registerDevice(devicePayload(token)) }
                        .onFailure { Log.w(TAG, "registro do aparelho falhou: ${it.message}") }
                }
            }
        }.onFailure { Log.w(TAG, "Firebase indisponivel: ${it.message}") }
    }

    private companion object {
        const val TAG = "VozApp"
    }
}
