package com.openmemo.glasses.ui

import com.openmemo.glasses.ai.GlassesDisplayOwner

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openmemo.glasses.HardwareKeyBus
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.ai.TeleprompterVoiceFollower
import com.openmemo.glasses.bluetooth.GlassesEvent
import com.openmemo.glasses.data.TeleprompterScript
import com.openmemo.glasses.protocol.HebrewGlyphEngine
import com.openmemo.glasses.protocol.MemoProtocol
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
fun TeleprompterScreen(app: OpenMemoApp) {
    val settings by app.settingsStore.settings.collectAsState()
    val scripts by app.settingsStore.scripts.collectAsState()
    val vfState by app.teleprompterVoice.state.collectAsState()
    val scope = rememberCoroutineScope()

    var selectedId by remember { mutableStateOf(scripts.firstOrNull()?.id ?: "") }
    val activeScript = scripts.firstOrNull { it.id == selectedId } ?: scripts.firstOrNull()

    var isLive by remember { mutableStateOf(false) }
    // Tell the AI reply player to use notification cards while the prompter owns the display.
    DisposableEffect(isLive) {
        GlassesDisplayOwner.busyWith = if (isLive) "teleprompter" else null
        onDispose { if (isLive) GlassesDisplayOwner.busyWith = null }
    }
    var isAutoScrolling by remember { mutableStateOf(false) }
    var isVoiceFollow by remember { mutableStateOf(false) }
    var currentPage by remember { mutableIntStateOf(0) }
    var editingScript by remember { mutableStateOf<TeleprompterScript?>(null) }

    // Glasses teleprompter view: 8 rows x 36 chars, redrawn in place. The firmware focus box covers rows 3..5,
    // so the line being read sits at row 3 with earlier lines above and the next lines below.
    val charsPerLine = settings.teleCharsPerLine.coerceIn(16, GLASSES_CHARS)
    val logicalLines = remember(activeScript, charsPerLine) {
        if (activeScript == null) emptyList()
        else HebrewGlyphEngine.wrapAndShapeLines(activeScript.content, charsPerLine, enableVisualRtl = false)
    }
    val glassesLines = remember(activeScript, charsPerLine, settings.visualRtlOrder) {
        if (activeScript == null) emptyList()
        else HebrewGlyphEngine.wrapAndShapeLines(activeScript.content, charsPerLine, settings.visualRtlOrder)
    }
    // Cumulative word count at the end of each line, to map a spoken word index to a line.
    val lineWordEnds = remember(logicalLines) {
        var running = 0
        logicalLines.map { line -> running += TeleprompterVoiceFollower.tokenize(line).size; running }
    }
    val lastLine = (glassesLines.size - 1).coerceAtLeast(0)
    val clampedPage = currentPage.coerceIn(0, lastLine)

    fun windowOf(lines: List<String>, line: Int): List<String> =
        (line - FOCUS_ROW until line - FOCUS_ROW + GLASSES_ROWS).map { lines.getOrElse(it) { "" } }

    /** Shows the script with [lineIdx] at the top of the focus box. */
    fun pushCurrentPage(lineIdx: Int, syncVoiceCursor: Boolean = true) {
        val line = lineIdx.coerceIn(0, lastLine)
        currentPage = line
        if (syncVoiceCursor && isVoiceFollow) {
            app.teleprompterVoice.syncCursor(if (line == 0) 0 else lineWordEnds.getOrElse(line - 1) { 0 })
        }
        val window = windowOf(glassesLines, line)
        scope.launch { app.transport.sendAckTracked(MemoProtocol.teleprompterSendPage(1, window), waitAck = false) }
    }

    fun startGlassesDisplay(script: TeleprompterScript, startLine: Int = 0) {
        isLive = true
        currentPage = startLine
        scope.launch {
            app.transport.ensureGlyphsForText(script.content)
            app.transport.closeTextDisplay()
            app.transport.sendAckTracked(
                MemoProtocol.teleprompterStart(
                    fontSize = 1, lineSpace = 1, mode = 1,
                    brightness = settings.brightness, position = settings.verticalPosition,
                    distance = settings.focalDistance, showTimer = false
                ),
                waitAck = true,
                timeoutMs = 1500L
            )
            delay(600L)
            pushCurrentPage(startLine, syncVoiceCursor = false)
            delay(300L)
            app.transport.sendAckTracked(MemoProtocol.teleprompterResume(), waitAck = false)
        }
    }

    // Stop voice follower cleanly if user leaves the Teleprompter tab
    DisposableEffect(Unit) {
        onDispose { app.teleprompterVoice.stop() }
    }

    // Voice follow: keep the line being spoken at the top of the focus box.
    LaunchedEffect(isVoiceFollow, activeScript?.id) {
        if (!isVoiceFollow || activeScript == null) {
            app.teleprompterVoice.stop()
            return@LaunchedEffect
        }
        if (!isLive) startGlassesDisplay(activeScript, clampedPage)
        // Hebrew scripts are followed in Hebrew; anything else in the chosen speech language (Spanish or English).
        val lang = if (HebrewGlyphEngine.containsHebrew(activeScript.content)) "he-IL" else settings.aiLanguage.takeIf { it != "he-IL" } ?: "en-US"
        val startWord = if (clampedPage == 0) 0 else lineWordEnds.getOrElse(clampedPage - 1) { 0 }
        app.teleprompterVoice.start(
            scriptText = activeScript.content,
            startWordIndex = startWord,
            languageCode = lang
        ) { matchedWordIdx ->
            val spokenLine = lineWordEnds.indexOfFirst { it > matchedWordIdx }.let { if (it < 0) lastLine else it }
            if (spokenLine > currentPage) pushCurrentPage(spokenLine, syncVoiceCursor = false)
        }
    }

    // Capture phone Volume Up/Down keys when teleprompter is active
    DisposableEffect(isLive, settings.teleVolumeKeyTurn) {
        HardwareKeyBus.captureVolumeKeys = isLive && settings.teleVolumeKeyTurn
        onDispose { HardwareKeyBus.captureVolumeKeys = false }
    }

    LaunchedEffect(isLive, glassesLines.size) {
        if (!isLive) return@LaunchedEffect
        HardwareKeyBus.pageTurnEvents.collect { delta -> pushCurrentPage(currentPage + delta * PAGE_STEP) }
    }

    // Listen to glasses-initiated page-turn events
    LaunchedEffect(isLive, glassesLines.size) {
        if (!isLive) return@LaunchedEffect
        app.transport.events.collect { ev ->
            if (ev is GlassesEvent.TeleprompterPageTurn) pushCurrentPage(currentPage + ev.delta * PAGE_STEP)
        }
    }

    // Auto-scroll: one line at a time, paced by the words on that line and the WPM setting.
    LaunchedEffect(isLive, isAutoScrolling, settings.teleWpm, glassesLines.size) {
        while (isLive && isAutoScrolling) {
            val words = TeleprompterVoiceFollower.tokenize(logicalLines.getOrElse(currentPage) { "" }).size.coerceAtLeast(2)
            delay((words * 60_000L) / settings.teleWpm.coerceIn(40, 300))
            if (currentPage < lastLine) pushCurrentPage(currentPage + 1) else isAutoScrolling = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ScreenHeader("Prompter")
        // 1. Live Lens Preview
        SectionCard("Glasses preview (line ${clampedPage + 1}/${lastLine + 1})") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.Black)
                    .padding(14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    windowOf(logicalLines, clampedPage).forEachIndexed { row, line ->
                        val inBox = row in FOCUS_ROW until FOCUS_ROW + 3
                        Text(
                            text = line,
                            color = if (inBox) Accent else Accent.copy(alpha = 0.45f),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 15.sp,
                            lineHeight = 20.sp
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            if (isVoiceFollow || vfState.lastHeard.isNotBlank()) {
                Text(
                    text = "Voice Follow: ${vfState.statusText} (${vfState.matchedWordIndex}/${vfState.totalWords} words)" +
                        if (vfState.lastHeard.isNotBlank()) "\nHeard: \"${vfState.lastHeard.take(60)}\"" else "",
                    color = if (vfState.isListening) Accent else TextMuted,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(6.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        if (!isLive) {
                            // Following the speaker is the default; Voice Follow / Auto WPM switch modes.
                            activeScript?.let {
                                startGlassesDisplay(it, 0)
                                isVoiceFollow = true
                                isAutoScrolling = false
                            }
                        } else {
                            isLive = false
                            isAutoScrolling = false
                            isVoiceFollow = false
                            app.teleprompterVoice.stop()
                            app.transport.sendNoWait(MemoProtocol.teleprompterStop())
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isLive) DangerRed else Accent
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (isLive) "Stop Prompter" else "Start on Glasses")
                }

                Button(
                    onClick = {
                        isVoiceFollow = !isVoiceFollow
                        if (isVoiceFollow) isAutoScrolling = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isVoiceFollow) WarnAmber else SurfaceDark
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (isVoiceFollow) "Pause following" else "Follow my voice")
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { pushCurrentPage(clampedPage - PAGE_STEP) },
                    enabled = clampedPage > 0,
                    modifier = Modifier.weight(1f)
                ) { Text("Prev Page") }
                OutlinedButton(
                    onClick = {
                        isAutoScrolling = !isAutoScrolling
                        if (isAutoScrolling) isVoiceFollow = false
                    },
                    modifier = Modifier.weight(1f)
                ) { Text(if (isAutoScrolling) "Pause WPM" else "Auto WPM") }
                OutlinedButton(
                    onClick = { pushCurrentPage(clampedPage + PAGE_STEP) },
                    enabled = clampedPage < lastLine,
                    modifier = Modifier.weight(1f)
                ) { Text("Next Page") }
            }
        }

        // 2. Scripts Library
        SectionCard("Scripts Library") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("${scripts.size} scripts saved locally", color = TextMuted, fontSize = 12.sp)
                Button(onClick = {
                    editingScript = TeleprompterScript(UUID.randomUUID().toString(), "", "")
                }) { Text("+ New Script") }
            }
            Spacer(Modifier.height(8.dp))
            scripts.forEach { script ->
                val isSelected = script.id == activeScript?.id
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    FilterChip(
                        selected = isSelected,
                        onClick = {
                            selectedId = script.id
                            currentPage = 0
                        },
                        label = { Text(script.title.ifBlank { "Untitled" }, maxLines = 1) },
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { editingScript = script }) { Text("Edit") }
                    if (scripts.size > 1) {
                        TextButton(onClick = {
                            app.settingsStore.saveScripts(scripts.filterNot { it.id == script.id })
                        }) { Text("Del", color = DangerRed) }
                    }
                }
            }
        }

        // 3. Teleprompter Tuning
        SectionCard("Teleprompter Controls & Layout") {
            SliderRow("Auto-Scroll Speed (WPM)", settings.teleWpm, 50..260) { v ->
                app.settingsStore.update { it.copy(teleWpm = v) }
            }
            SliderRow("Font Size (px)", settings.teleFontSize, 18..42) { v ->
                app.settingsStore.update { it.copy(teleFontSize = v) }
            }
            SliderRow("Chars per Line", settings.teleCharsPerLine, 16..46) { v ->
                app.settingsStore.update { it.copy(teleCharsPerLine = v) }
            }
            SliderRow("Lines per Page", settings.teleLinesPerPage, 2..6) { v ->
                app.settingsStore.update { it.copy(teleLinesPerPage = v) }
            }
            SettingToggle("Turn pages with phone Volume Up / Down keys", settings.teleVolumeKeyTurn) { v ->
                app.settingsStore.update { it.copy(teleVolumeKeyTurn = v) }
            }
        }
    }

    editingScript?.let { draft ->
        var title by remember(draft.id) { mutableStateOf(draft.title) }
        var body by remember(draft.id) { mutableStateOf(draft.content) }
        AlertDialog(
            onDismissRequest = { editingScript = null },
            title = { Text("Edit Teleprompter Script") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = body,
                        onValueChange = { body = it },
                        label = { Text("Script text") },
                        minLines = 6,
                        maxLines = 12,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val updated = TeleprompterScript(draft.id, title.ifBlank { "Untitled" }, body)
                    val exists = scripts.any { it.id == draft.id }
                    val next = if (exists) scripts.map { if (it.id == draft.id) updated else it } else scripts + updated
                    app.settingsStore.saveScripts(next)
                    selectedId = updated.id
                    editingScript = null
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { editingScript = null }) { Text("Cancel") }
            }
        )
    }
}

private const val GLASSES_ROWS = 8
private const val GLASSES_CHARS = 36
/** First row of the firmware focus box (rows 3..5). */
private const val FOCUS_ROW = 3
/** Volume keys / Prev / Next move one focus box (3 lines). */
private const val PAGE_STEP = 3
