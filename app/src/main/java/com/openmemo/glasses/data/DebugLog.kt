package com.openmemo.glasses.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The app's activity log, kept as a file on this phone: every packet to and from the glasses and the app's own
 * notes (what it read from Gemini, which button it pressed), with the time. Nothing leaves the phone unless the
 * user shares it (Settings → Advanced). It contains what was shown on the glasses (notification text included),
 * never audio and never API keys.
 */
object DebugLog {
    private const val MAX_BYTES = 3L * 1024 * 1024
    private val writer = Executors.newSingleThreadExecutor()
    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    @Volatile private var file: File? = null

    fun init(context: Context) {
        val dir = File(context.filesDir, "logs")
        dir.mkdirs()
        file = File(dir, "openmemo-log.txt")
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        line("APP", "--- OpenMemo $version started on ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} ---")
    }

    fun line(tag: String, text: String) {
        val target = file ?: return
        val time = synchronized(stamp) { stamp.format(Date()) }
        writer.execute {
            runCatching {
                if (target.length() > MAX_BYTES) {
                    val older = File(target.parentFile, "openmemo-log.1.txt")
                    older.delete()
                    target.renameTo(older)
                }
                target.appendText("$time [$tag] $text\n")
            }
        }
    }

    /** Copies the log into the phone's Downloads folder and returns it for sharing; null when that is not possible. */
    fun export(context: Context): Uri? {
        val target = file ?: return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        runCatching { writer.submit(Runnable { }).get() } // everything queued so far is on disk
        return runCatching {
            val name = "OpenMemo-log-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + ".txt"
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            context.contentResolver.openOutputStream(uri)?.use { out ->
                val older = File(target.parentFile, "openmemo-log.1.txt")
                if (older.exists()) older.inputStream().use { it.copyTo(out) }
                if (target.exists()) target.inputStream().use { it.copyTo(out) }
            }
            uri
        }.getOrNull()
    }
}
