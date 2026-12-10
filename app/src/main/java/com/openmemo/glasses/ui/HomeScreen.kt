package com.openmemo.glasses.ui

import androidx.compose.material.icons.filled.Warning
import com.openmemo.glasses.ai.CommandModelState
import com.openmemo.glasses.data.CommandMatcher
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.Today
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import com.openmemo.glasses.data.GlassesShortcut
import com.openmemo.glasses.data.LongPressAction
import com.openmemo.glasses.service.RecordingKind
import kotlinx.coroutines.delay

@Composable
fun HomeScreen(app: OpenMemoApp, onOpenTab: (AppTab) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("OpenMemo", overline = greeting())
        Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.entrance(0)) { GlassesCard(app) }
            Box(Modifier.entrance(0)) { HealthCard(app) }
            CommandModelWarning(app)
            ActiveRecordingCard(app, Modifier.entrance(1), onClick = { onOpenTab(AppTab.RECORD) })
            Box(Modifier.entrance(2)) { AiServiceCard(app, onClick = { onOpenTab(AppTab.AI) }) }
            Box(Modifier.entrance(3)) { HandsFreeCard(app) }
            Row(Modifier.entrance(4), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile("My day", "Timeline and notes", Icons.Default.Today, Modifier.weight(1f)) { onOpenTab(AppTab.DAY) }
                Tile("Teleprompter", "Follows your voice", Icons.Default.Subtitles, Modifier.weight(1f)) { onOpenTab(AppTab.PROMPTER) }
            }
            Row(Modifier.entrance(5), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile("Apps", "Maps, news and more", Icons.Default.Apps, Modifier.weight(1f)) { onOpenTab(AppTab.APPS) }
                Tile("Recordings", "Days and meetings", Icons.Default.FiberManualRecord, Modifier.weight(1f)) { onOpenTab(AppTab.RECORD) }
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
            val connected = status.state == ConnectionState.CONNECTED
            Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
                if (connected) PulseRing(Accent, Modifier.size(80.dp), periodMs = 2400)
                Box(Modifier.size(60.dp).clip(RoundedCornerShape(20.dp)).background(CardRaised), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Visibility, null, tint = if (connected) Accent else TextMuted, modifier = Modifier.size(30.dp))
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(status.deviceName.ifBlank { settings.lastDeviceName }, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ConnectionChip(status.state)
                    status.batteryPercent?.let { StatusChip("$it%", TextMuted) }
                }
                status.batteryPercent?.let { BatteryBar(it) }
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
    ConnectionState.CONNECTED -> StatusChip("Connected", Accent, showDot = true)
    ConnectionState.CONNECTING, ConnectionState.PROBING -> StatusChip("Connecting…", WarnAmber, showDot = true)
    ConnectionState.ERROR -> StatusChip("Error", DangerRed, showDot = true)
    ConnectionState.DISCONNECTED -> StatusChip("Disconnected", TextMuted, showDot = true)
}

@Composable
fun AiLinkChip(state: AiLinkState) = when (state) {
    AiLinkState.ONLINE -> StatusChip(state.label, Accent, showDot = true)
    AiLinkState.CONNECTING, AiLinkState.OFFLINE -> StatusChip(state.label, WarnAmber, showDot = true)
    AiLinkState.UNAUTHORIZED -> StatusChip(state.label, DangerRed, showDot = true)
    AiLinkState.OFF -> StatusChip(state.label, TextMuted)
}

/** Shown only when the command model should be deciding but isn't. */
@Composable
private fun CommandModelWarning(app: OpenMemoApp) {
    val settings by app.settingsStore.settings.collectAsState()
    val model by app.commandClassifier.status.collectAsState()
    if (settings.commandMatcher != CommandMatcher.GEMMA) return
    val reason = when (model.state) {
        CommandModelState.NOT_INSTALLED -> "Not installed. Set up in Settings → AI service."
        CommandModelState.FAILED -> "Failed to load. See Settings → AI service."
        CommandModelState.LOADING, CommandModelState.READY -> return
    }
    val openSettings = LocalOpenSettings.current
    GroupCard {
        SettingRow("Command model is off", reason, icon = Icons.Default.Warning, onClick = openSettings) {
            StatusChip("Phrases only", WarnAmber)
        }
    }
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
private fun ActiveRecordingCard(app: OpenMemoApp, modifier: Modifier, onClick: () -> Unit) {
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
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.dp, CardLine),
        modifier = modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                PulseRing(DangerRed, Modifier.size(28.dp))
                Box(Modifier.size(11.dp).clip(CircleShape).background(DangerRed))
            }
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
    val link by app.transport.status.collectAsState()
    GroupCard {
        Text("On your glasses", color = TextPrimary, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
        val longPress = when (settings.longPressAction) {
            LongPressAction.ASK_AI -> "ask the AI. Say \"record meeting\" or \"stop recording\" to control recording"
            else -> settings.longPressAction.label.lowercase()
        }
        Text("• Long-press the temple: $longPress", color = TextMuted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        Text(
            "• Shortcuts panel: " + (link.shortcutSlots?.joinToString(" · ") { GlassesShortcut.slotLabel(it) } ?: "not read from glasses"),
            color = TextMuted, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp)
        )
    }
}

@Composable
private fun Tile(label: String, subtitle: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, spring(stiffness = Spring.StiffnessMedium), label = "tilePress")
    Card(
        onClick = onClick,
        interactionSource = press,
        colors = CardDefaults.cardColors(containerColor = SurfaceCard),
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.dp, CardLine),
        modifier = modifier.heightIn(min = 108.dp).scale(scale)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(icon, null, tint = Accent, modifier = Modifier.size(24.dp))
            Column {
                Text(label, color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text(subtitle, color = TextMuted, fontSize = 12.sp)
            }
        }
    }
}

/** Battery level as a thin amber bar that fills when it first appears. */
@Composable
private fun BatteryBar(percent: Int) {
    val fill = remember { Animatable(0f) }
    LaunchedEffect(percent) { fill.animateTo(percent / 100f, tween(1100, easing = FastOutSlowInEasing)) }
    Box(Modifier.padding(top = 10.dp).fillMaxWidth().height(5.dp).clip(CircleShape).background(CardRaised)) {
        Box(Modifier.fillMaxWidth(fill.value).height(5.dp).clip(CircleShape).background(Accent))
    }
}

private fun greeting(): String = when (java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)) {
    in 5..11 -> "Good morning"
    in 12..17 -> "Good afternoon"
    else -> "Good evening"
}

fun formatElapsed(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
