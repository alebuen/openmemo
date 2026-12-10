package com.openmemo.plugins.maps

import android.app.Notification
import android.service.notification.StatusBarNotification
import android.util.Log
import com.openmemo.glasses.bluetooth.ConnectionState
import com.openmemo.glasses.bluetooth.GlassesTransport
import android.content.Context
import com.openmemo.glasses.protocol.MemoProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Calendar

/**
 * Mirrors Google Maps turn-by-turn directions to the glasses' native navigation screen.
 * Google Maps posts an ongoing "navigation" notification; each update becomes one state packet.
 */
class NavigationBridge(
    context: Context,
    private val transport: GlassesTransport
) {
    private val prefs = context.getSharedPreferences("plugin_maps", Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(prefs.getBoolean("show_on_glasses", true))
    /** "Show directions on glasses" switch. */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    fun setEnabled(value: Boolean) {
        _enabled.value = value
        prefs.edit().putBoolean("show_on_glasses", value).apply()
        if (!value) stopOnGlasses()
    }

    private val _glance = MutableStateFlow(prefs.getBoolean("glance", true))
    /**
     * "Only around turns": the navigation screen opens for a new instruction and when a turn is near, then closes,
     * so the lens goes dark in between and the glasses' own panel (messages) is reachable. Off: always on screen.
     */
    val glance: StateFlow<Boolean> = _glance.asStateFlow()

    fun setGlance(value: Boolean) {
        _glance.value = value
        prefs.edit().putBoolean("glance", value).apply()
        if (!value) reopenOnGlasses()
    }

    @Volatile private var seenInstruction = ""
    @Volatile private var seenPicId = -1
    @Volatile private var hideAtMs = 0L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var started = false
    private var lastPicId = -1
    private var lastInstruction = ""


    private val _current = MutableStateFlow<NaviHud?>(null)
    /** Latest directions (null when not navigating). Shown in the Maps app screen. */
    val current: StateFlow<NaviHud?> = _current.asStateFlow()

    fun isMapsNavigation(sbn: StatusBarNotification) =
        sbn.packageName == MapsNavigationParser.GOOGLE_MAPS && sbn.notification?.category == Notification.CATEGORY_NAVIGATION

    fun onMapsNotification(sbn: StatusBarNotification) {
        val extras = sbn.notification.extras
        val hud = MapsNavigationParser.parse(
            title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty(),
            subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
            shortCriticalText = extras.getCharSequence(EXTRA_SHORT_CRITICAL_TEXT)?.toString(),
            progress = extras.getInt(Notification.EXTRA_PROGRESS),
            progressMax = extras.getInt(Notification.EXTRA_PROGRESS_MAX),
            now = Calendar.getInstance()
        )
        show(hud)
    }

    fun onMapsNavigationEnded() {
        _current.value = null
        stopOnGlasses()
    }

    /**
     * Opens the navigation screen again with the current directions. The glasses don't report when the user
     * closes that screen, so later turns would otherwise go to a closed screen.
     */
    fun reopenOnGlasses() {
        val hud = _current.value ?: return
        started = false
        show(hud, force = true)
    }

    /** Sends a short fake route so the user can check the glasses screen without driving. */
    fun runDemo() {
        scope.launch {
            val steps = listOf(
                NaviHud(15, "300m", 90, "2.4km", "9min", "Turn right onto Herzl St"),
                NaviHud(15, "50m", 85, "2.1km", "8min", "Turn right onto Herzl St"),
                NaviHud(2, "800m", 60, "1.5km", "6min", "פנה שמאלה לרחוב דיזנגוף"),
                NaviHud(46, "0m", 0, "0m", "1min", "Arrive at Dizengoff Center")
            )
            for (step in steps) {
                show(step, force = true)
                delay(4_000)
            }
            onMapsNavigationEnded()
        }
    }

    private fun show(hud: NaviHud, force: Boolean = false) {
        _current.value = hud
        if (!force && !_enabled.value) return
        if (transport.status.value.state != ConnectionState.CONNECTED) return
        val glance = _glance.value
        val near = metersOf(hud.distanceToNext)?.let { it <= NEAR_METERS } ?: false
        val worthShowing = force || !glance || near || hud.instruction != seenInstruction || hud.picId != seenPicId
        seenInstruction = hud.instruction
        seenPicId = hud.picId
        // Between turns the screen stays closed; it reopens by itself for the next one (also after the user left it).
        if (!worthShowing && !started) return
        if (worthShowing && glance) {
            val until = System.currentTimeMillis() + GLANCE_HOLD_MS
            hideAtMs = until
            scope.launch {
                delay(GLANCE_HOLD_MS + 200L)
                if (_glance.value && hideAtMs == until) stopOnGlasses()
            }
        }
        scope.launch {
            if (!started) {
                started = true
                lastPicId = -1
                transport.sendAckTracked(MemoProtocol.naviStart(), waitAck = true, timeoutMs = 3_000L)
                lastInstruction = ""
            }
            // The glasses show "Map is loading…" until both images arrive.
            if (hud.instruction != lastInstruction) {
                transport.sendAckTracked(MemoProtocol.naviOverviewImage(NaviImages.overview(hud)), waitAck = false)
                lastInstruction = hud.instruction
            }
            if (hud.picId != lastPicId) {
                transport.sendAckTracked(MemoProtocol.naviSmallImage(NaviImages.smallArrow(hud.picId)), waitAck = false)
            }
            val state = MemoProtocol.naviState(
                hud.picId, hud.distanceToNext, hud.remainingPercent, hud.remainingDistance, hud.remainingTime,
                MapsNavigationParser.roadName(hud.instruction), iconChanged = hud.picId != lastPicId
            )
            transport.sendAckTracked(state, waitAck = false)
            lastPicId = hud.picId
            Log.i(TAG, "nav ${hud.picId} ${hud.distanceToNext} ${hud.instruction}")
        }
    }

    private fun stopOnGlasses() {
        if (!started) return
        started = false
        transport.sendNoWait(MemoProtocol.naviStop())
    }

    companion object {
        private const val TAG = "OpenMemoNav"
        /** A turn this close keeps the screen up until it is done. */
        const val NEAR_METERS = 300
        /** How long the screen stays up after the last reason to show it. */
        const val GLANCE_HOLD_MS = 15_000L

        /** "300 m", "2.4km", "0.5 mi", "400 ft", "1,2 km" → metres; null when it is not a distance. */
        fun metersOf(text: String): Int? {
            val m = Regex("([0-9]+(?:[.,][0-9]+)?)\\s*(km|m|mi|ft|yd|pies|millas?)\\b", RegexOption.IGNORE_CASE).find(text.trim()) ?: return null
            val value = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
            val perUnit = when (m.groupValues[2].lowercase()) {
                "km" -> 1000.0
                "m" -> 1.0
                "mi", "milla", "millas" -> 1609.3
                "ft", "pies" -> 0.3048
                "yd" -> 0.9144
                else -> return null
            }
            return (value * perUnit).toInt()
        }

        // Notification.EXTRA_SHORT_CRITICAL_TEXT (API 36) - the distance chip on promoted navigation notifications.
        private const val EXTRA_SHORT_CRITICAL_TEXT = "android.shortCriticalText"
    }
}
