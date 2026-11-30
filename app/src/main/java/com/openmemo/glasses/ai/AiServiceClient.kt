package com.openmemo.glasses.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.util.Log
import com.openmemo.glasses.data.SecretStore
import com.openmemo.glasses.data.SettingsStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

enum class AiLinkState(val label: String) {
    OFF("Not configured"),
    CONNECTING("Connecting…"),
    ONLINE("Online"),
    OFFLINE("Reconnecting…"),
    UNAUTHORIZED("Check API key")
}

data class AiLinkStatus(val state: AiLinkState = AiLinkState.OFF, val detail: String = "")

class AiServiceException(val code: String, message: String) : Exception(message)

/**
 * Phone side of docs/AI_SERVICE_PROTOCOL.md: one persistent WebSocket, reconnect with backoff,
 * seq/ack bookkeeping and request/response matching.
 */
class AiServiceClient(
    context: Context,
    private val settingsStore: SettingsStore,
    private val secretStore: SecretStore
) {
    /** Handles a queued service event. Must persist it before returning (the client acks after). */
    var onEvent: (suspend (ServiceEvent) -> Unit)? = null

    /** Handles requests the service sends to the phone (§6.4). Returns the response payload. */
    var onServiceRequest: (suspend (method: String, params: JSONObject) -> JSONObject)? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = context.getSharedPreferences("openmemo_ai_link_v1", Context.MODE_PRIVATE)
    private val http = OkHttpClient.Builder()
        .pingInterval(25, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .build()
    private val appVersion = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "dev"

    private val _status = MutableStateFlow(AiLinkStatus())
    val status: StateFlow<AiLinkStatus> = _status.asStateFlow()

    private val requestIds = AtomicLong(1)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private var socket: WebSocket? = null
    private var loopJob: Job? = null
    private val incoming = Channel<JSONObject>(Channel.UNLIMITED)
    private var lastSeq: Long
        get() = prefs.getLong("last_seq", 0L)
        set(v) = prefs.edit().putLong("last_seq", v).apply()

    init {
        // Single in-order consumer for events and service requests.
        scope.launch {
            // Frames come from the network: one bad frame must not stop all later events. A failed event
            // is not acked.
            for (frame in incoming) {
                runCatching { handleFrame(frame) }.onFailure { log("bad frame: ${it.message}") }
            }
        }
        // Don't sit out the backoff when the network comes back (protocol §2).
        context.getSystemService(ConnectivityManager::class.java)
            .registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (_status.value.state == AiLinkState.OFFLINE) restart()
                }
            })
    }

    /** (Re)starts the connection loop with the current URL and key. */
    fun restart() {
        loopJob?.cancel()
        socket?.close(1000, "restart")
        socket = null
        failPending("restart")
        loopJob = scope.launch { connectionLoop() }
    }

    /** Sends a request and waits for its response payload. Throws [AiServiceException]. */
    suspend fun request(method: String, params: JSONObject, timeoutMs: Long = 20_000L): JSONObject {
        val ws = socket
        if (ws == null || _status.value.state != AiLinkState.ONLINE) {
            throw AiServiceException("offline", "AI service is not connected")
        }
        val id = "r-${requestIds.getAndIncrement()}"
        val deferred = CompletableDeferred<JSONObject>()
        pending[id] = deferred
        ws.send(AiProtocol.request(id, method, params))
        log("→ $method $id")
        return try {
            withTimeout(timeoutMs) { deferred.await() }
        } finally {
            pending.remove(id)
        }
    }

    fun sendEvent(name: String, payload: JSONObject) {
        socket?.send(AiProtocol.event(name, payload))
    }

    private suspend fun connectionLoop() {
        var backoffMs = 1_000L
        while (scope.isActive) {
            val url = settingsStore.settings.value.aiServiceUrl.trim()
            val key = secretStore.aiApiKey
            if (url.isEmpty() || key.isEmpty()) {
                _status.value = AiLinkStatus(AiLinkState.OFF)
                return
            }
            _status.value = AiLinkStatus(AiLinkState.CONNECTING)
            val closed = CompletableDeferred<Int>()
            socket = http.newWebSocket(
                Request.Builder().url(url).header("Authorization", "Bearer $key").build(),
                Listener(closed)
            )
            val code = closed.await()
            socket = null
            failPending("disconnected")
            if (code == 401) {
                _status.value = AiLinkStatus(AiLinkState.UNAUTHORIZED, "Server rejected the API key")
                return
            }
            if (_status.value.state == AiLinkState.ONLINE) backoffMs = 1_000L
            _status.value = AiLinkStatus(AiLinkState.OFFLINE, "Retrying in ${backoffMs / 1000}s")
            delay(backoffMs + (0..500).random())
            backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
        }
    }

    private inner class Listener(private val closed: CompletableDeferred<Int>) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            scope.launch { handshake(webSocket) }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val frame = runCatching { JSONObject(text) }.getOrNull()
            if (frame == null) {
                log("ignoring non-JSON frame")
                return
            }
            // Responses complete waiting callers directly; everything else is processed in order.
            if (frame.optString("type") == "res") completeResponse(frame) else incoming.trySend(frame)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            log("closed $code $reason")
            closed.complete(code)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            log("failure ${response?.code ?: ""} ${t.message}")
            closed.complete(response?.code ?: -1)
        }
    }

    private suspend fun handshake(ws: WebSocket) {
        val id = "r-${requestIds.getAndIncrement()}"
        val deferred = CompletableDeferred<JSONObject>()
        pending[id] = deferred
        val s = settingsStore.settings.value
        val params = AiProtocol.connectParams(lastSeq, appVersion, Build.MODEL, s.aiLanguage, TimeZone.getDefault().id)
        ws.send(AiProtocol.request(id, "connect", params))
        val ok = runCatching { withTimeout(15_000L) { deferred.await() } }
        pending.remove(id)
        if (ok.isFailure) {
            log("handshake failed: ${ok.exceptionOrNull()?.message}")
            ws.close(1002, "handshake failed")
            return
        }
        // A server whose queue was reset restarts numbering; follow it instead of dropping its events as duplicates.
        val resumeFrom = ok.getOrThrow().optLong("resumeFrom", 0L)
        if (resumeFrom in 1..lastSeq) {
            log("server restarted numbering at $resumeFrom (had $lastSeq)")
            lastSeq = resumeFrom - 1
        }
        _status.value = AiLinkStatus(AiLinkState.ONLINE)
        log("online (lastSeq=$lastSeq)")
        pushSettings()
    }

    /** Sends the settings the service needs for scheduled work (§5.5). */
    fun pushSettings() {
        val s = settingsStore.settings.value
        scope.launch {
            runCatching {
                request(
                    "settings.update",
                    JSONObject()
                        .put("dailySummaryTime", s.dailySummaryTime)
                        .put("timezone", TimeZone.getDefault().id)
                        .put("locale", s.aiLanguage.ifBlank { Locale.getDefault().toLanguageTag() })
                )
            }.onFailure { log("settings.update failed: ${it.message}") }
        }
    }

    private fun completeResponse(frame: JSONObject) {
        val deferred = pending[frame.optString("id")] ?: return
        if (frame.optBoolean("ok")) {
            deferred.complete(frame.optJSONObject("payload") ?: JSONObject())
        } else {
            val err = frame.optJSONObject("error") ?: JSONObject()
            deferred.completeExceptionally(AiServiceException(err.optString("code", "error"), err.optString("message", "Request failed")))
        }
    }

    private suspend fun handleFrame(frame: JSONObject) {
        when (frame.optString("type")) {
            "event" -> handleEvent(frame)
            "req" -> handleServiceRequest(frame)
            else -> log("ignoring frame type ${frame.optString("type")}")
        }
    }

    private suspend fun handleEvent(frame: JSONObject) {
        val event = AiProtocol.parseEvent(frame) ?: return
        log("← ${frame.optString("event")} seq=${event.seq}")
        if (event.seq > lastSeq) {
            onEvent?.invoke(event)
            lastSeq = event.seq
        }
        // Ack duplicates too, so the service can drop them from its queue.
        socket?.send(AiProtocol.ackEvent(event.seq))
    }

    private suspend fun handleServiceRequest(frame: JSONObject) {
        val id = frame.optString("id")
        val method = frame.optString("method")
        val handler = onServiceRequest
        val reply = if (handler == null) {
            AiProtocol.errorResponse(id, "unknown_method", method)
        } else {
            runCatching { handler(method, frame.optJSONObject("params") ?: JSONObject()) }.fold(
                onSuccess = { AiProtocol.okResponse(id, it) },
                onFailure = { e ->
                    val code = (e as? AiServiceException)?.code ?: "internal"
                    AiProtocol.errorResponse(id, code, e.message ?: "error")
                }
            )
        }
        socket?.send(reply)
    }

    private fun failPending(reason: String) {
        pending.values.forEach { it.completeExceptionally(AiServiceException("offline", reason)) }
        pending.clear()
    }

    private fun log(msg: String) = Log.i(TAG, msg)

    companion object {
        const val TAG = "OpenMemoAiLink"
    }
}
