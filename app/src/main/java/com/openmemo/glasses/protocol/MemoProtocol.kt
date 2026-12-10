package com.openmemo.glasses.protocol

import org.json.JSONArray
import org.json.JSONObject

/**
 * Complete MemoMind One protocol command builders mapped directly from the official MemoMind app.
 * Every serviceId / commandId / TLV type matches the glasses firmware wire spec.
 */
object MemoProtocol {

    // Service IDs
    const val SVC_STORAGE = 0x0E // stored recordings and calls (docs/OFFLINE_AND_CALLS.md)
    const val SVC_SYSTEM = 0x01
    const val SVC_DASHBOARD = 0x02
    const val SVC_TRANSLATE = 0x03
    const val SVC_TELEPROMPTER = 0x04
    const val SVC_NOTIFICATION = 0x05
    const val SVC_NAVIGATION = 0x06
    const val SVC_HEAD_ANGLE = 0x0A
    const val SVC_VOICE_AI = 0x0C
    const val SVC_ADVISER = 0x0D
    const val SVC_CALL_RECORD = 0x0E
    const val SVC_TERMINAL = 0x11
    const val SVC_RECORD_CH = 0x12

    // --- System / Device (SVC_SYSTEM = 0x01) ---

    /** Main-channel probe sent immediately on SPP connect (0x01 / 0x01). */
    fun mainChannelProbe() = DataPackage(SVC_SYSTEM, 0x01, emptyList())

    /** Device info (model and firmware). Device status is a separate STRING-wrapped JSON reply. */
    fun queryDeviceInfo() = DataPackage(SVC_SYSTEM, 0x02, emptyList())
    fun queryDeviceStatus() = DataPackage(SVC_SYSTEM, 0x06, emptyList())

    /** Keepalive heartbeat (0x01 / 0x7B). */
    fun heartbeat() = DataPackage(SVC_SYSTEM, 0x7B, emptyList())

    // --- Long recording ("Memo Memory"), docs/LONG_RECORDING.md; audio streams on bluetooth/RecordChannel ---

    /** Long recording on/off (0x01 / 0x32, Int8). **verified**: ACK, then the 0x01/0x3C status event. */
    fun setLongRecording(on: Boolean) = DataPackage(SVC_SYSTEM, 0x32, listOf(TlvField.int8(if (on) 1 else 0)))

    /** Enables the long-recording heartbeat notification (0x01 / 0x7B, Int8 1), sent before recording. **ACK verified** */
    fun longRecordingHeartbeat() = DataPackage(SVC_SYSTEM, 0x7B, listOf(TlvField.int8(1)))

    /**
     * Start downloading the stored recording the glasses announced with 0x0E/0x30 (0x0E/0x31 [Int8 1, Int8 1]).
     * The audio arrives on RecordChannel.STORED_RECORDINGS; 0x0E/0x32 [0] ends it and frees the glasses' space.
     * **verified** (docs/OFFLINE_AND_CALLS.md).
     */
    fun startStoredRecordingDownload() = DataPackage(SVC_STORAGE, 0x31, listOf(TlvField.int8(1), TlvField.int8(1)))

    /** The official app sends this when a call starts, before it records the call audio (0x0E/0x13, no fields). */
    fun startCallAudio() = DataPackage(SVC_STORAGE, 0x13, emptyList())

    /** Stops call audio (0x0E/0x0D [Int8 0]), as the official app does when the call ends. */
    fun stopCallAudio() = DataPackage(SVC_STORAGE, 0x0D, listOf(TlvField.int8(0)))

    /** Reply to the glasses' Memo Memory switch request (0x01/0x44): 0x01 / 0x45 Int8, 0 = done, 1 = failed. */
    fun memoMemoryResult(ok: Boolean) = DataPackage(SVC_SYSTEM, 0x45, listOf(TlvField.int8(if (ok) 0 else 1)))

    /** Restart glasses (0x01 / 0x04). */
    fun restartDevice() = DataPackage(SVC_SYSTEM, 0x04, emptyList())

    /** Head-up wake: screen turns on when you raise your head (0x01 / 0x33, docs/GLASSES_COMMANDS.md). */
    fun setHeadUpWake(enabled: Boolean) = DataPackage(
        SVC_SYSTEM, 0x33, listOf(TlvField.int8(if (enabled) 1 else 0))
    )

