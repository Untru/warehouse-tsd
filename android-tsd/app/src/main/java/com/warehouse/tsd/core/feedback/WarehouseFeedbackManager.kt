package com.warehouse.tsd.core.feedback

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

enum class FeedbackType {
    SCAN_OK,
    SCAN_ERROR,
    OVER_RECEIPT_WARNING,
    DOC_COMPLETED,
}

/**
 * Аудио- и вибро-обратная связь для «слепой» работы кладовщика
 * (различимые сигналы на успешный скан, ошибку/пересорт и превышение плана).
 */
class WarehouseFeedbackManager(context: Context) {

    private val toneGenerator = runCatching {
        ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90)
    }.getOrNull()

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    fun play(type: FeedbackType) {
        when (type) {
            FeedbackType.SCAN_OK -> {
                toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 90)
                vibrate(longArrayOf(0, 45))
            }
            FeedbackType.SCAN_ERROR -> {
                toneGenerator?.startTone(ToneGenerator.TONE_SUP_ERROR, 320)
                vibrate(longArrayOf(0, 140, 70, 140))
            }
            FeedbackType.OVER_RECEIPT_WARNING -> {
                toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP2, 220)
                vibrate(longArrayOf(0, 90, 60, 90))
            }
            FeedbackType.DOC_COMPLETED -> {
                toneGenerator?.startTone(ToneGenerator.TONE_PROP_ACK, 200)
                vibrate(longArrayOf(0, 80, 50, 120))
            }
        }
    }

    fun release() {
        runCatching { toneGenerator?.release() }
    }

    private fun vibrate(pattern: LongArray) {
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        runCatching {
            vib.vibrate(VibrationEffect.createWaveform(pattern, -1))
        }
    }
}
