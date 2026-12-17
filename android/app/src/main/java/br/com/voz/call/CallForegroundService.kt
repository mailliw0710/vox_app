package br.com.voz.call

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import br.com.voz.R
import br.com.voz.ui.OngoingCallActivity

/**
 * Servico em primeiro plano do tipo chamada.
 *
 * O Android mata processo em segundo plano sem cerimonia, e versoes novas
 * exigem declarar o tipo do servico. Enquanto esta notificacao existe, o
 * sistema entende que ha uma ligacao em andamento e deixa o app vivo.
 */
class CallForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val callId = intent?.getStringExtra(EXTRA_CALL_ID).orEmpty()
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: getString(R.string.em_chamada)
        val ongoing = intent?.getBooleanExtra(EXTRA_ONGOING, true) ?: true

        val notification = buildNotification(title, ongoing, callId)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_STICKY
    }

    private fun buildNotification(title: String, ongoing: Boolean, callId: String): Notification {
        ensureChannel(this)
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, OngoingCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val hangup = PendingIntent.getBroadcast(
            this,
            1,
            Intent(this, CallActionReceiver::class.java)
                .setAction(CallActionReceiver.ACTION_HANGUP)
                .putExtra(EXTRA_CALL_ID, callId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        // Estilo de chamada do proprio Android: o sistema desenha um botao
        // vermelho de desligar bem visivel, que aparece na tela bloqueada e no
        // alto da gaveta de notificacoes. Era o que faltava quando uma ligacao
        // de outro app tomava a tela: a pessoa voltava para o Voz e nao achava
        // como desligar. Com o CallStyle o botao fica sempre a um toque, venha
        // de onde vier. Em Android antigo o NotificationCompat cai no botao de
        // acao comum, que ja existia.
        val person = Person.Builder().setName(title).setImportant(true).build()
        val callStyle = NotificationCompat.CallStyle.forOngoingCall(person, hangup)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle(title)
            .setContentText(getString(if (ongoing) R.string.em_chamada else R.string.chamando))
            .setStyle(callStyle)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setColorized(true)
            .setColor(NOTIFICATION_COLOR)
            .setOngoing(true)
            .setUsesChronometer(ongoing)
            .setContentIntent(open)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "voz_calls"
        private const val NOTIFICATION_ID = 4711
        // Verde do app, para o cartao colorido da notificacao de chamada.
        private const val NOTIFICATION_COLOR = 0xFF1E8E5A.toInt()
        private const val EXTRA_CALL_ID = "call_id"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_ONGOING = "ongoing"

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.canal_chamadas),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.canal_chamadas_desc)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            manager.createNotificationChannel(channel)
        }

        fun start(context: Context, callId: String, title: String, ongoing: Boolean) {
            val intent = Intent(context, CallForegroundService::class.java)
                .putExtra(EXTRA_CALL_ID, callId)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_ONGOING, ongoing)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
                else context.startService(intent)
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, CallForegroundService::class.java)) }
        }
    }
}