    // Device-level display settings (docs/GLASSES_COMMANDS.md "Device display settings"). The glasses apply each
    // value immediately (that is the live preview) and echo it back in their status JSON.

    /** Screen brightness 1..10 (0x01 / 0x0E). */
    fun setDeviceBrightness(level: Int) = DataPackage(SVC_SYSTEM, 0x0E, listOf(TlvField.int8(level.coerceIn(1, 10))))

    /** Auto brightness on/off (0x01 / 0x0F). */
    fun setAutoBrightness(enabled: Boolean) = DataPackage(SVC_SYSTEM, 0x0F, listOf(TlvField.int8(if (enabled) 1 else 0)))

    /** Image height 0..8 (0x01 / 0x0A). */
    fun setScreenHeight(level: Int) = DataPackage(SVC_SYSTEM, 0x0A, listOf(TlvField.int8(level.coerceIn(0, 8))))

    /** Virtual image distance 0..8 = 1.0 m .. 5.0 m in 0.5 m steps (0x01 / 0x0B). */
    fun setScreenDistance(level: Int) = DataPackage(SVC_SYSTEM, 0x0B, listOf(TlvField.int8(level.coerceIn(0, 8))))

    /** Seconds the screen stays on, 5..20 (0x01 / 0x16). */
    fun setScreenOnTime(seconds: Int) = DataPackage(SVC_SYSTEM, 0x16, listOf(TlvField.int8(seconds.coerceIn(5, 20))))

    /** Wear detection enable/disable (0x01 / 0x10, docs/GLASSES_COMMANDS.md). */
    fun setWearDetection(enabled: Boolean) = DataPackage(
        SVC_SYSTEM, 0x10, listOf(TlvField.int8(if (enabled) 1 else 0))
    )

    /** On-glasses hotword / KWS wake-up enable/disable (0x01 / 0x38). */
    fun setKwsWakeupEnabled(enabled: Boolean) = DataPackage(
        SVC_SYSTEM, 0x38, listOf(TlvField.int8(if (enabled) 1 else 0))
    )

    /** Recording indicator LED (0x01 / 0x1B). */
    fun setRecordingIndicatorLight(enabled: Boolean) = DataPackage(
        SVC_SYSTEM, 0x1B, listOf(TlvField.int8(if (enabled) 1 else 0))
    )

    /** Audio mute toggle (0x01 / 0x76). */
    fun setAudioMute(muted: Boolean) = DataPackage(
        SVC_SYSTEM, 0x76, listOf(TlvField.int8(if (muted) 1 else 0))
    )

    /** Auto volume toggle (0x01 / 0x25). */
    fun setAutoVolume(enabled: Boolean) = DataPackage(
        SVC_SYSTEM, 0x25, listOf(TlvField.int8(if (enabled) 1 else 0))
    )

    /** Equalizer mode switch (0x01 / 0x23). */
    fun switchEqualizerMode(mode: Int) = DataPackage(
        SVC_SYSTEM, 0x23, listOf(TlvField.int8(mode))
    )

    /**
     * Glasses shortcuts panel: the 3 slot shortcut ids [left, middle, right] (0x01 / 0x37, JSON array).
     * Picking a slot on the glasses sends `0x01 / 0x34` with that id back to the phone.
     */
    fun setShortcutsPanel(left: Int, middle: Int, right: Int) = DataPackage(
        SVC_SYSTEM, 0x37, listOf(TlvField.json("[$left,$middle,$right]"))
    )

    /** Request a live glasses lens framebuffer screenshot (`0x01 / 0x65`, chunks return on `0x01 / 0x66`). */
    fun requestGlassesScreenshot() = DataPackage(SVC_SYSTEM, 0x65, emptyList())

    /** Morning memo master switch (0x01 / 0x69). */
    fun setMorningMemoEnabled(enabled: Boolean) = DataPackage(
        SVC_SYSTEM, 0x69, listOf(TlvField.int8(if (enabled) 1 else 0))
    )

    /** Media dynamic dashboard toggle (0x01 / 0x84). */
    fun setMediaDynamicDashboard(enabled: Boolean) = DataPackage(
        SVC_SYSTEM, 0x84, listOf(TlvField.int8(if (enabled) 1 else 0))
    )

    /** Long recording preset duration in minutes (0x01 / 0x3B) & toggle (0x01 / 0x88). */
    fun setLongRecordingPreset(minutes: Int) = DataPackage(
        SVC_SYSTEM, 0x3B, listOf(TlvField.int8(minutes))
    )

