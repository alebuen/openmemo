package com.openmemo.glasses.service

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.KeyCharacterMap
import android.view.KeyEvent

/**
 * Opens the phone's own assistant (Gemini, when it is the default digital assistant) so the user can
 * command the phone by voice: send a WhatsApp, call, set a timer, create an event. This is the same
 * request a Bluetooth headset's assistant button makes; the assistant listens through the glasses mic
 * when Android routes it there.
 *
 * Android only lets an app that is not on screen open another one when the user has allowed
 * "Display over other apps" for it ([canLaunchFromBackground]).
 */
object PhoneAssistant {
    private const val TAG = "OpenMemoAssistantBtn"

    fun canLaunchFromBackground(context: Context): Boolean = Settings.canDrawOverlays(context)

    @Volatile private var lastLaunchMs = 0L

    /** Whether OpenMemo opened the assistant within the last [windowMs] (a click then means "stop it"). */
    fun recentlyLaunched(windowMs: Long = 60_000L): Boolean =
        lastLaunchMs != 0L && SystemClock.elapsedRealtime() - lastLaunchMs < windowMs

    fun forget() { lastLaunchMs = 0L }

    /**
     * Holds a headset button down, as earbuds do: Android's media service treats it as a headset-button hold
     * and the assistant (Gemini) opens listening, hands-free, through the Bluetooth headset (the glasses).
     * Starting the assistant's voice intent directly is refused by Google for other apps; this route is not.
     */
    fun holdHeadsetButton(context: Context): Boolean {
        val audio = context.getSystemService(AudioManager::class.java) ?: return false
        return runCatching {
            val code = KeyEvent.KEYCODE_HEADSETHOOK
            val down = SystemClock.uptimeMillis()
            val device = KeyCharacterMap.VIRTUAL_KEYBOARD
            audio.dispatchMediaKeyEvent(KeyEvent(down, down, KeyEvent.ACTION_DOWN, code, 0, 0, device, 0, 0))
            audio.dispatchMediaKeyEvent(KeyEvent(down, down + 1_000, KeyEvent.ACTION_DOWN, code, 1, 0, device, 0, KeyEvent.FLAG_LONG_PRESS))
            audio.dispatchMediaKeyEvent(KeyEvent(down, down + 1_100, KeyEvent.ACTION_UP, code, 0, 0, device, 0, 0))
            true
        }.getOrElse {
            Log.w(TAG, "headset-button hold failed: ${it.message}")
            false
        }
    }

    /** Returns false when no assistant could be opened. */
    fun launch(context: Context): Boolean {
        if (holdHeadsetButton(context)) {
            lastLaunchMs = SystemClock.elapsedRealtime()
            return true
        }
        // Fallback: a moment on screen to ask Android for its current assistant (see AssistTrampolineActivity).
        val viaSystem = runCatching {
            context.startActivity(
                Intent(context, AssistTrampolineActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            )
            true
        }.getOrElse {
            Log.w(TAG, "assist screen failed: ${it.message}")
            false
        }
        if (viaSystem) return true
        val attempts = listOf(Intent.ACTION_VOICE_COMMAND, Intent.ACTION_ASSIST)
        for (action in attempts) {
            val ok = runCatching {
                context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrElse {
                Log.w(TAG, "$action failed: ${it.message}")
                false
            }
            if (ok) return true
        }
        return false
    }

    /** "gemini", "ok google", "asistente": the user wants the phone's assistant, not the in-app AI. */
    fun isWakePhrase(utterance: String): Boolean {
        val text = utterance.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").trim().replace(Regex("\\s+"), " ")
        return WAKE_PHRASES.any { text == it || text.startsWith("$it ") }
    }

    private val WAKE_PHRASES = listOf("gemini", "géminis", "geminis", "ok google", "hey google", "oye google", "google", "asistente", "assistant")
}
