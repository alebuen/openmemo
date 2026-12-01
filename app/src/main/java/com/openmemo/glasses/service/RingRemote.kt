package com.openmemo.glasses.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.data.GlassesShortcut

/**
 * The key presses a Bluetooth scroll ring sends, verified press by press on an "LT3688":
 *  - main "0" button, short press: volume up and volume down in turn (a camera-shutter trick) plus a screen tap;
 *  - direction buttons, double press: next / previous track.
 * Everything else is a screen tap or swipe (direction short and long press, "0" double press) that an app
 * can't take, and a long press on "0" switches the ring off.
 */
enum class RingKey(val label: String, vararg val keyCodes: Int) {
    MAIN("Main button (0), short press", KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN),
    NEXT("Up button, double press", KeyEvent.KEYCODE_MEDIA_NEXT),
    PREVIOUS("Down button, double press", KeyEvent.KEYCODE_MEDIA_PREVIOUS);

    companion object {
        fun byKeyCode(code: Int) = entries.firstOrNull { code in it.keyCodes }
    }
}

/**
 * Which remote is the ring and what each of its key presses does: a [GlassesShortcut] id, or [KEEP] to leave
 * the press to Android (next / previous track; for the main button, its volume key).
 */
class RingRemoteStore(context: Context) {
    private val prefs = context.getSharedPreferences("ring_remote", Context.MODE_PRIVATE)

    var deviceName: String
        get() = prefs.getString("device", "").orEmpty()
        set(value) = prefs.edit().putString("device", value).apply()

    /** Starting point: the main button asks the AI; the track presses stay next / previous. */
    fun action(key: RingKey): Int = prefs.getInt(key.name, if (key == RingKey.MAIN) GlassesShortcut.ASK_AI.id else KEEP)

    fun setAction(key: RingKey, action: Int) = prefs.edit().putInt(key.name, action).apply()

    companion object {
        const val KEEP = -1
    }
}

/**
 * Takes the mapped key presses of the chosen ring and runs their action. An accessibility service is the only
 * way to get a remote's keys with the screen off or another app in front; this one asks for key events only.
 * Keys of other devices, and presses mapped to "keep", pass through untouched.
 */
class RingRemoteService : AccessibilityService() {
    private val store by lazy { RingRemoteStore(this) }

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
        if (name.isEmpty() || event.device?.name != name) return false
        val action = store.action(key)
        if (action == RingRemoteStore.KEEP) return false
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            Log.i(TAG, "${key.name} -> shortcut $action")
            (application as OpenMemoApp).runShortcut?.invoke(action)
        }
        return true // the key's UP and repeats are swallowed too
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    companion object {
        private const val TAG = "OpenMemoRing"
        /** Whether Android has the service switched on (Settings → Accessibility). */
        @Volatile var running = false
            private set
    }
}
