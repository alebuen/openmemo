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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false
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

    private companion object {
        const val TAG = "OpenMemoNav"
        // Notification.EXTRA_SHORT_CRITICAL_TEXT (API 36) - the distance chip on promoted navigation notifications.
        const val EXTRA_SHORT_CRITICAL_TEXT = "android.shortCriticalText"
    }
}
