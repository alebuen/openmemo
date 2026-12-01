package com.openmemo.glasses.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.data.GlassesShortcut

/**
 * Which remote is the ring, which of its keys have been seen, and what each does: a [GlassesShortcut] id, or
 * [KEEP] to leave the key to Android. Keys are learned as they are pressed, so any remote can be mapped.
 *
 * A scroll ring ("LT3688", verified press by press) sends keys for only some presses: the main button's short
 * press is volume up and volume down in turn, the direction buttons' double press is next / previous track.
 * Its other presses are screen taps and swipes, which an app can't take.
 */
class RingRemoteStore(context: Context) {
    private val prefs = context.getSharedPreferences("ring_remote", Context.MODE_PRIVATE)

    var deviceName: String
        get() = prefs.getString("device", "").orEmpty()
        set(value) = prefs.edit().putString("device", value).apply()

    /** Key codes the ring has sent so far, in numeric order. */
    fun seenKeys(): List<Int> = prefs.getStringSet("seen", emptySet())!!.map { it.toInt() }.sorted()

    fun addSeen(keyCode: Int) {
        val seen = prefs.getStringSet("seen", emptySet())!!
        if (keyCode.toString() !in seen) prefs.edit().putStringSet("seen", seen + keyCode.toString()).apply()
    }

    fun forget(keyCode: Int) {
        val seen = prefs.getStringSet("seen", emptySet())!!
        prefs.edit().putStringSet("seen", seen - keyCode.toString()).remove("key_$keyCode").apply()
    }

    fun action(keyCode: Int): Int = prefs.getInt("key_$keyCode", KEEP)

    fun setAction(keyCode: Int, action: Int) = prefs.edit().putInt("key_$keyCode", action).apply()

    /** Calls [onChange] whenever a key is learned or mapped; keep the returned listener to unregister it. */
    fun listen(onChange: () -> Unit): SharedPreferences.OnSharedPreferenceChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> onChange() }.also { prefs.registerOnSharedPreferenceChangeListener(it) }

    fun unlisten(listener: SharedPreferences.OnSharedPreferenceChangeListener) = prefs.unregisterOnSharedPreferenceChangeListener(listener)

    companion object {
        const val KEEP = -1
    }
}

/**
 * Learns the key presses of the chosen ring and runs the action of the mapped ones. An accessibility service is the only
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
        val name = store.deviceName
        if (name.isEmpty() || event.device?.name != name) return false
        store.addSeen(event.keyCode)
        val action = store.action(event.keyCode)
        if (action == RingRemoteStore.KEEP) return false
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            Log.i(TAG, "key ${event.keyCode} -> shortcut $action")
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
