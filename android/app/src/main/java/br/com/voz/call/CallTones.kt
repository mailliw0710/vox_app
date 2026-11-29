package br.com.voz.call

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log

/**
 * Sons de chamada. Em modo self-managed o Telecom nao toca nada sozinho: sem
 * isto a ligacao recebida chega muda e quem liga fica no silencio, sem saber
 * se esta chamando.
 */
class CallTones(context: Context) {

    enum class Mode { NONE, RINGTONE, RINGBACK }

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            appContext.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            appContext.getSystemService(Vibrator::class.java)
        }

    private var mode = Mode.NONE
    private var ringtone: Ringtone? = null
    private var ringback: ToneGenerator? = null

    fun play(wanted: Mode) {
        if (wanted == mode) return
        stop()
        mode = wanted
        when (wanted) {
            Mode.RINGTONE -> startRingtone()
            Mode.RINGBACK -> startRingback()
            Mode.NONE -> Unit
        }
    }

    fun stop() {
        mode = Mode.NONE
        ringtone?.let { runCatching { it.stop() } }
        ringtone = null
        ringback?.let {
            runCatching { it.stopTone() }
            runCatching { it.release() }
        }
        ringback = null
        runCatching { vibrator?.cancel() }
    }

    // Chamada recebida: toque padrao do aparelho, respeitando silencioso e vibrar.
    private fun startRingtone() {
        val ringer = audioManager.ringerMode
        if (ringer != AudioManager.RINGER_MODE_SILENT) {
            runCatching {
                vibrator?.vibrate(
                    VibrationEffect.createWaveform(VIBRATION_PATTERN, 0),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build(),
                )
            }.onFailure { Log.w(TAG, "vibracao falhou: ${it.message}") }
        }
        if (ringer != AudioManager.RINGER_MODE_NORMAL) return

        val uri = RingtoneManager.getActualDefaultRingtoneUri(appContext, RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        ringtone = runCatching { RingtoneManager.getRingtone(appContext, uri) }.getOrNull()?.apply {
            audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isLooping = true
            runCatching { play() }.onFailure { Log.w(TAG, "toque falhou: ${it.message}") }
        }
    }

    // Quem liga: o "tuu... tuu..." de chamando, no canal de voz, pelo fone ou viva-voz.
    private fun startRingback() {
        ringback = runCatching { ToneGenerator(AudioManager.STREAM_VOICE_CALL, RINGBACK_VOLUME) }
            .onFailure { Log.w(TAG, "tom de chamando falhou: ${it.message}") }
            .getOrNull()
            ?.apply { startTone(ToneGenerator.TONE_SUP_RINGTONE) }
    }

    private companion object {
        const val TAG = "VozCallTones"
        const val RINGBACK_VOLUME = 80
        val VIBRATION_PATTERN = longArrayOf(0, 1000, 1000)
    }
}
