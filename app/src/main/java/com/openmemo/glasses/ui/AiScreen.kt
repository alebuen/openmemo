package com.openmemo.glasses.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.ai.InboxItem
import com.openmemo.glasses.ai.InboxKind
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Conversation history with the AI service. Questions are asked from the glasses, not here. */
@Composable
fun AiScreen(app: OpenMemoApp) {
    val items by app.aiInbox.items.collectAsState()
    val link by app.aiClient.status.collectAsState()
    val listState = rememberLazyListState()
    LaunchedEffect(items.size) { if (items.isNotEmpty()) listState.animateScrollToItem(items.lastIndex) }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("AI") {
            AiLinkChip(link.state)
            IconButton(onClick = { app.aiInbox.clear() }) { Icon(Icons.Default.DeleteSweep, "Clear history", tint = TextMuted) }
        }
        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(
                    "Long-press your glasses temple and speak.\nQuestions and answers appear here.",
                    color = TextMuted, fontSize = 14.sp
                )
            }
            return
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(items, key = { it.id }) { item ->
                when (item.kind) {
                    InboxKind.USER -> UserBubble(app, item)
                    InboxKind.REPLY -> ReplyBubble(app, item, items)
                    InboxKind.FAILED -> Bubble(alignEnd = false, color = DangerRed.copy(alpha = 0.15f)) {
                        Text("Failed: ${item.text}", color = DangerRed, fontSize = 14.sp)
                    }
                }
            }
            item { Spacer(Modifier.padding(6.dp)) }
        }
    }
}

@Composable
private fun UserBubble(app: OpenMemoApp, item: InboxItem) {
    Bubble(alignEnd = true, color = HudGreenDim.copy(alpha = 0.35f)) {
        Text(item.text, color = TextPrimary, fontSize = 14.sp)
        Text(timeOf(item.timeMs), color = TextMuted, fontSize = 11.sp)
    }
    if (!item.pending) {
        item.progress?.let { Text(it, color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(start = 6.dp)) }
        return
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(item.id) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    Bubble(alignEnd = false, color = SurfaceCard) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f, fill = false)) {
                Text("Thinking… ${formatElapsed(now - item.timeMs)}", color = TextPrimary, fontWeight = FontWeight.SemiBold)
                item.progress?.let { Text(it, color = TextMuted, fontSize = 12.sp) }
            }
            item.requestId?.let { id -> TextButton(onClick = { app.assistant.cancel(id) }) { Text("Cancel") } }
        }
    }
}

@Composable
private fun ReplyBubble(app: OpenMemoApp, item: InboxItem, all: List<InboxItem>) {
    val request = item.requestId?.let { id -> all.firstOrNull { it.kind == InboxKind.USER && it.requestId == id } }
    Bubble(alignEnd = false, color = SurfaceCard) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (item.proactive) StatusChip("Proactive", WarnAmber)
            if (item.audioUrl != null) StatusChip("Voice", TextMuted)
            if (item.text.isNotBlank()) StatusChip("Text", TextMuted)
            request?.let { Text("after ${(item.timeMs - it.timeMs) / 1000}s", color = TextMuted, fontSize = 11.sp) }
        }
        Spacer(Modifier.padding(3.dp))
        item.title?.let { Text(it, color = TextPrimary, fontWeight = FontWeight.SemiBold) }
        if (item.text.isNotBlank()) Text(item.text, color = TextPrimary, fontSize = 14.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(timeOf(item.timeMs), color = TextMuted, fontSize = 11.sp, modifier = Modifier.weight(1f, fill = false))
            item.audioUrl?.let { url -> TextButton(onClick = { app.assistant.replay(url) }) { Text("Replay") } }
        }
    }
}

@Composable
private fun Bubble(alignEnd: Boolean, color: Color, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = if (alignEnd) Alignment.CenterEnd else Alignment.CenterStart) {
        Column(
            Modifier
                .widthIn(max = 320.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(color)
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) { content() }
    }
}

private fun timeOf(ms: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
