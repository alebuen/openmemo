package com.openmemo.glasses.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.openmemo.glasses.data.SettingsStore
import com.openmemo.glasses.protocol.DataPackage
import com.openmemo.glasses.protocol.HebrewGlyphEngine
import com.openmemo.glasses.protocol.MemoProtocol
import com.openmemo.glasses.protocol.PacketStreamAssembler
import com.openmemo.glasses.protocol.TlvCodec
import com.openmemo.glasses.protocol.TlvField
import com.openmemo.glasses.protocol.metadataObjects
import com.openmemo.glasses.protocol.reportedShortcutSlots
import com.openmemo.glasses.protocol.withDisplayStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.update
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

enum class ConnectionState {
    DISCONNECTED, CONNECTING, PROBING, CONNECTED, ERROR
}

data class PacketLogEntry(
    val timestamp: String,
    val direction: String, // "TX", "RX", "SYS"
    val summary: String,
    val hex: String = ""
)

data class GlassesStatus(
    val state: ConnectionState = ConnectionState.DISCONNECTED,
    val deviceName: String = "",
    val deviceAddress: String = "",
    val activeUuid: String = "",
    val batteryPercent: Int? = null,
    val isWearing: Boolean? = null,
    val firmwareVersion: String = "",
    /** Sound profile (eq_mode in the glasses' settings), once they reported it. */
    val eqMode: Int? = null,
    val shortcutSlots: List<Int>? = null, // last 01/06 read from this connection, not phone preferences
    val hebrewUploadStatus: String = "Not uploaded yet",
    val lastError: String = ""
)

sealed class GlassesEvent {
    data class KwsTriggered(val rawPackage: DataPackage) : GlassesEvent()
    data class ShortcutPressed(val shortcutId: Int) : GlassesEvent()
    data class TeleprompterPageTurn(val delta: Int) : GlassesEvent()
    /** 0x02/0x0C [card]: a temple click moved to another card of the glasses' own panel (seen in a packet log, firmware 1.0.4.x). */
    object UserTap : GlassesEvent()
    /** 0x01/0x3C: the glasses' long recording ("Memo Memory") is actually running or not. */
    data class LongRecordingStatus(val on: Boolean) : GlassesEvent()
    /** 0x01/0x44: the user switched Memo Memory on or off on the glasses; answer with MemoProtocol.memoMemoryResult. */
    data class MemoMemoryRequest(val on: Boolean) : GlassesEvent()
    /** 0x01/0x2D: wear sensor, the glasses were put on or taken off. */
    data class WearState(val worn: Boolean) : GlassesEvent()
    /** 0x01/0x30: a phone call through the glasses; [state] 1 = started, 2 = ended (seen on the glasses). */
    data class PhoneCall(val state: Int) : GlassesEvent()
    /** The glasses say who the call is with (0x0E/0x0F). */
    data class CallerInfo(val name: String, val number: String) : GlassesEvent()
    /**
     * 0x0E/0x30: the glasses hold a stored recording (repeated every ~6 s until downloaded).
     * [type] 1 = phone call, 2 = Memo Memory; times are Unix seconds.
     */
    data class StoredRecordingReady(val type: Int, val startS: Long, val endS: Long, val sizeBytes: Long) : GlassesEvent()
    /** 0x0E/0x32: a stored-recording download ended; [status] 0 = complete (the glasses then free it). */
    data class StoredRecordingDone(val status: Int) : GlassesEvent()
    data class IncomingPackage(val pkg: DataPackage) : GlassesEvent()
}

/**
 * Direct Classic Bluetooth SPP transport for MemoMind One glasses.
 * Connects over standard SPP (00001101) with automatic fallback to vendor UUIDs,
 * runs the 0x01/0x01 main-channel probe, handles ACK-tracked TLV frames,
 * automatic Hebrew glyph upload (0x01/0x11), and heartbeat keepalive.
 */
/** Id of OpenMemo's own status banners (Listening…, Conversation ended) on the glasses. */
const val STATUS_NOTIFICATION_ID = 77_700_001

