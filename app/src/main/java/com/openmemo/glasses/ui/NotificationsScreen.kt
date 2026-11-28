package com.openmemo.glasses.ui

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.service.CapturedNotification
import com.openmemo.glasses.service.MemoNotificationListener
import com.openmemo.glasses.service.NotificationBridge
import kotlinx.coroutines.launch

private data class InstalledAppEntry(
    val packageName: String,
    val label: String,
    val isPriorityMessaging: Boolean
)

private val PRIORITY_PACKAGES = setOf(
    "com.whatsapp",
    "org.telegram.messenger",
    "com.google.android.apps.messaging",
    "com.google.android.gm",
    "com.google.android.calendar",
    "com.google.android.dialer",
    "com.Slack",
    "com.microsoft.teams",
    "com.discord",
    "org.thoughtcrime.securesms",
    "com.instagram.android",
    "com.facebook.orca"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NotificationsScreen(app: OpenMemoApp) {
    val context = LocalContext.current
    val settings by app.settingsStore.settings.collectAsState()
    val notifications by NotificationBridge.items.collectAsState()
    val listenerConnected by NotificationBridge.listenerConnected.collectAsState()
    val scope = rememberCoroutineScope()

    var replyingTo by remember { mutableStateOf<CapturedNotification?>(null) }
    var appSearch by remember { mutableStateOf("") }
    var showAllApps by remember { mutableStateOf(false) }
    var quickRepliesDraft by remember(settings.quickReplies) {
        mutableStateOf(settings.quickReplies.joinToString("\n"))
    }

    val installedApps = remember {
        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val launchablePkgs = runCatching {
            pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)
                .mapNotNull { it.activityInfo?.packageName }
                .toSet()
        }.getOrDefault(emptySet())

        runCatching {
            pm.getInstalledApplications(PackageManager.GET_META_DATA)
                .filter { info ->
                    val pkg = info.packageName
                    pkg != "com.openmemo.glasses" &&
                        (pkg in launchablePkgs || pkg in PRIORITY_PACKAGES || (info.flags and ApplicationInfo.FLAG_SYSTEM) == 0)
                }
                .map { info ->
                    val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName)
                    InstalledAppEntry(info.packageName, label, info.packageName in PRIORITY_PACKAGES)
                }
                .distinctBy { it.packageName }
                .sortedWith(compareByDescending<InstalledAppEntry> { it.isPriorityMessaging }.thenBy { it.label.lowercase() })
        }.getOrDefault(emptyList())
    }

    val filteredApps = remember(installedApps, appSearch, showAllApps) {
        val q = appSearch.trim()
        val list = if (q.isEmpty()) installedApps else installedApps.filter {
            it.label.contains(q, ignoreCase = true) || it.packageName.contains(q, ignoreCase = true)
        }
        if (showAllApps || q.isNotEmpty()) list.take(60) else list.take(12)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Notification Access & Master Controls
        SectionCard("Notification Settings (Phone -> Glasses)") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (listenerConnected) "Notification Access: ACTIVE" else "Notification Access: OFF",
                        color = if (listenerConnected) HudGreen else WarnAmber,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                    if (!listenerConnected) {
                        Text(
                            "Tap 'Enable Access' and turn ON OpenMemo in Android settings.",
                            color = TextMuted,
                            fontSize = 11.sp
                        )
                    }
                }
                Button(
                    onClick = {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (listenerConnected) SurfaceDark else HudGreen
                    )
                ) {
                    Text(if (listenerConnected) "Settings" else "Enable Access")
                }
            }
            Spacer(Modifier.height(8.dp))
            SettingToggle("Forward notifications to glasses", settings.notificationsEnabled) { v ->
                app.settingsStore.update { it.copy(notificationsEnabled = v) }
            }
            SettingToggle("Hold glasses temple button to voice-reply (45s window)", settings.notifTempleVoiceReply) { v ->
                app.settingsStore.update { it.copy(notifTempleVoiceReply = v) }
            }
            SettingToggle("Read FULL message (instead of short preview)", settings.readFullMessage) { v ->
                app.settingsStore.update { it.copy(readFullMessage = v) }
            }
            SettingToggle("Auto-paginate long messages across pages", settings.autoPaginateLongMessages) { v ->
                app.settingsStore.update { it.copy(autoPaginateLongMessages = v) }
            }
            SliderRow(
                label = if (settings.notifAutoDismissSec == 0) "Auto-Dismiss on Glasses (OFF)" else "Auto-Dismiss on Glasses (sec)",
                value = settings.notifAutoDismissSec,
                range = 0..60
            ) { v ->
                app.settingsStore.update { it.copy(notifAutoDismissSec = v) }
            }
            SliderRow("Chars per Page", settings.notifCharsPerPage, 60..300) { v ->
                app.settingsStore.update { it.copy(notifCharsPerPage = v) }
            }
            SliderRow("Seconds per Page", settings.notifPageDelaySec, 2..12) { v ->
                app.settingsStore.update { it.copy(notifPageDelaySec = v) }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            app.transport.showTextOnGlasses(
                                text = "Test notification · הודעת בדיקה מ-OpenMemo",
                                title = "OpenMemo",
                                useNotificationChannel = true
                            )
                        }
                        Toast.makeText(context, "Sent test notification to glasses", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Test Banner", fontSize = 12.sp) }
                Button(
                    onClick = {
                        NotificationBridge.clearAllOnGlasses(app)
                        Toast.makeText(context, "Cleared notifications on glasses", Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed),
                    modifier = Modifier.weight(1f)
                ) { Text("Clear Glasses", fontSize = 12.sp) }
            }
        }

        // 2. Per-App Notification Filter
        SectionCard("Choose Which Apps Notify on Glasses") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                FilterChip(
                    selected = !settings.notifUseAllowlist,
                    onClick = { app.settingsStore.update { it.copy(notifUseAllowlist = false) } },
                    label = { Text("All Except Blocked", fontSize = 12.sp) }
                )
                FilterChip(
                    selected = settings.notifUseAllowlist,
                    onClick = { app.settingsStore.update { it.copy(notifUseAllowlist = true) } },
                    label = { Text("Only Selected (${settings.allowedPackages.size})", fontSize = 12.sp) }
                )
            }
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = appSearch,
                onValueChange = { appSearch = it },
                label = { Text("Search installed apps (WhatsApp, Gmail, Calendar...)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            if (filteredApps.isEmpty()) {
                Text("No matching apps found.", color = TextMuted, fontSize = 12.sp)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    filteredApps.forEach { entry ->
                        val isEnabled = if (settings.notifUseAllowlist) {
                            entry.packageName in settings.allowedPackages
                        } else {
                            entry.packageName !in settings.blockedPackages
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(entry.label, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                Text(entry.packageName, color = TextMuted, fontSize = 10.sp, maxLines = 1)
                            }
                            Switch(
                                checked = isEnabled,
                                onCheckedChange = { checked ->
                                    app.settingsStore.update { cur ->
                                        if (cur.notifUseAllowlist) {
                                            val next = if (checked) cur.allowedPackages + entry.packageName
                                            else cur.allowedPackages - entry.packageName
                                            cur.copy(allowedPackages = next)
                                        } else {
                                            val next = if (checked) cur.blockedPackages - entry.packageName
                                            else cur.blockedPackages + entry.packageName
                                            cur.copy(blockedPackages = next)
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
                if (appSearch.isBlank() && installedApps.size > 12) {
                    TextButton(
                        onClick = { showAllApps = !showAllApps },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (showAllApps) "Show fewer apps" else "Show all ${installedApps.size} installed apps")
                    }
                }
            }
        }

        // 3. Live Inbox & Direct Reply
        SectionCard("Live Inbox (${notifications.size}) — Full View & Direct Reply") {
            if (notifications.isEmpty()) {
                Text(
                    "No notifications captured yet. Enable OpenMemo in Notification Access above, or wait for an incoming message.",
                    color = TextMuted,
                    fontSize = 12.sp
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    notifications.take(20).forEach { item ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        "${item.appName} · ${item.title}",
                                        color = HudGreen,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (item.canReply) {
                                        Text("Replyable", color = TextMuted, fontSize = 11.sp)
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(item.fullText, color = TextPrimary, fontSize = 13.sp)
                                if (item.repliedText != null) {
                                    Text(
                                        "Replied: ${item.repliedText}",
                                        color = HudGreenDim,
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(top = 4.dp)
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                                if (item.canReply && item.repliedText == null) {
                                    // Inline 1-tap predefined quick replies (first 4)
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        settings.quickReplies.take(4).forEach { tpl ->
                                            AssistChip(
                                                onClick = {
                                                    val ok = NotificationBridge.sendDirectReply(context, item, tpl)
                                                    if (ok) NotificationBridge.dismissNotification(app, item)
                                                    Toast.makeText(context, if (ok) "Sent: $tpl" else "Reply failed", Toast.LENGTH_SHORT).show()
                                                },
                                                label = { Text(tpl, fontSize = 11.sp) }
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(4.dp))
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (item.canReply) {
                                        Button(onClick = {
                                            app.voiceAi.startVoiceTurn(
                                                fromGlassesButton = false,
                                                promptHeader = "Reply: ${item.title.take(18)}",
                                                listeningHint = "Dictate reply to ${item.title}..."
                                            ) { spoken ->
                                                val ok = NotificationBridge.sendDirectReply(context, item, spoken)
                                                if (ok) NotificationBridge.dismissNotification(app, item)
                                                Toast.makeText(context, if (ok) "Sent: $spoken" else "Reply failed", Toast.LENGTH_SHORT).show()
                                            }
                                        }) {
                                            Text("Dictate Reply", fontSize = 11.sp)
                                        }
                                        OutlinedButton(onClick = { replyingTo = item }) {
                                            Text("All Replies (${settings.quickReplies.size})", fontSize = 11.sp)
                                        }
                                    }
                                    OutlinedButton(onClick = {
                                        scope.launch { MemoNotificationListener.pushNotificationToGlasses(app, item) }
                                    }) { Text("Show", fontSize = 11.sp) }
                                    TextButton(onClick = {
                                        NotificationBridge.dismissNotification(app, item)
                                    }) { Text("Dismiss", color = DangerRed, fontSize = 11.sp) }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Quick Replies
        SectionCard("Quick Reply Templates (English & Hebrew)") {
            OutlinedTextField(
                value = quickRepliesDraft,
                onValueChange = { quickRepliesDraft = it },
                label = { Text("One template per line") },
                minLines = 3,
                maxLines = 8,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            Button(
                onClick = {
                    val list = quickRepliesDraft.lines().map { it.trim() }.filter { it.isNotEmpty() }
                    app.settingsStore.update { it.copy(quickReplies = list) }
                    Toast.makeText(context, "Saved ${list.size} reply templates", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Save Quick Replies") }
        }
    }

    replyingTo?.let { target ->
        var customReply by remember(target.key) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { replyingTo = null },
            title = { Text("Reply to ${target.title}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(target.fullText, color = TextMuted, fontSize = 12.sp, maxLines = 4)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        settings.quickReplies.forEach { tpl ->
                            AssistChip(
                                onClick = {
                                    val ok = NotificationBridge.sendDirectReply(context, target, tpl)
                                    if (ok) NotificationBridge.dismissNotification(app, target)
                                    Toast.makeText(context, if (ok) "Sent: $tpl" else "Reply failed", Toast.LENGTH_SHORT).show()
                                    if (ok) replyingTo = null
                                },
                                label = { Text(tpl, fontSize = 12.sp) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = customReply,
                        onValueChange = { customReply = it },
                        label = { Text("Custom reply (or tap Dictate)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = {
                            app.voiceAi.startVoiceTurn { spoken ->
                                customReply = spoken
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Voice Dictate Reply") }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (customReply.isNotBlank()) {
                            val ok = NotificationBridge.sendDirectReply(context, target, customReply.trim())
                            if (ok) NotificationBridge.dismissNotification(app, target)
                            Toast.makeText(context, if (ok) "Reply sent!" else "Reply failed", Toast.LENGTH_SHORT).show()
                            if (ok) replyingTo = null
                        }
                    }
                ) { Text("Send") }
            },
            dismissButton = {
                TextButton(onClick = { replyingTo = null }) { Text("Cancel") }
            }
        )
    }
}
