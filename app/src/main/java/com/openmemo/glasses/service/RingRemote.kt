package com.openmemo.glasses.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.openmemo.glasses.OpenMemoApp

/** The buttons a Bluetooth remote ring sends as media keys (verified on an "LT3688" scroll ring). */
enum class RingKey(val keyCode: Int, val label: String) {
    VOLUME_UP(KeyEvent.KEYCODE_VOLUME_UP, "Volume up button"),
    VOLUME_DOWN(KeyEvent.KEYCODE_VOLUME_DOWN, "Volume down button"),
    NEXT(KeyEvent.KEYCODE_MEDIA_NEXT, "Next button"),
    PREVIOUS(KeyEvent.KEYCODE_MEDIA_PREVIOUS, "Previous button");

    companion object {
        fun byKeyCode(code: Int) = entries.firstOrNull { it.keyCode == code }
    }
}

/**
 * Which remote is the ring and what each of its buttons does on a single and on a double press.
 * An action is a [com.openmemo.glasses.data.GlassesShortcut] id; [KEEP] leaves the press to Android
 * (the button's own volume / track function).
 */
class RingRemoteStore(context: Context) {
    private val prefs = context.getSharedPreferences("ring_remote", Context.MODE_PRIVATE)

    var deviceName: String
        get() = prefs.getString("device", "").orEmpty()
        set(value) = prefs.edit().putString("device", value).apply()

    fun action(key: RingKey, double: Boolean): Int = prefs.getInt(slot(key, double), KEEP)

    fun setAction(key: RingKey, double: Boolean, action: Int) = prefs.edit().putInt(slot(key, double), action).apply()

    /** True when the key has any mapping, so its presses have to be taken from Android. */
    fun isMapped(key: RingKey) = action(key, false) != KEEP || action(key, true) != KEEP

    private fun slot(key: RingKey, double: Boolean) = "${key.name}:${if (double) "double" else "single"}"

    companion object {
        const val KEEP = -1
    }
}

/**
 * Catches the ring's key presses (an accessibility service is the only way to get them with the screen off or
 * another app in front) and runs the mapped action. Only keys from the chosen device that have a mapping are
 * taken; everything else passes through untouched. The ring's fake screen taps/swipes can't be caught here.
 */
class RingRemoteService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private val store by lazy { RingRemoteStore(this) }
    private var pendingKey: RingKey? = null
    private val runSingle = Runnable { pendingKey?.let { press(it, double = false) }; pendingKey = null }

    override fun onServiceConnected() {
        running = true
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val key = RingKey.byKeyCode(event.keyCode) ?: return false
        val name = store.deviceName
        if (name.isEmpty() || event.device?.name != name || !store.isMapped(key)) return false
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return true // swallow the UP and repeats too
        if (pendingKey == key) {
            handler.removeCallbacks(runSingle)
            pendingKey = null
            press(key, double = true)
        } else {
            runSingle.run() // another key was waiting for its second press: it was a single
            handler.removeCallbacks(runSingle)
            if (store.action(key, true) == RingRemoteStore.KEEP) press(key, double = false) // no double mapped: act at once
            else { pendingKey = key; handler.postDelayed(runSingle, DOUBLE_PRESS_MS) }
        }
        return true
    }

    private fun press(key: RingKey, double: Boolean) {
        val action = store.action(key, double).takeIf { it != RingRemoteStore.KEEP } ?: own(key)
        Log.i(TAG, "${key.name} ${if (double) "double" else "single"} -> shortcut $action")
        (application as OpenMemoApp).runShortcut?.invoke(action)
    }

    /** The button's own function, for a press we took but that maps to "keep". */
    private fun own(key: RingKey) = when (key) {
        RingKey.VOLUME_UP -> com.openmemo.glasses.data.GlassesShortcut.VOLUME_UP.id
        RingKey.VOLUME_DOWN -> com.openmemo.glasses.data.GlassesShortcut.VOLUME_DOWN.id
        RingKey.NEXT -> com.openmemo.glasses.data.GlassesShortcut.NEXT.id
        RingKey.PREVIOUS -> com.openmemo.glasses.data.GlassesShortcut.PREVIOUS.id
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    companion object {
        private const val TAG = "OpenMemoRing"
        private const val DOUBLE_PRESS_MS = 400L
        /** Whether Android has the service switched on (Settings → Accessibility). */
        @Volatile var running = false
            private set
    }
}
