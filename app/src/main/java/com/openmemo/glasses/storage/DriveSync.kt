package com.openmemo.glasses.storage

import android.app.PendingIntent
import android.content.Context
import android.util.Log
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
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
import kotlinx.coroutines.tasks.await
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
    val error: String? = null,
    /** Set when Google needs the user to choose an account or consent (show it from an activity). */
    val needsConsent: PendingIntent? = null
)

/**
 * Copies the user's text data (About me, each day's notes, digest, timeline, transcript, the AI's files) to an
 * "OpenMemo" folder in their Google Drive, with the Google account already on the phone. Uses the drive.file
 * scope: the app sees only files it created. One-way backup, phone → Drive; audio stays on the phone.
 * Needs an Android OAuth client for this app (package + signing SHA-1) in a Google Cloud project with the
 * Drive API on (docs/GOOGLE_DRIVE.md).
 */
class DriveSync(private val context: Context, private val root: File) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val prefs = context.getSharedPreferences("drive_sync", Context.MODE_PRIVATE)
    private val indexFile = File(context.filesDir, "drive-index.json")
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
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
        _state.value = _state.value.copy(enabled = on, error = null, needsConsent = null)
        if (on) syncNow()
    }

    fun syncNow() {
        scope.launch { sync(interactive = true) }
    }

    /** The user went through Google's account/consent screen; continue with its result. */
    fun onConsentResult(data: android.content.Intent?) {
        _state.value = _state.value.copy(needsConsent = null)
        val result = runCatching { Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data) }
        result.onSuccess { scope.launch { sync(interactive = false, given = it) } }
            .onFailure { e -> _state.value = _state.value.copy(error = "Google sign-in: ${e.message}") }
    }

    private suspend fun sync(interactive: Boolean, given: AuthorizationResult? = null) = mutex.withLock {
        val auth = given ?: runCatching { authorize() }.getOrElse { e ->
            _state.value = _state.value.copy(error = "Google sign-in: ${e.message}", connected = false)
            return@withLock
        }
        val token = auth.accessToken
        if (token == null) {
            // First time (or access withdrawn): the user has to pick the account and allow Drive.
            _state.value = _state.value.copy(connected = false, needsConsent = if (interactive) auth.pendingIntent else null,
                error = if (interactive) null else "Open Settings → Storage to connect Google Drive")
            return@withLock
        }
        _state.value = _state.value.copy(connected = true, syncing = true, error = null)
        val result = runCatching { upload(token) }
        val now = System.currentTimeMillis()
        result.onSuccess { count ->
            prefs.edit().putLong("last_sync", now).apply()
            Log.i(TAG, "synced $count files to Google Drive")
        }.onFailure { Log.w(TAG, "sync failed: ${it.message}") }
        _state.value = _state.value.copy(syncing = false, lastSyncMs = if (result.isSuccess) now else _state.value.lastSyncMs,
            files = index().length(), error = result.exceptionOrNull()?.message)
    }

    private suspend fun authorize(): AuthorizationResult {
        val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE))).build()
        return Identity.getAuthorizationClient(context).authorize(request).await()
    }

    // --- upload ------------------------------------------------------------------------------------

    /** Uploads text files that changed since their last upload. Returns how many were uploaded. */
    private fun upload(token: String): Int {
        val index = index()
        val folders = HashMap<String, String>() // relative folder path -> Drive folder id
        var uploaded = 0
        for (file in syncedFiles()) {
            val rel = file.relativeTo(root).path
            val known = index.optJSONObject(rel)
            if (known != null && known.getLong("modified") >= file.lastModified()) continue
            val parent = folderId(token, file.parentFile!!.relativeTo(root).path, folders)
            val id = putFile(token, file, parent, known?.getString("id"))
            index.put(rel, JSONObject().put("id", id).put("modified", file.lastModified()))
            indexFile.writeText(index.toString())
            uploaded++
        }
        return uploaded
    }

    /** Text the AI and the user wrote: notes, digests, timelines, transcripts, About me, the AI's files. No audio. */
    private fun syncedFiles(): List<File> = root.walkTopDown()
        .filter { it.isFile && it.extension in setOf("md", "json", "txt") && it.name !in LOCAL_ONLY }
        .filter { com.openmemo.glasses.ai.MemoryAgent.isUserData(it.relativeTo(root).path) }
        .toList()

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

    /** Creates or replaces one file (multipart upload). Returns its Drive id. */
    private fun putFile(token: String, file: File, parent: String, existingId: String?): String {
        val meta = JSONObject().put("name", file.name)
        if (existingId == null) meta.put("parents", org.json.JSONArray().put(parent))
        val body = MultipartBody.Builder().setType("multipart/related".toMediaType())
            .addPart(meta.toString().toRequestBody(JSON))
            .addPart(file.asRequestBody(mime(file).toMediaType()))
            .build()
        val request = if (existingId == null) Request.Builder().url("$UPLOAD/files?uploadType=multipart&fields=id").post(body)
        else Request.Builder().url("$UPLOAD/files/$existingId?uploadType=multipart&fields=id").patch(body)
        return JSONObject(call(request, token)).getString("id")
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
        "md" -> "text/markdown"; "json" -> "application/json"; else -> "text/plain"
    }

    private companion object {
        const val TAG = "OpenMemoDrive"
        const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val API = "https://www.googleapis.com/drive/v3"
        const val UPLOAD = "https://www.googleapis.com/upload/drive/v3"
        const val ROOT_FOLDER = "OpenMemo"
        const val INTERVAL_MS = 30 * 60_000L
        val JSON = "application/json; charset=UTF-8".toMediaType()
        /** App bookkeeping, not the user's data. */
        val LOCAL_ONLY = setOf("meta.json", "transcribed-parts.txt", "media.txt")
    }
}
