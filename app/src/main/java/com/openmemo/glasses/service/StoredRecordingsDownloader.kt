package com.openmemo.glasses.service

import android.content.Context
import android.util.Log
import com.openmemo.glasses.bluetooth.ConnectionState
import com.openmemo.glasses.bluetooth.GlassesEvent
import com.openmemo.glasses.bluetooth.GlassesTransport
import com.openmemo.glasses.bluetooth.RecordChannel
import com.openmemo.glasses.bluetooth.StoredPacketParser
import com.openmemo.glasses.protocol.MemoProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Collects the recordings the glasses stored in their own memory (Memo Memory while the phone was away,
 * phone calls) and frees their space. Verified on MemoMind One (docs/OFFLINE_AND_CALLS.md): with the
 * stored-recordings channel open, the glasses announce a file every ~6 s (0x0E/0x30); 0x0E/0x31 [1,1]
 * starts the transfer; 0x0E/0x32 [0] ends it and the glasses delete the file and announce the next one.
 * Every byte is written to disk as it arrives, before the transfer completes.
 */
class StoredRecordingsDownloader(
    context: Context,
    private val transport: GlassesTransport,
    private val recordings: RecordingManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val channel = RecordChannel(context, RecordChannel.STORED_RECORDINGS)
    private val partsDir = (context.getExternalFilesDir("stored") ?: File(context.filesDir, "stored")).apply { mkdirs() }
    private val lock = Any()
    private var channelJob: Job? = null

    private class Download(val ready: GlassesEvent.StoredRecordingReady, val file: File, val writer: OggOpusWriter)
    private var current: Download? = null

    init {
        scope.launch { followConnection() }
        scope.launch { followEvents() }
    }

    private suspend fun followConnection() {
        transport.status.collect { st -> if (st.state == ConnectionState.CONNECTED) openChannel() }
    }

    private fun openChannel() {
        if (channelJob?.isActive == true) return
        val address = transport.status.value.deviceAddress
        channelJob = scope.launch {
            while (transport.status.value.state == ConnectionState.CONNECTED) {
                val parser = StoredPacketParser()
                channel.run(address, onConnected = {}) { bytes, n ->
                    val frames = parser.feed(bytes, n)
                    synchronized(lock) { current?.writer?.let { w -> frames.forEach(w::write) } }
                }
                abort("channel closed")
                delay(5_000L)
            }
        }
    }

    private suspend fun followEvents() {
        transport.events.collect { ev ->
            when (ev) {
                is GlassesEvent.StoredRecordingReady -> start(ev)
                is GlassesEvent.StoredRecordingDone -> finish(ev.status)
                else -> Unit
            }
        }
    }

    private suspend fun start(ready: GlassesEvent.StoredRecordingReady) {
        if (!channel.isOpen) return
        synchronized(lock) {
            if (current != null) return // already downloading; the glasses repeat the announcement
            val file = File(partsDir, "part-${ready.startS * 1000}.ogg")
            current = Download(ready, file, OggOpusWriter(file))
        }
        Log.i(TAG, "downloading stored recording type=${ready.type} ${ready.startS}..${ready.endS} (${ready.sizeBytes} B)")
        transport.sendAckTracked(MemoProtocol.startStoredRecordingDownload())
    }

    private fun finish(status: Int) {
        val done = synchronized(lock) { current.also { current = null } } ?: return
        done.writer.close()
        if (status != 0) {
            // The glasses keep the file and announce it again; drop our partial copy.
            Log.w(TAG, "stored recording download failed (status $status)")
            done.file.delete()
            return
        }
        val packets = done.writer.packets
        Log.i(TAG, "stored recording downloaded: ${packets * 20 / 1000}s of audio")
        if (packets == 0) {
            done.file.delete()
            return
        }
        recordings.importPart(done.ready.type, done.ready.startS * 1000, done.file, packets * 20L)
    }

    private fun abort(reason: String) {
        val partial = synchronized(lock) { current.also { current = null } } ?: return
        Log.w(TAG, "stored recording download interrupted: $reason")
        partial.writer.close()
        partial.file.delete()
    }

    private companion object {
        const val TAG = "OpenMemoStored"
    }
}
