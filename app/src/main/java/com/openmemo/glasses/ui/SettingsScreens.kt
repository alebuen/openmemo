package com.openmemo.glasses.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.ViewQuilt
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.data.SpeechProvider
import com.openmemo.glasses.bluetooth.ConnectionState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.AlertDialog
import com.openmemo.glasses.transcription.ModelState
import com.openmemo.glasses.data.TranscriptionEngine
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalUriHandler
import com.openmemo.glasses.data.CommandMatcher
import com.openmemo.glasses.ai.CommandModelState
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import com.openmemo.glasses.data.AppTab
import androidx.compose.runtime.key
import com.openmemo.glasses.data.LongPressAction
import com.openmemo.glasses.data.AiBrain
import com.openmemo.glasses.service.PhoneAssistant
import androidx.compose.ui.platform.LocalContext
import com.openmemo.glasses.protocol.DataPackage
import com.openmemo.glasses.protocol.MemoProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class SettingsPage(val title: String) {
    HOME("Settings"),
    ABOUT_ME("About me"),
    STORAGE("Storage"),
    GLASSES("Glasses"),
    AI_SERVICE("AI service"),
    RECORDINGS("Recordings"),
    WHISPER_MODELS("Transcription models"),
    NOTIFICATIONS("Notifications"),
    APP_LAYOUT("App layout"),
    ADVANCED("Advanced")
}

