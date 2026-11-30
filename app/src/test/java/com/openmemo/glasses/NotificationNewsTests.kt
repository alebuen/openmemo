package com.openmemo.glasses

import com.openmemo.glasses.service.ChatMessage
import com.openmemo.glasses.service.NotificationNews
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationNewsTests {
    private fun msg(t: Long, text: String, sender: String = "Dana") = ChatMessage(t, sender, text)

    @Test
    fun repostedChatShowsOnlyNewMessages() {
        val news = NotificationNews()
        assertEquals("hi", news.newText("k", listOf(msg(1, "hi")), "hi", isGroup = false))
        assertEquals("how are you?", news.newText("k", listOf(msg(1, "hi"), msg(2, "how are you?")), "", isGroup = false))
        assertNull(news.newText("k", listOf(msg(1, "hi"), msg(2, "how are you?")), "", isGroup = false))
    }

    @Test
    fun groupMessagesNameTheSender() {
        val news = NotificationNews()
        assertEquals("Dana: a\nYossi: b", news.newText("g", listOf(msg(1, "a"), msg(2, "b", "Yossi")), "", isGroup = true))
    }

    @Test
    fun notificationsAlreadyThereAtStartAreNotShown() {
        val news = NotificationNews()
        assertNull(news.newText("k", listOf(msg(1, "old")), "", isGroup = false, show = false))
        assertEquals("new", news.newText("k", listOf(msg(1, "old"), msg(2, "new")), "", isGroup = false))
    }

    @Test
    fun otherNotificationsShowWhenTheirTextChanges() {
        val news = NotificationNews()
        assertEquals("Build passed", news.newText("ci", emptyList(), "Build passed", isGroup = false))
        assertNull(news.newText("ci", emptyList(), "Build passed", isGroup = false))
        assertEquals("Build failed", news.newText("ci", emptyList(), "Build failed", isGroup = false))
    }
}
