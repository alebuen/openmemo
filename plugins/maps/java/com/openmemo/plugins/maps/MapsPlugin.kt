package com.openmemo.plugins.maps

import android.service.notification.StatusBarNotification
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Map
import androidx.compose.runtime.Composable
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.plugins.OpenMemoPlugin

/** Maps: Google Maps turn-by-turn directions on the glasses' native navigation screen. */
object MapsPlugin : OpenMemoPlugin {
    override val title = "Maps"
    override val subtitle = "Google Maps directions on the glasses"
    override val icon = Icons.Default.Map

    lateinit var bridge: NavigationBridge
        private set

    override fun start(app: OpenMemoApp) {
        bridge = NavigationBridge(app, app.transport)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification): Boolean {
        if (!bridge.isMapsNavigation(sbn)) return false
        bridge.onMapsNotification(sbn)
        return true
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification): Boolean {
        if (!bridge.isMapsNavigation(sbn)) return false
        bridge.onMapsNavigationEnded()
        return true
    }

    /** Long-press the temple and say "show navigation" to bring the directions back after closing them. */
    override fun onVoiceCommand(text: String): Boolean {
        val spoken = text.lowercase().trim().trimEnd('.', '!')
        if (spoken !in SHOW_PHRASES || bridge.current.value == null) return false
        bridge.reopenOnGlasses()
        return true
    }

    private val SHOW_PHRASES = setOf(
        "show navigation", "show directions", "show the map", "show map", "navigation", "directions",
        "הצג ניווט", "תראה ניווט", "ניווט"
    )

    @Composable
    override fun Screen(app: OpenMemoApp) = MapsScreen(app)
}
