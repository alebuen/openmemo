package com.openmemo.glasses.data

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** Encrypted storage (Android Keystore) for API keys. Never log the values. */
class SecretStore(context: Context) {
    private val prefs = EncryptedSharedPreferences.create(
        context,
        "openmemo_secrets_v1",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    var aiApiKey: String
        get() = prefs.getString(KEY_AI_API_KEY, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_AI_API_KEY, value.trim()).apply()

    /** API key for a speech-to-text provider (one per provider, so switching keeps each key). */
    fun speechApiKey(provider: SpeechProvider): String =
        // Gemini has one key, whether it answers questions or transcribes audio.
        if (provider == SpeechProvider.GEMINI) llmApiKey(AiBrain.GEMINI) else prefs.getString("stt_key_${provider.name}", "").orEmpty()

    fun setSpeechApiKey(provider: SpeechProvider, value: String) =
        if (provider == SpeechProvider.GEMINI) setLlmApiKey(AiBrain.GEMINI, value)
        else prefs.edit().putString("stt_key_${provider.name}", value.trim()).apply()

    /** Key for notes and summaries of the day: the Claude key when there is one, otherwise the OpenAI key. */
    fun dayAiKey(): String = llmApiKey(AiBrain.CLAUDE).ifEmpty { speechApiKey(SpeechProvider.OPENAI) }

    /** API key for the in-app AI (one per provider: CLAUDE, GEMINI). */
    fun llmApiKey(brain: AiBrain): String = prefs.getString("llm_key_${brain.name}", "").orEmpty()

    fun setLlmApiKey(brain: AiBrain, value: String) =
        prefs.edit().putString("llm_key_${brain.name}", value.trim()).apply()

    /** Sign-in with the user's own Google app (storage/OwnGoogleApp.kt): client secret and refresh token. */
    fun googleSecret(name: String): String = prefs.getString("google_$name", "").orEmpty()

    fun setGoogleSecret(name: String, value: String) = prefs.edit().putString("google_$name", value).apply()

    private companion object {
        const val KEY_AI_API_KEY = "ai_api_key"
    }
}
