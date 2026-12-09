package com.openmemo.glasses.service

import com.openmemo.glasses.ai.GlassesDisplayOwner
import com.openmemo.glasses.plugins.Plugins

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.protocol.HebrewGlyphEngine
import com.openmemo.glasses.protocol.MemoProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class CapturedNotification(
    val key: String,
    val id: Int,
    val glassesId: Int,
    val packageName: String,
    val appName: String,
    val title: String,
    val summaryText: String,
    val fullText: String,
    val timestampMs: Long,
    val canReply: Boolean,
    val replyAction: Notification.Action? = null,
    val remoteInput: android.app.RemoteInput? = null,
    val repliedText: String? = null
)

/**
 * Global repository holding live Android notifications + RemoteInput reply handles,
 * supporting FULL message reading, glasses auto-dismiss/manual dismiss, and direct reply.
 */
object NotificationBridge {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val glassesIdGen = AtomicInteger(100)
    private val autoDismissJobs = ConcurrentHashMap<Int, Job>()

    @Volatile
    private var activeService: MemoNotificationListener? = null

    /** What of each notification the glasses haven't shown yet. */
    internal val news = NotificationNews()

    private val _items = MutableStateFlow<List<CapturedNotification>>(emptyList())
    val items: StateFlow<List<CapturedNotification>> = _items.asStateFlow()

    private val _listenerConnected = MutableStateFlow(false)
    val listenerConnected: StateFlow<Boolean> = _listenerConnected.asStateFlow()

    @Volatile
    private var latestPushedReplyTarget: CapturedNotification? = null
    @Volatile
    private var latestPushedAtMs: Long = 0L

    internal fun attachService(service: MemoNotificationListener?) {
        activeService = service
        _listenerConnected.value = (service != null)
    }

    internal fun nextGlassesId(): Int = glassesIdGen.incrementAndGet()

    internal fun addOrUpdate(item: CapturedNotification, pushedToGlasses: Boolean) {
        val current = _items.value.filterNot { it.key == item.key }
        _items.value = (listOf(item) + current).take(60)
        if (pushedToGlasses && item.canReply) {
            latestPushedReplyTarget = item
            latestPushedAtMs = System.currentTimeMillis()
        }
    }

    internal fun removeByKey(key: String): CapturedNotification? {
        val existing = _items.value.firstOrNull { it.key == key }
        _items.value = _items.value.filterNot { it.key == key }
        if (latestPushedReplyTarget?.key == key) {
            latestPushedReplyTarget = null
        }
        return existing
    }

    /** Returns the most recent replyable notification pushed to the glasses within [maxAgeMs]. */
    fun getRecentReplyTarget(maxAgeMs: Long = 45_000L): CapturedNotification? {
        val target = latestPushedReplyTarget ?: return null
        if (System.currentTimeMillis() - latestPushedAtMs > maxAgeMs) return null
        // Confirm it hasn't been dismissed or already replied
        return _items.value.firstOrNull { it.key == target.key && it.canReply && it.repliedText == null }
    }

