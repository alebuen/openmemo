package com.openmemo.glasses

import android.app.Application
import com.openmemo.glasses.ai.TeleprompterVoiceFollower
import com.openmemo.glasses.ai.VoiceAiEngine
import com.openmemo.glasses.bluetooth.GlassesTransport
import com.openmemo.glasses.data.SettingsStore
import com.openmemo.glasses.miniapps.MiniAppRepository
import com.openmemo.glasses.plugins.Plugins
import com.openmemo.glasses.service.CalendarSyncManager
import com.openmemo.glasses.service.GlassesScreenshotManager
import com.openmemo.glasses.ai.AiInbox
import com.openmemo.glasses.ai.AiServiceClient
import com.openmemo.glasses.ai.AssistantController
import com.openmemo.glasses.ai.ReplyPlayer
import com.openmemo.glasses.data.SecretStore
import com.openmemo.glasses.service.GlassesForegroundService
import com.openmemo.glasses.service.RecordingManager
import com.openmemo.glasses.service.UploadQueue

class OpenMemoApp : Application() {
    lateinit var settingsStore: SettingsStore
        private set
    lateinit var transport: GlassesTransport
        private set
    lateinit var voiceAi: VoiceAiEngine
        private set
    lateinit var teleprompterVoice: TeleprompterVoiceFollower
        private set
    lateinit var miniAppRepo: MiniAppRepository
        private set
    lateinit var calendarSync: CalendarSyncManager
        private set
    lateinit var screenshotManager: GlassesScreenshotManager
        private set
    lateinit var secretStore: SecretStore
        private set
    lateinit var aiClient: AiServiceClient
        private set
    lateinit var aiInbox: AiInbox
        private set
    lateinit var recordings: RecordingManager
        private set
    lateinit var uploads: UploadQueue
        private set
    lateinit var transcriptions: com.openmemo.glasses.transcription.TranscriptionManager
    lateinit var dayNotes: com.openmemo.glasses.ai.DayNotes
    lateinit var dayTimeline: com.openmemo.glasses.service.DayTimeline
    lateinit var dayDigests: com.openmemo.glasses.ai.DayDigests
    /** Runs a [com.openmemo.glasses.data.GlassesShortcut] by id (set by the foreground service; the ring remote uses it). */
    @Volatile var runShortcut: ((Int) -> Unit)? = null
    lateinit var aboutMe: com.openmemo.glasses.ai.AboutMe
    lateinit var memoryAgent: com.openmemo.glasses.ai.MemoryAgent
    lateinit var driveSync: com.openmemo.glasses.storage.DriveSync
    lateinit var googleAccess: com.openmemo.glasses.storage.GoogleAccess
    lateinit var pendingMail: com.openmemo.glasses.storage.PendingMail
        private set
    lateinit var commandClassifier: com.openmemo.glasses.ai.GemmaCommandClassifier
        private set
    lateinit var callMemory: com.openmemo.glasses.ai.CallMemory
    lateinit var dailyEmail: com.openmemo.glasses.service.DailyEmail
    lateinit var assistant: AssistantController
        private set
    lateinit var audioLink: com.openmemo.glasses.bluetooth.GlassesAudioLink
        private set

