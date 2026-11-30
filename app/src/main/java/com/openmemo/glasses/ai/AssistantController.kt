package com.openmemo.glasses.ai

import android.util.Log
import com.openmemo.glasses.bluetooth.GlassesTransport
import com.openmemo.glasses.data.CommandMatcher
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
    private val transcriptions: com.openmemo.glasses.transcription.TranscriptionManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        client.onEvent = ::onServiceEvent
        client.onServiceRequest = ::onServiceRequest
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
        scope.launch {
            recordings.pauseForListening()
            voice.startVoiceTurn(
                fromGlassesButton = true,
                onTurnEnd = { recordings.resumeAfterListening() }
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
        scope.launch {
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

    private suspend fun ask(text: String, source: String) {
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
    }
}
