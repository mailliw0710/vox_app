package br.com.voz.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.voz.VozApp
import br.com.voz.call.CallPhase
import br.com.voz.call.CallUiState

/** Tela de chamada recebida. Aparece por cima da tela bloqueada. */
class IncomingCallActivity : ComponentActivity() {

    private val app get() = application as VozApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showOverLockScreen()

        setContent {
            MaterialTheme {
                val state by app.callManager.state.collectAsStateWithLifecycle()
                val callerName = intent.getStringExtra(EXTRA_NAME) ?: state.title

                LaunchedEffect(state.phase) {
                    when (state.phase) {
                        CallPhase.ACTIVE -> {
                            startActivity(Intent(this@IncomingCallActivity, OngoingCallActivity::class.java))
                            finish()
                        }

                        CallPhase.IDLE, CallPhase.ENDED -> finish()
                        else -> Unit
                    }
                }

                IncomingCallContent(
                    name = callerName,
                    isGroup = intent.getBooleanExtra(EXTRA_GROUP, false),
                    onAnswer = { app.callManager.answer() },
                    onReject = { app.callManager.reject(); finish() },
                )
            }
        }
    }

    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        }
    }

    companion object {
        private const val EXTRA_CALL_ID = "call_id"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_GROUP = "group"

        fun launch(context: Context, callId: String, name: String, isGroup: Boolean) {
            val intent = Intent(context, IncomingCallActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(EXTRA_CALL_ID, callId)
                .putExtra(EXTRA_NAME, name)
                .putExtra(EXTRA_GROUP, isGroup)
            runCatching { context.startActivity(intent) }
        }

        /**
         * Quem cancelou foi o outro lado. Nao ha como fechar a Activity daqui
         * sem referencia, entao o proprio estado do CallManager a derruba.
         * Este metodo existe para o push tambem funcionar com o app dormindo.
         */
        fun dismiss(context: Context, callId: String) {
            (context.applicationContext as? VozApp)?.callManager?.dismissMessage()
        }
    }
}

/** Tela da chamada em andamento. */
class OngoingCallActivity : ComponentActivity() {

    private val app get() = application as VozApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                val state by app.callManager.state.collectAsStateWithLifecycle()

                LaunchedEffect(state.phase) {
                    if (state.phase == CallPhase.IDLE || state.phase == CallPhase.ENDED) finish()
                }

                OngoingCallContent(
                    state = state,
                    onToggleMic = { app.callManager.toggleMic() },
                    onToggleSpeaker = { app.callManager.toggleSpeaker() },
                    onHangup = { app.callManager.hangup() },
                )
            }
        }
    }
}

@Composable
fun IncomingCallContent(
    name: String,
    isGroup: Boolean,
    onAnswer: () -> Unit,
    onReject: () -> Unit,
) {
    Surface(color = Color(0xFF101418), modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(64.dp))
                Text(
                    if (isGroup) "Chamada em grupo" else "Chamada recebida",
                    color = Color(0xFF9AA4B2),
                )
                Spacer(Modifier.height(12.dp))
                Text(name, color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 40.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                CallButton(color = Color(0xFFB42318), onClick = onReject) {
                    Icon(Icons.Filled.CallEnd, contentDescription = "Recusar", tint = Color.White)
                }
                CallButton(color = Color(0xFF128A52), onClick = onAnswer) {
                    Icon(Icons.Filled.Call, contentDescription = "Atender", tint = Color.White)
                }
            }
        }
    }
}

@Composable
fun OngoingCallContent(
    state: CallUiState,
    onToggleMic: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onHangup: () -> Unit,
) {
    val statusText = when {
        state.phase == CallPhase.OUTGOING -> "Chamando"
        state.phase == CallPhase.ACTIVE && !state.mediaConnected -> "Conectando"
        state.phase == CallPhase.ACTIVE -> "Em chamada"
        else -> "Chamada encerrada"
    }

    Surface(color = Color(0xFF101418), modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(64.dp))
                Text(state.title, color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text(statusText, color = Color(0xFF9AA4B2))

                state.call?.takeIf { it.isGroup }?.let { call ->
                    Spacer(Modifier.height(20.dp))
                    call.participants.filter { it.state == "joined" || it.state == "ringing" }.forEach {
                        Text(
                            "${it.displayName} ${if (it.state == "ringing") "chamando" else "na linha"}",
                            color = Color(0xFF9AA4B2),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    CallButton(
                        color = if (state.micMuted) Color(0xFF3A4150) else Color(0xFF232A35),
                        onClick = onToggleMic,
                    ) {
                        Icon(
                            if (state.micMuted) Icons.Filled.MicOff else Icons.Filled.Mic,
                            contentDescription = "Mudo",
                            tint = Color.White,
                        )
                    }
                    CallButton(
                        color = if (state.speakerOn) Color(0xFF3A4150) else Color(0xFF232A35),
                        onClick = onToggleSpeaker,
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = "Viva voz",
                            tint = Color.White,
                        )
                    }
                }

                Spacer(Modifier.height(36.dp))
                CallButton(color = Color(0xFFB42318), onClick = onHangup) {
                    Icon(Icons.Filled.CallEnd, contentDescription = "Desligar", tint = Color.White)
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun CallButton(
    color: Color,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Surface(
        color = color,
        modifier = Modifier.size(72.dp).clip(CircleShape),
        onClick = onClick,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().background(color),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) { content() }
    }
}
