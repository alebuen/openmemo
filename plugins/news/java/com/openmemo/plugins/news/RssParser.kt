package com.openmemo.plugins.news

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

data class NewsItem(val title: String, val source: String, val link: String, val publishedSec: Long)

/** Reads RSS 2.0 (<item>) and Atom (<entry>) feeds. */
object RssParser {
    fun parse(input: InputStream, sourceName: String): List<NewsItem> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            // Feeds are untrusted: refuse DTDs where the parser supports it (the JVM's does). Android's
            // parser doesn't support the flag but never loads external entities.
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        }
        val doc = factory.newDocumentBuilder().parse(input)
        val nodes = doc.getElementsByTagName("item").takeIf { it.length > 0 } ?: doc.getElementsByTagName("entry")
        return (0 until nodes.length).mapNotNull { i ->
            val e = nodes.item(i) as Element
            // Bluesky posts have no <title>: use the first line of the post without links.
            val title = cleanTitle(text(e, "title").ifEmpty {
                text(e, "description").lines().firstOrNull { it.isNotBlank() && !it.trim().startsWith("http") }.orEmpty()
            })
            if (title.isEmpty()) return@mapNotNull null
            val link = text(e, "link").ifEmpty { (e.getElementsByTagName("link").item(0) as? Element)?.getAttribute("href").orEmpty() }
            val date = listOf("pubDate", "published", "updated", "dc:date").firstNotNullOfOrNull { tag -> text(e, tag).takeIf { it.isNotEmpty() } }
            NewsItem(title, sourceName, link, date?.let(::parseDate) ?: 0L)
        }
    }

    private fun text(e: Element, tag: String): String {
        val n: Node = e.getElementsByTagName(tag).item(0) ?: return ""
        return n.textContent.orEmpty().trim()
    }

    /** Strips HTML and common entities and squeezes whitespace. */
    fun cleanTitle(raw: String): String =
        raw.replace(Regex("<[^>]+>"), " ").replace("&amp;", "&").replace("&#39;", "'").replace("&quot;", "\"")
            .replace(Regex("\\s+"), " ").trim()

    private val DATE_FORMATS = listOf("EEE, dd MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm:ss zzz", "yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "dd MMM yyyy HH:mm Z")

    fun parseDate(raw: String): Long? = DATE_FORMATS.firstNotNullOfOrNull { f ->
        runCatching { SimpleDateFormat(f, Locale.US).parse(raw)!!.time / 1000 }.getOrNull()
    }
}
