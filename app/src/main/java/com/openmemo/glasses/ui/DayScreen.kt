package com.openmemo.glasses.ui

import android.app.TimePickerDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.ai.DayAssistant
import com.openmemo.glasses.data.SpeechProvider
import com.openmemo.glasses.service.DayTimeline
import com.openmemo.glasses.service.Moment
import com.openmemo.glasses.service.RecordingMeta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val DAY_MS = 24 * 3600_000L

/**
 * My day: what the glasses got today and a timeline of the day's moments (meetings, conversations, your own),
 * with the AI's notes under each. Tap a moment to set its people, add details, mark it important or not, and
 * have its notes rewritten with that context.
 */
@Composable
fun DayScreen(app: OpenMemoApp) {
    val today = DayTimeline.startOfDay(System.currentTimeMillis())
    var day by rememberSaveable { mutableLongStateOf(today) }
    val all by app.recordings.recordings.collectAsState()
    var tick by remember { mutableIntStateOf(0) } // a moment was saved: rebuild the timeline
    val meta = all.firstOrNull { it.id == DayTimeline.dayId(day) }
    val moments = remember(day, meta, tick) { app.dayTimeline.moments(day) }
    val notes = remember(moments, meta) { app.dayTimeline.notesByMoment(moments, day) }
    var editing by remember { mutableStateOf<Moment?>(null) }
    var updating by remember { mutableStateOf<String?>(null) } // moment id whose notes are being rewritten

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("My day")
        Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { day -= DAY_MS }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous day", tint = TextPrimary) }
                Text(
                    if (day == today) "Today" else SimpleDateFormat("EEEE d MMM", Locale.getDefault()).format(Date(day)),
                    color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
                IconButton(onClick = { day += DAY_MS }, enabled = day < today) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next day", tint = if (day < today) TextPrimary else TextMuted)
                }
            }
            DayStatus(app, meta, isToday = day == today)
            DayDigestSection(app, day, hasNotes = meta?.notes?.isNotBlank() == true)
            FactSuggestions(app)
            DayAsk(app, day, meta)
            SectionLabel("Timeline")
            if (moments.isEmpty()) Text("Nothing on this day yet.", color = TextMuted, fontSize = 14.sp)
            moments.forEach { m ->
                MomentCard(m, notes[m.id].orEmpty(), updating = updating == m.id, onEdit = { editing = m }) { important ->
                    app.dayTimeline.save(day, m.copy(important = important)); tick++
                    app.dayDigests.onNotesChanged(day)
                }
            }
            OutlinedButton(onClick = {
                val now = if (day == today) System.currentTimeMillis() else day + 12 * 3600_000L
                editing = Moment("manual-$now", now - 30 * 60_000L, now, "", source = Moment.Source.MANUAL)
            }) {
                Icon(Icons.Default.Add, null)
                Spacer(Modifier.width(6.dp))
                Text("Add a moment")
            }
            Spacer(Modifier.padding(bottom = 16.dp))
        }
    }

    editing?.let { m ->
        val scope = rememberCoroutineScope()
        MomentEditor(
            app, day, m,
            onDismiss = { editing = null },
            onDelete = { app.dayTimeline.delete(day, m.id); editing = null; tick++ },
            onSave = { saved, updateNotes ->
                app.dayTimeline.save(day, saved)
                editing = null
                tick++
                if (updateNotes) scope.launch {
                    updating = saved.id
                    withContext(Dispatchers.IO) { rewriteNotes(app, day, saved) }
                    updating = null
                    tick++
                    app.dayDigests.refreshNow(day)
                } else app.dayDigests.onNotesChanged(day)
            }
        )
    }
}

