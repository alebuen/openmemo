package com.openmemo.glasses.storage

import android.app.PendingIntent
import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await

/**
 * Sign-in with the Google account already on the phone, shared by Drive backup and Gmail. One consent
 * screen covers every scope that is switched on (see [scopes]); Google remembers it, so later token
 * requests are silent. Needs an Android OAuth client for this app (docs/GOOGLE_DRIVE.md).
 */
class GoogleAccess(context: Context, val ownApp: OwnGoogleApp) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("google_access", Context.MODE_PRIVATE)

    private val _needsConsent = MutableStateFlow<PendingIntent?>(null)
    /** Google needs the user to pick the account / allow access: launch this from an activity. */
    val needsConsent: StateFlow<PendingIntent?> = _needsConsent.asStateFlow()

    private val _gmailEnabled = MutableStateFlow(prefs.getBoolean("gmail", false))
    /** The AI may use the user's Gmail (full access, see [GmailClient]). Off until the user turns it on. */
    val gmailEnabled: StateFlow<Boolean> = _gmailEnabled.asStateFlow()

    fun setGmailEnabled(on: Boolean) {
        prefs.edit().putBoolean("gmail", on).apply()
        _gmailEnabled.value = on
        if (on && ownApp.state.value.configured) ownApp.signOut() // its sign-in has to include Gmail now
    }

    /** The scopes as Google's URLs, for the browser sign-in with the user's own app. */
    fun scopeUrls(): List<String> = scopes().map { it.scopeUri }

    /** Scopes Drive backup and (when on) Gmail need. Adding one asks the user again, once. */
    private fun scopes(): List<Scope> = buildList {
        add(Scope(DRIVE_FILE_SCOPE))
        if (_gmailEnabled.value) add(Scope(GMAIL_FULL_SCOPE))
    }

    /**
     * An access token for [scopes], or null when the user has to agree first: with [interactive] the consent
     * screen is queued in [needsConsent].
     */
    suspend fun token(interactive: Boolean): String? {
        // The user's own Google app: browser sign-in once (Settings → Storage), then silent refreshes.
        if (ownApp.state.value.configured) return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ownApp.token() }
        val result = Identity.getAuthorizationClient(appContext)
            .authorize(AuthorizationRequest.builder().setRequestedScopes(scopes()).build()).await()
        val token = result.accessToken
        if (token == null) _needsConsent.value = if (interactive) result.pendingIntent else null
        return token
    }

    /** The consent screen was closed (whatever the outcome); the next [token] call tells if it worked. */
    fun consentDone() {
        _needsConsent.value = null
    }

    companion object {
        const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        /** Read, write, send, label and delete mail. The only Gmail scope that also allows moving mail to trash. */
        const val GMAIL_FULL_SCOPE = "https://mail.google.com/"
    }
}
