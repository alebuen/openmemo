package com.openmemo.plugins.news

import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.protocol.HebrewGlyphEngine
import com.openmemo.glasses.protocol.DataPackage
import com.openmemo.glasses.protocol.MemoProtocol
import com.openmemo.glasses.protocol.TlvField
import org.json.JSONArray
import org.json.JSONObject

/**
 * The dashboard news card, as the official app sends it: 0x02/0x08 with [INT8 6 (news), JSON items, INT8 1].
 * Items are {"c": headline, "id": positive int, "src": source, "t": time}; the official app sends at most 3.
 */
object NewsOnGlasses {
    const val MAX_ITEMS = 3

    /** [shape] prepares text for the lens (Hebrew glyph order). */
    fun json(items: List<NewsItem>, shape: (String) -> String = { it }): String = JSONArray(items.take(MAX_ITEMS).map { item ->
        JSONObject()
            .put("c", shape(item.title))
            .put("id", (item.link.ifEmpty { item.title }.hashCode() and 0x7FFFFFFF).coerceAtLeast(1))
            .put("src", shape(item.source))
            .put("t", item.publishedSec.toString())
    }).toString()

    fun packet(itemsJson: String) = DataPackage(
        MemoProtocol.SVC_DASHBOARD, 0x08,
        listOf(TlvField.int8(6), TlvField.json(itemsJson), TlvField.int8(1))
    )

    suspend fun send(app: OpenMemoApp, items: List<NewsItem>) {
        val rtl = app.settingsStore.settings.value.visualRtlOrder
        app.transport.ensureGlyphsForText(items.take(MAX_ITEMS).joinToString(" ") { it.title + " " + it.source })
        val itemsJson = json(items) { HebrewGlyphEngine.shapeForGlasses(it, rtl) }
        app.transport.sendAckTracked(packet(itemsJson), waitAck = true, timeoutMs = 3000L)
    }
}