/** The AI digest of the day: story, tasks, people met, and questions whose answers fill the gaps. */
@Composable
private fun DayDigestSection(app: OpenMemoApp, day: Long, hasNotes: Boolean) {
    if (!hasNotes || app.secretStore.speechApiKey(SpeechProvider.OPENAI).isEmpty()) return
    val st by remember(day) { app.dayDigests.state(day) }.collectAsState()
    androidx.compose.runtime.LaunchedEffect(day) { if (st.digest == null) app.dayDigests.refreshNow(day) }
    val d = st.digest
    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionLabel("My summary")
        Spacer(Modifier.weight(1f))
        TextButton(enabled = !st.updating, onClick = { app.dayDigests.refreshNow(day) }) {
            Text(if (st.updating) "Updating…" else "Update")
        }
    }
    st.error?.let { Text("Couldn't update: $it", color = DangerRed, fontSize = 12.sp) }
    if (d == null) {
        Text(if (st.updating) "Writing your day…" else "No summary yet.", color = TextMuted, fontSize = 14.sp)
        return
    }
    GroupCard {
        Text(d.summary, color = TextPrimary, fontSize = 15.sp, modifier = Modifier.padding(vertical = 10.dp),
            style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Content))
    }
    if (d.questions.isNotEmpty()) {
        SectionLabel("Help fill the gaps")
        GroupCard {
            d.questions.forEachIndexed { i, q ->
                if (i > 0) RowDivider()
                GapQuestion(q, onSkip = { app.dayDigests.skip(day, q.text) }) { answer -> app.dayDigests.answer(day, q.text, answer) }
            }
        }
    }
    if (d.tasks.isNotEmpty()) {
        SectionLabel("My tasks")
        GroupCard {
            d.tasks.forEachIndexed { i, t ->
                if (i > 0) RowDivider()
                val done = t.text in st.doneTasks
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { app.dayDigests.toggleTask(day, t.text) }) {
                    androidx.compose.material3.Checkbox(checked = done, onCheckedChange = { app.dayDigests.toggleTask(day, t.text) })
                    Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                        Text(t.text, color = if (done) TextMuted else TextPrimary, fontSize = 14.sp,
                            style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Content,
                                textDecoration = if (done) androidx.compose.ui.text.style.TextDecoration.LineThrough else null))
                        val meta = listOf(t.time, t.who).filter { it.isNotBlank() }.joinToString(" · ")
                        if (meta.isNotEmpty()) Text(meta, color = TextMuted, fontSize = 12.sp)
                    }
                }
            }
        }
    }
    if (d.people.isNotEmpty()) {
        SectionLabel("People I met")
        GroupCard {
            d.people.forEachIndexed { i, p ->
                if (i > 0) RowDivider()
                Column(Modifier.padding(vertical = 8.dp)) {
                    Text(p.name, color = HudGreen, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    if (p.about.isNotBlank()) Text(p.about, color = TextPrimary, fontSize = 13.sp,
                        style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Content))
                }
            }
        }
    }
}

/** A question with one-tap suggested answers, a field for your own, and Skip. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GapQuestion(question: DayAssistant.Digest.Question, onSkip: () -> Unit, onAnswer: (String) -> Unit) {
    var answer by remember(question.text) { mutableStateOf("") }
    Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(question.text, color = TextPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f),
                style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Content))
            TextButton(onClick = onSkip) { Text("Skip", color = TextMuted) }
        }
        if (question.options.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            question.options.forEach { option ->
                androidx.compose.material3.AssistChip(onClick = { onAnswer(option) }, label = { Text(option) })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(answer, { answer = it }, singleLine = true, label = { Text("Your answer") }, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(6.dp))
            Button(enabled = answer.isNotBlank(), onClick = { onAnswer(answer.trim()) }) { Text("Save") }
        }
    }
}

/** Rewrites a moment's notes with what the user told about it; takes the AI's title if the user gave none. */
private fun rewriteNotes(app: OpenMemoApp, day: Long, m: Moment) {
    val key = app.secretStore.speechApiKey(SpeechProvider.OPENAI)
    val blocks = app.dayTimeline.blocksOf(m, day)
    if (key.isEmpty() || blocks.isEmpty()) return
    val result = runCatching {
        DayAssistant.momentNotes(key, m.title, m.people, m.details, blocks.joinToString("\n\n"), app.dayTimeline.contextText(day))
    }.getOrElse { android.util.Log.w("OpenMemoDay", "notes update failed: ${it.message}"); return }
    app.dayTimeline.replaceNotes(m, day, result.notes)
    if (m.title.isBlank() || m.title == "Conversation") app.dayTimeline.save(day, m.copy(title = result.title))
}

