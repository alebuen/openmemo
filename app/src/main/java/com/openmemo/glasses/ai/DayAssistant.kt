package com.openmemo.glasses.ai

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Summarizes a day (or a meeting or call) and answers questions about it, straight from its transcript with
 * OpenAI's Chat Completions API and the user's OpenAI key. Independent of the AI service protocol.
 */
object DayAssistant {
    const val MODEL = "gpt-5.4-mini"
    const val SUMMARY_QUESTION =
        "Summarize this. List the main conversations by time, decisions, tasks or follow-ups, and people or places mentioned."

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS) // a full day's transcript is long
        .build()

    private const val INSTRUCTIONS =
        "You help the user recall their day. The text is an automatic transcript of what their smart glasses " +
            "heard: the user, people around them, phone calls, sometimes a TV or radio. Lines start with [HH:mm] " +
            "(when the recording part started) and [hh:mm:ss] inside it. Speech recognition makes mistakes and " +
            "can invent short phrases on silence; ignore obvious nonsense. Answer in the language of the " +
            "question, briefly, and say when the transcript doesn't contain the answer."

    /** Blocking; run off the main thread. Returns the answer text. */
    fun ask(apiKey: String, title: String, transcript: String, question: String): String {
        val body = JSONObject()
            .put("model", MODEL)
            .put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content", INSTRUCTIONS))
                .put(JSONObject().put("role", "user").put("content", "Transcript of $title:\n\n$transcript\n\nQuestion: $question")))
        val request = Request.Builder()
            .url("https://api.openai.com/v1/chat/completions")
            .header("Authorization", "Bearer " + apiKey)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(request).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                val reason = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrNull()
                throw IOException("OpenAI HTTP ${res.code}" + (reason?.let { ": $it" } ?: ""))
            }
            return JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content").trim()
        }
    }
}