    fun toggleHardwareLongRecording() = DataPackage(SVC_SYSTEM, 0x88, emptyList())

    /** Pomodoro timer command (0x01 / 0x48). */
    fun pomodoroStart(sessionId: Int, workSeconds: Int, restSeconds: Int): DataPackage {
        val json = JSONObject().apply {
            put("op", "start")
            put("sid", sessionId)
            put("work_s", workSeconds)
            put("rest_s", restSeconds)
        }
        return DataPackage(SVC_SYSTEM, 0x48, listOf(TlvField.json(json.toString())))
    }

    fun pomodoroStop(sessionId: Int): DataPackage {
        val json = JSONObject().apply {
            put("op", "end")
            put("sid", sessionId)
        }
        return DataPackage(SVC_SYSTEM, 0x48, listOf(TlvField.json(json.toString())))
    }

    /**
     * Dynamic LVGL 1bpp glyph bitmap upload (0x01 / 0x11).
     * Allows native Hebrew (and any Unicode script!) rendering directly in glasses firmware.
     */
    fun uploadGlyphBitmaps(glyphs: List<GlyphUploadEntry>): DataPackage {
        val metaJson = glyphs.joinToString(prefix = "[", postfix = "]", separator = ",") { g ->
            "{\"unicode\":${g.unicode}, \"w\":${g.width}, \"h\":${g.height}, \"adv_w\":${g.advanceWidth}, \"ofs_x\":${g.offsetX}, \"ofs_y\":${g.offsetY}}"
        }
        val tlvs = mutableListOf<TlvField>()
        tlvs.add(TlvField.json(metaJson))
        for (g in glyphs) {
            tlvs.add(TlvField.bytes(g.bitmap1bpp))
        }
        return DataPackage(SVC_SYSTEM, 0x11, tlvs)
    }

    // --- Dashboard / Wake Screen (SVC_DASHBOARD = 0x02) ---

    /** Time style on wake screen: 1, 2, or 3 (0x02 / 0x01). */
    fun setDashboardTimeStyle(style: Int) = DataPackage(
        SVC_DASHBOARD, 0x01, listOf(TlvField.int8(style.coerceIn(1, 3)))
    )

    /** Select a built-in Home card independently of its place in the visible order (stock 1.0.4.83). */
    fun setDashboardCards(layout: DashboardLayout) = DataPackage(
        SVC_DASHBOARD, 0x07, listOf(
            TlvField.int8(layout.selected.id), TlvField.json("[]"), TlvField.json(JSONArray(layout.order.map { it.id }).toString())
        )
    )

    /** Display custom todo / wake menu items on glasses (0x02 / 0x0E: INT8(1) + JSON {"data":[...]}). */
    fun displayTodoList(items: List<Pair<Int, String>>): DataPackage {
        val arr = JSONArray()
        for ((id, text) in items.take(30)) {
            arr.put(JSONObject().apply {
                put("id", id.coerceAtLeast(1))
                put("text", text)
            })
        }
        val wrapper = JSONObject().put("data", arr)
        return DataPackage(
            SVC_DASHBOARD,
            0x0E,
            listOf(TlvField.int8(1), TlvField.json(wrapper.toString()))
        )
    }

    /**
     * Push Android Calendar events to glasses Dashboard C-area (`0x02 / 0x08`):
     *   TLV[0]: INT8 (10 = calendar events, 11 = calendar empty/upcoming flag)
     *   TLV[1]: JSON array of {"id": Int, "ti": title, "ts": startEpochSec, "c": "HH:mm-HH:mm | location"}
     */
    fun pushCalendarEvents(events: List<CalendarEventPayload>): DataPackage {
        val arr = JSONArray()
        for (ev in events.take(15)) {
            arr.put(JSONObject().apply {
                put("id", ev.id)
                put("ti", ev.title)
                put("ts", ev.startEpochSec)
                put("c", ev.subtitle)
            })
        }
        val slotType = if (events.isEmpty()) 11 else 10
        return DataPackage(
            SVC_DASHBOARD,
            0x08,
            listOf(TlvField.int8(slotType), TlvField.json(arr.toString()))
        )
    }

    // --- Live Display / Translate Text Stream (SVC_TRANSLATE = 0x03) ---

    /** Open live text/caption display mode on glasses (0x03 / 0x01). */
    fun openLiveTextDisplay(headerLabel: String = "OpenMemo") = DataPackage(
        SVC_TRANSLATE, 0x01, listOf(TlvField.string(headerLabel))
    )