@Composable
private fun DayStatus(app: OpenMemoApp, meta: RecordingMeta?, isToday: Boolean) {
    val memoryState by app.recordings.memoryState.collectAsState()
    val txStatus by app.transcriptions.status.collectAsState()
    GroupCard {
        Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (isToday) Text("Glasses: ${memoryState.label}", color = TextPrimary, fontSize = 15.sp)
            if (meta == null) {
                Text("No recording on this day", color = TextMuted, fontSize = 13.sp)
                return@Column
            }
            val parts = app.recordings.localParts(meta).size
            val waiting = app.recordings.untranscribedParts(meta).size
            val notes = meta.notes?.lines()?.count { it.isNotBlank() }
            Text("${formatElapsed(meta.durationMs)} of audio" + (notes?.let { " · $it notes" } ?: ""), color = TextMuted, fontSize = 13.sp)
            if (waiting > 0) Text("${parts - waiting} of $parts parts are text · $waiting waiting", color = WarnAmber, fontSize = 13.sp)
            txStatus[meta.id]?.let { Text(it, color = TextMuted, fontSize = 12.sp) }
            if (meta.notes == null && app.secretStore.speechApiKey(SpeechProvider.OPENAI).isEmpty())
                Text("Add your OpenAI key (Settings → Recordings) for notes", color = TextMuted, fontSize = 12.sp)
        }
    }
}

/** Ask about the day or summarize it, with the timeline (people, details, importance) as context. */
@Composable
private fun DayAsk(app: OpenMemoApp, day: Long, dayMeta: RecordingMeta?) {
    val meta = dayMeta ?: return
    val text = meta.transcript ?: meta.notes?.takeIf { it.isNotBlank() } ?: return
    val key = app.secretStore.speechApiKey(SpeechProvider.OPENAI)
    if (key.isEmpty()) return
    var question by remember(day) { mutableStateOf("") }
    var answer by remember(day) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun run(q: String, isSummary: Boolean) {
        busy = true
        answer = if (isSummary) "Summarizing…" else "Thinking…"
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { DayAssistant.ask(key, meta.title, text, q, app.dayTimeline.contextText(day)) }
            }
            result.onSuccess { if (isSummary) app.recordings.attachSummary(meta.id, it) }
            answer = result.fold({ if (isSummary) "" else it }, { "Couldn't get an answer: ${it.message}" })
            busy = false
        }
    }
    GroupCard {
        Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = question, onValueChange = { question = it }, singleLine = true, enabled = !busy,
                    label = { Text("Ask about this day") }, modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(6.dp))
                Button(enabled = !busy && question.isNotBlank(), onClick = { run(question.trim(), isSummary = false) }) { Text("Ask") }
            }
            if (answer.isNotEmpty()) Text(answer, color = TextPrimary, fontSize = 14.sp)
        }
    }
}

@Composable
private fun MomentCard(m: Moment, notes: List<String>, updating: Boolean, onEdit: () -> Unit, onImportant: (Boolean?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val onClick = { expanded = !expanded }
    val dim = m.important == false
    GroupCard(Modifier.clickable(onClick = onClick)) {
        Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "${DayTimeline.hm(m.startMs)}–${DayTimeline.hm(m.endMs)} · " + when (m.source) {
                            Moment.Source.CALENDAR -> "Calendar"; Moment.Source.RECORDING -> "Recorded"; Moment.Source.MANUAL -> "Added by you"
                        },
                        color = TextMuted, fontSize = 12.sp
                    )
                    Text(m.title.ifBlank { "Untitled" }, color = if (dim) TextMuted else TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
                IconButton(onClick = onEdit) { Icon(Icons.Default.Edit, "Edit", tint = TextMuted) }
                IconButton(onClick = { onImportant(if (m.important == true) null else true) }) {
                    Icon(if (m.important == true) Icons.Default.Star else Icons.Default.StarBorder, "Important",
                        tint = if (m.important == true) WarnAmber else TextMuted)
                }
            }
            if (m.people.isNotEmpty()) Text("With " + m.people.joinToString(), color = HudGreen, fontSize = 13.sp)
            else if (m.suggestedPeople.isNotEmpty()) Text("Invited: " + m.suggestedPeople.joinToString() + " · tap to confirm", color = TextMuted, fontSize = 12.sp)
            if (m.details.isNotBlank()) Text(m.details, color = TextPrimary, fontSize = 13.sp)
            when {
                updating -> Text("Updating notes with your details…", color = TextMuted, fontSize = 12.sp)
                dim -> Text("Not important · ${notes.size} notes hidden", color = TextMuted, fontSize = 12.sp)
                notes.isEmpty() && m.source != Moment.Source.MANUAL -> Text("No notes yet", color = TextMuted, fontSize = 12.sp)
                notes.isEmpty() -> Unit
                !expanded -> Text("${notes.size} notes · tap to open", color = TextMuted, fontSize = 12.sp)
                else -> {
                    notes.forEach { NoteLine(it) }
                    TextButton(onClick = { expanded = false }) { Text("Close") }
                }
            }
        }
    }
}