@Composable
fun SettingsPageScreen(app: OpenMemoApp, page: SettingsPage, onOpen: (SettingsPage) -> Unit, onBack: () -> Unit) {
    if (page == SettingsPage.NOTIFICATIONS) {
        // The notifications screen has its own scrolling layout.
        Column(Modifier.fillMaxSize()) {
            ScreenHeader(page.title, onBack)
            NotificationsScreen(app)
        }
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader(page.title, onBack)
        Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when (page) {
                SettingsPage.HOME -> SettingsHome(onOpen)
                SettingsPage.ABOUT_ME -> AboutMeSettings(app)
                SettingsPage.STORAGE -> StorageSettings(app)
                SettingsPage.GLASSES -> GlassesSettings(app)
                SettingsPage.AI_SERVICE -> AiServiceSettings(app)
                SettingsPage.RECORDINGS -> RecordingSettings(app, onOpen)
                SettingsPage.WHISPER_MODELS -> WhisperModelsScreen(app)
                SettingsPage.APP_LAYOUT -> AppLayoutSettings(app)
                SettingsPage.ADVANCED -> AdvancedSettings(app)
                SettingsPage.NOTIFICATIONS -> Unit
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun SettingsHome(onOpen: (SettingsPage) -> Unit) {
    GroupCard {
        NavRow("Glasses", "Shortcuts panel, temple button, display", Icons.Default.Visibility) { onOpen(SettingsPage.GLASSES) }
        RowDivider()
        NavRow("About me", "Who you are, work, family, people, places", Icons.Default.Person) { onOpen(SettingsPage.ABOUT_ME) }
        RowDivider()
        NavRow("Storage", "Google Drive backup", Icons.Default.Cloud) { onOpen(SettingsPage.STORAGE) }
        RowDivider()
        RowDivider()
        NavRow("AI service", "Server address, key, voice", Icons.Default.AutoAwesome) { onOpen(SettingsPage.AI_SERVICE) }
        RowDivider()
        NavRow("Recordings", "Microphone, uploads", Icons.Default.FiberManualRecord) { onOpen(SettingsPage.RECORDINGS) }
        RowDivider()
        NavRow("Notifications", "Which apps reach the glasses", Icons.Default.Notifications) { onOpen(SettingsPage.NOTIFICATIONS) }
        RowDivider()
        NavRow("App layout", "Tabs, order, start page", Icons.Default.ViewQuilt) { onOpen(SettingsPage.APP_LAYOUT) }
        RowDivider()
        NavRow("Advanced", "Accented letters, packet log, protocol lab", Icons.Default.Build) { onOpen(SettingsPage.ADVANCED) }
    }
}

/** Sends a setting to the glasses and reports whether the glasses acknowledged it. */
private class GlassesApply(private val app: OpenMemoApp, private val scope: CoroutineScope) {
    var result by mutableStateOf<String?>(null)

    fun send(pkg: DataPackage) {
        scope.launch {
            result = "Sending…"
            val ack = app.transport.sendAckTracked(pkg, waitAck = true, timeoutMs = 3000L)
            result = settingReply(ack)
        }
    }
}

@Composable
private fun rememberGlassesApply(app: OpenMemoApp): GlassesApply {
    val scope = rememberCoroutineScope()
    return remember { GlassesApply(app, scope) }
}

@Composable
private fun ApplyResult(apply: GlassesApply) {
    val text = apply.result ?: return
    val color = when {
        text.startsWith("Acknowledged") -> Accent
        text == "Sending…" -> TextMuted
        else -> WarnAmber
    }
    Text(text, color = color, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
}

private data class KnownDevice(val mac: String, val name: String, val connected: Boolean)

/** Second device for audio (e.g. a laptop) next to the phone, and the devices the glasses remember. */
@Composable
private fun SecondDeviceSettings(app: OpenMemoApp) {
    val link by app.transport.status.collectAsState()
    val scope = rememberCoroutineScope()
    var allowed by remember { mutableStateOf<Boolean?>(null) }
    var devices by remember { mutableStateOf<List<KnownDevice>>(emptyList()) }
    var forget by remember { mutableStateOf<KnownDevice?>(null) }
    suspend fun reload() {
        allowed = app.transport.sendAckTracked(MemoProtocol.querySecondDeviceAllowed())?.bodyFields?.firstOrNull()?.asUint8()?.let { it == 1 }
        val json = app.transport.sendAckTracked(MemoProtocol.queryPairedDevices())?.bodyFields?.firstOrNull()?.asUtf8()
        devices = json?.let { org.json.JSONArray(it) }?.let { arr ->
            (0 until arr.length()).map { i -> arr.getJSONObject(i).let { KnownDevice(it.getString("mac"), it.optString("n"), it.optInt("sta") == 1) } }
        }.orEmpty()
    }
    LaunchedEffect(link.state) { if (link.state == ConnectionState.CONNECTED) reload() }
    if (link.state != ConnectionState.CONNECTED) return
    SectionLabel("Second device")
    GroupCard {
        SwitchRow(
            "Allow a second device for audio", allowed == true, enabled = allowed != null,
            subtitle = "Pair a laptop or tablet too: it uses the glasses' speakers and mic while this phone keeps the display"
        ) { on -> scope.launch { app.transport.sendAckTracked(MemoProtocol.setSecondDeviceAllowed(on)); reload() } }
        if (allowed == true) {
            RowDivider()
            // Verified: the glasses become discoverable right after second-device mode is switched on,
            // so re-sending off -> on opens pairing mode (a button press on the glasses does not).
            SettingRow("Pair a new device", "Makes the glasses visible for about a minute") {
                TextButton(onClick = {
                    scope.launch {
                        app.transport.sendAckTracked(MemoProtocol.setSecondDeviceAllowed(false))
                        delay(2_000L)
                        app.transport.sendAckTracked(MemoProtocol.setSecondDeviceAllowed(true))
                        reload()
                    }
                }) { Text("Start pairing", color = Accent) }
            }
        }
        devices.forEach { d ->
            RowDivider()
            SettingRow(d.name.ifBlank { d.mac }, (if (d.connected) "Connected · " else "Not connected · ") + d.mac, onClick = { forget = d }) {
                Text("Forget", color = DangerRed, fontSize = 13.sp)
            }
        }
    }
    Text(
        "To add the second device: open its Bluetooth settings, tap Start pairing here, then connect to MemoMind One when it appears. This phone stays connected.",
        color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 6.dp)
    )
    forget?.let { d ->
        AlertDialog(
            onDismissRequest = { forget = null },
            title = { Text("Forget ${d.name.ifBlank { d.mac }}?") },
            text = { Text("The glasses forget this device; it has to be paired again to connect.") },
            confirmButton = { TextButton(onClick = {
                forget = null
                scope.launch { app.transport.sendAckTracked(MemoProtocol.forgetPairedDevice(d.mac)); reload() }
            }) { Text("Forget", color = DangerRed) } },
            dismissButton = { TextButton(onClick = { forget = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun PairingSettings(app: OpenMemoApp) {
    val s by app.settingsStore.settings.collectAsState()
    var confirm by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    val context = androidx.compose.ui.platform.LocalContext.current
    SectionLabel("Pairing")
    GroupCard {
        SettingRow(
            if (s.lastDeviceAddress.isEmpty()) "No glasses paired" else s.lastDeviceName,
            if (s.lastDeviceAddress.isEmpty()) "Pair in Android Bluetooth settings, then Connect on Home" else s.lastDeviceAddress
        ) {}
        if (s.lastDeviceAddress.isNotEmpty()) {
            RowDivider()
            SettingRow("Unpair glasses", "Use the glasses with another phone, or pair them again", onClick = { confirm = true }) {}
        }
        RowDivider()
        SettingRow("Bluetooth settings", "Pair new glasses", onClick = {
            context.startActivity(android.content.Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
        }) {}
        if (result.isNotEmpty()) Text(result, color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
    }
    SecondDeviceSettings(app)
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Unpair glasses?") },
        text = { Text("OpenMemo disconnects and this phone forgets the glasses. Then pair them with the other phone " +
            "from its Bluetooth settings (put the glasses in pairing mode if they don't show up).") },
        confirmButton = { TextButton(onClick = {
            confirm = false
            result = if (app.transport.forgetGlasses()) "Unpaired. The glasses can now pair with another phone."
            else "Disconnected, but Android didn't remove the pairing. Remove MemoMind One in Bluetooth settings."
        }) { Text("Unpair", color = DangerRed) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
    )
}

@Composable
private fun GlassesSettings(app: OpenMemoApp) {
    val s by app.settingsStore.settings.collectAsState()
    val link by app.transport.status.collectAsState()
    val displayApply = rememberGlassesApply(app)

    PairingSettings(app)
    key(link.state, link.deviceAddress) {
        QuickMenuSettings(app, link)
        DashboardSettings(app, link.state == ConnectionState.CONNECTED, s.dashboardDraft)
    }

    SectionLabel("Temple button")
    GroupCard {
        ChoiceRow("Long press", LongPressAction.entries, s.longPressAction, label = { it.label }) { v ->
            app.settingsStore.update { it.copy(longPressAction = v) }
        }
        RowDivider()
        val context = LocalContext.current
        NavRow(
            "Let OpenMemo open the phone assistant",
            if (PhoneAssistant.canLaunchFromBackground(context)) "Allowed" else "Optional, only used if Gemini does not open"
        ) {
            runCatching {
                context.startActivity(
                    android.content.Intent(
                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:" + context.packageName)
                    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
        RowDivider()
        SettingRow("Test Gemini", "Does what a long press does: opens Gemini listening, like holding an earbud button") {
            OutlinedButton(onClick = { app.assistant.openPhoneAssistant() }) { Text("Test") }
        }
        Text(
            "The glasses firmware has no per-gesture setting (single/double click); long press is handled by OpenMemo.",
            color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 10.dp)
        )
    }

    val soundScope = rememberCoroutineScope()
    SectionLabel("Sound")
    GroupCard {
        androidx.compose.runtime.LaunchedEffect(link.state) {
            if (link.state == ConnectionState.CONNECTED && link.eqMode == null) app.transport.sendNoWait(MemoProtocol.queryDeviceStatus())
        }
        ChoiceRow("Sound mode", listOf(0, 1), link.eqMode ?: -1,
            label = { when (it) { 0 -> "Harman (mode 0)"; 1 -> "Quiet (mode 1)"; -1 -> "Unknown"; else -> "Mode $it" } },
            subtitle = "Which mode is which is my best guess: switch with music on and listen",
            enabled = link.state == ConnectionState.CONNECTED) { v ->
            displayApply.send(MemoProtocol.switchEqualizerMode(v))
            soundScope.launch {
                kotlinx.coroutines.delay(1_500L)
                app.transport.sendNoWait(MemoProtocol.queryDeviceStatus()) // shows what the glasses really took
            }
        }
    }

    SectionLabel("Display")
    GroupCard {
        SwitchRow("Wake on head-up", s.headUpWake) { v ->
            app.settingsStore.update { it.copy(headUpWake = v) }
            displayApply.send(MemoProtocol.setHeadUpWake(v))
        }
        RowDivider()
        SwitchRow("Wear detection", s.wearDetection) { v ->
            app.settingsStore.update { it.copy(wearDetection = v) }
            displayApply.send(MemoProtocol.setWearDetection(v))
        }
        RowDivider()
        ChoiceRow("Clock style", listOf(1, 2, 3), s.dashboardTimeStyle, label = { listOf("Minimal", "Standard", "Detailed")[it - 1] }) { v ->
            app.settingsStore.update { it.copy(dashboardTimeStyle = v) }
            displayApply.send(MemoProtocol.setDashboardTimeStyle(v))
        }
        RowDivider()
        DisplaySliders(app)
        ApplyResult(displayApply)
    }

    SectionLabel("Other")
    GroupCard {
        SwitchRow("Glasses wake word", s.kwsWakeup) { v ->
            app.settingsStore.update { it.copy(kwsWakeup = v) }
            displayApply.send(MemoProtocol.setKwsWakeupEnabled(v))
        }
        RowDivider()
        SwitchRow("Sync phone calendar on connect", s.calendarSyncEnabled) { v ->
            app.settingsStore.update { it.copy(calendarSyncEnabled = v) }
        }
    }
}

@Composable
private fun DisplaySliders(app: OpenMemoApp) {
    val s by app.settingsStore.settings.collectAsState()
    val scope = rememberCoroutineScope()
    val control = remember { DeviceDisplayControl(app, scope) }
    Text("Changes apply on the glasses as you move the slider.", color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
    SwitchRow("Auto brightness", s.autoBrightness) { v ->
        app.settingsStore.update { it.copy(autoBrightness = v) }
        control.send(MemoProtocol.setAutoBrightness(v))
    }
    if (!s.autoBrightness) {
        SliderRow("Brightness", s.deviceBrightness, 1..10) { v ->
            app.settingsStore.update { it.copy(deviceBrightness = v) }
            control.send(MemoProtocol.setDeviceBrightness(v))
        }
    }
    SliderRow("Image height", s.screenHeight, 0..8) { v ->
        app.settingsStore.update { it.copy(screenHeight = v) }
        control.send(MemoProtocol.setScreenHeight(v))
    }
    SliderRow("Image distance (${"%.1f".format(1 + 0.5 * s.screenDistance)} m)", s.screenDistance, 0..8) { v ->
        app.settingsStore.update { it.copy(screenDistance = v) }
        control.send(MemoProtocol.setScreenDistance(v))
    }
    ChoiceRow("Screen stays on", listOf(5, 10, 15, 20), s.screenOnTimeSec, label = { "$it s" }) { v ->
        app.settingsStore.update { it.copy(screenOnTimeSec = v) }
        control.send(MemoProtocol.setScreenOnTime(v))
    }
}

@Composable
private fun AiServiceSettings(app: OpenMemoApp) {
    val s by app.settingsStore.settings.collectAsState()
    val link by app.aiClient.status.collectAsState()
    var url by remember { mutableStateOf(s.aiServiceUrl) }
    var key by remember { mutableStateOf("") }
    val hasKey = remember(link) { app.secretStore.aiApiKey.isNotEmpty() }

    SectionLabel("Assistant")
    GroupCard {
        ChoiceRow("Who answers", AiBrain.entries, s.aiBrain, label = { it.label }) { v ->
            app.settingsStore.update { it.copy(aiBrain = v) }
        }
        if (s.aiBrain != AiBrain.SERVICE) InAppAiSettings(app, s.aiBrain)
        Text(
            "Claude and Gemini answer straight from the phone with your own API key. To command the phone " +
                "(send a WhatsApp, call, timers) say \"Gemini\" after the long press, or set the long press to Phone assistant in Settings → Glasses.",
            color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 10.dp)
        )
    }

    SectionLabel("My AI service (optional)")
    GroupCard {
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = url, onValueChange = { url = it.trim() }, singleLine = true,
            label = { Text("Server address (wss://…/openmemo/v1)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = key, onValueChange = { key = it }, singleLine = true,
            label = { Text(if (hasKey) "API key (saved, type to replace)" else "API key") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )
        // Encrypted (wss) only; plain ws is accepted just for a server on this phone.
        val urlValid = url.isEmpty() || url.startsWith("wss://") || url.startsWith("ws://127.0.0.1") || url.startsWith("ws://localhost")
        if (!urlValid) Text("Address must start with wss://", color = DangerRed, fontSize = 12.sp)
        Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            AiLinkChip(link.state)
            Spacer(Modifier.weight(1f))
            Button(enabled = urlValid, onClick = {
                app.settingsStore.update { it.copy(aiServiceUrl = url) }
                if (key.isNotBlank()) app.secretStore.aiApiKey = key
                key = ""
                app.aiClient.restart()
            }) { Text("Save & connect") }
        }
        if (link.detail.isNotBlank()) Text(link.detail, color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
    }

    SectionLabel("Replies")
    GroupCard {
        ChoiceRow("Speech language", listOf("auto", "es-MX", "en-US"), s.aiLanguage,
            label = { when (it) { "auto" -> "Spanish + English"; "es-MX" -> "Spanish (Mexico)"; else -> "English" } },
            subtitle = "Spanish + English works best with a cloud speech-to-text provider; the phone's free recognizer switches languages only where it supports it") { v ->
            app.settingsStore.update { it.copy(aiLanguage = v) }
        }
        RowDivider()
        SwitchRow("Read in-app AI answers aloud", s.aiSpeakReplies) { v -> app.settingsStore.update { it.copy(aiSpeakReplies = v) } }
        RowDivider()
        SwitchRow("Call notes", s.callNotes,
            subtitle = "Summarize recorded phone calls and show on the lens what is pending with a person when they call") { v ->
            app.settingsStore.update { it.copy(callNotes = v) }
        }
        RowDivider()
        ChoiceRow("Notes on the glasses' call screen", listOf(0, 1, 3, 2), s.callScreenMode,
            label = { when (it) { 0 -> "As text"; 1 -> "As lines"; 3 -> "As plain text over the call"; else -> "Off" } },
            subtitle = "WhatsApp and other app calls always get the plain text too, until you hang up") { v ->
            app.settingsStore.update { it.copy(callScreenMode = v) }
        }
        RowDivider()
        SwitchRow("Keep listening after each answer", s.aiConversation,
            subtitle = "A conversation without pressing again. It ends when you stay quiet, long-press, or say \"gracias\".") { v ->
            app.settingsStore.update { it.copy(aiConversation = v) }
        }
        RowDivider()
        SwitchRow("Let the in-app AI read recent notifications", s.aiSeesNotifications,
            subtitle = "For \"what did she write?\" and drafted replies. Their text is sent to Claude or Gemini with your question.") { v ->
            app.settingsStore.update { it.copy(aiSeesNotifications = v) }
        }
        RowDivider()
        SwitchRow("Play voice replies in glasses", s.aiPlayVoice) { v -> app.settingsStore.update { it.copy(aiPlayVoice = v) } }
        RowDivider()
        SwitchRow("Show text replies on glasses", s.aiShowText) { v -> app.settingsStore.update { it.copy(aiShowText = v) } }
        RowDivider()
        SwitchRow("\"Working on it\" chime", s.aiWorkingChime) { v -> app.settingsStore.update { it.copy(aiWorkingChime = v) } }
        RowDivider()
        SwitchRow("Allow proactive messages", s.aiAllowProactive) { v -> app.settingsStore.update { it.copy(aiAllowProactive = v) } }
    }
    SectionLabel("Speech to text")
    SpeechProviderSettings(app)
    SectionLabel("Voice commands")
    CommandMatcherSettings(app)
}

/** Model and API key of the in-app AI ([brain] is CLAUDE or GEMINI). The key is kept in SecretStore (Android Keystore). */
@Composable
private fun InAppAiSettings(app: OpenMemoApp, brain: AiBrain) {
    val s by app.settingsStore.settings.collectAsState()
    var savedTick by remember { mutableStateOf(0) }
    var key by remember(brain) { mutableStateOf("") }
    var model by remember(brain) { mutableStateOf(if (brain == AiBrain.CLAUDE) s.claudeModel else s.geminiModel) }
    val hasKey = remember(brain, savedTick) { app.secretStore.llmApiKey(brain).isNotEmpty() }
    RowDivider()
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = model, onValueChange = { model = it.trim() }, singleLine = true,
        label = { Text(if (brain == AiBrain.CLAUDE) "Claude model" else "Gemini model") },
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = key, onValueChange = { key = it }, singleLine = true,
        label = { Text(if (hasKey) "API key (saved, type to replace)" else "API key") },
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth()
    )
    Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (hasKey) "Key saved on this phone" else "No key yet", color = TextMuted, fontSize = 12.sp)
        Spacer(Modifier.weight(1f))
        Button(enabled = model.isNotBlank(), onClick = {
            app.settingsStore.update { if (brain == AiBrain.CLAUDE) it.copy(claudeModel = model) else it.copy(geminiModel = model) }
            if (key.isNotBlank()) app.secretStore.setLlmApiKey(brain, key)
            key = ""
            savedTick++
        }) { Text("Save") }
    }
}

/** OpenMemo doesn't ship EmbeddingGemma: Google requires each user to accept the Gemma terms and download it. */
@Composable
private fun GemmaModelInstructions() {
    val uri = LocalUriHandler.current
    Column(Modifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Get the model (one time, about 180 MB)", color = TextPrimary, fontSize = 13.sp)
        listOf(
            "1. Open the model page below and sign in to Hugging Face (free account).",
            "2. Accept Google's Gemma license on that page. Using the model means agreeing to the Gemma Terms of Use " +
                "and its Prohibited Use Policy.",
            "3. Under \"Files\", download embeddinggemma-300M_seq256_mixed-precision.tflite and sentencepiece.model.",
            "4. Come back here, tap Import model files and pick both files."
        ).forEach { Text(it, color = TextMuted, fontSize = 12.sp) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { uri.openUri(GEMMA_MODEL_URL) }) { Text("Model page") }
            TextButton(onClick = { uri.openUri(GEMMA_TERMS_URL) }) { Text("Gemma terms") }
        }
    }
}

private const val GEMMA_MODEL_URL = "https://huggingface.co/litert-community/embeddinggemma-300m"
private const val GEMMA_TERMS_URL = "https://ai.google.dev/gemma/terms"

@Composable
private fun CommandMatcherSettings(app: OpenMemoApp) {
    val s by app.settingsStore.settings.collectAsState()
    val scope = rememberCoroutineScope()
    val classifier = app.commandClassifier
    val model by classifier.status.collectAsState()
    val installed = model.state != CommandModelState.NOT_INSTALLED
    var status by remember { mutableStateOf("") }
    var testText by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            val imported = runCatching { classifier.import(uris) }
            status = imported.fold({ "Imported: ${it.joinToString()}" }, { "Import failed: ${it.message}" })
        }
    }
    GroupCard {
        ChoiceRow("Understand commands with", CommandMatcher.entries, s.commandMatcher, label = { it.label }) { v ->
            app.settingsStore.update { it.copy(commandMatcher = v) }
            if (v == CommandMatcher.GEMMA && classifier.isInstalled()) classifier.warmUpInBackground()
        }
        if (s.commandMatcher == CommandMatcher.GEMMA) {
            val (line, color) = when (model.state) {
                CommandModelState.NOT_INSTALLED -> "Off: the model isn't installed. Only the exact phrases work." to WarnAmber
                CommandModelState.LOADING -> "Loading the model…" to TextMuted
                CommandModelState.READY -> "On: the model decides between a command and the AI." to Accent
                CommandModelState.FAILED -> "Off: the model failed (${model.error}). Only the exact phrases work." to DangerRed
            }
            Text(line, color = color, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
            if (!installed) GemmaModelInstructions()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { picker.launch(arrayOf("*/*")) }) { Text("Import model files") }
            }
            if (installed) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = testText, onValueChange = { testText = it }, singleLine = true,
                    label = { Text("Try a sentence") }, modifier = Modifier.fillMaxWidth()
                )
                Row(Modifier.padding(vertical = 8.dp)) {
                    Spacer(Modifier.weight(1f))
                    Button(enabled = testText.isNotBlank(), onClick = {
                        scope.launch(Dispatchers.IO) {
                            status = runCatching { app.commandClassifier.classify(testText) }
                                .fold({ "→ ${it ?: "no command (goes to the AI)"}" }, { "Model error: ${it.message}" })
                        }
                    }) { Text("Test") }
                }
            }
            if (status.isNotEmpty()) Text(status, color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
        }
    }
    SectionLabel("Actions")
    GroupCard {
        com.openmemo.glasses.ai.VoiceCommand.entries.forEachIndexed { i, command ->
            if (i > 0) RowDivider()
            SwitchRow(
                command.label, command !in s.disabledVoiceCommands,
                subtitle = command.phrases.take(3).joinToString(" · ") { "\"$it\"" }
            ) { on ->
                app.settingsStore.update {
                    it.copy(disabledVoiceCommands = if (on) it.disabledVoiceCommands - command else it.disabledVoiceCommands + command)
                }
            }
        }
    }
    Text(
        "Turned-off actions are sent to your AI service as a question. " +
        "Exact phrases: \"next\", \"pause\", \"record meeting\"… EmbeddingGemma also understands other wording " +
            "(\"I don't like this song\") and runs fully on the phone.",
        color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 6.dp)
    )
}

@Composable
private fun SpeechProviderSettings(app: OpenMemoApp) {
    val s by app.settingsStore.settings.collectAsState()
    var url by remember { mutableStateOf(s.speechCustomUrl) }
    var key by remember(s.speechProvider) { mutableStateOf("") }
    var savedTick by remember { mutableStateOf(0) }
    val hasKey = remember(s.speechProvider, savedTick) { app.secretStore.speechApiKey(s.speechProvider).isNotEmpty() }
    GroupCard {
        ChoiceRow("Provider", SpeechProvider.entries, s.speechProvider, label = { it.label }) { v ->
            app.settingsStore.update { it.copy(speechProvider = v) }
        }
        if (s.speechProvider != SpeechProvider.PHONE && s.speechProvider != SpeechProvider.ON_DEVICE) {
            if (s.speechProvider == SpeechProvider.CUSTOM) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = url, onValueChange = { url = it.trim() }, singleLine = true,
                    label = { Text("Server address (https://host:port)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = key, onValueChange = { key = it }, singleLine = true,
                label = { Text(if (hasKey) "API key (saved, type to replace)" else if (s.speechProvider == SpeechProvider.CUSTOM) "API key (optional)" else "API key") },
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            val urlValid = s.speechProvider != SpeechProvider.CUSTOM || url.startsWith("https://") || url.startsWith("http://")
            Row(Modifier.padding(vertical = 10.dp)) {
                Spacer(Modifier.weight(1f))
                Button(enabled = urlValid, onClick = {
                    app.settingsStore.update { it.copy(speechCustomUrl = url) }
                    if (key.isNotBlank()) app.secretStore.setSpeechApiKey(s.speechProvider, key)
                    key = ""
                    savedTick++
                }) { Text("Save") }
            }
        }
    }
    Text(
        if (s.speechProvider == SpeechProvider.PHONE)
            "Android's free recognizer. It listens through the phone's mic, so keep the phone near you."
        else if (s.speechProvider == SpeechProvider.ON_DEVICE)
            "Android's offline recognizer (Android 12+). Free and private; tries the glasses mic first."
        else
            "Records the glasses mic and sends the clip to ${s.speechProvider.label}. Keys are stored encrypted. " +
                "If the app wasn't opened since the last update, Android blocks background recording and the phone recognizer is used.",
        color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 6.dp)
    )
}

@Composable
private fun RecordingSettings(app: OpenMemoApp, onOpen: (SettingsPage) -> Unit) {
    val s by app.settingsStore.settings.collectAsState()
    val pending by app.uploads.pending.collectAsState()
    TranscriptionSettings(app, onOpen)
    SectionLabel("Recording")
    GroupCard {
        ChoiceRow("Meeting microphone", listOf(true, false), s.meetingUseGlassesMic, label = { if (it) "Glasses mic" else "Phone mic" }) { v ->
            app.settingsStore.update { it.copy(meetingUseGlassesMic = v) }
        }
        RowDivider()
        ChoiceRow("Memo Memory microphone", listOf(false, true), s.allDayUseGlassesMic, label = { if (it) "Glasses (built-in)" else "Phone mic" }) { v ->
            app.settingsStore.update { it.copy(allDayUseGlassesMic = v) }
        }
        RowDivider()
        Text(
            "This month: %.1f h sent (all-day, calls and meetings), about %.2f of %.0f USD (estimate). Quiet parts are not sent; all-day parts go out on Wi-Fi."
                .format(com.openmemo.glasses.transcription.MemoryBudget.secondsThisMonth() / 3600.0,
                    com.openmemo.glasses.transcription.MemoryBudget.spentUsd(), com.openmemo.glasses.transcription.MemoryBudget.CAP_USD),
            color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp)
        )
        DailyEmailFields(app)
        RowDivider()
        ChoiceRow("Part length", listOf(5, 10, 15, 30), s.recorderChunkMinutes, label = { "$it min" },
            subtitle = "Recordings upload part by part") { v ->
            app.settingsStore.update { it.copy(recorderChunkMinutes = v) }
        }
        RowDivider()
        SwitchRow(
            "Upload to my AI service", s.uploadRecordings,
            subtitle = if (s.uploadRecordings) "Parts upload through your AI service (summaries come back from it)"
            else "Off: audio stays on the phone"
        ) { v -> app.settingsStore.update { it.copy(uploadRecordings = v) } }
        RowDivider()
        SwitchRow("Upload on Wi-Fi only", s.uploadWifiOnly) { v ->
            app.settingsStore.update { it.copy(uploadWifiOnly = v) }
            app.uploads.kick()
        }
        RowDivider()
        SettingRow("Waiting for upload", "Uploaded through your AI service to your storage") {
            Text("${pending.size} parts", color = TextMuted)
        }
    }
}

@Composable
private fun TranscriptionSettings(app: OpenMemoApp, onOpen: (SettingsPage) -> Unit) {
    val s by app.settingsStore.settings.collectAsState()
    val models by app.transcriptions.models.models.collectAsState()
    val states by app.transcriptions.models.states.collectAsState()
    val ready = models.filter { states[it.id] == ModelState.Ready }
    SectionLabel("Transcription")
    GroupCard {
        ChoiceRow("Transcribe recordings", TranscriptionEngine.entries, s.transcriptionEngine, label = { it.label }) { v ->
            app.settingsStore.update { it.copy(transcriptionEngine = v) }
        }
        RowDivider()
        ChoiceRow("Language", listOf("es", "en", "auto"), s.transcriptionLanguage,
            label = { when (it) { "es" -> "Spanish"; "en" -> "English"; else -> "Detect" } }) { v ->
            app.settingsStore.update { it.copy(transcriptionLanguage = v) }
        }
        if (s.transcriptionEngine == TranscriptionEngine.PHONE) {
            RowDivider()
            val current = models.firstOrNull { it.id == s.transcriptionModelId }
            ChoiceRow(
                "Model", ready.ifEmpty { listOfNotNull(current) }, current ?: models.first(), label = { it.name },
                subtitle = if (current == null || states[current.id] != ModelState.Ready) "Not downloaded yet - open Models" else current.note
            ) { v -> app.settingsStore.update { it.copy(transcriptionModelId = v.id) } }
            RowDivider()
            NavRow("Models", "Download Whisper models, or add your own", Icons.Default.Build) { onOpen(SettingsPage.WHISPER_MODELS) }
            RowDivider()
            ChoiceRow("Send long recordings to the cloud", listOf(0, 15, 30, 60, 120), s.cloudForLongerThanMin,
                label = { if (it == 0) "Never" else "Over $it min" },
                subtitle = "Uses the cloud provider below; faster for long meetings") { v ->
                app.settingsStore.update { it.copy(cloudForLongerThanMin = v) }
            }
        }
        if (s.transcriptionEngine == TranscriptionEngine.CLOUD || s.cloudForLongerThanMin > 0) {
            RowDivider()
            ChoiceRow("Cloud provider", listOf(SpeechProvider.GEMINI, SpeechProvider.OPENAI, SpeechProvider.ELEVENLABS, SpeechProvider.CUSTOM), s.transcriptionCloud,
                label = { it.label }, subtitle = if (s.transcriptionCloud == SpeechProvider.CUSTOM) "Server address: Settings → AI service → Speech to text" else null) { v ->
                app.settingsStore.update { it.copy(transcriptionCloud = v) }
            }
            if (s.transcriptionCloud != SpeechProvider.CUSTOM) CloudKeyField(app, s.transcriptionCloud)
        }
        if (s.transcriptionEngine != TranscriptionEngine.OFF) {
            RowDivider()
            SwitchRow("Transcribe when a meeting ends", s.autoTranscribe) { v -> app.settingsStore.update { it.copy(autoTranscribe = v) } }
        }
    }
}

/**
 * API key for a cloud speech provider (shared with Settings → AI service → Speech to text), with a live
 * check that the provider accepts it. Saving a working key retries the parts that waited for it.
 */
@Composable
private fun DailyEmailFields(app: OpenMemoApp) {
    var address by remember { mutableStateOf(app.dailyEmail.address()) }
    var password by remember { mutableStateOf("") }
    var sendTo by remember { mutableStateOf(app.secretStore.googleSecret("mail_to")) }
    var status by remember { mutableStateOf(if (app.dailyEmail.configured()) "Saved. Sent every day after 21:00." else "Not set up") }
    val scope = rememberCoroutineScope()
    Text("Daily email (the day's summary, tasks, wishes and calls to your own Gmail)", color = TextPrimary, fontSize = 14.sp,
        modifier = Modifier.padding(top = 10.dp))
    OutlinedTextField(value = address, onValueChange = { address = it }, singleLine = true,
        label = { Text("Gmail account that sends it") }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
    OutlinedTextField(value = sendTo, onValueChange = { sendTo = it }, singleLine = true,
        label = { Text("Send to (empty = the same Gmail)") }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
    OutlinedTextField(value = password, onValueChange = { password = it }, singleLine = true,
        label = { Text(if (app.dailyEmail.configured()) "App password (saved, type to replace)" else "Gmail app password (16 letters)") },
        visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(enabled = address.isNotBlank(), onClick = {
            app.dailyEmail.save(address, password, sendTo)
            password = ""
            status = if (app.dailyEmail.configured()) "Saved. Sent every day after 21:00." else "The app password is missing"
        }) { Text("Save") }
        Spacer(Modifier.width(8.dp))
        Button(enabled = app.dailyEmail.configured(), onClick = {
            status = "Building today's email (about a minute)…"
            scope.launch { status = app.dailyEmail.sendNow()?.let { "Not sent: $it" } ?: "Sent ✓ to ${app.dailyEmail.recipient()}" }
        }) { Text("Send now") }
    }
    Text(status, color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
}

@Composable
private fun CloudKeyField(app: OpenMemoApp, provider: SpeechProvider) {
    var key by remember(provider) { mutableStateOf("") }
    var savedTick by remember { mutableStateOf(0) }
    val hasKey = remember(provider, savedTick) { app.secretStore.speechApiKey(provider).isNotEmpty() }
    // null = not checked yet, "" = works, else the reason it doesn't
    var check by remember(provider, savedTick) { mutableStateOf<String?>(null) }
    LaunchedEffect(provider, savedTick) {
        if (!hasKey) return@LaunchedEffect
        check = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.openmemo.glasses.ai.CloudSpeechToText.checkKey(provider, app.secretStore.speechApiKey(provider))
        }.orEmpty()
        if (check == "") {
            app.transcriptions.resumePending()
            app.dayNotes.backfill()
        }
    }
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = key, onValueChange = { key = it }, singleLine = true,
            label = { Text(if (hasKey) "${provider.label} API key (saved, type to replace)" else "${provider.label} API key") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(8.dp))
        Button(enabled = key.isNotBlank(), onClick = {
            app.secretStore.setSpeechApiKey(provider, key.trim())
            key = ""
            savedTick++
        }) { Text("Save") }
    }
    val (text, color) = when {
        !hasKey -> "No key saved yet" to TextMuted
        check == null -> "Checking the key…" to TextMuted
        check == "" -> "Key works ✓" to Accent
        else -> check!! to DangerRed
    }
    Text(text, color = color, fontSize = 12.sp, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
}

@Composable
private fun WhisperModelsScreen(app: OpenMemoApp) {
    val manager = app.transcriptions.models
    val s by app.settingsStore.settings.collectAsState()
    val models by manager.models.collectAsState()
    val states by manager.states.collectAsState()
    Text(
        "Whisper models run fully on the phone. Bigger models are more accurate (especially for Spanish) but slower. " +
            "Downloads come from Hugging Face; use Wi-Fi.",
        color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
    )
    GroupCard {
        models.forEachIndexed { i, model ->
            if (i > 0) RowDivider()
            val state = states[model.id] ?: ModelState.Missing
            Column(Modifier.padding(vertical = 8.dp)) {
                Text(model.name + if (s.transcriptionModelId == model.id) "  ✓ in use" else "", color = TextPrimary, fontSize = 15.sp)
                Text((if (model.sizeMb > 0) "${model.sizeMb} MB · " else "") + model.note, color = TextMuted, fontSize = 12.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    when (state) {
                        is ModelState.Downloading -> {
                            Text("Downloading ${state.percent}%", color = TextMuted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                            TextButton(onClick = { manager.cancel(model) }) { Text("Cancel") }
                        }
                        ModelState.Ready -> {
                            Spacer(Modifier.weight(1f))
                            if (s.transcriptionModelId != model.id) TextButton(onClick = {
                                app.settingsStore.update { it.copy(transcriptionModelId = model.id) }
                            }) { Text("Use") }
                            TextButton(onClick = { manager.delete(model) }) { Text("Delete", color = DangerRed) }
                        }
                        else -> {
                            Text((state as? ModelState.Failed)?.message.orEmpty(), color = DangerRed, fontSize = 12.sp, modifier = Modifier.weight(1f))
                            TextButton(onClick = { manager.download(model); app.settingsStore.update { it.copy(transcriptionModelId = model.id) } }) { Text("Download") }
                        }
                    }
                    if (model.custom) TextButton(onClick = { manager.removeCustom(model) }) { Text("Remove") }
                }
            }
        }
    }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    SectionLabel("Add a model")
    GroupCard {
        OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(url, { url = it.trim() }, singleLine = true, label = { Text("Download address of a ggml .bin model") }, modifier = Modifier.fillMaxWidth())
        Text("Any whisper.cpp (ggml) model works, e.g. from huggingface.co/ggerganov/whisper.cpp or a fine-tuned model in ggml format.",
            color = TextMuted, fontSize = 11.sp, modifier = Modifier.padding(vertical = 6.dp))
        Row {
            Spacer(Modifier.weight(1f))
            Button(enabled = url.startsWith("https://"), onClick = { manager.addCustom(name, url); name = ""; url = "" }) { Text("Add") }
        }
    }
}

@Composable
private fun AppLayoutSettings(app: OpenMemoApp) {
    val s by app.settingsStore.settings.collectAsState()
    GroupCard {
        ChoiceRow("Start page", s.tabs, s.startTab, label = { it.label }, subtitle = "Opens when you launch the app") { v ->
            app.settingsStore.update { it.copy(startTab = v) }
        }
    }
    SectionLabel("Bottom bar (up to 6)")
    GroupCard {
        val ordered = s.tabs + AppTab.entries.filter { it !in s.tabs }
        ordered.forEachIndexed { i, tab ->
            if (i > 0) RowDivider()
            TabLayoutRow(app, tab, s.tabs)
        }
    }
}

@Composable
private fun TabLayoutRow(app: OpenMemoApp, tab: AppTab, tabs: List<AppTab>) {
    val shown = tab in tabs
    val index = tabs.indexOf(tab)
    fun save(newTabs: List<AppTab>) = app.settingsStore.update { cur ->
        cur.copy(tabs = newTabs, startTab = if (cur.startTab in newTabs) cur.startTab else AppTab.HOME)
    }
    SettingRow(tab.label, if (tab == AppTab.HOME) "Always shown" else null) {
        if (shown && index > 1) IconButton(onClick = { save(tabs.toMutableList().apply { add(index - 1, removeAt(index)) }) }) {
            Icon(Icons.Default.ArrowUpward, "Move up", tint = TextMuted)
        }
        if (shown && index in 1 until tabs.lastIndex) IconButton(onClick = { save(tabs.toMutableList().apply { add(index + 1, removeAt(index)) }) }) {
            Icon(Icons.Default.ArrowDownward, "Move down", tint = TextMuted)
        }
        if (tab != AppTab.HOME) {
            Switch(
                checked = shown,
                enabled = shown || tabs.size < 6,
                onCheckedChange = { on -> save(if (on) tabs + tab else tabs - tab) }
            )
        }
    }
}

@Composable
private fun AdvancedSettings(app: OpenMemoApp) {
    val s by app.settingsStore.settings.collectAsState()
    val logs by app.transport.packetLogs.collectAsState()
    SectionLabel("Accented letters on glasses")
    GroupCard {
        SwitchRow("Send letters the glasses lack (á, ñ, ¿) before showing text", s.autoUploadHebrewGlyphs) { v -> app.settingsStore.update { it.copy(autoUploadHebrewGlyphs = v) } }
        RowDivider()
        SwitchRow("Visual RTL shaping", s.visualRtlOrder) { v -> app.settingsStore.update { it.copy(visualRtlOrder = v) } }
    }
    SectionLabel("Glasses")
    GroupCard {
        SettingRow("Native recorder on glasses", "Recordings stay in the official MemoMind app; OpenMemo can't download them") {
            OutlinedButton(onClick = { app.transport.sendNoWait(MemoProtocol.toggleHardwareLongRecording()) }) { Text("Toggle") }
        }
        RowDivider()
        SettingRow("Restart glasses") {
            OutlinedButton(onClick = { app.transport.sendNoWait(MemoProtocol.restartDevice()) }) { Text("Restart") }
        }
        RowDivider()
        SettingRow("Glasses settings", "Asks the glasses for their settings; the answer appears in the packet log below") {
            OutlinedButton(onClick = { app.transport.sendNoWait(MemoProtocol.queryDeviceStatus()) }) { Text("Read") }
        }
        RowDivider()
        val logContext = androidx.compose.ui.platform.LocalContext.current
        SettingRow("Activity log", "Everything sent to and received from the glasses, kept on this phone. Share saves a copy in Downloads and opens the share menu.") {
            OutlinedButton(onClick = {
                val uri = com.openmemo.glasses.data.DebugLog.export(logContext)
                if (uri == null) {
                    android.widget.Toast.makeText(logContext, "Could not write the log file", android.widget.Toast.LENGTH_LONG).show()
                } else {
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(android.content.Intent.EXTRA_STREAM, uri)
                        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    runCatching {
                        logContext.startActivity(
                            android.content.Intent.createChooser(send, "Share the OpenMemo log")
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
            }) { Text("Share") }
        }
        RowDivider()
        var marks by remember { mutableStateOf(0) }
        SettingRow("Mark this moment", "Adds a line to the log, for example right after something went wrong" + if (marks > 0) " ($marks so far)" else "") {
            OutlinedButton(onClick = {
                marks++
                app.transport.note("MARK $marks (the user tapped Mark)")
            }) { Text("Mark") }
        }
    }
    SectionLabel("Packet log (last 40)")
    GroupCard {
        logs.takeLast(40).forEach { e ->
            Text("${e.timestamp} ${e.direction} ${e.summary}", color = TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
        }
        Spacer(Modifier.height(8.dp))
    }
    SectionLabel("Protocol lab")
    ProtocolLabSubTab(app)
}
