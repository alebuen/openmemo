package com.openmemo.glasses.ai

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * What the AI knows about the user: who they are, where they work, family, the people they work with,
 * places. Written by the user, or suggested by the AI from their days and kept once the user accepts.
 * Every AI request about the user's day gets these facts (see [DayAssistant.aboutMe]).
 * Stored as about-me.json in the app's files folder (synced to external storage with the days).
 */
class AboutMe(context: Context) {
    enum class Category(val label: String) {
        ME("Me"), WORK("Work"), FAMILY("Family"), PEOPLE("People I work with"), PLACES("Places"), OTHER("Other")
    }

    data class Fact(val id: String, val category: Category, val text: String, val suggested: Boolean = false)

    val file = File(context.getExternalFilesDir(null) ?: context.filesDir, "about-me.json")
    private val _facts = MutableStateFlow<List<Fact>>(emptyList())
    val facts: StateFlow<List<Fact>> = _facts.asStateFlow()
    /** Suggestions the user rejected; never suggested again. */
    private val rejected = mutableSetOf<String>()

    init {
        load()
        publish()
    }

    @Synchronized
    /** Several facts at once, one per line; a line may start with a category ("WORK: ..."), else it goes to Other. */
    fun addMany(text: String): Int {
        val known = _facts.value.map { it.text.lowercase() }.toSet()
        val fresh = text.lines().map { it.trim().trimStart('-', '*', ' ') }.filter { it.isNotEmpty() }.mapNotNull { line ->
            val cat = Category.entries.firstOrNull { line.startsWith(it.name + ":", ignoreCase = true) }
            val body = if (cat != null) line.substring(cat.name.length + 1).trim() else line
            if (body.isEmpty() || body.lowercase() in known) null else Fact(UUID.randomUUID().toString(), cat ?: Category.OTHER, body)
        }
        if (fresh.isNotEmpty()) change { it + fresh }
        return fresh.size
    }

    fun add(category: Category, text: String) = change { it + Fact(UUID.randomUUID().toString(), category, text.trim()) }

    @Synchronized
    fun update(fact: Fact) = change { list -> list.map { if (it.id == fact.id) fact else it } }

    @Synchronized
    fun delete(id: String) = change { list -> list.filter { it.id != id } }

    @Synchronized
    fun accept(id: String) = change { list -> list.map { if (it.id == id) it.copy(suggested = false) else it } }

    @Synchronized
    fun reject(id: String) {
        _facts.value.firstOrNull { it.id == id }?.let { rejected += it.text.lowercase() }
        delete(id)
    }

    /** The user's own wording for a suggestion: kept as theirs; the AI's wording is never suggested again. */
    @Synchronized
    fun correct(id: String, category: Category, text: String) {
        _facts.value.first { it.id == id }.let { rejected += it.text.lowercase() }
        change { list -> list.map { if (it.id == id) Fact(id, category, text.trim()) else it } }
    }

    /** What the user wrote about a person (a People fact "Name: ..."), or null. */
    fun personNote(name: String): Fact? =
        _facts.value.firstOrNull { !it.suggested && it.category == Category.PEOPLE && it.text.startsWith("$name:") }

    /** Suggestions still waiting and the rejected ones, for the AI: it must not suggest these again. */
    fun alreadySuggested(): String = (_facts.value.filter { it.suggested }.map { it.text } + rejected).joinToString("\n")

    /** Facts the AI learned from a day; new ones wait for the user to accept them. */
    @Synchronized
    fun suggest(found: List<Pair<String, String>>) {
        val known = _facts.value.map { it.text.lowercase() }.toSet() + rejected
        val fresh = found.filter { (_, text) -> text.isNotBlank() && text.lowercase() !in known }
            .map { (cat, text) ->
                val category = Category.entries.firstOrNull { it.name.equals(cat, ignoreCase = true) } ?: Category.OTHER
                Fact(UUID.randomUUID().toString(), category, text.trim(), suggested = true)
            }
        if (fresh.isNotEmpty()) change { it + fresh }
    }

    /** The accepted facts as text for the AI, by category. */
    fun text(): String = _facts.value.filter { !it.suggested }.groupBy { it.category }.entries
        .sortedBy { it.key.ordinal }
        .joinToString("\n") { (cat, facts) -> "${cat.label}: " + facts.joinToString("; ") { it.text } }

    private fun change(transform: (List<Fact>) -> List<Fact>) {
        _facts.value = transform(_facts.value)
        save()
        publish()
    }

    private fun publish() {
        DayAssistant.aboutMe = text()
    }

    private fun save() {
        val json = JSONObject()
            .put("facts", JSONArray(_facts.value.map {
                JSONObject().put("id", it.id).put("category", it.category.name).put("text", it.text).put("suggested", it.suggested)
            }))
            .put("rejected", JSONArray(rejected.toList()))
        file.writeText(json.toString(1))
    }

    private fun load() {
        if (!file.exists()) return
        val o = JSONObject(file.readText())
        val arr = o.getJSONArray("facts")
        _facts.value = (0 until arr.length()).map { arr.getJSONObject(it) }.map {
            Fact(it.getString("id"), Category.valueOf(it.getString("category")), it.getString("text"), it.getBoolean("suggested"))
        }
        val rej = o.getJSONArray("rejected")
        rejected += (0 until rej.length()).map { rej.getString(it) }
    }
}
