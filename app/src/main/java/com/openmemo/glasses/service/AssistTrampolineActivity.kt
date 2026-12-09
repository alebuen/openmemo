package com.openmemo.glasses.service

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Invisible screen that asks Android to show the phone's current assistant (Gemini), exactly like the
 * phone's own assistant gesture, then closes itself. Only an activity on screen may ask for that, which
 * is why the glasses long-press goes through here instead of an intent to the Google app.
 */
class AssistTrampolineActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var asked = false

    override fun onResume() {
        super.onResume()
        if (asked) return
        asked = true
        // Give the window a moment to become the focused one; the system ignores the request otherwise.
        handler.postDelayed({
            val shown = runCatching { showAssist(Bundle()) }.getOrDefault(false)
            Log.i("OpenMemoAssistantBtn", "showAssist -> $shown")
            lastShown = shown
            handler.postDelayed({ finish() }, 400L)
        }, 250L)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        /** Whether Android accepted the last request (null until one was made). */
        @Volatile var lastShown: Boolean? = null
    }
}
