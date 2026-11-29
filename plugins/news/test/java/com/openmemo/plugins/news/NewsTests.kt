package com.openmemo.plugins.news

import org.junit.Assert.assertEquals
import org.junit.Test

class NewsTests {
    private fun feed(xml: String, name: String = "S") = RssParser.parse(xml.byteInputStream(), name)

    @Test
    fun readsRssItems() {
        val items = feed("""<rss><channel><title>Feed</title>
            <item><title>First &amp; best</title><link>https://a/1</link><pubDate>Sat, 28 Nov 2026 22:29:00 +0000</pubDate></item>
            </channel></rss>""")
        assertEquals("First & best", items.single().title)
        assertEquals(1795904940L, items.single().publishedSec)
    }

    @Test
    fun readsAtomEntries() {
        val items = feed("""<feed xmlns="http://www.w3.org/2005/Atom"><title>F</title>
            <entry><title>Atom one</title><link href="https://b/1"/><updated>2026-11-28T22:29:00Z</updated></entry></feed>""")
        assertEquals("https://b/1", items.single().link)
        assertEquals(1795904940L, items.single().publishedSec)
    }

    @Test
    fun blueskyPostsUseTheirFirstLine() {
        val items = feed("""<rss><channel><title>@x</title><item><link>https://bsky.app/p</link>
            <description>Iran reportedly used Starlink&#xA;https://techcrunch.com/x</description>
            <pubDate>28 Nov 2026 22:29 +0000</pubDate></item></channel></rss>""")
        assertEquals("Iran reportedly used Starlink", items.single().title)
        assertEquals(1795904940L, items.single().publishedSec)
    }

    @Test
    fun mixTakesTurnsBetweenSources() {
        val busy = (1..10).map { NewsItem("busy $it", "A", "", 100L + it) }
        val quiet = listOf(NewsItem("quiet", "B", "", 50L))
        val mixed = NewsFeed.mix(listOf(busy, quiet), 3)
        assertEquals(listOf("busy 10", "quiet", "busy 9"), mixed.map { it.title })
    }
}

class NewsOnGlassesTest {
    @Test
    fun sendsAtMostThreeItemsWithTheOfficialKeys() {
        val items = (1..5).map { NewsItem("Headline $it", "Src", "https://x/$it", 1795904940L) }
        val arr = org.json.JSONArray(NewsOnGlasses.json(items))
        assertEquals(3, arr.length())
        val first = arr.getJSONObject(0)
        assertEquals(setOf("c", "id", "src", "t"), first.keys().asSequence().toSet())
        assertEquals("Headline 1", first.getString("c"))
        assertEquals("1795904940", first.getString("t"))
        org.junit.Assert.assertTrue(first.getInt("id") > 0)
    }
}
