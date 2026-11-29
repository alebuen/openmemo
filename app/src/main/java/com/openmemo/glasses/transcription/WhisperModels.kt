package com.openmemo.glasses.transcription

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** A Whisper model in whisper.cpp (ggml) format. */
data class WhisperModel(val id: String, val name: String, val url: String, val sizeMb: Int, val note: String, val custom: Boolean = false)

/** Models that can be downloaded in the app. Sizes are the download size. */
object WhisperCatalog {
    private const val GGML = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main"
    val BUILT_IN = listOf(
        WhisperModel("base", "Whisper base", "$GGML/ggml-base-q5_1.bin", 60, "Fastest. Fine for English, weak for Hebrew."),
        WhisperModel("small", "Whisper small", "$GGML/ggml-small-q5_1.bin", 190, "Good English, fair Hebrew."),
        WhisperModel("turbo", "Whisper large-v3-turbo", "$GGML/ggml-large-v3-turbo-q5_0.bin", 574, "Very good Hebrew and English. Slower."),
        WhisperModel(
            "ivrit-turbo", "ivrit.ai Hebrew (large-v3-turbo)",
            "https://huggingface.co/ivrit-ai/whisper-large-v3-turbo-ggml/resolve/main/ggml-model.bin", 1625,
            "Best Hebrew, tuned by ivrit.ai. Largest and slowest."
        )
    )
}

sealed class ModelState {
    object Missing : ModelState()
    data class Downloading(val percent: Int) : ModelState()
    object Ready : ModelState()
    data class Failed(val message: String) : ModelState()
}

/** Downloads, lists and deletes Whisper models; users can add their own by URL. */
class WhisperModels(private val context: Context) {
    private val dir = File(context.filesDir, "models/whisper").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("whisper_models", Context.MODE_PRIVATE)
    private val http = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloads = mutableMapOf<String, Job>()

    private val _models = MutableStateFlow(WhisperCatalog.BUILT_IN + loadCustom())
    val models: StateFlow<List<WhisperModel>> = _models.asStateFlow()

    private val _states = MutableStateFlow(_models.value.associate { it.id to stateOnDisk(it) })
    val states: StateFlow<Map<String, ModelState>> = _states.asStateFlow()

    fun file(model: WhisperModel) = File(dir, "${model.id}.bin")
    fun find(id: String) = _models.value.firstOrNull { it.id == id }
    fun isReady(id: String) = find(id)?.let { file(it).exists() } == true

    fun download(model: WhisperModel) {
        if (downloads[model.id]?.isActive == true) return
        downloads[model.id] = scope.launch {
            val part = File(dir, "${model.id}.part")
            runCatching {
                http.newCall(Request.Builder().url(model.url).build()).execute().use { res ->
                    check(res.isSuccessful) { "HTTP ${res.code}" }
                    val body = res.body!!
                    val total = body.contentLength()
                    var done = 0L
                    var lastPercent = -1
                    part.outputStream().use { out ->
                        body.byteStream().use { input ->
                            val buf = ByteArray(1 shl 16)
                            while (isActive) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                val percent = if (total > 0) (done * 100 / total).toInt() else 0
                                if (percent != lastPercent) { lastPercent = percent; setState(model.id, ModelState.Downloading(percent)) }
                            }
                        }
                    }
                    check(isActive) { "Cancelled" }
                    check(total <= 0 || done == total) { "Download incomplete" }
                }
                part.renameTo(file(model))
            }.onSuccess { setState(model.id, ModelState.Ready) }
                .onFailure { e ->
                    part.delete()
                    Log.w(TAG, "download ${model.id} failed: ${e.message}")
                    setState(model.id, if (e.message == "Cancelled") ModelState.Missing else ModelState.Failed(e.message ?: "Download failed"))
                }
        }
    }

    fun cancel(model: WhisperModel) {
        downloads[model.id]?.cancel()
        setState(model.id, ModelState.Missing)
    }

    fun delete(model: WhisperModel) {
        file(model).delete()
        setState(model.id, ModelState.Missing)
    }

    fun addCustom(name: String, url: String) {
        val model = WhisperModel("custom-${System.currentTimeMillis()}", name.ifBlank { url.substringAfterLast('/') }, url.trim(), 0, "Added by you", custom = true)
        saveCustom(loadCustom() + model)
        _models.value = WhisperCatalog.BUILT_IN + loadCustom()
        setState(model.id, ModelState.Missing)
    }

    fun removeCustom(model: WhisperModel) {
        delete(model)
        saveCustom(loadCustom().filterNot { it.id == model.id })
        _models.value = WhisperCatalog.BUILT_IN + loadCustom()
    }

    private fun setState(id: String, state: ModelState) {
        _states.value = _states.value + (id to state)
    }

    private fun stateOnDisk(model: WhisperModel) = if (file(model).exists()) ModelState.Ready else ModelState.Missing

    private fun loadCustom(): List<WhisperModel> = JSONArray(prefs.getString("custom", "[]")).let { arr ->
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            WhisperModel(o.getString("id"), o.getString("name"), o.getString("url"), 0, "Added by you", custom = true)
        }
    }

    private fun saveCustom(models: List<WhisperModel>) = prefs.edit().putString(
        "custom", JSONArray(models.map { JSONObject().put("id", it.id).put("name", it.name).put("url", it.url) }).toString()
    ).apply()

    private companion object {
        const val TAG = "OpenMemoModels"
    }
}
