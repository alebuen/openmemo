# Plugins

Every app under the **Apps** tab is a plugin folder. Gradle finds the folders, adds their code to the
build and generates the plugin list (`Plugins.all`). There is nothing to register by hand.

| Folder | In git | In which build | Examples |
|---|---|---|---|
| `plugins/<name>/` | yes | every build (`standard` and `personal`) | `maps`, `spotify` |
| `local-plugins/<name>/` | no (git-ignored) | only `personal` (exists only when this folder has a plugin) | `guitar` |

## Plugin folder

```
plugins/spotify/
  plugin.properties        class=com.openmemo.plugins.spotify.SpotifyPlugin   (required)
  java/...                 Kotlin/Java sources (required)
  res/...                  resources (optional)
  AndroidManifest.xml      services / permissions to merge into the app (optional)
  test/java/...            unit tests (optional)
```

`class` names a Kotlin `object` that implements `com.openmemo.glasses.plugins.OpenMemoPlugin`:

```kotlin
object MyPlugin : OpenMemoPlugin {
    override val title = "My app"
    override val subtitle = "One line shown in the Apps list"
    override val icon = Icons.Default.Star
    override fun start(app: OpenMemoApp) { /* called once at app start */ }
    override fun onNotificationPosted(sbn: StatusBarNotification) = false   // optional; true = keep off glasses
    override fun onNotificationRemoved(sbn: StatusBarNotification) = false  // optional
    @Composable override fun Screen(app: OpenMemoApp) { /* the plugin's screen */ }
}
```

Plugins can use everything the app has: `app.transport` (send to the glasses), `app.settingsStore`,
the UI components in `com.openmemo.glasses.ui` (`GroupCard`, `SwitchRow`, ...). While a plugin owns the
glasses display, set `GlassesDisplayOwner.busyWith` (AI replies then arrive as notification cards) and,
to keep phone notifications off the glasses, `GlassesDisplayOwner.muteNotifications`.

## Build

```sh
gradle assembleStandardDebug      # plugins/ only - the deployable app
gradle assemblePersonalDebug      # plugins/ + local-plugins/
gradle testStandardDebugUnitTest testPersonalDebugUnitTest
```

## Examples

- **maps**: reads Google Maps' navigation notification and drives the glasses' native navigation screen.
- **spotify**: follows Spotify's media session; phone controls, and each new song pops up on the glasses.
- **guitar** (local only): mirrors the Smart Guitar web app's chords and lyrics to the glasses.
