package com.openmemo.glasses.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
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
    val recordedDays = remember(all) { all.map { it.id }.toSet() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader(
            if (day == today) "Your day" else SimpleDateFormat("EEEE", Locale.getDefault()).format(Date(day)),
            overline = SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(Date(day))
        )
        Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WeekStrip(day, today, hasRecording = { DayTimeline.dayId(it) in recordedDays }, onPick = { day = it })
            DayOverview(app, meta, moments, notes, day, isToday = day == today)
            DayDigestSection(app, day, hasNotes = meta?.notes?.isNotBlank() == true)
            FactSuggestions(app)
            PendingMailCards(app)
            DayAsk(app, day, meta)
            SectionLabel("Timeline")
            if (moments.isEmpty()) Text("Nothing on this day yet.", color = TextMuted, fontSize = 14.sp, modifier = Modifier.padding(start = 6.dp))
            Timeline(moments, notes, isToday = day == today, updating = updating, onEdit = { editing = it }) { m, important ->
                app.dayTimeline.save(day, m.copy(important = important)); tick++
                app.dayDigests.onNotesChanged(day)
            }
            TextButton(onClick = {
                val now = if (day == today) System.currentTimeMillis() else day + 12 * 3600_000L
                editing = Moment("manual-$now", now - 30 * 60_000L, now, "", source = Moment.Source.MANUAL)
            }) { Text("+ Add a moment", color = Accent, fontWeight = FontWeight.SemiBold) }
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

/** Rewrites a moment's notes with what the user told about it; takes the AI's title if the user gave none. */
private fun rewriteNotes(app: OpenMemoApp, day: Long, m: Moment) {
    val key = app.secretStore.dayAiKey()
    val blocks = app.dayTimeline.blocksOf(m, day)
    if (key.isEmpty() || blocks.isEmpty()) return
    val result = runCatching {
        DayAssistant.momentNotes(key, m.title, m.people, m.details, blocks.joinToString("\n\n"), app.dayTimeline.contextText(day))
    }.getOrElse { android.util.Log.w("OpenMemoDay", "notes update failed: ${it.message}"); return }
    app.dayTimeline.replaceNotes(m, day, result.notes)
    if (m.title.isBlank() || m.title == "Conversation") app.dayTimeline.save(day, m.copy(title = result.title))
}

/**
 * Seven days to pick from. Ends today while the picked day is within the last week; older days sit in the
 * middle, so tapping the first day keeps walking back.
 */
@Composable
private fun WeekStrip(day: Long, today: Long, hasRecording: (Long) -> Boolean, onPick: (Long) -> Unit) {
    val end = if (today - day < 7 * DAY_MS) today else minOf(today, day + 3 * DAY_MS)
    val weekday = SimpleDateFormat("EEE", Locale.getDefault())
    val dayOfMonth = SimpleDateFormat("d", Locale.getDefault())
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        (6 downTo 0).forEach { back ->
            val d = DayTimeline.startOfDay(end - back * DAY_MS + DAY_MS / 2)
            val selected = d == day
            val bg by animateFloatAsState(if (selected) 1f else 0f, spring(dampingRatio = Spring.DampingRatioMediumBouncy), label = "daySel")
            Column(
                Modifier
                    .width(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .drawBehind {
                        val inset = (1f - bg) * size.minDimension / 2
                        drawRoundRect(Accent.copy(alpha = bg), Offset(inset, inset), size.copy(size.width - 2 * inset, size.height - 2 * inset), CornerRadius(14.dp.toPx()))
                    }
                    .clickable { onPick(d) }
                    .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(weekday.format(Date(d)), fontSize = 11.sp, color = if (selected) OnAccent else TextMuted)
                Text(dayOfMonth.format(Date(d)), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = if (selected) OnAccent else TextPrimary)
                Box(Modifier.padding(top = 4.dp).height(4.dp).width(4.dp).clip(CircleShape)
                    .background(if (!hasRecording(d)) Color.Transparent else if (selected) OnAccent else TextFaint))
            }
        }
    }
}

/** Sky card with the sun at the current hour, a tick per moment, the day's numbers and the recording status. */
@Composable
private fun DayOverview(app: OpenMemoApp, meta: RecordingMeta?, moments: List<Moment>, notes: Map<String, List<String>>, day: Long, isToday: Boolean) {
    val memoryState by app.recordings.memoryState.collectAsState()
    val txStatus by app.transcriptions.status.collectAsState()
    val nowFraction = if (isToday) ((System.currentTimeMillis() - day).toFloat() / DAY_MS).coerceIn(0f, 1f) else 1f
    GroupCard {
        Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            DaySky(moments.map { ((it.startMs - day).toFloat() / DAY_MS) to (it.important == true) }, nowFraction,
                caption = "${moments.size} moment${if (moments.size == 1) "" else "s"}" + if (isToday) " · ${memoryState.label}" else "")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Stat(meta?.let { formatHoursMinutes(it.durationMs) } ?: "—", "audio", Modifier.weight(1f))
                Stat("${notes.values.sumOf { it.size }}", "notes", Modifier.weight(1f))
                Stat("${moments.flatMap { it.people }.distinct().size}", "people", Modifier.weight(1f))
            }
            if (meta == null) return@Column
            val parts = app.recordings.localParts(meta).size
            val waiting = app.recordings.untranscribedParts(meta).size
            if (waiting > 0) Text("${parts - waiting} of $parts parts are text · $waiting waiting", color = WarnAmber, fontSize = 13.sp)
            txStatus[meta.id]?.let { Text(it, color = TextMuted, fontSize = 12.sp) }
            if (meta.notes == null && app.secretStore.dayAiKey().isEmpty())
                Text("Add your OpenAI key (Settings → Recordings) for notes", color = TextMuted, fontSize = 12.sp)
        }
    }
}

