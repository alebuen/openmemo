package com.openmemo.glasses.service

import android.content.Context
import android.util.Log
import com.openmemo.glasses.bluetooth.ConnectionState
import com.openmemo.glasses.bluetooth.GlassesEvent
import com.openmemo.glasses.bluetooth.GlassesTransport
import com.openmemo.glasses.bluetooth.RecordChannel
import com.openmemo.glasses.bluetooth.RecordPacketParser
import com.openmemo.glasses.protocol.MemoProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

enum class MemoryState(val label: String) {
    OFF("Off"),
    CONNECTING("Waiting for the glasses"),
    WAITING("Waiting for you to wear the glasses"),
    RECORDING("Recording")
}

/**
 * Our replacement for the official app's "Memo Memory": the glasses record with their own microphone
 * (long recording) and stream Opus over [RecordChannel]; we write it into Ogg Opus part files.
 * Verified on MemoMind One (docs/LONG_RECORDING.md):
 *  - open the audio channel first, then heartbeat + 0x01/0x32 = 1; otherwise the glasses don't record;
 *  - 0x01/0x3C reports whether they actually record; audio arrives in batches, the rest right after 0x32 = 0.
 * The glasses record only while worn, so recording is re-enabled when they're put on again.
 */
class GlassesMemoryRecorder(context: Context, private val transport: GlassesTransport) {
    private val audioManager = context.getSystemService(android.media.AudioManager::class.java)
    /** A phone call's audio was captured (Ogg Opus [file], started at [startMs]). */
    var onCallRecorded: ((startMs: Long, file: File, durationMs: Long) -> Unit)? = null
    /**
     * While audio comes in the phone must not sleep: asleep it answers the glasses late and our own timers stretch
     * (parts of 10 minutes took up to 20). Released by itself if nothing renews it.
     */
    private val wakeLock = context.getSystemService(android.os.PowerManager::class.java)
        .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "OpenMemo:memory").apply { setReferenceCounted(false) }
    @Volatile private var awakeSince = 0L

    private fun stayAwake() {
        val now = System.currentTimeMillis()
        if (wakeLock.isHeld && now - awakeSince < AWAKE_RENEW_MS) return
        awakeSince = now
        runCatching { wakeLock.acquire(AWAKE_MS) }
    }

    private fun maySleep() {
        if (!inCall && wakeLock.isHeld) runCatching { wakeLock.release() }
    }

    /** Time spent in each [MemoryState] since [takeMainState] was last asked. */
    private val stateMs = LongArray(MemoryState.entries.size)
    private var stateSince = System.currentTimeMillis()

    private fun countState() = synchronized(stateMs) {
        val now = System.currentTimeMillis()
        stateMs[_state.value.ordinal] += now - stateSince
        stateSince = now
    }

    /** The state the recorder was in most of the time since the last call. */
    fun takeMainState(): String = synchronized(stateMs) {
        countState()
        val main = MemoryState.entries.maxByOrNull { stateMs[it.ordinal] } ?: MemoryState.OFF
        stateMs.fill(0L)
        main.name
    }

    private val callsDir = (context.getExternalFilesDir("stored") ?: File(context.filesDir, "stored")).apply { mkdirs() }
    @Volatile private var inCall = false
    private var callWriter: OggOpusWriter? = null
    private var callFile: File? = null
    private var callStartMs = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val channel = RecordChannel(context, RecordChannel.LIVE_AUDIO)
    private val lock = Any()
    private var writer: OggOpusWriter? = null
    private var writerFile: File? = null

    /** The Memo Memory part file being written right now (not finished, don't transcribe it yet). */
    val currentFile: File? get() = synchronized(lock) { writerFile }
    private var channelJob: Job? = null
    @Volatile private var wanted = false
    @Volatile private var glassesRecording = false
    @Volatile private var lastFrameAt = 0L
    @Volatile private var paused = false

    private val _state = MutableStateFlow(MemoryState.OFF)
    val state: StateFlow<MemoryState> = _state.asStateFlow()

    init {
        scope.launch { followConnection() }
        scope.launch { followGlassesEvents() }
    }

    /** Starts recording into [file] (Ogg Opus). */
    fun start(file: File) {
        synchronized(lock) { writer = OggOpusWriter(file); writerFile = file }
        wanted = true
        updateState()
        if (transport.status.value.state == ConnectionState.CONNECTED) openChannel()
    }

    /** Continues in [file] and closes the previous one. Returns the number of 20 ms packets it got. */
    fun rotate(file: File): Int = synchronized(lock) {
        val old = writer
        writer = OggOpusWriter(file)
        writerFile = file
        old?.close()
        old?.packets ?: 0
    }

    /**
     * Frees the glasses' microphone for a voice command: while they record for Memo Memory, their
     * Bluetooth headset mic is silent. The channel and file stay open, so the flushed audio is kept.
     */
    suspend fun pauseForVoice() {
        if (!wanted || !channel.isOpen) return
        paused = true
        transport.sendAckTracked(MemoProtocol.setLongRecording(false))
        // The glasses hand their mic to the Bluetooth headset link only after their recording has stopped.
        withTimeoutOrNull(3_000L) { while (glassesRecording) delay(100L) }
        Log.i(TAG, "paused for a voice command")
    }

    /** Continues recording after [pauseForVoice]. */
    fun resumeAfterVoice() {
        if (!paused) return
        paused = false
        if (wanted && channel.isOpen) scope.launch { enableRecording() }
    }

    /** Stops the glasses' recording, waits for their last batch and closes the file. Returns its packet count. */
    suspend fun stop(): Int {
        wanted = false
        paused = false
        if (channel.isOpen) {
            transport.sendAckTracked(MemoProtocol.setLongRecording(false))
            waitForLastBatch()
            channel.close()
        }
        updateState()
        return synchronized(lock) {
            val w = writer
            writer = null
            writerFile = null
            w?.close()
            w?.packets ?: 0
        }
    }

    private suspend fun followConnection() {
        var wasConnected = false
        transport.status.collect { st ->
            val connected = st.state == ConnectionState.CONNECTED
            if (connected && !wasConnected) {
                // Keep the glasses in step with us: their own recording only runs while ours does.
                if (wanted) openChannel() else transport.sendNoWait(MemoProtocol.setLongRecording(false))
            }
            if (!connected) glassesRecording = false
            wasConnected = connected
            updateState()
        }
    }

    private suspend fun followGlassesEvents() {
        transport.events.collect { ev ->
            when (ev) {
                is GlassesEvent.LongRecordingStatus -> {
                    glassesRecording = ev.on
                    Log.i(TAG, "glasses recording ${if (ev.on) "running" else "stopped"}")
                    updateState()
                }
                is GlassesEvent.PhoneCall -> when (ev.state) {
                    1 -> startCall()
                    2 -> scope.launch { endCall() }
                }
                is GlassesEvent.WearState -> {
                    Log.i(TAG, "glasses ${if (ev.worn) "put on" else "taken off"}")
                    // Put on again while we want audio but the glasses aren't recording: ask again.
                    if (ev.worn && wanted && !paused && channel.isOpen && !glassesRecording) scope.launch { enableRecording() }
                }
                else -> Unit
            }
        }
    }

    /** A call is going through the glasses: capture its audio (stream 0x93 on the audio channel). */
    private fun startCall() {
        if (inCall) return
        // 0x01/0x30 follows the glasses' headset audio link, which our own voice commands also open:
        // only a real phone call puts Android in MODE_IN_CALL (voice commands use MODE_IN_COMMUNICATION).
        // A WhatsApp (or other app) call uses MODE_IN_COMMUNICATION too; it counts when the phone is showing a call.
        val mode = audioManager.mode
        val appCall = mode == android.media.AudioManager.MODE_IN_COMMUNICATION && runCatching { AppCalls.ongoing() }.getOrDefault(false)
        if (mode != android.media.AudioManager.MODE_IN_CALL && !appCall) {
            Log.i(TAG, "headset audio opened, but no phone call (mode $mode): not recording a call")
            return
        }
        callStartMs = System.currentTimeMillis()
        val file = File(callsDir, "call-$callStartMs.ogg")
        synchronized(lock) {
            callFile = file
            callWriter = OggOpusWriter(file)
        }
        inCall = true
        stayAwake()
        Log.i(TAG, "phone call started: capturing its audio")
        if (transport.status.value.state != ConnectionState.CONNECTED) return
        openChannel()
        scope.launch {
            withTimeoutOrNull(5_000L) { while (!channel.isOpen) delay(100L) }
            transport.sendAckTracked(MemoProtocol.startCallAudio())
        }
    }

    private suspend fun endCall() {
        if (!inCall) return
        transport.sendAckTracked(MemoProtocol.stopCallAudio())
        delay(2_000L) // last frames
        inCall = false
        updateState()
        val (writer, file) = synchronized(lock) { (callWriter to callFile).also { callWriter = null; callFile = null } }
        writer?.close()
        val packets = writer?.packets ?: 0
        Log.i(TAG, "phone call ended: ${packets * 20 / 1000}s of call audio")
        if (!wanted) channel.close()
        if (file == null) return
        if (packets == 0) file.delete() else onCallRecorded?.invoke(callStartMs, file, packets * 20L)
    }

    private fun updateState() {
        countState()
        _state.value = when {
            !wanted -> MemoryState.OFF
            transport.status.value.state != ConnectionState.CONNECTED || !channel.isOpen -> MemoryState.CONNECTING
            glassesRecording -> MemoryState.RECORDING
            else -> MemoryState.WAITING
        }
        if (_state.value == MemoryState.RECORDING || inCall) stayAwake() else maySleep()
    }

    private fun openChannel() {
        if (channelJob?.isActive == true) return
        val address = transport.status.value.deviceAddress
        channelJob = scope.launch {
            while ((wanted || inCall) && transport.status.value.state == ConnectionState.CONNECTED) {
                val parser = RecordPacketParser()
                val callParser = RecordPacketParser(RecordPacketParser.TYPE_PHONE_CALL)
                channel.run(address, onConnected = { if (wanted) scope.launch { enableRecording() } }) { bytes, n ->
                    parser.feed(bytes, n).forEach(::onFrame)
                    val callFrames = callParser.feed(bytes, n)
                    if (inCall) stayAwake()
                    if (callFrames.isNotEmpty()) synchronized(lock) { callWriter?.let { w -> callFrames.forEach(w::write) } }
                }
                Log.i(TAG, "audio channel packet types seen: ${parser.seenTypes.entries.joinToString { "0x%02X=%d".format(it.key, it.value) }}")
                glassesRecording = false
                updateState()
                if (wanted || inCall) delay(5_000L) // channel dropped while recording: retry
            }
        }
    }

    private suspend fun enableRecording() {
        delay(1_000L) // the runs that worked gave the new channel a moment before the commands
        transport.sendAckTracked(MemoProtocol.longRecordingHeartbeat())
        transport.sendAckTracked(MemoProtocol.setLongRecording(true))
        Log.i(TAG, "asked the glasses to record")
        updateState()
    }

    private fun onFrame(frame: ByteArray) {
        val now = System.currentTimeMillis()
        if (now - lastFrameAt > 2_000L) Log.i(TAG, "audio batch arriving") // the glasses send in bursts
        lastFrameAt = now
        if (glassesRecording) stayAwake()
        synchronized(lock) { writer?.write(frame) }
    }

    /** The final batch follows 0x32 = 0: wait at least 3 s, and until frames stop for 3 s (max 15 s). */
    private suspend fun waitForLastBatch() {
        val start = System.currentTimeMillis()
        delay(3_000L)
        while (System.currentTimeMillis() - start < 15_000L && System.currentTimeMillis() - lastFrameAt < 3_000L) delay(250L)
    }

    private companion object {
        const val TAG = "OpenMemoMemory"
        const val AWAKE_MS = 15 * 60_000L
        const val AWAKE_RENEW_MS = 60_000L
    }
}

/** Whether the phone is showing a call from an app (WhatsApp, Telegram…); the app sets [ongoing] at start. */
object AppCalls {
    @Volatile var ongoing: () -> Boolean = { false }
}
