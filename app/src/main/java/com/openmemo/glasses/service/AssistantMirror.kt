package com.openmemo.glasses.service

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** One piece of text (or one labelled button) on the assistant's screen. */
data class ScreenText(
    val text: String,
    val clickable: Boolean,
    val editable: Boolean,
    val viewId: String = ""
)

/**
 * The phone's assistant (Gemini) on the glasses: after OpenMemo opens it, its microphone button is
 * tapped so it listens, and what it shows (what it heard, then its answer) is copied to the lens.
 * This object holds the session state and the text rules; [AssistantMirrorService] reads the screen.
 */
object AssistantMirror {
    val PACKAGES = setOf("com.google.android.googlequicksearchbox", "com.google.android.apps.bard")
    const val SESSION_MS = 45_000L
    /** However busy the screen stays, a session never outlives this. */
    const val SESSION_MAX_MS = 300_000L
    const val MIC_TAP_MS = 8_000L
    const val MAX_LENS_CHARS = 150 // what one screen of the glasses holds

    @Volatile private var sessionUntilMs = 0L
    @Volatile private var micTapUntilMs = 0L
    @Volatile private var sessionHardEndMs = 0L

    /** Text for the lens (already shortened). Set by the app. */
    @Volatile var onScreen: ((String) -> Unit)? = null
    /** A line for the packet log (Settings → Advanced), to see what the mirror found. Set by the app. */
    @Volatile var note: ((String) -> Unit)? = null

    /** Called when OpenMemo opens the assistant. */
    fun begin(nowMs: Long = System.currentTimeMillis()) {
        sessionUntilMs = nowMs + SESSION_MS
        sessionHardEndMs = nowMs + SESSION_MAX_MS
        micTapUntilMs = nowMs + MIC_TAP_MS
    }

    fun end() {
        sessionUntilMs = 0L
        micTapUntilMs = 0L
    }

    fun sessionActive(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs < sessionUntilMs
    fun micTapWanted(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs < micTapUntilMs
    fun micTapped() { micTapUntilMs = 0L }
    /** The screen changed: the session lives on while the assistant keeps talking. */
    fun touch(nowMs: Long = System.currentTimeMillis()) {
        if (sessionActive(nowMs)) sessionUntilMs = minOf(nowMs + SESSION_MS, sessionHardEndMs)
    }

    /** Whether a button with this label (or view id) is the one that starts voice input. */
    fun isMicLabel(label: String, viewId: String = ""): Boolean {
        val l = label.lowercase().trim()
        val id = viewId.substringAfterLast('/').lowercase()
        if (l.length > 40 || NOT_MIC.any { l.contains(it) || id.contains(it) }) return false
        val idWords = id.split('_', '-', '.')
        return MIC_WORDS.any { l.contains(it) } || MIC_STARTS.any { l.startsWith(it) } || l == "mic" ||
            "mic" in idWords || "microphone" in idWords || id.contains("voice_input")
    }

    /**
     * What to put on the lens from everything on the assistant's screen: the sentence being dictated
     * while there is one, otherwise the conversation text (the question and the answer), newest last.
     * Returns null when there is nothing worth showing.
     */
    fun pick(nodes: List<ScreenText>): String? {
        val dictated = nodes.firstOrNull { it.editable && it.text.isNotBlank() }?.text?.trim()
        val body = nodes.asSequence()
            .filter { !it.editable && !it.clickable }
            .map { it.text.trim() }
            .filter { it.length >= MIN_TEXT && !isChrome(it) }
            .distinct()
            .toList()
        val text = when {
            !dictated.isNullOrBlank() -> "“$dictated”"
            body.isNotEmpty() -> body.joinToString("\n")
            else -> return null
        }
        return tail(text, MAX_LENS_CHARS)
    }

    /** The end of [text], cut at a word, so the newest words of a growing answer stay on the lens. */
    fun tail(text: String, max: Int): String {
        if (text.length <= max) return text
        val cut = text.takeLast(max - 1)
        val space = cut.indexOf(' ')
        return "…" + (if (space in 0 until 30) cut.substring(space + 1) else cut)
    }

    /** Hints and disclaimers of the assistant's own screen, not part of the conversation. */
    private fun isChrome(text: String): Boolean {
        val l = text.lowercase()
        return l.length < 120 && (l.contains("gemini") || CHROME_STARTS.any { l.startsWith(it) })
    }

    private const val MIN_TEXT = 4
    private val MIC_WORDS = listOf("micrófono", "microfono", "microphone")
    private val MIC_STARTS = listOf("voice input", "entrada de voz", "usar voz", "use voice", "hablar", "dictar", "dictate")
    private val NOT_MIC = listOf("live", "stop", "deten", "silenc", "mute", "pausa", "pause", "desactiv", "apagar", "turn off")
    private val CHROME_STARTS = listOf("escribe, habla", "type, talk", "pregunta a", "ask ")
}

/**
 * Accessibility service limited to the Google assistant's windows (see assistant_mirror_service.xml).
 * It does nothing until OpenMemo itself opens the assistant ([AssistantMirror.begin]).
 */
class AssistantMirrorService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var pending: Runnable? = null
    private var pendingSinceMs = 0L
    private var lastShown = ""
    private var micReported = false

    override fun onServiceConnected() {
        instance = this
        running = true
    }

    override fun onDestroy() {
        running = false
        instance = null
        restoreSound()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg !in AssistantMirror.PACKAGES || !AssistantMirror.sessionActive()) return
        val now = System.currentTimeMillis()
        // Wait for the screen to settle, but not forever while an answer keeps growing.
        if (pending != null && now - pendingSinceMs > MAX_WAIT_MS) return
        pending?.let { handler.removeCallbacks(it) }
        if (pending == null) pendingSinceMs = now
        val r = Runnable {
            pending = null
            runCatching { scan() }.onFailure { Log.w(TAG, "scan failed: ${it.message}") }
        }
        pending = r
        handler.postDelayed(r, SETTLE_MS)
    }

