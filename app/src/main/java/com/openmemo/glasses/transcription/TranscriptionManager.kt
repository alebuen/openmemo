package com.openmemo.glasses.transcription

import android.util.Log
import com.openmemo.glasses.ai.CloudSpeechToText
import com.openmemo.glasses.data.SecretStore
import com.openmemo.glasses.data.SettingsStore
import com.openmemo.glasses.data.SpeechProvider
import com.openmemo.glasses.data.TranscriptionEngine
import com.openmemo.glasses.service.RecordingKind
import com.openmemo.glasses.service.RecordingManager
import com.openmemo.glasses.service.RecordingMeta
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Turns recordings into text, one at a time: with a Whisper model on the phone, or by sending each
 * recording part to OpenAI, ElevenLabs or an OpenAI-compatible server. Long recordings can go to the
 * cloud even when the phone engine is chosen.
 */
class TranscriptionManager(
    private val settingsStore: SettingsStore,
    private val secrets: SecretStore,
    private val recordings: RecordingManager,
    val models: WhisperModels
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** A whole recording (meetings), or one Memo Memory part appended to its day's transcript. */
    private sealed class Job {
        data class Recording(val id: String) : Job()
        data class Part(val id: String, val file: File) : Job()
    }
    /** Waiting jobs; see [nextJob] for the order. */
    private val pending = mutableListOf<Job>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    /** Part files queued or running, so a part is never transcribed twice. */
    private val queuedParts = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private var cancelCurrent: AtomicBoolean? = null
    /** A Memo Memory part's text ("[HH:mm] …") was added to its day's transcript. */
    var onBlockAdded: ((dayId: String, block: String) -> Unit)? = null

    /** A whole recording (meeting or call) got its transcript. Called on the transcription thread. */
    var onRecordingTranscribed: ((meta: RecordingMeta, transcript: String) -> Unit)? = null
    /** CPU threads for Whisper (debug builds can change it to measure). */
    var threads = DEFAULT_THREADS

    private val _status = MutableStateFlow<Map<String, String>>(emptyMap())
    /** Recording id -> progress or error text, while queued, running or failed. */
    val status: StateFlow<Map<String, String>> = _status.asStateFlow()

    init {
        scope.launch {
            while (true) {
                when (val job = nextJob()) {
                    null -> kotlinx.coroutines.withTimeoutOrNull(5 * 60_000L) { wake.receive() }
                    is Job.Recording -> runJob(job.id)
                    is Job.Part -> runPartJob(job.id, job.file)
                }
            }
        }
    }

    fun enqueue(meta: RecordingMeta) {
        if (_status.value[meta.id]?.startsWith("Transcribing") == true) return
        setStatus(meta.id, "Waiting to transcribe")
        add(Job.Recording(meta.id))
    }

    private fun add(job: Job) {
        synchronized(pending) { pending += job }
        wake.trySend(Unit)
    }

    /**
     * Whole recordings (meetings, calls, "Transcribe" taps) first, then the newest Memo Memory part,
     * so what was just said shows up next even with a backlog of older days.
     */
    private fun nextJob(): Job? = synchronized(pending) {
        if (System.currentTimeMillis() < holdUntilMs) return null // the service refused (quota, payment): wait
        val job = pending.firstOrNull { it is Job.Recording }
            ?: (if (partsAllowed()) pending.filterIsInstance<Job.Part>().maxByOrNull { partStartMs(it.file) } else null)
        job?.also { pending.remove(it) }
    }

    /** Memo Memory parts are a backup, not urgent: the app says when they may go out (Wi-Fi). */
    var mayRunMemoryNow: () -> Boolean = { true }
    /** Set after the speech service refuses for quota (HTTP 429): no parts until then. */
    @Volatile private var holdUntilMs = 0L

    private fun partsAllowed(): Boolean =
        System.currentTimeMillis() >= holdUntilMs && !MemoryBudget.overCap() && runCatching { mayRunMemoryNow() }.getOrDefault(true)

    /** Transcribes one finished Memo Memory part and appends it, with its time, to the day's transcript. */
    fun enqueuePart(meta: RecordingMeta, file: File) {
        if (queuedParts.add(file.absolutePath)) add(Job.Part(meta.id, file))
    }

    /** Queues every Memo Memory part that isn't transcribed yet (the queue doesn't survive app restarts). */
    fun resumePending() {
        val s = settingsStore.settings.value
        if (!s.autoTranscribe || s.transcriptionEngine == TranscriptionEngine.OFF) return
        recordings.recordings.value.filter { it.kind == RecordingKind.ALL_DAY }.sortedBy { it.startedAtMs }.forEach { meta ->
            recordings.untranscribedParts(meta).forEach { enqueuePart(meta, it) }
        }
    }

    private fun runPartJob(id: String, file: File) {
        try {
            transcribePart(id, file)
        } finally {
            queuedParts.remove(file.absolutePath)
        }
    }

    private fun transcribePart(id: String, file: File) {
        if (!file.exists()) return // uploaded and deleted meanwhile
        val s = settingsStore.settings.value
        val cancel = AtomicBoolean(false).also { cancelCurrent = it }
        val started = System.currentTimeMillis()
        val toCloud = s.transcriptionEngine == TranscriptionEngine.CLOUD
        var audioSec = file.length() / 2100 // Opus at 16 kbit/s
        if (toCloud) {
            val samples = runCatching { AudioDecoder.decode(file) }.getOrNull()
            if (samples == null && file.length() < 4000 || samples != null && samples.size < AudioDecoder.SAMPLE_RATE) {
                // Nothing in it (a part cut short): sending it only earns an error, every minute, for ever.
                runCatching { com.openmemo.glasses.data.DebugLog.line("APP", "Memory: ${file.name} is empty, skipped") }
                recordings.markPartTranscribed(id, file)
                return
            }
            if (samples != null) {
                audioSec = (samples.size / AudioDecoder.SAMPLE_RATE).toLong()
                val share = MemoryBudget.speechShare(samples)
                val quiet = share < MemoryBudget.MIN_SPEECH_SHARE
                runCatching {
                    com.openmemo.glasses.data.DebugLog.line("APP", "Memory: ${file.name} ${audioSec}s, speech ${(share * 100).toInt()}%" + if (quiet) " (quiet, not sent)" else "")
                }
                if (quiet) {
                    recordings.markPartTranscribed(id, file)
                    return
                }
            }
        }
        runCatching {
            if (toCloud) cloud(id, listOf(file), s.transcriptionCloud, s.transcriptionLanguage)
            else phone(id, listOf(file), s.transcriptionModelId, s.transcriptionLanguage, cancel)
        }.onSuccess { text ->
            if (toCloud) MemoryBudget.add(audioSec)
            setStatus(id, null)
            if (text.isNotBlank()) onBlockAdded?.invoke(id, recordings.appendTranscript(id, partStartMs(file), text.trim()))
            recordings.markPartTranscribed(id, file)
            Log.i(TAG, "$id ${file.name} transcribed in ${(System.currentTimeMillis() - started) / 1000}s: ${text.length} chars")
        }.onFailure { e ->
            Log.w(TAG, "$id ${file.name} transcription failed: ${e.message}")
            setStatus(id, "Transcription failed: ${e.message}")
            val http = Regex("HTTP (\\d{3})").find(e.message.orEmpty())?.groupValues?.get(1)?.toIntOrNull()
            when (http) {
                400, 413, 415, 422 -> {
                    // The service rejects this audio itself; asking again changes nothing.
                    runCatching { com.openmemo.glasses.data.DebugLog.line("APP", "Memory: ${file.name} rejected (${e.message?.take(120)}), skipped; audio kept") }
                    recordings.markPartTranscribed(id, file)
                    return@onFailure
                }
                401, 402, 403, 429 -> {
                    holdUntilMs = System.currentTimeMillis() + 60 * 60_000L
                    runCatching { com.openmemo.glasses.data.DebugLog.line("APP", "Memory: the speech service refused (HTTP $http); trying again in an hour (audio kept)") }
                }
                else -> runCatching { com.openmemo.glasses.data.DebugLog.line("APP", "Memory: ${file.name} failed: ${e.message?.take(120)}") }
            }
            if (e is java.io.IOException) retryLater()
        }
    }

    @Volatile private var retryScheduled = false

    /** Network or server trouble (no connection, HTTP errors): try the waiting parts again in a minute. */
    private fun retryLater() {
        if (retryScheduled) return
        retryScheduled = true
        scope.launch {
            kotlinx.coroutines.delay(RETRY_MS)
            retryScheduled = false
            resumePending()
        }
    }

    /** Memo Memory parts are named part-<epoch ms>.ogg after the moment they started. */
    private fun partStartMs(file: File) = file.nameWithoutExtension.substringAfter("part-").toLongOrNull() ?: file.lastModified()

    fun cancel(recordingId: String) {
        cancelCurrent?.set(true)
        setStatus(recordingId, null)
    }

    private fun runJob(id: String) {
        val meta = recordings.recordings.value.firstOrNull { it.id == id } ?: return setStatus(id, null)
        val parts = recordings.localParts(meta)
        if (parts.isEmpty()) return setStatus(id, "No audio on the phone to transcribe")
        val s = settingsStore.settings.value
        val longEnoughForCloud = s.cloudForLongerThanMin > 0 && meta.durationMs > s.cloudForLongerThanMin * 60_000L
        val useCloud = s.transcriptionEngine == TranscriptionEngine.CLOUD || longEnoughForCloud
        val cancel = AtomicBoolean(false).also { cancelCurrent = it }
        val started = System.currentTimeMillis()
        runCatching { if (useCloud) cloud(id, parts, s.transcriptionCloud, s.transcriptionLanguage, precise = true) else phone(id, parts, s.transcriptionModelId, s.transcriptionLanguage, cancel) }
            .onSuccess { text ->
                if (cancel.get()) return setStatus(id, null)
                recordings.attachTranscript(id, text.ifBlank { "(no speech found)" })
                setStatus(id, null)
                if (text.isNotBlank()) runCatching { onRecordingTranscribed?.invoke(meta, text) }
                    .onFailure { Log.w(TAG, "$id after-transcript step failed: ${it.message}") }
                Log.i(TAG, "$id transcribed (${if (useCloud) s.transcriptionCloud else s.transcriptionModelId}) in ${(System.currentTimeMillis() - started) / 1000}s")
            }
            .onFailure { e ->
                Log.w(TAG, "$id transcription failed: ${e.message}")
                setStatus(id, "Transcription failed: ${e.message}")
            }
    }

    private fun phone(id: String, parts: List<File>, modelId: String, language: String, cancel: AtomicBoolean): String {
        val model = models.find(modelId) ?: error("Choose a model in Settings → Recordings")
        check(models.isReady(modelId)) { "Download the ${model.name} model first (Settings → Recordings → Models)" }
        setStatus(id, "Loading ${model.name}…")
        val loadStart = System.currentTimeMillis()
        val ctx = WhisperNative.init(models.file(model).absolutePath)
        Log.i(TAG, "loaded ${model.id} in ${System.currentTimeMillis() - loadStart} ms")
        check(ctx != 0L) { "Couldn't load ${model.name}" }
        try {
            var offsetSec = 0
            return parts.mapIndexed { i, part ->
                val samples = AudioDecoder.decode(part)
                val listener = object : WhisperNative.Listener {
                    override fun onProgress(percent: Int) = setStatus(id, "Transcribing part ${i + 1}/${parts.size} · $percent%")
                    override fun isCancelled() = cancel.get()
                }
                setStatus(id, "Transcribing part ${i + 1}/${parts.size} · 0%")
                val partStart = System.currentTimeMillis()
                val bytes = WhisperNative.transcribe(ctx, samples, if (language == "auto") "" else language, threads, offsetSec, listener)
                    ?: error(if (cancel.get()) "Cancelled" else "Whisper failed")
                Log.i(TAG, "part ${i + 1}: ${samples.size / AudioDecoder.SAMPLE_RATE}s audio in ${System.currentTimeMillis() - partStart} ms ($threads threads)")
                offsetSec += samples.size / AudioDecoder.SAMPLE_RATE
                String(bytes, Charsets.UTF_8)
            }.joinToString("")
        } finally {
            WhisperNative.free(ctx)
        }
    }

    private fun cloud(id: String, parts: List<File>, provider: SpeechProvider, language: String, precise: Boolean = false): String {
        val s = settingsStore.settings.value
        val key = secrets.speechApiKey(provider)
        check(provider == SpeechProvider.CUSTOM || key.isNotEmpty()) { "Add your ${provider.label} key in Settings → AI service → Speech to text" }
        check(provider != SpeechProvider.CUSTOM || s.speechCustomUrl.isNotBlank()) { "Set the custom server address in Settings → AI service → Speech to text" }
        return parts.mapIndexed { i, part ->
            setStatus(id, "Sending part ${i + 1}/${parts.size} to ${provider.label}…")
            val text = CloudSpeechToText.transcribe(
                provider, s.speechCustomUrl, key, language, part.readBytes(),
                fileName = part.name, mime = com.openmemo.glasses.service.RecordingManager.audioMimeType(part), openAiModel = "gpt-4o-transcribe", precise = precise
            )
            if (parts.size > 1) "— Part ${i + 1} —\n$text\n" else text
        }.joinToString("\n")
    }

    private fun setStatus(id: String, text: String?) {
        _status.value = if (text == null) _status.value - id else _status.value + (id to text)
    }

    private companion object {
        const val TAG = "OpenMemoTranscribe"
        const val DEFAULT_THREADS = 4
        const val RETRY_MS = 60_000L
    }
}
