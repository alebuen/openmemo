package com.openmemo.glasses.storage

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

data class DriveSyncState(
    val enabled: Boolean = false,
    val connected: Boolean = false,
    val syncing: Boolean = false,
    val lastSyncMs: Long = 0L,
    val files: Int = 0,
    val error: String? = null
)

/**
 * Copies the user's text data (About me, each day's notes, digest, timeline, transcript, the AI's files) to an
 * "OpenMemo" folder in their Google Drive, with the Google account already on the phone. Uses the drive.file
 * scope: the app sees only files it created. Two-way for those files: edits made in Drive come back to the phone
 * (where the memory agent works), files deleted on the phone go to Drive's trash. Audio stays on the phone.
 * Needs an Android OAuth client for this app (package + signing SHA-1) in a Google Cloud project with the
 * Drive API on (docs/GOOGLE_DRIVE.md).
 */
class DriveSync(private val context: Context, private val root: File, private val access: GoogleAccess) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val prefs = context.getSharedPreferences("drive_sync", Context.MODE_PRIVATE)
    private val indexFile = File(context.filesDir, "drive-index.json")
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS).writeTimeout(120, TimeUnit.SECONDS).build() // audio parts are a few MB
    private val _state = MutableStateFlow(DriveSyncState(enabled = prefs.getBoolean("enabled", false), lastSyncMs = prefs.getLong("last_sync", 0L)))
    val state: StateFlow<DriveSyncState> = _state.asStateFlow()

    init {
        scope.launch {
            while (true) {
                if (_state.value.enabled) sync(interactive = false)
                delay(INTERVAL_MS)
            }
        }
    }

    fun setEnabled(on: Boolean) {
        prefs.edit().putBoolean("enabled", on).apply()
        _state.value = _state.value.copy(enabled = on, error = null)
        if (on) syncNow()
    }

    fun syncNow() {
        scope.launch { sync(interactive = true) }
    }

    private suspend fun sync(interactive: Boolean) = mutex.withLock {
        val token = runCatching { access.token(interactive) }.getOrElse { e ->
            _state.value = _state.value.copy(error = "Google sign-in: ${e.message}", connected = false)
            return@withLock
        }
        if (token == null) {
            // First time (or access withdrawn): the user has to pick the account and allow access.
            _state.value = _state.value.copy(connected = false,
                error = if (interactive) null else "Open Settings → Storage to connect Google Drive")
            return@withLock
        }
        _state.value = _state.value.copy(connected = true, syncing = true, error = null)
        val result = runCatching { pull(token); upload(token) }
        val now = System.currentTimeMillis()
        result.onSuccess { count ->
            prefs.edit().putLong("last_sync", now).apply()
            Log.i(TAG, "synced $count files to Google Drive")
        }.onFailure { Log.w(TAG, "sync failed: ${it.message}") }
        _state.value = _state.value.copy(syncing = false, lastSyncMs = if (result.isSuccess) now else _state.value.lastSyncMs,
            files = index().length(), error = result.exceptionOrNull()?.message)
    }

    // --- upload ------------------------------------------------------------------------------------

    /**
     * Uploads text files that changed since their last sync, and moves to Drive's trash the copies of files
     * deleted on the phone (the AI deleting a note). Returns how many files were uploaded.
     */
    private fun upload(token: String): Int {
        val index = index()
        val folders = HashMap<String, String>() // relative folder path -> Drive folder id
        var uploaded = 0
        val present = mutableSetOf<String>()
        for (file in syncedFiles()) {
            val rel = file.relativeTo(root).path
            present += rel
            val known = index.optJSONObject(rel)
            if (known != null && known.getLong("modified") >= file.lastModified()) continue
            val parent = folderId(token, file.parentFile!!.relativeTo(root).path, folders)
            val remote = putFile(token, file, parent, known?.getString("id"))
            index.put(rel, JSONObject().put("id", remote.getString("id")).put("modified", file.lastModified())
                .put("remote", remote.getString("modifiedTime")))
            indexFile.writeText(index.toString())
            uploaded++
        }
        // Only the AI's deleted notes follow to Drive's trash. Old audio and raw transcripts the phone cleans up
        // stay in Drive: that is the archive.
        for (rel in (index.keys().asSequence().toList() - present).filter { it.startsWith("notes/") }) {
            call(Request.Builder().url("$API/files/${index.getJSONObject(rel).getString("id")}?fields=id")
                .patch(JSONObject().put("trashed", true).toString().toRequestBody(JSON)), token)
            index.remove(rel)
            indexFile.writeText(index.toString())
        }
        return uploaded
    }

    /**
     * Brings back edits made in Drive to the app's files (drive.file sees only those): every file changed in Drive
     * since the last pull replaces the phone's copy, unless the phone's copy changed too - then the phone wins.
     */
    private fun pull(token: String) {
        val index = index()
        val byId = index.keys().asSequence().associateBy { index.getJSONObject(it).getString("id") }
        if (byId.isEmpty()) return
        val since = prefs.getString("pulled_since", null)
        val startedAt = java.time.Instant.now().minusSeconds(60).toString()
        val q = "mimeType != 'application/vnd.google-apps.folder' and trashed = false" + (since?.let { " and modifiedTime > '$it'" } ?: "")
        var pageToken: String? = null
        do {
            val res = JSONObject(call(Request.Builder().url("$API/files?q=${java.net.URLEncoder.encode(q, "UTF-8")}" +
                "&fields=nextPageToken,files(id,modifiedTime)&pageSize=200" + (pageToken?.let { "&pageToken=$it" } ?: "")).get(), token))
            val files = res.optJSONArray("files") ?: org.json.JSONArray()
            for (i in 0 until files.length()) {
                val f = files.getJSONObject(i)
                val rel = byId[f.getString("id")]?.takeIf { File(it).extension in TEXT } ?: continue
                val entry = index.getJSONObject(rel)
                if (entry.optString("remote") == f.getString("modifiedTime")) continue // our own upload
                val local = File(root, rel)
                if (local.exists() && local.lastModified() > entry.getLong("modified")) continue // edited on both: the phone wins
                local.parentFile!!.mkdirs()
                local.writeText(call(Request.Builder().url("$API/files/${f.getString("id")}?alt=media").get(), token))
                entry.put("modified", local.lastModified()).put("remote", f.getString("modifiedTime"))
                indexFile.writeText(index.toString())
                Log.i(TAG, "took $rel from Google Drive")
            }
            pageToken = res.optString("nextPageToken").ifEmpty { null }
        } while (pageToken != null)
        prefs.edit().putString("pulled_since", startedAt).apply()
    }

    /** Text the AI and the user wrote: notes, digests, timelines, transcripts, About me, the AI's files. No audio. */
    private fun syncedFiles(): List<File> {
        val settled = System.currentTimeMillis() - AUDIO_SETTLED_MS
        return root.walkTopDown()
            .filter { it.isFile && it.name !in LOCAL_ONLY && com.openmemo.glasses.ai.MemoryAgent.isUserData(it.relativeTo(root).path) }
            // Audio parts once finished (the one being recorded keeps growing), when audio backup is on.
            .filter { it.extension in TEXT || (it.extension in AUDIO && audioBackup && it.lastModified() < settled) }
            .toList()
    }

    /**
     * For the memory agent: full-text search over the app's files in Drive (old transcripts the phone no
     * longer keeps included). Returns "path | Drive id" lines. Blocking.
     */
    fun search(query: String): List<String> {
        val token = kotlinx.coroutines.runBlocking { access.token(interactive = false) } ?: throw IOException("Google Drive isn't connected")
        val q = "fullText contains '${query.replace("\\", "\\\\").replace("'", "\\'")}' and trashed = false and " +
            "mimeType != 'application/vnd.google-apps.folder'"
        val res = JSONObject(call(Request.Builder().url("$API/files?q=${java.net.URLEncoder.encode(q, "UTF-8")}" +
            "&fields=files(id,name,modifiedTime)&pageSize=30").get(), token))
        val index = index()
        val byId = index.keys().asSequence().associateBy { index.getJSONObject(it).getString("id") }
        val files = res.optJSONArray("files") ?: return emptyList()
        return (0 until files.length()).map { files.getJSONObject(it) }.map { f -> "${byId[f.getString("id")] ?: f.getString("name")} | ${f.getString("id")}" }
    }

    /** For the memory agent: the text of one of the app's files in Drive, by its Drive id. Blocking. */
    fun readText(id: String): String {
        val token = kotlinx.coroutines.runBlocking { access.token(interactive = false) } ?: throw IOException("Google Drive isn't connected")
        val meta = JSONObject(call(Request.Builder().url("$API/files/$id?fields=name").get(), token))
        if (File(meta.getString("name")).extension !in TEXT) return "Not a text file (audio can't be read)."
        return call(Request.Builder().url("$API/files/$id?alt=media").get(), token)
    }

    val enabled: Boolean get() = _state.value.enabled

    /** Also back up recordings' audio (about 7 MB per recorded hour). */
    var audioBackup: Boolean
        get() = prefs.getBoolean("audio", true)
        set(on) { prefs.edit().putBoolean("audio", on).apply(); _state.value = _state.value.copy() }

    /**
     * Whether the phone may delete [file] to free space: always when Drive backup is off, else only once
     * Drive has its current version.
     */
    fun mayDelete(file: File): Boolean {
        if (!_state.value.enabled || (file.extension in AUDIO && !audioBackup)) return true
        val entry = index().optJSONObject(file.relativeTo(root).path) ?: return false
        return entry.getLong("modified") >= file.lastModified()
    }

    private fun index(): JSONObject = if (indexFile.exists()) JSONObject(indexFile.readText()) else JSONObject()

    /** The Drive folder for a relative path under "OpenMemo", created when missing (ids cached in prefs). */
    private fun folderId(token: String, relPath: String, cache: HashMap<String, String>): String {
        val path = if (relPath.isEmpty() || relPath == ".") ROOT_FOLDER else "$ROOT_FOLDER/$relPath"
        cache[path]?.let { return it }
        prefs.getString("folder:$path", null)?.let { cache[path] = it; return it }
        val parent = path.substringBeforeLast('/', "").takeIf { it.isNotEmpty() }?.let { p ->
            folderId(token, p.removePrefix(ROOT_FOLDER).trimStart('/'), cache)
        }
        val meta = JSONObject().put("name", path.substringAfterLast('/')).put("mimeType", "application/vnd.google-apps.folder")
        if (parent != null) meta.put("parents", org.json.JSONArray().put(parent))
        val res = call(Request.Builder().url("$API/files?fields=id")
            .post(meta.toString().toRequestBody(JSON)), token)
        val id = JSONObject(res).getString("id")
        prefs.edit().putString("folder:$path", id).apply()
        cache[path] = id
        return id
    }

    /** Creates or replaces one file (multipart upload). Returns its Drive id and modifiedTime. */
    private fun putFile(token: String, file: File, parent: String, existingId: String?): JSONObject {
        val meta = JSONObject().put("name", file.name)
        if (existingId == null) meta.put("parents", org.json.JSONArray().put(parent))
        val body = MultipartBody.Builder().setType("multipart/related".toMediaType())
            .addPart(meta.toString().toRequestBody(JSON))
            .addPart(file.asRequestBody(mime(file).toMediaType()))
            .build()
        val request = if (existingId == null) Request.Builder().url("$UPLOAD/files?uploadType=multipart&fields=id,modifiedTime").post(body)
        else Request.Builder().url("$UPLOAD/files/$existingId?uploadType=multipart&fields=id,modifiedTime").patch(body)
        return JSONObject(call(request, token))
    }

    private fun call(builder: Request.Builder, token: String): String {
        http.newCall(builder.header("Authorization", "Bearer $token").build()).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                val reason = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrNull()
                throw IOException("Google Drive HTTP ${res.code}" + (reason?.let { ": $it" } ?: ""))
            }
            return text
        }
    }

    private fun mime(file: File) = when (file.extension) {
        "md" -> "text/markdown"; "json" -> "application/json"; "ogg" -> "audio/ogg"; "m4a" -> "audio/mp4"; else -> "text/plain"
    }

    private companion object {
        const val TAG = "OpenMemoDrive"
        const val API = "https://www.googleapis.com/drive/v3"
        const val UPLOAD = "https://www.googleapis.com/upload/drive/v3"
        const val ROOT_FOLDER = "OpenMemo"
        const val INTERVAL_MS = 30 * 60_000L
        val TEXT = setOf("md", "json", "txt")
        val AUDIO = setOf("ogg", "m4a")
        /** An audio part untouched this long is finished. */
        const val AUDIO_SETTLED_MS = 5 * 60_000L
        val JSON = "application/json; charset=UTF-8".toMediaType()
        /** App bookkeeping, not the user's data. */
        val LOCAL_ONLY = setOf("meta.json", "transcribed-parts.txt", "media.txt")
    }
}
