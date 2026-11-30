package com.openmemo.glasses.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openmemo.glasses.OpenMemoApp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Settings → Storage: back up the user's text data to Google Drive with the phone's Google account. */
@Composable
fun StorageSettings(app: OpenMemoApp) {
    val st by app.driveSync.state.collectAsState()
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        app.driveSync.onConsentResult(result.data)
    }
    // Google needs the user to pick the account / allow Drive once: show its screen.
    LaunchedEffect(st.needsConsent) {
        st.needsConsent?.let { consent.launch(IntentSenderRequest.Builder(it.intentSender).build()) }
    }
    Text(
        "Copies About me and each day's notes, summary, timeline and transcript to an \"OpenMemo\" folder in your " +
            "Google Drive, with the Google account on this phone. The app can only see the files it puts there. " +
            "Audio stays on the phone.",
        color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
    )
    GroupCard {
        SwitchRow("Back up to Google Drive", st.enabled, subtitle = when {
            !st.enabled -> "Off"
            st.syncing -> "Syncing…"
            st.connected -> "Connected · every 30 minutes"
            else -> "Not connected yet"
        }) { app.driveSync.setEnabled(it) }
        if (st.enabled) {
            RowDivider()
            Column(Modifier.padding(vertical = 8.dp)) {
                Text(
                    if (st.lastSyncMs == 0L) "Not synced yet"
                    else "Last sync ${SimpleDateFormat("EEE HH:mm", Locale.getDefault()).format(Date(st.lastSyncMs))} · ${st.files} files in Drive",
                    color = TextPrimary, fontSize = 14.sp
                )
                st.error?.let { Text(it, color = DangerRed, fontSize = 12.sp) }
                TextButton(enabled = !st.syncing, onClick = { app.driveSync.syncNow() }) { Text("Sync now") }
            }
        }
    }
}
