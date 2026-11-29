# OpenMemo

**An open-source Android companion app for the MemoMind One smart glasses.**

OpenMemo talks to the glasses directly over Bluetooth. It doesn't use the MemoMind cloud and needs no
account. It adds features the official app doesn't have: Hebrew on the lens, a teleprompter that
follows your voice, your own AI assistant, meeting recording, Google Maps navigation, and apps you
can add yourself.

> **Unofficial.** OpenMemo is a community project, not affiliated with or endorsed by MemoMind or
> XGIMI. It uses the glasses' Bluetooth protocol for interoperability. Use it at your own risk.

| Teleprompter | AI answer (Hebrew) | Navigation |
|---|---|---|
| ![Teleprompter](docs/images/lens-teleprompter.png) | ![AI answer](docs/images/lens-ai-answer.png) | ![Navigation](docs/images/lens-navigation.png) |

*(Screenshots captured from the glasses' own display.)*

## Features

- **Hebrew on the glasses.** OpenMemo renders Hebrew glyphs on the phone and uploads them to the
  glasses, so Hebrew text in notifications, the teleprompter, AI answers and navigation shows up correctly.
- **Calendar without the crash.** Your phone calendar is read locally and the next events go straight to the
  glasses' dashboard. There's no cloud upload, so large calendars, which make the official app's sync
  fail, just work.
- **Notifications** reach the glasses, with per-app filtering. You can reply with your voice (long-press
  the temple) or with quick replies. Google Play services and Play Store notifications are filtered out.
- **Teleprompter** with three modes:
  - follows your voice (Hebrew and English, recognised on the phone)
  - auto-scrolls at the words-per-minute you set
  - turns pages with the phone's volume buttons or the glasses
- **Your own AI assistant, hands-free.** Long-press the temple and speak. Replies can be text on the lens,
  voice in the glasses' speakers, or both, and can arrive minutes later. The protocol is open:
  [docs/AI_SERVICE_PROTOCOL.md](docs/AI_SERVICE_PROTOCOL.md).
- **Meeting recording from the glasses.** Say "record meeting" or "stop recording", or use the shortcuts
  panel. Optional all-day recording (off by default). Recordings upload to your own storage through your
  AI service for transcription and summaries.
- **Maps.** Start directions in Google Maps and every turn appears on the glasses' native navigation screen.
- **News.** Your own headlines on the glasses dashboard from RSS: AI, tech and finance sources out of the box
  (TechCrunch, The Verge, OpenAI, Hacker News, Ars Technica, CNBC, Bloomberg, MarketWatch), Bluesky accounts,
  or any feed you add.
- **Spotify.** See the current song, control playback, and get a pop-up on the glasses for each new song.
- **Glasses controls:**
  - choose the 3 shortcuts-panel slots (Ask AI, Record meeting, media, volume, brightness)
  - head-up wake, wear detection
  - brightness, image height and distance, with live preview on the glasses
- **Apps (plugins).** Add your own app by dropping a folder into `plugins/`; see [Apps](#apps-plugins).
  You can also add web mini-apps (HTML/JS) from inside the app.
- **Auto-reconnect** when the app starts, after updates, and when the glasses come back in range.

## Install

### 1. Get the APK

- **Download:** take the latest `OpenMemo-*.apk` from the [Releases](../../releases) page, open it on your
  phone and allow "Install unknown apps" for your browser or file manager.
- **Or build it yourself:** see [Build from source](#build-from-source).

Android 8.0 or newer is required. It was tested on a Pixel 9a with Android 16.

### 2. First run

1. **Pair the glasses** in Android Settings → Bluetooth (they show up as *MemoMind One*).
2. **Close the official MemoMind app** (force-stop it). The glasses accept only one app on their data channel.
3. Open OpenMemo and allow **Bluetooth**, **Microphone**, **Calendar** and **Notifications**.
4. On the **Home** screen, tap **Connect**. Next time it reconnects by itself.
5. For notifications, Maps and Spotify, give OpenMemo **notification access**: Settings → Notifications in the app opens the system screen.

## Using it

| Where | What |
|---|---|
| **Home** | Glasses status, battery, AI service status, the active recording, shortcuts |
| **On the glasses** | Long-press the temple: talk to your AI. Say "record meeting" / "הקלט פגישה" or "stop recording" / "עצור הקלטה" to control recording. Shortcuts panel: your 3 chosen actions. |
| **AI** | History of questions and answers (voice, text, or both) |
| **Record** | Meetings (start and stop from the glasses) and all-day recording |
| **Prompter** | Scripts. **Start on Glasses** follows your voice; **Auto WPM** scrolls; the volume keys turn pages |
| **Apps** | Maps, Spotify, your plugins and web mini-apps |
| **Settings** | Glasses (shortcuts panel, display, head-up), AI service, Recordings, Notifications, App layout (choose and reorder tabs, start page), Advanced (packet log, protocol lab) |

### Your own AI service

OpenMemo connects to your service over one WebSocket (`wss://…`). It sends what you said and plays and
shows whatever comes back, including long-running and proactive messages. Messages are queued and
acknowledged, so nothing is lost when the connection drops.

- Spec: [docs/AI_SERVICE_PROTOCOL.md](docs/AI_SERVICE_PROTOCOL.md)
- A working mock server (Python, speaks Hebrew and English on macOS): [tools/mock-ai-service](tools/mock-ai-service)
- In the app: **Settings → AI service**. Enter the address and API key; the key is stored encrypted on the phone.

### Voice commands

**Settings → AI service → Voice commands** decides what counts as a command (next song, pause, record meeting…)
instead of a question for the AI:

- **Exact phrases** (default): "next", "pause", "record meeting", "הקלט פגישה"…
- **EmbeddingGemma on the phone**: also understands other wording ("I don't like this song", "shut the music
  off") and runs fully offline. Download `embeddinggemma-300M_seq256_mixed-precision.tflite` and
  `sentencepiece.model` from [litert-community/embeddinggemma-300m](https://huggingface.co/litert-community/embeddinggemma-300m)
  (accept Google's Gemma license first) and tap **Import model files**.

### Speech to text

**Settings → AI service → Speech to text** chooses who turns your voice into text:

- **Phone** (default): Android's free recognizer. It uses the phone's mic, so keep the phone near you.
- **Phone on-device**: Android's offline recognizer (Android 12+), free and private.
- **OpenAI**, **ElevenLabs**: records the glasses mic and sends the clip to their API with your key.
- **Custom**: any OpenAI-compatible `/v1/audio/transcriptions` server. [tools/whisper-server](tools/whisper-server)
  runs Whisper on a small home server (the English `tiny.en` model answers a short command in under a second
  on a 4-core CPU) and publishes it over Tailscale.

## Apps (plugins)

Every app under the **Apps** tab is a plugin folder. Gradle finds the folders, compiles them and lists
them automatically.

| Folder | In git | In which build |
|---|---|---|
| `plugins/<name>/` | yes | every build (Maps, News, Spotify) |
| `local-plugins/<name>/` | no, git-ignored | your personal build only (`assemblePersonalDebug`) |

A plugin is a folder with `plugin.properties` (`class=...`) and a Kotlin `object` implementing
`OpenMemoPlugin`: a title, an icon, a Compose screen, and optional hooks for app start and
notifications. Full guide and template: **[docs/PLUGINS.md](docs/PLUGINS.md)**. The Spotify plugin is a
small example to copy.

**Web mini-apps** don't need a build: open **Apps → My web apps** and paste HTML/JS. The page can call
`window.MemoGlasses.showText(text, title)` to put text on the glasses.

## Build from source

Requirements: JDK 17 and the Android SDK (`ANDROID_HOME` set, or `sdk.dir` in `local.properties`).

```sh
./gradlew testStandardDebugUnitTest assembleStandardDebug
adb install -r app/build/outputs/apk/standard/debug/app-standard-debug.apk
```

With your own `local-plugins/`: `./gradlew assemblePersonalDebug`.

### Project layout

```
app/src/main/java/com/openmemo/glasses/
  bluetooth/   SPP connection, framing, auto-reconnect
  protocol/    Glasses commands (MemoProtocol), TLV codec, Hebrew glyph engine
  ai/          Speech-to-text, AI service client, reply queue/player, teleprompter voice follower
  service/     Foreground service, notifications, recording + uploads, calendar, screenshots
  ui/          Compose screens
plugins/       Committed apps (maps, news, spotify)
tools/         Mock AI service, self-hosted Whisper server
docs/          Protocol, AI service protocol, plugins guide
```

### Developer tools

- **Lens screenshots** (debug builds):
  `adb shell am broadcast -a com.openmemo.glasses.ACTION_SNAP_GLASSES` saves
  `/sdcard/Android/data/com.openmemo.glasses/files/screenshots/glasses_latest.png`.
- **Simulate glasses input** (debug builds only):
  - `...DEBUG_UTTERANCE --es text '...'` (as if spoken after a long-press)
  - `...DEBUG_SHORTCUT --ei id 1` (as if a panel slot was picked)
  - `...DEBUG_AI_CONFIG --es url ... --es key ...`
- **Logcat tags:**
  - `OpenMemoProto` (every Bluetooth frame)
  - `OpenMemoAiLink`, `OpenMemoReplies` (AI)
  - `OpenMemoPrompter` (voice follow)
  - `OpenMemoNav` (Maps)
- **Protocol reference:** [docs/PROTOCOL.md](docs/PROTOCOL.md).

## Known limitations

- The glasses' teleprompter screen always draws a focus box on rows 3–5. OpenMemo puts the current line
  there; it can't be removed.
- The glasses' navigation screen always shows a "determine the direction of movement…" safety notice.
- The glasses can't delete a single notification, only clear all of them.
- Android only allows background microphone use while OpenMemo's foreground service runs. After
  installing an update, **open the app once** so recording and voice commands work from the glasses.
- OpenMemo and the official app can't be connected to the glasses at the same time.

## Roadmap

More apps, a full-screen AI conversation mode, server-side speech-to-text, uploading recordings
directly to S3 or Google Drive, and signed release builds. Ideas and pull requests are welcome.

## Contributing

Issues and pull requests are welcome. Run `./gradlew testStandardDebugUnitTest` before opening a PR.
New features that send something to the glasses should be checked on real glasses (a lens screenshot
in the PR helps).

## License

[MIT](LICENSE)
