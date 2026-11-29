package com.openmemo.glasses.ui

import android.app.TimePickerDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.ai.AiLinkState
import com.openmemo.glasses.service.RecordingKind
import com.openmemo.glasses.service.RecordingMeta
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun RecordScreen(app: OpenMemoApp) {
    var segment by rememberSaveable { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("Record")
        Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("Meetings", "All-day").forEachIndexed { i, label ->
                    SegmentedButton(selected = segment == i, onClick = { segment = i }, shape = SegmentedButtonDefaults.itemShape(i, 2)) {
                        Text(label)
                    }
                }
            }
            if (segment == 0) MeetingsSection(app) else AllDaySection(app)
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun MeetingsSection(app: OpenMemoApp) {
    val active by app.recordings.active.collectAsState()
    val all by app.recordings.recordings.collectAsState()
    val meeting = active?.takeIf { it.kind == RecordingKind.MEETING }
    GroupCard {
        if (meeting != null) {
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(meeting.id) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
            Text(meeting.title, color = TextPrimary, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
            Text(formatElapsed(now - meeting.startedAtMs), color = DangerRed, fontSize = 36.sp, fontWeight = FontWeight.Bold)
            Text("${meeting.micLabel} · uploads part by part", color = TextMuted, fontSize = 12.sp)
            Button(
                onClick = { app.recordings.stopMeeting() },
                colors = ButtonDefaults.buttonColors(containerColor = DangerRed),
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)
            ) { Text("Stop recording") }
        } else {
            Text("Start from your glasses", color = TextPrimary, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
            Text(
                "Long-press the temple and say \"record meeting\" (\"הקלט פגישה\"), or pick Record meeting on the glasses shortcuts panel. Say \"stop recording\" to finish.",
                color = TextMuted, fontSize = 13.sp
            )
            OutlinedButton(onClick = { app.recordings.startMeeting() }, modifier = Modifier.padding(vertical = 10.dp)) {
                Text("Start from phone")
            }
        }
    }
    val meetings = all.filter { (it.kind == RecordingKind.MEETING || it.kind == RecordingKind.CALL) && it.id != meeting?.id }
    if (meetings.isNotEmpty()) {
        SectionLabel("Recent")
        GroupCard { meetings.forEachIndexed { i, m -> if (i > 0) RowDivider(); RecordingRow(app, m) } }
    }
}

@Composable
private fun AllDaySection(app: OpenMemoApp) {
    val settings by app.settingsStore.settings.collectAsState()
    val all by app.recordings.recordings.collectAsState()
    val context = LocalContext.current
    val memoryState by app.recordings.memoryState.collectAsState()
    val usesGlasses = settings.allDayEnabled && settings.allDayUseGlassesMic
    GroupCard {
        SwitchRow(
            "Memo Memory (all-day recording)", settings.allDayEnabled,
            subtitle = if (usesGlasses) memoryState.label
            else "Records while you wear the glasses; summarized every evening. Also switchable from the glasses."
        ) { app.recordings.setAllDayEnabled(it) }
        RowDivider()
        ChoiceRow(
            "Microphone", listOf(false, true), settings.allDayUseGlassesMic,
            label = { if (it) "Glasses (built-in)" else "Phone mic" },
            subtitle = "Glasses: their own recording, only while worn",
            enabled = settings.allDayEnabled
        ) { v -> app.settingsStore.update { it.copy(allDayUseGlassesMic = v) } }
        RowDivider()
        SettingRow("Daily summary time", enabled = settings.allDayEnabled, onClick = {
            val (h, m) = settings.dailySummaryTime.split(":").map { it.toInt() }
            TimePickerDialog(context, { _, hour, minute ->
                app.settingsStore.update { it.copy(dailySummaryTime = "%02d:%02d".format(hour, minute)) }
                app.aiClient.pushSettings()
            }, h, m, true).show()
        }) { Text(settings.dailySummaryTime, color = TextMuted) }
    }
    val days = all.filter { it.kind == RecordingKind.ALL_DAY }
    if (days.isNotEmpty()) {
        SectionLabel("Days")
        GroupCard { days.forEachIndexed { i, d -> if (i > 0) RowDivider(); RecordingRow(app, d) } }
    }
}

@Composable
private fun RecordingRow(app: OpenMemoApp, meta: RecordingMeta) {
    var expanded by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf("") }
    val settings by app.settingsStore.settings.collectAsState()
    val txStatus by app.transcriptions.status.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val pending by app.uploads.pending.collectAsState()
    val link by app.aiClient.status.collectAsState()
    val waiting = pending.count { it.recordingId == meta.id }
    Column(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 10.dp)) {
        Row {
            Column(Modifier.weight(1f)) {
                Text(meta.title, color = TextPrimary, fontSize = 15.sp)
                Text(
                    SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault()).format(Date(meta.startedAtMs)) + " · " + formatElapsed(meta.durationMs),
                    color = TextMuted, fontSize = 12.sp
                )
            }
            when {
                txStatus[meta.id] != null -> StatusChip(if (txStatus[meta.id]!!.startsWith("Transcription failed")) "Failed" else "Transcribing", WarnAmber)
                meta.transcript != null -> StatusChip("Transcript ✓", HudGreen)
                meta.summary != null -> StatusChip("Summary ✓", HudGreen)
                waiting > 0 && meta.uploadError != null -> StatusChip("Retrying upload", DangerRed)
                waiting > 0 && link.state != AiLinkState.ONLINE -> StatusChip("Waiting for AI service", WarnAmber)
                waiting > 0 -> StatusChip("Uploading ${meta.uploadedParts}/${meta.uploadedParts + waiting}", WarnAmber)
                meta.partCount > 0 && meta.uploadedParts >= meta.partCount -> StatusChip("Uploaded", TextMuted)
                !settings.uploadRecordings -> StatusChip("On phone", TextMuted)
            }
        }
        if (expanded) {
            Spacer(Modifier.height(8.dp))
            txStatus[meta.id]?.let { Text(it, color = TextMuted, fontSize = 12.sp) }
            meta.summary?.let { Text(it, color = TextPrimary, fontSize = 14.sp) }
            meta.transcript?.let { Text(it, color = TextPrimary, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp)) }
            if (meta.summary == null && meta.transcript == null && txStatus[meta.id] == null) Text("No transcript yet.", color = TextMuted, fontSize = 14.sp)
            if (saved.isNotEmpty()) Text(saved, color = TextMuted, fontSize = 12.sp)
            meta.uploadError?.takeIf { waiting > 0 }?.let { Text("Last error: $it", color = DangerRed, fontSize = 12.sp) }
            @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
            androidx.compose.foundation.layout.FlowRow {
                if (waiting > 0) TextButton(onClick = { app.uploads.kick() }) { Text("Retry now") }
                val running = txStatus[meta.id]?.let { !it.startsWith("Transcription failed") && !it.startsWith("No audio") } == true
                if (running) TextButton(onClick = { app.transcriptions.cancel(meta.id) }) { Text("Stop") }
                else if (app.recordings.localParts(meta).isNotEmpty()) TextButton(onClick = { app.transcriptions.enqueue(meta) }) {
                    Text(if (meta.transcript == null) "Transcribe" else "Again")
                }
                meta.transcript?.let { text ->
                    TextButton(onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(text)) }) { Text("Copy") }
                    TextButton(onClick = {
                        val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(android.content.Intent.EXTRA_SUBJECT, meta.title).putExtra(android.content.Intent.EXTRA_TEXT, text)
                        context.startActivity(android.content.Intent.createChooser(send, "Share transcript"))
                    }) { Text("Share") }
                }
                if (app.recordings.localParts(meta).isNotEmpty()) TextButton(onClick = {
                    saved = runCatching { app.recordings.saveToPhone(meta) }.fold({ "Saved to $it" }, { "Couldn't save: ${it.message}" })
                }) { Text("Save to phone") }
                TextButton(onClick = { app.uploads.dropRecording(meta.id); app.recordings.delete(meta) }) { Text("Delete", color = DangerRed) }
            }
        }
    }
}
