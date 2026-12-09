package com.openmemo.glasses.ai

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import android.util.Log
import java.util.Locale

/**
 * Reads in-app AI answers aloud with the phone's own text-to-speech. The glasses are the phone's
 * Bluetooth audio output, so the voice is heard in the temples. Nothing is sent anywhere.
 */
class ReplySpeaker(context: Context) {
    @Volatile private var ready = false
    private val ids = AtomicInteger(0)
    private val whenDone = ConcurrentHashMap<String, () -> Unit>()
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ready = status == TextToSpeech.SUCCESS
        if (!ready) Log.w(TAG, "text-to-speech not available (status $status)")
    }

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) { finished(utteranceId) }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { finished(utteranceId) }
            override fun onError(utteranceId: String?, errorCode: Int) { finished(utteranceId) }
        })
    }

    private fun finished(utteranceId: String?) {
        whenDone.remove(utteranceId ?: return)?.invoke()
    }

    /**
     * Speaks [text] in [languageTag] ("es-MX", "en-US"), replacing whatever was being said.
     * [onDone] runs once when it has been said (not when it is cut off by [stop] or by a newer sentence).
     * Returns false when nothing will be said; [onDone] is not called then.
     */
    fun speak(text: String, languageTag: String, onDone: (() -> Unit)? = null): Boolean {
        if (!ready || text.isBlank()) return false
        whenDone.clear()
        val id = "openmemo-reply-" + ids.incrementAndGet()
        if (onDone != null) whenDone[id] = onDone
        return runCatching {
            val locale = Locale.forLanguageTag(languageTag)
            if (tts.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE) tts.language = locale
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.SUCCESS
        }.getOrElse {
            Log.w(TAG, "speak failed: ${it.message}")
            false
        }.also { ok -> if (!ok) whenDone.remove(id) }
    }

    fun isSpeaking(): Boolean = ready && runCatching { tts.isSpeaking }.getOrDefault(false)

    fun stop() {
        whenDone.clear()
        if (ready) runCatching { tts.stop() }
    }

    companion object {
        private const val TAG = "OpenMemoSpeaker"

        /** Spanish answers are read in Spanish even when the speech setting is English, and the other way round. */
        fun languageFor(text: String, setting: String): String {
            val settingTag = if (setting == "auto" || setting.isBlank()) "es-MX" else setting
            val spanishMarks = text.count { it in "áéíóúñ¿¡ÁÉÍÓÚÑ" }
            val words = " " + text.lowercase() + " "
            val spanishWords = listOf(" el ", " la ", " que ", " de ", " es ", " en ", " los ", " por ", " para ", " tu ", " una ").count { words.contains(it) }
            val englishWords = listOf(" the ", " is ", " and ", " of ", " to ", " you ", " it ", " for ", " that ", " are ", " your ").count { words.contains(it) }
            return when {
                settingTag.startsWith("he") -> settingTag
                spanishMarks > 0 || spanishWords > englishWords -> if (settingTag.startsWith("es")) settingTag else "es-MX"
                englishWords > spanishWords -> if (settingTag.startsWith("en")) settingTag else "en-US"
                else -> settingTag
            }
        }
    }
}
