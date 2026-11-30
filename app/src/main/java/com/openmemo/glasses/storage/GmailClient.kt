package com.openmemo.glasses.storage

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.TimeUnit

/** One mail in a search result. */
data class MailSummary(val id: String, val date: String, val from: String, val subject: String, val snippet: String, val unread: Boolean)

/**
 * The user's Gmail through the Gmail REST API, with the Google account on the phone ([GoogleAccess]):
 * search, read, draft/send, label, archive, trash. Meant for the memory agent (ai/MemoryAgent.kt); the agent
 * can only prepare mail ([draft]); sending needs the user's approval in the app ([send] is called from there).
 * Mail is moved to trash, never deleted for good. All calls block: run them off the main thread.
 */
class GmailClient(private val access: GoogleAccess) {
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private val json = "application/json; charset=UTF-8".toMediaType()

    val enabled: Boolean get() = access.gmailEnabled.value

    fun search(query: String, max: Int = 10): List<MailSummary> {
        val ids = JSONObject(get("/messages?q=${enc(query)}&maxResults=${max.coerceIn(1, 25)}")).optJSONArray("messages") ?: return emptyList()
        return (0 until ids.length()).map { i ->
            val m = JSONObject(get("/messages/${ids.getJSONObject(i).getString("id")}?format=metadata" +
                "&metadataHeaders=From&metadataHeaders=Subject&metadataHeaders=Date"))
            val labels = m.optJSONArray("labelIds")?.let { l -> (0 until l.length()).map { l.getString(it) } }.orEmpty()
            MailSummary(m.getString("id"), GmailMime.header(m.getJSONObject("payload"), "Date"),
                GmailMime.header(m.getJSONObject("payload"), "From"), GmailMime.header(m.getJSONObject("payload"), "Subject"),
                m.optString("snippet"), "UNREAD" in labels)
        }
    }

    /** Headers and text of one mail (long mails are cut). */
    fun read(id: String): String {
        val m = JSONObject(get("/messages/$id?format=full"))
        val p = m.getJSONObject("payload")
        val body = GmailMime.text(p).trim().take(MAX_BODY)
        return "From: ${GmailMime.header(p, "From")}\nTo: ${GmailMime.header(p, "To")}\nDate: ${GmailMime.header(p, "Date")}\n" +
            "Subject: ${GmailMime.header(p, "Subject")}\n\n$body"
    }

    /** Creates a Gmail draft (a reply when [replyToId] is a mail's id). Returns the draft's id. Sends nothing. */
    fun draft(to: String, subject: String, body: String, replyToId: String? = null): String {
        var threadId: String? = null
        var inReplyTo: String? = null
        var subj = subject
        if (replyToId != null) {
            val o = JSONObject(get("/messages/$replyToId?format=metadata&metadataHeaders=Message-ID&metadataHeaders=Subject"))
            threadId = o.optString("threadId").ifEmpty { null }
            inReplyTo = GmailMime.header(o.getJSONObject("payload"), "Message-ID").ifEmpty { null }
            if (subj.isBlank()) subj = GmailMime.header(o.getJSONObject("payload"), "Subject").let { if (it.startsWith("Re:", true)) it else "Re: $it" }
        }
        val message = JSONObject().put("raw", GmailMime.raw(to, subj, body, inReplyTo))
        if (threadId != null) message.put("threadId", threadId)
        return JSONObject(post("/drafts", JSONObject().put("message", message))).getString("id")
    }

    /** Sends a draft the user approved. */
    fun send(draftId: String) {
        post("/drafts/send", JSONObject().put("id", draftId))
    }

    /** Deletes a draft the user rejected. */
    fun discardDraft(draftId: String) {
        call(Request.Builder().url("$API/drafts/$draftId").delete())
    }

    fun archive(id: String) = modify(id, remove = listOf("INBOX"))
    fun markRead(id: String) = modify(id, remove = listOf("UNREAD"))
    fun markUnread(id: String) = modify(id, add = listOf("UNREAD"))
    fun star(id: String) = modify(id, add = listOf("STARRED"))
    fun unstar(id: String) = modify(id, remove = listOf("STARRED"))
    fun trash(id: String) { post("/messages/$id/trash", JSONObject()) }
    fun restore(id: String) { post("/messages/$id/untrash", JSONObject()) }

    /** Adds or removes labels by name; a label that doesn't exist yet is created when adding. */
    fun label(id: String, add: List<String> = emptyList(), remove: List<String> = emptyList()) {
        val known = labelIds()
        modify(id, add = add.map { known[it.lowercase()] ?: createLabel(it) }, remove = remove.mapNotNull { known[it.lowercase()] })
    }

