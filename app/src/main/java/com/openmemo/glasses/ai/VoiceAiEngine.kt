package com.openmemo.glasses.ai

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import com.openmemo.glasses.bluetooth.BluetoothMicRouter
import com.openmemo.glasses.bluetooth.GlassesTransport
import com.openmemo.glasses.data.SecretStore
import com.openmemo.glasses.data.SettingsStore
import com.openmemo.glasses.data.SpeechProvider
import com.openmemo.glasses.protocol.MemoProtocol
import com.openmemo.glasses.service.GlassesForegroundService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

enum class VoiceAiPhase { IDLE, LISTENING, ERROR }

data class VoiceAiState(
    val phase: VoiceAiPhase = VoiceAiPhase.IDLE,
    val partialTranscript: String = "",
    val lastError: String = ""
)

/**
 * One speech-to-text turn on the phone (Android SpeechRecognizer, Hebrew/English), using the glasses
 * Bluetooth mic when available and showing "Listening…" + live partial text on the glasses.
 */
class VoiceAiEngine(
    private val context: Context,
    private val settingsStore: SettingsStore,
    private val transport: GlassesTransport,
    private val secretStore: SecretStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var turnEnd: (() -> Unit)? = null
    private var feed: RecognizerAudioFeed? = null
    /** Changes when a turn ends: delayed starts and retries of an ended turn must not run. */
    private var turnId = 0
    /** Set to stop a cloud-provider recording in progress. */
    private var cloudCancel: AtomicBoolean? = null
    /** Languages whose recognizer rejected supplied audio (no offline pack); they use the phone mic. */
    private val noOfflineFeedLanguages = mutableSetOf<String>()

    private val _state = MutableStateFlow(VoiceAiState())
    val state: StateFlow<VoiceAiState> = _state.asStateFlow()

    /**
     * Listens once and calls [onTranscript] with the recognized text.
     * [onTurnEnd] always runs when the turn is over (text, silence or error), before [onTranscript].
     */
    fun startVoiceTurn(
        fromGlassesButton: Boolean = false,
        promptHeader: String = "AI",
        listeningHint: String? = null,
        onTurnEnd: (() -> Unit)? = null,
        testPcm: ByteArray? = null,
        onTranscript: (String) -> Unit
    ) {
        mainHandler.post {
            endTurn()
            turnEnd = onTurnEnd
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                fail("Speech recognition unavailable", fromGlassesButton)
                return@post
            }
            _state.value = VoiceAiState(phase = VoiceAiPhase.LISTENING)
            val routedBtMic = settingsStore.settings.value.recorderUseBluetoothMic && BluetoothMicRouter.acquireGlassesMic(context)
            // The recognizer is really listening only after the glasses mic link opens (~3 s); words spoken before
            // are lost, so say "One moment…" until then, and beep + "Listening…" once ready.
            // A long-press opens the glasses' own Voice AI view, which keeps their mic (we get silence) and ignores
            // our text: close it now and use pop-up banners (the live-text view shows the translation app loading).
            scope.launch {
                val wait = if (routedBtMic) "One moment…" else listeningHint
                if (fromGlassesButton) {
                    transport.sendAckTracked(MemoProtocol.voiceAiClose(), waitAck = false)
                    transport.showTextOnGlasses(wait ?: "Listening…", promptHeader, useNotificationChannel = true)
                } else {
                    showListening(promptHeader, wait)
                }
            }
            listeningCue = {
                scope.launch {
                    if (fromGlassesButton) {
                        beep()
                        transport.showTextOnGlasses(listeningHint ?: "Listening…", promptHeader, useNotificationChannel = true)
                    } else {
                        showListening(promptHeader, listeningHint)
                    }
                }
            }
            // Give the Bluetooth SCO link time to open before the recognizer grabs the mic.
            // Feed the glasses mic to the recognizer when Android lets us record in the background
            // (service started with the microphone type, i.e. the app was opened since the last update).
            val useGlassesMic = routedBtMic && GlassesForegroundService.micAllowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            if (routedBtMic && !GlassesForegroundService.micAllowed && fromGlassesButton) {
                // Android only grants background mic access after the app has been opened (e.g. after an update).
                Log.w(TAG, "no background mic permission: open the app once to use the glasses mic")
                scope.launch { showMessage("Open OpenMemo on the phone once to use the glasses mic", holdMs = 4_000L) }
            }
            val useCloud = cloudProviderReady() && (testPcm != null || GlassesForegroundService.micAllowed)
            if (!useCloud && settingsStore.settings.value.speechProvider !in setOf(SpeechProvider.PHONE, SpeechProvider.ON_DEVICE)) {
                Log.w(TAG, "speech provider not usable now (not configured, or no background mic); using the phone recognizer")
            }
            val turn = turnId
            mainHandler.postDelayed({
                if (turn != turnId) return@postDelayed
                if (useCloud) listenWithCloud(fromGlassesButton, onTranscript, testPcm)
                else listen(fromGlassesButton, onTranscript, useGlassesMic = useGlassesMic, testPcm = testPcm)
            }, if (routedBtMic) 2800L else 0L)
        }
    }

    fun stopListening() = mainHandler.post {
        if (_state.value.phase == VoiceAiPhase.LISTENING) _state.value = VoiceAiState()
        endTurn()
    }

    /** Shows "Listening…" and beeps once the recognizer is ready (set per turn). */
    @Volatile private var listeningCue: (() -> Unit)? = null

    /** Short beep in the glasses (the call audio path is open while listening) when we start listening. */
    private fun beep() = runCatching {
        android.media.ToneGenerator(android.media.AudioManager.STREAM_VOICE_CALL, 70).apply {
            startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 120)
            mainHandler.postDelayed({ release() }, 400L)
        }
    }

    /** Briefly confirms what a voice command did, in the long-press Voice AI view, then closes it. */
    fun confirmOnGlasses(text: String) {
        scope.launch { showMessage(text, holdMs = 1_500L) }
    }

    /** Live-text "Listening…" for a turn started from the phone. */
    private suspend fun showListening(header: String, hint: String?) =
        transport.showTextOnGlasses(hint ?: "Listening…", header, useNotificationChannel = false)

    /**
     * Result of a long-press turn as a pop-up banner. The glasses' own Voice AI view ignores text we send it
     * (lens screenshots keep "I'm listening, please speak."); the live-text view first shows the translation
     * app loading. The close is repeated in case the view came back.
     */
    private suspend fun showMessage(message: String, holdMs: Long = 3_000L) {
        transport.showTextOnGlasses(message, "AI", useNotificationChannel = true)
        delay(holdMs)
        transport.sendAckTracked(MemoProtocol.voiceAiClose(), waitAck = false)
    }

    private fun listen(
        fromGlassesButton: Boolean,
        onTranscript: (String) -> Unit,
        attempt: Int = 0,
        useGlassesMic: Boolean = false,
        testPcm: ByteArray? = null
    ) {
        if (_state.value.phase != VoiceAiPhase.LISTENING) return
        // Only one recognizer and mic feed at a time: an orphaned one keeps the mic busy for every app.
        recognizer?.destroy()
        closeFeed()
        val onDevice = settingsStore.settings.value.speechProvider == SpeechProvider.ON_DEVICE &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        val sr = if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = sr
        var finished = false
        // With supplied audio the recognizer may never end on its own: finish ourselves after a pause in the words.
        val finishWithPartial = Runnable {
            if (finished || recognizer !== sr) return@Runnable
            finished = true
            deliver(_state.value.partialTranscript, fromGlassesButton, onTranscript)
        }
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                Log.d(TAG, "ready")
                listeningCue?.invoke()
                listeningCue = null
            }
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit

            override fun onError(error: Int) {
                val msg = when (error) {
                    // CLIENT: we stopped a session that heard no words (our time limit).
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_CLIENT -> "Didn't catch that - try again"
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Listening timed out"
                    SpeechRecognizer.ERROR_AUDIO -> "Microphone error"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission needed"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                    SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "No connection to speech service"
                    else -> "Speech error ($error)"
                }
                Log.w(TAG, "recognizer error $error (attempt ${attempt + 1})")
                if (finished) return
                mainHandler.removeCallbacks(finishWithPartial)
                // Stopping a supplied-audio session reports an error even when words were heard: keep them.
                if (_state.value.partialTranscript.isNotEmpty()) {
                    finished = true
                    deliver(_state.value.partialTranscript, fromGlassesButton, onTranscript)
                    return
                }
                // Google's online recognizer drops connections now and then (marked retryable): try once more.
                // Supplied audio only works with an offline language pack (Google has none for Hebrew):
                // fall back to the recognizer's own (phone) mic and don't try the glasses mic for this language again.
                if (feed != null && testPcm == null && error in FEED_REJECTED_ERRORS) {
                    noOfflineFeedLanguages += settingsStore.settings.value.aiLanguage
                    sr.destroy()
                    recognizer = null
                    closeFeed()
                    val turn = turnId
                    mainHandler.post { if (turn == turnId) listen(fromGlassesButton, onTranscript, attempt, useGlassesMic = false) }
                    return
                }
                if (error in RETRYABLE_ERRORS && attempt == 0) {
                    sr.destroy()
                    recognizer = null
                    closeFeed()
                    val turn = turnId
                    mainHandler.postDelayed({ if (turn == turnId) listen(fromGlassesButton, onTranscript, 1, useGlassesMic, testPcm) }, 300L)
                    return
                }
                fail(msg, fromGlassesButton)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = firstResult(partialResults)
                if (partial.isEmpty() || partial == _state.value.partialTranscript) return
                Log.d(TAG, "partial: $partial")
                mainHandler.removeCallbacks(finishWithPartial)
                mainHandler.postDelayed(finishWithPartial, PAUSE_AFTER_WORDS_MS)
                _state.value = _state.value.copy(partialTranscript = partial)
            }

            override fun onResults(results: Bundle?) {
                if (finished) return
                finished = true
                mainHandler.removeCallbacks(finishWithPartial)
                // Some recognizers (Pixel's on-device one with supplied audio) end with an empty final result; keep the last partial.
                deliver(firstResult(results).ifEmpty { _state.value.partialTranscript }, fromGlassesButton, onTranscript)
            }
        })
        val intent = recognizerIntent()
        requestOfflinePackOnce(sr, intent)
        feed = when {
            testPcm != null -> RecognizerAudioFeed.fromPcm(testPcm)
            useGlassesMic && settingsStore.settings.value.aiLanguage !in noOfflineFeedLanguages -> RecognizerAudioFeed.fromGlassesMic()
            else -> null
        }
        feed?.addTo(intent)
        Log.i(TAG, "listening (${if (onDevice) "on-device" else "Google"} recognizer) via ${if (testPcm != null) "test clip" else if (feed != null) "glasses mic" else "recognizer's own mic"}")
        sr.startListening(intent)
        // Noise or music can keep the recognizer "hearing speech" for a minute; stop and take the result.
        mainHandler.postDelayed({ if (recognizer === sr) sr.stopListening() }, MAX_LISTEN_MS)
    }

    private fun cloudProviderReady(): Boolean {
        val s = settingsStore.settings.value
        return when (s.speechProvider) {
            SpeechProvider.PHONE, SpeechProvider.ON_DEVICE -> false
            SpeechProvider.CUSTOM -> s.speechCustomUrl.isNotBlank()
            SpeechProvider.OPENAI, SpeechProvider.ELEVENLABS, SpeechProvider.GEMINI -> secretStore.speechApiKey(s.speechProvider).isNotEmpty()
        }
    }

    /** Records the glasses mic until you stop talking, then sends the clip to the chosen speech provider. */
    private fun listenWithCloud(fromGlassesButton: Boolean, onTranscript: (String) -> Unit, testPcm: ByteArray?) {
        if (_state.value.phase != VoiceAiPhase.LISTENING) return
        val cancel = AtomicBoolean(false)
        cloudCancel = cancel
        val s = settingsStore.settings.value
        listeningCue?.invoke() // recording starts now
        listeningCue = null
        scope.launch {
            val pcm = testPcm ?: GlassesMicRecorder.recordUtterance(cancel)
            if (cancel.get()) return@launch
            if (pcm.isEmpty()) {
                // Nothing was said: do not send silence to the speech service (it tends to invent a word for it).
                mainHandler.post {
                    if (cloudCancel !== cancel) return@post
                    cloudCancel = null
                    deliver("", fromGlassesButton, onTranscript)
                }
                return@launch
            }
            Log.i(TAG, "recorded ${pcm.size / 32} ms; sending to ${s.speechProvider}")
            if (fromGlassesButton) transport.showTextOnGlasses("…", "AI", useNotificationChannel = false)
            val result = runCatching {
                CloudSpeechToText.transcribe(
                    s.speechProvider, s.speechCustomUrl, secretStore.speechApiKey(s.speechProvider),
                    s.aiLanguage, GlassesMicRecorder.toWav(pcm), live = true
                )
            }
            mainHandler.post {
                if (cloudCancel !== cancel) return@post
                cloudCancel = null
                result.onFailure { e ->
                    Log.w(TAG, "speech provider failed: ${e.message}")
                    fail("Speech service error: ${e.message}", fromGlassesButton)
                }.onSuccess { text ->
                    Log.i(TAG, "heard: $text")
                    _state.value = VoiceAiState(partialTranscript = text)
                    endTurn()
                    if (text.isNotEmpty()) onTranscript(text)
                    else if (fromGlassesButton) scope.launch { showMessage("Didn't catch that - try again") }
                }
            }
        }
    }

    private fun deliver(text: String, fromGlassesButton: Boolean, onTranscript: (String) -> Unit) {
        Log.i(TAG, "heard: $text")
        _state.value = VoiceAiState(partialTranscript = text)
        endTurn()
        if (text.isNotEmpty()) onTranscript(text)
        else if (fromGlassesButton) scope.launch { showMessage("Didn't catch that - try again") }
    }

    private fun closeFeed() {
        feed?.close()
        feed = null
    }

    private fun recognizerIntent(): Intent {
        val lang = settingsStore.settings.value.aiLanguage
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            // No EXTRA_PREFER_OFFLINE: without an offline language pack (common for Hebrew) it fails with error 12.
            if (lang != "auto") {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang)
            } else {
                // Spanish first, and let the recognizer switch to English by itself (Android 14+, where it supports it).
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-MX")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "es-MX")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val both = arrayListOf("es-MX", "en-US")
                    putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                    putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES, both)
                    putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
                    putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, both)
                }
            }
        }
    }

    /**
     * Asks Android (13+) once per language to download the offline speech pack, so recognition stops
     * depending on Google's servers. Android downloads it in the background when the recognizer supports it.
     */
    private fun requestOfflinePackOnce(sr: SpeechRecognizer, intent: Intent) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val lang = settingsStore.settings.value.aiLanguage
        val prefs = context.getSharedPreferences("openmemo_speech", Context.MODE_PRIVATE)
        if (prefs.getBoolean("offline_pack_requested_$lang", false)) return
        prefs.edit().putBoolean("offline_pack_requested_$lang", true).apply()
        Log.i(TAG, "requesting offline speech pack for $lang")
        sr.triggerModelDownload(intent)
    }

    private fun fail(message: String, showOnGlasses: Boolean) {
        _state.value = VoiceAiState(phase = VoiceAiPhase.ERROR, lastError = message)
        endTurn()
        if (showOnGlasses) scope.launch { showMessage(message) }
    }

    /** Releases the recognizer and mic, then runs the turn-end callback once. Main thread. */
    private fun endTurn() {
        turnId++
        recognizer?.let { runCatching { it.stopListening() }; it.destroy() }
        recognizer = null
        closeFeed()
        cloudCancel?.set(true)
        cloudCancel = null
        BluetoothMicRouter.releaseGlassesMic(context)
        val end = turnEnd
        turnEnd = null
        end?.invoke()
    }

    private fun firstResult(bundle: Bundle?): String = TeleprompterVoiceFollower.cleanSpeechText(
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
    )

    private companion object {
        const val TAG = "OpenMemoVoice"
        const val MAX_LISTEN_MS = 10_000L
        const val PAUSE_AFTER_WORDS_MS = 1_200L
        val FEED_REJECTED_ERRORS = setOf(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED)
        val RETRYABLE_ERRORS = setOf(
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
            SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED
        )
    }
}
