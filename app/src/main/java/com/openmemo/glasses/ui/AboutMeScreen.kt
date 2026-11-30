package com.openmemo.glasses.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.ai.AboutMe

/** Settings → About me: the facts the AI uses to understand the user's days. */
@Composable
fun AboutMeSettings(app: OpenMemoApp) {
    val facts by app.aboutMe.facts.collectAsState()
    var editing by remember { mutableStateOf<AboutMe.Fact?>(null) }
    Text(
        "Tell the AI who you are: where you work, your family, who you work with and where. It uses this in every " +
            "note, summary and answer about your day, and suggests new facts it learns for you to confirm.",
        color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
    )
    FactSuggestions(app)
    AboutMe.Category.entries.forEach { cat ->
        val inCat = facts.filter { it.category == cat && !it.suggested }
        SectionLabel(cat.label)
        GroupCard {
            inCat.forEachIndexed { i, f ->
                if (i > 0) RowDivider()
                Row(Modifier.fillMaxWidth().clickable { editing = f }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(f.text, color = TextPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f),
                        style = TextStyle(textDirection = TextDirection.Content))
                    IconButton(onClick = { app.aboutMe.delete(f.id) }) { Icon(Icons.Default.Delete, "Delete", tint = TextMuted) }
                }
            }
            if (inCat.isNotEmpty()) RowDivider()
            TextButton(onClick = { editing = AboutMe.Fact("", cat, "") }) { Text("+ Add") }
        }
    }
    editing?.let { f -> FactEditor(f, onDismiss = { editing = null }) { saved ->
        if (f.id.isEmpty()) app.aboutMe.add(saved.category, saved.text) else app.aboutMe.update(saved)
        editing = null
    } }
}

/** Facts the AI learned from the user's days, waiting to be kept or dropped. Shown on My day too. */
@Composable
fun FactSuggestions(app: OpenMemoApp) {
    val facts by app.aboutMe.facts.collectAsState()
    val suggested = facts.filter { it.suggested }
    if (suggested.isEmpty()) return
    SectionLabel("Learned about you · is it right?")
    GroupCard {
        suggested.forEachIndexed { i, f ->
            if (i > 0) RowDivider()
            Column(Modifier.padding(vertical = 6.dp)) {
                Text(f.text, color = TextPrimary, fontSize = 14.sp, style = TextStyle(textDirection = TextDirection.Content))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(f.category.label, color = TextMuted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { app.aboutMe.reject(f.id) }) { Text("Not true", color = TextMuted) }
                    TextButton(onClick = { app.aboutMe.accept(f.id) }) { Text("Keep") }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FactEditor(fact: AboutMe.Fact, onDismiss: () -> Unit, onSave: (AboutMe.Fact) -> Unit) {
    var text by remember { mutableStateOf(fact.text) }
    var category by remember { mutableStateOf(fact.category) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (fact.id.isEmpty()) "Add about you" else "Edit") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it }, minLines = 2, modifier = Modifier.fillMaxWidth(),
                    label = { Text("e.g. I work at Contigos with Ido Cohen") })
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AboutMe.Category.entries.forEach { c ->
                        FilterChip(selected = category == c, onClick = { category = c }, label = { Text(c.label) })
                    }
                }
            }
        },
        confirmButton = { Button(enabled = text.isNotBlank(), onClick = { onSave(fact.copy(text = text.trim(), category = category)) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