    private fun assistantRoots(): List<AccessibilityNodeInfo> {
        val fromWindows = runCatching { windows.mapNotNull { it.root } }.getOrDefault(emptyList())
            .filter { it.packageName?.toString() in AssistantMirror.PACKAGES }
        if (fromWindows.isNotEmpty()) return fromWindows
        val active = runCatching { rootInActiveWindow }.getOrNull()
        return if (active != null && active.packageName?.toString() in AssistantMirror.PACKAGES) listOf(active) else emptyList()
    }

    private fun scan() {
        if (!AssistantMirror.sessionActive()) return
        val roots = assistantRoots()
        if (roots.isEmpty()) return
        AssistantMirror.touch()
        val texts = ArrayList<ScreenText>()
        val buttons = ArrayList<Pair<String, AccessibilityNodeInfo>>()
        var count = 0
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 40 || count > MAX_NODES) return
            count++
            val id = node.viewIdResourceName.orEmpty()
            val editable = node.isEditable
            val shown = if (editable && node.isShowingHintText) "" else node.text?.toString().orEmpty()
            val label = shown.ifBlank { node.contentDescription?.toString().orEmpty() }
            if (node.isClickable && (label.isNotBlank() || id.isNotBlank())) buttons.add((label + "|" + id) to node)
            if (shown.isNotBlank() || editable) texts.add(ScreenText(shown, node.isClickable, editable, id))
            for (i in 0 until node.childCount) walk(runCatching { node.getChild(i) }.getOrNull(), depth + 1)
        }
        roots.forEach { walk(it, 0) }

        if (AssistantMirror.micTapWanted()) {
            val mic = buttons.firstOrNull { (key, _) -> AssistantMirror.isMicLabel(key.substringBefore('|'), key.substringAfter('|')) }
            if (mic != null) {
                val ok = mic.second.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                AssistantMirror.micTapped()
                AssistantMirror.note?.invoke("GEM mic tap ${if (ok) "ok" else "refused"}: ${mic.first.take(60)}")
            } else if (!micReported) {
                micReported = true
                AssistantMirror.note?.invoke("GEM no mic button yet. Buttons: " + buttons.joinToString("; ") { it.first.take(28) }.take(400))
            }
        } else {
            micReported = false
        }

        val text = AssistantMirror.pick(texts) ?: return
        if (text == lastShown) return
        lastShown = text
        AssistantMirror.note?.invoke("GEM text (${texts.size} nodes): ${text.take(70)}")
        AssistantMirror.onScreen?.invoke(text)
    }

    /** Whether the assistant is on screen right now. */
    fun assistantOnScreen(): Boolean = runCatching { assistantRoots().isNotEmpty() }.getOrDefault(false)

    /** Closes the assistant (Back, and Home if it is still there). */
    fun closeAssistant() {
        AssistantMirror.end()
        lastShown = ""
        // Everything clickable on the assistant's screen, by label.
        val buttons = ArrayList<Pair<String, AccessibilityNodeInfo>>()
        fun collect(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 40 || buttons.size > 200) return
            val label = (node.text?.toString().orEmpty().ifBlank { node.contentDescription?.toString().orEmpty() }).trim().lowercase()
            if (label.isNotEmpty() && label.length <= 40) {
                var target: AccessibilityNodeInfo? = node
                while (target != null && !target.isClickable) target = target.parent
                if (target != null) buttons.add(label to target)
            }
            for (i in 0 until node.childCount) collect(runCatching { node.getChild(i) }.getOrNull(), depth + 1)
        }
        runCatching { assistantRoots().forEach { collect(it, 0) } }
        AssistantMirror.note?.invoke("GEM buttons: " + buttons.map { it.first }.distinct().joinToString("; ").take(500))
        // 1. Its own "stop talking" button, when it shows one.
        val stop = buttons.firstOrNull { (label, _) -> STOP_WORDS.any { label.contains(it) } && !label.contains("micr") }
        val stopped = stop?.second?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        // 2. Take the sound away from it, and 3. mute the phone's media sound until it has finished talking:
        // closing the window alone leaves the assistant reading its answer aloud.
        val audio = getSystemService(android.media.AudioManager::class.java)
        val focus = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN).build()
        runCatching { audio?.requestAudioFocus(focus) }
        handler.postDelayed({ runCatching { audio?.abandonAudioFocusRequest(focus) } }, 1_500L)
        muteUntilQuiet(audio)
        // 4. Its own Close button when there is one, else Back; Home if it is still there.
        val close = buttons.firstOrNull { it.first in CLOSE_LABELS }
        val clicked = close?.second?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        AssistantMirror.note?.invoke("GEM close: " + (if (clicked) "Close button" else "Back") + (if (stopped) ", stop button '${stop?.first}'" else ", no stop button"))
        if (!clicked) performGlobalAction(GLOBAL_ACTION_BACK)
        handler.postDelayed({ if (assistantOnScreen()) performGlobalAction(GLOBAL_ACTION_HOME) }, 600L)
    }

    private var unmute: Runnable? = null

    /** Gives the media sound back at once (a new question is starting, or the service is going away). */
    fun restoreSound() {
        val pending = unmute ?: return
        handler.removeCallbacks(pending)
        unmute = null
        val audio = getSystemService(android.media.AudioManager::class.java) ?: return
        runCatching { audio.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_UNMUTE, 0) }
    }

    /** Mutes media sound now and gives it back once nothing is playing any more (20 s at most). */
    private fun muteUntilQuiet(audio: android.media.AudioManager?) {
        audio ?: return
        val stream = android.media.AudioManager.STREAM_MUSIC
        if (unmute == null && runCatching { audio.isStreamMute(stream) }.getOrDefault(false)) return // the user muted it
        runCatching { audio.adjustStreamVolume(stream, android.media.AudioManager.ADJUST_MUTE, 0) }
        unmute?.let { handler.removeCallbacks(it) }
        val started = System.currentTimeMillis()
        val check = object : Runnable {
            override fun run() {
                val elapsed = System.currentTimeMillis() - started
                val playing = runCatching { audio.isMusicActive }.getOrDefault(false)
                if (elapsed >= MUTE_MAX_MS || (elapsed >= 1_500L && !playing)) {
                    runCatching { audio.adjustStreamVolume(stream, android.media.AudioManager.ADJUST_UNMUTE, 0) }
                    unmute = null
                } else {
                    handler.postDelayed(this, 500L)
                }
            }
        }
        unmute = check
        handler.postDelayed(check, 500L)
    }

    companion object {
        private const val TAG = "OpenMemoMirror"
        private const val SETTLE_MS = 350L
        private const val MAX_WAIT_MS = 2_000L
        private const val MAX_NODES = 600
        private val CLOSE_LABELS = setOf("close", "cerrar")
        private val STOP_WORDS = listOf("stop", "deten", "paus", "parar", "mute", "silenc")
        private const val MUTE_MAX_MS = 20_000L
        /** Whether Android has the service switched on (Settings → Accessibility). */
        @Volatile var running = false
            private set
        @Volatile var instance: AssistantMirrorService? = null
            private set
    }
}