    /** Close live text/caption display mode (0x03 / 0x02). */
    fun closeLiveTextDisplay() = DataPackage(SVC_TRANSLATE, 0x02, emptyList())

    /**
     * Push 2-line live text to glasses Simultaneous Translation mode (`0x03 / 0x01` open -> `0x03 / 0x04` text -> `0x03 / 0x02` close).
     * Verified live against MemoMind One firmware: 0x03/0x01 opens sim-tran (STATUS=0); 0x03/0x04 sends 2-element JSON array [topLine, bottomLine].
     */
    fun sendLiveTextLines(lines: List<String>): DataPackage {
        val top = lines.getOrElse(0) { "" }
        val bottom = lines.drop(1).joinToString(" ")
        val arr = JSONArray().apply {
            put(top)
            put(bottom)
        }
        return DataPackage(SVC_TRANSLATE, 0x04, listOf(TlvField.json(arr.toString())))
    }

    /** Voice-translate text commands (for `0x03 / 0x05` sessions): 0x07 interim / 0x08 final. */
    fun sendLiveTextInterim(topLine: String, bottomLine: String): DataPackage {
        val arr = JSONArray().apply {
            put(topLine)
            put(bottomLine)
        }
        return DataPackage(SVC_TRANSLATE, 0x04, listOf(TlvField.json(arr.toString())))
    }

    fun sendLiveSubLines(lines: List<String>): DataPackage = sendLiveTextLines(lines)

    /** Set display brightness (0..100), vertical pos (0..100), focal distance (0..100) (0x03 / 0x13). */
    fun setDisplaySettings(brightness: Int, position: Int, distance: Int): DataPackage {
        val json = JSONObject().apply {
            put("brt", brightness.coerceIn(0, 100))
            put("pos", position.coerceIn(0, 100))
            put("dist", distance.coerceIn(0, 100))
        }
        return DataPackage(SVC_TRANSLATE, 0x13, listOf(TlvField.json(json.toString())))
    }

    // --- Teleprompter (SVC_TELEPROMPTER = 0x04) ---

    /**
     * Start teleprompter session (0x04 / 0x01):
     *   zTa mode wire values (`pp.txt`): 1 = manual, 2 = auto, 3 = ai (NOT 0!)
     *   v2 payload (8 elements): [fontOpt(1..2), spaceOpt(1..3), mode(1..3), speedOpt(1..5), brightness, position, 1, 2]
     */
    fun teleprompterStart(
        fontSize: Int = 28,
        lineSpace: Int = 8,
        mode: Int = 1, // 1=manual, 2=auto-scroll, 3=ai/voice-follow
        scrollSpeed: Int = 50,
        brightness: Int = 80,
        position: Int = 50,
        distance: Int = 50,
        showTimer: Boolean = true
    ): DataPackage {
        val fontOpt = if (fontSize <= 2) fontSize.coerceIn(1, 2) else if (fontSize >= 26) 2 else 1
        val spaceOpt = if (lineSpace <= 3) lineSpace.coerceIn(1, 3) else if (lineSpace >= 10) 3 else 2
        val wireMode = if (mode <= 0) 1 else mode.coerceIn(1, 3)
        val speedOpt = ((scrollSpeed / 20) + 1).coerceIn(1, 5)
        val timerFlag = if (showTimer) 1 else 0
        val payload = "[$fontOpt, $spaceOpt, $wireMode, $speedOpt, ${brightness.coerceIn(0, 100)}, ${position.coerceIn(0, 100)}, $timerFlag, 2]"
        return DataPackage(SVC_TELEPROMPTER, 0x01, listOf(TlvField.json(payload)))
    }

    /** Send teleprompter script metadata + content lines (0x04 / 0x0C). */
    fun teleprompterLoadScript(title: String, lines: List<String>, startPage: Int = 0): DataPackage {
        val arr = JSONArray()
        lines.forEach { arr.put(it) }
        return DataPackage(
            SVC_TELEPROMPTER,
            0x0C,
            listOf(
                TlvField.string(title),
                TlvField.json(arr.toString()),
                TlvField.int8(startPage)
            )
        )
    }

