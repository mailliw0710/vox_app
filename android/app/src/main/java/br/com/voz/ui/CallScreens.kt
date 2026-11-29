package br.com.voz.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Mic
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.voz.VozApp
import br.com.voz.call.CallPhase
import br.com.voz.call.CallUiState
import br.com.voz.data.ParticipantDto
import br.com.voz.ui.theme.VozColors
import br.com.voz.ui.theme.VozTheme

/** Tela de chamada recebida. Aparece por cima da tela bloqueada. */
class IncomingCallActivity : ComponentActivity() {

    private val app get() = application as VozApp

    override fun onCreate(savedInstanceState: Bundle?) {
        darkCallBars()
        super.onCreate(savedInstanceState)
        showOverLockScreen()

        setContent {
            VozTheme(api = app.api) {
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
                    callerId = state.caller?.id,
                    callerAvatarVersion = state.caller?.avatarVersion,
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
        darkCallBars()
        super.onCreate(savedInstanceState)
        setContent {
            VozTheme(api = app.api) {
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

/** A tela de chamada e sempre escura, entao os icones da barra de status ficam claros. */
private fun ComponentActivity.darkCallBars() {
    enableEdgeToEdge(
        statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
    )
}

// ------------------------------------------------------------------ recebida

@Composable
fun IncomingCallContent(
    name: String,
    callerId: Int?,
    callerAvatarVersion: Long?,
    isGroup: Boolean,
    onAnswer: () -> Unit,
    onReject: () -> Unit,
) {
    Box(Modifier.fillMaxSize().background(VozColors.callBackground)) {
        Column(
            Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(40.dp))
                Text(
                    if (isGroup) "Chamada em grupo" else "Chamada de voz",
                    color = VozColors.CallMuted,
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(40.dp))
                PulsingAvatar(userId = callerId ?: 0, avatarVersion = callerAvatarVersion, name = name, size = 140.dp, pulsing = true)
                Spacer(Modifier.height(28.dp))
                Text(
                    name,
                    color = Color.White,
                    style = MaterialTheme.typography.headlineLarge,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    if (isGroup) "$name esta chamando voce e outras pessoas" else "esta ligando para voce",
                    color = VozColors.CallMuted,
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                )
            }

            Row(
                Modifier.fillMaxWidth().padding(bottom = 24.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                RoundAction(Icons.Filled.CallEnd, "Recusar", VozColors.Danger, Color.White, size = 76.dp, onClick = onReject)
                RoundAction(Icons.Filled.Call, "Atender", VozColors.Live, Color.White, size = 76.dp, onClick = onAnswer)
            }
        }
    }
}

// ------------------------------------------------------------------ em andamento

@Composable
fun OngoingCallContent(
    state: CallUiState,
    onToggleMic: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onHangup: () -> Unit,
) {
    val call = state.call
    val statusText = when {
        state.phase == CallPhase.OUTGOING -> "Chamando..."
        state.phase == CallPhase.ACTIVE && !state.mediaConnected -> "Conectando..."
        state.phase == CallPhase.ACTIVE -> "Em chamada"
        else -> "Chamada encerrada"
    }
    val waiting = state.phase == CallPhase.OUTGOING || (state.phase == CallPhase.ACTIVE && !state.mediaConnected)

    Box(Modifier.fillMaxSize().background(VozColors.callBackground)) {
        Column(
            Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 20.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(16.dp))
            Text(
                state.title,
                color = Color.White,
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            Text(statusText, color = VozColors.CallMuted, style = MaterialTheme.typography.bodyLarge)

            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (call != null && call.isGroup) {
                    GroupGrid(call.participants, state.speakingIds, state.selfId, state.micMuted)
                } else {
                    val other = call?.participants?.firstOrNull { it.userId != state.selfId }
                    val name = other?.displayName ?: state.caller?.displayName ?: state.title
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        PulsingAvatar(
                            userId = other?.userId ?: state.caller?.id ?: 0,
                            avatarVersion = other?.avatarVersion ?: state.caller?.avatarVersion,
                            name = name,
                            size = 160.dp,
                            pulsing = waiting,
                            muted = other?.muted == true,
                        )
                        if (other?.muted == true) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "$name esta com o microfone desligado",
                                color = VozColors.CallMuted,
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }

            CallControls(
                micMuted = state.micMuted,
                speakerOn = state.speakerOn,
                onToggleMic = onToggleMic,
                onToggleSpeaker = onToggleSpeaker,
                onHangup = onHangup,
            )
        }
    }
}

/**
 * Grade do grupo. Com dezenas de pessoas ela rola; quem esta falando vem
 * primeiro e ganha um anel verde, para dar para saber quem e quem sem video.
 */
@Composable
private fun GroupGrid(participants: List<ParticipantDto>, speaking: Set<Int>, selfId: Int?, selfMuted: Boolean) {
    val present = participants.filter { it.state == "joined" || it.state == "ringing" }
    val onLine = present.count { it.state == "joined" }
    val ringing = present.size - onLine
    val ordered = present.sortedWith(
        compareByDescending<ParticipantDto> { it.userId in speaking }
            .thenByDescending { it.state == "joined" }
            .thenBy { it.displayName.lowercase() }
    )
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxSize()) {
        Spacer(Modifier.height(20.dp))
        Surface(shape = CircleShape, color = VozColors.CallControl) {
            Text(
                if (ringing > 0) "$onLine na linha · $ringing chamando" else "$onLine na linha",
                color = Color.White,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 96.dp),
            contentPadding = PaddingValues(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(ordered, key = { it.userId }) { p ->
                val isSelf = p.userId == selfId
                // O proprio mudo aparece na hora, sem esperar a volta do servidor.
                ParticipantTile(p, talking = p.userId in speaking, isSelf = isSelf, muted = if (isSelf) selfMuted else p.muted)
            }
        }
    }
}

@Composable
private fun ParticipantTile(p: ParticipantDto, talking: Boolean, isSelf: Boolean, muted: Boolean) {
    val ringingNow = p.state == "ringing"
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.alpha(if (ringingNow) 0.55f else 1f),
    ) {
        Box {
            Avatar(
                userId = p.userId,
                avatarVersion = p.avatarVersion,
                name = p.displayName,
                size = 72.dp,
                modifier = Modifier.border(
                    width = 3.dp,
                    color = if (talking && !muted) VozColors.LiveDark else Color.Transparent,
                    shape = CircleShape,
                ),
            )
            if (muted && !ringingNow) MutedBadge(Modifier.align(Alignment.BottomEnd))
        }
        Spacer(Modifier.height(8.dp))
        Text(
            if (isSelf) "Voce" else p.displayName,
            color = Color.White,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (talking) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Text(
            when {
                ringingNow -> "chamando"
                muted -> "mudo"
                talking -> "falando"
                else -> " "
            },
            color = if (talking && !muted) VozColors.LiveDark else VozColors.CallMuted,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

/** Foto grande com ondas saindo dela enquanto toca ou conecta. */
@Composable
private fun PulsingAvatar(userId: Int, avatarVersion: Long?, name: String, size: Dp, pulsing: Boolean, muted: Boolean = false) {
    val transition = rememberInfiniteTransition(label = "pulso")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing), RepeatMode.Restart),
        label = "onda",
    )
    Box(Modifier.size(size * 1.6f), contentAlignment = Alignment.Center) {
        if (pulsing) {
            for (offset in listOf(0f, 0.5f)) {
                val p = (progress + offset) % 1f
                Box(
                    Modifier
                        .size(size)
                        .scale(1f + p * 0.55f)
                        .alpha((1f - p) * 0.35f)
                        .background(Color.White, CircleShape)
                )
            }
        }
        Box {
            Avatar(
                userId = userId,
                avatarVersion = avatarVersion,
                name = name,
                size = size,
                modifier = Modifier.border(4.dp, Color(0x33FFFFFF), CircleShape),
            )
            if (muted) MutedBadge(Modifier.align(Alignment.BottomEnd).padding(6.dp), size = 40.dp)
        }
    }
}

/** Selo vermelho com o microfone cortado, no canto da foto de quem esta no mudo. */
@Composable
private fun MutedBadge(modifier: Modifier = Modifier, size: Dp = 26.dp) {
    Box(
        modifier
            .size(size)
            .border(2.dp, VozColors.CallTop, CircleShape)
            .background(VozColors.Danger, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Filled.MicOff, contentDescription = "No mudo", tint = Color.White, modifier = Modifier.size(size * 0.55f))
    }
}

@Composable
private fun CallControls(
    micMuted: Boolean,
    speakerOn: Boolean,
    onToggleMic: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onHangup: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(32.dp),
        color = VozColors.CallControl,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 18.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.Top,
        ) {
            RoundAction(
                icon = if (micMuted) Icons.Filled.MicOff else Icons.Filled.Mic,
                label = if (micMuted) "Mudo" else "Microfone",
                color = if (micMuted) VozColors.CallControlOn else VozColors.CallControl,
                iconColor = if (micMuted) VozColors.CallTop else Color.White,
                onClick = onToggleMic,
            )
            RoundAction(
                icon = Icons.AutoMirrored.Filled.VolumeUp,
                label = "Viva voz",
                color = if (speakerOn) VozColors.CallControlOn else VozColors.CallControl,
                iconColor = if (speakerOn) VozColors.CallTop else Color.White,
                onClick = onToggleSpeaker,
            )
            RoundAction(Icons.Filled.CallEnd, "Desligar", VozColors.Danger, Color.White, onClick = onHangup)
        }
    }
}

@Composable
private fun RoundAction(
    icon: ImageVector,
    label: String,
    color: Color,
    iconColor: Color,
    size: Dp = 64.dp,
    onClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(onClick = onClick, shape = CircleShape, color = color, modifier = Modifier.size(size)) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = label, tint = iconColor, modifier = Modifier.size(size * 0.42f))
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge)
    }
}
