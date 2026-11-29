package com.openmemo.plugins.news

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Newspaper
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.bluetooth.ConnectionState
import com.openmemo.glasses.plugins.OpenMemoPlugin
import com.openmemo.glasses.ui.GroupCard
import com.openmemo.glasses.ui.RowDivider
import com.openmemo.glasses.ui.SectionLabel
import com.openmemo.glasses.ui.SwitchRow
import com.openmemo.glasses.ui.TextMuted
import com.openmemo.glasses.ui.TextPrimary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch

/** Your own news on the glasses dashboard: pick RSS sources (AI, tech, finance, Bluesky) or add any feed. */
object NewsPlugin : OpenMemoPlugin {
    override val title = "News"
    override val subtitle = "Choose the headlines on your glasses dashboard"
    override val icon = Icons.Default.Newspaper

    lateinit var feed: NewsFeed
        private set
    private lateinit var app: OpenMemoApp
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun start(app: OpenMemoApp) {
        this.app = app
        feed = NewsFeed(app)
        // Fresh headlines on every connect. The card shows 3, so the next 3 rotate in every 10 minutes
        // and the feeds are downloaded again every 30.
        scope.launch {
            app.transport.status.distinctUntilChangedBy { it.state }.collect { status ->
                if (status.state == ConnectionState.CONNECTED) refreshAndSend()
            }
        }
        scope.launch {
            var tick = 0
            while (true) {
                delay(ROTATE_MS)
                tick++
                if (app.transport.status.value.state != ConnectionState.CONNECTED) continue
                if (tick % (REFRESH_MS / ROTATE_MS).toInt() == 0) refreshAndSend() else sendNextPage()
            }
        }
    }

    private var page = 0

    private suspend fun refreshAndSend() {
        feed.refresh()
        page = 0
        sendPage()
    }

    private suspend fun sendNextPage() {
        page++
        sendPage()
    }

    private suspend fun sendPage() {
        val headlines = feed.state.value.headlines
        if (headlines.isEmpty() || app.transport.status.value.state != ConnectionState.CONNECTED) return
        val pages = (headlines.size + NewsOnGlasses.MAX_ITEMS - 1) / NewsOnGlasses.MAX_ITEMS
        val from = (page % pages) * NewsOnGlasses.MAX_ITEMS
        NewsOnGlasses.send(app, headlines.drop(from).take(NewsOnGlasses.MAX_ITEMS))
    }

    @Composable
    override fun Screen(app: OpenMemoApp) {
        val state by feed.state.collectAsState()
        val ui = rememberCoroutineScope()
        var busy by remember { mutableStateOf(false) }
        Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(state.status.ifEmpty { "${state.enabledSources.size} sources on" }, color = TextMuted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Button(enabled = !busy, onClick = {
                    busy = true
                    ui.launch(Dispatchers.IO) { refreshAndSend(); busy = false }
                }) { Text(if (busy) "Updating…" else "Update glasses") }
            }
            if (state.headlines.isNotEmpty()) {
                SectionLabel("Headlines (3 at a time on the glasses, changing every 10 min)")
                GroupCard {
                    state.headlines.forEachIndexed { i, item ->
                        if (i > 0) RowDivider()
                        Column(Modifier.padding(vertical = 6.dp)) {
                            Text(item.title, color = TextPrimary, fontSize = 13.sp)
                            Text(item.source, color = TextMuted, fontSize = 11.sp)
                        }
                    }
                }
            }
            NewsCategory.entries.forEach { category ->
                val sources = state.allSources.filter { it.category == category }
                if (sources.isEmpty()) return@forEach
                SectionLabel(category.label)
                GroupCard {
                    sources.forEachIndexed { i, source ->
                        if (i > 0) RowDivider()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                SwitchRow(source.name, source.id in state.enabledIds) { feed.setEnabled(source.id, it) }
                            }
                            if (category == NewsCategory.CUSTOM) {
                                IconButton(onClick = { feed.removeCustom(source.id) }) { Icon(Icons.Default.Delete, "Remove", tint = TextMuted) }
                            }
                        }
                    }
                }
            }
            AddFeed()
            Spacer(Modifier.height(16.dp))
        }
    }

    @Composable
    private fun AddFeed() {
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("") }
        SectionLabel("Add a feed")
        GroupCard {
            OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(url, { url = it.trim() }, singleLine = true, label = { Text("RSS address (https://…)") }, modifier = Modifier.fillMaxWidth())
            Text("Any RSS or Atom feed works. For a Bluesky account use https://bsky.app/profile/<handle>/rss. " +
                "X (Twitter) has no free feed.", color = TextMuted, fontSize = 11.sp, modifier = Modifier.padding(vertical = 6.dp))
            Row {
                Spacer(Modifier.weight(1f))
                Button(enabled = url.startsWith("https://") || url.startsWith("http://"), onClick = {
                    feed.addCustom(name, url); name = ""; url = ""
                }) { Text("Add") }
            }
        }
    }

    private const val REFRESH_MS = 30 * 60 * 1000L
    private const val ROTATE_MS = 10 * 60 * 1000L
}