    /**
     * Send current page text to teleprompter (0x04 / 0x05):
     *   TLV[0]: INT8 (1-indexed page number, e.g. 1)
     *   TLV[1]: JSON 1-element array `["line1\nline2\nline3\nline4"]`
     * Must be followed immediately by `teleprompterSyncProgress` (0x04 / 0x04) so the glasses render the page!
     */
    fun teleprompterSendPage(pageIndex: Int, lines: List<String>): DataPackage {
        val pageText = lines.joinToString("\n")
        val arrJson = JSONArray().put(pageText).toString().replace("\\/", "/")
        return DataPackage(
            SVC_TELEPROMPTER,
            0x05,
            listOf(TlvField.int8(pageIndex.coerceAtLeast(1)), TlvField.json(arrJson))
        )
    }

    /** Sync teleprompter scroll progress & active line (0x04 / 0x04). */
    fun teleprompterSyncProgress(pageIndex: Int, progressPercent: Int, lineStart: Int, lineEnd: Int): DataPackage {
        return DataPackage(
            SVC_TELEPROMPTER,
            0x04,
            listOf(
                TlvField.int8(pageIndex),
                TlvField.int8(progressPercent.coerceIn(0, 100)),
                TlvField.json("[$lineStart,$lineEnd]")
            )
        )
    }

    /** Teleprompter pause / resume (0x04 / 0x0A = pause, 0x04 / 0x0B = resume/play — verified on the glasses). */
    fun teleprompterPause() = DataPackage(SVC_TELEPROMPTER, 0x0A, emptyList())
    fun teleprompterResume() = DataPackage(SVC_TELEPROMPTER, 0x0B, emptyList())

    /** Teleprompter control commands: 0x07=font/speed setter, 0x08=pageTurn. */
    fun teleprompterSetPaused(paused: Boolean) = if (paused) teleprompterPause() else teleprompterResume()

    fun teleprompterPageTurn(delta: Int) = DataPackage(
        SVC_TELEPROMPTER, 0x08, listOf(TlvField.int8(if (delta >= 0) 1 else 0))
    )

    /** Close teleprompter session (0x04 / 0x02). */
    fun teleprompterStop() = DataPackage(SVC_TELEPROMPTER, 0x02, emptyList())

    fun teleprompterDisplaySettings(brightness: Int, position: Int, distance: Int): DataPackage {
        val json = JSONObject().apply {
            put("brt", brightness.coerceIn(0, 100))
            put("pos", position.coerceIn(0, 100))
            put("dist", distance.coerceIn(0, 100))
        }
        return DataPackage(SVC_TELEPROMPTER, 0x13, listOf(TlvField.json(json.toString())))
    }

    // --- Navigation (service 0x06, docs/GLASSES_COMMANDS.md "Navigation") ---


    /** Opens the glasses navigation screen. The layout constant is sent byte-for-byte like the official app. */
    fun naviStart() = DataPackage(SVC_NAVIGATION, 0x01, listOf(TlvField.json("[0,1,216,0,168,102,0,176,600,160,1]")))

    fun naviStop() = DataPackage(SVC_NAVIGATION, 0x02, emptyList())

    /** Navigation images (NaviBitmapEncoder format): overview 600x160 = cmd 3, small 168x102 = cmd 4. */
    fun naviOverviewImage(encoded: ByteArray) = DataPackage(SVC_NAVIGATION, 0x03, listOf(TlvField.bytes(encoded)))
    fun naviSmallImage(encoded: ByteArray) = DataPackage(SVC_NAVIGATION, 0x04, listOf(TlvField.bytes(encoded)))

    /**
     * Turn-by-turn update. [picId] = maneuver icon, distances like "350m"/"1.2km", [remainingTime] like "9min",
     * [road] = road name (the glasses print "Enter <road>"), [iconChanged] = maneuver differs from the last update.
     */
    fun naviState(
        picId: Int, distanceToNext: String, remainingPercent: Int, remainingDistance: String,
        remainingTime: String, road: String, iconChanged: Boolean, travelMode: Int = 3
    ): DataPackage {
        val json = JSONObject()
            .put("id", picId)
            .put("dtn", distanceToNext)
            .put("sch", remainingPercent)
            .put("rd", remainingDistance)
            .put("et", remainingTime)
            .put("rc", road)
            .put("ik", if (iconChanged) 1 else 0)
            .put("type", travelMode)
        return DataPackage(SVC_NAVIGATION, 0x06, listOf(TlvField.json(json.toString())))
    }

    // --- Notifications (SVC_NOTIFICATION = 0x05) ---

