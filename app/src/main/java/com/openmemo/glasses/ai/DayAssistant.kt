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

    /** What the user told about themselves (see [AboutMe]); added to every request. */
    @Volatile var aboutMe: String = ""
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
            "answer exactly NONE. " +
            "The transcript comes from a microphone far from the speakers: it has wrong and missing words and does not " +
            "say who speaks. So: write only what the words clearly say. Never join separate fragments into a claim " +
            "nobody made. For every number, keep the claim it belongs to as it was said: what exactly it counts, and " +
            "whether it is a fact, an estimate, a goal or a plan; when the words don't make that clear, quote the " +
            "phrase literally in quotation marks instead of interpreting it. When something is worth keeping but you " +
            "are not sure of a name or number in it, put (?) right after that name or number, at most once per line; leave " +
            "out what is unclear and would not matter. Do not guess who said something. Spell names and brands as in what you " +
            "know about the user when they sound alike."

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
        val answer = chat(apiKey, NOTE_INSTRUCTIONS, block, light = true)
        if (answer.trim() == "NONE") return emptyList()
        return answer.lines().map { it.trim() }.filter { it.startsWith("- [") }
    }

    private const val DIGEST_INSTRUCTIONS =
        "You keep the user's digest of their day from notes their smart glasses took, their timeline (meetings, people, " +
            "details they added, what they marked important or not) and their answers to your earlier questions. Answer " +
            "with JSON only: {\"summary\": string, \"tasks\": [{\"text\": string, \"time\": \"HH:mm\", \"who\": string}], " +
            "\"people\": [{\"name\": string, \"about\": string}], \"questions\": [{\"q\": string, \"options\": [string]}], \"facts\": [{\"category\": \"ME|WORK|FAMILY|PEOPLE|PLACES|OTHER\", \"text\": string}], \"wishes\": [string], \"verify\": [string]}. " +
            "The notes come from imperfect speech recognition; (?) marks what was not heard clearly. Keep summary, tasks, " +
            "people and wishes to what is clear, without any (?): never turn a doubtful name or number into a plain fact, " +
            "leave it out there or say it in general terms. Put the doubtful items that matter in verify, at most 8, each one " +
            "short line with what was heard, the time and what to check; a task whose detail is doubtful goes in tasks in " +
            "general terms and its detail in verify. Keep literal quotations as they are. Never merge two notes into a claim that neither makes, and keep plans, goals and " +
            "estimates worded as such. Prefer leaving something out to stating it wrongly. " +
            "wishes: things the user said they want, wish for, or would like to buy, do, visit or try some day (not tasks with a " +
            "date), each as one short line in the language it was said; none when nothing like that was said. " +
            "facts: lasting facts about the user's life learned from this day and the answers that are not already in what you " +
            "know about them (e.g. \"Ido Cohen is my business partner\", \"I work at Contigos\"), at most 3, written in first person. " +
            "Never return a fact that says the same as one you know or one already suggested or rejected, even in other " +
            "words or with more detail; with nothing new, return no facts. summary: the story of the day " +
            "in time order, a few short paragraphs, connecting related things; leave out what the user marked not important. " +
            "tasks: what the user was asked to do, promised or decided to do (who = who asked or is involved). people: who " +
            "the user met or talked with and what about. questions: at most 5 short questions whose answers would fill real " +
            "gaps (who an unnamed speaker was, what a vague item refers to, the outcome of something open), each with 2-4 " +
            "short likely answers in options, taken from the day's people, calendar invitees, names in the notes and the " +
            "user's earlier answers, so the user can answer with one tap. Never ask again about a topic already answered " +
            "or skipped, even reworded; an answer like \"don't know\" or \"not relevant\" closes that topic. Use the answers " +
            "in the summary, tasks and people. With no real gaps left, return no questions. Write in the language most of the notes are in."

    /** The day digest: story, tasks, people, and questions to fill the gaps. */
    data class Digest(
        val summary: String, val tasks: List<Task>, val people: List<Person>, val questions: List<Question>,
        /** (category, text) facts about the user the AI learned; not stored with the digest. */
        val facts: List<Pair<String, String>> = emptyList(),
        /** Things the user said they want or would like to do some day. */
        val wishes: List<String> = emptyList(),
        /** Names and numbers that matter but were not heard clearly. */
        val verify: List<String> = emptyList()
    ) {
        data class Question(val text: String, val options: List<String>)
        data class Task(val text: String, val time: String, val who: String)
        data class Person(val name: String, val about: String)
    }

    /** Blocking. Builds the digest from the day's notes, timeline and the user's answers ("Q: … A: …" lines). */
    fun digest(apiKey: String, title: String, notes: String, timeline: String, answers: String, suggestedFacts: String, light: Boolean = false): Digest {
        val content = "Day: $title\n\nTimeline:\n$timeline\n\nUser's answers to earlier questions:\n" +
            answers.ifBlank { "(none)" } + "\n\nFacts already suggested to the user or rejected by them:\n" +
            suggestedFacts.ifBlank { "(none)" } + "\n\nNotes:\n$notes"
        val o = JSONObject(chat(apiKey, DIGEST_INSTRUCTIONS, content, json = true, light = light))
        fun arr(name: String) = o.optJSONArray(name) ?: JSONArray()
        return Digest(
            summary = o.optString("summary"),
            tasks = arr("tasks").let { a -> (0 until a.length()).map { a.getJSONObject(it) }
                .map { Digest.Task(it.optString("text"), it.optString("time"), it.optString("who")) } },
            people = arr("people").let { a -> (0 until a.length()).map { a.getJSONObject(it) }
                .map { Digest.Person(it.optString("name"), it.optString("about")) } },
            questions = parseQuestions(arr("questions")),
            facts = arr("facts").let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { it.optString("category") to it.optString("text") } },
            wishes = arr("wishes").let { a -> (0 until a.length()).map { a.optString(it).trim() }.filter { it.isNotEmpty() } },
            verify = arr("verify").let { a -> (0 until a.length()).map { a.optString(it).trim() }.filter { it.isNotEmpty() } }
        )
    }

    /** [{"q", "options"}] (older digests stored plain strings). */
    fun parseQuestions(a: JSONArray): List<Digest.Question> = (0 until a.length()).map { i ->
        val o = a.optJSONObject(i)
        if (o == null) Digest.Question(a.getString(i), emptyList())
        else Digest.Question(o.getString("q"), o.optJSONArray("options")?.let { op -> (0 until op.length()).map { op.getString(it) } }.orEmpty())
    }

    /** Summary of one phone call and everything still pending with that person afterwards. */
    data class CallNotes(val summary: String, val pending: List<String>)

    private const val CALL_INSTRUCTIONS =
        "You write the user's notes about a phone call from its automatic transcript (it has recognition errors and " +
            "no speaker labels; both sides are mixed). Write in the language of the call (Spanish from Mexico, English, or " +
            "both as spoken). Answer with a JSON object: \"summary\" (two or three short sentences: what the call was about " +
            "and what was agreed) and \"pending\" (a list of short lines, each one thing that is still open with this person " +
            "after the call: something the user owes them, they owe the user, or a follow-up with its date if one was said). " +
            "You are given what was pending before the call: keep the items the call did not settle, drop the settled ones, " +
            "add the new ones. At most six items, each under 70 characters. Use an empty list when nothing is open. " +
            "Never invent commitments that were not said."

    fun callNotes(apiKey: String, who: String, pendingBefore: List<String>, transcript: String): CallNotes {
        val content = "Call with: $who\n\nPending with them before this call:\n" +
            (if (pendingBefore.isEmpty()) "(nothing)" else pendingBefore.joinToString("\n") { "- $it" }) +
            "\n\nTranscript:\n$transcript"
        return parseCallNotes(chat(apiKey, CALL_INSTRUCTIONS, content, json = true))
    }

    fun parseCallNotes(json: String): CallNotes {
        val o = JSONObject(jsonObjectIn(json))
        val arr = o.optJSONArray("pending") ?: JSONArray()
        return CallNotes(
            o.optString("summary").trim(),
            (0 until arr.length()).map { arr.optString(it).trim() }.filter { it.isNotEmpty() }.take(6)
        )
    }

    /** Model for notes and summaries when the key is a Claude key. */
    const val CLAUDE_MODEL = "claude-sonnet-5-5"
    /** For the many small note requests of a day. */
    const val CLAUDE_LIGHT = "claude-haiku-5-5"

    fun isClaudeKey(apiKey: String) = apiKey.startsWith("sk-ant-")

    /** The JSON object inside [text] (Claude may wrap it in a sentence or a code fence). */
    fun jsonObjectIn(text: String): String {
        val from = text.indexOf('{')
        val to = text.lastIndexOf('}')
        return if (from >= 0 && to > from) text.substring(from, to + 1) else text
    }

    private fun claudeChat(apiKey: String, instructions: String, content: String, json: Boolean, model: String = CLAUDE_MODEL): String {
        val system = instructions +
            (aboutMe.takeIf { it.isNotBlank() }?.let { "\n\nWhat you know about the user (use it for names, roles and context):\n$it" } ?: "") +
            (if (json) "\n\nAnswer with one JSON object and nothing else." else "")
        val body = JSONObject().put("model", model).put("max_tokens", if (json) 12_000 else 4096).put("system", system)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
        val request = Request.Builder()
            .url("https://api.anthropic.com/v1/messages")
            .header("x-api-key", apiKey)
            .header("anthropic-version", DirectAi.ANTHROPIC_VERSION)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(request).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (res.code == 404 && model != CLAUDE_MODEL) return claudeChat(apiKey, instructions, content, json)
            if (!res.isSuccessful) {
                val reason = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrNull()
                throw IOException("Claude HTTP ${res.code}" + (reason?.let { ": $it" } ?: ""))
            }
            val answer = DirectAi.textOfClaude(JSONObject(text)).trim()
            return if (json) jsonObjectIn(answer) else answer
        }
    }

    private fun chat(apiKey: String, instructions: String, content: String, json: Boolean = false, light: Boolean = false): String {
        if (isClaudeKey(apiKey)) return claudeChat(apiKey, instructions, content, json, if (light) CLAUDE_LIGHT else CLAUDE_MODEL)
        val body = JSONObject()
            .put("model", MODEL)
            .put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content",
                    instructions + (aboutMe.takeIf { it.isNotBlank() }?.let { "\n\nWhat you know about the user (use it for names, roles and context):\n$it" } ?: "")))
                .put(JSONObject().put("role", "user").put("content", content)))
        if (json) body.put("response_format", JSONObject().put("type", "json_object"))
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
