package com.openmemo.glasses.miniapps

import android.content.Context
import android.webkit.JavascriptInterface
import com.openmemo.glasses.bluetooth.GlassesTransport
import com.openmemo.glasses.protocol.DataPackage
import com.openmemo.glasses.protocol.MemoProtocol
import com.openmemo.glasses.protocol.TlvField
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persists Custom Mini-Apps (JSON pages, HTTP live feeds, and HTML/JS WebView apps).
 */
class MiniAppRepository(context: Context) {
    private val prefs = context.getSharedPreferences("openmemo_miniapps_v1", Context.MODE_PRIVATE)

    private val _miniApps = MutableStateFlow(loadMiniApps())
    val miniApps: StateFlow<List<CustomMiniApp>> = _miniApps.asStateFlow()

    fun saveMiniApps(list: List<CustomMiniApp>) {
        _miniApps.value = list
        val arr = JSONArray()
        list.forEach { m ->
            arr.put(JSONObject().apply {
                put("id", m.id)
                put("name", m.name)
                put("desc", m.description)
                put("kind", m.kind)
                put("payload", m.payload)
            })
        }
        prefs.edit().putString("custom_miniapps_json", arr.toString()).apply()
    }

    private fun loadMiniApps(): List<CustomMiniApp> {
        val raw = prefs.getString("custom_miniapps_json", null)
        if (raw != null) {
            runCatching {
                val arr = JSONArray(raw)
                return List(arr.length()) { i ->
                    val o = arr.getJSONObject(i)
                    CustomMiniApp(
                        id = o.getString("id"),
                        name = o.getString("name"),
                        description = o.optString("desc"),
                        kind = o.optString("kind", "html_js"),
                        payload = o.getString("payload")
                    )
                }
            }
        }
        return listOf(
            CustomMiniApp(
                id = "app_metronome_html",
                name = "HTML/JS Glasses Metronome & Cue",
                description = "Example HTML/JS mini-app calling window.MemoGlasses.showText()",
                kind = "html_js",
                payload = """
                    <!DOCTYPE html>
                    <html>
                    <body style="background:#0d1117;color:#00e676;font-family:sans-serif;padding:16px;">
                      <h3>Guitar Cue Pad</h3>
                      <p>Tap any cue to flash it live on your glasses:</p>
                      <button style="padding:14px;width:100%;margin:6px 0;font-size:18px;" onclick="MemoGlasses.showText('INTRO: Am - G - F - E', 'Guitar')">Intro: Am G F E</button>
                      <button style="padding:14px;width:100%;margin:6px 0;font-size:18px;" onclick="MemoGlasses.showText('CHORUS: C - G - Am - F', 'Guitar')">Chorus: C G Am F</button>
                      <button style="padding:14px;width:100%;margin:6px 0;font-size:18px;" onclick="MemoGlasses.showText('פזמון: עברית חיה על העדשה!', 'גיטרה')">Hebrew Cue</button>
                    </body>
                    </html>
                """.trimIndent()
            ),
            CustomMiniApp(
                id = "app_checklist_pages",
                name = "Quick Stage Checklist",
                description = "Multi-page JSON/text mini-app pushed to glasses",
                kind = "json_pages",
                payload = "1. Tune Guitar (EADGBE)\n2. Check Capo & Pick\n---\n3. Connect Glasses SPP\n4. Set Brightness 80%\n---\n5. Enjoy the Gig!"
            )
        )
    }
}

/**
 * JavaScript Bridge exposed as `window.MemoGlasses` inside any HTML/JS Mini-App WebView.
 * Lets users drop in ANY web app (like a guitar player, dashboard, or custom HUD) and talk directly to the glasses!
 */
class WebMiniAppBridge(
    private val transport: GlassesTransport
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @JavascriptInterface
    fun showText(text: String, title: String) {
        scope.launch { transport.showTextOnGlasses(text, title, useNotificationChannel = false) }
    }

    @JavascriptInterface
    fun sendNotification(title: String, body: String) {
        scope.launch { transport.showTextOnGlasses(body, title, useNotificationChannel = true) }
    }

    @JavascriptInterface
    fun setTeleprompterPage(pageIndex: Int, linesJsonArray: String) {
        scope.launch {
            val arr = runCatching { JSONArray(linesJsonArray) }.getOrNull() ?: return@launch
            val lines = List(arr.length()) { arr.getString(it) }
            transport.ensureGlyphsForText(lines.joinToString("\n"))
            transport.sendAckTracked(MemoProtocol.teleprompterSendPage(pageIndex, lines), waitAck = false)
        }
    }

    @JavascriptInterface
    fun sendRawJsonPacket(serviceId: Int, commandId: Int, jsonPayload: String) {
        scope.launch {
            transport.sendAckTracked(
                DataPackage(serviceId, commandId, listOf(TlvField.json(jsonPayload))),
                waitAck = false
            )
        }
    }
}