    /**
     * Exact MemoMind notification packet (0x05 / 0x01):
     *   TLV[0]: INT8 (1 = show, 0 = dismiss)
     *   TLV[1]: JSON {"id", "a": appName, "type": 1, "ts": unixSec, "c": content, "ti": title, "pkg_name": pkg, "nd": 0}
     */
    /** Seconds as the glasses expect them in a notification: local wall-clock time. */
    fun localSeconds(nowMs: Long = System.currentTimeMillis()): Long =
        (nowMs + java.util.TimeZone.getDefault().getOffset(nowMs)) / 1000L

    fun sendNotification(
        id: Int,
        appName: String,
        title: String,
        content: String,
        packageName: String,
        // MemoMind's published protocol (GlassSDK/docs/DEVICE_BUSINESS_PROTOCOL.md): type 0 = App notification,
        // 1 = "simulated" (a preview: it pops up but is not kept in the Notifications card), 2 = schedule.
        type: Int = 0,
        // "Wall-clock seconds adjusted by the zone offset", not UTC.
        timestampSeconds: Long = localSeconds(),
        action: Int = 1 // the first INT8 is the style: 1 detailed, 2 compact
    ): DataPackage {
        val json = JSONObject().apply {
            put("id", id)
            put("a", appName)
            put("type", type)
            put("ts", timestampSeconds)
            put("c", content)
            put("ti", title)
            put("pkg_name", packageName)
            put("nd", 0) // not in the published protocol; the official app sends it
        }
        return DataPackage(
            SVC_NOTIFICATION,
            0x01,
            listOf(TlvField.int8(action), TlvField.json(json.toString()))
        )
    }

    /**
     * Fills the Notifications card of the glasses' panel (0x02 / 0x08, card 2) with [entries], newest first.
     * EXPERIMENTAL: the same command with "[]" is known to empty that card, and the other cards (calendar 10,
     * news 6) are filled this way; the fields a notification entry needs are a guess (pop-up fields + calendar fields).
     */
    fun setNotificationCard(entries: List<JSONObject>): DataPackage {
        val arr = JSONArray()
        entries.take(8).forEach { arr.put(it) }
        return DataPackage(SVC_DASHBOARD, 0x08, listOf(TlvField.int8(2), TlvField.json(arr.toString())))
    }

    /** Ways to try to get an entry into the glasses' Notifications card (Settings → Advanced); nobody knows yet which one works. */
    val NOTIFICATION_TESTS = listOf("A", "B", "C", "D", "E", "F", "G")

    fun notificationTest(letter: String): DataPackage {
        val now = System.currentTimeMillis() / 1000L
        val id = 9000 + letter[0].code
        fun popup(type: Int, nd: Int, action: Int) = DataPackage(
            SVC_NOTIFICATION, 0x01,
            listOf(
                TlvField.int8(action),
                TlvField.json(
                    JSONObject().put("id", id).put("a", "Test").put("type", type).put("ts", now)
                        .put("c", "Variant $letter").put("ti", "Test $letter").put("pkg_name", "com.openmemo.glasses").put("nd", nd).toString()
                )
            )
        )
        val entry = JSONObject().put("id", id).put("ti", "Test $letter").put("ts", now).put("c", "Variant $letter")
        return when (letter) {
            "B" -> popup(type = 1, nd = 1, action = 1)
            "C" -> popup(type = 0, nd = 0, action = 1)
            "D" -> popup(type = 2, nd = 0, action = 1)
            "G" -> popup(type = 1, nd = 0, action = 2)
            "E" -> DataPackage(SVC_DASHBOARD, 0x08, listOf(TlvField.int8(2), TlvField.json(JSONArray().put(entry).toString())))
            "F" -> DataPackage(
                SVC_DASHBOARD, 0x08,
                listOf(
                    TlvField.int8(2),
                    TlvField.json(JSONArray().put(entry.put("a", "Test").put("type", 1).put("pkg_name", "com.openmemo.glasses").put("nd", 0)).toString()),
                    TlvField.int8(1)
                )
            )
            else -> popup(type = 1, nd = 0, action = 1) // A: what OpenMemo sends today
        }
    }

    /** Clear all floating/dashboard notifications on glasses (0x02 / 0x08: INT8(2) + JSON "[]"). */
    fun clearAllNotifications() = DataPackage(
        SVC_DASHBOARD,
        0x08,
        listOf(TlvField.int8(2), TlvField.json("[]"))
    )

