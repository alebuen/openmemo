package com.openmemo.glasses.ui

import android.app.TimePickerDialog
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.data.SpeechProvider
import com.openmemo.glasses.service.DayTimeline
import com.openmemo.glasses.service.Moment

/** Moments on a vertical rail; the one happening now gets a pulsing node. */
@Composable
fun Timeline(
    moments: List<Moment>, notes: Map<String, List<String>>, isToday: Boolean, updating: String?,
    onEdit: (Moment) -> Unit, onImportant: (Moment, Boolean?) -> Unit
) {
    val now = System.currentTimeMillis()
    Column {
        moments.forEachIndexed { i, m ->
            Row(Modifier.height(IntrinsicSize.Min).entrance(i)) {
                RailNode(
                    first = i == 0, last = i == moments.lastIndex,
                    isNow = isToday && now in m.startMs..m.endMs, starred = m.important == true
                )
                Box(Modifier.weight(1f).padding(bottom = 12.dp)) {
                    MomentCard(m, notes[m.id].orEmpty(), updating = updating == m.id, onEdit = { onEdit(m) }) { onImportant(m, it) }
                }
            }
        }
    }
}

@Composable
private fun RailNode(first: Boolean, last: Boolean, isNow: Boolean, starred: Boolean) {
    Box(Modifier.width(26.dp).fillMaxHeight()) {
        // The rail fades from amber at the top of the day to the card line at the bottom.
        Box(
            Modifier.padding(start = 8.dp, top = if (first) 22.dp else 0.dp).width(2.dp)
                .fillMaxHeight(if (last) 0.15f else 1f)
                .background(Brush.verticalGradient(listOf(Accent.copy(alpha = if (first) 0.6f else 0.3f), CardLine)))
        )
        Box(Modifier.offset(x = 3.dp, y = 18.dp).size(12.dp), contentAlignment = Alignment.Center) {
            if (isNow) PulseRing(Accent, Modifier.size(28.dp))
            Box(
                Modifier.size(12.dp).clip(CircleShape)
                    .background(if (isNow) Accent else BgDark)
                    .border(2.dp, if (isNow || starred) Accent else TextFaint, CircleShape)
            )
        }
    }
}

private fun Moment.Source.icon(): ImageVector = when (this) {
    Moment.Source.CALENDAR -> Icons.Default.CalendarMonth
    Moment.Source.RECORDING -> Icons.Default.Mic
    Moment.Source.MANUAL -> Icons.Default.Edit
}

private fun Moment.Source.label(): String = when (this) {
    Moment.Source.CALENDAR -> "Calendar"
    Moment.Source.RECORDING -> "Recorded"
    Moment.Source.MANUAL -> "Added by you"
}

@Composable
private fun MomentCard(m: Moment, notes: List<String>, updating: Boolean, onEdit: () -> Unit, onImportant: (Boolean?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val dim = m.important == false
    GroupCard(Modifier.alpha(if (dim) 0.5f else 1f).clickable { expanded = !expanded }) {
        Column(Modifier.padding(vertical = 10.dp).animateContentSize(tween(380)), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(m.source.icon(), null, tint = TextMuted, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(6.dp))
                Text("${m.source.label()}  ·  ${DayTimeline.hm(m.startMs)}–${DayTimeline.hm(m.endMs)}", color = TextMuted, fontSize = 12.sp,
                    modifier = Modifier.weight(1f))
                IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) { Icon(Icons.Default.Edit, "Edit", tint = TextFaint, modifier = Modifier.size(18.dp)) }
                StarButton(m.important == true) { onImportant(if (m.important == true) null else true) }
            }
            Text(m.title.ifBlank { "Untitled" }, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                style = TextStyle(textDirection = TextDirection.Content))
            People(m)
            if (m.details.isNotBlank()) Text(m.details, color = TextMuted, fontSize = 13.sp, style = TextStyle(textDirection = TextDirection.Content))
            when {
                updating -> Text("Updating notes with your details…", color = Accent, fontSize = 12.sp)
                dim -> Text("Not important · ${notes.size} notes hidden", color = TextMuted, fontSize = 12.sp)
                notes.isEmpty() && m.source != Moment.Source.MANUAL -> Text("No notes yet", color = TextMuted, fontSize = 12.sp)
                notes.isEmpty() -> Unit
                !expanded -> Text("${notes.size} note${if (notes.size == 1) "" else "s"} · tap to open", color = Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                else -> {
                    notes.forEach { NoteLine(it) }
                    Text("Close", color = Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { expanded = false }.padding(vertical = 6.dp))
                }
            }
        }
    }
}

