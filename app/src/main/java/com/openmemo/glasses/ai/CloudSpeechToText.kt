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
        fileName: String = "speech.wav", mime: String = "audio/wav", openAiModel: String = "gpt-4o-mini-transcribe"
    ): Request {
        val lang = if (language == "auto") "" else language.substringBefore('-')
        if (provider == SpeechProvider.GEMINI) return geminiRequest(apiKey, lang, audio, mime)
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

    fun geminiPrompt(lang: String): String =
        "Transcribe this audio word for word. " +
            (when (lang) {
                "" -> "The speakers mix Spanish (Mexico) and English, often in the same sentence. Write each part in the language it was spoken in. "
                "es" -> "It is mostly Spanish (Mexico); keep English words and phrases in English. "
                "en" -> "It is mostly English; keep Spanish words and phrases in Spanish. "
                else -> "The main language code is $lang. "
            }) +
            "Do not translate, summarize, add timestamps, speaker labels or comments. " +
            "If there is no intelligible speech, answer with an empty line."

    private fun geminiRequest(apiKey: String, lang: String, audio: ByteArray, mime: String): Request {
        if (audio.size > GEMINI_MAX_AUDIO_BYTES) throw IOException("Recording part too large for Gemini (${audio.size / (1024 * 1024)} MB); use shorter parts")
        val parts = org.json.JSONArray()
            .put(JSONObject().put("text", geminiPrompt(lang)))
            .put(JSONObject().put("inline_data", JSONObject().put("mime_type", mime).put("data", java.util.Base64.getEncoder().encodeToString(audio))))
        val body = JSONObject()
            .put("contents", org.json.JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", JSONObject().put("temperature", 0))
        return Request.Builder().url("https://generativelanguage.googleapis.com/v1beta/models/$GEMINI_MODEL:generateContent")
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

    /** Accepts a base address (https://host:8448) or the full endpoint. */
    fun transcriptionsUrl(customUrl: String): String {
        val base = customUrl.trim().trimEnd('/')
        return if (base.endsWith("/audio/transcriptions")) base else "$base/v1/audio/transcriptions"
    }

    /** Blocking call; run off the main thread. Returns the recognized text. */
    fun transcribe(
        provider: SpeechProvider, customUrl: String, apiKey: String, language: String, audio: ByteArray,
        fileName: String = "speech.wav", mime: String = "audio/wav", openAiModel: String = "gpt-4o-mini-transcribe",
        live: Boolean = false
    ): String {
        (if (live) liveHttp else http).newCall(buildRequest(provider, customUrl, apiKey, language, audio, fileName, mime, openAiModel)).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (res.code == 404 && provider == SpeechProvider.GEMINI && geminiIndex < GEMINI_MODELS.size - 1) {
                geminiIndex++
                return transcribe(provider, customUrl, apiKey, language, audio, fileName, mime, openAiModel, live)
            }
            if (!res.isSuccessful) {
                val reason = runCatching { JSONObject(body).getJSONObject("error").getString("message") }.getOrNull()
                throw IOException("speech service HTTP ${res.code}" + (reason?.let { ": ${it.take(120)}" } ?: ""))
            }
            if (provider == SpeechProvider.GEMINI) return DirectAi.textOfGemini(JSONObject(body)).trim()
            return JSONObject(body).optString("text").trim()
        }
    }
}
