package com.openmemo.glasses.service

/** One message of a chat notification (Android MessagingStyle). */
data class ChatMessage(val timeMs: Long, val sender: String, val text: String)

/**
 * Decides what of a notification is new, so the glasses show each message once. Chat apps re-post a
 * conversation's notification with all unread messages whenever one arrives; here only messages newer than
 * the last one shown for that conversation pass. Other notifications pass when their text changed.
 */
class NotificationNews {
    private val shownUntil = HashMap<String, Long>() // conversation key -> newest message time shown
    private val shownText = HashMap<String, String>() // notification key -> last text shown

    /**
     * Returns the text to show, or null when nothing is new. [messages] empty = not a chat notification.
     * With [show] false (notifications already there when the app starts) it only remembers them.
     */
    @Synchronized
    fun newText(key: String, messages: List<ChatMessage>, text: String, isGroup: Boolean, show: Boolean = true): String? {
        if (messages.isNotEmpty()) {
            val since = shownUntil[key] ?: Long.MIN_VALUE
            val fresh = messages.filter { it.timeMs > since }
            shownUntil[key] = maxOf(since, messages.maxOf { it.timeMs })
            if (fresh.isEmpty() || !show) return null
            return fresh.joinToString("\n") { if (isGroup && it.sender.isNotBlank()) "${it.sender}: ${it.text}" else it.text }
        }
        if (shownText[key] == text) return null
        shownText[key] = text
        return text.takeIf { show }
    }

    /** The notification was removed (read or dismissed on the phone). */
    @Synchronized
    fun forget(key: String) {
        shownText.remove(key)
        // shownUntil stays: the chat app re-posts the same messages if the notification comes back.
    }
}
