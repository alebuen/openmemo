package com.openmemo.plugins.spotify

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.util.Log
import android.view.KeyEvent
import com.openmemo.glasses.bluetooth.ConnectionState
import com.openmemo.glasses.bluetooth.GlassesTransport
import com.openmemo.glasses.service.MemoNotificationListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class NowPlaying(val title: String, val artist: String, val album: String, val playing: Boolean)

/**
 * Follows Spotify's media session (Android MediaSessionManager; works with the notification access
 * OpenMemo already has). Shows each new song on the glasses and exposes play/pause/skip.
 */
class SpotifyWatcher(private val context: Context, private val transport: GlassesTransport) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val sessions = context.getSystemService(MediaSessionManager::class.java)
    private val listenerComponent = ComponentName(context, MemoNotificationListener::class.java)
    private val prefs = context.getSharedPreferences("plugin_spotify", Context.MODE_PRIVATE)
    private var controller: MediaController? = null
    private var attached = false
    private var lastAnnounced = ""

    private val _nowPlaying = MutableStateFlow<NowPlaying?>(null)
    val nowPlaying: StateFlow<NowPlaying?> = _nowPlaying.asStateFlow()

    private val _hasAccess = MutableStateFlow(false)
    val hasAccess: StateFlow<Boolean> = _hasAccess.asStateFlow()

    private val _showOnGlasses = MutableStateFlow(prefs.getBoolean("show_on_glasses", true))
    val showOnGlasses: StateFlow<Boolean> = _showOnGlasses.asStateFlow()

    fun setShowOnGlasses(value: Boolean) {
        _showOnGlasses.value = value
        prefs.edit().putBoolean("show_on_glasses", value).apply()
    }

    /** Subscribes to media sessions once notification access is granted. Safe to call repeatedly. */
    fun attach() {
        if (attached) return
        try {
            sessions.addOnActiveSessionsChangedListener({ list -> pick(list.orEmpty()) }, listenerComponent)
            pick(sessions.getActiveSessions(listenerComponent))
            attached = true
            _hasAccess.value = true
        } catch (e: SecurityException) {
            // Notification access not granted yet; retried when the listener receives a notification.
            _hasAccess.value = false
            Log.i(TAG, "no notification access yet: ${e.message}")
        }
    }

    fun playPause() = controller?.transportControls?.let { if (_nowPlaying.value?.playing == true) it.pause() else it.play() }

    /** Runs a voice command and confirms it on the glasses (a new song also pops up by itself). */
    fun run(command: SpotifyCommand) {
        val controls = controller?.transportControls
        if (controls == null && command == SpotifyCommand.PLAY) {
            // Spotify isn't running: a media "play" key starts the last music app (as a headset button does).
            val audio = context.getSystemService(AudioManager::class.java)
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
            Log.i(TAG, "Spotify not running: sent a media play key")
            showOnGlasses("Playing")
            return
        }
        if (controls == null) {
            showOnGlasses("Spotify isn't playing")
            return
        }
        when (command) {
            SpotifyCommand.NEXT -> controls.skipToNext()
            SpotifyCommand.PREVIOUS -> controls.skipToPrevious()
            SpotifyCommand.PAUSE -> { controls.pause(); showOnGlasses("Paused") }
            SpotifyCommand.PLAY -> { controls.play(); showOnGlasses("Playing") }
        }
    }

    private fun showOnGlasses(text: String) {
        if (transport.status.value.state != ConnectionState.CONNECTED) return
        scope.launch { transport.showTextOnGlasses(text, "Spotify", useNotificationChannel = true) }
    }
    fun next() = controller?.transportControls?.skipToNext()
    fun previous() = controller?.transportControls?.skipToPrevious()

    private val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = update()
        override fun onPlaybackStateChanged(state: PlaybackState?) = update()
        override fun onSessionDestroyed() {
            controller = null
            _nowPlaying.value = null
        }
    }

    private fun pick(list: List<MediaController>) {
        val spotify = list.firstOrNull { it.packageName == SPOTIFY_PACKAGE }
        if (spotify?.sessionToken == controller?.sessionToken) return
        controller?.unregisterCallback(callback)
        controller = spotify
        spotify?.registerCallback(callback)
        update()
    }

    private fun update() {
        val c = controller
        val meta = c?.metadata
        if (c == null || meta == null) {
            _nowPlaying.value = null
            return
        }
        val now = NowPlaying(
            title = meta.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty(),
            artist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
            album = meta.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty(),
            playing = c.playbackState?.state == PlaybackState.STATE_PLAYING
        )
        _nowPlaying.value = now
        if (now.playing && now.title.isNotBlank() && now.title != lastAnnounced) {
            lastAnnounced = now.title
            announce(now)
        }
    }

    private fun announce(now: NowPlaying) {
        if (_showOnGlasses.value) showOnGlasses("${now.title}\n${now.artist}")
    }

    companion object {
        const val SPOTIFY_PACKAGE = "com.spotify.music"
        private const val TAG = "OpenMemoSpotify"
    }
}
