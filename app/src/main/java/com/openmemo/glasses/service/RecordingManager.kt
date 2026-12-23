package com.openmemo.glasses.service

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import com.openmemo.glasses.bluetooth.BluetoothMicRouter
import com.openmemo.glasses.bluetooth.GlassesTransport
import com.openmemo.glasses.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class RecordingKind(val wire: String) { MEETING("meeting"), ALL_DAY("all_day"), CALL("call") }

/** Persisted metadata of one recording (a meeting, or one day of all-day audio). */
data class RecordingMeta(
    val id: String,
    val kind: RecordingKind,
    val title: String,
    val startedAtMs: Long,
    val durationMs: Long = 0,
    val partCount: Int = 0,
    val finished: Boolean = false,
    val uploadedParts: Int = 0,
    val uploadError: String? = null,
    val summary: String? = null,
    val transcript: String? = null,
    /** What the AI judged worth keeping ("- [HH:mm] …" lines); kept after the raw transcript is removed. */
    val notes: String? = null
)

data class ActiveRecording(
    val id: String,
    val kind: RecordingKind,
    val title: String,
    val startedAtMs: Long,
    val micLabel: String,
    val pausedForListening: Boolean = false
)

/**
 * Records meetings and (optional) all-day audio in parts, inside the app process.
 * Runs under GlassesForegroundService, which holds the microphone foreground-service type, so
 * recording can start from a glasses button while the phone stays in the pocket.
 */
