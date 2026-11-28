package com.openmemo.glasses.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.provider.Settings
import android.util.Log
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.miniapps.CustomMiniApp
import com.openmemo.glasses.miniapps.WebMiniAppBridge
import com.openmemo.glasses.protocol.DataPackage
import com.openmemo.glasses.protocol.TlvField
import com.openmemo.glasses.protocol.TlvType
import kotlinx.coroutines.launch
import java.util.UUID


@SuppressLint("SetJavaScriptEnabled")
@Composable
fun CustomMiniAppsSection(app: OpenMemoApp) {
    val miniApps by app.miniAppRepo.miniApps.collectAsState()
    val scope = rememberCoroutineScope()
    var activeApp by remember { mutableStateOf<CustomMiniApp?>(null) }
    var creatingApp by remember { mutableStateOf<CustomMiniApp?>(null) }
    var pageIdx by remember { mutableIntStateOf(0) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionCard("Mini-App Studio (Drop-in HTML/JS or Page Apps)") {
            Text(
                "Add any custom app easily! HTML/JS apps can call window.MemoGlasses.showText(text, title), sendNotification(title, body), or sendRawJsonPacket(svc, cmd, json).",
                color = TextMuted,
                fontSize = 12.sp
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    creatingApp = CustomMiniApp(
                        id = UUID.randomUUID().toString(),
                        name = "My Custom App",
                        description = "HTML/JS app with glasses bridge",
                        kind = "html_js",
                        payload = "<html><body style='background:#111;color:#0f8;padding:16px'><h3>Hello!</h3><button onclick=\"MemoGlasses.showText('Hi from my app!','Custom')\">Push to Glasses</button></body></html>"
                    )
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("+ Create New Mini-App") }

            Spacer(Modifier.height(8.dp))
            miniApps.forEach { m ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(m.name, color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text("${m.kind} · ${m.description}", color = TextMuted, fontSize = 11.sp)
                    }
                    Row {
                        TextButton(onClick = { creatingApp = m }) { Text("Edit") }
                        Button(onClick = { activeApp = m; pageIdx = 0 }) { Text("Open") }
                    }
                }
            }
        }

        activeApp?.let { running ->
            SectionCard("Running: ${running.name}") {
                if (running.kind == "html_js") {
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                addJavascriptInterface(WebMiniAppBridge(app.transport), "MemoGlasses")
                                loadDataWithBaseURL(null, running.payload, "text/html", "UTF-8", null)
                            }
                        },
                        update = { wv ->
                            wv.loadDataWithBaseURL(null, running.payload, "text/html", "UTF-8", null)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(260.dp)
                    )
                } else {
                    val pages = running.payload.split("---").map { it.trim() }.filter { it.isNotEmpty() }
                    val cur = pages.getOrElse(pageIdx.coerceIn(0, (pages.size - 1).coerceAtLeast(0))) { "" }
                    Text(cur, color = HudGreen, fontSize = 14.sp)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { pageIdx = (pageIdx - 1).coerceAtLeast(0) }) { Text("Prev") }
                        Button(onClick = {
                            scope.launch { app.transport.showTextOnGlasses(cur, running.name, false) }
                        }) { Text("Push to Glasses") }
                        OutlinedButton(onClick = { pageIdx = (pageIdx + 1).coerceAtMost((pages.size - 1).coerceAtLeast(0)) }) { Text("Next") }
                    }
                }
            }
        }
    }

    creatingApp?.let { draft ->
        var name by remember(draft.id) { mutableStateOf(draft.name) }
        var kind by remember(draft.id) { mutableStateOf(draft.kind) }
        var payload by remember(draft.id) { mutableStateOf(draft.payload) }
        AlertDialog(
            onDismissRequest = { creatingApp = null },
            title = { Text("Mini-App Editor") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("App Name") }, singleLine = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("html_js", "json_pages").forEach { k ->
                            FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(k) })
                        }
                    }
                    OutlinedTextField(
                        value = payload,
                        onValueChange = { payload = it },
                        label = { Text(if (kind == "html_js") "HTML / JS Code" else "Pages separated by ---") },
                        minLines = 6,
                        maxLines = 12
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val updated = draft.copy(name = name.ifBlank { "Custom App" }, kind = kind, payload = payload)
                    val exists = miniApps.any { it.id == draft.id }
                    val next = if (exists) miniApps.map { if (it.id == draft.id) updated else it } else miniApps + updated
                    app.miniAppRepo.saveMiniApps(next)
                    activeApp = updated
                    creatingApp = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { creatingApp = null }) { Text("Cancel") } }
        )
    }
}

@Composable
fun ProtocolLabSubTab(app: OpenMemoApp) {
    val logs by app.transport.packetLogs.collectAsState()
    var svcHex by remember { mutableStateOf("01") }
    var cmdHex by remember { mutableStateOf("01") }
    var tlvType by remember { mutableStateOf(TlvType.JSON) }
    var payloadText by remember { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionCard("Raw TLV Packet Sender (Full Hardware Freedom)") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = svcHex,
                    onValueChange = { svcHex = it },
                    label = { Text("svc (hex)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = cmdHex,
                    onValueChange = { cmdHex = it },
                    label = { Text("cmd (hex)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(TlvType.JSON, TlvType.STRING, TlvType.INT8, TlvType.BYTES).forEach { t ->
                    FilterChip(
                        selected = tlvType == t,
                        onClick = { tlvType = t },
                        label = { Text(t.name, fontSize = 11.sp) }
                    )
                }
            }
            OutlinedTextField(
                value = payloadText,
                onValueChange = { payloadText = it },
                label = { Text("TLV Payload (leave empty for no TLV)") },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        val svc = svcHex.trim().toIntOrNull(16) ?: 1
                        val cmd = cmdHex.trim().toIntOrNull(16) ?: 1
                        val tlvs = if (payloadText.isBlank()) {
                            emptyList()
                        } else {
                            when (tlvType) {
                                TlvType.JSON -> listOf(TlvField.json(payloadText))
                                TlvType.STRING -> listOf(TlvField.string(payloadText))
                                TlvType.INT8 -> listOf(TlvField.int8(payloadText.trim().toIntOrNull() ?: 0))
                                TlvType.BYTES -> {
                                    val bytes = payloadText.trim().split(Regex("\\s+"))
                                        .mapNotNull { it.toIntOrNull(16)?.toByte() }.toByteArray()
                                    listOf(TlvField.bytes(bytes))
                                }
                                else -> listOf(TlvField.string(payloadText))
                            }
                        }
                        app.transport.sendNoWait(DataPackage(svc, cmd, tlvs))
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Send Raw Packet") }
                OutlinedButton(onClick = { app.transport.clearLogs() }) { Text("Clear Log") }
            }
        }

        SectionCard("Live RX / TX Packet Monitor (${logs.size})") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                logs.asReversed().take(50).forEach { entry ->
                    val color = when (entry.direction) {
                        "TX" -> HudGreen
                        "RX" -> Color(0xFF40C4FF)
                        else -> TextMuted
                    }
                    Text(
                        text = "[${entry.timestamp}] ${entry.direction}: ${entry.summary}",
                        color = color,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp
                    )
                    if (entry.hex.isNotBlank()) {
                        Text(
                            text = "  ${entry.hex}",
                            color = TextMuted,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp
                        )
                    }
                }
            }
        }
    }
}

