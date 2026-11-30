package com.openmemo.plugins.spotify

import com.openmemo.glasses.ai.VoiceCommand
import android.content.Intent
import android.service.notification.StatusBarNotification
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.plugins.OpenMemoPlugin
import com.openmemo.glasses.ui.GroupCard
import com.openmemo.glasses.ui.SwitchRow
import com.openmemo.glasses.ui.TextMuted
import com.openmemo.glasses.ui.TextPrimary

/**
 * Example plugin: shows the Spotify song on the phone with controls, and pops each new song up on the glasses.
 * The glasses shortcuts panel (Play/pause, Next, Previous) controls Spotify through the phone's media keys.
 */
object SpotifyPlugin : OpenMemoPlugin {
    override val title = "Spotify"
    override val subtitle = "Now playing on the glasses, playback controls"
    override val icon = Icons.Default.LibraryMusic

    lateinit var watcher: SpotifyWatcher
        private set

    override fun start(app: OpenMemoApp) {
        watcher = SpotifyWatcher(app, app.transport)
        watcher.attach()
    }

    /** Any notification means notification access is granted, so media sessions can be read. */
    override fun onNotificationPosted(sbn: StatusBarNotification): Boolean {
        watcher.attach()
        return false
    }

    /** Long-press the temple and say "next song", "previous song", "pause" or "play" (also in Hebrew). */
    override fun onVoiceCommand(text: String): Boolean {
        // The app has already decided what was meant and sends the fixed phrase. Raw sentences are not
        // matched here, so they can't override the command model.
        val command = when (text) {
            VoiceCommand.NEXT_SONG.canonical -> SpotifyCommand.NEXT
            VoiceCommand.PREVIOUS_SONG.canonical -> SpotifyCommand.PREVIOUS
            VoiceCommand.PAUSE_MUSIC.canonical -> SpotifyCommand.PAUSE
            VoiceCommand.PLAY_MUSIC.canonical -> SpotifyCommand.PLAY
            else -> return false
        }
        watcher.run(command)
        return true
    }

    @Composable
    override fun Screen(app: OpenMemoApp) {
        val now by watcher.nowPlaying.collectAsState()
        val access by watcher.hasAccess.collectAsState()
        val show by watcher.showOnGlasses.collectAsState()
        val context = LocalContext.current
        LaunchedEffect(Unit) { watcher.attach() }
        Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!access) {
                Text("Give OpenMemo notification access (Settings → Notifications) to see Spotify.", color = TextMuted, fontSize = 13.sp)
            }
            GroupCard {
                val n = now
                Text(n?.title ?: "Nothing playing", color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 14.dp))
                Text(listOfNotNull(n?.artist, n?.album).filter { it.isNotBlank() }.joinToString(" · "), color = TextMuted, fontSize = 13.sp)
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { watcher.previous() }, enabled = n != null) { Icon(Icons.Default.SkipPrevious, "Previous") }
                    FilledIconButton(onClick = { watcher.playPause() }, enabled = n != null) {
                        Icon(if (n?.playing == true) Icons.Default.Pause else Icons.Default.PlayArrow, "Play or pause")
                    }
                    IconButton(onClick = { watcher.next() }, enabled = n != null) { Icon(Icons.Default.SkipNext, "Next") }
                }
            }
            GroupCard {
                SwitchRow("Show new songs on glasses", show) { watcher.setShowOnGlasses(it) }
            }
            OutlinedButton(onClick = {
                context.packageManager.getLaunchIntentForPackage(SpotifyWatcher.SPOTIFY_PACKAGE)
                    ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ?.let(context::startActivity)
            }) { Text("Open Spotify") }
            Text(
                "On the glasses: long-press the temple and say \"next song\", \"previous song\", \"pause\" or \"play\" " +
                    "(\"שיר הבא\", \"שיר קודם\", \"עצור\", \"נגן\"). Or put Play / pause, Next and Previous on the " +
                    "shortcuts panel (Settings → Glasses).",
                color = TextMuted, fontSize = 12.sp
            )
        }
    }
}
