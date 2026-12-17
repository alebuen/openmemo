package com.openmemo.glasses.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.openmemo.glasses.protocol.DashboardLayout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Glasses shortcut ids (`Ond` enum in the official app, docs/GLASSES_COMMANDS.md). Used for the 3 panel
 * slots (0x01/0x37) and in the "shortcut picked" event from the glasses (0x01/0x34).
 * Only the ones OpenMemo acts on are listed.
 */
enum class GlassesShortcut(val id: Int, val label: String) {
    ASK_AI(0, "Ask AI"),
    RECORD_MEETING(1, "Record meeting"),
    PLAY_PAUSE(4, "Play / pause"),
    PREVIOUS(5, "Previous track"),
    NEXT(6, "Next track"),
    VOLUME_UP(7, "Volume up"),
    VOLUME_DOWN(8, "Volume down"),
    MUTE(9, "Mute"),
    BRIGHTNESS_UP(12, "Brightness up"),
    BRIGHTNESS_DOWN(13, "Brightness down");

    companion object {
        fun byId(id: Int) = entries.firstOrNull { it.id == id }
        fun slotLabel(id: Int) = byId(id)?.label ?: when (id) {
            2 -> "Teleprompter"
            3 -> "Translate"
            else -> "Glasses action $id"
        }
    }
}

/** Who turns what you say into text. PHONE is Android's free recognizer; the others get the glasses-mic audio. */
enum class SpeechProvider(val label: String) {
    PHONE("Phone (free, phone mic)"),
    ON_DEVICE("Phone on-device (free, offline)"),
    OPENAI("OpenAI"),
    ELEVENLABS("ElevenLabs"),
    GEMINI("Gemini (Spanish + English)"),
    CUSTOM("Custom (OpenAI-compatible)")
}

/** How a recognized sentence becomes a command (next song, record meeting…) instead of an AI question. */
enum class CommandMatcher(val label: String) {
    KEYWORDS("Exact phrases"),
    GEMMA("EmbeddingGemma on the phone")
}

/** Who answers a spoken question: Claude or Gemini straight from the phone, or the user's own AI service. */
enum class AiBrain(val label: String) {
    CLAUDE("Claude (in the app)"),
    GEMINI("Gemini (in the app)"),
    SERVICE("My AI service (WebSocket)")
}

object AppSettingsDefaults {
    const val DEVICE_NAME = "MemoMind One"
}

/** Who turns recordings into text: nobody, a Whisper model on the phone, or a cloud/server provider. */
enum class TranscriptionEngine(val label: String) {
    OFF("Off"),
    PHONE("On the phone (Whisper)"),
    CLOUD("Cloud or server")
}

/** What OpenMemo does when you long-press the glasses temple button (RX 0x0C/0x20). */
enum class LongPressAction(val label: String) {
    ASK_AI("Ask AI (say \"record meeting\" to record)"),
    TOGGLE_MEETING("Start / stop meeting recording"),
    PHONE_ASSISTANT("Phone assistant (Gemini): controls the phone"),
    DISMISS_NATIVE_UI("Dismiss native assistant"),
    NEXT_PAGE("Next page (Prompter)")
}

/** Bottom-bar tabs. HOME is always shown; Settings is reached from Home. */
enum class AppTab(val label: String) {
    HOME("Home"),
    DAY("My day"),
    AI("AI"),
    RECORD("Record"),
    PROMPTER("Prompter"),
    APPS("Apps"),
    NOTIFICATIONS("Notifications")
}

data class TeleprompterScript(
    val id: String,
    val title: String,
    val content: String
)