/** Star that spins a fifth of a turn and pops when marked important. */
@Composable
private fun StarButton(on: Boolean, onToggle: () -> Unit) {
    val turn by animateFloatAsState(if (on) 72f else 0f, spring(dampingRatio = Spring.DampingRatioMediumBouncy), label = "starTurn")
    val scale by animateFloatAsState(if (on) 1.12f else 1f, spring(dampingRatio = Spring.DampingRatioHighBouncy), label = "starScale")
    IconButton(onClick = onToggle, modifier = Modifier.size(36.dp)) {
        Icon(if (on) Icons.Default.Star else Icons.Default.StarBorder, "Important",
            tint = if (on) Accent else TextFaint, modifier = Modifier.size(20.dp).rotate(turn).scale(scale))
    }
}

/** Overlapping initials for confirmed people, or the calendar's invitees as a hint. */
@Composable
private fun People(m: Moment) {
    if (m.people.isEmpty()) {
        if (m.suggestedPeople.isNotEmpty())
            Text("Invited: " + m.suggestedPeople.joinToString() + " · tap to confirm", color = TextMuted, fontSize = 12.sp)
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        m.people.take(4).forEachIndexed { i, p ->
            Box(
                Modifier.offset(x = (-8 * i).dp).size(24.dp).clip(CircleShape).background(CardRaised).border(2.dp, SurfaceCard, CircleShape),
                contentAlignment = Alignment.Center
            ) { Text(p.take(1).uppercase(), color = TextPrimary, fontSize = 10.sp, fontWeight = FontWeight.Bold) }
        }
        Text("with " + m.people.joinToString(), color = TextMuted, fontSize = 12.sp,
            modifier = Modifier.offset(x = (-8 * (m.people.take(4).size - 1)).dp).padding(start = 8.dp))
    }
}

/** A note "- [HH:mm] text": the time small on the side, the text in its own direction (Hebrew or English). */
@Composable
private fun NoteLine(note: String) {
    val time = Regex("^- \\[(\\d{2}:\\d{2})\\]\\s*").find(note)
    Row(Modifier.padding(top = 6.dp)) {
        Text(time?.groupValues?.get(1).orEmpty(), color = TextFaint, fontSize = 11.sp, modifier = Modifier.width(42.dp).padding(top = 2.dp))
        Text(note.removeRange(0, time?.value?.length ?: 0), color = TextPrimary, fontSize = 13.5.sp, lineHeight = 20.sp,
            style = TextStyle(textDirection = TextDirection.Content))
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun MomentEditor(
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
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = SurfaceCard,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(if (original.source == Moment.Source.MANUAL && original.title.isEmpty()) "Add a moment" else "Moment",
                color = TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            OutlinedTextField(title, { title = it }, label = { Text("What was it") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { pickTime(start) { start = it } }) { Text(DayTimeline.hm(start), fontSize = 16.sp) }
                Text("–", color = TextMuted)
                TextButton(onClick = { pickTime(end) { end = it } }) { Text(DayTimeline.hm(end), fontSize = 16.sp) }
            }
            Text("People", color = TextMuted, fontSize = 12.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                people.forEach { p ->
                    FilterChip(selected = true, onClick = { people = people - p }, label = { Text(p) },
                        trailingIcon = { Icon(Icons.Default.Close, "Remove", modifier = Modifier.size(16.dp)) })
                }
                original.suggestedPeople.filter { it !in people }.forEach { p ->
                    FilterChip(selected = false, onClick = { people = people + p }, label = { Text("+ $p") })
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(newPerson, { newPerson = it }, label = { Text("Add a person") }, singleLine = true, modifier = Modifier.weight(1f))
                IconButton(enabled = newPerson.isNotBlank(), onClick = { people = (people + newPerson.trim()).distinct(); newPerson = "" }) {
                    Icon(Icons.Default.Add, "Add person", tint = Accent)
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (original.source == Moment.Source.MANUAL) TextButton(onClick = onDelete) { Text("Delete", color = DangerRed) }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Cancel", color = TextMuted) }
                Button(onClick = { onSave(edited(), false) }, colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = OnAccent)) {
                    Text("Save", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