    override fun onCreate() {
        super.onCreate()
        com.openmemo.glasses.data.DebugLog.init(this)
        settingsStore = SettingsStore(this)
        transport = GlassesTransport(this, settingsStore)
        audioLink = com.openmemo.glasses.bluetooth.GlassesAudioLink(this, transport, settingsStore)
        audioLink.start()
        teleprompterVoice = TeleprompterVoiceFollower(this, settingsStore)
        miniAppRepo = MiniAppRepository(this)
        calendarSync = CalendarSyncManager(this, settingsStore, transport)
        screenshotManager = GlassesScreenshotManager(this, transport)
        secretStore = SecretStore(this)
        voiceAi = VoiceAiEngine(this, settingsStore, transport, secretStore)
        aiClient = AiServiceClient(this, settingsStore, secretStore)
        aiInbox = AiInbox(this)
        recordings = RecordingManager(this, settingsStore, transport)
        uploads = UploadQueue(this, settingsStore, aiClient, recordings)
        commandClassifier = com.openmemo.glasses.ai.GemmaCommandClassifier(this)
        transcriptions = com.openmemo.glasses.transcription.TranscriptionManager(
            settingsStore, secretStore, recordings, com.openmemo.glasses.transcription.WhisperModels(this)
        )
        aboutMe = com.openmemo.glasses.ai.AboutMe(this) // before any AI request, which includes these facts
        val dataRoot = getExternalFilesDir(null) ?: filesDir // about-me.json, recordings/, notes/
        googleAccess = com.openmemo.glasses.storage.GoogleAccess(this, com.openmemo.glasses.storage.OwnGoogleApp(this, secretStore))
        val gmail = com.openmemo.glasses.storage.GmailClient(googleAccess)
        pendingMail = com.openmemo.glasses.storage.PendingMail(this, gmail)
        driveSync = com.openmemo.glasses.storage.DriveSync(this, dataRoot, googleAccess)
        memoryAgent = com.openmemo.glasses.ai.MemoryAgent(dataRoot, aboutMe, gmail, pendingMail, driveSync) { day ->
            com.openmemo.glasses.service.DayCalendar.events(this, day, day + 24 * 3600_000L).joinToString("\n") { e ->
                "${com.openmemo.glasses.service.DayTimeline.hm(e.startMs)}-${com.openmemo.glasses.service.DayTimeline.hm(e.endMs)} ${e.title}" +
                    if (e.people.isNotEmpty()) " (with ${e.people.joinToString()})" else ""
            }
        }
        recordings.mayDelete = driveSync::mayDelete
        dayNotes = com.openmemo.glasses.ai.DayNotes(recordings, secretStore)
        dayTimeline = com.openmemo.glasses.service.DayTimeline(this, recordings)
        dayDigests = com.openmemo.glasses.ai.DayDigests(recordings, secretStore, dayTimeline, aboutMe)
        dayNotes.onNotesChanged = dayDigests::onNotesChanged
        transcriptions.onBlockAdded = dayNotes::onBlock
        callMemory = com.openmemo.glasses.ai.CallMemory(dataRoot, settingsStore, secretStore, recordings)
        com.openmemo.glasses.service.AppCalls.ongoing = {
            // A voice turn also puts the phone in call audio mode: that is not a call.
            callMemory.callInProgress() && voiceAi.state.value.phase != com.openmemo.glasses.ai.VoiceAiPhase.LISTENING
        }
        transcriptions.onRecordingTranscribed = { meta, transcript ->
            if (meta.kind == com.openmemo.glasses.service.RecordingKind.CALL) callMemory.onCallTranscribed(meta, transcript)
        }
        com.openmemo.glasses.transcription.MemoryBudget.file = java.io.File(filesDir, "memory-budget.json")
        transcriptions.mayRunMemoryNow = {
            val cm = getSystemService(android.net.ConnectivityManager::class.java)
            cm != null && cm.activeNetwork != null && !cm.isActiveNetworkMetered
        }
        dailyEmail = com.openmemo.glasses.service.DailyEmail(this)
        dailyEmail.start(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default))
        dayNotes.backfill()
        transcriptions.resumePending() // Memo Memory parts left untranscribed by a restart
        if (settingsStore.settings.value.commandMatcher == com.openmemo.glasses.data.CommandMatcher.GEMMA && commandClassifier.isInstalled()) {
            commandClassifier.warmUpInBackground()
        }
        assistant = AssistantController(
            settingsStore, transport, voiceAi, aiClient, aiInbox,
            ReplyPlayer(this, settingsStore, transport), recordings, uploads, commandClassifier, transcriptions,
            com.openmemo.glasses.ai.DirectAi(settingsStore, secretStore), com.openmemo.glasses.ai.ReplySpeaker(this), this
        )
        assistant.extraContext = { callMemory.contextText() }
        aiClient.restart()
        Plugins.all.forEach { it.start(this) }
        // The glasses buttons are handled by this service; start it whenever the process starts
        // (e.g. Android re-binding the notification listener after an update), not only from the UI.
        GlassesForegroundService.start(this)
        // Reconnect to the last glasses on every process start (incl. right after an app update)
        transport.autoReconnect()
    }
}