    private fun modify(id: String, add: List<String> = emptyList(), remove: List<String> = emptyList()) {
        post("/messages/$id/modify", JSONObject().put("addLabelIds", JSONArray(add)).put("removeLabelIds", JSONArray(remove)))
    }

    /** Label name (lower case) -> id, the system labels (INBOX, STARRED…) included. */
    private fun labelIds(): Map<String, String> {
        val labels = JSONObject(get("/labels")).optJSONArray("labels") ?: return emptyMap()
        return (0 until labels.length()).map { labels.getJSONObject(it) }.associate { it.getString("name").lowercase() to it.getString("id") }
    }

    private fun createLabel(name: String): String = JSONObject(post("/labels", JSONObject().put("name", name))).getString("id")

    // --- HTTP --------------------------------------------------------------------------------------

    private fun get(path: String) = call(Request.Builder().url(API + path).get())

    private fun post(path: String, body: JSONObject) = call(Request.Builder().url(API + path).post(body.toString().toRequestBody(json)))

    private fun call(builder: Request.Builder): String {
        val token = runBlocking { access.token(interactive = false) }
            ?: throw IOException("Gmail isn't connected: the user must allow Google access in Settings → Storage")
        http.newCall(builder.header("Authorization", "Bearer $token").build()).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                val reason = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrNull()
                throw IOException("Gmail HTTP ${res.code}" + (reason?.let { ": $it" } ?: ""))
            }
            return text
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private companion object {
        const val API = "https://gmail.googleapis.com/gmail/v1/users/me"
        const val MAX_BODY = 8_000
    }
}

/** Building and reading RFC 822 mail, apart from the network. */
object GmailMime {
    /** The value of header [name] in a message part, or "". */
    fun header(payload: JSONObject, name: String): String {
        val headers = payload.optJSONArray("headers") ?: return ""
        for (i in 0 until headers.length()) {
            val h = headers.getJSONObject(i)
            if (h.getString("name").equals(name, ignoreCase = true)) return h.getString("value")
        }
        return ""
    }

    /** The readable text of a message: the text/plain part, or the HTML stripped of tags. */
    fun text(part: JSONObject): String {
        val plain = find(part, "text/plain")
        if (plain != null) return plain
        return find(part, "text/html")?.let(::stripHtml).orEmpty()
    }

    private fun find(part: JSONObject, mime: String): String? {
        if (part.optString("mimeType") == mime) {
            val data = part.optJSONObject("body")?.optString("data").orEmpty()
            if (data.isNotEmpty()) return String(Base64.getUrlDecoder().decode(data), Charsets.UTF_8)
        }
        val parts = part.optJSONArray("parts") ?: return null
        for (i in 0 until parts.length()) find(parts.getJSONObject(i), mime)?.let { return it }
        return null
    }

    fun stripHtml(html: String): String = html
        .replace(Regex("(?is)<(script|style).*?</\\1>"), "")
        .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</tr>"), "\n")
        .replace(Regex("<[^>]+>"), "")
        .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
        .replace(Regex("\n{3,}"), "\n\n")

    /** The base64url "raw" field the Gmail API takes for a plain-text mail (UTF-8 headers and body). */
    fun raw(to: String, subject: String, body: String, inReplyTo: String? = null): String {
        // The AI fills these in, and what it read may have tried to steer it: a line break would add headers (Bcc…).
        require(listOf(to, subject, inReplyTo.orEmpty()).none { '\r' in it || '\n' in it }) { "Line breaks aren't allowed in the recipient or subject" }
        require(to.isNotBlank() && '@' in to) { "The recipient must be an email address" }
        val mail = buildString {
            append("To: ").append(to).append("\r\n")
            append("Subject: ").append(encodeHeader(subject)).append("\r\n")
            if (inReplyTo != null) append("In-Reply-To: ").append(inReplyTo).append("\r\nReferences: ").append(inReplyTo).append("\r\n")
            append("MIME-Version: 1.0\r\n")
            append("Content-Type: text/plain; charset=UTF-8\r\n")
            append("Content-Transfer-Encoding: base64\r\n\r\n")
            append(Base64.getMimeEncoder(76, "\r\n".toByteArray()).encodeToString(body.toByteArray(Charsets.UTF_8)))
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(mail.toByteArray(Charsets.UTF_8))
    }

    /** RFC 2047 encoding for headers with non-ASCII text (Hebrew subjects). */
    fun encodeHeader(value: String): String =
        if (value.all { it.code in 32..126 }) value else "=?UTF-8?B?" + Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8)) + "?="
}
