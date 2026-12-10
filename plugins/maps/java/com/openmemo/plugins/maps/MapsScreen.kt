package com.openmemo.plugins.maps

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.ui.GroupCard
import com.openmemo.glasses.ui.Accent
import com.openmemo.glasses.ui.SwitchRow
import com.openmemo.glasses.ui.TextMuted
import com.openmemo.glasses.ui.TextPrimary

/** Maps: Google Maps directions appear on the glasses' native navigation screen. */
@Composable
fun MapsScreen(app: OpenMemoApp) {
    val bridge = MapsPlugin.bridge
    val enabled by bridge.enabled.collectAsState()
    val hud by bridge.current.collectAsState()
    val context = LocalContext.current
    Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        GroupCard {
            SwitchRow(
                "Show directions on glasses", enabled,
                subtitle = "Start navigation in Google Maps; turns appear on the glasses"
            ) { v -> bridge.setEnabled(v) }
            val glance by bridge.glance.collectAsState()
            SwitchRow(
                "Only around turns", glance,
                subtitle = "The lens shows each new instruction and the last 300 m before a turn, then goes dark so you can see your messages. Off: directions stay on screen."
            ) { v -> bridge.setGlance(v) }
        }
        GroupCard {
            val h = hud
            if (h == null) {
                Text("Not navigating", color = TextMuted, modifier = Modifier.padding(vertical = 14.dp))
            } else {
                Text(h.distanceToNext.ifBlank { "—" }, color = Accent, fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
                Text(h.instruction, color = TextPrimary, fontSize = 16.sp)
                Text("${h.remainingDistance} · ${h.remainingTime} left", color = TextMuted, fontSize = 13.sp)
                Button(onClick = { bridge.reopenOnGlasses() }, modifier = Modifier.padding(vertical = 10.dp)) { Text("Show on glasses") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            Button(onClick = {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=")).setPackage(MapsNavigationParser.GOOGLE_MAPS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }) { Text("Open Google Maps") }
            OutlinedButton(onClick = { bridge.runDemo() }) { Text("Test on glasses") }
        }
        Text(
            "Needs notification access for OpenMemo (Settings → Notifications).",
            color = TextMuted, fontSize = 12.sp
        )
        Spacer(Modifier.height(12.dp))
    }
}