/** Dusk gradient, a dashed sun path, moment ticks on the horizon, and a sun that rises to [nowFraction]. */
@Composable
private fun DaySky(moments: List<Pair<Float, Boolean>>, nowFraction: Float, caption: String) {
    val sun = remember { Animatable(0f) }
    LaunchedEffect(nowFraction) { sun.animateTo(nowFraction, tween(1800, easing = FastOutSlowInEasing)) }
    val glow by rememberInfiniteTransition(label = "sunGlow").animateFloat(
        0.8f, 1.15f, infiniteRepeatable(tween(2600, easing = LinearEasing), androidx.compose.animation.core.RepeatMode.Reverse), label = "glow"
    )
    Box(Modifier.fillMaxWidth().height(124.dp).clip(RoundedCornerShape(18.dp))) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Brush.verticalGradient(listOf(Color(0xFF1B1714), Color(0xFF2A1F17), Color(0xFF3A2617))))
            val left = 14.dp.toPx(); val right = size.width - 14.dp.toPx(); val horizon = size.height - 16.dp.toPx()
            val control = Offset(size.width / 2, -size.height * 0.25f)
            fun arcAt(t: Float): Offset {
                val u = 1 - t
                return Offset(u * u * left + 2 * u * t * control.x + t * t * right, u * u * horizon + 2 * u * t * control.y + t * t * horizon)
            }
            val path = Path().apply { moveTo(left, horizon); quadraticTo(control.x, control.y, right, horizon) }
            drawPath(path, Color.White.copy(alpha = 0.14f), style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 10f))))
            drawLine(Color.White.copy(alpha = 0.08f), Offset(0f, horizon), Offset(size.width, horizon))
            moments.forEach { (t, important) ->
                val x = left + t.coerceIn(0f, 1f) * (right - left)
                drawLine(if (important) Accent else Color.White.copy(alpha = 0.3f), Offset(x, horizon - 6.dp.toPx()), Offset(x, horizon + 6.dp.toPx()),
                    strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
            val p = arcAt(sun.value)
            drawCircle(Brush.radialGradient(listOf(Accent.copy(alpha = 0.35f), Color.Transparent), p, 30.dp.toPx() * glow), 30.dp.toPx() * glow, p)
            drawCircle(Color(0xFFF6C58E), 9.dp.toPx(), p)
        }
        Text(caption, color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(start = 14.dp, top = 10.dp))
    }
}

@Composable
private fun Stat(value: String, label: String, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(14.dp)).background(CardRaised).padding(vertical = 9.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Text(label.uppercase(), color = TextMuted, fontSize = 10.sp, letterSpacing = 0.8.sp)
    }
}

private fun formatHoursMinutes(ms: Long): String {
    val minutes = ms / 60_000
    return if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"
}