data class AppSettings(
    // Device & Connection
    val lastDeviceAddress: String = "",
    val lastDeviceName: String = AppSettingsDefaults.DEVICE_NAME,
    val autoReconnect: Boolean = true,

    // Display & Hardware
    val brightness: Int = 80,
    val verticalPosition: Int = 50,
    val focalDistance: Int = 50,
    val headUpWake: Boolean = true,
    val wearDetection: Boolean = true,
    val kwsWakeup: Boolean = true,
    val recordingLed: Boolean = true,
    val audioMute: Boolean = false,
    val autoVolume: Boolean = true,
    val dashboardTimeStyle: Int = 1,
    val mediaDynamicDashboard: Boolean = true,
    val morningMemoEnabled: Boolean = false,

    // Draft only. The glasses do not report the active card and order in device status.
    val dashboardDraft: DashboardLayout = DashboardLayout(),
    val longPressAction: LongPressAction = LongPressAction.ASK_AI,

    // Calendar Sync (Android CalendarContract -> Glasses 0x02/0x08)
    val calendarSyncEnabled: Boolean = true,
    val calendarLookaheadHours: Int = 48,

    // Native Hebrew & RTL (MemoMind firmware LVGL already handles BiDi/RTL natively, so visual reversal defaults OFF)
    val autoUploadHebrewGlyphs: Boolean = true,
    val visualRtlOrder: Boolean = false,
    val glyphFontSizePx: Int = 24,

    // Notifications & Replies
    val notificationsEnabled: Boolean = true,
    val readFullMessage: Boolean = true,
    val autoPaginateLongMessages: Boolean = true,
    val notifCharsPerPage: Int = 120,
    val notifPageDelaySec: Int = 4,
    val notifAutoDismissSec: Int = 0, // 0 = notifications stay in the glasses' list
    val notifTempleVoiceReply: Boolean = false,
    val notifUseAllowlist: Boolean = false,
    val allowedPackages: Set<String> = emptySet(),
    val blockedPackages: Set<String> = setOf("android", "com.android.systemui", "com.openmemo.glasses"),
    val quickReplies: List<String> = listOf(
        "On my way!",
        "Call you soon",
        "In a meeting, text me",
        "Give me 5 mins",
        "OK",
        "Thanks!",
        "¡Voy para allá!",
        "Te marco en un momento",
        "Estoy en una junta, mándame mensaje",
        "Dame 5 minutos",
        "Va, gracias",
        "Sale"
    ),

    // Teleprompter
    val teleFontSize: Int = 28,
    val teleLineSpace: Int = 8,
    val teleCharsPerLine: Int = 28,
    val teleLinesPerPage: Int = 4,
    val teleWpm: Int = 130,
    val teleVolumeKeyTurn: Boolean = true,

    // Voice AI (Custom User Server)
    /** "auto" = Spanish and English together (the recognizer switches by itself where it can). */
    val aiLanguage: String = "auto",
    val speechProvider: SpeechProvider = SpeechProvider.PHONE,
    /** Base address of an OpenAI-compatible server, e.g. https://host:8448 (tools/whisper-server). */
    val speechCustomUrl: String = "",
    val commandMatcher: CommandMatcher = CommandMatcher.GEMMA,
    val disabledVoiceCommands: Set<com.openmemo.glasses.ai.VoiceCommand> = emptySet(),

    // All-Day Recording
    val recorderChunkMinutes: Int = 10,
    /** Past-call notes on the glasses' call screen: 0 = as text, 1 = as lines, 2 = off. */
    val callScreenMode: Int = 0,
    val recorderUseBluetoothMic: Boolean = true,

    // App layout
    val tabs: List<AppTab> = listOf(AppTab.HOME, AppTab.DAY, AppTab.AI, AppTab.RECORD, AppTab.PROMPTER, AppTab.APPS),
    val startTab: AppTab = AppTab.HOME,

    // Own AI service (docs/AI_SERVICE_PROTOCOL.md). The API key lives in SecretStore, not here.
    val aiServiceUrl: String = "",
    /** Claude or Gemini answer from the phone with the user's API key (SecretStore); SERVICE uses [aiServiceUrl]. */
    val aiBrain: AiBrain = AiBrain.CLAUDE,
    val claudeModel: String = "claude-haiku-5-5",
    val geminiModel: String = "gemini-3.8-flash",
    /** Read in-app AI answers aloud with the phone's text-to-speech (heard in the glasses). */
    val aiSpeakReplies: Boolean = true,
    /** Let the in-app AI see recent notifications (who wrote what) so it can summarize them and draft replies. */
    val aiSeesNotifications: Boolean = false,
    /** After each in-app AI answer, listen again without a button press; silence, a press or "gracias" ends it. */
    val aiConversation: Boolean = true,
    /** Summarize recorded phone calls and show what is pending with a person when they call. */
    val callNotes: Boolean = true,
    val aiPlayVoice: Boolean = true,
    val aiShowText: Boolean = true,
    val aiWorkingChime: Boolean = true,
    val aiAllowProactive: Boolean = true,

    // Recordings (meetings + all-day), uploaded to the user's storage via the AI service
    val allDayEnabled: Boolean = true,
    /** true = the glasses' own recording ("Memo Memory", Ogg Opus over the audio channel); false = phone mic. */
    val allDayUseGlassesMic: Boolean = true,
    val meetingUseGlassesMic: Boolean = true,
    val dailySummaryTime: String = "21:00",
    val uploadWifiOnly: Boolean = true,
    /** Off: recordings stay on the phone as raw audio and are never sent for transcription. */
    val uploadRecordings: Boolean = false,
    val transcriptionEngine: TranscriptionEngine = TranscriptionEngine.CLOUD,
    val transcriptionModelId: String = "turbo",
    /** OPENAI, ELEVENLABS or CUSTOM; keys and the custom address are shared with Speech to text. */
    val transcriptionCloud: SpeechProvider = SpeechProvider.GEMINI,
    /** With the phone engine, recordings longer than this go to [transcriptionCloud]; 0 = never. */
    val cloudForLongerThanMin: Int = 0,
    val transcriptionLanguage: String = "auto",
    val autoTranscribe: Boolean = true,

    // Device-level display (applied by the glasses to every screen)
    val deviceBrightness: Int = 7,
    val autoBrightness: Boolean = false,
    val screenHeight: Int = 4,
    val screenDistance: Int = 2,
    val screenOnTimeSec: Int = 10
)

class SettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("openmemo_settings_v1", Context.MODE_PRIVATE)

    init {
        // Older versions kept an AI API key in plain-text prefs; keys now live in SecretStore (encrypted).
        prefs.edit().remove("ai_key").remove("ai_url").remove("ai_whisper_url").apply()
    }

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _scripts = MutableStateFlow(loadScripts())
    val scripts: StateFlow<List<TeleprompterScript>> = _scripts.asStateFlow()

    @Synchronized
    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        if (next == _settings.value) return
        _settings.value = next
        saveSettings(next)
    }

    fun saveScripts(list: List<TeleprompterScript>) {
        _scripts.value = list
        val arr = JSONArray()
        list.forEach { s ->
            arr.put(JSONObject().apply {
                put("id", s.id)
                put("title", s.title)
                put("content", s.content)
            })
        }
        prefs.edit().putString("tele_scripts_json", arr.toString()).apply()
    }

    private fun loadSettings(): AppSettings {
        val d = AppSettings()
        val repliesRaw = prefs.getString("quick_replies_v2", null)
        val replies = if (repliesRaw != null) {
            runCatching {
                val a = JSONArray(repliesRaw)
                List(a.length()) { a.getString(it) }
            }.getOrDefault(d.quickReplies)
        } else d.quickReplies

        return AppSettings(
            lastDeviceAddress = prefs.getString("last_dev_addr", d.lastDeviceAddress) ?: d.lastDeviceAddress,
            lastDeviceName = prefs.getString("last_dev_name", d.lastDeviceName) ?: d.lastDeviceName,
            autoReconnect = prefs.getBoolean("auto_reconnect", d.autoReconnect),
            brightness = prefs.getInt("brightness", d.brightness),
            verticalPosition = prefs.getInt("vertical_pos", d.verticalPosition),
            focalDistance = prefs.getInt("focal_dist", d.focalDistance),
            headUpWake = prefs.getBoolean("head_up_wake", d.headUpWake),
            wearDetection = prefs.getBoolean("wear_detection", d.wearDetection),
            kwsWakeup = prefs.getBoolean("kws_wakeup", d.kwsWakeup),
            recordingLed = prefs.getBoolean("recording_led", d.recordingLed),
            audioMute = prefs.getBoolean("audio_mute", d.audioMute),
            autoVolume = prefs.getBoolean("auto_volume", d.autoVolume),
            dashboardTimeStyle = prefs.getInt("dash_time_style", d.dashboardTimeStyle),
            mediaDynamicDashboard = prefs.getBoolean("media_dyn_dash", d.mediaDynamicDashboard),
            morningMemoEnabled = prefs.getBoolean("morning_memo", d.morningMemoEnabled),
            dashboardDraft = prefs.getString("dashboard_draft_v1", null)?.let { raw ->
                runCatching { DashboardLayout.fromJson(raw) }
                    .onFailure { Log.w("OpenMemoSettings", "Discarding invalid dashboard draft", it) }.getOrNull()
            } ?: d.dashboardDraft,
            longPressAction = runCatching {
                LongPressAction.valueOf(prefs.getString("long_press_action", d.longPressAction.name) ?: d.longPressAction.name)
            }.getOrDefault(d.longPressAction),
            calendarSyncEnabled = prefs.getBoolean("cal_sync_enabled", d.calendarSyncEnabled),
            calendarLookaheadHours = prefs.getInt("cal_lookahead_hrs", d.calendarLookaheadHours),
            autoUploadHebrewGlyphs = prefs.getBoolean("auto_upload_hebrew", d.autoUploadHebrewGlyphs),
            visualRtlOrder = prefs.getBoolean("visual_rtl_v2", d.visualRtlOrder),
            glyphFontSizePx = prefs.getInt("glyph_font_px_v2", d.glyphFontSizePx),
            notificationsEnabled = prefs.getBoolean("notif_enabled", d.notificationsEnabled),
            readFullMessage = prefs.getBoolean("notif_full_msg", d.readFullMessage),
            autoPaginateLongMessages = prefs.getBoolean("notif_paginate", d.autoPaginateLongMessages),
            notifCharsPerPage = prefs.getInt("notif_chars_page", d.notifCharsPerPage),
            notifPageDelaySec = prefs.getInt("notif_page_delay", d.notifPageDelaySec),
            notifAutoDismissSec = prefs.getInt("notif_auto_dismiss_sec2", d.notifAutoDismissSec),
            notifTempleVoiceReply = prefs.getBoolean("notif_temple_voice_reply", d.notifTempleVoiceReply),
            notifUseAllowlist = prefs.getBoolean("notif_use_allowlist", d.notifUseAllowlist),
            allowedPackages = prefs.getStringSet("allowed_pkgs", d.allowedPackages)?.toSet() ?: d.allowedPackages,
            blockedPackages = prefs.getStringSet("blocked_pkgs", d.blockedPackages)?.toSet() ?: d.blockedPackages,
            quickReplies = replies,
            teleFontSize = prefs.getInt("tele_font", d.teleFontSize),
            teleLineSpace = prefs.getInt("tele_line_space", d.teleLineSpace),
            teleCharsPerLine = prefs.getInt("tele_chars_line", d.teleCharsPerLine),
            teleLinesPerPage = prefs.getInt("tele_lines_page", d.teleLinesPerPage),
            teleWpm = prefs.getInt("tele_wpm", d.teleWpm),
            teleVolumeKeyTurn = prefs.getBoolean("tele_vol_turn", d.teleVolumeKeyTurn),
            aiLanguage = (prefs.getString("ai_lang", d.aiLanguage) ?: d.aiLanguage).takeIf { it in setOf("auto", "es-MX", "en-US") } ?: d.aiLanguage,
            speechProvider = SpeechProvider.entries.firstOrNull { it.name == prefs.getString("stt_provider", null) } ?: d.speechProvider,
            speechCustomUrl = prefs.getString("stt_custom_url", d.speechCustomUrl) ?: d.speechCustomUrl,
            uploadRecordings = prefs.getBoolean("rec_upload", d.uploadRecordings),
            transcriptionEngine = TranscriptionEngine.entries.firstOrNull { it.name == prefs.getString("tx_engine", null) } ?: d.transcriptionEngine,
            transcriptionModelId = prefs.getString("tx_model", d.transcriptionModelId) ?: d.transcriptionModelId,
            transcriptionCloud = SpeechProvider.entries.firstOrNull { it.name == prefs.getString("tx_cloud", null) } ?: d.transcriptionCloud,
            cloudForLongerThanMin = prefs.getInt("tx_cloud_after_min", d.cloudForLongerThanMin),
            transcriptionLanguage = prefs.getString("tx_lang", d.transcriptionLanguage) ?: d.transcriptionLanguage,
            autoTranscribe = prefs.getBoolean("tx_auto", d.autoTranscribe),
            commandMatcher = CommandMatcher.entries.firstOrNull { it.name == prefs.getString("cmd_matcher_v2", null) } ?: d.commandMatcher,
            disabledVoiceCommands = prefs.getStringSet("cmd_disabled", null).orEmpty()
                .mapNotNull { n -> com.openmemo.glasses.ai.VoiceCommand.entries.firstOrNull { it.name == n } }.toSet(),
            recorderChunkMinutes = prefs.getInt("rec_chunk_min", d.recorderChunkMinutes),
            callScreenMode = prefs.getInt("call_screen_mode", d.callScreenMode),
            recorderUseBluetoothMic = prefs.getBoolean("rec_bt_mic", d.recorderUseBluetoothMic),
            tabs = prefs.getString("tabs_v1", null)?.let { raw ->
                val saved = raw.split(",").mapNotNull { n -> AppTab.entries.firstOrNull { it.name == n.replace("GUITAR", "APPS") } }
                // My day came later: show it once next to Home; afterwards the user's choice stands.
                if (AppTab.DAY !in saved && !prefs.getBoolean("tab_day_offered", false)) listOf(AppTab.HOME, AppTab.DAY) + (saved - AppTab.HOME) else saved
            } ?: d.tabs,
            startTab = AppTab.entries.firstOrNull { it.name == prefs.getString("start_tab_v1", null) } ?: d.startTab,
            aiServiceUrl = prefs.getString("ai_service_url_v1", d.aiServiceUrl) ?: d.aiServiceUrl,
            aiBrain = AiBrain.entries.firstOrNull { it.name == prefs.getString("ai_brain_v1", null) } ?: d.aiBrain,
            claudeModel = prefs.getString("ai_claude_model_v1", d.claudeModel) ?: d.claudeModel,
            geminiModel = prefs.getString("ai_gemini_model_v1", d.geminiModel) ?: d.geminiModel,
            aiSpeakReplies = prefs.getBoolean("ai_speak_replies_v1", d.aiSpeakReplies),
            aiSeesNotifications = prefs.getBoolean("ai_sees_notifs_v2", d.aiSeesNotifications),
            aiConversation = prefs.getBoolean("ai_conversation_v1", d.aiConversation),
            callNotes = prefs.getBoolean("call_notes_v1", d.callNotes),
            aiPlayVoice = prefs.getBoolean("ai_play_voice_v1", d.aiPlayVoice),
            aiShowText = prefs.getBoolean("ai_show_text_v1", d.aiShowText),
            aiWorkingChime = prefs.getBoolean("ai_working_chime_v1", d.aiWorkingChime),
            aiAllowProactive = prefs.getBoolean("ai_allow_proactive_v1", d.aiAllowProactive),
            allDayEnabled = prefs.getBoolean("allday_enabled_v3", d.allDayEnabled),
            allDayUseGlassesMic = prefs.getBoolean("allday_glasses_builtin_v2", d.allDayUseGlassesMic),
            meetingUseGlassesMic = prefs.getBoolean("meeting_glasses_mic_v1", d.meetingUseGlassesMic),
            dailySummaryTime = prefs.getString("daily_summary_time_v1", d.dailySummaryTime) ?: d.dailySummaryTime,
            uploadWifiOnly = prefs.getBoolean("upload_wifi_only_v1", d.uploadWifiOnly),
            deviceBrightness = prefs.getInt("device_brightness_v1", d.deviceBrightness),
            autoBrightness = prefs.getBoolean("auto_brightness_v1", d.autoBrightness),
            screenHeight = prefs.getInt("screen_height_v1", d.screenHeight),
            screenDistance = prefs.getInt("screen_distance_v1", d.screenDistance),
            screenOnTimeSec = prefs.getInt("screen_on_time_v1", d.screenOnTimeSec)
        )
    }

    private fun saveSettings(s: AppSettings) {
        prefs.edit().apply {
            putString("last_dev_addr", s.lastDeviceAddress)
            putString("last_dev_name", s.lastDeviceName)
            putBoolean("auto_reconnect", s.autoReconnect)
            putInt("brightness", s.brightness)
            putInt("vertical_pos", s.verticalPosition)
            putInt("focal_dist", s.focalDistance)
            putBoolean("head_up_wake", s.headUpWake)
            putBoolean("wear_detection", s.wearDetection)
            putBoolean("kws_wakeup", s.kwsWakeup)
            putBoolean("recording_led", s.recordingLed)
            putBoolean("audio_mute", s.audioMute)
            putBoolean("auto_volume", s.autoVolume)
            putInt("dash_time_style", s.dashboardTimeStyle)
            putBoolean("media_dyn_dash", s.mediaDynamicDashboard)
            putBoolean("morning_memo", s.morningMemoEnabled)
            putString("dashboard_draft_v1", s.dashboardDraft.toJson())
            putString("long_press_action", s.longPressAction.name)
            putBoolean("cal_sync_enabled", s.calendarSyncEnabled)
            putInt("cal_lookahead_hrs", s.calendarLookaheadHours)
            putBoolean("auto_upload_hebrew", s.autoUploadHebrewGlyphs)
            putBoolean("visual_rtl_v2", s.visualRtlOrder)
            putInt("glyph_font_px_v2", s.glyphFontSizePx)
            putBoolean("notif_enabled", s.notificationsEnabled)
            putBoolean("notif_full_msg", s.readFullMessage)
            putBoolean("notif_paginate", s.autoPaginateLongMessages)
            putInt("notif_chars_page", s.notifCharsPerPage)
            putInt("notif_page_delay", s.notifPageDelaySec)
            putInt("notif_auto_dismiss_sec2", s.notifAutoDismissSec)
            putBoolean("notif_temple_voice_reply", s.notifTempleVoiceReply)
            putBoolean("notif_use_allowlist", s.notifUseAllowlist)
            putStringSet("allowed_pkgs", s.allowedPackages.toSet())
            putStringSet("blocked_pkgs", s.blockedPackages.toSet())
            putString("quick_replies_v2", JSONArray(s.quickReplies).toString())
            putInt("tele_font", s.teleFontSize)
            putInt("tele_line_space", s.teleLineSpace)
            putInt("tele_chars_line", s.teleCharsPerLine)
            putInt("tele_lines_page", s.teleLinesPerPage)
            putInt("tele_wpm", s.teleWpm)
            putBoolean("tele_vol_turn", s.teleVolumeKeyTurn)
            putString("ai_lang", s.aiLanguage)
            putString("stt_provider", s.speechProvider.name)
            putString("stt_custom_url", s.speechCustomUrl)
            putString("cmd_matcher_v2", s.commandMatcher.name)
            putBoolean("rec_upload", s.uploadRecordings)
            putString("tx_engine", s.transcriptionEngine.name)
            putString("tx_model", s.transcriptionModelId)
            putString("tx_cloud", s.transcriptionCloud.name)
            putInt("tx_cloud_after_min", s.cloudForLongerThanMin)
            putString("tx_lang", s.transcriptionLanguage)
            putBoolean("tx_auto", s.autoTranscribe)
            putStringSet("cmd_disabled", s.disabledVoiceCommands.map { it.name }.toSet())
            putInt("rec_chunk_min", s.recorderChunkMinutes)
            putInt("call_screen_mode", s.callScreenMode)
            putBoolean("rec_bt_mic", s.recorderUseBluetoothMic)
            putString("tabs_v1", s.tabs.joinToString(",") { it.name })
            putBoolean("tab_day_offered", true)
            putString("start_tab_v1", s.startTab.name)
            putString("ai_service_url_v1", s.aiServiceUrl)
            putString("ai_brain_v1", s.aiBrain.name)
            putString("ai_claude_model_v1", s.claudeModel)
            putString("ai_gemini_model_v1", s.geminiModel)
            putBoolean("ai_speak_replies_v1", s.aiSpeakReplies)
            putBoolean("ai_sees_notifs_v2", s.aiSeesNotifications)
            putBoolean("ai_conversation_v1", s.aiConversation)
            putBoolean("call_notes_v1", s.callNotes)
            putBoolean("ai_play_voice_v1", s.aiPlayVoice)
            putBoolean("ai_show_text_v1", s.aiShowText)
            putBoolean("ai_working_chime_v1", s.aiWorkingChime)
            putBoolean("ai_allow_proactive_v1", s.aiAllowProactive)
            putBoolean("allday_enabled_v3", s.allDayEnabled)
            putBoolean("allday_glasses_builtin_v2", s.allDayUseGlassesMic)
            putBoolean("meeting_glasses_mic_v1", s.meetingUseGlassesMic)
            putString("daily_summary_time_v1", s.dailySummaryTime)
            putBoolean("upload_wifi_only_v1", s.uploadWifiOnly)
            putInt("device_brightness_v1", s.deviceBrightness)
            putBoolean("auto_brightness_v1", s.autoBrightness)
            putInt("screen_height_v1", s.screenHeight)
            putInt("screen_distance_v1", s.screenDistance)
            putInt("screen_on_time_v1", s.screenOnTimeSec)
            apply()
        }
    }

    private fun loadScripts(): List<TeleprompterScript> {
        val raw = prefs.getString("tele_scripts_json", null)
        if (raw != null) {
            runCatching {
                val arr = JSONArray(raw)
                return List(arr.length()) { i ->
                    val o = arr.getJSONObject(i)
                    TeleprompterScript(o.getString("id"), o.getString("title"), o.getString("content"))
                }
            }
        }
        return listOf(
            TeleprompterScript(
                id = "demo_en",
                title = "Welcome Pitch (English)",
                content = "Welcome to OpenMemo.\nYour smart glasses are now completely free.\nUse volume keys or auto-scroll to pace your delivery smoothly.\nSpeak naturally and maintain eye contact with your audience."
            ),
            TeleprompterScript(
                id = "demo_he",
                title = "טסט טלפרומפטר בעברית",
                content = "שלום וברוכים הבאים ל-OpenMemo!\nהמשקפיים מציגים עברית בצורה טבעית לחלוטין.\nאפשר לעבור עמוד עם כפתורי הווליום או לגלול אוטומטית.\nכל השליטה בידיים שלך בלי שרתים חיצוניים."
            )
        )
    }
}
