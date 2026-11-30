package com.openmemo.glasses.storage

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** A mail the AI wrote (it sits in Gmail's drafts) that waits for the user to send or discard it. */
data class PendingSend(val id: String, val draftId: String, val to: String, val subject: String, val body: String)

/**
 * The approval step for outgoing mail: the AI can only prepare mail; it is sent when the user taps Send on
 * the card, and discarded (the draft deleted) when they tap Discard. Survives app restarts.
 */
class PendingMail(context: Context, private val gmail: GmailClient) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val file = File(context.filesDir, "pending-mail.json")
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<PendingSend>> = _items.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    /** The outcome of the last Send / Discard, for the user to see. */
    val message: StateFlow<String?> = _message.asStateFlow()

    @Synchronized
    fun add(draftId: String, to: String, subject: String, body: String) {
        _items.value = _items.value + PendingSend(UUID.randomUUID().toString(), draftId, to, subject, body)
        save()
    }

    fun send(id: String) = act(id, "Sent") { gmail.send(it.draftId) }

    fun discard(id: String) = act(id, "Discarded") { gmail.discardDraft(it.draftId) }

    private fun act(id: String, done: String, action: (PendingSend) -> Unit) {
        val item = _items.value.firstOrNull { it.id == id } ?: return
        scope.launch {
            runCatching { action(item) }
                .onSuccess {
                    remove(id)
                    _message.value = "$done: ${item.subject.ifBlank { "(no subject)" }} → ${item.to}"
                }
                .onFailure { _message.value = "Couldn't finish: ${it.message}" }
        }
    }

    @Synchronized
    private fun remove(id: String) {
        _items.value = _items.value.filter { it.id != id }
        save()
    }

    fun clearMessage() {
        _message.value = null
    }

    private fun save() = file.writeText(JSONArray(_items.value.map {
        JSONObject().put("id", it.id).put("draftId", it.draftId).put("to", it.to).put("subject", it.subject).put("body", it.body)
    }).toString())

    private fun load(): List<PendingSend> {
        if (!file.exists()) return emptyList()
        val a = JSONArray(file.readText())
        return (0 until a.length()).map { a.getJSONObject(it) }.map {
            PendingSend(it.getString("id"), it.getString("draftId"), it.getString("to"), it.getString("subject"), it.getString("body"))
        }
    }
}
