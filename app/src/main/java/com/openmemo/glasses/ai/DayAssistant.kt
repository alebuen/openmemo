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
    const val MODEL = "gpt-6.1-terra"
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

    private const val NOTE_INSTRUCTIONS =
        "You keep the user's notes from what their smart glasses heard. From the transcript excerpt, keep only what " +
            "is worth remembering later: decisions, tasks and promises, appointments and dates, numbers, names and " +
            "who said what that matters, ideas, problems, anything the user would want to look up. Skip small talk, " +
            "greetings, TV/radio/music/podcasts/background, and speech-recognition nonsense. Write each item as one short line " +
            "\"- [HH:mm] …\" (the excerpt's time) in the language that was spoken. If nothing is worth keeping, " +
            "answer exactly NONE."

    /** Blocking; run off the main thread. Returns the answer text. [timeline] is the user's view of the day, if any. */
    fun ask(apiKey: String, title: String, transcript: String, question: String, timeline: String = ""): String =
        chat(apiKey, INSTRUCTIONS, (if (timeline.isNotBlank()) "The user's timeline of $title (people, their details, importance):\n$timeline\n\n" else "") +
            "Transcript of $title:\n\n$transcript\n\nQuestion: $question")

    /** New title and notes for one moment of the day. */
    data class MomentNotes(val title: String, val notes: List<String>)

    /**
     * Blocking. Rewrites a moment's notes from its transcript with what the user told about it (title, people,
     * details) and the rest of the day, so names are right and related things are connected.
     */
    fun momentNotes(apiKey: String, title: String, people: List<String>, details: String, transcript: String, day: String): MomentNotes {
        val answer = chat(apiKey, NOTE_INSTRUCTIONS + " This excerpt is one moment of the user's day; use what the user " +
            "told about it to get names and context right, and connect it to the rest of their day where it relates. " +
            "Start the answer with one line \"TITLE: …\" (a short, specific title for this moment), then the note lines.",
            "The user's day:\n$day\n\nThis moment: $title" +
                (if (people.isNotEmpty()) "\nPeople: ${people.joinToString()}" else "") +
                (if (details.isNotBlank()) "\nUser's details: $details" else "") +
                "\n\nTranscript:\n$transcript")
        val lines = answer.lines().map { it.trim() }
        return MomentNotes(
            lines.firstOrNull { it.startsWith("TITLE:") }?.removePrefix("TITLE:")?.trim()?.ifEmpty { null } ?: title,
            lines.filter { it.startsWith("- [") }
        )
    }

    /** Blocking. The note lines worth keeping from one transcript block (starting "[HH:mm]"), or none. */
    fun extractNotes(apiKey: String, block: String): List<String> {
        val answer = chat(apiKey, NOTE_INSTRUCTIONS, block)
        if (answer.trim() == "NONE") return emptyList()
        return answer.lines().map { it.trim() }.filter { it.startsWith("- [") }
    }

    private fun chat(apiKey: String, instructions: String, content: String): String {
        val body = JSONObject()
            .put("model", MODEL)
            .put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content", instructions))
                .put(JSONObject().put("role", "user").put("content", content)))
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