class RecordingManager(
    private val context: Context,
    private val settingsStore: SettingsStore,
    transport: GlassesTransport
) {
    /** All-day audio from the glasses' own microphone ("Memo Memory"), when that's the all-day source. */
    private val glassesMemory = GlassesMemoryRecorder(context, transport)
    val memoryState: StateFlow<MemoryState> get() = glassesMemory.state
    /** Collects what the glasses stored in their own memory and frees their space. */
    @Suppress("unused")
    private val storedDownloader = StoredRecordingsDownloader(context, transport, this)

    init {
        glassesMemory.onCallRecorded = { startMs, file, durationMs -> importPart(1, startMs, file, durationMs) }
    }

    /**
     * Notes the minutes in which the phone played music, a podcast or a video while Memo Memory recorded
     * (media.txt in the day's folder, one minute per line), so the notes can ignore what the media said.
     */
    private suspend fun watchMedia() {
        val audio = context.getSystemService(android.media.AudioManager::class.java)
        var lastMinute = 0L
        while (true) {
            delay(5_000L)
            val rec = _active.value ?: continue
            if (rec.kind != RecordingKind.ALL_DAY || !audio.isMusicActive) continue
            val minute = System.currentTimeMillis() / 60_000L
            if (minute == lastMinute) continue
            lastMinute = minute
            File(dirOf(rec.id).apply { mkdirs() }, MEDIA_LIST).appendText("$minute\n")
        }
    }

    /** Percent of the minutes from [fromMs] to [toMs] in which the phone played media (see [watchMedia]). */
    fun mediaPercent(recordingId: String, fromMs: Long, toMs: Long): Int {
        val f = File(dirOf(recordingId), MEDIA_LIST)
        if (!f.exists() || toMs <= fromMs) return 0
        val from = fromMs / 60_000L
        val to = toMs / 60_000L
        val active = f.readLines().mapNotNull { it.toLongOrNull() }.count { it in from..to }
        return (active * 100 / (to - from + 1)).toInt().coerceAtMost(100)
    }
    /** A recorded call was filed: the moment to write down who it was with. */
    var onCallFiled: ((meta: RecordingMeta) -> Unit)? = null

    /** Called for every finished part (upload it). */
    var onPartFinished: ((meta: RecordingMeta, file: File, part: Int, lastPart: Boolean, partDurationMs: Long) -> Unit)? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        scope.launch { watchMedia() } // after [scope] exists
    }
    private val rootDir = (context.getExternalFilesDir("recordings") ?: File(context.filesDir, "recordings")).apply { mkdirs() }

    private val _active = MutableStateFlow<ActiveRecording?>(null)
    val active: StateFlow<ActiveRecording?> = _active.asStateFlow()

    private val _recordings = MutableStateFlow(loadAll())
    val recordings: StateFlow<List<RecordingMeta>> = _recordings.asStateFlow()

    private var loopJob: Job? = null
    /** Wakes the record loop whenever [_active] changes (stop, pause, resume, switch). */
    private val wake = Channel<Unit>(Channel.CONFLATED)

    private class ClosedPart(val file: File, val part: Int, val durationMs: Long)

    /** Starts all-day recording on app start if the user enabled it. */
    fun restoreAllDay() {
        deleteOldAudio()
        if (settingsStore.settings.value.allDayEnabled && _active.value == null) startAllDay()
    }

    fun startMeeting(title: String? = null) {
        if (_active.value?.kind == RecordingKind.MEETING) return
        val now = System.currentTimeMillis()
        val id = "meeting-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))
        val name = title?.takeIf { it.isNotBlank() } ?: ("Meeting " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(now)))
        saveMeta(RecordingMeta(id, RecordingKind.MEETING, name, now))
        start(ActiveRecording(id, RecordingKind.MEETING, name, now, micLabel(settingsStore.settings.value.meetingUseGlassesMic)))
    }

    /** Stops a meeting (and returns to all-day recording if that is enabled). */
    fun stopMeeting() {
        if (_active.value?.kind != RecordingKind.MEETING) return
        setActive(null)
        restoreAllDay()
    }

    fun toggleMeeting() = if (_active.value?.kind == RecordingKind.MEETING) stopMeeting() else startMeeting()

    fun setAllDayEnabled(enabled: Boolean) {
        settingsStore.update { it.copy(allDayEnabled = enabled) }
        val current = _active.value
        if (enabled && current == null) startAllDay()
        if (!enabled && current?.kind == RecordingKind.ALL_DAY) setActive(null)
    }

    /** Frees the microphone for a voice command. Call [resumeAfterListening] (or stop) afterwards. */
    suspend fun pauseForListening() {
        val current = _active.value ?: return
        glassesMemory.pauseForVoice() // no-op unless Memo Memory records with the glasses' own mic
        setActive(current.copy(pausedForListening = true))
        withTimeoutOrNull(3_000L) { while (recorder != null) delay(50) }
    }

    fun resumeAfterListening() {
        val current = _active.value ?: return
        glassesMemory.resumeAfterVoice()
        if (current.pausedForListening) setActive(current.copy(pausedForListening = false))
    }

    /**
     * Saves a day's notes (empty = nothing worth keeping yet) in its metadata and as notes.md next to the audio,
     * a plain file an external storage sync (e.g. Google Drive) can pick up later.
     */
    @Synchronized
    fun setNotes(recordingId: String, notes: String) {
        File(File(rootDir, recordingId), "notes.md").writeText(notes)
        updateMeta(recordingId) { it.copy(notes = notes) }
    }

    /** Adds note lines to a day, keeping them in time order ("- [HH:mm]" sorts as text). */
    @Synchronized
    fun appendNotes(recordingId: String, lines: List<String>) {
        if (lines.isEmpty()) return
        val current = metaOf(recordingId)?.notes.orEmpty().lines().filter { it.isNotBlank() }
        setNotes(recordingId, (current + lines).sortedBy { it.take(10) }.joinToString("\n"))
    }

    fun attachSummary(recordingId: String, summary: String) =
        updateMeta(recordingId) { it.copy(summary = summary) }

    /** Saves the transcript in the recording's metadata and as transcript.txt next to the audio. */
    /**
     * Files a recording downloaded from the glasses' memory: Memo Memory audio ([storedType] 2) joins the
     * day it was recorded on, a phone call ([storedType] 1) becomes its own recording. Then it's uploaded
     * and transcribed like any finished part.
     */
    @Synchronized
    fun importPart(storedType: Int, startedAtMs: Long, file: File, durationMs: Long) {
        val day = Date(startedAtMs)
        val call = storedType == 1
        val id = if (call) "call-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(day)
        else "allday-" + SimpleDateFormat("yyyyMMdd", Locale.US).format(day)
        if (metaOf(id) == null) {
            val title = if (call) "Call " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(day)
            else SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(day)
            saveMeta(RecordingMeta(id, if (call) RecordingKind.CALL else RecordingKind.ALL_DAY, title, startedAtMs))
        }
        val target = File(File(rootDir, id).apply { mkdirs() }, "part-$startedAtMs.ogg")
        check(file.renameTo(target)) { "could not move ${file.name} into $id" }
        val meta = updateMeta(id) { it.copy(partCount = it.partCount + 1, durationMs = it.durationMs + durationMs, finished = call) }
        Log.i(TAG, "imported ${durationMs / 1000}s from the glasses into $id")
        if (call) onCallFiled?.invoke(meta)
        onPartFinished?.invoke(meta, target, meta.partCount, call, durationMs)
    }

    /** Memo Memory parts not transcribed yet (survives restarts; the part being recorded is left out). */
    fun untranscribedParts(meta: RecordingMeta): List<File> {
        val done = File(File(rootDir, meta.id), TRANSCRIBED_LIST).takeIf { it.exists() }?.readLines()?.toSet().orEmpty()
        return localParts(meta).filter { it.name !in done && it != glassesMemory.currentFile }
    }

    @Synchronized
    fun markPartTranscribed(recordingId: String, part: File) =
        File(File(rootDir, recordingId), TRANSCRIBED_LIST).appendText(part.name + "\n")

    /** The speech service will not take this audio: don't send it again, and don't delete it. */
    @Synchronized
    fun markPartRejected(recordingId: String, part: File) {
        markPartTranscribed(recordingId, part)
        File(File(rootDir, recordingId), REJECTED_LIST).appendText(part.name + "\n")
    }

    private fun rejectedParts(recordingId: String): Set<String> =
        File(File(rootDir, recordingId), REJECTED_LIST).takeIf { it.exists() }?.readLines()?.toSet().orEmpty()

    fun wasRejected(recordingId: String) = rejectedParts(recordingId).isNotEmpty()

    /** What Memo Memory captured on a day, part by part. */
    fun coverage(dayId: String): List<DayCoverage.Stretch> =
        File(dirOf(dayId), DayCoverage.FILE).takeIf { it.exists() }?.let { DayCoverage.parse(it.readText()) }.orEmpty()

    /** Start times of a day's parts that still wait to be transcribed. */
    fun waitingPartStarts(dayId: String): List<Long> = metaOf(dayId)?.let(::untranscribedParts).orEmpty()
        .mapNotNull { it.nameWithoutExtension.substringAfter("part-").toLongOrNull() }

    /** Appends "[HH:mm] text" to a day's transcript (Memo Memory notes, part by part). */
    @Synchronized
    fun appendTranscript(recordingId: String, startedAtMs: Long, text: String): String {
        val line = "[" + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(startedAtMs)) + "] " + text
        // Parts are transcribed newest first: keep the day's blocks in time order ("[HH:mm]" sorts as text).
        val blocks = metaOf(recordingId)?.transcript.orEmpty().split("\n\n").filter { it.isNotBlank() } + line
        attachTranscript(recordingId, blocks.sortedBy { it.take(7) }.joinToString("\n\n"))
        return line
    }

    fun attachTranscript(recordingId: String, transcript: String) {
        File(File(rootDir, recordingId), "transcript.txt").writeText(transcript)
        updateMeta(recordingId) { it.copy(transcript = transcript) }
    }

    fun markPartUploaded(recordingId: String) =
        updateMeta(recordingId) { it.copy(uploadedParts = it.uploadedParts + 1, uploadError = null) }

    fun markUploadError(recordingId: String, error: String) =
        updateMeta(recordingId) { it.copy(uploadError = error) }

    fun delete(meta: RecordingMeta) {
        if (_active.value?.id == meta.id) return
        File(rootDir, meta.id).deleteRecursively()
        _recordings.value = _recordings.value.filter { it.id != meta.id }
    }

    private fun allDayId(timeMs: Long) = "allday-" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(timeMs))

    /** Each day gets its own all-day recording: after midnight the next part goes into the new day. */
    private fun startNewDayIfNeeded(rec: ActiveRecording) {
        if (rec.kind == RecordingKind.ALL_DAY && _active.value?.id == rec.id && rec.id != allDayId(System.currentTimeMillis())) {
            Log.i(TAG, "new day: closing ${rec.id}")
            startAllDay()
        }
    }

    private fun startAllDay() {
        val now = System.currentTimeMillis()
        val id = allDayId(now)
        val existing = _recordings.value.firstOrNull { it.id == id }
        if (existing == null) {
            val title = SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(now))
            saveMeta(RecordingMeta(id, RecordingKind.ALL_DAY, title, now))
        }
        val source = if (settingsStore.settings.value.allDayUseGlassesMic) "Glasses (Memo Memory)" else "Phone mic"
        start(ActiveRecording(id, RecordingKind.ALL_DAY, existing?.title ?: id, now, source))
    }

    private fun setActive(value: ActiveRecording?) {
        _active.value = value
        wake.trySend(Unit)
    }

    private fun start(rec: ActiveRecording) {
        val previous = loopJob
        setActive(rec)
        // The previous loop sees the id change, closes its part and exits before we take the mic.
        loopJob = scope.launch {
            previous?.join()
            recordLoop(rec)
        }
    }

    /**
     * Records parts until [_active] no longer points at [rec]. A part closed for a voice command is
     * held back until we know whether the recording resumes (not last) or was stopped (last part).
     */
    private suspend fun recordLoop(rec: ActiveRecording) {
        val s = settingsStore.settings.value
        val glassesMic = if (rec.kind == RecordingKind.MEETING) s.meetingUseGlassesMic else s.allDayUseGlassesMic
        val chunkMs = s.recorderChunkMinutes.coerceIn(1, 60) * 60_000L
        if (rec.kind == RecordingKind.ALL_DAY && s.allDayUseGlassesMic) return glassesMemoryLoop(rec, chunkMs)
        var held: ClosedPart? = null
        while (true) {
            val current = _active.value
            if (current == null || current.id != rec.id) {
                held?.let { emitPart(rec, it, lastPart = true) }
                return
            }
            if (current.pausedForListening) {
                wake.receive()
                continue
            }
            held?.let { emitPart(rec, it, lastPart = false) }
            held = null
            val closed = recordOnePart(rec, glassesMic, chunkMs, current) ?: return
            startNewDayIfNeeded(rec)
            val after = _active.value
            when {
                after == null || after.id != rec.id -> { emitPart(rec, closed, lastPart = true); return }
                after.pausedForListening -> held = closed
                else -> emitPart(rec, closed, lastPart = false)
            }
        }
    }

    /** Records until the chunk length passes or [_active] changes. Null if the mic could not start. */
    private suspend fun recordOnePart(rec: ActiveRecording, glassesMic: Boolean, chunkMs: Long, current: ActiveRecording): ClosedPart? {
        val part = metaOf(rec.id)!!.partCount + 1
        val file = File(File(rootDir, rec.id), "part%03d.m4a".format(part))
        if (!startPart(file, glassesMic)) {
            updateMeta(rec.id) { it.copy(uploadError = "Microphone unavailable") }
            if (_active.value?.id == rec.id) setActive(null)
            return null
        }
        val startedAt = System.currentTimeMillis()
        withTimeoutOrNull(chunkMs) { while (_active.value == current) wake.receive() }
        stopPart()
        val durationMs = System.currentTimeMillis() - startedAt
        updateMeta(rec.id) { it.copy(partCount = part, durationMs = it.durationMs + durationMs) }
        return ClosedPart(file, part, durationMs)
    }

    /**
     * All-day recording from the glasses' own microphone: parts rotate every [chunkMs]. Voice commands
     * don't pause it (it doesn't use the phone's mic). Parts without audio (glasses not worn) are dropped.
     */
    private suspend fun glassesMemoryLoop(rec: ActiveRecording, chunkMs: Long) {
        var part = metaOf(rec.id)!!.partCount + 1
        var file = memoryFile(rec.id)
        glassesMemory.start(file)
        glassesMemory.takeMainState()
        var partStart = System.currentTimeMillis()
        while (true) {
            withTimeoutOrNull(chunkMs) { while (_active.value?.id == rec.id) wake.receive() }
            startNewDayIfNeeded(rec)
            val stopped = _active.value?.id != rec.id
            val closedFile = file
            val packets = if (stopped) glassesMemory.stop() else {
                file = memoryFile(rec.id)
                glassesMemory.rotate(file)
            }
            val partEnd = System.currentTimeMillis()
            val stretch = DayCoverage.Stretch(partStart, partEnd, packets * 20L, glassesMemory.takeMainState())
            partStart = partEnd
            runCatching { File(dirOf(rec.id).apply { mkdirs() }, DayCoverage.FILE).appendText(DayCoverage.line(stretch) + "\n") }
            com.openmemo.glasses.data.DebugLog.line("APP", "Memory: ${closedFile.name} got ${stretch.audioMs / 1000}s of audio in " +
                "${(stretch.endMs - stretch.startMs) / 1000}s (mostly ${stretch.state.lowercase()})")
            if (packets == 0) {
                closedFile.delete()
            } else {
                val durationMs = packets * 20L
                updateMeta(rec.id) { it.copy(partCount = part, durationMs = it.durationMs + durationMs) }
                emitPart(rec, ClosedPart(closedFile, part, durationMs), lastPart = stopped)
                part++
            }
            if (stopped) return
        }
    }

    /** Time-named (sorts in order, never collides with parts left from an earlier run). */
    private fun memoryFile(recordingId: String) =
        File(File(rootDir, recordingId).apply { mkdirs() }, "part-${System.currentTimeMillis()}.ogg")

    /**
     * Frees storage: audio older than [KEEP_AUDIO_DAYS] is deleted once its text is saved (the transcript
     * stays). Audio that hasn't been transcribed yet is kept until it is.
     */
    /** Asked before a file is deleted to free space; external storage keeps it until it has a copy. */
    @Volatile var mayDelete: (File) -> Boolean = { true }

    fun deleteOldAudio() {
        val cutoff = System.currentTimeMillis() - KEEP_AUDIO_DAYS * 24 * 3600_000L
        var freed = 0L
        for (meta in _recordings.value) {
            val old = localParts(meta).filter { it.lastModified() < cutoff }
            val transcribed = when {
                meta.kind == RecordingKind.ALL_DAY -> rejectedParts(meta.id).let { bad -> old.filter { it.name !in bad } } - untranscribedParts(meta).toSet()
                meta.transcript != null -> old
                else -> emptyList()
            }
            transcribed.filter { mayDelete(it) }.forEach { freed += it.length(); it.delete() }
        }
        if (freed > 0) Log.i(TAG, "deleted ${freed / 1_000_000} MB of transcribed audio older than $KEEP_AUDIO_DAYS days")
        // A day's raw transcript is short-term: once its notes are made, only the notes stay.
        val rawCutoff = System.currentTimeMillis() - KEEP_RAW_TRANSCRIPT_DAYS * 24 * 3600_000L
        _recordings.value.filter { it.kind == RecordingKind.ALL_DAY && it.startedAtMs < rawCutoff && it.notes != null && it.transcript != null }
            .filter { mayDelete(File(File(rootDir, it.id), "transcript.txt")) }
            .forEach { day ->
                File(File(rootDir, day.id), "transcript.txt").delete()
                updateMeta(day.id) { it.copy(transcript = null) }
                Log.i(TAG, "removed the raw transcript of ${day.id}; its notes stay")
            }
    }

    private fun emitPart(rec: ActiveRecording, closed: ClosedPart, lastPart: Boolean) {
        deleteOldAudio()
        // All-day recordings are summarized by schedule on the service, never "finished".
        val last = lastPart && rec.kind == RecordingKind.MEETING
        val meta = if (last) updateMeta(rec.id) { it.copy(finished = true) } else metaOf(rec.id)!!
        onPartFinished?.invoke(meta, closed.file, closed.part, last, closed.durationMs)
    }

    // --- MediaRecorder -------------------------------------------------------------------------

    @Volatile
    private var recorder: MediaRecorder? = null
    private var usingGlassesMic = false

    private fun startPart(file: File, glassesMic: Boolean): Boolean {
        file.parentFile!!.mkdirs()
        usingGlassesMic = glassesMic && BluetoothMicRouter.acquireGlassesMic(context)
        val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        return try {
            r.setAudioSource(if (usingGlassesMic) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(16_000)
            r.setAudioEncodingBitRate(32_000)
            r.setOutputFile(file.absolutePath)
            r.prepare()
            r.start()
            recorder = r
            Log.i(TAG, "recording ${file.name} (glassesMic=$usingGlassesMic)")
            true
        } catch (e: Exception) {
            Log.e(TAG, "recorder start failed: ${e.message}")
            r.release()
            releaseMic()
            false
        }
    }

    private fun stopPart() {
        val r = recorder ?: return
        recorder = null
        runCatching { r.stop() }.onFailure { Log.w(TAG, "recorder stop: ${it.message}") }
        r.release()
        releaseMic()
    }

    private fun releaseMic() {
        if (usingGlassesMic) BluetoothMicRouter.releaseGlassesMic(context)
        usingGlassesMic = false
    }

    /** Audio parts still on the phone (uploaded parts are deleted after upload). */
    fun localParts(meta: RecordingMeta): List<File> =
        File(rootDir, meta.id).listFiles { f -> f.name.startsWith("part") && (f.name.endsWith(".m4a") || f.name.endsWith(".ogg")) }.orEmpty().sortedBy { it.name }

    /** Copies the recording's audio to Music/OpenMemo, where file managers and players see it. Returns the folder. */
    fun saveToPhone(meta: RecordingMeta): String {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) { "Needs Android 10 or newer" }
        val parts = localParts(meta)
        check(parts.isNotEmpty()) { "No audio left on the phone (already uploaded)" }
        val folder = "Music/OpenMemo"
        parts.forEach { part ->
            val name = if (parts.size == 1) "${meta.id}.${part.extension}" else "${meta.id}-${part.name}"
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Audio.Media.DISPLAY_NAME, name)
                put(android.provider.MediaStore.Audio.Media.MIME_TYPE, audioMimeType(part))
                put(android.provider.MediaStore.Audio.Media.RELATIVE_PATH, folder)
                put(android.provider.MediaStore.Audio.Media.TITLE, meta.title)
            }
            val uri = context.contentResolver.insert(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)!!
            context.contentResolver.openOutputStream(uri)!!.use { out -> part.inputStream().use { it.copyTo(out) } }
        }
        return folder
    }

    private fun micLabel(glasses: Boolean) = if (glasses) "Glasses mic" else "Phone mic"

    // --- Metadata --------------------------------------------------------------------------------

    /** Folder of one recording (audio parts, transcript, notes, the day's timeline). */
    fun dirOf(id: String) = File(rootDir, id)

    private fun metaOf(id: String) = _recordings.value.firstOrNull { it.id == id }

    @Synchronized
    private fun updateMeta(id: String, transform: (RecordingMeta) -> RecordingMeta): RecordingMeta {
        val updated = transform(metaOf(id)!!)
        saveMeta(updated)
        return updated
    }

    @Synchronized
    private fun saveMeta(meta: RecordingMeta) {
        val dir = File(rootDir, meta.id).apply { mkdirs() }
        File(dir, "meta.json").writeText(toJson(meta).toString())
        val others = _recordings.value.filter { it.id != meta.id }
        _recordings.value = (others + meta).sortedByDescending { it.startedAtMs }
    }

    private fun loadAll(): List<RecordingMeta> =
        rootDir.listFiles { f -> f.isDirectory }.orEmpty()
            .mapNotNull { dir -> File(dir, "meta.json").takeIf { it.exists() }?.let { fromJson(JSONObject(it.readText())) } }
            .sortedByDescending { it.startedAtMs }

    private fun toJson(m: RecordingMeta) = JSONObject()
        .put("id", m.id).put("kind", m.kind.name).put("title", m.title).put("startedAtMs", m.startedAtMs)
        .put("durationMs", m.durationMs).put("partCount", m.partCount).put("finished", m.finished)
        .put("uploadedParts", m.uploadedParts).put("uploadError", m.uploadError).put("summary", m.summary).put("transcript", m.transcript).put("notes", m.notes)

    private fun fromJson(o: JSONObject) = RecordingMeta(
        id = o.getString("id"),
        kind = RecordingKind.valueOf(o.getString("kind")),
        title = o.getString("title"),
        startedAtMs = o.getLong("startedAtMs"),
        durationMs = o.optLong("durationMs"),
        partCount = o.optInt("partCount"),
        // A meeting interrupted by a crash is closed on next start so its parts still upload.
        finished = o.optBoolean("finished") || RecordingKind.valueOf(o.getString("kind")) == RecordingKind.MEETING,
        uploadedParts = o.optInt("uploadedParts"),
        uploadError = o.optString("uploadError").takeIf { o.has("uploadError") && it.isNotEmpty() },
        summary = o.optString("summary").takeIf { o.has("summary") && it.isNotEmpty() },
        transcript = o.optString("transcript").takeIf { o.has("transcript") && it.isNotEmpty() },
        notes = if (o.has("notes") && !o.isNull("notes")) o.getString("notes") else null
    )

    companion object {
        const val TAG = "OpenMemoRecorder"
        /** Days to keep a recording's audio after its text is saved. */
        const val KEEP_AUDIO_DAYS = 7
        /** Days to keep a day's raw transcript after its notes are made. */
        const val KEEP_RAW_TRANSCRIPT_DAYS = 7
        private const val TRANSCRIBED_LIST = "transcribed-parts.txt"
        private const val REJECTED_LIST = "rejected-parts.txt"
        private const val MEDIA_LIST = "media.txt"

        /** Meetings are AAC (.m4a); all-day audio from the glasses is Ogg Opus (.ogg). */
        fun audioMimeType(file: File) = if (file.extension == "ogg") "audio/ogg" else "audio/mp4"

    }
}
