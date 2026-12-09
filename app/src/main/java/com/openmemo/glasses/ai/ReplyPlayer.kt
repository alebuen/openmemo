package com.openmemo.glasses.ai

import android.content.Context
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import com.openmemo.glasses.MainActivity
import androidx.core.app.NotificationCompat
import android.content.Intent
import android.app.PendingIntent
import android.app.NotificationManager
import android.app.NotificationChannel
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.util.Log
import com.openmemo.glasses.bluetooth.ConnectionState
import com.openmemo.glasses.bluetooth.GlassesTransport
import com.openmemo.glasses.data.SettingsStore
import com.openmemo.glasses.protocol.HebrewGlyphEngine
import com.openmemo.glasses.protocol.MemoProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Set by features (teleprompter, plugins) while they own the glasses display. */
object GlassesDisplayOwner {
    @Volatile
    var busyWith: String? = null

    /** True while a feature wants phone notifications kept off the glasses (e.g. live guitar sheet). */
    @Volatile
    var muteNotifications: Boolean = false
}

/**
 * Plays AI replies one at a time: text on the glasses, voice through the phone's media output
 * (= the glasses speakers when connected). Urgent replies jump the queue and interrupt playback.
 */
class ReplyPlayer(
    private val context: Context,
    private val settingsStore: SettingsStore,
    private val transport: GlassesTransport
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()
    private val queue = ArrayDeque<Pair<AiReply, Boolean>>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val urgentArrived = Channel<Unit>(Channel.CONFLATED)
    /** Only one piece of audio at a time, whether it comes from the queue or from Replay. */
    private val audioLock = Mutex()
    /** Stops the audio that is playing right now (set while playing, main thread only). */
    private var stopCurrent: (() -> Unit)? = null
    private var closeDisplayJob: Job? = null
    @Volatile private var playJob: Job? = null

    /** Drops every answer that waits or is being shown: only the newest question matters. */
    /** True while our text page is (as far as we know) on the lens. */
    fun showing(): Boolean = pageOpen

    fun clear(closeLens: Boolean = true) {
        synchronized(queue) { queue.clear() }
        playJob?.cancel()
        stopCurrentAudio()
        if (!closeLens) return
        closeDisplayJob?.cancel()
        // Also when nothing seems open: after a press the glasses may have left our page on their own.
        pageOpen = false
        scope.launch { transport.sendAckTracked(MemoProtocol.teleprompterStop(), waitAck = false) }
    }
    @Volatile
    private var pageOpen = false
    private val tones = ToneGenerator(AudioManager.STREAM_MUSIC, 80)

    init {
        scope.launch {
            while (true) {
                val next = synchronized(queue) { queue.removeFirstOrNull() }
                if (next == null) {
                    wake.receive()
                    continue
                }
                // Its own job, so a new question can drop the answer that is on screen ([clear]).
                val job = scope.launch {
                    runCatching { play(next.first, next.second) }
                        .onFailure { Log.w(TAG, "playback failed: ${it.message}") }
                }
                playJob = job
                job.join()
            }
        }
    }

    /** [late] = the user has probably moved on; announce with a chime first. */
    fun enqueue(reply: AiReply, late: Boolean) {
        synchronized(queue) {
            if (reply.urgent) queue.addFirst(reply to late) else queue.addLast(reply to late)
        }
        if (reply.urgent) {
            stopCurrentAudio()
            urgentArrived.trySend(Unit)
        }
        wake.trySend(Unit)
    }

    fun replay(audioUrl: String) = scope.launch { playAudio(audioUrl) }

    fun workingChime() {
        if (settingsStore.settings.value.aiWorkingChime) tones.startTone(ToneGenerator.TONE_PROP_BEEP2, 180)
    }

    fun errorTone() = tones.startTone(ToneGenerator.TONE_PROP_NACK, 250)

    /** Shows a status line (Listening… / Thinking…) on the glasses Voice-AI text view. */
    suspend fun showStatus(title: String, text: String) {
        if (!glassesReady()) return
        closeDisplayJob?.cancel()
        if (GlassesDisplayOwner.busyWith != null) transport.showTextOnGlasses(text, title, useNotificationChannel = true)
        else {
            renderPage(title, text)
            // A status with nothing after it (an error, Gemini's last words) must not stay on the lens for good.
            scheduleCloseDisplay()
        }
    }

    private suspend fun play(reply: AiReply, late: Boolean) {
        val expires = reply.expiresAtMs
        if (expires != null && System.currentTimeMillis() > expires) return
        if (late) {
            tones.startTone(ToneGenerator.TONE_PROP_ACK, 220)
            delay(400)
        }
        // §7: without the glasses the reply stays in the AI tab and the phone says so.
        if (!glassesReady()) postNotification(reply)
        var shown = reply.hasText && showAnswer(reply.title, reply.text!!)
        val played = settingsStore.settings.value.aiPlayVoice && reply.audioUrl != null && playAudio(reply.audioUrl)
        // Voice-only reply that couldn't be heard (voice off or download failed): show what it said.
        if (!played && !reply.hasText && reply.transcript != null) shown = showAnswer(reply.title, reply.transcript)
        if (shown && !played) holdForReading()
    }

    /** Silent replies stay on the lens long enough to read before the next one, unless that one is urgent. */
    private suspend fun holdForReading() {
        urgentArrived.tryReceive()
        if (synchronized(queue) { queue.firstOrNull()?.first?.urgent } == true) return
        withTimeoutOrNull(READ_HOLD_MS) { urgentArrived.receive() }
    }

    private fun postNotification(reply: AiReply) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "AI replies", NotificationManager.IMPORTANCE_DEFAULT)
        )
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(reply.title ?: "AI reply")
            .setContentText(reply.text ?: reply.transcript)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        manager.notify(reply.replyId.hashCode(), notification)
    }

    /** Returns false when nothing was put on the lens. */
    private suspend fun showAnswer(title: String?, text: String): Boolean {
        if (!settingsStore.settings.value.aiShowText || !glassesReady()) return false
        if (GlassesDisplayOwner.busyWith != null) {
            transport.showTextOnGlasses(text, title ?: "AI", useNotificationChannel = true)
        } else {
            // A long answer doesn't fit one screen: show it screen by screen, at about the pace it is read aloud,
            // and keep the last screen up for a while. (Before, only the first screen was ever shown.)
            closeDisplayJob?.cancel()
            val rtl = settingsStore.settings.value.visualRtlOrder
            val pages = HebrewGlyphEngine.wrapAndShapeLines(text, PAGE_CHARS, rtl).chunked(PAGE_ROWS - FOCUS_BOX_FIRST_ROW)
            transport.ensureGlyphsForText((title ?: "AI") + "\n" + text)
            for ((index, page) in pages.withIndex()) {
                renderLines(title ?: "AI", page)
                if (index < pages.lastIndex) delay(pageHoldMs(page))
            }
            scheduleCloseDisplay()
        }
        return true
    }

    /** How long one screen stays before the next: about the time it takes to say it. */
    private fun pageHoldMs(lines: List<String>): Long =
        (lines.sumOf { it.length } * MS_PER_CHAR).coerceIn(MIN_PAGE_MS, MAX_PAGE_MS)

    /** One full screen on the glasses (teleprompter view, 8 rows x 36 chars), updated in place. */
    private suspend fun renderPage(title: String, text: String) {
        val rtl = settingsStore.settings.value.visualRtlOrder
        // The teleprompter view always draws a bright focus box over rows 3..5 (firmware, can't be hidden),
        // so the content starts inside the box: title on row 0, rows 1-2 empty, text from row 3 (overflow to 6-7).
        val body = HebrewGlyphEngine.wrapAndShapeLines(text, PAGE_CHARS, rtl).take(PAGE_ROWS - FOCUS_BOX_FIRST_ROW)
        transport.ensureGlyphsForText(title + "\n" + text)
        renderLines(title, body)
    }

    /** Puts [body] (already wrapped, at most one screen) under [title] on the glasses. */
    private suspend fun renderLines(title: String, body: List<String>) {
        val rtl = settingsStore.settings.value.visualRtlOrder
        val lines = listOf(HebrewGlyphEngine.shapeForGlasses(title, rtl), "", "") + body
        val opening = !pageOpen
        if (opening) {
            pageOpen = true
            val s = settingsStore.settings.value
            transport.closeTextDisplay()
            transport.sendAckTracked(
                MemoProtocol.teleprompterStart(
                    fontSize = 1, lineSpace = 1, mode = 1,
                    brightness = s.brightness, position = s.verticalPosition, distance = s.focalDistance, showTimer = false
                ),
                waitAck = true, timeoutMs = 1500L
            )
            delay(600)
        }
        transport.sendAckTracked(MemoProtocol.teleprompterSendPage(1, lines), waitAck = false)
        if (opening) {
            delay(300)
            transport.sendAckTracked(MemoProtocol.teleprompterResume(), waitAck = false)
        }
    }

    private fun scheduleCloseDisplay() {
        closeDisplayJob?.cancel()
        closeDisplayJob = scope.launch {
            delay(DISPLAY_HOLD_MS)
            pageOpen = false
            transport.sendAckTracked(MemoProtocol.teleprompterStop(), waitAck = false)
        }
    }

    private fun glassesReady() = transport.status.value.state == ConnectionState.CONNECTED

    private suspend fun playAudio(url: String): Boolean = audioLock.withLock { playAudioNow(url) }

    private suspend fun playAudioNow(url: String): Boolean {
        val file = runCatching { download(url) }.getOrElse {
            Log.w(TAG, "audio download failed: ${it.message}")
            return false
        }
        return withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val mp = MediaPlayer()
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                var done = false
                fun finish(ok: Boolean) {
                    if (done) return
                    done = true
                    stopCurrent = null
                    mp.release()
                    file.delete()
                    if (cont.isActive) cont.resume(ok)
                }
                stopCurrent = { finish(false) }
                mp.setOnCompletionListener { finish(true) }
                mp.setOnErrorListener { _, what, _ -> Log.w(TAG, "MediaPlayer error $what"); finish(false); true }
                runCatching {
                    mp.setDataSource(file.absolutePath)
                    mp.prepare()
                    mp.start()
                }.onFailure { Log.w(TAG, "audio play failed: ${it.message}"); finish(false) }
                cont.invokeOnCancellation { scope.launch(Dispatchers.Main) { finish(false) } }
            }
        }
    }

    private fun stopCurrentAudio() {
        scope.launch(Dispatchers.Main) { stopCurrent?.invoke() }
    }

    private fun download(url: String): File {
        val out = File.createTempFile("reply_", ".audio", context.cacheDir)
        http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            check(resp.isSuccessful) { "HTTP ${resp.code}" }
            out.outputStream().use { resp.body!!.byteStream().copyTo(it) }
        }
        return out
    }

    private companion object {
        const val TAG = "OpenMemoReplies"
        const val DISPLAY_HOLD_MS = 15_000L
        const val READ_HOLD_MS = 6_000L
        const val MS_PER_CHAR = 70L
        const val MIN_PAGE_MS = 3_500L
        const val MAX_PAGE_MS = 14_000L
        const val CHANNEL_ID = "openmemo_ai_replies"
        const val PAGE_CHARS = 36
        const val PAGE_ROWS = 8
        const val FOCUS_BOX_FIRST_ROW = 3
    }
}
