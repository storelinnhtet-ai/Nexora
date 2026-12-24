package com.example.nexora.platform

import android.media.AudioManager
import android.media.ToneGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Lightweight offline sound notification cue (no audio files or permissions required). */
object SoundFeedback {
    suspend fun playSuccess(enabled: Boolean) {
        if (!enabled) return
        withContext(Dispatchers.IO) {
            runCatching {
                val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 75)
                tone.startTone(ToneGenerator.TONE_PROP_ACK, 120)
                delay(160)
                tone.release()
            }
        }
    }

    suspend fun playError(enabled: Boolean) {
        if (!enabled) return
        withContext(Dispatchers.IO) {
            runCatching {
                val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80)
                tone.startTone(ToneGenerator.TONE_SUP_ERROR, 180)
                delay(220)
                tone.release()
            }
        }
    }
}
