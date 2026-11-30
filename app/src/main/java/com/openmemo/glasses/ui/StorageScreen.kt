package com.openmemo.glasses.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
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
    val needsConsent by app.googleAccess.needsConsent.collectAsState()
    val gmailOn by app.googleAccess.gmailEnabled.collectAsState()
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        app.googleAccess.consentDone()
        app.driveSync.syncNow() // checks that the access now works
    }
    // Google needs the user to pick the account / allow access once: show its screen.
    LaunchedEffect(needsConsent) {
        needsConsent?.let { consent.launch(IntentSenderRequest.Builder(it.intentSender).build()) }
    }
    Text(
        "Keeps About me, each day's notes, summary, timeline and transcript, and the recordings' audio in an " +
            "\"OpenMemo\" folder in your Google Drive, with the Google account on this phone. The app can only see the " +
            "files it puts there. The phone frees space after a week; Drive keeps everything, and the AI looks there too.",
        color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
    )
    GroupCard {
        SwitchRow("Back up to Google Drive", st.enabled, subtitle = when {
            !st.enabled -> "Off"
            st.syncing -> "Syncing…"
            st.connected -> "Connected · every 30 minutes"
            else -> "Not connected yet"
        }) { on ->
            app.driveSync.setEnabled(on)
            signInIfNeeded(app)
        }
        if (st.enabled) {
            RowDivider()
            var audio by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(app.driveSync.audioBackup) }
            SwitchRow("Also keep the recordings' audio", audio, subtitle = "About 7 MB per recorded hour") { on ->
                app.driveSync.audioBackup = on
                audio = on
            }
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
    OwnGoogleAppSettings(app)
    SectionLabel("Gmail")
    Text(
        "Lets the AI search and read your email, label, archive and move mail to the trash, and write emails. " +
            "It can't send: every email it writes waits on My day until you tap Send. It can't delete mail for good.",
        color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
    )
    GroupCard {
        SwitchRow("Let the AI use my Gmail", gmailOn, subtitle = if (gmailOn) "On · full access to your mailbox" else "Off") { on ->
            app.googleAccess.setGmailEnabled(on)
            if (on) { app.driveSync.syncNow(); signInIfNeeded(app) } // asks Google for the extra permission once
        }
    }
}

/**
 * Which Google app signs in: OpenMemo's (the phone's account picker) or the user's own "Desktop app" OAuth
 * client from their Google Cloud project (README → Google account).
 */
@Composable
private fun OwnGoogleAppSettings(app: OpenMemoApp) {
    val own = app.googleAccess.ownApp
    val st by own.state.collectAsState()
    var id by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(if (st.custom) own.clientId else "") }
    var secret by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
    SectionLabel("Google app")
    GroupCard {
        Column(Modifier.padding(vertical = 8.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
            Text(
                (if (!st.configured) "This phone's Google account" else if (st.custom) "Your own Google app" else "OpenMemo's Google app (default)") +
                    if (!st.configured) "" else if (st.signedIn) " · signed in" else " · not signed in yet",
                color = TextPrimary, fontSize = 14.sp
            )
            Text("To use your own Google Cloud project instead, create an OAuth client of type \"Desktop app\" there " +
                "and paste its ID and secret below (README → Google account).", color = TextMuted, fontSize = 12.sp)
            androidx.compose.material3.OutlinedTextField(id, { id = it }, singleLine = true, label = { Text("Your client ID (optional)") },
                modifier = Modifier.fillMaxWidth())
            androidx.compose.material3.OutlinedTextField(secret, { secret = it }, singleLine = true,
                label = { Text(if (st.custom) "Client secret (saved, type to replace)" else "Your client secret") },
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            st.error?.let { Text(it, color = DangerRed, fontSize = 12.sp) }
            androidx.compose.foundation.layout.Row {
                if (st.custom) TextButton(onClick = { own.clear(); id = "" }) { Text("Use OpenMemo's", color = TextMuted) }
                androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                TextButton(enabled = id.isNotBlank() && secret.isNotBlank(), onClick = { own.configure(id, secret); secret = "" }) { Text("Save") }
                if (st.configured && !st.signedIn) androidx.compose.material3.Button(enabled = !st.busy,
                    onClick = { own.signIn(app.googleAccess.scopeUrls()) }) { Text(if (st.busy) "Waiting…" else "Sign in") }
            }
        }
    }
}

/** With a browser sign-in app (the default or the user's own) and no sign-in yet: open Google's page now. */
private fun signInIfNeeded(app: OpenMemoApp) {
    val own = app.googleAccess.ownApp
    val st = own.state.value
    if (st.configured && !st.signedIn && !st.busy) own.signIn(app.googleAccess.scopeUrls())
}
