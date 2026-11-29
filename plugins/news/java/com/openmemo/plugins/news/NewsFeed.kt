package com.openmemo.plugins.news

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class NewsState(
    val enabledIds: Set<String>,
    val customSources: List<NewsSource>,
    val headlines: List<NewsItem> = emptyList(),
    val status: String = ""
) {
    val allSources get() = NewsSources.BUILT_IN + customSources
    val enabledSources get() = allSources.filter { it.id in enabledIds }
}

/** The chosen news sources (saved on the phone) and the latest headlines fetched from them. */
class NewsFeed(context: Context) {
    private val prefs = context.getSharedPreferences("plugin_news", Context.MODE_PRIVATE)
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(load())
    val state: StateFlow<NewsState> = _state.asStateFlow()

    fun setEnabled(id: String, on: Boolean) = save(_state.value.copy(enabledIds = if (on) _state.value.enabledIds + id else _state.value.enabledIds - id))

    fun addCustom(name: String, url: String) {
        val source = NewsSource("custom-${System.currentTimeMillis()}", name.ifBlank { url }, url.trim(), NewsCategory.CUSTOM)
        save(_state.value.copy(customSources = _state.value.customSources + source, enabledIds = _state.value.enabledIds + source.id))
    }

    fun removeCustom(id: String) = save(_state.value.copy(
        customSources = _state.value.customSources.filterNot { it.id == id }, enabledIds = _state.value.enabledIds - id
    ))

    /** Downloads every enabled feed and keeps a mix of the newest headlines. */
    suspend fun refresh(): List<NewsItem> {
        val sources = _state.value.enabledSources
        val results = sources.map { s -> scope.async { s to runCatching { fetch(s) } } }.awaitAll()
        val failed = results.filter { it.second.isFailure }.map { it.first.name }
        results.filter { it.second.isFailure }.forEach { (s, r) -> Log.w(TAG, "${s.name}: ${r.exceptionOrNull()?.message}") }
        val headlines = mix(results.mapNotNull { it.second.getOrNull() }, MAX_HEADLINES)
        _state.value = _state.value.copy(
            headlines = headlines,
            status = "${headlines.size} headlines from ${sources.size - failed.size} sources" +
                if (failed.isEmpty()) "" else " (failed: ${failed.joinToString()})"
        )
        return headlines
    }

    private fun fetch(source: NewsSource): List<NewsItem> {
        val request = Request.Builder().url(source.url).header("User-Agent", "Mozilla/5.0 (Android) OpenMemo").build()
        http.newCall(request).execute().use { res ->
            check(res.isSuccessful) { "HTTP ${res.code}" }
            return RssParser.parse(res.body!!.byteStream(), source.name)
        }
    }

    private fun load(): NewsState {
        val enabled = prefs.getStringSet("enabled", null) ?: NewsSources.BUILT_IN.filter { it.enabledByDefault }.map { it.id }.toSet()
        val custom = JSONArray(prefs.getString("custom", "[]")).let { arr ->
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                NewsSource(o.getString("id"), o.getString("name"), o.getString("url"), NewsCategory.CUSTOM)
            }
        }
        return NewsState(enabled, custom)
    }

    private fun save(next: NewsState) {
        _state.value = next
        val custom = JSONArray(next.customSources.map { JSONObject().put("id", it.id).put("name", it.name).put("url", it.url) })
        prefs.edit().putStringSet("enabled", next.enabledIds).putString("custom", custom.toString()).apply()
    }

    companion object {
        private const val TAG = "OpenMemoNews"
        const val MAX_HEADLINES = 15

        /** Newest first, taking turns between sources so one busy feed doesn't fill the dashboard. */
        fun mix(perSource: List<List<NewsItem>>, max: Int): List<NewsItem> {
            val queues = perSource.map { items -> items.sortedByDescending { it.publishedSec }.toMutableList() }
            val out = mutableListOf<NewsItem>()
            while (out.size < max && queues.any { it.isNotEmpty() }) {
                queues.filter { it.isNotEmpty() }.map { it.removeAt(0) }.sortedByDescending { it.publishedSec }
                    .forEach { if (out.size < max) out += it }
            }
            return out
        }
    }
}
