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
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val channel = RecordChannel(context, RecordChannel.LIVE_AUDIO)
    private val lock = Any()
    private var writer: OggOpusWriter? = null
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
        synchronized(lock) { writer = OggOpusWriter(file) }
        wanted = true
        updateState()
        if (transport.status.value.state == ConnectionState.CONNECTED) openChannel()
    }

    /** Continues in [file] and closes the previous one. Returns the number of 20 ms packets it got. */
    fun rotate(file: File): Int = synchronized(lock) {
        val old = writer
        writer = OggOpusWriter(file)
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
                is GlassesEvent.WearState -> {
                    Log.i(TAG, "glasses ${if (ev.worn) "put on" else "taken off"}")
                    // Put on again while we want audio but the glasses aren't recording: ask again.
                    if (ev.worn && wanted && !paused && channel.isOpen && !glassesRecording) scope.launch { enableRecording() }
                }
                else -> Unit
            }
        }
    }

    private fun updateState() {
        _state.value = when {
            !wanted -> MemoryState.OFF
            transport.status.value.state != ConnectionState.CONNECTED || !channel.isOpen -> MemoryState.CONNECTING
            glassesRecording -> MemoryState.RECORDING
            else -> MemoryState.WAITING
        }
    }

    private fun openChannel() {
        if (channelJob?.isActive == true) return
        val address = transport.status.value.deviceAddress
        channelJob = scope.launch {
            while (wanted && transport.status.value.state == ConnectionState.CONNECTED) {
                val parser = RecordPacketParser()
                channel.run(address, onConnected = { scope.launch { enableRecording() } }) { bytes, n -> parser.feed(bytes, n).forEach(::onFrame) }
                glassesRecording = false
                updateState()
                if (wanted) delay(5_000L) // channel dropped while recording: retry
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
    }
}
