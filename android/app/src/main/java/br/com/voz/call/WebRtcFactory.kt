package br.com.voz.call

import android.content.Context
import android.util.Log
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnectionFactory
import org.webrtc.audio.AudioDeviceModule
import org.webrtc.audio.JavaAudioDeviceModule

/**
 * A fabrica do WebRTC e cara e global: inicializa uma vez por processo.
 * Cancelamento de eco e supressao de ruido vao em hardware quando o aparelho
 * oferece, que e o que separa uma ligacao limpa de uma com microfonia.
 */
object WebRtcFactory {

    private const val TAG = "VozWebRtc"

    @Volatile
    private var factory: PeerConnectionFactory? = null
    private var audioDeviceModule: AudioDeviceModule? = null

    fun get(context: Context): PeerConnectionFactory = factory ?: synchronized(this) {
        factory ?: create(context.applicationContext).also { factory = it }
    }

    private fun create(context: Context): PeerConnectionFactory {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context)
                .setFieldTrials("WebRTC-Audio-Allow-Opus-Dtx/Enabled/")
                .createInitializationOptions()
        )

        val adm = JavaAudioDeviceModule.builder(context)
            .setUseHardwareAcousticEchoCanceler(JavaAudioDeviceModule.isBuiltInAcousticEchoCancelerSupported())
            .setUseHardwareNoiseSuppressor(JavaAudioDeviceModule.isBuiltInNoiseSuppressorSupported())
            .setAudioRecordErrorCallback(object : JavaAudioDeviceModule.AudioRecordErrorCallback {
                override fun onWebRtcAudioRecordInitError(msg: String) {
                    Log.e(TAG, "record init: $msg")
                }

                override fun onWebRtcAudioRecordStartError(
                    code: JavaAudioDeviceModule.AudioRecordStartErrorCode,
                    msg: String,
                ) {
                    Log.e(TAG, "record start: $code $msg")
                }

                override fun onWebRtcAudioRecordError(msg: String) {
                    Log.e(TAG, "record: $msg")
                }
            })
            .setAudioTrackErrorCallback(object : JavaAudioDeviceModule.AudioTrackErrorCallback {
                override fun onWebRtcAudioTrackInitError(msg: String) {
                    Log.e(TAG, "track init: $msg")
                }

                override fun onWebRtcAudioTrackStartError(
                    code: JavaAudioDeviceModule.AudioTrackStartErrorCode,
                    msg: String,
                ) {
                    Log.e(TAG, "track start: $code $msg")
                }

                override fun onWebRtcAudioTrackError(msg: String) {
                    Log.e(TAG, "track: $msg")
                }
            })
            .createAudioDeviceModule()

        audioDeviceModule = adm

        return PeerConnectionFactory.builder()
            .setAudioDeviceModule(adm)
            .setOptions(PeerConnectionFactory.Options())
            .createPeerConnectionFactory()
    }

    /** Restricoes de audio da chamada. Voz so, nada de video em lugar nenhum do app. */
    fun audioConstraints(): MediaConstraints = MediaConstraints().apply {
        mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
        mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
        mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
        mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
    }

    fun release() {
        factory?.dispose()
        factory = null
        audioDeviceModule?.release()
        audioDeviceModule = null
    }
}
