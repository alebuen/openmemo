package com.openmemo.glasses.service

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/** Silences whatever the phone is playing (an assistant reading its answer) until it has stopped, 20 s at most. */
object SoundGuard {
    private const val MAX_MS = 20_000L
    private val handler = Handler(Looper.getMainLooper())
    private var unmute: Runnable? = null

    fun muteUntilQuiet(context: Context) {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        val stream = AudioManager.STREAM_MUSIC
        handler.post {
            if (unmute == null && runCatching { audio.isStreamMute(stream) }.getOrDefault(false)) return@post // the user muted it
            runCatching { audio.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0) }
            unmute?.let { handler.removeCallbacks(it) }
            val started = System.currentTimeMillis()
            val check = object : Runnable {
                override fun run() {
                    val elapsed = System.currentTimeMillis() - started
                    val playing = runCatching { audio.isMusicActive }.getOrDefault(false)
                    if (elapsed >= MAX_MS || (elapsed >= 1_500L && !playing)) {
                        runCatching { audio.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0) }
                        unmute = null
                    } else {
                        handler.postDelayed(this, 500L)
                    }
                }
            }
            unmute = check
            handler.postDelayed(check, 500L)
        }
    }

    /** Gives the sound back at once (a new question is starting). */
    fun restore(context: Context) {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        handler.post {
            val pending = unmute ?: return@post
            handler.removeCallbacks(pending)
            unmute = null
            runCatching { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0) }
        }
    }
}
