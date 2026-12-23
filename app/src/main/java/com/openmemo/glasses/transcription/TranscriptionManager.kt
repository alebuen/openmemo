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
                    null -> kotlinx.coroutines.withTimeoutOrNull(IDLE_CHECK_MS) { wake.receive() }
                    is Job.Recording -> {
                        runCatching { runJob(job.id) }.onFailure { Log.w(TAG, "${job.id}: ${it.message}") }
                        runningRecording = null
                    }
                    is Job.Part -> runCatching { runPartJob(job.id, job.file) }.onFailure { Log.w(TAG, "${job.file.name}: ${it.message}") }
                }
            }
        }
    }

    @Volatile private var runningRecording: String? = null
    /** Recordings the user stopped: not picked up again on their own. */
    private val cancelled = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    /** Failed jobs (recording id or part path): how often, and when they may run again. */
    private val failures = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val retryAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun enqueue(meta: RecordingMeta) {
        cancelled.remove(meta.id)
        retryAt.remove(meta.id)
        addRecording(meta.id)
    }

    private fun addRecording(id: String) {
        val known = synchronized(pending) { runningRecording == id || pending.any { it is Job.Recording && it.id == id } }
        if (known) { wake.trySend(Unit); return }
        setStatus(id, "Waiting to transcribe")
        add(Job.Recording(id))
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
        val now = System.currentTimeMillis()
        if (now < holdUntilMs) return null // the service refused (quota, payment): wait
        fun ready(key: String) = (retryAt[key] ?: 0L) <= now
        val job = pending.firstOrNull { it is Job.Recording && ready(it.id) }
            ?: (if (partsAllowed()) pending.filterIsInstance<Job.Part>().filter { ready(it.file.absolutePath) }.maxByOrNull { partStartMs(it.file) } else null)
        if (job is Job.Recording) runningRecording = job.id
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

    /**
     * Queues every Memo Memory part that isn't transcribed yet, and the calls and meetings of the last days
     * that never got their text (the queue doesn't survive app restarts, and a request can fail).
     */
    fun resumePending() {
        val s = settingsStore.settings.value
        if (!s.autoTranscribe || s.transcriptionEngine == TranscriptionEngine.OFF) return
        recordings.recordings.value.filter { it.kind == RecordingKind.ALL_DAY }.sortedBy { it.startedAtMs }.forEach { meta ->
            recordings.untranscribedParts(meta).forEach { enqueuePart(meta, it) }
        }
        val since = System.currentTimeMillis() - RecordingManager.KEEP_AUDIO_DAYS * 24 * 3600_000L
        recordings.recordings.value.filter {
            it.kind != RecordingKind.ALL_DAY && it.finished && it.transcript == null && it.startedAtMs >= since &&
                it.id != recordings.active.value?.id && it.id !in cancelled && !recordings.wasRejected(it.id) &&
                recordings.localParts(it).isNotEmpty()
        }.sortedBy { it.startedAtMs }.forEach { addRecording(it.id) }
    }

    /** Notes a failed job: held an hour when the service refuses the account, else tried again, each time later. */
    private fun failed(key: String, what: String, e: Throwable) {
        val refused = com.openmemo.glasses.ai.CloudSpeechToText.refusesAccount(e.message)
        val n = (failures[key] ?: 0) + 1
        failures[key] = n
        if (refused) {
            holdUntilMs = System.currentTimeMillis() + 60 * 60_000L
            log("the speech service refused (${e.message?.take(140)}); trying again in an hour (audio kept)")
        } else {
            val wait = (RETRY_MS shl (n - 1).coerceAtMost(6)).coerceAtMost(60 * 60_000L)
            retryAt[key] = System.currentTimeMillis() + wait
            log("$what failed (${e.message?.take(140)}); try ${n + 1} in ${wait / 60_000} min")
        }
        retryLater()
    }

    private fun worked(key: String) { failures.remove(key); retryAt.remove(key) }

    private fun log(text: String) = runCatching { com.openmemo.glasses.data.DebugLog.line("APP", "Transcription: $text") }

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
            val levels = runCatching { AudioDecoder.levels(file) }.getOrNull()
            val ms = (levels?.size ?: 0).toLong() * AudioDecoder.LEVEL_MS
            if (levels == null && file.length() < 4000 || levels != null && ms < 1_000L) {
                // Nothing in it (a part cut short): sending it only earns an error, every minute, for ever.
                log("${file.name} is empty, skipped")
                recordings.markPartTranscribed(id, file)
                return
            }
            if (levels != null) {
                audioSec = ms / 1000
                val share = MemoryBudget.speechShare(levels)
                val quiet = share < MemoryBudget.MIN_SPEECH_SHARE
                log("${file.name} ${audioSec}s, speech ${(share * 100).toInt()}%" + if (quiet) " (quiet, not sent)" else "")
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
            worked(file.absolutePath)
            setStatus(id, null)
            if (text.isNotBlank()) onBlockAdded?.invoke(id, recordings.appendTranscript(id, partStartMs(file), text.trim()))
            recordings.markPartTranscribed(id, file)
            Log.i(TAG, "$id ${file.name} transcribed in ${(System.currentTimeMillis() - started) / 1000}s: ${text.length} chars")
        }.onFailure { e ->
            Log.w(TAG, "$id ${file.name} transcription failed: ${e.message}")
            setStatus(id, "Transcription failed: ${e.message}")
            if (com.openmemo.glasses.ai.CloudSpeechToText.rejectsAudio(e.message)) {
                // The service rejects this audio itself; asking again changes nothing.
                log("${file.name} rejected (${e.message?.take(140)}), skipped; audio kept")
                recordings.markPartRejected(id, file)
            } else failed(file.absolutePath, file.name, e)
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
        cancelled.add(recordingId)
        synchronized(pending) { pending.removeAll { it is Job.Recording && it.id == recordingId } }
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
                worked(id)
                if (useCloud) MemoryBudget.add(meta.durationMs / 1000, precise = true)
                recordings.attachTranscript(id, text.ifBlank { "(no speech found)" })
                setStatus(id, null)
                if (text.isNotBlank()) runCatching { onRecordingTranscribed?.invoke(meta, text) }
                    .onFailure { Log.w(TAG, "$id after-transcript step failed: ${it.message}") }
                Log.i(TAG, "$id transcribed (${if (useCloud) s.transcriptionCloud else s.transcriptionModelId}) in ${(System.currentTimeMillis() - started) / 1000}s")
            }
            .onFailure { e ->
                Log.w(TAG, "$id transcription failed: ${e.message}")
                setStatus(id, "Transcription failed: ${e.message}")
                if (cancel.get()) return@onFailure
                if (com.openmemo.glasses.ai.CloudSpeechToText.rejectsAudio(e.message)) {
                    log("$id rejected (${e.message?.take(140)}); audio kept")
                    parts.forEach { recordings.markPartRejected(id, it) }
                } else failed(id, id, e)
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
        const val IDLE_CHECK_MS = 60_000L
    }
}
