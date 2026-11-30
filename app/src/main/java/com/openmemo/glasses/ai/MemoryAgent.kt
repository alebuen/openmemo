package com.openmemo.glasses.ai

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * An AI agent over the user's OpenMemo files (OpenAI tool calling with the user's key): it can search, list
 * and read everything the app keeps (days' notes, digests, timelines, transcripts, About me), keep its own
 * notes under notes/ (create, update, delete - deleted files go to trash/), and remember facts about the user.
 * The same files are what Google Drive sync backs up.
 */
class MemoryAgent(private val root: File, private val aboutMe: AboutMe) {
    /** What the agent did, for the user to see ("Read recordings/…", "Wrote notes/…"). */
    data class Answer(val text: String, val actions: List<String>)

    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(180, TimeUnit.SECONDS).build()
    private val notesDir = File(root, "notes")
    private val trashDir = File(root, "trash")

    /** Blocking. Answers [question], using the tools as needed. [context] is what the user is looking at. */
    fun ask(apiKey: String, question: String, context: String): Answer {
        val actions = mutableListOf<String>()
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", INSTRUCTIONS +
                (DayAssistant.aboutMe.takeIf { it.isNotBlank() }?.let { "\n\nWhat you know about the user:\n$it" } ?: "") +
                "\n\nThe user is looking at:\n$context"))
            .put(JSONObject().put("role", "user").put("content", question))
        repeat(MAX_ROUNDS) {
            val message = complete(apiKey, messages)
            messages.put(message)
            val calls = message.optJSONArray("tool_calls")
            if (calls == null || calls.length() == 0) return Answer(message.optString("content").trim(), actions)
            for (i in 0 until calls.length()) {
                val call = calls.getJSONObject(i)
                val fn = call.getJSONObject("function")
                val args = runCatching { JSONObject(fn.getString("arguments")) }.getOrDefault(JSONObject())
                val result = runCatching { run(fn.getString("name"), args, actions) }.getOrElse { "Error: ${it.message}" }
                messages.put(JSONObject().put("role", "tool").put("tool_call_id", call.getString("id")).put("content", result))
            }
        }
        return Answer("I couldn't finish within $MAX_ROUNDS steps.", actions)
    }

    // --- tools -------------------------------------------------------------------------------------

    private fun run(name: String, args: JSONObject, actions: MutableList<String>): String = when (name) {
        "search" -> search(args.getString("query"))
        "list" -> list(args.optString("path"))
        "read" -> read(args.getString("path")).also { actions += "Read ${args.getString("path")}" }
        "write" -> write(args.getString("path"), args.getString("content")).also { actions += "Wrote ${args.getString("path")}" }
        "delete" -> delete(args.getString("path")).also { actions += "Deleted ${args.getString("path")}" }
        "remember" -> {
            val cat = AboutMe.Category.entries.firstOrNull { it.name.equals(args.optString("category"), true) } ?: AboutMe.Category.OTHER
            aboutMe.add(cat, args.getString("fact"))
            actions += "Remembered: ${args.getString("fact")}"
            "Saved to About me."
        }
        else -> "Unknown tool $name"
    }

    /** Case-insensitive search over all text files; every word must appear in the line. */
    private fun search(query: String): String {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return "Empty query."
        val hits = mutableListOf<String>()
        for (f in textFiles()) {
            f.readLines().forEachIndexed { n, line ->
                val l = line.lowercase()
                if (hits.size < MAX_HITS && words.all { it in l }) hits += "${rel(f)}:${n + 1}: ${line.take(300)}"
            }
        }
        return if (hits.isEmpty()) "No matches." else hits.joinToString("\n")
    }

    private fun list(path: String): String {
        val dir = resolve(path.ifBlank { "." })
        if (!dir.isDirectory) return "Not a folder."
        return dir.listFiles().orEmpty().filter { it.isDirectory || it.extension in TEXT }.sortedBy { it.name }
            .joinToString("\n") { if (it.isDirectory) "${rel(it)}/" else "${rel(it)} (${it.length()} B)" }.ifEmpty { "(empty)" }
    }

    private fun read(path: String): String {
        val f = resolve(path)
        if (!f.isFile || f.extension !in TEXT) return "No such text file."
        return f.readText().take(MAX_READ)
    }

    private fun write(path: String, content: String): String {
        val f = writable(path)
        f.parentFile!!.mkdirs()
        f.writeText(content)
        return "Saved ${rel(f)}."
    }

    private fun delete(path: String): String {
        val f = writable(path)
        if (!f.isFile) return "No such file."
        val dest = File(trashDir, "${System.currentTimeMillis()}-${f.name}").also { trashDir.mkdirs() }
        f.renameTo(dest)
        return "Moved to ${rel(dest)}."
    }

    private fun textFiles() = root.walkTopDown().filter { it.isFile && it.extension in TEXT && isUserData(rel(it)) }

    /** A path inside the data folder; anything outside is refused. */
    private fun resolve(path: String): File {
        val f = File(root, path.trimStart('/')).canonicalFile
        if (!f.path.startsWith(root.canonicalPath)) throw IOException("Path outside the OpenMemo files")
        return f
    }

    /** The agent changes only its own notes (notes/, .md or .txt); recordings and the app's files are read-only. */
    private fun writable(path: String): File {
        val f = resolve(path)
        if (!f.path.startsWith(notesDir.canonicalPath + File.separator) || f.extension !in setOf("md", "txt")) {
            throw IOException("Only notes/*.md or notes/*.txt can be written or deleted")
        }
        return f
    }

    private fun rel(f: File) = f.canonicalFile.relativeTo(root.canonicalFile).path

    // --- OpenAI ------------------------------------------------------------------------------------

    private fun complete(apiKey: String, messages: JSONArray): JSONObject {
        // Chat Completions only allows function tools for this model without reasoning.
        val body = JSONObject().put("model", DayAssistant.MODEL).put("messages", messages).put("tools", TOOLS)
            .put("reasoning_effort", "none")
        val request = Request.Builder().url("https://api.openai.com/v1/chat/completions")
            .header("Authorization", "Bearer " + apiKey)
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(request).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                val reason = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrNull()
                throw IOException("OpenAI HTTP ${res.code}" + (reason?.let { ": $it" } ?: ""))
            }
            return JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        }
    }

    companion object {
        /** The user's data under the app's files folder (not test clips, models or screenshots). */
        fun isUserData(relPath: String) = relPath == "about-me.json" || relPath.startsWith("recordings/") || relPath.startsWith("notes/")

        private const val MAX_ROUNDS = 8
        private const val MAX_HITS = 40
        private const val MAX_READ = 20_000
        private val TEXT = setOf("md", "txt", "json")

        private const val INSTRUCTIONS =
            "You are the user's memory assistant for what their smart glasses recorded. Files: about-me.json; " +
                "recordings/allday-YYYYMMDD/ (notes.md = what was worth keeping, digest.json = summary/tasks/people/questions, " +
                "timeline.json = moments with people and the user's details, answers.json, transcript.txt = raw text, kept " +
                "about a week); recordings/meeting-*/ and recordings/call-*/ (transcript.txt); notes/ = your own notes. " +
                "Search before answering, read what you need, and answer briefly in the language of the question. When the " +
                "user asks to keep, organize or change something, write it under notes/ (Markdown). Use remember for lasting " +
                "facts about the user's life. Say when the files don't contain the answer."

        private fun fn(name: String, description: String, props: JSONObject, required: List<String>) = JSONObject()
            .put("type", "function").put("function", JSONObject().put("name", name).put("description", description)
                .put("parameters", JSONObject().put("type", "object").put("properties", props).put("required", JSONArray(required))))

        private fun str(description: String) = JSONObject().put("type", "string").put("description", description)

        private val TOOLS: JSONArray = JSONArray()
            .put(fn("search", "Find lines containing all the words, in every file.", JSONObject().put("query", str("words to find")), listOf("query")))
            .put(fn("list", "List a folder (empty = the top).", JSONObject().put("path", str("folder, e.g. recordings")), emptyList()))
            .put(fn("read", "Read a text file.", JSONObject().put("path", str("e.g. recordings/allday-20261130/notes.md")), listOf("path")))
            .put(fn("write", "Create or replace one of your notes (notes/*.md or notes/*.txt).",
                JSONObject().put("path", str("e.g. notes/projects/pilot.md")).put("content", str("the whole file")), listOf("path", "content")))
            .put(fn("delete", "Delete one of your notes (moved to trash).", JSONObject().put("path", str("notes/…")), listOf("path")))
            .put(fn("remember", "Save a lasting fact about the user to About me.",
                JSONObject().put("fact", str("first person, e.g. Ido Cohen is my business partner"))
                    .put("category", str("ME, WORK, FAMILY, PEOPLE, PLACES or OTHER")), listOf("fact", "category")))
    }
}
