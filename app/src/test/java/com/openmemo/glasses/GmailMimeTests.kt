package com.openmemo.glasses

import com.openmemo.glasses.storage.GmailMime
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Base64

class GmailMimeTests {
    private fun decoded(raw: String) = String(Base64.getUrlDecoder().decode(raw), Charsets.UTF_8)
    private fun b64(text: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())

    @Test
    fun rawMailCarriesHeadersAndAUtf8Body() {
        val mail = decoded(GmailMime.raw("ido@example.com", "Pilot מחר", "שלום עידו", inReplyTo = "<abc@mail>"))
        assertTrue(mail.contains("To: ido@example.com\r\n"))
        assertTrue(mail.contains("Subject: =?UTF-8?B?"))          // Hebrew subject is encoded
        assertTrue(mail.contains("In-Reply-To: <abc@mail>\r\n"))
        val body = mail.substringAfter("\r\n\r\n").replace("\r\n", "")
        assertEquals("שלום עידו", String(Base64.getDecoder().decode(body), Charsets.UTF_8))
    }

    @Test
    fun lineBreaksInRecipientOrSubjectAreRefused() {
        for ((to, subject) in listOf("a@b.com\r\nBcc: evil@x.com" to "hi", "a@b.com" to "hi\nBcc: evil@x.com")) {
            try { GmailMime.raw(to, subject, "x"); fail("accepted a header injection") } catch (e: IllegalArgumentException) { /* expected */ }
        }
        try { GmailMime.raw("not an address", "hi", "x"); fail("accepted a bad recipient") } catch (e: IllegalArgumentException) { /* expected */ }
    }

    @Test
    fun readsThePlainTextPartOfAMultipartMail() {
        val payload = JSONObject("""{"mimeType":"multipart/alternative","parts":[
            {"mimeType":"text/html","body":{"data":"${b64("<b>html</b>")}"}},
            {"mimeType":"text/plain","body":{"data":"${b64("plain text")}"}}]}""")
        assertEquals("plain text", GmailMime.text(payload))
    }

    @Test
    fun fallsBackToHtmlWithoutTags() {
        val payload = JSONObject("""{"mimeType":"text/html","body":{"data":"${b64("<style>p{}</style><p>Hello&nbsp;<b>world</b> &amp; you</p>")}"}}""")
        assertEquals("Hello world & you", GmailMime.text(payload).trim())
    }

    @Test
    fun findsHeadersIgnoringCase() {
        val payload = JSONObject("""{"headers":[{"name":"SUBJECT","value":"Hi"},{"name":"From","value":"a@b.com"}]}""")
        assertEquals("Hi", GmailMime.header(payload, "Subject"))
        assertEquals("", GmailMime.header(payload, "To"))
    }
}
