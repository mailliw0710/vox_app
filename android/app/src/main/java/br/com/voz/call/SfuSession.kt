package br.com.voz.call

import android.content.Context
import android.util.Log
import io.livekit.android.AudioOptions
import io.livekit.android.AudioType
import io.livekit.android.LiveKit
import io.livekit.android.LiveKitOverrides
import io.livekit.android.audio.NoAudioHandler
import io.livekit.android.events.DisconnectReason
import io.livekit.android.events.RoomEvent
import io.livekit.android.room.Room
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Chamada em grupo grande pelo SFU (LiveKit). Cada celular manda a propria voz
 * uma vez so e recebe a dos outros pelo servidor, em vez de abrir uma conexao
 * com cada participante como na malha.
 *
 * Quem decide se a chamada vai por aqui e o mediaPlan do servidor. O audio do
 * aparelho (modo de chamada, viva voz, foco) continua com o AudioRouter, como
 * na malha, por isso o LiveKit recebe um NoAudioHandler.
 */
class SfuSession(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onConnectedChanged: (Boolean) -> Unit,
    private val onSpeakersChanged: (Set<Int>) -> Unit,
    private val onLost: (String) -> Unit,
) {

    private var room: Room? = null
    private var events: Job? = null
    private var joinedRoom: String? = null

    var micEnabled: Boolean = true
        set(value) {
            field = value
            val current = room ?: return
            scope.launch { runCatching { current.localParticipant.setMicrophoneEnabled(value) } }
        }

    /** Entrar de novo na mesma sala nao faz nada: o call.state chega varias vezes. */
    fun join(url: String, token: String, roomName: String) {
        if (joinedRoom == roomName) return
        leave()
        joinedRoom = roomName

        val created = LiveKit.create(
            appContext = context.applicationContext,
            overrides = LiveKitOverrides(
                audioOptions = AudioOptions(
                    audioOutputType = AudioType.CallAudioType(),
                    audioHandler = NoAudioHandler(),
                ),
            ),
        )
        room = created

        events = scope.launch {
            created.events.events.collect { event ->
                when (event) {
                    is RoomEvent.Connected, is RoomEvent.Reconnected -> onConnectedChanged(true)
                    is RoomEvent.Reconnecting -> onConnectedChanged(false)
                    is RoomEvent.ActiveSpeakersChanged ->
                        onSpeakersChanged(event.speakers.mapNotNull { it.identity?.value?.toIntOrNull() }.toSet())
                    is RoomEvent.Disconnected -> {
                        onConnectedChanged(false)
                        // Saida pedida por nos ou sala fechada pelo servidor e o
                        // fim normal. O resto e queda que o LiveKit nao recuperou.
                        if (joinedRoom == roomName && event.reason !in EXPECTED_ENDS) {
                            onLost("A conexao com a chamada em grupo caiu.")
                        }
                    }
                    else -> Unit
                }
            }
        }

        scope.launch {
            runCatching {
                created.connect(url, token)
                created.localParticipant.setMicrophoneEnabled(micEnabled)
            }.onFailure {
                Log.e(TAG, "nao consegui entrar na sala: ${it.message}")
                if (joinedRoom == roomName) onLost("Nao consegui entrar na chamada em grupo.")
            }
        }
    }

    fun leave() {
        joinedRoom = null
        events?.cancel()
        events = null
        room?.let {
            runCatching { it.disconnect() }
            runCatching { it.release() }
        }
        room = null
        onSpeakersChanged(emptySet())
    }

    private companion object {
        const val TAG = "VozSfu"
        val EXPECTED_ENDS = setOf(
            DisconnectReason.CLIENT_INITIATED,
            DisconnectReason.ROOM_DELETED,
            DisconnectReason.ROOM_CLOSED,
            DisconnectReason.PARTICIPANT_REMOVED,
        )
    }
}