    /** Notification banner style (0x05 / 0x03) and scroll speed (0x05 / 0x04). */
    fun setNotificationStyle(style: Int) = DataPackage(SVC_NOTIFICATION, 0x03, listOf(TlvField.int8(style)))
    fun setNotificationSpeed(speed: Int) = DataPackage(SVC_NOTIFICATION, 0x04, listOf(TlvField.int8(speed)))

    // --- Voice AI / KWS (SVC_VOICE_AI = 0x0C) ---

    /** Open Voice AI overlay on glasses (0x0C / 0x21). */
    fun voiceAiOpen() = DataPackage(SVC_VOICE_AI, 0x21, emptyList())

    /** Close / dismiss glasses native Voice AI assistant UI cleanly (0x0C / 0x28). */
    fun voiceAiClose() = DataPackage(SVC_VOICE_AI, 0x28, emptyList())

    /**
     * Show user prompt inside native Voice AI UI (0x0C / 0x26):
     *   TLV[0]: INT32 (messageId), TLV[1]: STRING (userText)
     */
    fun voiceAiShowPrompt(userText: String, messageId: Int = 1) = DataPackage(
        SVC_VOICE_AI,
        0x26,
        listOf(TlvField.int32(messageId), TlvField.string(userText))
    )

    /**
     * Show AI answer inside native Voice AI UI (0x0C / 0x27):
     *   TLV[0]: INT32 (messageId), TLV[1]: INT8 (isFinal), TLV[2]: STRING (answerText)
     */
    fun voiceAiShowAnswer(answerText: String, isFinal: Boolean = true, messageId: Int = 1) = DataPackage(
        SVC_VOICE_AI,
        0x27,
        listOf(TlvField.int32(messageId), TlvField.int8(if (isFinal) 1 else 0), TlvField.string(answerText))
    )

    /** Update Voice AI state / dismiss error code (0x0C / 0x29 & 0x0C / 0x2B). */
    fun voiceAiState(state: Int, messageId: Int = 1) = DataPackage(
        SVC_VOICE_AI,
        0x29,
        listOf(TlvField.int32(messageId), TlvField.int8(state))
    )

    /** Show structured card/menu via Terminal Mode JSON (0x11 / 0x11, max 8192B). */
    fun showTerminalCard(
        id: String,
        header: String,
        question: String,
        options: List<Pair<String, String>> = emptyList()
    ): DataPackage {
        val opts = JSONArray()
        for ((label, desc) in options) {
            opts.put(JSONObject().apply {
                put("label", label)
                put("description", desc)
            })
        }
        val json = JSONObject().apply {
            put("id", id)
            put("header", header)
            put("question", question)
            put("options", opts)
        }
        return DataPackage(SVC_TERMINAL, 0x11, listOf(TlvField.json(json.toString())))
    }

    // --- Second device (service 0x09): the glasses can be connected to two hosts, e.g. a phone and a laptop for audio ---

    private const val SVC_MULTI_DEVICE = 0x09

    /** Allow a second device (audio) at the same time: 0x09/0x01 INT8 1/0. **verified (ACK)** */
    fun setSecondDeviceAllowed(allowed: Boolean) = DataPackage(SVC_MULTI_DEVICE, 0x01, listOf(TlvField.int8(if (allowed) 1 else 0)))

    /** Query: reply is INT8 1/0 (second device allowed). **verified** */
    fun querySecondDeviceAllowed() = DataPackage(SVC_MULTI_DEVICE, 0x02, emptyList())

    /** Query: reply is JSON [{"mac","n" (name),"sta" (1 = connected),"cod"}] of the devices the glasses know. **verified** */
    fun queryPairedDevices() = DataPackage(SVC_MULTI_DEVICE, 0x03, emptyList())

    /** Makes the glasses forget one device: 0x09/0x06 STRING mac. */
    fun forgetPairedDevice(mac: String) = DataPackage(SVC_MULTI_DEVICE, 0x06, listOf(TlvField.string(mac)))
}

data class GlyphUploadEntry(
    val unicode: Int,
    val width: Int,
    val height: Int,
    val advanceWidth: Int,
    val offsetX: Int,
    val offsetY: Int,
    val bitmap1bpp: ByteArray
)

data class CalendarEventPayload(
    val id: Int,
    val title: String,
    val startEpochSec: Long,
    val subtitle: String
)
