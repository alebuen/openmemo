package com.openmemo.glasses.ui

import android.content.Intent
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import com.openmemo.glasses.service.RingKey
import com.openmemo.glasses.service.RingRemoteService
import com.openmemo.glasses.service.RingRemoteStore

/** Settings → Ring remote: pick the ring and what each of its buttons does on a single and a double press. */
@Composable
fun RingRemoteSettings() {
    val context = LocalContext.current
    val store = remember { RingRemoteStore(context) }
    var device by remember { mutableStateOf(store.deviceName) }
    var tick by remember { mutableIntStateOf(0) } // a mapping changed: re-read the store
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
    SectionLabel("Buttons")
    GroupCard {
        RingKey.entries.forEachIndexed { i, key ->
            if (i > 0) RowDivider()
            ChoiceRow(key.label, actions, remember(tick) { store.action(key) },
                label = { id -> if (id == RingRemoteStore.KEEP) keepLabel(key) else GlassesShortcut.byId(id)!!.label }) { v ->
                store.setAction(key, v); tick++
            }
        }
    }
    Text(
        "A scroll ring's other presses (direction buttons short and long, the main button's double press) are " +
            "screen taps and swipes that an app can't take over. Holding the main button switches the ring off.",
        color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)
    )
}

/** What the press does when left to Android. */
private fun keepLabel(key: RingKey) = when (key) {
    RingKey.MAIN -> "Keep (volume key)"
    RingKey.NEXT -> "Keep (next track)"
    RingKey.PREVIOUS -> "Keep (previous track)"
}
