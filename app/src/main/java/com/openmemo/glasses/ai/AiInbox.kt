package com.openmemo.glasses.ai

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class InboxKind { USER, REPLY, FAILED }

data class InboxItem(
    val id: String,
    val kind: InboxKind,
    val timeMs: Long,
    val text: String,
    val title: String? = null,
    val requestId: String? = null,
    val audioUrl: String? = null,
    val proactive: Boolean = false,
    /** USER items: true while waiting for the final reply. */
    val pending: Boolean = false,
    /** USER items: latest progress text from the service. */
    val progress: String? = null,
    /** USER items: when the request was answered (for "after 34s"). */
    val answeredAtMs: Long? = null
)

/** Conversation history with the AI service, persisted as JSON in app storage (last 300 items). */
class AiInbox(context: Context) {
    private val file = File(context.filesDir, "ai_inbox_v1.json")
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<InboxItem>> = _items.asStateFlow()

    /** Ids are unique: adding an existing id replaces that item (the AI list is keyed by id). */
    @Synchronized
    fun add(item: InboxItem) = save((_items.value.filterNot { it.id == item.id } + item).takeLast(MAX_ITEMS))

    @Synchronized
    fun updateRequest(requestId: String, transform: (InboxItem) -> InboxItem) =
        save(_items.value.map { if (it.kind == InboxKind.USER && it.requestId == requestId) transform(it) else it })

    @Synchronized
    fun update(id: String, transform: (InboxItem) -> InboxItem) =
        save(_items.value.map { if (it.id == id) transform(it) else it })

    @Synchronized
    fun clear() = save(emptyList())

    fun pendingCount(): Int = _items.value.count { it.pending }

    private fun save(list: List<InboxItem>) {
        _items.value = list
        val arr = JSONArray()
        list.forEach { arr.put(toJson(it)) }
        file.writeText(arr.toString())
    }

    private fun load(): List<InboxItem> {
        if (!file.exists()) return emptyList()
        val arr = JSONArray(file.readText())
        return List(arr.length()) { fromJson(arr.getJSONObject(it)) }
    }

    private fun toJson(i: InboxItem) = JSONObject()
        .put("id", i.id).put("kind", i.kind.name).put("timeMs", i.timeMs).put("text", i.text)
        .put("title", i.title).put("requestId", i.requestId).put("audioUrl", i.audioUrl)
        .put("proactive", i.proactive).put("pending", i.pending).put("progress", i.progress)
        .put("answeredAtMs", i.answeredAtMs)

    private fun fromJson(o: JSONObject) = InboxItem(
        id = o.getString("id"),
        kind = InboxKind.valueOf(o.getString("kind")),
        timeMs = o.getLong("timeMs"),
        text = o.getString("text"),
        title = o.optString("title").takeIf { o.has("title") && it.isNotEmpty() },
        requestId = o.optString("requestId").takeIf { o.has("requestId") && it.isNotEmpty() },
        audioUrl = o.optString("audioUrl").takeIf { o.has("audioUrl") && it.isNotEmpty() },
        proactive = o.optBoolean("proactive"),
        pending = o.optBoolean("pending"),
        progress = o.optString("progress").takeIf { o.has("progress") && it.isNotEmpty() },
        answeredAtMs = if (o.has("answeredAtMs")) o.getLong("answeredAtMs") else null
    )

    private companion object {
        const val MAX_ITEMS = 300
    }
}