/** The AI digest of the day: story, tasks, people met, and questions whose answers fill the gaps. */
@Composable
private fun DayDigestSection(app: OpenMemoApp, day: Long, hasNotes: Boolean) {
    if (!hasNotes || app.secretStore.dayAiKey().isEmpty()) return
    val st by remember(day) { app.dayDigests.state(day) }.collectAsState()
    androidx.compose.runtime.LaunchedEffect(day) { app.dayDigests.refreshIfStale(day) }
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
    if (d.verify.isNotEmpty()) {
        SectionLabel("To verify")
        GroupCard {
            d.verify.forEachIndexed { i, v ->
                if (i > 0) RowDivider()
                Text(v, color = TextPrimary, fontSize = 14.sp, modifier = Modifier.padding(vertical = 8.dp),
                    style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Content))
            }
        }
    }
    if (d.wishes.isNotEmpty()) {
        SectionLabel("Wishes")
        GroupCard {
            d.wishes.forEachIndexed { i, w ->
                if (i > 0) RowDivider()
                Text(w, color = TextPrimary, fontSize = 14.sp, modifier = Modifier.padding(vertical = 8.dp),
                    style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Content))
            }
        }
    }
    if (d.people.isNotEmpty()) {
        SectionLabel("People I met")
        val facts by app.aboutMe.facts.collectAsState() // a person's note changed: redraw
        var notingPerson by remember { mutableStateOf<String?>(null) }
        GroupCard {
            d.people.forEachIndexed { i, p ->
                if (i > 0) RowDivider()
                val note = remember(facts, p.name) { app.aboutMe.personNote(p.name) }
                Column(Modifier.fillMaxWidth().clickable { notingPerson = p.name }.padding(vertical = 8.dp)) {
                    Text(p.name, color = Accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    if (p.about.isNotBlank()) Text(p.about, color = TextPrimary, fontSize = 13.sp,
                        style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Content))
                    Text(note?.text?.removePrefix("${p.name}:")?.trim() ?: "Tap to tell the AI who this is", color = TextMuted, fontSize = 12.sp,
                        style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Content))
                }
            }
        }
        notingPerson?.let { name -> PersonNoteEditor(app, name) { notingPerson = null } }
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


/** Ask or tell the memory agent: it searches all days and notes, and can keep notes for the user. */
@Composable
private fun DayAsk(app: OpenMemoApp, day: Long, dayMeta: RecordingMeta?) {
    val key = app.secretStore.dayAiKey() // Claude key, else OpenAI
    if (key.isEmpty()) return
    var question by remember(day) { mutableStateOf("") }
    var answer by remember(day) { mutableStateOf<com.openmemo.glasses.ai.MemoryAgent.Answer?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun run(q: String) {
        busy = true
        answer = com.openmemo.glasses.ai.MemoryAgent.Answer("Looking through your memory…", emptyList())
        scope.launch {
            val context = "My day, ${java.text.SimpleDateFormat("EEEE d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(day))} " +
                "(files: recordings/${DayTimeline.dayId(day)}/)" + (dayMeta?.let { "\nTimeline:\n" + app.dayTimeline.contextText(day) } ?: "")
            val result = withContext(Dispatchers.IO) { runCatching { app.memoryAgent.ask(key, q, context) } }
            answer = result.getOrElse { com.openmemo.glasses.ai.MemoryAgent.Answer("Couldn't get an answer: ${it.message}", emptyList()) }
            busy = false
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.animateContentSize()) {
        AskBar(question, busy, onChange = { question = it }, onAsk = { if (question.isNotBlank()) run(question.trim()) })
        answer?.let { a ->
            Text(a.text, color = TextPrimary, fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.padding(horizontal = 4.dp),
                style = TextStyle(textDirection = TextDirection.Content))
            a.actions.forEach { Text("· $it", color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 4.dp)) }
        }
    }
}

/** Question field with a slowly circling amber highlight on its border (it spins faster while the AI works). */
@Composable
private fun AskBar(value: String, busy: Boolean, onChange: (String) -> Unit, onAsk: () -> Unit) {
    val angle by rememberInfiniteTransition(label = "askSpin").animateFloat(
        0f, 360f, infiniteRepeatable(tween(if (busy) 1400 else 5000, easing = LinearEasing)), label = "askAngle"
    )
    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(SurfaceCard)
            .border(1.dp, CardLine, shape)
            .drawBehind {
                rotate(angle) {
                    drawCircle(Brush.sweepGradient(listOf(Color.Transparent, Color.Transparent, Accent.copy(alpha = 0.5f), Color.Transparent)),
                        radius = size.maxDimension)
                }
                drawRoundRect(SurfaceCard, Offset(1.dp.toPx(), 1.dp.toPx()), size.copy(size.width - 2.dp.toPx(), size.height - 2.dp.toPx()), CornerRadius(17.dp.toPx()))
            }
            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.AutoAwesome, null, tint = Accent, modifier = Modifier.padding(end = 10.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text("Ask or tell your memory…", color = TextMuted, fontSize = 14.sp)
            BasicTextField(
                value, onChange, enabled = !busy, singleLine = true,
                textStyle = TextStyle(color = TextPrimary, fontSize = 14.sp, textDirection = TextDirection.Content),
                cursorBrush = SolidColor(Accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onAsk() }),
                modifier = Modifier.fillMaxWidth()
            )
        }
        Button(
            onClick = onAsk, enabled = !busy && value.isNotBlank(),
            colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = OnAccent),
            shape = RoundedCornerShape(12.dp)
        ) { Text("Ask", fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center) }
    }
}
