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

    /** Builds the HTTP request; [language] is a tag like "en-US" or "auto". */
    fun buildRequest(
        provider: SpeechProvider, customUrl: String, apiKey: String, language: String, audio: ByteArray,
        fileName: String = "speech.wav", mime: String = "audio/wav", openAiModel: String = "gpt-4o-mini-transcribe"
    ): Request {
        val lang = if (language == "auto") "" else language.substringBefore('-')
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
                form.addFormDataPart("model", if (provider == SpeechProvider.OPENAI) openAiModel else "whisper-1")
                if (lang.isNotEmpty()) form.addFormDataPart("language", lang)
                request.url(if (provider == SpeechProvider.OPENAI) "https://api.openai.com/v1/audio/transcriptions" else transcriptionsUrl(customUrl))
                if (apiKey.isNotEmpty()) request.header("Authorization", "Bearer $apiKey")
            }
            SpeechProvider.PHONE, SpeechProvider.ON_DEVICE -> error("phone recognizers don't use a cloud request")
        }
        return request.post(form.build()).build()
    }

    /**
     * Blocking check that [apiKey] is accepted by [provider] (a cheap authenticated GET).
     * Returns null when it works, else a short reason to show next to the key.
     */
    fun checkKey(provider: SpeechProvider, apiKey: String): String? {
        val request = when (provider) {
            SpeechProvider.OPENAI -> Request.Builder().url("https://api.openai.com/v1/models").header("Authorization", "Bearer " + apiKey)
            SpeechProvider.ELEVENLABS -> Request.Builder().url("https://api.elevenlabs.io/v1/user").header("xi-api-key", apiKey)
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
        fileName: String = "speech.wav", mime: String = "audio/wav", openAiModel: String = "gpt-4o-mini-transcribe"
    ): String {
        http.newCall(buildRequest(provider, customUrl, apiKey, language, audio, fileName, mime, openAiModel)).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw IOException("speech service HTTP ${res.code}")
            return JSONObject(body).optString("text").trim()
        }
    }
}
