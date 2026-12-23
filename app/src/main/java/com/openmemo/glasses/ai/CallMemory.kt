package com.openmemo.glasses.ai

import android.util.Log
import com.openmemo.glasses.data.SecretStore
import com.openmemo.glasses.data.SettingsStore
import com.openmemo.glasses.service.RecordingManager
import com.openmemo.glasses.service.RecordingMeta
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What is remembered about calls with one person. */
data class CallContact(
    val name: String,
    val lastCallMs: Long,
    val lastSummary: String,
    val pending: List<String>,
    /** Their phone number when known: the glasses sometimes send only the number, sometimes only the name. */
    val number: String = ""
)

/** One recorded call with its notes. */
data class CallLogEntry(
    val id: String, val name: String, val atMs: Long, val savedMs: Long, val summary: String, val pending: List<String>
)

/** Who a call was with, as far as the phone or the glasses said. */
data class Caller(val name: String, val number: String)

/**
 * Remembers what each phone call left open, per person: after a recorded call is transcribed, the day's AI
 * (Claude, or OpenAI) writes a short summary and the list of things still pending with that person. When
 * that person calls again (or is called), the pending list is shown on the lens.
 *
 * Who a call was with comes from the phone's own call notification (its title), so a call from an unknown
 * number is filed under that number.
 */
