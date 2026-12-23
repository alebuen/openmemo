package com.openmemo.glasses.ai

import com.openmemo.glasses.data.SpeechProvider
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Sends a WAV clip to a speech-to-text API (OpenAI, ElevenLabs or an OpenAI-compatible server). */
object CloudSpeechToText {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS) // a 10-minute recording part can take a while
        .build()

    /** For a spoken question: an answer that takes longer than this is useless on the glasses. */
    private val liveHttp = http.newBuilder().callTimeout(20, TimeUnit.SECONDS).build()

    /** Builds the HTTP request; [language] is a tag like "en-US" or "auto". */
    fun buildRequest(
        provider: SpeechProvider, customUrl: String, apiKey: String, language: String, audio: ByteArray,
        fileName: String = "speech.wav", mime: String = "audio/wav", openAiModel: String = "gpt-4o-mini-transcribe",
        precise: Boolean = false
    ): Request {
        val lang = if (language == "auto") "" else language.substringBefore('-')
        if (provider == SpeechProvider.GEMINI) return geminiRequest(apiKey, lang, audio, mime, precise)
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", fileName, audio.toRequestBody(mime.toMediaType()))
        val request = Request.Builder()
        when (provider) {
            SpeechProvider.ELEVENLABS -> {
                form.addFormDataPart("model_id", "scribe_v1")
                if (lang.isNotEmpty()) form.addFormDataPart("language_code", lang)
                request.url("https://api.elevenlabs.io/v1/speech-to-text").header("xi-api-key", apiKey)
            }
            SpeechProvider.OPENAI, SpeechProvider.CUSTOM -> {
                form.addFormDataPart("model", if (provider == SpeechProvider.OPENAI) openAiModel else if (customUrl.contains("groq.com")) "whisper-large-v3" else "whisper-1")
                if (lang.isNotEmpty()) form.addFormDataPart("language", lang)
                request.url(if (provider == SpeechProvider.OPENAI) "https://api.openai.com/v1/audio/transcriptions" else transcriptionsUrl(customUrl))
                if (apiKey.isNotEmpty()) request.header("Authorization", "Bearer $apiKey")
            }
            SpeechProvider.GEMINI -> error("handled above")
            SpeechProvider.PHONE, SpeechProvider.ON_DEVICE -> error("phone recognizers don't use a cloud request")
        }
        return request.post(form.build()).build()
    }

    /** Cheapest first; a model the key can't use (HTTP 404) moves on to the next. */
    val GEMINI_MODELS = listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-2.5-flash-lite", "gemini-3.8-flash")
    @Volatile private var geminiIndex = 0
    val GEMINI_MODEL: String get() = GEMINI_MODELS[geminiIndex]
    /** Gemini takes the audio inside the request; larger clips would need its file upload API. */
    const val GEMINI_MAX_AUDIO_BYTES = 14 * 1024 * 1024

    /** The better (dearer) Gemini model, for calls and meetings: short and worth getting right. */
    const val GEMINI_PRECISE_MODEL = "gemini-3.8-flash"

    /** The same sentence said three or more times in a row is the model looping, not speech: keep two. */
    fun collapseRepeats(text: String): String {
        val out = ArrayList<String>()
        var last = ""
        var run = 0
        text.split(Regex("(?<=[.!?…])\\s+|\\n+")).forEach { piece ->
            val key = piece.trim().lowercase()
            if (key.isEmpty()) return@forEach
            if (key == last) run++ else { last = key; run = 1 }
            if (run <= 2) out.add(piece.trim())
        }
        return out.joinToString(" ")
    }

    fun geminiPrompt(lang: String, hint: String = ""): String =
        "Transcribe this audio word for word. " +
            (when (lang) {
                "" -> "The speakers mix Spanish (Mexico) and English, often in the same sentence. Write each part in the language it was spoken in. "
                "es" -> "It is mostly Spanish (Mexico); keep English words and phrases in English. "
                "en" -> "It is mostly English; keep Spanish words and phrases in Spanish. "
                else -> "The main language code is $lang. "
            }) +
            "Do not translate, summarize, add timestamps, speaker labels or comments. " +
            "Where a passage cannot be understood, write [inaudible] instead of guessing words. " +
            (if (hint.isBlank()) "" else "For spelling only, these names and terms may be said (never write one that was not said): $hint. ") +
            "If there is no intelligible speech, answer with an empty line."

    private fun geminiRequest(apiKey: String, lang: String, audio: ByteArray, mime: String, precise: Boolean = false): Request {
        if (audio.size > GEMINI_MAX_AUDIO_BYTES) throw IOException("Recording part too large for Gemini (${audio.size / (1024 * 1024)} MB); use shorter parts")
        val parts = org.json.JSONArray()
            .put(JSONObject().put("text", geminiPrompt(lang, DayAssistant.aboutMe.replace('\n', ';').take(1200))))
            .put(JSONObject().put("inline_data", JSONObject().put("mime_type", mime).put("data", java.util.Base64.getEncoder().encodeToString(audio))))
        val body = JSONObject()
            .put("contents", org.json.JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
        // A transcript can't be much longer than its audio: a ceiling stops a looping model early.
        val seconds = when {
            mime.contains("wav") -> audio.size / 32_000
            mime.contains("ogg") || mime.contains("opus") -> audio.size / 2_000
            else -> 0
        }
        val config = JSONObject().put("temperature", 0)
        // The better model always thinks, and its thinking counts against the ceiling: little of it, and room for it.
        if (precise) config.put("thinkingConfig", JSONObject().put("thinkingLevel", "low"))
        if (seconds > 0) config.put("maxOutputTokens", if (precise) (seconds * 15 + 24_000).coerceAtMost(65_536) else seconds * 12 + 2048)
        body.put("generationConfig", config)
        val model = if (precise) GEMINI_PRECISE_MODEL else GEMINI_MODEL
        return Request.Builder().url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .header("x-goog-api-key", apiKey)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
    }

    /**
     * Blocking check that [apiKey] is accepted by [provider] (a cheap authenticated GET).
     * Returns null when it works, else a short reason to show next to the key.
     */
    fun checkKey(provider: SpeechProvider, apiKey: String): String? {
        val request = when (provider) {
            SpeechProvider.OPENAI -> Request.Builder().url("https://api.openai.com/v1/models").header("Authorization", "Bearer " + apiKey)
            SpeechProvider.ELEVENLABS -> Request.Builder().url("https://api.elevenlabs.io/v1/user").header("xi-api-key", apiKey)
            SpeechProvider.GEMINI -> Request.Builder().url("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1").header("x-goog-api-key", apiKey)
            else -> return null
        }.get().build()
        return try {
            http.newCall(request).execute().use { res ->
                when {
                    res.isSuccessful -> null
                    res.code == 401 || res.code == 403 -> "Key rejected by ${provider.label}"
                    else -> "${provider.label} answered HTTP ${res.code}"
                }
            }
        } catch (e: IOException) {
            "Couldn't reach ${provider.label}: ${e.message}"
        }
    }

    private fun httpCode(message: String?) =
        Regex("HTTP (\\d{3})").find(message.orEmpty())?.groupValues?.get(1)?.toIntOrNull()

    /**
     * The service refuses the account for now (key, payment, quota, country), not this audio: wait and ask again.
     * Gemini answers a bad key or missing billing with the same HTTP 400 it uses for bad audio.
     */
    fun refusesAccount(message: String?): Boolean = when (httpCode(message)) {
        401, 402, 403, 429 -> true
        400 -> Regex("api.?key|billing|location|precondition|quota|credit", RegexOption.IGNORE_CASE).containsMatchIn(message.orEmpty())
        else -> false
    }

    /** The service will never take this audio. */
    fun rejectsAudio(message: String?): Boolean =
        !refusesAccount(message) && (httpCode(message) in setOf(400, 413, 415, 422) || message.orEmpty().contains("too large"))

    /** Accepts a base address (https://host:8448) or the full endpoint. */
    fun transcriptionsUrl(customUrl: String): String {
        val base = customUrl.trim().trimEnd('/')
        return if (base.endsWith("/audio/transcriptions")) base else "$base/v1/audio/transcriptions"
    }

    /** Blocking call; run off the main thread. Returns the recognized text. */
    fun transcribe(
        provider: SpeechProvider, customUrl: String, apiKey: String, language: String, audio: ByteArray,
        fileName: String = "speech.wav", mime: String = "audio/wav", openAiModel: String = "gpt-4o-mini-transcribe",
        live: Boolean = false, precise: Boolean = false
    ): String {
        (if (live) liveHttp else http).newCall(buildRequest(provider, customUrl, apiKey, language, audio, fileName, mime, openAiModel, precise)).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (res.code == 404 && provider == SpeechProvider.GEMINI && precise) {
                return transcribe(provider, customUrl, apiKey, language, audio, fileName, mime, openAiModel, live, precise = false)
            }
            if (res.code == 404 && provider == SpeechProvider.GEMINI && geminiIndex < GEMINI_MODELS.size - 1) {
                geminiIndex++
                return transcribe(provider, customUrl, apiKey, language, audio, fileName, mime, openAiModel, live)
            }
            if (!res.isSuccessful) {
                val reason = runCatching {
                    JSONObject(body).getJSONObject("error").let { (it.optString("status") + " " + it.getString("message")).trim() }
                }.getOrNull()
                val message = "speech service HTTP ${res.code}" + (reason?.let { ": ${it.take(160)}" } ?: "")
                if (provider == SpeechProvider.GEMINI && precise && rejectsAudio(message)) {
                    // Perhaps the better model dislikes the request, not the audio: the cheap one has the last word.
                    com.openmemo.glasses.data.DebugLog.line("APP", "Speech: $GEMINI_PRECISE_MODEL said no (${message.take(120)}); trying $GEMINI_MODEL")
                    return transcribe(provider, customUrl, apiKey, language, audio, fileName, mime, openAiModel, live, precise = false)
                }
                throw IOException(message)
            }
            if (provider == SpeechProvider.GEMINI) {
                val answer = JSONObject(body)
                val text = collapseRepeats(DirectAi.textOfGemini(answer).trim())
                val end = answer.optJSONArray("candidates")?.optJSONObject(0)?.optString("finishReason").orEmpty()
                if (end != "STOP" && end.isNotEmpty()) {
                    com.openmemo.glasses.data.DebugLog.line("APP", "Speech: the answer ended early ($end), ${text.length} chars")
                    // Nothing or half of it: the cheap model, which does not think, gets a try.
                    if (precise) {
                        val other = transcribe(provider, customUrl, apiKey, language, audio, fileName, mime, openAiModel, live, precise = false)
                        return if (other.length > text.length) other else text
                    }
                }
                return text
            }
            return JSONObject(body).optString("text").trim()
        }
    }
}
