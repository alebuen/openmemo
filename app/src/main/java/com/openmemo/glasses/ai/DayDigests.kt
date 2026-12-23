package com.openmemo.glasses.ai

import android.util.Log
import com.openmemo.glasses.data.SecretStore
import com.openmemo.glasses.data.SpeechProvider
import com.openmemo.glasses.service.DailyEmail
import com.openmemo.glasses.service.DayTimeline
import com.openmemo.glasses.service.RecordingManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** What My day shows for one day: the AI digest, the user's answers and the tasks they ticked off. */
data class DayDigestState(
    val digest: DayAssistant.Digest? = null,
    val answers: List<Pair<String, String>> = emptyList(),
    val doneTasks: Set<String> = emptySet(),
    val updating: Boolean = false,
    val error: String? = null,
    /** Length of the notes the digest was made from: when it differs, there is something new. */
    val notesSize: Int = 0
)

/**
 * Makes each day's digest (story, tasks, people, gap-filling questions) when somebody will read it: once with the
 * better model for the evening mail, and with the light one when the user opens the day before that and there are
 * new notes. (Rebuilding it on every new note cost a couple of dollars a day.)
 * Stored as digest.json / answers.json / tasks-done.json in the day's folder.
 */
class DayDigests(
    private val recordings: RecordingManager,
    private val secrets: SecretStore,
    private val timeline: DayTimeline,
    private val aboutMe: AboutMe
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val states = HashMap<String, MutableStateFlow<DayDigestState>>()
    private val lastRefresh = HashMap<String, Long>()
    private val pending = HashMap<String, Job>()

    @Synchronized
    fun state(dayStartMs: Long): StateFlow<DayDigestState> {
        val id = DayTimeline.dayId(dayStartMs)
        return states.getOrPut(id) { MutableStateFlow(load(id)) }.asStateFlow()
    }

    /** The user opened the day: rebuild it when there are notes it doesn't have yet. */
    fun refreshIfStale(dayStartMs: Long) {
        val id = DayTimeline.dayId(dayStartMs)
        val notes = recordings.recordings.value.firstOrNull { it.id == id }?.notes.orEmpty()
        val st = flowOf(id).value
        if (notes.isBlank() || st.digest != null && (st.notesSize == 0 || st.notesSize == notes.length)) return
        onNotesChanged(dayStartMs)
    }

    /** The user changed something in the day: rebuild soon, not more often than every [MIN_INTERVAL_MS]. */
    @Synchronized
    fun onNotesChanged(dayStartMs: Long) {
        val id = DayTimeline.dayId(dayStartMs)
        if (pending[id]?.isActive == true) return
        val wait = ((lastRefresh[id] ?: 0L) + MIN_INTERVAL_MS - System.currentTimeMillis()).coerceAtLeast(0L)
        pending[id] = scope.launch { delay(wait); refresh(dayStartMs) }
    }

    /** Rebuild now (the user asked, or answered a question). */
    fun refreshNow(dayStartMs: Long) {
        scope.launch { refresh(dayStartMs) }
    }

    /** Rebuilds the digest and waits for it. False when the AI could not be reached; true also when there is nothing to do. */
    suspend fun refreshAndWait(dayStartMs: Long, full: Boolean): Boolean {
        repeat(2) { if (refresh(dayStartMs, full)) return true; delay(30_000L) }
        return refresh(dayStartMs, full)
    }

    fun answer(dayStartMs: Long, question: String, answer: String) {
        val id = DayTimeline.dayId(dayStartMs)
        val flow = flowOf(id)
        val st = flow.value
        flow.value = st.copy(
            answers = st.answers + (question to answer),
            digest = st.digest?.copy(questions = st.digest.questions.filter { it.text != question })
        )
        save(id, flow.value)
        refreshNow(dayStartMs)
    }

    /** The user doesn't want to answer: drop the question and don't ask it again. */
    fun skip(dayStartMs: Long, question: String) = answer(dayStartMs, question, SKIPPED)

    fun toggleTask(dayStartMs: Long, task: String) {
        val id = DayTimeline.dayId(dayStartMs)
        val flow = flowOf(id)
        val done = flow.value.doneTasks
        flow.value = flow.value.copy(doneTasks = if (task in done) done - task else done + task)
        save(id, flow.value)
    }

    /** A finished day deserves the better model; one still going on, the light one. */
    private fun dayIsOver(dayStartMs: Long) = System.currentTimeMillis() >= dayStartMs + DailyEmail.SEND_HOUR * 3600_000L

    private suspend fun refresh(dayStartMs: Long, full: Boolean = dayIsOver(dayStartMs)): Boolean = mutex.withLock {
        val id = DayTimeline.dayId(dayStartMs)
        val key = secrets.dayAiKey()
        val meta = recordings.recordings.value.firstOrNull { it.id == id }
        val notes = meta?.notes?.takeIf { it.isNotBlank() }
        if (meta == null || notes == null || key.isEmpty()) {
            Log.i(TAG, "$id: no digest (recording=${meta != null}, notes=${notes != null}, key=${key.isNotEmpty()})")
            return@withLock notes == null
        }
        Log.i(TAG, "$id: updating the digest")
        val flow = flowOf(id)
        flow.value = flow.value.copy(updating = true, error = null)
        val answers = flow.value.answers.joinToString("\n") { (q, a) ->
            "Q: $q\nA: " + if (a == SKIPPED) "(skipped by the user; don't ask it again)" else a
        }
        val result = runCatching { DayAssistant.digest(key, meta.title, notes, timeline.contextText(dayStartMs), answers, aboutMe.alreadySuggested(), light = !full) }
        lastRefresh[id] = System.currentTimeMillis()
        flow.value = result.fold(
            { Log.i(TAG, "$id: digest with ${it.tasks.size} tasks, ${it.people.size} people, ${it.questions.size} questions"); aboutMe.suggest(it.facts); keepWishes(id, it.wishes); flow.value.copy(digest = it, updating = false, notesSize = notes.length) },
            { e -> Log.w(TAG, "$id digest failed: ${e.message}"); flow.value.copy(updating = false, error = e.message) }
        )
        save(id, flow.value)
        result.isSuccess
    }

    /** Every wish ever heard, in one file the memory search reads: notes/wishes.md. */
    private fun keepWishes(id: String, wishes: List<String>) {
        if (wishes.isEmpty()) return
        runCatching {
            val root = recordings.dirOf(id).parentFile?.parentFile ?: return
            val file = File(File(root, "notes").apply { mkdirs() }, "wishes.md")
            val have = if (file.exists()) file.readText() else "# Wishes\n"
            val day = id.removePrefix("allday-").let { if (it.length == 8) it.substring(0, 4) + "-" + it.substring(4, 6) + "-" + it.substring(6) else it }
            val fresh = wishes.filter { !have.contains(it, ignoreCase = true) }
            if (fresh.isNotEmpty()) file.writeText(have.trimEnd() + "\n" + fresh.joinToString("\n") { "- $day: $it" } + "\n")
        }.onFailure { Log.w(TAG, "wishes not saved: ${it.message}") }
    }

    @Synchronized
    private fun flowOf(id: String) = states.getOrPut(id) { MutableStateFlow(load(id)) }

    // --- storage -----------------------------------------------------------------------------------

    private fun file(id: String, name: String) = File(recordings.dirOf(id).apply { mkdirs() }, name)

    private fun save(id: String, st: DayDigestState) {
        st.digest?.let { d ->
            file(id, "digest.json").writeText(JSONObject()
                .put("summary", d.summary)
                .put("tasks", JSONArray(d.tasks.map { JSONObject().put("text", it.text).put("time", it.time).put("who", it.who) }))
                .put("people", JSONArray(d.people.map { JSONObject().put("name", it.name).put("about", it.about) }))
                .put("questions", JSONArray(d.questions.map { JSONObject().put("q", it.text).put("options", JSONArray(it.options)) }))
                .put("wishes", JSONArray(d.wishes)).put("verify", JSONArray(d.verify)).put("notesSize", st.notesSize).toString(1))
        }
        file(id, "answers.json").writeText(JSONArray(st.answers.map { (q, a) -> JSONObject().put("q", q).put("a", a) }).toString(1))
        file(id, "tasks-done.json").writeText(JSONArray(st.doneTasks.toList()).toString())
    }

    private fun load(id: String): DayDigestState {
        val digestFile = file(id, "digest.json")
        var notesSize = 0
        val digest = if (!digestFile.exists()) null else JSONObject(digestFile.readText()).let { o ->
            notesSize = o.optInt("notesSize")
            fun arr(name: String) = o.getJSONArray(name)
            DayAssistant.Digest(
                o.getString("summary"),
                arr("tasks").let { a -> (0 until a.length()).map { a.getJSONObject(it) }
                    .map { DayAssistant.Digest.Task(it.getString("text"), it.getString("time"), it.getString("who")) } },
                arr("people").let { a -> (0 until a.length()).map { a.getJSONObject(it) }
                    .map { DayAssistant.Digest.Person(it.getString("name"), it.getString("about")) } },
                DayAssistant.parseQuestions(arr("questions")),
                wishes = o.optJSONArray("wishes")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
                verify = o.optJSONArray("verify")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            )
        }
        val answersFile = file(id, "answers.json")
        val answers = if (!answersFile.exists()) emptyList() else JSONArray(answersFile.readText()).let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.map { it.getString("q") to it.getString("a") }
        }
        val doneFile = file(id, "tasks-done.json")
        val done = if (!doneFile.exists()) emptySet() else JSONArray(doneFile.readText()).let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        return DayDigestState(digest, answers, done, notesSize = notesSize)
    }

    private companion object {
        const val TAG = "OpenMemoDigest"
        const val MIN_INTERVAL_MS = 10 * 60_000L
        const val SKIPPED = "(skipped)"
    }
}