class GlassesTransport(
    private val context: Context,
    private val settingsStore: SettingsStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeMutex = Mutex()
    private val eventIdGen = AtomicInteger(0)
    private val assembler = PacketStreamAssembler()
    private val pendingAcks = ConcurrentHashMap<String, CompletableDeferred<DataPackage?>>()
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private var socket: BluetoothSocket? = null
    private var output: OutputStream? = null
    private var input: InputStream? = null
    private var readerJob: Job? = null
    private var heartbeatJob: Job? = null

    private val _status = MutableStateFlow(GlassesStatus())
    val status: StateFlow<GlassesStatus> = _status.asStateFlow()

    private val _packetLogs = MutableStateFlow<List<PacketLogEntry>>(emptyList())
    val packetLogs: StateFlow<List<PacketLogEntry>> = _packetLogs.asStateFlow()

    private val _events = MutableSharedFlow<GlassesEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<GlassesEvent> = _events.asSharedFlow()

    companion object {
        /** How long after our last line the live-text view is assumed to be still open. */
        const val LIVE_TEXT_REUSE_MS = 15_000L
        // The command channels MemoMind documents for classic Bluetooth (GlassSDK/docs/PROTOCOL.md "Transports"):
        // 00001101 (the one these glasses answer on) and 00007033. 2020/2025 are BLE ids and 2026 is not a command channel.
        val CANDIDATE_UUIDS: List<UUID> = listOf(
            UUID.fromString("00001101-0000-1000-8000-00805F9B34FB"),
            UUID.fromString("00007033-0000-1000-8000-00805F9B34FB")
        )
        /** Waits between reconnect attempts while the glasses are away: longer each time, so the phone does not
         *  keep paging them (which can collide with the glasses reconnecting their calls link). */
        fun retryDelayMs(attempt: Int): Long = (15_000L shl attempt.coerceIn(0, 4)).coerceAtMost(180_000L)
    }

    private fun adapter(): BluetoothAdapter? {
        val mgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return mgr?.adapter
    }

    @SuppressLint("MissingPermission")
    fun listBondedDevices(): List<BluetoothDevice> {
        return runCatching {
            // Only MemoMind glasses (and the last connected device), never phones' cars/speakers/watches
            val lastAddress = settingsStore.settings.value.lastDeviceAddress
            adapter()?.bondedDevices?.filter { dev ->
                val name = dev.name.orEmpty()
                dev.address == lastAddress ||
                    name.contains("Memo", ignoreCase = true) ||
                    name.contains("XGIMI", ignoreCase = true)
            }.orEmpty()
        }.getOrDefault(emptyList())
    }

    // Set when the user taps Disconnect, so auto-reconnect stays out of the way until they connect again.
    private var userDisconnected = false
    private var reconnectJob: Job? = null
    private val reconnectWake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    /** Runs after an unexpected drop, before the data link is reopened (GlassesAudioLink waits for the calls link). */
    @Volatile var beforeReconnect: (suspend () -> Unit)? = null

    private fun reconnectAfterDrop() {
        scope.launch {
            runCatching { beforeReconnect?.invoke() }
            autoReconnect()
        }
    }

    /** Android reports the glasses connected by themselves (calls link, in range): open our link now. */
    fun onGlassesLinkedBySystem() {
        if (userDisconnected || _status.value.state == ConnectionState.CONNECTED) return
        reconnectWake.trySend(Unit)
        autoReconnect()
    }

    fun connect(address: String) {
        userDisconnected = false
        reconnectJob?.cancel()
        scope.launch { connectInternal(address) }
    }

    /**
     * Reconnects to the last glasses (app start, app update, dropped link) and keeps retrying
     * every 15 s while the glasses are off or out of range.
     */
    fun autoReconnect() {
        val s = settingsStore.settings.value
        if (!s.autoReconnect || s.lastDeviceAddress.isEmpty() || userDisconnected) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) return
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            var attempt = 0
            while (isActive && !userDisconnected) {
                val state = _status.value.state
                if (state == ConnectionState.DISCONNECTED || state == ConnectionState.ERROR) {
                    log("SYS", "Auto-reconnecting to ${s.lastDeviceAddress}")
                    connectInternal(s.lastDeviceAddress)
                }
                if (_status.value.state == ConnectionState.CONNECTED) break
                val wait = retryDelayMs(attempt++)
                // Wakes up early when Android sees the glasses connect on their own.
                if (withTimeoutOrNull(wait) { reconnectWake.receive() } != null) attempt = 0
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun connectInternal(address: String) {
        run {
            disconnectInternal("reconnecting")
            val bt = adapter()
            if (bt == null || !bt.isEnabled) {
                updateError("Bluetooth is off or unavailable")
                return
            }
            val device = runCatching { bt.getRemoteDevice(address) }.getOrNull()
            if (device == null) {
                updateError("Invalid Bluetooth address: $address")
                return
            }
            val devName = runCatching { device.name }.getOrNull() ?: "MemoMind Glasses"
            _status.value = GlassesStatus(
                state = ConnectionState.CONNECTING,
                deviceName = devName,
                deviceAddress = address
            )
            log("SYS", "Connecting to $devName ($address)...")
            runCatching { bt.cancelDiscovery() }

            var connectedSocket: BluetoothSocket? = null
            var connectedUuid = ""

            for (uuid in CANDIDATE_UUIDS) {
                if (connectedSocket != null) break
                for (secure in listOf(true)) {
                    try {
                        val s = if (secure) {
                            device.createRfcommSocketToServiceRecord(uuid)
                        } else {
                            device.createInsecureRfcommSocketToServiceRecord(uuid)
                        }
                        log("SYS", "Trying RFCOMM ${uuid.toString().take(8)} (${if (secure) "secure" else "insecure"})")
                        s.connect()
                        connectedSocket = s
                        connectedUuid = uuid.toString()
                        break
                    } catch (e: Exception) {
                        log("SYS", "Candidate ${uuid.toString().take(8)} failed: ${e.message}")
                    }
                }
            }

            if (connectedSocket == null) {
                updateError("Could not open SPP socket. Ensure glasses are powered on and official MemoMind app is closed.")
                return
            }

            socket = connectedSocket
            output = connectedSocket.outputStream
            input = connectedSocket.inputStream
            assembler.reset()
            HebrewGlyphEngine.clearUploadedCache()

            _status.value = _status.value.copy(
                state = ConnectionState.PROBING,
                activeUuid = connectedUuid
            )
            startReaderLoop()

            // Send official main-channel probe: 0x01/0x01
            log("SYS", "Socket open ($connectedUuid). Sending main-channel probe 0x01/0x01...")
            val probeResp = sendAckTracked(MemoProtocol.mainChannelProbe(), timeoutMs = 2500L)
            if (probeResp != null) {
                log("SYS", "Main-channel probe ACK received!")
            } else {
                log("SYS", "Probe timed out (continuing with open SPP channel)")
            }

            settingsStore.update {
                it.copy(lastDeviceAddress = address, lastDeviceName = devName)
            }
            _status.value = _status.value.copy(
                state = ConnectionState.CONNECTED,
                lastError = ""
            )
            startHeartbeatLoop()

            // Query device status. Letters the glasses lack (á, ñ, ¿) are sent on demand before text is shown.
            sendNoWait(MemoProtocol.queryDeviceStatus())
            // Model, firmware version and capabilities (0x01/0x02, read-only): into the log.
            sendNoWait(MemoProtocol.queryDeviceInfo())
        }
    }

    fun disconnect() {
        userDisconnected = true
        reconnectJob?.cancel()
        scope.launch { disconnectInternal("user requested") }
    }

    /**
     * Unpairs the glasses from this phone, as the official app's unpair does: disconnect, remove the Bluetooth
     * bond and forget the saved device. The glasses can then be paired with another phone (or again with this one).
     * Returns false if Android refused to remove the bond (then remove it in Bluetooth settings).
     */
    @SuppressLint("MissingPermission")
    fun forgetGlasses(): Boolean {
        val address = settingsStore.settings.value.lastDeviceAddress
        disconnect()
        settingsStore.update { it.copy(lastDeviceAddress = "", lastDeviceName = com.openmemo.glasses.data.AppSettingsDefaults.DEVICE_NAME) }
        if (address.isEmpty()) return true
        val device = adapter()!!.getRemoteDevice(address)
        // removeBond() is hidden API; the official app calls it the same way (reflection).
        val removed = runCatching { device.javaClass.getMethod("removeBond").invoke(device) as Boolean }
            .onFailure { log("SYS", "removeBond failed: ${it.message}") }.getOrDefault(false)
        log("SYS", "Forgot glasses $address (bond removed: $removed)")
        return removed
    }

    private fun disconnectInternal(reason: String) {
        heartbeatJob?.cancel()
        heartbeatJob = null
        readerJob?.cancel()
        readerJob = null
        runCatching { input?.close() }
        runCatching { output?.close() }
        runCatching { socket?.close() }
        input = null
        output = null
        socket = null
        pendingAcks.values.forEach { it.complete(null) }
        pendingAcks.clear()
        if (_status.value.state != ConnectionState.DISCONNECTED) {
            log("SYS", "Disconnected ($reason)")
        }
        _status.update { it.copy(state = ConnectionState.DISCONNECTED, shortcutSlots = null) }
    }

    private fun startReaderLoop() {
        readerJob?.cancel()
        readerJob = scope.launch {
            val buf = ByteArray(4096)
            val stream = input ?: return@launch
            try {
                while (isActive) {
                    val read = stream.read(buf)
                    if (read < 0) break
                    if (read == 0) continue
                    val slice = buf.copyOf(read)
                    val events = assembler.feed(slice)
                    for (ev in events) {
                        val f = ev.frame
                        val key = "${f.serviceId}:${f.commandId}:${f.eventId}"
                        val readingSettings = f.serviceId == MemoProtocol.SVC_SYSTEM && f.commandId == 0x06
                        // Heartbeat answers come every 15 s: keep them out of the log.
                        val beat = f.serviceId == MemoProtocol.SVC_SYSTEM && f.commandId == 0x01 &&
                            _status.value.state == ConnectionState.CONNECTED || isMapImage(f.serviceId, f.commandId)
                        if (ev.fullPackage != null) {
                            if (!beat) log(
                                "RX",
                                "svc=0x%02X cmd=0x%02X ev=%d %s".format(
                                    f.serviceId, f.commandId, f.eventId, ev.fullPackage.bodyFields
                                ),
                                TlvCodec.toHex(slice)
                            )
                            // A successful receipt isn't the STRING payload. Wait for data or an error.
                            if (readingSettings && ev.fullPackage.bodyFields.singleOrNull() == TlvField.status(0)) continue
                            handleIncomingPackage(ev.fullPackage)
                            pendingAcks.remove(key)?.complete(ev.fullPackage)
                        } else if (f.isAckOnly) {
                            if (!beat) log("RX", "ACK svc=0x%02X cmd=0x%02X ev=%d".format(f.serviceId, f.commandId, f.eventId), TlvCodec.toHex(slice))
                            if (!readingSettings) pendingAcks.remove(key)?.complete(DataPackage(f.serviceId, f.commandId, emptyList()))
                        }
                    }
                }
                // read() returned -1: glasses closed the link (powered off / out of range)
                disconnectInternal("stream closed")
                reconnectAfterDrop()
            } catch (e: IOException) {
                if (isActive) {
                    log("SYS", "RX stream ended: ${e.message}")
                    disconnectInternal("stream closed")
                    reconnectAfterDrop()
                }
            }
        }
    }

    private fun startHeartbeatLoop() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            // The documented heartbeat (0x01/0x01). Without it the glasses closed the link after a quiet spell.
            var answered: Boolean? = null
            while (isActive && _status.value.state == ConnectionState.CONNECTED) {
                delay(15_000L)
                if (_status.value.state != ConnectionState.CONNECTED) break
                val ok = sendAckTracked(MemoProtocol.mainChannelProbe(), timeoutMs = 4000L, quiet = true) != null
                if (_status.value.state != ConnectionState.CONNECTED) {
                    reconnectAfterDrop() // the write failed: the link is gone
                    break
                }
                if (ok != answered) {
                    answered = ok
                    log("APP", if (ok) "Heartbeat: the glasses answer (sent every 15 s, not logged)" else "Heartbeat: no answer from the glasses")
                }
            }
        }
    }

    private fun nextEventId(): Int = (eventIdGen.incrementAndGet() and 0xFF).let { if (it == 0) 1 else it }

    fun sendNoWait(pkg: DataPackage) {
        scope.launch { sendAckTracked(pkg, waitAck = false) }
    }

    /**
     * Closes the live-text view and returns the glasses to their home screen. Closing live text alone
     * (0x03/0x02) leaves the translation app open ("Raise head: bilingual/translation"); the Voice AI
     * close (0x0C/0x28) then goes home. Verified with lens screenshots.
     */
    fun closeTextDisplay() {
        liveTextTitle = null
        scope.launch {
            sendAckTracked(MemoProtocol.closeLiveTextDisplay(), waitAck = false)
            sendAckTracked(MemoProtocol.voiceAiClose(), waitAck = false)
        }
    }

    /** Shows [text] in the live-text view for [holdMs], then returns the glasses home. */
    suspend fun showTextBriefly(text: String, title: String, holdMs: Long = 3_000L) {
        showTextOnGlasses(text, title, useNotificationChannel = false)
        delay(holdMs)
        closeTextDisplay()
    }

    suspend fun sendAckTracked(
        pkg: DataPackage,
        waitAck: Boolean = true,
        timeoutMs: Long = 3000L,
        quiet: Boolean = false
    ): DataPackage? {
        val out = output ?: run {
            log("SYS", "TX skipped (not connected): svc=0x%02X cmd=0x%02X".format(pkg.serviceId, pkg.commandId))
            return null
        }
        val eventId = nextEventId()
        val frames = TlvCodec.encodePackage(pkg, eventId)
        val key = "${pkg.serviceId}:${pkg.commandId}:$eventId"
        val deferred = if (waitAck) CompletableDeferred<DataPackage?>().also { pendingAcks[key] = it } else null

        val writeOk = writeMutex.withLock {
            try {
                if (pkg.serviceId == MemoProtocol.SVC_SYSTEM && pkg.commandId == 0x37) {
                    _status.update { it.copy(shortcutSlots = null) } // don't base another edit on pre-write IDs
                }
                for ((idx, frame) in frames.withIndex()) {
                    out.write(frame)
                    out.flush()
                    if (!quiet && !isMapImage(pkg.serviceId, pkg.commandId)) log(
                        "TX",
                        "svc=0x%02X cmd=0x%02X ev=%d [%d/%d] %dB".format(
                            pkg.serviceId, pkg.commandId, eventId, idx + 1, frames.size, frame.size
                        ),
                        TlvCodec.toHex(frame)
                    )
                    if (frames.size > 1) delay(15L)
                }
                true
            } catch (e: IOException) {
                log("SYS", "TX failed: ${e.message}")
                pendingAcks.remove(key)
                disconnectInternal("write error")
                false
            }
        }
        if (!writeOk || deferred == null) return null
        return withTimeoutOrNull(timeoutMs) { deferred.await() }.also {
            pendingAcks.remove(key)
        }
    }

    /**
     * Proactively uploads missing Hebrew / non-ASCII glyphs via 0x01/0x11 before displaying text.
     */
    suspend fun ensureGlyphsForText(text: String) {
        val cfg = settingsStore.settings.value
        if (!cfg.autoUploadHebrewGlyphs || _status.value.state != ConnectionState.CONNECTED) return
        val missing = HebrewGlyphEngine.missingGlyphCodepoints(text)
        if (missing.isEmpty()) return
        uploadCodepoints(missing, cfg.glyphFontSizePx)
    }

    suspend fun uploadHebrewCorePack() {
        val cfg = settingsStore.settings.value
        if (_status.value.state != ConnectionState.CONNECTED) {
            _status.value = _status.value.copy(hebrewUploadStatus = "Not connected — connect to MemoMind One first")
            return
        }
        HebrewGlyphEngine.clearUploadedCache()
        _status.value = _status.value.copy(hebrewUploadStatus = "Uploading ${HebrewGlyphEngine.HEBREW_CORE_CODEPOINTS.size} Hebrew 1bpp glyphs...")
        log("SYS", "Uploading native Hebrew 1bpp glyph pack (${HebrewGlyphEngine.HEBREW_CORE_CODEPOINTS.size} glyphs)...")
        val (acked, total) = uploadCodepoints(HebrewGlyphEngine.HEBREW_CORE_CODEPOINTS, cfg.glyphFontSizePx)
        val summary = if (acked > 0) {
            "Uploaded ${HebrewGlyphEngine.HEBREW_CORE_CODEPOINTS.size} Hebrew glyphs ($acked/$total batches ACKed)"
        } else {
            "Sent ${HebrewGlyphEngine.HEBREW_CORE_CODEPOINTS.size} glyphs (0/$total ACKed — check Protocol Lab)"
        }
        _status.value = _status.value.copy(hebrewUploadStatus = summary)
        log("SYS", summary)
    }

    private suspend fun uploadCodepoints(codepoints: List<Int>, fontSizePx: Int): Pair<Int, Int> {
        val glyphs = HebrewGlyphEngine.rasterizeGlyphs(codepoints, fontSizePx)
        // Batch 3 glyphs per 0x01/0x11 packet (~350B) so every frame stays single-chunk under 512B Cosonic cap
        val batches = glyphs.chunked(3)
        var acked = 0
        for ((idx, batch) in batches.withIndex()) {
            val pkg = MemoProtocol.uploadGlyphBitmaps(batch)
            log("SYS", "Glyph batch $idx: ${pkg.bodyFields.firstOrNull()?.asUtf8().orEmpty()}")
            val resp = sendAckTracked(pkg, waitAck = true, timeoutMs = 1500L)
            if (resp != null) acked++
        }
        HebrewGlyphEngine.markUploaded(codepoints)
        return acked to batches.size
    }

    /** Convenience helper: uploads Hebrew glyphs, applies RTL shaping, and shows text on glasses. */
    suspend fun showTextOnGlasses(
        text: String,
        title: String = "OpenMemo",
        useNotificationChannel: Boolean = false
    ) {
        val cfg = settingsStore.settings.value
        ensureGlyphsForText(text)
        ensureGlyphsForText(title)
        val shapedText = HebrewGlyphEngine.shapeForGlasses(text, cfg.visualRtlOrder)
        val shapedTitle = HebrewGlyphEngine.shapeForGlasses(title, cfg.visualRtlOrder)
        if (useNotificationChannel) {
            sendAckTracked(
                MemoProtocol.sendNotification(
                    id = STATUS_NOTIFICATION_ID, // same id every time: one entry in the glasses' list, replaced by the next status
                    appName = shapedTitle,
                    title = "", // the glasses print "appName title" as the header: show the name once
                    content = shapedText,
                    packageName = "com.openmemo.glasses",
                    type = 1 // "simulated": a banner that pops up without staying in the Notifications card
                ),
                waitAck = false
            )
        } else {
            val lines = HebrewGlyphEngine.wrapAndShapeLines(text, cfg.teleCharsPerLine, cfg.visualRtlOrder)
            val top = lines.getOrElse(0) { shapedText }
            val bottom = lines.drop(1).joinToString(" ")
            // Opening the live-text view (the glasses' translation app) shows its loading screen for a moment:
            // open it once and only replace the lines while it is still open with the same title. The glasses
            // may close it on their own after a while, so after a quiet spell it is opened again.
            val reuse = liveTextShowing && liveTextTitle == shapedTitle
            liveTextAtMs = System.currentTimeMillis()
            if (!reuse) {
                liveTextTitle = shapedTitle
                sendAckTracked(MemoProtocol.openLiveTextDisplay(shapedTitle), waitAck = true, timeoutMs = 1500L)
                delay(60L)
            }
            sendAckTracked(MemoProtocol.sendLiveTextLines(listOf(top, bottom)), waitAck = true, timeoutMs = 1500L)
        }
    }

    /** Title of the live-text view we opened and haven't closed yet (null: not open). */
    @Volatile
    private var liveTextTitle: String? = null

    @Volatile
    private var liveTextAtMs = 0L

    /** True while our live-text view is open. */
    val liveTextShowing: Boolean get() = liveTextTitle != null && System.currentTimeMillis() - liveTextAtMs < LIVE_TEXT_REUSE_MS

    /** Set when the user changes a display setting, so the glasses' echo doesn't fight the slider. */
    @Volatile
    var lastDisplayEditMs = 0L

    private fun handleIncomingPackage(pkg: DataPackage) {
        _events.tryEmit(GlassesEvent.IncomingPackage(pkg))
        val metadata = pkg.metadataObjects()
        val deviceStatus = pkg.serviceId == MemoProtocol.SVC_SYSTEM && pkg.commandId == 0x06
        if (deviceStatus) {
            val slots = pkg.reportedShortcutSlots(metadata)
            _status.update { it.copy(shortcutSlots = slots) }
        }
        for (obj in metadata) {
            val battery = obj.optInt("bat", obj.optInt("battery", obj.optInt("glass_battery", -1)))
            val versionKey = if (pkg.serviceId == MemoProtocol.SVC_SYSTEM && pkg.commandId == 0x02) "ver" else "device_fw_version"
            _status.update { it.copy(
                batteryPercent = if (battery in 0..100) battery else it.batteryPercent,
                firmwareVersion = obj.optString(versionKey, it.firmwareVersion),
                eqMode = if (obj.has("eq_mode")) obj.optInt("eq_mode") else it.eqMode,
                isWearing = if (obj.has("wear_state")) obj.optInt("wear_state") == 1 else it.isWearing
            ) }
            if (System.currentTimeMillis() - lastDisplayEditMs >= 3_000L) {
                settingsStore.update { it.withDisplayStatus(obj, stock = deviceStatus) }
            }
        }

        // Route key glasses-originated events:
        when (pkg.serviceId) {
            MemoProtocol.SVC_SYSTEM -> {
                when (pkg.commandId) {
                    // On-demand font bitmap request from glasses firmware -> render & reply!
                    0x11 -> {
                        val requestedCodepoints = extractRequestedCodepoints(pkg)
                        if (requestedCodepoints.isNotEmpty()) {
                            log("SYS", "Glasses requested ${requestedCodepoints.size} missing glyphs; rendering & replying")
                            scope.launch {
                                uploadCodepoints(requestedCodepoints, settingsStore.settings.value.glyphFontSizePx)
                            }
                        }
                    }
                    // The glasses' own settings as they report them (0x01/0x06), in full, for Settings → Advanced.
                    0x06 -> pkg.bodyFields.firstOrNull { it.type != 0x06 }?.let { f ->
                        runCatching { log("SYS", "Glasses settings: " + f.asUtf8().take(900)) }
                    }
                    0x02 -> pkg.bodyFields.firstOrNull { it.type != 0x06 }?.let { f ->
                        runCatching { log("SYS", "Glasses info: " + f.asUtf8().take(600)) }
                    }
                    0x30 -> _events.tryEmit(GlassesEvent.PhoneCall(pkg.bodyFields.firstOrNull()?.asUint8() ?: 0))
                    0x2D -> _events.tryEmit(GlassesEvent.WearState((pkg.bodyFields.firstOrNull()?.asUint8() ?: 0) == 1))
                    0x3C -> _events.tryEmit(GlassesEvent.LongRecordingStatus((pkg.bodyFields.firstOrNull()?.asUint8() ?: 0) == 1))
                    0x44 -> _events.tryEmit(GlassesEvent.MemoMemoryRequest((pkg.bodyFields.firstOrNull()?.asUint8() ?: 0) == 1))
                    // Shortcut picked on the glasses shortcuts panel (0x01 / 0x34, id = GlassesShortcut)
                    0x34 -> {
                        val id = pkg.bodyFields.firstOrNull()?.asUint8() ?: 0
                        _events.tryEmit(GlassesEvent.ShortcutPressed(id))
                    }
                }
            }
            MemoProtocol.SVC_STORAGE -> {
                val f = pkg.bodyFields
                when (pkg.commandId) {
                    0x30 -> if (f.size >= 4) _events.tryEmit(
                        GlassesEvent.StoredRecordingReady(
                            f[0].asUint8(), f[1].asInt32Be().toLong() and 0xFFFFFFFFL,
                            f[2].asInt32Be().toLong() and 0xFFFFFFFFL, f[3].asInt32Be().toLong() and 0xFFFFFFFFL
                        )
                    )
                    0x32 -> _events.tryEmit(GlassesEvent.StoredRecordingDone(f.firstOrNull()?.asUint8() ?: -1))
                    0x0F -> f.firstOrNull { it.type != 0x06 }?.let { field ->
                        runCatching {
                            val o = org.json.JSONObject(field.asUtf8())
                            _events.tryEmit(GlassesEvent.CallerInfo(o.optString("contact_name"), o.optString("phone_number")))
                        }
                    }
                    // "Hi Memo": the glasses announce their wake word with 0x0E/0x0A [1] (and [2] when their own
                    // assistant gives up); no 0x0C/0x20 follows. Seen in one packet log from a MemoMind One on
                    // firmware 1.0.4.x, so it is tied to the "Glasses wake word" switch and can be turned off.
                    0x0A -> if ((f.firstOrNull()?.asUint8() ?: 0) == 1 && settingsStore.settings.value.kwsWakeup) {
                        log("SYS", "Wake word (0x0E/0x0A [1]) -> assistant")
                        _events.tryEmit(GlassesEvent.KwsTriggered(pkg))
                    }
                }
            }
            MemoProtocol.SVC_DASHBOARD -> {
                val isAckOnly = pkg.bodyFields.size == 1 && pkg.bodyFields[0].type == 0x06
                if (pkg.commandId == 0x0C && !isAckOnly) _events.tryEmit(GlassesEvent.UserTap)
            }
            MemoProtocol.SVC_TELEPROMPTER -> {
                if (pkg.commandId == 0x08 || pkg.commandId == 0x07) {
                    val dir = pkg.bodyFields.firstOrNull()?.asUint8() ?: 1
                    _events.tryEmit(GlassesEvent.TeleprompterPageTurn(if (dir == 0) -1 else 1))
                } else if (!(pkg.bodyFields.size == 1 && pkg.bodyFields[0].type == 0x06)) {
                    // Anything else the glasses say about our text page on their own (not an ACK) is taken as a
                    // temple click on it (pause / resume). A guess, to be confirmed with a packet log.
                    log("SYS", "Teleprompter event 0x04/0x%02X -> click".format(pkg.commandId))
                    _events.tryEmit(GlassesEvent.UserTap)
                }
            }
            MemoProtocol.SVC_VOICE_AI -> {
                // 0x0C/0x20 = unsolicited glasses temple long-press / KWS wake start (never treat 0x21/0x26 STATUS ACKs as KWS!)
                val isAckOnly = pkg.bodyFields.size == 1 && pkg.bodyFields[0].type == 0x06
                if (pkg.commandId == 0x20 && !isAckOnly) {
                    _events.tryEmit(GlassesEvent.KwsTriggered(pkg))
                }
            }
        }
    }

    private fun extractRequestedCodepoints(pkg: DataPackage): List<Int> {
        val cps = mutableListOf<Int>()
        for (f in pkg.bodyFields) {
            when (f.type) {
                0x02, 0x05 -> { // UTF-8 string or JSON array of unicodes
                    val s = f.asUtf8()
                    var i = 0
                    while (i < s.length) {
                        val cp = s.codePointAt(i)
                        i += Character.charCount(cp)
                        if (cp > 0x7F) cps.add(cp)
                    }
                }
                0x01 -> { // Raw uint32/UTF-8 bytes
                    val s = f.asUtf8()
                    var i = 0
                    while (i < s.length) {
                        val cp = s.codePointAt(i)
                        i += Character.charCount(cp)
                        if (cp > 0x7F) cps.add(cp)
                    }
                }
            }
        }
        return cps.distinct()
    }

    fun clearLogs() {
        _packetLogs.value = emptyList()
    }

    private fun updateError(msg: String) {
        log("SYS", "ERROR: $msg")
        _status.value = _status.value.copy(state = ConnectionState.ERROR, lastError = msg)
    }

    /** A line from the app itself in the packet log (Settings → Advanced). */
    fun note(summary: String) = log("APP", summary)

    /** The pictures of Maps navigation, several a second: they filled most of the log. */
    private fun isMapImage(service: Int, command: Int) = service == 0x06 && (command == 0x03 || command == 0x04)

    private fun log(dir: String, summary: String, hex: String = "") {
        Log.i("OpenMemoProto", "[$dir] $summary ${if (hex.isNotEmpty()) "| $hex" else ""}")
        com.openmemo.glasses.data.DebugLog.line(dir, if (hex.isNotEmpty()) "$summary | ${hex.take(900)}" else summary)
        val entry = PacketLogEntry(timeFmt.format(Date()), dir, summary, hex)
        _packetLogs.value = (_packetLogs.value + entry).takeLast(150)
    }
}
