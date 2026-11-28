package com.openmemo.glasses.ai

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import com.openmemo.glasses.bluetooth.BluetoothMicRouter
import com.openmemo.glasses.data.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class VoiceFollowState(
    val isListening: Boolean = false,
    val lastHeard: String = "",
    val matchedWordIndex: Int = 0,
    val totalWords: Int = 0,
    val statusText: String = "Off"
)

/**
 * Continuous SpeechRecognizer word-matcher for the Teleprompter.
 * Listens via the glasses Bluetooth mic (with automatic fallback to phone mic),
 * matches spoken partial/final words forward through the script (Hebrew & English),
 * and calls [onWordIndexAdvanced] whenever the speaker progresses.
 */
class TeleprompterVoiceFollower(
    private val context: Context,
    private val settingsStore: SettingsStore
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var active = false
    private var scriptWords: List<String> = emptyList()
    private var cursorWordIndex = 0
    private var onWordAdvanced: ((Int) -> Unit)? = null
    private var restartRunnable: Runnable? = null

    private val _state = MutableStateFlow(VoiceFollowState())
    val state: StateFlow<VoiceFollowState> = _state.asStateFlow()

    fun start(
        scriptText: String,
        startWordIndex: Int,
        languageCode: String,
        onAdvance: (Int) -> Unit
    ) {
        mainHandler.post {
            stopInternal()
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                Log.w(TAG, "SpeechRecognizer not available on this device")
                _state.value = VoiceFollowState(statusText = "Speech recognition unavailable")
                return@post
            }
            scriptWords = tokenize(scriptText)
            cursorWordIndex = startWordIndex.coerceIn(0, (scriptWords.size - 1).coerceAtLeast(0))
            onWordAdvanced = onAdvance
            active = true
            _state.value = VoiceFollowState(
                isListening = true,
                matchedWordIndex = cursorWordIndex,
                totalWords = scriptWords.size,
                statusText = "Listening (glasses/phone mic)..."
            )
            if (settingsStore.settings.value.recorderUseBluetoothMic) {
                BluetoothMicRouter.acquireGlassesMic(context)
            }
            // Brief settle delay so BT HFP/SCO audio route opens before recognizer starts
            scheduleSessionStart(languageCode, delayMs = 260L)
        }
    }

    fun syncCursor(wordIndex: Int) {
        cursorWordIndex = wordIndex.coerceIn(0, (scriptWords.size - 1).coerceAtLeast(0))
        _state.value = _state.value.copy(matchedWordIndex = cursorWordIndex)
    }

    fun stop() {
        mainHandler.post { stopInternal() }
    }

    private fun stopInternal() {
        active = false
        restartRunnable?.let { mainHandler.removeCallbacks(it) }
        restartRunnable = null
        runCatching { recognizer?.stopListening() }
        runCatching { recognizer?.destroy() }
        recognizer = null
        BluetoothMicRouter.releaseGlassesMic(context)
        _state.value = _state.value.copy(isListening = false, statusText = "Off")
    }

    private fun scheduleSessionStart(languageCode: String, delayMs: Long) {
        restartRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            if (!active) return@Runnable
            beginRecognitionSession(languageCode)
        }
        restartRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun beginRecognitionSession(languageCode: String) {
        runCatching { recognizer?.destroy() }
        val sr = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                Log.d(TAG, "ready for speech ($languageCode)")
                _state.value = _state.value.copy(statusText = "Listening — speak your script")
            }
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit

            override fun onPartialResults(partialResults: Bundle?) {
                val text = cleanSpeechText(
                    partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                )
                if (text.isNotEmpty()) {
                    processTranscript(text)
                }
            }

            override fun onResults(results: Bundle?) {
                val text = cleanSpeechText(
                    results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                )
                if (text.isNotEmpty()) {
                    processTranscript(text)
                }
                if (active) {
                    scheduleSessionStart(languageCode, delayMs = 200L)
                }
            }

            override fun onError(error: Int) {
                Log.d(TAG, "SpeechRecognizer error=$error")
                if (!active) return
                if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    _state.value = _state.value.copy(isListening = false, statusText = "Mic permission required")
                    stopInternal()
                    return
                }
                // Restart automatically on timeout / no-match / busy so teleprompter keeps following
                val backoff = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 600L else 250L
                scheduleSessionStart(languageCode, delayMs = backoff)
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            if (languageCode != "auto") {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageCode)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageCode)
            }
        }
        sr.startListening(intent)
    }

    private fun processTranscript(transcript: String) {
        _state.value = _state.value.copy(lastHeard = transcript)
        val spoken = tokenize(transcript)
        if (spoken.isEmpty() || scriptWords.isEmpty()) return

        val nextIdx = matchForwardWordIndex(scriptWords, cursorWordIndex, spoken)
        Log.d(TAG, "heard=\"$transcript\" cursor=$cursorWordIndex -> $nextIdx")
        if (nextIdx > cursorWordIndex) {
            cursorWordIndex = nextIdx
            _state.value = _state.value.copy(matchedWordIndex = cursorWordIndex)
            onWordAdvanced?.invoke(cursorWordIndex)
        }
    }

    companion object {
        private const val TAG = "OpenMemoPrompter"
        private val NON_WORD_REGEX = Regex("[^\\p{L}\\p{N}]+")

        fun cleanSpeechText(raw: String): String {
            return raw.filterNot { ch ->
                Character.isISOControl(ch) || Character.getType(ch) == Character.FORMAT.toInt()
            }.trim().takeIf { s -> s.any { it.isLetterOrDigit() } }.orEmpty()
        }

        fun tokenize(text: String): List<String> =
            cleanSpeechText(text)
                .lowercase()
                .split(NON_WORD_REGEX)
                .filter { it.isNotEmpty() }

        /**
         * Finds the furthest confident forward match of the recent spoken words
         * within a lookahead window starting at [currentIdx].
         */
        fun matchForwardWordIndex(
            scriptWords: List<String>,
            currentIdx: Int,
            spokenWords: List<String>,
            lookahead: Int = 28
        ): Int {
            if (scriptWords.isEmpty() || spokenWords.isEmpty()) return currentIdx
            val start = currentIdx.coerceIn(0, scriptWords.lastIndex)
            val end = (start + lookahead).coerceAtMost(scriptWords.lastIndex)
            val tail = spokenWords.takeLast(4)

            // Prefer 2-word consecutive match (very high confidence, avoids jumping on common words like "the"/"את")
            if (tail.size >= 2) {
                val w1 = tail[tail.lastIndex - 1]
                val w2 = tail[tail.lastIndex]
                for (i in start until end) {
                    if (wordsMatch(scriptWords[i], w1) && wordsMatch(scriptWords[i + 1], w2)) {
                        return i + 1
                    }
                }
            }

            // Fallback: single-word match within a tighter near window (next 10 words) for distinctive words (len >= 3)
            val lastWord = tail.last()
            if (lastWord.length >= 3) {
                val nearEnd = (start + 10).coerceAtMost(scriptWords.lastIndex)
                for (i in (start + 1)..nearEnd) {
                    if (wordsMatch(scriptWords[i], lastWord)) {
                        return i
                    }
                }
            }
            return currentIdx
        }

        private fun wordsMatch(expected: String, heard: String): Boolean {
            if (expected == heard) return true
            if (expected.length >= 4 && heard.length >= 4) {
                if (expected.startsWith(heard.take(4)) || heard.startsWith(expected.take(4))) return true
            }
            return false
        }
    }
}
