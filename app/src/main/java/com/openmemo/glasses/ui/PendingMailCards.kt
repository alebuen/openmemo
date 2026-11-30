package com.openmemo.glasses.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openmemo.glasses.OpenMemoApp

/**
 * Emails the AI prepared. Nothing leaves the phone until Send is tapped here: the whole text and the exact
 * recipient are shown first. Discard deletes the Gmail draft.
 */
@Composable
fun PendingMailCards(app: OpenMemoApp) {
    val items by app.pendingMail.items.collectAsState()
    val message by app.pendingMail.message.collectAsState()
    message?.let {
        GroupCard {
            Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(it, color = TextMuted, fontSize = 13.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { app.pendingMail.clearMessage() }) { Text("OK") }
            }
        }
    }
    if (items.isEmpty()) return
    SectionLabel("Emails waiting for your OK")
    items.forEach { m ->
        GroupCard {
            Column(Modifier.padding(vertical = 10.dp)) {
                Text("To: ${m.to}", color = Accent, fontSize = 14.sp, style = TextStyle(textDirection = TextDirection.Content))
                Text(m.subject.ifBlank { "(no subject)" }, color = TextPrimary, fontSize = 15.sp,
                    style = TextStyle(textDirection = TextDirection.Content))
                Text(m.body, color = TextPrimary, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp),
                    style = TextStyle(textDirection = TextDirection.Content))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Not sent yet", color = TextMuted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { app.pendingMail.discard(m.id) }) { Text("Discard", color = TextMuted) }
                    Button(onClick = { app.pendingMail.send(m.id) }) { Text("Send") }
                }
            }
        }
    }
}
