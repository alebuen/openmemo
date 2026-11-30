package com.openmemo.glasses.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.openmemo.glasses.data.SecretStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Google sign-in with a "Desktop app" OAuth client: OpenMemo's default one (built in from the git-ignored
 * google-oauth.properties, see app/build.gradle.kts) or the user's own, whose client ID and secret they enter
 * in Settings → Storage. Sign-in runs in the browser (OAuth with PKCE and a
 * loopback redirect to this phone, http://127.0.0.1:port), once; the refresh token is kept encrypted and access
 * tokens are refreshed silently. Google meant this flow for computers; it works on the phone because the
 * redirect is caught by the app itself.
 */
class OwnGoogleApp(context: Context, private val secrets: SecretStore) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("google_own_app", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    @Volatile private var accessToken: String? = null
    @Volatile private var expiresAtMs = 0L

    /** [custom] = the user's own app instead of the built-in default. */
    data class State(val configured: Boolean, val signedIn: Boolean, val custom: Boolean, val busy: Boolean = false, val error: String? = null)

    private val _state = MutableStateFlow(State(configured = clientId.isNotEmpty(), signedIn = secrets.googleSecret(REFRESH).isNotEmpty(), custom = custom))
    val state: StateFlow<State> = _state.asStateFlow()

    private val custom: Boolean get() = prefs.contains("client_id")

    /** The user's own client, else the built-in default (empty when the build has none). */
    val clientId: String get() = prefs.getString("client_id", null) ?: com.openmemo.glasses.BuildConfig.GOOGLE_CLIENT_ID

    private fun clientSecret(): String = if (custom) secrets.googleSecret(SECRET) else com.openmemo.glasses.BuildConfig.GOOGLE_CLIENT_SECRET

    /** Uses the user's app from now on (until [clear]); the next step is [signIn]. */
    fun configure(id: String, secret: String) {
        prefs.edit().putString("client_id", id.trim()).apply()
        secrets.setGoogleSecret(SECRET, secret.trim())
        secrets.setGoogleSecret(REFRESH, "")
        accessToken = null
        _state.value = State(configured = true, signedIn = false, custom = true)
    }

    /** Back to OpenMemo's default app; sign in again. */
    fun clear() {
        prefs.edit().remove("client_id").apply()
        secrets.setGoogleSecret(SECRET, "")
        secrets.setGoogleSecret(REFRESH, "")
        accessToken = null
        _state.value = State(configured = clientId.isNotEmpty(), signedIn = false, custom = false)
    }

    /** The scopes changed (Gmail switched on): the old sign-in doesn't cover them, so sign in again. */
    fun signOut() {
        secrets.setGoogleSecret(REFRESH, "")
        accessToken = null
        _state.value = _state.value.copy(signedIn = false)
    }

    /** An access token, or null when the user has to sign in in the browser first. Blocking network call. */
    @Synchronized
    fun token(): String? {
        accessToken?.takeIf { System.currentTimeMillis() < expiresAtMs - 60_000L }?.let { return it }
        val refresh = secrets.googleSecret(REFRESH).ifEmpty { return null }
        val res = tokenRequest(FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", refresh))
        if (res == null) {
            // Refresh token revoked or expired (Google expires them after 7 days while the app is in "Testing").
            secrets.setGoogleSecret(REFRESH, "")
            _state.value = _state.value.copy(signedIn = false, error = "Sign in again (Google ended the sign-in)")
            return null
        }
        return remember(res)
    }

    /**
     * Opens Google's sign-in page in the browser and waits (up to 5 minutes) for Google to send the browser back
     * to this phone with the result.
     */
    fun signIn(scopes: List<String>) {
        _state.value = _state.value.copy(busy = true, error = null)
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val redirect = "http://127.0.0.1:${server.localPort}"
        val verifier = random(48)
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val expectedState = random(16)
        val url = Uri.parse("https://accounts.google.com/o/oauth2/v2/auth").buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("redirect_uri", redirect)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", scopes.joinToString(" "))
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("access_type", "offline")
            .appendQueryParameter("prompt", "consent")
            .appendQueryParameter("state", expectedState)
            .build()
        scope.launch {
            val result = runCatching {
                server.soTimeout = 5 * 60_000
                server.use { s ->
                    s.accept().use { socket ->
                        val line = socket.getInputStream().bufferedReader().readLine().orEmpty() // GET /?code=…&state=… HTTP/1.1
                        val query = line.substringAfter("?", "").substringBefore(" ")
                        val params = query.split("&").filter { "=" in it }
                            .associate { URLDecoder.decode(it.substringBefore("="), "UTF-8") to URLDecoder.decode(it.substringAfter("="), "UTF-8") }
                        val ok = params["state"] == expectedState && params["code"] != null
                        val page = if (ok) "Signed in. You can go back to OpenMemo." else "Sign-in didn't finish: ${params["error"] ?: "unexpected answer"}"
                        socket.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nConnection: close\r\n\r\n" +
                            "<html><body style='font-family:sans-serif;font-size:20px;padding:24px'>$page</body></html>").toByteArray())
                        check(ok) { params["error"] ?: "Google didn't send a sign-in code" }
                        params.getValue("code")
                    }
                }
            }.mapCatching { code ->
                tokenRequest(FormBody.Builder().add("grant_type", "authorization_code").add("code", code)
                    .add("redirect_uri", redirect).add("code_verifier", verifier)) ?: throw IOException("Google refused the sign-in code")
            }
            result.onSuccess { res ->
                res.optString("refresh_token").takeIf { it.isNotEmpty() }?.let { secrets.setGoogleSecret(REFRESH, it) }
                remember(res)
                _state.value = State(configured = true, signedIn = true, custom = custom)
            }.onFailure { e ->
                Log.w(TAG, "own Google app sign-in failed: ${e.message}")
                _state.value = _state.value.copy(busy = false, error = e.message)
            }
        }
        appContext.startActivity(Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun remember(res: JSONObject): String {
        val token = res.getString("access_token")
        accessToken = token
        expiresAtMs = System.currentTimeMillis() + res.optLong("expires_in", 3600) * 1000L
        return token
    }

    /** POST to Google's token endpoint with the client credentials; null when Google says no. */
    private fun tokenRequest(form: FormBody.Builder): JSONObject? {
        val body = form.add("client_id", clientId).add("client_secret", clientSecret()).build()
        http.newCall(Request.Builder().url("https://oauth2.googleapis.com/token").post(body).build()).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (res.code in 400..499) {
                Log.w(TAG, "token request refused: ${runCatching { JSONObject(text).optString("error") }.getOrNull()}")
                return null
            }
            if (!res.isSuccessful) throw IOException("Google sign-in HTTP ${res.code}")
            return JSONObject(text)
        }
    }

    private fun random(bytes: Int): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(bytes).also { SecureRandom().nextBytes(it) })

    private companion object {
        const val TAG = "OpenMemoGoogleApp"
        const val SECRET = "own_client_secret"
        const val REFRESH = "own_refresh_token"
    }
}