    fun sendDirectReply(context: Context, notif: CapturedNotification, replyText: String): Boolean {
        val action = notif.replyAction ?: return false
        val remoteInput = notif.remoteInput ?: return false
        return try {
            val intent = Intent()
            val bundle = Bundle()
            bundle.putCharSequence(remoteInput.resultKey, replyText)
            android.app.RemoteInput.addResultsToIntent(arrayOf(remoteInput), intent, bundle)
            action.actionIntent.send(context, 0, intent)
            _items.value = _items.value.map {
                if (it.key == notif.key) it.copy(repliedText = replyText) else it
            }
            if (latestPushedReplyTarget?.key == notif.key) {
                latestPushedReplyTarget = null
            }
            true
        } catch (_: PendingIntent.CanceledException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    /** Dismisses a notification from both the glasses AND the Android status bar. */
    fun dismissNotification(app: OpenMemoApp, item: CapturedNotification) {
        autoDismissJobs.remove(item.glassesId)?.cancel()
        removeByKey(item.key)
        runCatching { activeService?.cancelNotification(item.key) }
        scope.launch {
            // The glasses have no per-notification delete; clear the list once nothing is left.
            if (_items.value.isEmpty()) {
                app.transport.sendAckTracked(MemoProtocol.clearAllNotifications(), waitAck = false)
            }
        }
    }

    /** Immediately clears all floating/stacked notifications on the glasses lenses. */
    fun clearAllOnGlasses(app: OpenMemoApp) {
        autoDismissJobs.values.forEach { it.cancel() }
        autoDismissJobs.clear()
        latestPushedReplyTarget = null
        scope.launch {
            app.transport.sendAckTracked(MemoProtocol.clearAllNotifications(), waitAck = false)
            app.transport.closeTextDisplay()
        }
    }

    internal fun scheduleAutoDismiss(app: OpenMemoApp, glassesId: Int, delaySec: Int) {
        autoDismissJobs.remove(glassesId)?.cancel()
        if (delaySec <= 0) return
        autoDismissJobs[glassesId] = scope.launch {
            delay(delaySec * 1000L)
            app.transport.sendAckTracked(MemoProtocol.clearAllNotifications(), waitAck = false)
            autoDismissJobs.remove(glassesId)
        }
    }
}

class MemoNotificationListener : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onListenerConnected() {
        super.onListenerConnected()
        NotificationBridge.attachService(this)
        runCatching {
            activeNotifications?.forEach { capture(it, pushToGlasses = false) }
        }
    }

    override fun onListenerDisconnected() {
        NotificationBridge.attachService(null)
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        showPendingWithCaller(sbn)
        if (Plugins.all.any { it.onNotificationPosted(sbn) }) return
        capture(sbn, pushToGlasses = true)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        runCatching { (application as? OpenMemoApp)?.callMemory?.onCallNotificationRemoved(sbn.key) }
        if (Plugins.all.any { it.onNotificationRemoved(sbn) }) return
        NotificationBridge.news.forget(sbn.key)
        NotificationBridge.removeByKey(sbn.key)
    }

    /** A call notification (ringing, dialing or ongoing): remember who it is and show what is pending with them. */
    private fun showPendingWithCaller(sbn: StatusBarNotification) {
        val n = sbn.notification ?: return
        if (n.category != Notification.CATEGORY_CALL) return
        val app = application as? OpenMemoApp ?: return
        val who = n.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val text = runCatching { app.callMemory.onCallNotification(who, sbn.key) }.getOrNull() ?: return
        scope.launch {
            runCatching { app.transport.showTextOnGlasses(text, "Pendiente: $who", useNotificationChannel = true) }
        }
    }

    private fun capture(sbn: StatusBarNotification, pushToGlasses: Boolean) {
        val app = application as? OpenMemoApp ?: return
        val cfg = app.settingsStore.settings.value
        val pkg = sbn.packageName ?: return
        if (pkg in IGNORED_SYSTEM_PACKAGES) return
        val allowed = if (cfg.notifUseAllowlist) {
            pkg in cfg.allowedPackages
        } else {
            pkg !in cfg.blockedPackages
        }
        if (!allowed) return
        if (sbn.isOngoing) return

        val n = sbn.notification ?: return
        if ((n.flags and Notification.FLAG_FOREGROUND_SERVICE) != 0) return
        // A group summary ("5 new messages") repeats the chats it groups, which come as their own notifications.
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if (n.category in IGNORED_CATEGORIES) return
        val extras = n.extras ?: Bundle.EMPTY
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val shortText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty().trim()
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.joinToString("\n") { it.toString() }.orEmpty().trim()

        val fullText = listOf(bigText, textLines, shortText)
            .filter { it.isNotEmpty() }
            .maxByOrNull { it.length }
            .orEmpty()

        if (title.isEmpty() && fullText.isEmpty()) return

        val appLabel = runCatching {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault(pkg.substringAfterLast('.'))

        // Extract Android RemoteInput reply action (WhatsApp, Telegram, Messages, Signal, etc.)
        var replyAct: Notification.Action? = null
        var replyInput: android.app.RemoteInput? = null
        n.actions?.forEach { act ->
            val ri = act.remoteInputs?.firstOrNull()
            if (ri != null && replyAct == null) {
                replyAct = act
                replyInput = ri
            }
        }

        val existingGlassesId = NotificationBridge.items.value.firstOrNull { it.key == sbn.key }?.glassesId
            ?: NotificationBridge.nextGlassesId()

        val item = CapturedNotification(
            key = sbn.key,
            id = sbn.id,
            glassesId = existingGlassesId,
            packageName = pkg,
            appName = appLabel,
            title = title.ifEmpty { appLabel },
            summaryText = shortText.ifEmpty { fullText.take(100) },
            fullText = fullText,
            timestampMs = sbn.postTime,
            canReply = replyAct != null && replyInput != null,
            replyAction = replyAct,
            remoteInput = replyInput
        )
        val style = androidx.core.app.NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        val messages = style?.messages.orEmpty().map {
            ChatMessage(it.timestamp, it.person?.name?.toString().orEmpty(), it.text?.toString().orEmpty())
        }
        val canPush = pushToGlasses && cfg.notificationsEnabled && !GlassesDisplayOwner.muteNotifications
        // Only what the glasses haven't shown yet, so a re-posted chat doesn't repeat its earlier messages.
        val news = NotificationBridge.news.newText(sbn.key, messages, fullText, isGroup = style?.isGroupConversation == true, show = canPush)
        val shouldPush = canPush && news != null
        NotificationBridge.addOrUpdate(item, pushedToGlasses = shouldPush)

        if (shouldPush) {
            scope.launch {
                pushNotificationToGlasses(app, item.copy(fullText = news!!, summaryText = news))
            }
        }
    }

    companion object {
        internal val IGNORED_SYSTEM_PACKAGES = setOf(
            "com.openmemo.glasses",
            "android",
            "com.android.systemui",
            "com.google.android.gms", // Google Play Protect / Play Services background checks
            "com.android.vending",
            "com.google.android.packageinstaller",
            "com.android.providers.downloads",
            "com.android.settings"
        )

        private val IGNORED_CATEGORIES = setOf(
            Notification.CATEGORY_SERVICE,
            Notification.CATEGORY_PROGRESS,
            Notification.CATEGORY_SYSTEM
        )
        suspend fun pushNotificationToGlasses(app: OpenMemoApp, item: CapturedNotification) {
            val cfg = app.settingsStore.settings.value
            val body = if (cfg.readFullMessage) item.fullText else item.summaryText
            app.transport.ensureGlyphsForText(item.appName)
            app.transport.ensureGlyphsForText(item.title)
            app.transport.ensureGlyphsForText(body)

            val shapedApp = HebrewGlyphEngine.shapeForGlasses(item.appName, cfg.visualRtlOrder)
            val shapedTitle = HebrewGlyphEngine.shapeForGlasses(item.title, cfg.visualRtlOrder)

            val maxPerPage = cfg.notifCharsPerPage.coerceIn(40, 400)
            val pages = if (cfg.readFullMessage && cfg.autoPaginateLongMessages && body.length > maxPerPage) {
                body.chunked(maxPerPage)
            } else {
                listOf(body.take(maxPerPage))
            }

            pages.forEachIndexed { idx, page ->
                val pageTag = if (pages.size > 1) " (${idx + 1}/${pages.size})" else ""
                val shapedContent = HebrewGlyphEngine.shapeForGlasses(page, cfg.visualRtlOrder)
                app.transport.sendAckTracked(
                    MemoProtocol.sendNotification(
                        id = item.glassesId,
                        appName = shapedApp,
                        title = shapedTitle + pageTag,
                        content = shapedContent,
                        packageName = item.packageName
                    ),
                    waitAck = false
                )
                if (idx < pages.lastIndex) {
                    delay(cfg.notifPageDelaySec.coerceIn(2, 15) * 1000L)
                }
            }

            if (cfg.notifAutoDismissSec > 0) {
                NotificationBridge.scheduleAutoDismiss(app, item.glassesId, cfg.notifAutoDismissSec)
            } else {
                // The pop-up alone does not stay in the glasses' Notifications card: send the card its list too.
                val entries = NotificationBridge.items.value.take(8).map { n ->
                    org.json.JSONObject().apply {
                        put("id", n.glassesId)
                        put("a", HebrewGlyphEngine.shapeForGlasses(n.appName, cfg.visualRtlOrder))
                        put("type", 1)
                        put("ts", n.timestampMs / 1000L)
                        put("ti", HebrewGlyphEngine.shapeForGlasses(n.title.take(40), cfg.visualRtlOrder))
                        put("c", HebrewGlyphEngine.shapeForGlasses(n.summaryText.take(80), cfg.visualRtlOrder))
                        put("pkg_name", n.packageName)
                        put("nd", 0)
                    }
                }
                app.transport.sendAckTracked(MemoProtocol.setNotificationCard(entries), waitAck = false)
            }
        }
    }
}
