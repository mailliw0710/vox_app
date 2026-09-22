package br.com.voz.call

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import br.com.voz.VozApp

/** Botoes da notificacao de chamada. */
class CallActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val manager = (context.applicationContext as? VozApp)?.callManager ?: return
        when (intent.action) {
            ACTION_ANSWER -> manager.answer()
            ACTION_REJECT -> manager.reject()
            ACTION_HANGUP -> manager.hangup()
        }
    }

    companion object {
        const val ACTION_ANSWER = "br.com.voz.ANSWER"
        const val ACTION_REJECT = "br.com.voz.REJECT"
        const val ACTION_HANGUP = "br.com.voz.HANGUP"
    }
}
