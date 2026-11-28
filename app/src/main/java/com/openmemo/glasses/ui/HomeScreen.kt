package com.openmemo.glasses.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.ai.AiLinkState
import com.openmemo.glasses.bluetooth.ConnectionState
import com.openmemo.glasses.data.AppTab
import com.openmemo.glasses.data.LongPressAction
import com.openmemo.glasses.service.RecordingKind
import kotlinx.coroutines.delay

@Composable
fun HomeScreen(app: OpenMemoApp, onOpenSettings: () -> Unit, onOpenTab: (AppTab) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("OpenMemo") {
            IconButton(onClick = onOpenSettings) { Icon(Icons.Default.Settings, "Settings", tint = TextMuted) }
        }
        Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            GlassesCard(app)
            AiServiceCard(app, onClick = { onOpenTab(AppTab.AI) })
            ActiveRecordingCard(app)
            HandsFreeCard(app)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Tile("Teleprompter", Icons.Default.Subtitles, Modifier.weight(1f)) { onOpenTab(AppTab.PROMPTER) }
                Tile("Apps", Icons.Default.Apps, Modifier.weight(1f)) { onOpenTab(AppTab.APPS) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Tile("Recordings", Icons.Default.FiberManualRecord, Modifier.weight(1f)) { onOpenTab(AppTab.RECORD) }
                Tile("AI history", Icons.Default.AutoAwesome, Modifier.weight(1f)) { onOpenTab(AppTab.AI) }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun GlassesCard(app: OpenMemoApp) {
    val status by app.transport.status.collectAsState()
    val settings by app.settingsStore.settings.collectAsState()
    val glasses = remember(status.state) { app.transport.listBondedDevices() }
    GroupCard {
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Visibility, null, tint = TextPrimary, modifier = Modifier.size(30.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(status.deviceName.ifBlank { settings.lastDeviceName }, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ConnectionChip(status.state)
                    status.batteryPercent?.let { StatusChip("Battery $it%", TextMuted) }
                }
            }
            when (status.state) {
                ConnectionState.CONNECTED -> OutlinedButton(onClick = { app.transport.disconnect() }) { Text("Disconnect") }
                ConnectionState.CONNECTING, ConnectionState.PROBING -> Unit
                else -> glasses.firstOrNull()?.let { dev ->
                    Button(onClick = { app.transport.connect(dev.address) }) { Text("Connect") }
                }
            }
        }
        if (status.state == ConnectionState.ERROR && status.lastError.isNotBlank()) {
            Text(status.lastError, color = DangerRed, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
        }
        if (glasses.isEmpty() && status.state != ConnectionState.CONNECTED) {
            Text("No paired MemoMind glasses. Pair them in Android Bluetooth settings.", color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
        }
    }
}

@Composable
fun ConnectionChip(state: ConnectionState) = when (state) {
    ConnectionState.CONNECTED -> StatusChip("Connected", HudGreen, showDot = true)
    ConnectionState.CONNECTING, ConnectionState.PROBING -> StatusChip("Connecting…", WarnAmber, showDot = true)
    ConnectionState.ERROR -> StatusChip("Error", DangerRed, showDot = true)
    ConnectionState.DISCONNECTED -> StatusChip("Disconnected", TextMuted, showDot = true)
}

@Composable
fun AiLinkChip(state: AiLinkState) = when (state) {
    AiLinkState.ONLINE -> StatusChip(state.label, HudGreen, showDot = true)
    AiLinkState.CONNECTING, AiLinkState.OFFLINE -> StatusChip(state.label, WarnAmber, showDot = true)
    AiLinkState.UNAUTHORIZED -> StatusChip(state.label, DangerRed, showDot = true)
    AiLinkState.OFF -> StatusChip(state.label, TextMuted)
}

@Composable
private fun AiServiceCard(app: OpenMemoApp, onClick: () -> Unit) {
    val link by app.aiClient.status.collectAsState()
    val settings by app.settingsStore.settings.collectAsState()
    val items by app.aiInbox.items.collectAsState()
    val pending = items.count { it.pending }
    GroupCard {
        SettingRow(
            title = "My AI service",
            subtitle = when {
                settings.aiServiceUrl.isBlank() -> "Add your service in Settings → AI service"
                pending > 0 -> "$pending request${if (pending > 1) "s" else ""} in progress"
                else -> settings.aiServiceUrl.substringAfter("://").substringBefore("/")
            },
            icon = Icons.Default.AutoAwesome,
            onClick = onClick
        ) { AiLinkChip(link.state) }
    }
}

@Composable
private fun ActiveRecordingCard(app: OpenMemoApp) {
    val active by app.recordings.active.collectAsState()
    val rec = active ?: return
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(rec.id) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = SurfaceCard),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, DangerRed.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.FiberManualRecord, null, tint = DangerRed)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                val what = if (rec.kind == RecordingKind.MEETING) "Recording meeting" else "All-day recording"
                Text(what, color = TextPrimary, fontWeight = FontWeight.SemiBold)
                Text("${rec.title} · ${formatElapsed(now - rec.startedAtMs)} · ${rec.micLabel}", color = TextMuted, fontSize = 12.sp)
            }
            if (rec.kind == RecordingKind.MEETING) {
                Button(
                    onClick = { app.recordings.stopMeeting() },
                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed)
                ) { Text("Stop") }
            }
        }
    }
}

/** Explains the phone-free controls, using the user's actual settings. */
@Composable
private fun HandsFreeCard(app: OpenMemoApp) {
    val settings by app.settingsStore.settings.collectAsState()
    GroupCard {
        Text("On your glasses", color = TextPrimary, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
        val longPress = when (settings.longPressAction) {
            LongPressAction.ASK_AI -> "ask the AI. Say \"record meeting\" or \"stop recording\" to control recording"
            else -> settings.longPressAction.label.lowercase()
        }
        Text("• Long-press the temple: $longPress", color = TextMuted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        Text(
            "• Shortcuts panel: " + settings.shortcutsPanel.joinToString(" · ") { it.label },
            color = TextMuted, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp)
        )
    }
}

@Composable
private fun Tile(label: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        colors = CardDefaults.cardColors(containerColor = SurfaceCard),
        shape = RoundedCornerShape(18.dp),
        modifier = modifier.heightIn(min = 92.dp)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(icon, null, tint = HudGreen, modifier = Modifier.size(26.dp))
            Text(label, color = TextPrimary, fontWeight = FontWeight.SemiBold)
        }
    }
}

fun formatElapsed(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
