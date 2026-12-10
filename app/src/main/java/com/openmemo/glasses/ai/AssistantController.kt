package com.openmemo.glasses.ai

import android.util.Log
import com.openmemo.glasses.bluetooth.GlassesTransport
import com.openmemo.glasses.data.AiBrain
import com.openmemo.glasses.data.CommandMatcher
import com.openmemo.glasses.service.CapturedNotification
import com.openmemo.glasses.service.NotificationBridge
import com.openmemo.glasses.service.PhoneAssistant
import com.openmemo.glasses.protocol.MemoProtocol
import com.openmemo.glasses.data.SettingsStore
import com.openmemo.glasses.plugins.Plugins
import com.openmemo.glasses.service.RecordingKind
import com.openmemo.glasses.service.RecordingManager
import com.openmemo.glasses.service.UploadQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID

/**
 * Hands-free flow: glasses trigger → listen → local command (meeting recording) or AI request →
 * "Thinking…" → replies from the service played/shown through [ReplyPlayer] and kept in [AiInbox].
 */
class AssistantController(
    private val settingsStore: SettingsStore,
    private val transport: GlassesTransport,
    private val voice: VoiceAiEngine,
    private val client: AiServiceClient,
    private val inbox: AiInbox,
    private val player: ReplyPlayer,
    private val recordings: RecordingManager,
    private val uploads: UploadQueue,
    private val commands: GemmaCommandClassifier,
    private val transcriptions: com.openmemo.glasses.transcription.TranscriptionManager,
    private val direct: DirectAi,
    private val speaker: ReplySpeaker,
    private val appContext: android.content.Context
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** A reply the in-app AI drafted, waiting for the user to say "enviar" / "send" or "cancelar" / "cancel". */
    private data class PendingDraft(val target: CapturedNotification, val text: String, val atMs: Long)
    @Volatile private var pendingDraft: PendingDraft? = null

    /** More for the in-app AI to know (for example the notes of recent phone calls). */
    var extraContext: () -> String = { "" }

    /** True from an answer being read aloud until the follow-up listening ends (conversation mode). */
    @Volatile private var conversationActive = false
    /** The question being answered; a newer one (or a press) cancels it so answers never pile up. */
    @Volatile private var askJob: kotlinx.coroutines.Job? = null

    /** Bumped by every press and every new question: work started under an older number is thrown away. */
    private val turnGen = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var followUpTimer: kotlinx.coroutines.Job? = null
    /** Gemini's screen text for the lens, newest only, shown in order. */
    private val mirrorText = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.CONFLATED)

    private fun dropOlderAnswers() {
        turnGen.incrementAndGet()
        followUpTimer?.cancel()
        followUpTimer = null
        askJob?.cancel()
        askJob = null
        player.clear()
        speaker.stop()
    }

    /** True while a drafted reply waits for confirmation: the next long-press is the user's yes or no. */
    fun hasPendingDraft(): Boolean = pendingDraft?.let { System.currentTimeMillis() - it.atMs < DRAFT_VALID_MS } == true

    init {
        client.onEvent = ::onServiceEvent
        client.onServiceRequest = ::onServiceRequest
        // The phone's assistant (Gemini) mirrored on the lens: what it heard and what it answers.
        com.openmemo.glasses.service.AssistantMirror.onScreen = { text -> mirrorText.trySend(text) }
        scope.launch { for (text in mirrorText) runCatching { player.showStatus("Gemini", text) } }
        com.openmemo.glasses.service.AssistantMirror.note = { line -> transport.note(line) }
        recordings.onPartFinished = { meta, file, part, last, durationMs ->
            val s = settingsStore.settings.value
            if (s.uploadRecordings) uploads.enqueue(meta, file, part, last, durationMs)
            val transcribe = s.autoTranscribe && s.transcriptionEngine != com.openmemo.glasses.data.TranscriptionEngine.OFF
            // A finished meeting is transcribed right away; Memo Memory part by part, into the day's notes.
            if (transcribe && last) transcriptions.enqueue(meta)
            if (transcribe && meta.kind == RecordingKind.ALL_DAY) transcriptions.enqueuePart(meta, file)
        }
        scope.launch {
            client.status.collect { if (it.state == AiLinkState.ONLINE) uploads.kick() }
        }
    }

    /** Glasses temple long-press / AI shortcut: listen for a question or a recording command. */
    fun onGlassesTrigger() {
        // A press while the assistant is talking or waiting for the next sentence ends the conversation.
        // Not when a drafted reply waits: then the press is there to say "enviar" or "cancelar".
        val confirming = hasPendingDraft()
        val listening = voice.state.value.phase == VoiceAiPhase.LISTENING
        if (!confirming && (conversationActive || speaker.isSpeaking() || listening)) {
            endConversation(showOnGlasses = true)
            return
        }
        if (confirming) speaker.stop() else dropOlderAnswers()
        scope.launch {
            recordings.pauseForListening()
            voice.startVoiceTurn(
                fromGlassesButton = true,
                onTurnEnd = { recordings.resumeAfterListening() }
            ) { text -> onUtterance(text) }
        }
    }

    /** The glasses came off or disconnected: nothing may keep talking or listening on the phone. */
    fun silence() = endConversation(showOnGlasses = false)

    /** Listening, waiting for an answer, talking, or with text on the lens: a click then means "stop". */
    fun isBusy(): Boolean = conversationActive || speaker.isSpeaking() || askJob?.isActive == true ||
        voice.state.value.phase == VoiceAiPhase.LISTENING || player.showing()

    private fun glassesConnected() = transport.status.value.state == com.openmemo.glasses.bluetooth.ConnectionState.CONNECTED

    /** True when the phone's sound goes to a Bluetooth device (the glasses), not to its own speaker. */
    private fun soundGoesToGlasses(): Boolean {
        if (!glassesConnected()) return false
        val audio = appContext.getSystemService(android.media.AudioManager::class.java) ?: return true
        val bluetooth = setOf(
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            android.media.AudioDeviceInfo.TYPE_BLE_HEADSET, android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER
        )
        return runCatching { audio.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).any { it.type in bluetooth } }.getOrDefault(true)
    }

    private fun endConversation(showOnGlasses: Boolean) {
        conversationActive = false
        dropOlderAnswers()
        voice.stopListening()
        if (showOnGlasses) scope.launch {
            transport.sendNoWait(MemoProtocol.voiceAiClose())
            transport.showTextOnGlasses("Conversation ended", "AI", useNotificationChannel = true)
        }
    }

    /** Conversation mode: after an answer, listen again without a button press. Silence ends it. */
    private fun listenForFollowUp() {
        if (!conversationActive) return
        val gen = turnGen.get()
        scope.launch {
            recordings.pauseForListening()
            // A press while the recording was pausing ended the conversation: do not open the mic after it.
            if (!conversationActive || gen != turnGen.get()) {
                recordings.resumeAfterListening()
                return@launch
            }
            voice.startVoiceTurn(
                fromGlassesButton = true,
                onTurnEnd = {
                    conversationActive = false
                    recordings.resumeAfterListening()
                }
            ) { text -> onUtterance(text) }
        }
    }

    fun toggleMeetingFromGlasses() {
        val wasRecording = recordings.active.value?.kind == RecordingKind.MEETING
        recordings.toggleMeeting()
        announceMeeting(started = !wasRecording)
    }

    /**
     * Handles recognized speech: a local command (recording, music) or a request to the AI service.
     * [VoiceCommands.decide] picks which, using EmbeddingGemma on the phone when it is on.
     */
    fun onUtterance(spoken: String) {
        askJob?.cancel()
        turnGen.incrementAndGet()
        followUpTimer?.cancel()
        player.clear(closeLens = false)
        askJob = scope.launch {
            if (handleDraftConfirmation(spoken)) return@launch
            val bare = spoken.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").trim().replace(Regex("\\s+"), " ")
            if (bare in GOODBYE_WORDS) {
                // "gracias", "adiós": nothing to ask, and no reason to keep listening.
                endConversation(showOnGlasses = false)
                transport.sendNoWait(MemoProtocol.voiceAiClose())
                return@launch
            }
            if (PhoneAssistant.isWakePhrase(spoken)) {
                openPhoneAssistant()
                return@launch
            }
            val settings = settingsStore.settings.value
            val useGemma = settings.commandMatcher == CommandMatcher.GEMMA && commands.isInstalled()
            val model: ((String) -> VoiceCommand?)? = if (useGemma) commands::classify else null
            // A model failure is shown on Home and in settings; the phrases still work meanwhile.
            val command = runCatching { VoiceCommands.decide(spoken, model) }
                .onFailure { Log.w(TAG, "command model failed: ${it.message}") }
                .getOrElse { VoiceCommands.match(spoken) }
            when {
                command == null -> if (Plugins.all.none { it.onVoiceCommand(spoken) }) ask(spoken, source = "glasses_voice")
                command in settings.disabledVoiceCommands -> ask(spoken, source = "glasses_voice")
                else -> run(command, spoken)
            }
        }
    }

    private suspend fun run(command: VoiceCommand, spoken: String) {
        Log.i(TAG, "voice command ${command.name}")
        // Say what the command did (music comes back a few seconds later), then close the window.
        if (!command.isMeeting) voice.confirmOnGlasses(command.label) else transport.sendNoWait(MemoProtocol.voiceAiClose())
        when (command) {
            VoiceCommand.START_MEETING -> {
                recordings.startMeeting()
                announceMeeting(started = true)
            }
            VoiceCommand.STOP_MEETING -> {
                recordings.stopMeeting()
                announceMeeting(started = false)
            }
            // Music actions are carried out by a plugin (Spotify); without one the words go to the AI.
            else -> if (Plugins.all.none { it.onVoiceCommand(command.canonical) }) ask(spoken, source = "glasses_voice")
        }
    }

    private fun announceMeeting(started: Boolean) {
        player.workingChime()
        scope.launch {
            transport.showTextOnGlasses(
                if (started) "Recording meeting" else "Meeting saved",
                "Recorder",
                useNotificationChannel = true
            )
        }
    }

    /** Opens the phone's own assistant (Gemini) so the user can command the phone. */
    fun openPhoneAssistant() {
        scope.launch {
            transport.sendNoWait(MemoProtocol.voiceAiClose())
            val allowed = PhoneAssistant.canLaunchFromBackground(appContext)
            // With the mirror on, Gemini's microphone is tapped once it opens and its text goes to the lens.
            if (com.openmemo.glasses.service.AssistantMirrorService.running) com.openmemo.glasses.service.AssistantMirror.begin()
            com.openmemo.glasses.service.AssistantMirrorService.instance?.restoreSound()
            val opened = PhoneAssistant.launch(appContext)
            if (!allowed || !opened) {
                player.errorTone()
                transport.showTextOnGlasses(
                    "Allow \"Display over other apps\" for OpenMemo (Settings → Glasses) and set Gemini as the phone's assistant",
                    "Assistant", useNotificationChannel = true
                )
            }
        }
    }

    /** "enviar" / "send" sends the waiting draft, "cancelar" / "cancel" drops it. Anything else drops it and is handled normally. */
    private suspend fun handleDraftConfirmation(spoken: String): Boolean {
        val draft = pendingDraft ?: return false
        pendingDraft = null
        if (System.currentTimeMillis() - draft.atMs > DRAFT_VALID_MS) return false
        val said = spoken.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").trim().replace(Regex("\\s+"), " ")
        return when {
            said in SEND_WORDS || (!said.startsWith("no ") && SEND_VERBS.any { said.startsWith(it) || said.contains(" $it") }) -> {
                val ok = NotificationBridge.sendDirectReply(appContext, draft.target, draft.text)
                if (ok) player.workingChime() else player.errorTone()
                transport.showTextOnGlasses(
                    if (ok) "Sent to ${draft.target.title}:\n${draft.text}" else "Could not send to ${draft.target.title}",
                    "Reply", useNotificationChannel = true
                )
                true
            }
            said in CANCEL_WORDS -> {
                transport.showTextOnGlasses("Reply discarded", "Reply", useNotificationChannel = true)
                true
            }
            else -> false
        }
    }

    /** Recent notifications as numbered lines for the in-app AI, and the same list to resolve a draft's number. */
    private fun recentNotifications(): List<CapturedNotification> {
        val since = System.currentTimeMillis() - NOTIFICATIONS_WINDOW_MS
        return NotificationBridge.items.value
            .filter { it.timestampMs >= since && it.packageName != appContext.packageName }
            .take(MAX_NOTIFICATIONS)
    }

    private fun notificationContext(list: List<CapturedNotification>): String {
        if (list.isEmpty()) return ""
        val lines = list.mapIndexed { i, n ->
            val body = n.fullText.ifBlank { n.summaryText }.replace('\n', ' ').take(280)
            "${i + 1}. [${n.appName}] ${n.title}: $body" + (if (n.canReply && n.repliedText == null) " (can reply)" else "")
        }
        return "RECENT NOTIFICATIONS (newest first):\n" + lines.joinToString("\n")
    }

    /** Claude or Gemini from the phone: answer on the lens and aloud; a drafted reply waits for "enviar". */
    private suspend fun askDirect(text: String) {
        val clientId = "u-" + UUID.randomUUID()
        val gen = turnGen.get()
        inbox.add(InboxItem(clientId, InboxKind.USER, System.currentTimeMillis(), text, requestId = clientId, pending = true))
        val s = settingsStore.settings.value
        val who = if (s.aiBrain == AiBrain.GEMINI) "Gemini" else "Claude"
        player.workingChime()
        // What the speech recognizer understood, so a wrong answer can be told apart from a misheard question.
        player.showStatus(who, "\u201C" + text.take(150) + "\u201D")
        val notifications = if (s.aiSeesNotifications) recentNotifications() else emptyList()
        val context = listOf(notificationContext(notifications), runCatching { extraContext() }.getOrDefault(""))
            .filter { it.isNotBlank() }.joinToString("\n\n")
        val result = runCatching { direct.ask(text, context) }
        // The request cannot be interrupted; if a press or a newer question came meanwhile, its answer is dropped here.
        if (gen != turnGen.get()) {
            inbox.update(clientId) { it.copy(pending = false) }
            return
        }
        result
            .onSuccess { answer ->
                val (shown, draft) = DirectAi.splitDraft(answer)
                val replyable = notifications.filter { it.canReply && it.repliedText == null }
                val target = draft?.let { d -> d.number?.let { notifications.getOrNull(it - 1) }?.takeIf { it in replyable } ?: replyable.firstOrNull() }
                val display = when {
                    draft == null -> shown
                    target == null -> listOf(shown, draft.text).filter { it.isNotBlank() }.joinToString("\n")
                    else -> {
                        pendingDraft = PendingDraft(target, draft.text, System.currentTimeMillis())
                        "To ${target.title}: ${draft.text}\nHold the button and say \"enviar\" or \"cancelar\""
                    }
                }
                val now = System.currentTimeMillis()
                inbox.update(clientId) { it.copy(pending = false, answeredAtMs = now) }
                val reply = AiReply(
                    seq = 0L, replyId = "d-" + UUID.randomUUID(), requestId = clientId, final = true, urgent = false,
                    title = who, text = display, audioUrl = null, transcript = null, expiresAtMs = null
                )
                inbox.add(InboxItem(id = reply.replyId, kind = InboxKind.REPLY, timeMs = now, text = display, title = who, requestId = clientId))
                player.enqueue(reply, late = false)
                val aloud = if (draft != null && target != null) "Para ${target.title}: ${draft.text}. ¿Enviar o cancelar?" else display
                // Conversation mode: once the answer has been said (or read, when the voice is off), listen again.
                // Never by itself when a drafted reply waits: sending needs a deliberate press. Never without the glasses.
                val onGlasses = soundGoesToGlasses()
                conversationActive = s.aiConversation && onGlasses && pendingDraft == null
                val speaking = s.aiSpeakReplies && onGlasses &&
                    speaker.speak(aloud, ReplySpeaker.languageFor(aloud, s.aiLanguage), onDone = { if (gen == turnGen.get()) listenForFollowUp() })
                if (!speaking && conversationActive) {
                    followUpTimer = scope.launch {
                        kotlinx.coroutines.delay((aloud.length * 70L).coerceIn(3_000L, 20_000L))
                        if (gen == turnGen.get()) listenForFollowUp()
                    }
                }
            }
            .onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e // a newer question replaced this one
                Log.w(TAG, "in-app AI failed: ${e.message}")
                inbox.update(clientId) { it.copy(pending = false, progress = e.message) }
                player.errorTone()
                player.showStatus(who, e.message ?: "AI request failed")
            }
    }

    private suspend fun ask(text: String, source: String) {
        if (settingsStore.settings.value.aiBrain != AiBrain.SERVICE) {
            askDirect(text)
            return
        }
        val clientId = "u-" + UUID.randomUUID()
        inbox.add(InboxItem(clientId, InboxKind.USER, System.currentTimeMillis(), text, pending = true))
        player.workingChime()
        player.showStatus("AI", "Thinking…")
        val params = JSONObject()
            .put("idempotencyKey", clientId)
            .put("clientMessageId", clientId)
            .put("source", source)
            .put("text", text)
            .put("lang", settingsStore.settings.value.aiLanguage)
            .put("context", JSONObject().put("activeApp", GlassesDisplayOwner.busyWith ?: "none"))
        runCatching { client.request("message.send", params) }
            .onSuccess { res ->
                inbox.update(clientId) { it.copy(requestId = res.optString("requestId")) }
                res.optString("ackText").takeIf { it.isNotBlank() }?.let { player.showStatus("AI", it) }
            }
            .onFailure { e ->
                Log.w(TAG, "message.send failed: ${e.message}")
                inbox.update(clientId) { it.copy(pending = false, progress = e.message) }
                player.errorTone()
                val offline = (e as? AiServiceException)?.code == "offline"
                player.showStatus("AI", if (offline) "AI service not connected. Check Settings → AI service." else e.message ?: "AI request failed")
            }
    }

    fun cancel(requestId: String) {
        scope.launch {
            runCatching { client.request("message.cancel", JSONObject().put("requestId", requestId)) }
            inbox.updateRequest(requestId) { it.copy(pending = false, progress = "Cancelled") }
        }
    }

    fun replay(audioUrl: String) = player.replay(audioUrl)

    private suspend fun onServiceEvent(event: ServiceEvent) {
        when (event) {
            is ServiceEvent.Progress -> {
                inbox.updateRequest(event.requestId) { it.copy(progress = event.text) }
                player.showStatus("AI", event.text)
            }
            is ServiceEvent.Failed -> {
                inbox.updateRequest(event.requestId) { it.copy(pending = false) }
                inbox.add(InboxItem("f-${event.seq}", InboxKind.FAILED, System.currentTimeMillis(), event.message, requestId = event.requestId))
                player.errorTone()
                player.showStatus("AI", event.message)
            }
            is ServiceEvent.Reply -> onReply(event.reply)
            is ServiceEvent.Other -> Log.i(TAG, "ignoring event ${event.name}")
        }
    }

    private fun onReply(reply: AiReply) {
        val now = System.currentTimeMillis()
        val request = reply.requestId?.let { id -> inbox.items.value.firstOrNull { it.kind == InboxKind.USER && it.requestId == id } }
        val isRecordingSummary = reply.requestId != null && recordings.recordings.value.any { it.id == reply.requestId }
        val proactive = request == null
        val text = reply.text ?: reply.transcript.orEmpty()
        // The service may deliver a reply again (e.g. the app died before acking): don't replay it.
        if (inbox.items.value.any { it.id == reply.replyId && it.text == text && it.requestId == reply.requestId }) return
        inbox.add(
            InboxItem(
                id = reply.replyId, kind = InboxKind.REPLY, timeMs = now,
                text = text, title = reply.title,
                requestId = reply.requestId, audioUrl = reply.audioUrl, proactive = proactive
            )
        )
        if (request != null && reply.final) inbox.updateRequest(request.requestId!!) { it.copy(pending = false, answeredAtMs = now) }
        if (isRecordingSummary) recordings.attachSummary(reply.requestId!!, text)
        if (proactive && !settingsStore.settings.value.aiAllowProactive) return
        val late = proactive || now - request!!.timeMs > LATE_AFTER_MS
        player.enqueue(reply, late)
    }

    private suspend fun onServiceRequest(method: String, params: JSONObject): JSONObject = when (method) {
        "glasses.show" -> {
            player.showStatus(params.optString("title", "AI"), params.getString("text"))
            JSONObject()
        }
        "recording.start" -> {
            recordings.startMeeting(params.optString("title"))
            JSONObject().put("recordingId", recordings.active.value?.id)
        }
        "recording.stop" -> {
            recordings.stopMeeting()
            JSONObject()
        }
        else -> throw AiServiceException("unknown_method", method)
    }

    private companion object {
        const val TAG = "OpenMemoAssistant"
        const val LATE_AFTER_MS = 10_000L
        const val DRAFT_VALID_MS = 90_000L
        const val NOTIFICATIONS_WINDOW_MS = 3 * 3600_000L
        const val MAX_NOTIFICATIONS = 10
        val GOODBYE_WORDS = setOf(
            "gracias", "muchas gracias", "adios", "adiós", "es todo", "eso es todo", "nada mas", "nada más",
            "thanks", "thank you", "bye", "goodbye", "that s all", "thats all", "never mind", "nevermind"
        )
        val SEND_VERBS = listOf("envia", "envía", "enviar", "manda", "mánda", "send")
        val SEND_WORDS = setOf(
            "enviar", "envia", "envía", "envialo", "envíalo", "mandalo", "mándalo", "manda", "mandar", "si", "sí", "si enviar",
            "sí enviar", "dale", "va", "sale", "send", "send it", "yes", "yes send it", "ok", "okay"
        )
        val CANCEL_WORDS = setOf("cancelar", "cancela", "cancelalo", "cancélalo", "no", "no enviar", "descartar", "descarta", "borrar", "cancel", "discard", "dismiss")
    }
}
