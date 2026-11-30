package com.openmemo.glasses.service

import com.openmemo.glasses.data.TranscriptionEngine
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.openmemo.glasses.ai.AiLinkState
import com.openmemo.glasses.ai.AiServiceClient
import com.openmemo.glasses.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/** One recording part waiting for upload (persisted, survives restarts). */
data class PendingUpload(
    val key: String,
    val recordingId: String,
    val kind: String,
    val title: String,
    val filePath: String,
    val part: Int,
    val lastPart: Boolean,
    val startedAtMs: Long,
    val durationMs: Long
)

/**
 * Uploads recording parts per protocol §8: ask the service for a presigned URL, PUT the file,
 * report `recording.uploaded`, confirm, then delete the local file. Retries with backoff.
 */
class UploadQueue(
    context: Context,
    private val settingsStore: SettingsStore,
    private val aiClient: AiServiceClient,
    private val recordings: RecordingManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val file = File(context.filesDir, "upload_queue_v1.json")
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val http = OkHttpClient.Builder().writeTimeout(5, TimeUnit.MINUTES).readTimeout(2, TimeUnit.MINUTES).build()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    private val _pending = MutableStateFlow(load())
    val pending: StateFlow<List<PendingUpload>> = _pending.asStateFlow()

    init {
        scope.launch { workLoop() }
    }

    fun enqueue(meta: RecordingMeta, file: File, part: Int, lastPart: Boolean, partDurationMs: Long) {
        val item = PendingUpload(
            key = UUID.randomUUID().toString(),
            recordingId = meta.id,
            kind = meta.kind.wire,
            title = meta.title,
            filePath = file.absolutePath,
            part = part,
            lastPart = lastPart,
            startedAtMs = meta.startedAtMs,
            durationMs = partDurationMs
        )
        save(_pending.value + item)
        wake.trySend(Unit)
    }

    /** Forgets queued parts of a deleted recording. */
    fun dropRecording(recordingId: String) = save(_pending.value.filter { it.recordingId != recordingId })

    /** Retry now (after a failure or when connectivity changes). */
    fun kick() {
        wake.trySend(Unit)
    }

    private suspend fun workLoop() {
        var backoffMs = 30_000L
        while (true) {
            val next = _pending.value.firstOrNull()
            if (next == null || !canUpload()) {
                withTimeoutOrNull(60_000L) { wake.receive() }
                continue
            }
            val result = runCatching { upload(next) }
            if (result.isSuccess) {
                save(_pending.value.filter { it.key != next.key })
                recordings.markPartUploaded(next.recordingId)
                backoffMs = 30_000L
            } else {
                val msg = result.exceptionOrNull()?.message ?: "upload failed"
                Log.w(TAG, "upload ${next.recordingId} part ${next.part} failed: $msg")
                recordings.markUploadError(next.recordingId, msg)
                withTimeoutOrNull(backoffMs) { wake.receive() }
                backoffMs = (backoffMs * 2).coerceAtMost(10 * 60_000L)
            }
        }
    }

    private fun canUpload(): Boolean {
        // With uploading switched off, parts already queued wait too.
        if (!settingsStore.settings.value.uploadRecordings) return false
        if (aiClient.status.value.state != AiLinkState.ONLINE) return false
        if (!settingsStore.settings.value.uploadWifiOnly) return true
        val caps = connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private suspend fun upload(p: PendingUpload) {
        val audio = File(p.filePath)
        check(audio.exists()) { "file missing: ${audio.name}" }
        val slot = aiClient.request(
            "recording.uploadUrl",
            JSONObject()
                .put("idempotencyKey", p.key)
                .put("kind", p.kind)
                .put("recordingId", p.recordingId)
                .put("fileName", "${p.recordingId}_part%03d.${audio.extension}".format(p.part))
                .put("contentType", RecordingManager.audioMimeType(audio))
                .put("sizeBytes", audio.length())
                .put("startedAt", Instant.ofEpochMilli(p.startedAtMs).toString())
                .put("durationMs", p.durationMs)
                .put("part", p.part)
                .put("lastPart", p.lastPart)
                .put("title", p.title)
        )
        put(slot, audio)
        val ids = JSONObject().put("recordingId", p.recordingId).put("part", p.part)
        aiClient.sendEvent("recording.uploaded", JSONObject(ids.toString()).put("lastPart", p.lastPart))
        aiClient.request("recording.confirm", ids)
        // Keep the audio when the phone transcribes recordings itself (it may not have done so yet).
        if (settingsStore.settings.value.transcriptionEngine == TranscriptionEngine.OFF) audio.delete()
        Log.i(TAG, "uploaded ${p.recordingId} part ${p.part}")
    }

    private fun put(slot: JSONObject, audio: File) {
        val headers = slot.optJSONObject("headers") ?: JSONObject()
        val contentType = headers.optString("Content-Type", RecordingManager.audioMimeType(audio))
        val builder = Request.Builder()
            .url(slot.getString("uploadUrl"))
            .method(slot.optString("method", "PUT"), audio.asRequestBody(contentType.toMediaType()))
        headers.keys().forEach { builder.header(it, headers.getString(it)) }
        http.newCall(builder.build()).execute().use { resp ->
            check(resp.isSuccessful) { "storage returned HTTP ${resp.code}" }
        }
    }

    @Synchronized
    private fun save(list: List<PendingUpload>) {
        _pending.value = list
        val arr = JSONArray()
        list.forEach { p ->
            arr.put(
                JSONObject().put("key", p.key).put("recordingId", p.recordingId).put("kind", p.kind)
                    .put("title", p.title).put("filePath", p.filePath).put("part", p.part)
                    .put("lastPart", p.lastPart).put("startedAtMs", p.startedAtMs).put("durationMs", p.durationMs)
            )
        }
        file.writeText(arr.toString())
    }

    private fun load(): List<PendingUpload> {
        if (!file.exists()) return emptyList()
        val arr = JSONArray(file.readText())
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            PendingUpload(
                o.getString("key"), o.getString("recordingId"), o.getString("kind"), o.getString("title"),
                o.getString("filePath"), o.getInt("part"), o.getBoolean("lastPart"), o.getLong("startedAtMs"), o.getLong("durationMs")
            )
        }
    }

    private companion object {
        const val TAG = "OpenMemoUploads"
    }
}
