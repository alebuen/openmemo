package com.openmemo.glasses.ui

import android.content.Intent
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openmemo.glasses.data.GlassesShortcut
import com.openmemo.glasses.service.RingRemoteService
import com.openmemo.glasses.service.RingRemoteStore

/** Settings → Ring remote: pick the ring, press its buttons so their keys show up, and choose what each key does. */
@Composable
fun RingRemoteSettings() {
    val context = LocalContext.current
    val store = remember { RingRemoteStore(context) }
    var device by remember { mutableStateOf(store.deviceName) }
    var tick by remember { mutableIntStateOf(0) } // a key was learned or mapped: re-read the store
    DisposableEffect(store) {
        val listener = store.listen { tick++ }
        onDispose { store.unlisten(listener) }
    }
    // Connected remotes: external devices that have the media keys a ring sends.
    val remotes = remember(tick) {
        InputDevice.getDeviceIds().toList().mapNotNull { id -> InputDevice.getDevice(id) }
            .filter { d -> d.isExternal && d.hasKeys(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_VOLUME_UP).all { has -> has } }
            .map { d -> d.name }.distinct()
    }
    Text(
        "Use a Bluetooth ring or remote to control music and OpenMemo, with the phone locked or in your pocket. " +
            "\"Keep\" leaves a press to its own job.",
        color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
    )
    GroupCard {
        Column(Modifier.padding(vertical = 8.dp)) {
            Text(if (RingRemoteService.running) "Ring remote is on" else "Turn on \"OpenMemo ring remote\" in Accessibility",
                color = if (RingRemoteService.running) Accent else WarnAmber, fontSize = 14.sp)
            Text("Android only hands a remote's buttons to an app through Accessibility. OpenMemo gets key presses only; it doesn't read the screen.",
                color = TextMuted, fontSize = 12.sp)
            TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) {
                Text("Open Accessibility settings")
            }
        }
        RowDivider()
        val choices = (remotes + device).filter { it.isNotEmpty() }.distinct()
        if (choices.isEmpty()) {
            Column(Modifier.padding(vertical = 8.dp)) {
                Text("No remote connected", color = TextPrimary, fontSize = 14.sp)
                Text("Connect the ring in Bluetooth settings, press a button on it, then tap Refresh.", color = TextMuted, fontSize = 12.sp)
            }
        } else {
            ChoiceRow("Ring", listOf("") + choices, device, label = { it.ifEmpty { "None" } }) { v ->
                store.deviceName = v
                device = v
            }
        }
        TextButton(onClick = { tick++ }) { Text("Refresh") }
    }
    if (device.isEmpty()) return
    val actions = listOf(RingRemoteStore.KEEP) + GlassesShortcut.entries.map { it.id }
    val keys = remember(tick) { store.seenKeys() }
    SectionLabel("Presses")
    GroupCard {
        if (keys.isEmpty()) {
            Column(Modifier.padding(vertical = 8.dp)) {
                Text("No presses seen yet", color = TextPrimary, fontSize = 14.sp)
                Text("Press each button on the ring: short, double and triple. Every press that sends a key appears here.",
                    color = TextMuted, fontSize = 12.sp)
            }
        }
        keys.forEachIndexed { i, code ->
            if (i > 0) RowDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    ChoiceRow(keyLabel(code), actions, remember(tick, code) { store.action(code) },
                        label = { id -> if (id == RingRemoteStore.KEEP) "Keep (Android's own)" else GlassesShortcut.byId(id)!!.label }) { v ->
                        store.setAction(code, v)
                    }
                }
                TextButton(onClick = { store.forget(code) }) { Text("Remove") }
            }
        }
    }
    Text(
        "New presses are added while this ring is connected and the service is on. A press that doesn't appear " +
            "sends a screen tap or swipe instead of a key (on a scroll ring: a short press on a direction button, " +
            "a double press on the main button); Android doesn't let an app take those.",
        color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)
    )
}

/** "KEYCODE_MEDIA_NEXT" -> "Media next key". */
private fun keyLabel(code: Int) =
    KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_").replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() } + " key"
