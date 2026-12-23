package com.openmemo.glasses.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.media.AudioManager
import android.util.Log
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.openmemo.glasses.HardwareKeyBus
import com.openmemo.glasses.MainActivity
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.bluetooth.ConnectionState
import com.openmemo.glasses.bluetooth.GlassesEvent
import com.openmemo.glasses.data.LongPressAction
import com.openmemo.glasses.data.GlassesShortcut
import com.openmemo.glasses.protocol.MemoProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps the Bluetooth SPP link alive, updates the status notification,
 * holds microphone foreground eligibility so glasses-triggered Voice AI isn't silenced by Android,
 * and routes glasses temple long-press (0x0C/0x20) & wake-menu shortcuts.
 */
class GlassesForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var linkText = "Standby — tap to connect"

    companion object {
        private const val CHANNEL_ID = "openmemo_glasses_link"
        private const val NOTIF_ID = 1001
        private const val BATTERY_NOTIF_ID = 1002
        private const val LOW_BATTERY = 20
        /** Shorter than the time after which a text view must be opened again. */
        private const val PIN_REFRESH_MS = 12_000L
        const val ACTION_SNAP_GLASSES = "com.openmemo.glasses.ACTION_SNAP_GLASSES"
        const val ACTION_DEBUG_UTTERANCE = "com.openmemo.glasses.DEBUG_UTTERANCE"
        const val ACTION_DEBUG_SHORTCUT = "com.openmemo.glasses.DEBUG_SHORTCUT"
        const val ACTION_DEBUG_LONG_PRESS = "com.openmemo.glasses.DEBUG_LONG_PRESS"
        const val ACTION_DEBUG_RECOGNIZE_WAV = "com.openmemo.glasses.DEBUG_RECOGNIZE_WAV"

        /** True when this service holds the microphone type, so the app may record in the background. */
        @Volatile
        var micAllowed = false
        const val ACTION_DEBUG_AI_CONFIG = "com.openmemo.glasses.DEBUG_AI_CONFIG"

        /** Starts the service. From the background Android may refuse; then the next app open starts it. */
        fun start(context: Context) {
            val intent = Intent(context, GlassesForegroundService::class.java)
            try {
                context.startForegroundService(intent)
            } catch (e: IllegalStateException) {
                // ForegroundServiceStartNotAllowedException (Android 12+) is an IllegalStateException.
                Log.w("OpenMemoService", "foreground service start not allowed now: ${e.message}")
            }
        }
    }

    /** Android's "sound is about to come out of the phone's speaker" (the glasses' audio link dropped). */
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            (application as OpenMemoApp).assistant.silence()
        }
    }

    private val snapReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val app = application as OpenMemoApp
            when (intent?.action) {
                ACTION_SNAP_GLASSES -> app.screenshotManager.captureScreenshot()
                // Debug builds only: simulate glasses input from adb for end-to-end tests.
                ACTION_DEBUG_UTTERANCE -> if (isDebuggable()) app.assistant.onUtterance(intent.getStringExtra("text").orEmpty())
                ACTION_DEBUG_SHORTCUT -> if (isDebuggable()) handleShortcut(app, intent.getIntExtra("id", -1))
                ACTION_DEBUG_LONG_PRESS -> if (isDebuggable()) handleGlassesLongPress(app)
                // Recognizes a 16 kHz mono 16-bit WAV through the same audio-feed path (no speaking needed).
                "com.openmemo.glasses.DEBUG_VOICE_VIEW" -> if (isDebuggable()) {
                    // --es op open|prompt|answer|close [--es text T]: the glasses' own Voice AI view (0x0C)
                    val t = intent.getStringExtra("text").orEmpty()
                    val pkg = when (intent.getStringExtra("op")) {
                        "open" -> MemoProtocol.voiceAiOpen()
                        "prompt" -> MemoProtocol.voiceAiShowPrompt(t, 7)
                        "answer" -> MemoProtocol.voiceAiShowAnswer(t, isFinal = true, messageId = 7)
                        else -> MemoProtocol.voiceAiClose()
                    }
                    (application as OpenMemoApp).transport.sendNoWait(pkg)
                }
                // Rebuilds today's My day digest (summary, tasks, people, questions).
                "com.openmemo.glasses.DEBUG_DIGEST" -> if (isDebuggable()) {
                    app.dayDigests.refreshNow(com.openmemo.glasses.service.DayTimeline.startOfDay(System.currentTimeMillis()))
                }
                // --es q "question": asks the memory agent; the answer and its actions go to logcat (OpenMemoAgent).
                "com.openmemo.glasses.DEBUG_ASK" -> if (isDebuggable()) {
                    val q = intent.getStringExtra("q").orEmpty()
                    kotlin.concurrent.thread(name = "debug-ask") {
                        val key = app.secretStore.speechApiKey(com.openmemo.glasses.data.SpeechProvider.OPENAI)
                        val a = runCatching { app.memoryAgent.ask(key, q, "debug") }
                        android.util.Log.i("OpenMemoAgent", a.fold({ "answer: ${it.text} | actions: ${it.actions}" }, { "failed: ${it.message}" }))
                    }
                }
                "com.openmemo.glasses.DEBUG_MEMORY" -> if (isDebuggable()) {
                    // --ez on true|false: Memo Memory (all-day recording), as the glasses' own switch does
                    (application as OpenMemoApp).recordings.setAllDayEnabled(intent.getBooleanExtra("on", false))
                }
                "com.openmemo.glasses.DEBUG_RAW" -> if (isDebuggable()) {
                    // --ei svc N --ei cmd N [--ei int8 N] [--es str S]: send any frame; replies show in OpenMemoProto.
                    val fields = listOfNotNull(
                        intent.takeIf { it.hasExtra("int8") }?.let { com.openmemo.glasses.protocol.TlvField.int8(it.getIntExtra("int8", 0)) },
                        *(intent.getIntArrayExtra("int8s")?.map { com.openmemo.glasses.protocol.TlvField.int8(it) }?.toTypedArray() ?: emptyArray()),
                        intent.getStringExtra("str")?.let { com.openmemo.glasses.protocol.TlvField.string(it) }
                    )
                    val pkg = com.openmemo.glasses.protocol.DataPackage(intent.getIntExtra("svc", 0), intent.getIntExtra("cmd", 0), fields)
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { app.transport.sendAckTracked(pkg, waitAck = true, timeoutMs = 3000L) }
                }
                "com.openmemo.glasses.DEBUG_DASHBOARD" -> if (isDebuggable()) {
                    // Probe dashboard cards: 0x02/0x08 with an INT8 card type and a JSON list.
                    val pkg = com.openmemo.glasses.protocol.DataPackage(
                        com.openmemo.glasses.protocol.MemoProtocol.SVC_DASHBOARD, intent.getIntExtra("cmd", 8),
                        listOf(com.openmemo.glasses.protocol.TlvField.int8(intent.getIntExtra("type", 0)),
                            com.openmemo.glasses.protocol.TlvField.json(intent.getStringExtra("json").orEmpty()))
                    )
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { app.transport.sendAckTracked(pkg, waitAck = true, timeoutMs = 2000L) }
                }
                "com.openmemo.glasses.DEBUG_TRANSCRIBE" -> if (isDebuggable()) {
                    // --es id <recording id> [--es model <id>] [--es engine PHONE|CLOUD]: transcribe now.
                    if (intent.hasExtra("threads")) app.transcriptions.threads = intent.getIntExtra("threads", 4)
                    intent.getStringExtra("model")?.let { m -> app.settingsStore.update { it.copy(transcriptionModelId = m) } }
                    intent.getStringExtra("engine")?.let { e -> app.settingsStore.update { it.copy(transcriptionEngine = com.openmemo.glasses.data.TranscriptionEngine.valueOf(e)) } }
                    intent.getStringExtra("download")?.let { m -> app.transcriptions.models.find(m)?.let(app.transcriptions.models::download) }
                    intent.getStringExtra("id")?.let { id -> app.recordings.recordings.value.firstOrNull { it.id == id }?.let(app.transcriptions::enqueue) }
                }
                "com.openmemo.glasses.DEBUG_CLASSIFY" -> if (isDebuggable()) {
                    val text = intent.getStringExtra("text").orEmpty()
                    kotlin.concurrent.thread { app.commandClassifier.classify(text) } // logs the result, runs nothing
                }
                ACTION_DEBUG_RECOGNIZE_WAV -> if (isDebuggable()) {
                    val pcm = java.io.File(intent.getStringExtra("path").orEmpty()).readBytes().drop(44).toByteArray()
                    app.voiceAi.startVoiceTurn(fromGlassesButton = true, testPcm = pcm) { text -> app.assistant.onUtterance(text) }
                }
                ACTION_DEBUG_AI_CONFIG -> if (isDebuggable() && intent.hasExtra("speech_provider")) {
                    val provider = com.openmemo.glasses.data.SpeechProvider.valueOf(intent.getStringExtra("speech_provider")!!)
                    app.settingsStore.update { it.copy(speechProvider = provider, speechCustomUrl = intent.getStringExtra("speech_url").orEmpty()) }
                } else if (isDebuggable()) {
                    app.settingsStore.update { it.copy(aiServiceUrl = intent.getStringExtra("url").orEmpty()) }
                    app.secretStore.aiApiKey = intent.getStringExtra("key").orEmpty()
                    app.aiClient.restart()
                }
            }
        }
    }

    private fun isDebuggable() = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        startForegroundWithTypes("Standby — tap to connect")
        runCatching {
            ContextCompat.registerReceiver(
                this, noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
        ContextCompat.registerReceiver(
            this,
            snapReceiver,
            IntentFilter().apply {
                addAction(ACTION_SNAP_GLASSES)
                addAction(ACTION_DEBUG_UTTERANCE)
                addAction("com.openmemo.glasses.DEBUG_CLASSIFY")
                addAction("com.openmemo.glasses.DEBUG_DASHBOARD")
                addAction("com.openmemo.glasses.DEBUG_RAW")
                addAction("com.openmemo.glasses.DEBUG_MEMORY")
                addAction("com.openmemo.glasses.DEBUG_VOICE_VIEW")
                addAction("com.openmemo.glasses.DEBUG_DIGEST")
                addAction("com.openmemo.glasses.DEBUG_ASK")
                addAction("com.openmemo.glasses.DEBUG_TRANSCRIBE")
                addAction(ACTION_DEBUG_SHORTCUT)
                addAction(ACTION_DEBUG_LONG_PRESS)
                addAction(ACTION_DEBUG_RECOGNIZE_WAV)
                addAction(ACTION_DEBUG_AI_CONFIG)
            },
            ContextCompat.RECEIVER_EXPORTED
        )

        val app = application as OpenMemoApp
        // Recording needs this service's microphone foreground type, so it starts here.
        app.recordings.restoreAllDay()
        // The phone can name the caller after the call has started: send the notes then.
        app.callMemory.onCallerSeen = {
            scope.launch { if (callActive && shownFor == null) sendCallScreen(app, "named by the phone") }
        }
        var lastConnState = ConnectionState.DISCONNECTED
        scope.launch {
            app.transport.status.collect { st ->
                if (st.state == ConnectionState.CONNECTED) watchBattery(app, st.batteryPercent)
                if (st.state == ConnectionState.CONNECTED && lastConnState != ConnectionState.CONNECTED) {
                    // Do not replay phone settings here: the glasses own the Quick Menu and Home layout.
                    if (app.settingsStore.settings.value.calendarSyncEnabled) {
                        scope.launch { app.calendarSync.syncToGlasses() }
                    }
                }
                // Glasses gone: the voice would continue on the phone's own speaker.
                if (st.state != ConnectionState.CONNECTED && lastConnState == ConnectionState.CONNECTED) app.assistant.silence()
                lastConnState = st.state
                val text = when (st.state) {
                    ConnectionState.CONNECTED -> {
                        val bat = st.batteryPercent?.let { " · $it%" } ?: ""
                        "Connected to ${st.deviceName}$bat"
                    }
                    ConnectionState.CONNECTING -> "Connecting to ${st.deviceName}..."
                    ConnectionState.PROBING -> "Probing ${st.deviceName}..."
                    ConnectionState.ERROR -> "Error: ${st.lastError.take(60)}"
                    ConnectionState.DISCONNECTED -> "Disconnected"
                }
                linkText = text
                updateNotification()
            }
        }
        scope.launch { app.recordings.active.collect { updateNotification() } }

        scope.launch {
            app.transport.events.collect { event ->
                when (event) {
                    is GlassesEvent.KwsTriggered -> {
                        handleGlassesLongPress(app)
                    }
                    is GlassesEvent.WearState -> if (!event.worn) app.assistant.silence()
                    is GlassesEvent.CallerInfo -> {
                        lastCaller = event
                        app.callMemory.onGlassesCaller(event.name, event.number)
                        sendCallScreen(app, "caller named")
                    }
                    is GlassesEvent.PhoneCall -> when (event.state) {
                        1 -> {
                            callActive = true
                            sendCallScreen(app, "call answered")
                        }
                        2 -> {
                            callActive = false
                            lastCaller = null
                            shownFor = null
                            unpinCallNotes(app)
                        }
                        else -> Unit
                    }
                    is GlassesEvent.UserTap, is GlassesEvent.TeleprompterPageTurn -> handleGlassesClick(app)
                    is GlassesEvent.ShortcutPressed -> handleShortcut(app, event.shortcutId)
                    is GlassesEvent.MemoMemoryRequest -> {
                        // Memo Memory switched on the glasses: run our all-day recording instead of the official cloud one.
                        Log.i("OpenMemoMemory", "glasses asked for Memo Memory ${if (event.on) "on" else "off"}")
                        app.recordings.setAllDayEnabled(event.on)
                        app.transport.sendNoWait(MemoProtocol.memoMemoryResult(ok = true))
                    }
                    else -> Unit
                }
            }
        }
    }

    /** A slot was picked on the glasses shortcuts panel (0x01/0x34). */
    private fun handleShortcut(app: OpenMemoApp, id: Int) {
        Log.i("OpenMemoShortcut", "glasses shortcut $id")
        val audio = getSystemService(AudioManager::class.java)
        when (GlassesShortcut.byId(id)) {
            GlassesShortcut.ASK_AI -> app.assistant.onGlassesTrigger()
            GlassesShortcut.RECORD_MEETING -> app.assistant.toggleMeetingFromGlasses()
            GlassesShortcut.PLAY_PAUSE -> mediaKey(audio, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            GlassesShortcut.PREVIOUS -> mediaKey(audio, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            GlassesShortcut.NEXT -> mediaKey(audio, KeyEvent.KEYCODE_MEDIA_NEXT)
            GlassesShortcut.VOLUME_UP -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
            GlassesShortcut.VOLUME_DOWN -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
            GlassesShortcut.MUTE -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0)
            GlassesShortcut.BRIGHTNESS_UP -> changeBrightness(app, +10)
            GlassesShortcut.BRIGHTNESS_DOWN -> changeBrightness(app, -10)
            null -> Log.i("OpenMemoShortcut", "shortcut $id not handled by OpenMemo")
        }
    }

    private fun mediaKey(audio: AudioManager, code: Int) {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun changeBrightness(app: OpenMemoApp, delta: Int) {
        app.settingsStore.update { it.copy(brightness = (it.brightness + delta).coerceIn(0, 100)) }
        val s = app.settingsStore.settings.value
        app.transport.sendNoWait(MemoProtocol.setDisplaySettings(s.brightness, s.verticalPosition, s.focalDistance))
    }

    @Volatile private var lastTriggerMs = 0L

    /** A single temple click while the assistant (ours or Gemini) is doing something: stop it all, start nothing. */
    private var lastCaller: GlassesEvent.CallerInfo? = null

    @Volatile private var callActive = false
    /** Whom the notes were last sent for during this call. */
    private var shownFor: String? = null
    private var pinJob: kotlinx.coroutines.Job? = null

    /**
     * Past-call notes on the lens. The caller comes from the glasses or, for outgoing and app calls, from the
     * phone's own call notification. The glasses' call screen (0x0E/0x10) gets them first; when it refuses them,
     * or the call is an app's (WhatsApp), they are kept as plain text until the call ends.
     */
    private fun sendCallScreen(app: OpenMemoApp, why: String) {
        val s = app.settingsStore.settings.value
        if (!s.callNotes || s.callScreenMode == 2) return
        val seen = app.callMemory.currentCaller()
        val fromGlasses = lastCaller
        val name = fromGlasses?.name?.ifBlank { null } ?: seen?.name ?: fromGlasses?.number ?: return
        val number = fromGlasses?.number?.ifBlank { null } ?: seen?.number.orEmpty()
        val lines = app.callMemory.callScreenLines(name, number)
        shownFor = name
        if (lines.isEmpty()) {
            app.transport.note("Call screen: nothing saved about this caller ($why)")
            return
        }
        val appCall = app.callMemory.isAppCall()
        scope.launch {
            var refused = false
            if (s.callScreenMode != 3) {
                val ack = app.transport.sendAckTracked(
                    MemoProtocol.callMemorySummary(number, name, lines, asLines = s.callScreenMode == 1), timeoutMs = 3000L
                )
                val status = ack?.bodyFields?.firstOrNull()?.asUint8()
                refused = ack == null || status != null && status != 0
                app.transport.note("Call screen: sent ${lines.size} lines as ${if (s.callScreenMode == 1) "list" else "text"} ($why), " +
                    "glasses answered ${if (ack == null) "nothing" else status ?: "ok"}")
            }
            if (callActive && (refused || appCall || s.callScreenMode == 3)) pinCallNotes(app, name, lines)
        }
    }

    /** Keeps the notes on the lens as text while the call lasts (the glasses close an idle text view by themselves). */
    private fun pinCallNotes(app: OpenMemoApp, name: String, lines: List<String>) {
        if (pinJob?.isActive == true) return
        app.transport.note("Call notes: kept on the lens as text")
        pinJob = scope.launch {
            delay(1_500L) // let the glasses draw their own call view first
            while (callActive) {
                app.transport.showTextOnGlasses(lines.joinToString("  "), name.take(20), useNotificationChannel = false)
                delay(PIN_REFRESH_MS)
            }
        }
    }

    private fun unpinCallNotes(app: OpenMemoApp) {
        val job = pinJob ?: return
        pinJob = null
        job.cancel()
        app.transport.closeTextDisplay()
    }

    private var lowBatteryTold = false

    /** Below 20% the glasses have about two and a half hours of recording left: say it on the lens and on the phone. */
    private fun watchBattery(app: OpenMemoApp, percent: Int?) {
        if (percent == null) return
        if (percent > LOW_BATTERY + 10) lowBatteryTold = false
        if (percent !in 1..LOW_BATTERY || lowBatteryTold) return
        lowBatteryTold = true
        val text = "Glasses at $percent%: charge them to keep recording"
        app.transport.note(text)
        scope.launch { runCatching { app.transport.showTextOnGlasses(text, "Battery", useNotificationChannel = true) } }
        getSystemService(NotificationManager::class.java).notify(
            BATTERY_NOTIF_ID,
            NotificationCompat.Builder(this, CHANNEL_ID).setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("Glasses battery low").setContentText(text).setAutoCancel(true).build()
        )
    }

    private fun handleGlassesClick(app: OpenMemoApp) {
        if (com.openmemo.glasses.ai.GlassesDisplayOwner.busyWith != null) return // the Prompter turns pages with clicks
        val geminiOpen = PhoneAssistant.recentlyLaunched()
        if (!geminiOpen && !app.assistant.isBusy()) return
        Log.i("OpenMemoShortcut", "click while the assistant is busy: stop")
        if (geminiOpen) {
            // Gemini answers through the glasses: end its Bluetooth voice session and silence it until it is done.
            val ended = app.audioLink.stopVoiceRecognition()
            SoundGuard.muteUntilQuiet(this)
            PhoneAssistant.forget()
            app.transport.note("Gemini: click → stop (voice session ended: $ended, sound muted until quiet)")
        }
        app.assistant.silence()
        app.transport.sendNoWait(MemoProtocol.voiceAiClose())
        lastTriggerMs = android.os.SystemClock.elapsedRealtime()
    }

    private fun handleGlassesLongPress(app: OpenMemoApp) {
        // One press can arrive as two packets (0x0C/0x20 and 0x0E/0x0A): the second must not restart what the first stopped.
        val nowMs = android.os.SystemClock.elapsedRealtime()
        if (nowMs - lastTriggerMs < 1_500L) return
        lastTriggerMs = nowMs
        val cfg = app.settingsStore.settings.value
        // A reply drafted by the AI is waiting for "enviar" / "cancelar": this press answers that, it is not a dictated reply.
        if (app.assistant.hasPendingDraft()) {
            app.assistant.onGlassesTrigger()
            return
        }
        // If a replyable notification arrived recently, long-pressing temple triggers hands-free Voice Dictate Reply!
        val replyTarget = if (cfg.notifTempleVoiceReply) NotificationBridge.getRecentReplyTarget(45_000L) else null
        if (replyTarget != null) {
            app.voiceAi.startVoiceTurn(
                fromGlassesButton = true,
                promptHeader = "Reply: ${replyTarget.title.take(18)}",
                listeningHint = "Speak reply to ${replyTarget.title} (or say 'dismiss' / 'descartar')"
            ) { spoken ->
                handleVoiceReplyTranscript(app, replyTarget, spoken)
            }
            return
        }

        when (cfg.longPressAction) {
            LongPressAction.ASK_AI -> app.assistant.onGlassesTrigger()
            LongPressAction.TOGGLE_MEETING -> {
                app.transport.sendNoWait(MemoProtocol.voiceAiClose())
                app.assistant.toggleMeetingFromGlasses()
            }
            LongPressAction.PHONE_ASSISTANT -> app.assistant.openPhoneAssistant()
            LongPressAction.DISMISS_NATIVE_UI -> {
                app.transport.sendNoWait(MemoProtocol.voiceAiClose())
                NotificationBridge.clearAllOnGlasses(app)
            }
            LongPressAction.NEXT_PAGE -> {
                app.transport.sendNoWait(MemoProtocol.voiceAiClose())
                HardwareKeyBus.pageTurnEvents.tryEmit(1)
            }
        }
    }

    private fun handleVoiceReplyTranscript(app: OpenMemoApp, target: CapturedNotification, rawSpoken: String) {
        val spoken = rawSpoken.trim()
        val lower = spoken.lowercase()
        val isDismiss = lower.trimEnd('.', '!') in setOf("dismiss", "cancel", "close", "descartar", "descarta", "cancelar", "cancela", "cerrar", "cierra", "ignorar", "בטל", "סגור", "מחק")
        if (isDismiss) {
            NotificationBridge.dismissNotification(app, target)
            scope.launch {
                app.transport.showTextOnGlasses("Notification dismissed", "Notifs", useNotificationChannel = false)
                delay(1800L)
                app.transport.closeTextDisplay()
            }
            return
        }
        // A music or recording command ("next", "pause") is never sent as a reply: the person may not have
        // noticed that a message had just arrived and turned the long-press into a reply.
        if (com.openmemo.glasses.ai.VoiceCommands.match(spoken) != null || PhoneAssistant.isWakePhrase(spoken)) {
            Log.i("OpenMemoReply", "\"$spoken\" is a voice command, not a reply to ${target.title}")
            app.assistant.onUtterance(spoken)
            return
        }

        // Allow saying a preset number ("1".."9") to pick from predefined quick replies
        val presetIdx = spoken.toIntOrNull()?.minus(1)
        val quickReplies = app.settingsStore.settings.value.quickReplies
        val replyText = if (presetIdx != null && presetIdx in quickReplies.indices) {
            quickReplies[presetIdx]
        } else {
            spoken
        }

        val ok = NotificationBridge.sendDirectReply(this, target, replyText)
        scope.launch {
            if (ok) {
                app.transport.sendAckTracked(MemoProtocol.clearAllNotifications(), waitAck = false)
                app.transport.showTextOnGlasses(
                    text = "Sent to ${target.title}:\n$replyText",
                    title = "Replied",
                    useNotificationChannel = false
                )
            } else {
                app.transport.showTextOnGlasses("Reply failed", "Notifs", useNotificationChannel = false)
            }
            delay(2800L)
            app.transport.closeTextDisplay()
        }
    }

    private fun startForegroundWithTypes(text: String) {
        val notif = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            val hasBt = ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
            var types = 0
            if (hasBt) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            if (hasMic) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (types == 0) types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            try {
                ServiceCompat.startForeground(this, NOTIF_ID, notif, types)
                micAllowed = (types and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0
            } catch (e: SecurityException) {
                micAllowed = false
                // Started from the background (boot/update): Android refuses the microphone type until the
                // app is opened once. Keep the glasses link and buttons working without it.
                Log.w("OpenMemoService", "microphone type refused in background: ${e.message}")
                ServiceCompat.startForeground(this, NOTIF_ID, notif, types and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE.inv())
            }
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_SNAP_GLASSES) {
            (application as OpenMemoApp).screenshotManager.captureScreenshot()
        }
        startForegroundWithTypes(
            if ((application as OpenMemoApp).transport.status.value.state == ConnectionState.CONNECTED) {
                "Connected to ${(application as OpenMemoApp).transport.status.value.deviceName}"
            } else {
                "Standby — tap to connect"
            }
        )
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        runCatching { unregisterReceiver(snapReceiver) }
        runCatching { unregisterReceiver(noisyReceiver) }
        scope.cancel()
        super.onDestroy()
    }

    private fun ensureChannel() {
        val ch = NotificationChannel(
            CHANNEL_ID,
            "OpenMemo Glasses Link",
            NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    private fun updateNotification() =
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(linkText))

    /** While recording, the ongoing notification names the recording and counts its elapsed time. */
    private fun buildNotification(text: String): Notification {
        val recording = (application as OpenMemoApp).recordings.active.value
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(
                when (recording?.kind) {
                    RecordingKind.MEETING -> "Recording meeting"
                    RecordingKind.ALL_DAY -> "All-day recording"
                    RecordingKind.CALL -> "Recording call"
                    null -> "OpenMemo Glasses"
                }
            )
            .setContentText(if (recording == null) text else "${recording.title} · $text")
            .setUsesChronometer(recording != null)
            .setShowWhen(recording != null)
            .setWhen(recording?.startedAtMs ?: System.currentTimeMillis())
            .setContentIntent(pi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }
}
