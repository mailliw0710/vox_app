package br.com.voz.call

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.util.Log

/**
 * Roteamento de audio da chamada. A API mudou no Android 12, entao o caminho
 * novo e o antigo convivem aqui e o resto do app nao precisa saber disso.
 */
class AudioRouter(context: Context) {

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var focusRequest: AudioFocusRequest? = null
    private var previousMode = AudioManager.MODE_NORMAL

    fun onCallStarted(speakerOn: Boolean) {
        previousMode = audioManager.mode
        requestFocus()
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        setSpeaker(speakerOn)
    }

    fun setSpeaker(on: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val wanted = if (on) AudioDeviceInfo.TYPE_BUILTIN_SPEAKER else AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            val device = audioManager.availableCommunicationDevices.firstOrNull { it.type == wanted }
            // setCommunicationDevice devolve um boolean: quando ele recusa (false),
            // antes a gente saia aqui e a saida nunca trocava. Agora cai no fallback.
            val ok = device != null && runCatching { audioManager.setCommunicationDevice(device) }
                .onFailure { Log.w(TAG, "nao consegui trocar a saida: ${it.message}") }
                .getOrDefault(false)
            if (ok) return
            Log.w(TAG, "saida de comunicacao nao aceita, usando isSpeakerphoneOn")
        }
        @Suppress("DEPRECATION")
        audioManager.isSpeakerphoneOn = on
    }

    private fun requestFocus() {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(attributes)
            .build()
        focusRequest = request
        audioManager.requestAudioFocus(request)
    }

    fun onCallEnded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { audioManager.clearCommunicationDevice() }
        } else {
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = false
        }
        audioManager.mode = previousMode
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    private companion object {
        const val TAG = "VozAudioRouter"
    }
}