/** A note "- [HH:mm] text": the time small on the side, the text in its own direction (Hebrew or English). */
@Composable
private fun NoteLine(note: String) {
    val time = Regex("^- \\[(\\d{2}:\\d{2})\\]\\s*").find(note)
    Row(Modifier.padding(vertical = 2.dp)) {
        Text(time?.groupValues?.get(1).orEmpty(), color = TextMuted, fontSize = 12.sp, modifier = Modifier.width(44.dp).padding(top = 2.dp))
        Text(note.removeRange(0, time?.value?.length ?: 0), color = TextPrimary, fontSize = 14.sp,
            style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Content))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MomentEditor(
    app: OpenMemoApp, day: Long, original: Moment,
    onDismiss: () -> Unit, onDelete: () -> Unit, onSave: (Moment, updateNotes: Boolean) -> Unit
) {
    val context = LocalContext.current
    var title by remember { mutableStateOf(original.title.takeIf { it != "Conversation" }.orEmpty()) }
    var people by remember { mutableStateOf(original.people) }
    var newPerson by remember { mutableStateOf("") }
    var details by remember { mutableStateOf(original.details) }
    var important by remember { mutableStateOf(original.important) }
    var start by remember { mutableLongStateOf(original.startMs) }
    var end by remember { mutableLongStateOf(original.endMs) }
    val canUpdateNotes = app.secretStore.speechApiKey(SpeechProvider.OPENAI).isNotEmpty() &&
        app.dayTimeline.blocksOf(original.copy(startMs = start, endMs = end), day).isNotEmpty()
    fun edited() = original.copy(title = title.trim().ifEmpty { original.title }, people = people, details = details.trim(),
        important = important, startMs = start, endMs = end)
    fun pickTime(current: Long, set: (Long) -> Unit) {
        val minutes = ((current - day) / 60_000L).toInt()
        TimePickerDialog(context, { _, h, min -> set(day + (h * 60L + min) * 60_000L) }, minutes / 60, minutes % 60, true).show()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (original.source == Moment.Source.MANUAL && original.title.isEmpty()) "Add a moment" else "Moment") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("What was it") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { pickTime(start) { start = it } }) { Text(DayTimeline.hm(start)) }
                    Text("–", color = TextMuted)
                    TextButton(onClick = { pickTime(end) { end = it } }) { Text(DayTimeline.hm(end)) }
                }
                Text("People", color = TextMuted, fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    people.forEach { p ->
                        FilterChip(selected = true, onClick = { people = people - p }, label = { Text(p) },
                            trailingIcon = { Icon(Icons.Default.Close, "Remove") })
                    }
                    original.suggestedPeople.filter { it !in people }.forEach { p ->
                        FilterChip(selected = false, onClick = { people = people + p }, label = { Text("+ $p") })
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(newPerson, { newPerson = it }, label = { Text("Add a person") }, singleLine = true, modifier = Modifier.weight(1f))
                    IconButton(enabled = newPerson.isNotBlank(), onClick = { people = (people + newPerson.trim()).distinct(); newPerson = "" }) {
                        Icon(Icons.Default.Add, "Add person")
                    }
                }
                OutlinedTextField(details, { details = it }, label = { Text("Details (context for the AI)") }, minLines = 3, modifier = Modifier.fillMaxWidth())
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(true to "Important", null to "Normal", false to "Not important").forEachIndexed { i, (value, label) ->
                        SegmentedButton(selected = important == value, onClick = { important = value },
                            shape = SegmentedButtonDefaults.itemShape(i, 3)) { Text(label, fontSize = 12.sp) }
                    }
                }
                if (canUpdateNotes) OutlinedButton(onClick = { onSave(edited(), true) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Save and update notes")
                }
            }
        },
        confirmButton = { Button(onClick = { onSave(edited(), false) }) { Text("Save") } },
        dismissButton = {
            Row {
                if (original.source == Moment.Source.MANUAL) TextButton(onClick = onDelete) { Text("Delete", color = DangerRed) }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}
