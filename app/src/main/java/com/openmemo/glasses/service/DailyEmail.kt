package com.openmemo.glasses.service

import android.content.Context
import android.util.Base64
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.data.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import javax.net.ssl.SSLSocketFactory

/**
 * Every evening, mails the day (summary, tasks, wishes, people, calls) to the user's own Gmail, through
 * Gmail's SMTP with an app password. A mail in the inbox is also something Claude can read (Gmail connector).
 */
class DailyEmail(private val app: OpenMemoApp) {
    private val prefs = app.getSharedPreferences("daily_email", Context.MODE_PRIVATE)

    fun address(): String = app.secretStore.googleSecret("mail_user")
    fun configured(): Boolean = address().isNotEmpty() && app.secretStore.googleSecret("mail_pass").isNotEmpty()

    /** Where the mail goes: another address when one is set, else the Gmail account itself. */
    fun recipient(): String = app.secretStore.googleSecret("mail_to").ifEmpty { address() }

    fun save(address: String, appPassword: String, sendTo: String = "") {
        app.secretStore.setGoogleSecret("mail_user", address.trim())
        app.secretStore.setGoogleSecret("mail_to", sendTo.trim())
        if (appPassword.isNotBlank()) app.secretStore.setGoogleSecret("mail_pass", appPassword.replace(" ", ""))
    }

    fun start(scope: CoroutineScope) {
        scope.launch {
            while (true) {
                delay(10 * 60_000L)
                runCatching { tick() }
            }
        }
    }

    private suspend fun tick() {
        if (!configured()) return
        val now = Calendar.getInstance()
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now.time)
        if (now.get(Calendar.HOUR_OF_DAY) < SEND_HOUR || prefs.getString("sent", "") == today) return
        val error = sendNow()
        if (error == null) prefs.edit().putString("sent", today).apply()
    }

    /** Builds today's mail and sends it. Returns null when sent, else the reason. */
    suspend fun sendNow(): String? {
        if (!configured()) return "Save the Gmail address and its app password first"
        val dayStart = DayTimeline.startOfDay(System.currentTimeMillis())
        app.dayDigests.refreshNow(dayStart)
        delay(60_000L) // the digest is rebuilt in the background
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val body = body(dayStart)
        return withContext(Dispatchers.IO) {
            runCatching {
                send(address(), app.secretStore.googleSecret("mail_pass"), recipient(), "OpenMemo · $date", body)
            }.fold(
                { DebugLog.line("APP", "Daily email sent (${body.length} chars)"); null },
                { DebugLog.line("APP", "Daily email failed: ${it.message}"); it.message ?: "failed" }
            )
        }
    }

    private fun body(dayStart: Long): String {
        val d = app.dayDigests.state(dayStart).value.digest
        val calls = app.callMemory.callsSince(dayStart)
        val hm = SimpleDateFormat("HH:mm", Locale.US)
        val out = StringBuilder()
        if (d == null && calls.isEmpty()) out.append("Hoy no hay notas ni llamadas guardadas.\n")
        if (d != null) {
            out.append("RESUMEN\n").append(d.summary.trim()).append("\n")
            if (d.tasks.isNotEmpty()) {
                out.append("\nPENDIENTES\n")
                d.tasks.forEach { t ->
                    out.append("- ").append(t.text)
                    if (t.time.isNotBlank()) out.append(" (").append(t.time).append(")")
                    if (t.who.isNotBlank()) out.append(" · ").append(t.who)
                    out.append("\n")
                }
            }
            if (d.wishes.isNotEmpty()) {
                out.append("\nWISHES\n")
                d.wishes.forEach { out.append("- ").append(it).append("\n") }
            }
            if (d.people.isNotEmpty()) {
                out.append("\nPERSONAS\n")
                d.people.forEach { out.append("- ").append(it.name).append(": ").append(it.about).append("\n") }
            }
        }
        if (calls.isNotEmpty()) {
            out.append("\nLLAMADAS\n")
            calls.forEach { c ->
                out.append("- ").append(hm.format(Date(c.lastCallMs))).append(" ").append(c.name).append(": ").append(c.lastSummary.trim()).append("\n")
                c.pending.forEach { out.append("    pendiente: ").append(it).append("\n") }
            }
        }
        return out.toString()
    }

    companion object {
        const val SEND_HOUR = 21

        private fun b64(text: String) = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

        /** Minimal SMTP over TLS (smtp.gmail.com:465, AUTH LOGIN). Throws with the server's answer on refusal. */
        fun send(user: String, password: String, to: String, subject: String, body: String) {
            (SSLSocketFactory.getDefault().createSocket("smtp.gmail.com", 465)).use { socket ->
                socket.soTimeout = 30_000
                val input = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.US_ASCII))
                val output = socket.getOutputStream()
                fun read(): String {
                    var line: String
                    do { line = input.readLine() ?: throw IOException("mail server closed the connection") } while (line.length > 3 && line[3] == '-')
                    return line
                }
                fun expect(code: String, what: String): String {
                    val answer = read()
                    if (!answer.startsWith(code)) throw IOException("$what: ${answer.take(160)}")
                    return answer
                }
                fun say(line: String) {
                    output.write((line + "\r\n").toByteArray(Charsets.US_ASCII))
                    output.flush()
                }
                expect("220", "mail server")
                say("EHLO openmemo"); expect("250", "EHLO")
                say("AUTH LOGIN"); expect("334", "sign-in")
                say(b64(user)); expect("334", "sign-in")
                say(b64(password)); expect("235", "Gmail did not accept the address or app password")
                say("MAIL FROM:<$user>"); expect("250", "sender")
                say("RCPT TO:<$to>"); expect("250", "recipient")
                say("DATA"); expect("354", "DATA")
                say("From: OpenMemo <$user>")
                say("To: <$to>")
                say("Subject: =?UTF-8?B?${b64(subject)}?=")
                say("MIME-Version: 1.0")
                say("Content-Type: text/plain; charset=UTF-8")
                say("Content-Transfer-Encoding: base64")
                say("")
                b64(body).chunked(76).forEach { say(it) }
                say("."); expect("250", "message")
                say("QUIT")
            }
        }
    }
}
