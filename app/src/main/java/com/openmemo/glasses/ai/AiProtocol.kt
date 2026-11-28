package com.openmemo.glasses.ai

import org.json.JSONObject

/** One reply from the AI service (protocol §6.2). Text and/or voice. */
data class AiReply(
    val seq: Long,
    val replyId: String,
    val requestId: String?,
    val final: Boolean,
    val urgent: Boolean,
    val title: String?,
    val text: String?,
    val audioUrl: String?,
    val transcript: String?,
    val expiresAtMs: Long?
) {
    val hasText: Boolean get() = !text.isNullOrBlank()
    val hasVoice: Boolean get() = !audioUrl.isNullOrBlank()
}

/** Events the service pushes to the phone (protocol §6). */
sealed class ServiceEvent {
    abstract val seq: Long
    data class Reply(val reply: AiReply) : ServiceEvent() { override val seq get() = reply.seq }
    data class Progress(override val seq: Long, val requestId: String, val text: String, val speak: Boolean) : ServiceEvent()
    data class Failed(override val seq: Long, val requestId: String, val message: String) : ServiceEvent()
    data class Other(override val seq: Long, val name: String) : ServiceEvent()
}

/** JSON frame builders/parsers for docs/AI_SERVICE_PROTOCOL.md. Pure functions, unit-tested. */
object AiProtocol {
    const val VERSION = 1

    fun request(id: String, method: String, params: JSONObject): String =
        JSONObject().put("type", "req").put("id", id).put("method", method).put("params", params).toString()

    fun okResponse(id: String, payload: JSONObject = JSONObject()): String =
        JSONObject().put("type", "res").put("id", id).put("ok", true).put("payload", payload).toString()

    fun errorResponse(id: String, code: String, message: String): String =
        JSONObject().put("type", "res").put("id", id).put("ok", false)
            .put("error", JSONObject().put("code", code).put("message", message)).toString()

    fun ackEvent(seq: Long): String =
        JSONObject().put("type", "event").put("event", "ack").put("payload", JSONObject().put("seq", seq)).toString()

    fun event(name: String, payload: JSONObject): String =
        JSONObject().put("type", "event").put("event", name).put("payload", payload).toString()

    fun connectParams(lastSeq: Long, appVersion: String, device: String, locale: String, timezone: String) =
        JSONObject()
            .put("protocol", VERSION)
            .put("client", JSONObject().put("app", "openmemo-android").put("version", appVersion).put("device", device))
            .put("lastSeq", lastSeq)
            .put("capabilities", JSONObject().put("tts", false).put("stt", true).put("audioFormats", org.json.JSONArray(listOf("mp3", "ogg_opus", "wav"))))
            .put("locale", locale)
            .put("timezone", timezone)

    /** Parses a service `event` frame. Returns null for events without `seq` (not queued by the service). */
    fun parseEvent(frame: JSONObject): ServiceEvent? {
        if (!frame.has("seq")) return null
        val seq = frame.getLong("seq")
        val payload = frame.optJSONObject("payload") ?: JSONObject()
        return when (val name = frame.getString("event")) {
            "reply" -> ServiceEvent.Reply(parseReply(seq, payload))
            "request.progress" -> ServiceEvent.Progress(
                seq, payload.optString("requestId"), payload.optString("text"), payload.optBoolean("speak", false)
            )
            "request.failed" -> ServiceEvent.Failed(seq, payload.optString("requestId"), payload.optString("message"))
            else -> ServiceEvent.Other(seq, name)
        }
    }

    fun parseReply(seq: Long, p: JSONObject): AiReply {
        val display = p.optJSONObject("display")
        val speech = p.optJSONObject("speech")
        return AiReply(
            seq = seq,
            replyId = p.optString("replyId", "seq-$seq"),
            requestId = p.optString("requestId").takeIf { it.isNotBlank() && it != "null" },
            final = p.optBoolean("final", true),
            urgent = p.optString("priority") == "urgent",
            title = display?.optString("title")?.takeIf { it.isNotBlank() },
            text = display?.optString("text")?.takeIf { it.isNotBlank() },
            audioUrl = speech?.optString("audioUrl")?.takeIf { it.isNotBlank() },
            transcript = speech?.optString("transcript")?.takeIf { it.isNotBlank() },
            expiresAtMs = p.optString("expiresAt").takeIf { it.isNotBlank() }?.let { parseIsoMs(it) }
        )
    }

    private fun parseIsoMs(iso: String): Long? =
        runCatching { java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrNull()
}
