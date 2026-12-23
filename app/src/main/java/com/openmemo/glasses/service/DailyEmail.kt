package com.openmemo.glasses.service

import android.content.Context
import android.util.Base64
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.data.DebugLog
import com.openmemo.glasses.data.TranscriptionEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Every evening, mails the day (summary, tasks, wishes, people, calls) to the user's own Gmail, through
 * Gmail's SMTP with an app password. A mail in the inbox is also something Claude can read (Gmail connector).
 *
 * A day whose mail could not go out (phone off, no connection) is sent as soon as it can be. Notes and calls
 * that arrive after their day's mail go into the next one.
 */
class DailyEmail(private val app: OpenMemoApp) {
    private val prefs = app.getSharedPreferences("daily_email", Context.MODE_PRIVATE)
    private val mutex = Mutex()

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
                runCatching { withContext(Dispatchers.IO) { app.callMemory.retryNotes() } }
                runCatching { tick() }.onFailure { DebugLog.line("APP", "Daily email step failed: ${it.message}") }
            }
        }
    }

    private fun dateOf(dayStart: Long) = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(dayStart))
    private fun dayBefore(dayStart: Long, days: Int): Long =
        Calendar.getInstance().apply { timeInMillis = dayStart; add(Calendar.DAY_OF_YEAR, -days) }.timeInMillis

    /** When [dayStart]'s own mail went out, 0 if it did not. */
    private fun sentAt(dayStart: Long) = prefs.getLong("sent_at_" + dateOf(dayStart), 0L)

    private suspend fun tick() {
        if (!configured()) return
        val now = System.currentTimeMillis()
        val today = DayTimeline.startOfDay(now)
        // First run of this version: earlier days were handled by the old one.
        if (!prefs.contains("since")) {
            val edit = prefs.edit().putLong("since", today)
            if (prefs.getString("sent", "") == dateOf(today)) edit.putLong("sent_at_" + dateOf(today), now)
            edit.apply()
        }
        val since = prefs.getLong("since", today)
        for (back in LATE_DAYS downTo 1) {
            val day = dayBefore(today, back)
            if (day < since || sentAt(day) != 0L) continue
            if (hasAnything(day)) deliver(day, final = true)
            else prefs.edit().putLong("sent_at_" + dateOf(day), now).apply()
        }
        if (Calendar.getInstance().get(Calendar.HOUR_OF_DAY) >= SEND_HOUR && sentAt(today) == 0L) deliver(today, final = true)
    }

    private fun hasAnything(dayStart: Long) =
        notesOf(dayStart).isNotEmpty() || app.callMemory.callLog(dayStart, nextDay(dayStart)).isNotEmpty()

    private fun nextDay(dayStart: Long) = dayBefore(dayStart, -1)

    /** Builds today's mail and sends it (the "Send now" button). Returns null when sent, else the reason. */
    suspend fun sendNow(): String? {
        if (!configured()) return "Save the Gmail address and its app password first"
        return deliver(DayTimeline.startOfDay(System.currentTimeMillis()), final = false)
    }

    /** [final]: this is the day's own evening mail, so what comes later belongs to the next one. */
    private suspend fun deliver(dayStart: Long, final: Boolean): String? = mutex.withLock {
        // Let what is being written finish first, but not for ever.
        for (i in 0 until 10) { if (app.dayNotes.idle()) break; delay(30_000L) }
        runCatching { withContext(Dispatchers.IO) { app.callMemory.retryNotes() } }
        val notes = notesOf(dayStart)
        val digestOk = app.dayDigests.refreshAndWait(dayStart, full = true)
        val lastHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY) >= 23 || dayStart != DayTimeline.startOfDay(System.currentTimeMillis())
        if (final && !digestOk && !lastHour) {
            DebugLog.line("APP", "Daily email: the summary failed; trying again in 10 minutes")
            return@withLock "the summary failed"
        }
        val sendMs = System.currentTimeMillis()
        val earlier = (1..LATE_DAYS).map { dayBefore(dayStart, it) }.associateWith { notesOf(it) }
        val body = body(dayStart, digestOk)
        withContext(Dispatchers.IO) {
            runCatching {
                send(address(), app.secretStore.googleSecret("mail_pass"), recipient(), "OpenMemo · ${dateOf(dayStart)}", body)
            }.fold(
                {
                    DebugLog.line("APP", "Daily email sent for ${dateOf(dayStart)} (${body.length} chars)")
                    if (final) {
                        prefs.edit().putLong("sent_at_" + dateOf(dayStart), sendMs).apply()
                        runCatching { mailedFile(dayStart).writeText(notes.joinToString("\n")) }
                        // The late items of the days before went out with this mail.
                        for ((d, had) in earlier) {
                            if (sentAt(d) != 0L) {
                                prefs.edit().putLong("sent_at_" + dateOf(d), sendMs).apply()
                                if (mailedFile(d).exists()) runCatching { mailedFile(d).writeText(had.joinToString("\n")) }
                            }
                        }
                    }
                    null
                },
                { DebugLog.line("APP", "Daily email failed: ${it.message}"); it.message ?: "failed" }
            )
        }
    }

    private fun notesOf(dayStart: Long): List<String> =
        app.recordings.recordings.value.firstOrNull { it.id == DayTimeline.dayId(dayStart) }?.notes.orEmpty()
            .lines().filter { it.isNotBlank() }

    private fun mailedFile(dayStart: Long) = File(app.recordings.dirOf(DayTimeline.dayId(dayStart)), "notes-mailed.txt")

    /** Notes of [dayStart] that arrived after its own mail. */
    private fun lateNotes(dayStart: Long): List<String> {
        if (sentAt(dayStart) == 0L || !mailedFile(dayStart).exists()) return emptyList()
        return notesOf(dayStart) - mailedFile(dayStart).readLines().toSet()
    }

    private fun body(dayStart: Long, digestOk: Boolean): String {
        val d = app.dayDigests.state(dayStart).value.digest
        val end = nextDay(dayStart)
        val calls = app.callMemory.callLog(dayStart, end)
        val notes = notesOf(dayStart)
        val hm = SimpleDateFormat("HH:mm", Locale.US)
        val out = StringBuilder()
        fun call(c: com.openmemo.glasses.ai.CallLogEntry) {
            out.append("- ").append(hm.format(Date(c.atMs))).append(" ").append(c.name).append(": ").append(c.summary.trim()).append("\n")
            c.pending.forEach { out.append("    pendiente: ").append(it).append("\n") }
        }
        if (notes.isEmpty() && calls.isEmpty()) out.append("Hoy no hay notas ni llamadas guardadas.\n")
        if (d != null && digestOk && notes.isNotEmpty()) {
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
            if (d.verify.isNotEmpty()) {
                out.append("\nPOR VERIFICAR (no se oyó claro)\n")
                d.verify.forEach { out.append("- ").append(it).append("\n") }
            }
            if (d.wishes.isNotEmpty()) {
                out.append("\nWISHES\n")
                d.wishes.forEach { out.append("- ").append(it).append("\n") }
            }
            if (d.people.isNotEmpty()) {
                out.append("\nPERSONAS\n")
                d.people.forEach { out.append("- ").append(it.name).append(": ").append(it.about).append("\n") }
            }
        } else if (notes.isNotEmpty()) {
            out.append("NOTAS (el resumen falló; van tal cual)\n")
            notes.forEach { out.append(it).append("\n") }
        }
        if (calls.isNotEmpty()) {
            out.append("\nLLAMADAS\n")
            calls.forEach(::call)
        }
        val unread = app.recordings.recordings.value.filter {
            it.kind == RecordingKind.CALL && it.startedAtMs in dayStart until end && it.transcript == null
        }.sortedBy { it.startedAtMs }
        if (unread.isNotEmpty()) out.append("\nLLAMADAS SIN TRANSCRIBIR TODAVÍA: ")
            .append(unread.joinToString { hm.format(Date(it.startedAtMs)) }).append("\n")
        for (back in LATE_DAYS downTo 1) {
            val day = dayBefore(dayStart, back)
            val lateNotes = lateNotes(day)
            val lateCalls = if (sentAt(day) == 0L) emptyList()
                else app.callMemory.callLog(day, nextDay(day)).filter { it.savedMs > sentAt(day) }
            if (lateNotes.isEmpty() && lateCalls.isEmpty()) continue
            out.append("\nDEL ").append(dateOf(day)).append(", LLEGÓ DESPUÉS DEL CORREO\n")
            lateNotes.forEach { out.append(it).append("\n") }
            lateCalls.forEach(::call)
        }
        val s = app.settingsStore.settings.value
        if (s.allDayEnabled && s.allDayUseGlassesMic && s.transcriptionEngine != TranscriptionEngine.OFF) {
            val id = DayTimeline.dayId(dayStart)
            val to = minOf(System.currentTimeMillis(), dayStart + 22 * 3600_000L)
            val gaps = DayCoverage.gaps(app.recordings.coverage(id), app.recordings.waitingPartStarts(id), dayStart + 8 * 3600_000L, to)
            if (gaps.isNotEmpty()) {
                out.append("\nHORAS SIN NOTAS\n")
                gaps.forEach { out.append("- ").append(it).append("\n") }
            }
        }
        return out.toString()
    }

    companion object {
        const val SEND_HOUR = 21
        /** How many days back a missed mail or a late note is still sent. */
        private const val LATE_DAYS = 3

        private fun b64(text: String) = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

        /** Minimal SMTP over TLS (smtp.gmail.com:465, AUTH LOGIN). Throws with the server's answer on refusal. */
        fun send(user: String, password: String, to: String, subject: String, body: String) {
            (SSLSocketFactory.getDefault().createSocket("smtp.gmail.com", 465) as SSLSocket).use { socket ->
                // A plain SSLSocket accepts any valid certificate, whoever it belongs to: check that it is Gmail's.
                socket.sslParameters = socket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                socket.soTimeout = 30_000
                socket.startHandshake()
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
