package com.openmemo.glasses.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.core.app.NotificationManagerCompat
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.bluetooth.ConnectionState
import com.openmemo.glasses.service.AssistantMirrorService
import kotlinx.coroutines.delay

private class HealthCheck(val label: String, val ok: Boolean, val problem: String, val fix: Intent?)

private fun healthChecks(context: Context, connected: Boolean): List<HealthCheck> {
    val pkg = Uri.parse("package:" + context.packageName)
    val power = context.getSystemService(PowerManager::class.java)
    return listOf(
        HealthCheck("Glasses connected", connected, "Not connected", null),
        HealthCheck(
            "Notification access",
            NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName),
            "Off: notifications and call notes will not work", Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        ),
        HealthCheck(
            "Gemini on the lens", AssistantMirrorService.running,
            "Off: turn on \"OpenMemo Gemini mirror\" in Accessibility", Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        ),
        HealthCheck(
            "Open the phone assistant", Settings.canDrawOverlays(context),
            "Off: allow \"Display over other apps\"", Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg)
        ),
        HealthCheck(
            "Battery: unrestricted", power?.isIgnoringBatteryOptimizations(context.packageName) == true,
            "Restricted: Android may stop the app in the background", Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
        )
    )
}

/** What the app needs to work, each line "OK" or "Fix" (tap to open the right Android screen). */
@Composable
fun HealthCard(app: OpenMemoApp) {
    val context = LocalContext.current
    val status by app.transport.status.collectAsState()
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(2_000)
            tick++
        }
    }
    val connected = status.state == ConnectionState.CONNECTED
    val checks = remember(tick, connected) { healthChecks(context, connected) }
    GroupCard {
        checks.forEachIndexed { index, check ->
            if (index > 0) RowDivider()
            val fix = check.fix
            SettingRow(
                check.label,
                if (check.ok) null else check.problem,
                onClick = if (check.ok || fix == null) null else {
                    { runCatching { context.startActivity(fix.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
                }
            ) {
                Text(
                    if (check.ok) "OK" else if (fix == null) "—" else "Fix",
                    color = if (check.ok) Accent else DangerRed, fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