class CallMemory(
    dataRoot: File,
    private val settingsStore: SettingsStore,
    private val secrets: SecretStore,
    private val recordings: RecordingManager
) {
    private val file = File(dataRoot, "call-memory.json")
    private val contacts = LinkedHashMap<String, CallContact>()

    private class Seen(val caller: Caller, val atMs: Long, var lastMs: Long)
    /** Callers seen lately (the phone's call notification, the glasses), newest last; used to name a recorded call. */
    private val seenCalls = ArrayDeque<Seen>()
    private val logFile = File(dataRoot, "call-log.json")
    private val log = ArrayList<CallLogEntry>()
    private val summarizing = HashSet<String>()
    /** The phone's call notification said who is calling. */
    var onCallerSeen: (() -> Unit)? = null
    @Volatile private var livePackage = ""

    /** The call going on belongs to an app (WhatsApp, Telegram…), not to the phone's dialer. */
    fun isAppCall(): Boolean = callInProgress() && livePackage.isNotEmpty() && !Regex("incallui|dialer|telecom|\\.phone").containsMatchIn(livePackage)
    private val shownAtMs = HashMap<String, Long>()

    /** Call notifications on screen right now (their keys): a call is ringing or going on. */
    private val liveCalls = HashMap<String, Long>()

    @Synchronized
    fun callInProgress(): Boolean {
        // If Android never told us the notification went away, do not believe in a call for hours.
        val oldest = System.currentTimeMillis() - LIVE_CALL_MAX_MS
        liveCalls.values.removeAll { it < oldest }
        return liveCalls.isNotEmpty()
    }

    @Synchronized
    fun onCallNotificationRemoved(notificationKey: String) {
        liveCalls.remove(notificationKey)
    }

    init {
        runCatching {
            if (file.exists()) {
                val arr = JSONArray(file.readText())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val pending = o.optJSONArray("pending") ?: JSONArray()
                    val c = CallContact(
                        o.getString("name"), o.optLong("lastCallMs"), o.optString("lastSummary"),
                        (0 until pending.length()).map { pending.getString(it) },
                        o.optString("number")
                    )
                    contacts[keyOf(c.name)] = c
                }
            }
        }.onFailure { Log.w(TAG, "could not read call memory: ${it.message}") }
        runCatching {
            if (logFile.exists()) {
                val arr = JSONArray(logFile.readText())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val pending = o.optJSONArray("pending") ?: JSONArray()
                    log += CallLogEntry(o.getString("id"), o.getString("name"), o.getLong("atMs"), o.getLong("savedMs"),
                        o.optString("summary"), (0 until pending.length()).map { pending.getString(it) })
                }
            }
        }.onFailure { Log.w(TAG, "could not read the call log: ${it.message}") }
    }

    /** By name, else by number, whichever of the two the phone or the glasses gave. */
    private fun find(name: String, number: String = ""): CallContact? {
        contacts[keyOf(name)]?.takeIf { name.isNotBlank() }?.let { return it }
        val keys = listOf(number, name).filter { isNumber(it) }.map { keyOf(it) }
        return keys.firstNotNullOfOrNull { k -> contacts[k] ?: contacts.values.firstOrNull { it.number.isNotBlank() && keyOf(it.number) == k } }
    }

    /**
     * The phone shows a call with [name] (ringing, dialing or ongoing). Returns the text to show on the
     * lens when something is pending with them and it wasn't shown in the last couple of minutes.
     */
    fun onCallNotification(name: String, notificationKey: String = "", number: String = "", pkg: String = "",
                           nowMs: Long = System.currentTimeMillis()): String? {
        val text = synchronized(this) {
            if (notificationKey.isNotEmpty()) liveCalls[notificationKey] = nowMs
            livePackage = pkg
            val who = realName(name).ifEmpty { number }
            if (who.isBlank()) return null
            saw(Caller(who, number), nowMs)
            if (!settingsStore.settings.value.callNotes) null
            else find(who, number)?.let { c ->
                val key = keyOf(c.name)
                if (c.pending.isEmpty() && c.lastSummary.isBlank() || nowMs - (shownAtMs[key] ?: 0L) < SHOW_AGAIN_AFTER_MS) null
                else { shownAtMs[key] = nowMs; lensText(c) }
            }
        }
        onCallerSeen?.invoke()
        return text
    }

    /** The glasses named the caller (incoming calls only). */
    @Synchronized
    fun onGlassesCaller(name: String, number: String) {
        val who = realName(name).ifEmpty { number }
        if (who.isNotBlank()) saw(Caller(who, number), System.currentTimeMillis())
    }

    private fun saw(caller: Caller, nowMs: Long) {
        val last = seenCalls.lastOrNull()
        if (last != null && last.caller == caller && nowMs - last.lastMs < SAME_CALL_MS) { last.lastMs = nowMs; return }
        seenCalls.addLast(Seen(caller, nowMs, nowMs))
        while (seenCalls.size > MAX_SEEN) seenCalls.removeFirst()
    }

    /** Who the call that is ringing or going on is with, if the phone said. */
    @Synchronized
    fun currentCaller(): Caller? {
        if (!callInProgress()) return null
        val from = liveCalls.values.minOrNull() ?: return null
        return pick(seenCalls.filter { it.lastMs >= from - SAME_MOMENT_MS })
    }

    /** Who the call recorded from [startMs] for [durationMs] was with, from what was seen around it. */
    @Synchronized
    fun callerAround(startMs: Long, durationMs: Long): Caller? =
        pick(seenCalls.filter { it.lastMs >= startMs - BEFORE_MS && it.atMs <= startMs + maxOf(durationMs, AFTER_MS) })

    /** The last caller seen, completed with the other half (name or number) when both came at the same moment. */
    private fun pick(seen: List<Seen>): Caller? {
        val last = seen.lastOrNull() ?: return null
        val near = seen.filter { it.lastMs >= last.atMs - SAME_MOMENT_MS }
        val name = (if (isNumber(last.caller.name)) near.lastOrNull { !isNumber(it.caller.name) } else null) ?: last
        val number = name.caller.number.ifEmpty {
            near.lastOrNull { isNumber(it.caller.name) }?.caller?.name.orEmpty()
        }
        return Caller(name.caller.name, number)
    }

    /** Writes down who a recorded call was with: its text may come hours, or an app restart, later. */
    fun noteCaller(meta: RecordingMeta) {
        val who = callerAround(meta.startedAtMs, meta.durationMs) ?: return
        runCatching { callerFile(meta).writeText(JSONObject().put("name", who.name).put("number", who.number).toString()) }
    }

    private fun callerFile(meta: RecordingMeta) = File(recordings.dirOf(meta.id), "caller.json")

    private fun callerOf(meta: RecordingMeta): Caller? = runCatching {
        callerFile(meta).takeIf { it.exists() }?.let { f -> JSONObject(f.readText()).let { Caller(it.getString("name"), it.optString("number")) } }
    }.getOrNull() ?: callerAround(meta.startedAtMs, meta.durationMs)

    /** Calls of the last days that have their text but not their notes (the AI was down): try again. Blocking. */
    fun retryNotes() {
        val since = System.currentTimeMillis() - RETRY_DAYS * 24 * 3600_000L
        recordings.recordings.value.filter {
            it.kind == com.openmemo.glasses.service.RecordingKind.CALL && it.startedAtMs >= since && it.notes == null && it.transcript != null
        }.sortedBy { it.startedAtMs }.forEach { onCallTranscribed(it, it.transcript.orEmpty()) }
    }

    /** A recorded call has its transcript: summarize it and update what is pending with that person. Blocking. */
    fun onCallTranscribed(meta: RecordingMeta, transcript: String) {
        if (!settingsStore.settings.value.callNotes) return
        val key = secrets.dayAiKey()
        if (key.isEmpty() || transcript.isBlank() || transcript.startsWith("(no speech")) return
        if (!synchronized(this) { summarizing.add(meta.id) }) return
        try {
            val caller = callerOf(meta)
            val who = caller?.name ?: UNKNOWN
            val before = synchronized(this) { caller?.let { find(it.name, it.number) }?.pending.orEmpty() }
            runCatching { DayAssistant.callNotes(key, who, before, transcript) }
                .onSuccess { notes ->
                    val day = SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(meta.startedAtMs))
                    recordings.setNotes(
                        meta.id,
                        "Call with $who · $day\n\n${notes.summary}" +
                            (if (notes.pending.isNotEmpty()) "\n\nPending:\n" + notes.pending.joinToString("\n") { "- $it" } else "")
                    )
                    synchronized(this) {
                        if (caller != null) remember(caller, meta.startedAtMs, notes)
                        log.removeAll { it.id == meta.id }
                        log += CallLogEntry(meta.id, if (caller == null) "Sin nombre" else who, meta.startedAtMs, System.currentTimeMillis(), notes.summary, notes.pending)
                        while (log.size > MAX_LOG) log.removeAt(0)
                        save()
                    }
                    Log.i(TAG, "call notes saved (${notes.pending.size} pending)")
                }
                .onFailure {
                    Log.w(TAG, "call notes failed: ${it.message}")
                    com.openmemo.glasses.data.DebugLog.line("APP", "Call notes failed (${it.message?.take(120)}); trying again later")
                }
        } finally {
            synchronized(this) { summarizing.remove(meta.id) }
        }
    }

    private fun remember(caller: Caller, atMs: Long, notes: DayAssistant.CallNotes) {
        val old = find(caller.name, caller.number)
        if (old != null && old.lastCallMs > atMs) return // an older call that got its notes late
        // Filed under a bare number until now: from here on under the name.
        val name = if (old != null && isNumber(caller.name) && !isNumber(old.name)) old.name else caller.name
        val number = caller.number.ifEmpty { old?.number.orEmpty() }.ifEmpty { listOfNotNull(caller.name, old?.name).firstOrNull { isNumber(it) }.orEmpty() }
        old?.let { contacts.remove(keyOf(it.name)) }
        contacts[keyOf(name)] = CallContact(name, atMs, notes.summary, notes.pending, number)
    }

    /** The calls made from [fromMs] to [toMs], in order (for the daily email). */
    @Synchronized
    fun callLog(fromMs: Long, toMs: Long): List<CallLogEntry> =
        log.filter { it.atMs in fromMs until toMs }.sortedBy { it.atMs }

    /** Lines for the glasses' call screen about [name] (or their number), empty when nothing is known. */
    @Synchronized
    fun callScreenLines(name: String, number: String): List<String> {
        val c = find(name, number) ?: return emptyList()
        val last = if (c.lastSummary.isBlank()) emptyList() else listOf(
            SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(c.lastCallMs)) + ": " + c.lastSummary.take(160)
        )
        return last + c.pending.take(4).map { "• $it" }
    }

    /** Lines for the in-app AI: what is pending with whom ("" when nothing is). */
    @Synchronized
    fun contextText(): String {
        val open = contacts.values.filter { it.pending.isNotEmpty() || it.lastSummary.isNotBlank() }
            .sortedByDescending { it.lastCallMs }.take(MAX_CONTEXT_CONTACTS)
        if (open.isEmpty()) return ""
        val day = SimpleDateFormat("d MMM", Locale.getDefault())
        return "PHONE CALLS (notes written from the user's recorded calls):\n" + open.joinToString("\n") { c ->
            "- ${c.name}, last call ${day.format(Date(c.lastCallMs))}: ${c.lastSummary.take(240)}" +
                (if (c.pending.isNotEmpty()) " Pending: " + c.pending.joinToString("; ") else "")
        }
    }

    private fun save() {
        val arr = JSONArray()
        contacts.values.forEach { c ->
            arr.put(JSONObject().put("name", c.name).put("lastCallMs", c.lastCallMs).put("lastSummary", c.lastSummary).put("pending", JSONArray(c.pending)).put("number", c.number))
        }
        val calls = JSONArray()
        log.forEach { c ->
            calls.put(JSONObject().put("id", c.id).put("name", c.name).put("atMs", c.atMs).put("savedMs", c.savedMs)
                .put("summary", c.summary).put("pending", JSONArray(c.pending)))
        }
        runCatching { write(file, arr.toString()); write(logFile, calls.toString()) }
            .onFailure { Log.w(TAG, "could not save call memory: ${it.message}") }
    }

    /** Through a second file, so a phone that dies half way does not lose the first. */
    private fun write(target: File, text: String) {
        val tmp = File(target.path + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) { target.writeText(text); tmp.delete() }
    }

    companion object {
        private const val TAG = "OpenMemoCalls"
        const val UNKNOWN = "unknown caller"
        private const val MAX_SEEN = 30
        private const val LIVE_CALL_MAX_MS = 3 * 3600_000L
        private const val MAX_CONTEXT_CONTACTS = 12
        private const val BEFORE_MS = 3 * 60_000L
        private const val AFTER_MS = 60_000L
        private const val SAME_CALL_MS = 60_000L
        private const val SAME_MOMENT_MS = 30_000L
        private const val MAX_LOG = 300
        private const val RETRY_DAYS = 3
        private const val SHOW_AGAIN_AFTER_MS = 2 * 60_000L

        /** Same person whatever the spacing, case or accents of the name; a phone number keeps only its digits. */
        fun keyOf(name: String): String {
            val digits = name.filter { it.isDigit() }
            if (digits.length >= 7 && name.none { it.isLetter() }) return digits.takeLast(10)
            return java.text.Normalizer.normalize(name.lowercase(), java.text.Normalizer.Form.NFD)
                .replace(Regex("\\p{Mn}+"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
        }

        /** A phone number, not a name. */
        fun isNumber(text: String) = text.count { it.isDigit() } >= 7 && text.none { it.isLetter() }

        /** The name in a call notification's title, "" when the title only says that there is a call. */
        fun realName(title: String): String {
            val t = title.trim()
            val words = t.lowercase()
            return if (Regex("\\b(llamada|videollamada|llamando|incoming|outgoing|ongoing|dialing|calling|marcando)\\b").containsMatchIn(words) ||
                words in setOf("whatsapp", "phone", "teléfono", "call", "unknown", "desconocido")) "" else t
        }

        fun lensText(c: CallContact): String {
            val last = if (c.lastSummary.isBlank()) emptyList() else listOf(
                SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(c.lastCallMs)) + ": " + c.lastSummary.take(110)
            )
            return (last + c.pending.take(3).map { "• $it" }).joinToString("\n")
        }
    }
}
