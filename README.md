# OpenMemo

**An open-source Android companion app for the MemoMind One smart glasses.**

OpenMemo talks to the glasses directly over Bluetooth. It doesn't use the MemoMind cloud and needs no
account. It adds features the official app doesn't have:

- Hebrew on the lens
- a teleprompter that follows your voice
- voice commands that run on the phone
- your own AI assistant
- your own news feed
- meeting recording
- Google Maps navigation
- apps you can add yourself

> **Unofficial.** OpenMemo is a community project, not affiliated with or endorsed by MemoMind or
> XGIMI. It uses the glasses' Bluetooth protocol for interoperability. Use it at your own risk.

| Teleprompter | AI answer (Hebrew) | Navigation |
|---|---|---|
| ![Teleprompter](docs/images/lens-teleprompter.png) | ![AI answer](docs/images/lens-ai-answer.png) | ![Navigation](docs/images/lens-navigation.png) |

*(Screenshots captured from the glasses' own display.)*

## Contents

- [Features](#features)
- [Install](#install)
- [Using it](#using-it)
  - [Voice: long-press the temple](#voice-long-press-the-temple)
  - [Speech to text](#speech-to-text)
  - [Voice commands and EmbeddingGemma](#voice-commands-and-embeddinggemma)
  - [News on the dashboard](#news-on-the-dashboard)
  - [Your own AI service](#your-own-ai-service)
  - [Recordings](#recordings)
  - [Transcription (Hebrew and English)](#transcription-hebrew-and-english)
  - [My day and the memory AI](#my-day-and-the-memory-ai)
  - [Google account: Drive and Gmail](#google-account-drive-and-gmail)
  - [Teleprompter](#teleprompter)
  - [Maps and Spotify](#maps-and-spotify)
  - [Glasses settings](#glasses-settings)
- [Apps (plugins)](#apps-plugins)
- [Build from source](#build-from-source)
- [Developer tools](#developer-tools)
- [Known limitations](#known-limitations)
- [Contact](#contact)

## Features

- **Hebrew on the glasses.** OpenMemo renders Hebrew glyphs on the phone and uploads them to the
  glasses. Hebrew then shows up correctly in notifications, the teleprompter, AI answers, news and navigation.
- **Calendar without the crash.** Your phone calendar is read locally and the next events go straight to the
  glasses' dashboard. There's no cloud upload, so large calendars, which make the official app's sync
  fail, just work.
- **Voice commands from the glasses.** Long-press the temple and say "next song", "pause the music" or
  "record meeting".
  - **EmbeddingGemma** on the phone decides whether you gave a command or asked the AI, so other wording
    works too ("I don't like this song").
  - It runs offline, in about 0.3 s.
  - Each action can be turned off.
- **Choose your speech to text:** Android's free recognizer, its offline recognizer, OpenAI, ElevenLabs, or
  your own Whisper server.
- **News on the dashboard.** Pick RSS sources for AI, tech, finance, Bluesky accounts, or any feed. This
  replaces the official news card.
- **Your own AI assistant, hands-free.** Long-press the temple and ask. Replies can be text on the lens,
  voice in the glasses' speakers, or both, and can arrive minutes later. The protocol is open:
  [docs/AI_SERVICE_PROTOCOL.md](docs/AI_SERVICE_PROTOCOL.md).
- **Notifications** reach the glasses, with per-app filtering and quick replies. Google Play services and Play
  Store notifications are filtered out.
- **Teleprompter** with three modes:
  - follows your voice
  - scrolls at a words-per-minute speed you set
  - turns pages with the phone's volume keys
- **Meeting recording** from the glasses, **transcribed in Hebrew or English** on the phone (Whisper, offline)
  or in the cloud (OpenAI, ElevenLabs, your own server). Optional all-day recording is off by default.
- **Maps.** Start directions in Google Maps and every turn appears on the glasses' native navigation screen.
- **Spotify.** See the current song, control playback, and get a pop-up on the glasses for each new song.
- **Glasses controls:**
  - the 3 shortcuts-panel slots
  - head-up wake and wear detection
  - brightness, image height and distance, with live preview
- **Apps (plugins).** Add your own app by dropping a folder into `plugins/`. Web mini-apps (HTML/JS) can be
  added from inside the app.
- **Auto-reconnect** when the app starts, after updates, and when the glasses come back in range.

## Install

### 1. Get the APK

- **Download:** take the latest `OpenMemo-*.apk` from the [Releases](../../releases) page. Open it on your
  phone and allow "Install unknown apps" for your browser or file manager.
- **Or build it yourself:** see [Build from source](#build-from-source).

Android 8.0 or newer on a 64-bit (arm64) phone is required; voice commands from the glasses mic need Android 13
or newer. OpenMemo was
tested on a Pixel 9a with Android 16.

### 2. First run

1. **Pair the glasses** in Android Settings → Bluetooth (they show up as *MemoMind One*).
2. **Close the official MemoMind app** (force-stop it). The glasses accept only one app on their data channel.
3. Open OpenMemo and allow **Bluetooth**, **Microphone**, **Calendar** and **Notifications**.
4. On the **Home** screen, tap **Connect**. Next time it reconnects by itself.
5. For notifications, Maps and Spotify, give OpenMemo **notification access**: Settings → Notifications in
   the app opens the system screen.
6. After installing an update, **open the app once**. Android lets OpenMemo use the microphone in the
   background only after that.

## Using it

| Where | What |
|---|---|
| **Home** | Glasses status, battery, AI service status, the active recording, big buttons (My day, Teleprompter, Apps, Recordings) |
| **On the glasses** | Long-press the temple to talk (commands or the AI); shortcuts panel with your 3 actions |
| **AI** | History of questions and answers; ask from the glasses |
| **Record** | Meetings and all-day recording |
| **Prompter** | Scripts for the teleprompter |
| **Apps** | News, Maps, Spotify, your plugins and web mini-apps |
| **Settings** | Glasses, AI service (speech, voice commands), Recordings, Notifications, App layout, Advanced |

### Voice: long-press the temple

1. Long-press the glasses' temple button. The lens shows **Listening…**.
2. Speak. Your words appear on the lens as you talk.
3. Stop talking. About a second later OpenMemo acts:
   - **a voice command** (next song, pause, record meeting…) runs at once and the window closes;
   - **anything else** goes to your AI service as a question.

### Speech to text

**Settings → AI service → Speech to text → Provider**:

| Provider | Microphone | Cost | Notes |
|---|---|---|---|
| **Phone** (default) | the phone's | free | Android's recognizer. Keep the phone near you. Works for Hebrew. |
| **Phone on-device** | the glasses' | free, offline | Android's offline recognizer (Android 12+). Best for English. |
| **OpenAI** | the glasses' | paid | Paste an OpenAI API key. |
| **ElevenLabs** | the glasses' | paid | Paste an ElevenLabs API key (Scribe). |
| **Custom** | the glasses' | your server | Any OpenAI-compatible `/v1/audio/transcriptions` server, e.g. [tools/whisper-server](tools/whisper-server). |

- Keys are stored encrypted on the phone.
- Set **Speech language** (Hebrew or English) on the same screen.
- Hebrew note: Google's recognizers can only use the glasses mic for languages with an offline speech pack,
  and Hebrew has none. For Hebrew through the glasses mic, use OpenAI, ElevenLabs or a Custom server.

### Voice commands and EmbeddingGemma

**Settings → AI service → Voice commands** decides what counts as a command and what goes to your AI service.

- **EmbeddingGemma on the phone** (default): the model decides. It understands free wording ("I don't like this
  song", "shut the music off"), runs fully on the phone and needs no internet. If it says a sentence isn't a
  command, the sentence goes to the AI. A bare command word ("next", "pause", "הקלט פגישה") runs at once.
  It needs the model files (below); until they are imported, Home shows **Command model is off**.
- **Exact phrases**: "next", "pause", "record meeting", "הקלט פגישה"… Short utterances only, so questions
  about songs or recordings still reach the AI. This is also what works while the model is off.

**Actions.** The same screen lists every action with an on/off switch. A turned-off action's words go to
the AI instead. The actions are:
- start meeting recording
- stop meeting recording
- next song
- previous song
- pause music
- play music

**Set up EmbeddingGemma** (one time, about 180 MB). OpenMemo doesn't ship the model: Google requires each
user to accept the Gemma license and download it themselves. Using it means agreeing to the
[Gemma Terms of Use](https://ai.google.dev/gemma/terms) and the
[Gemma Prohibited Use Policy](https://ai.google.dev/gemma/prohibited_use_policy). The app shows the same steps:

1. Open [huggingface.co/litert-community/embeddinggemma-300m](https://huggingface.co/litert-community/embeddinggemma-300m),
   sign in and accept Google's Gemma license.
2. On the phone, download `embeddinggemma-300M_seq256_mixed-precision.tflite` and `sentencepiece.model`.
3. In OpenMemo open Settings → AI service → Voice commands, tap **Import model files** and pick both files.
4. Type a sentence in **Try a sentence** and tap **Test** to see which action it maps to.

The model loads in the background when the app starts (about 0.2 s once its examples are cached; the very
first load takes up to about 20 s). The matching threshold was tuned on the phone with 45 test sentences:
44 were correct, and no question was ever mistaken for a command.

### News on the dashboard

**Apps → News** controls the news card on the glasses' dashboard.

- **Sources:** switch sources on or off by group (★ = on by default):

  | Group | Sources |
  |---|---|
  | AI | TechCrunch AI ★, The Verge AI ★, OpenAI News ★, MIT Technology Review AI, Hugging Face, Google AI |
  | Tech | Hacker News ★, Ars Technica ★, The Verge, TechCrunch, BBC Technology |
  | Finance | CNBC ★, Bloomberg Markets ★, MarketWatch ★, FT Markets |
  | Bluesky | TechCrunch, The Verge |
  | Israel | Globes, Geektime |

- **Add a feed:** any RSS or Atom address. For a Bluesky account use `https://bsky.app/profile/<handle>/rss`.
  X (Twitter) has no free feed.
- **Update glasses** fetches now. Otherwise feeds refresh when the glasses connect and every 30 minutes.
- The card shows 3 headlines (the glasses' format), so the next 3 rotate in every 10 minutes.

### Your own AI service

OpenMemo connects to your service over one WebSocket (`wss://…`). It sends what you said, then plays and
shows whatever comes back, including long-running and proactive messages. Messages are queued and
acknowledged, so nothing is lost when the connection drops.

- **Settings → AI service:** enter the address and API key (stored encrypted).
- **Connecting your own AI application:** [docs/ai-integration/README.md](docs/ai-integration/README.md).
- Spec: [docs/AI_SERVICE_PROTOCOL.md](docs/AI_SERVICE_PROTOCOL.md).
- A working mock server (Python, speaks Hebrew and English on macOS): [tools/mock-ai-service](tools/mock-ai-service).

### Recordings

- **Meetings:** say "record meeting" / "stop recording" after a long-press, or use the shortcuts panel.
- **Memo Memory** (all-day recording, off by default) and the **daily summary time**: Record tab. It replaces
  the official app's Memo Memory: the glasses record with their own microphone, only while you wear them, and
  send the audio to OpenMemo (nothing goes to MemoMind's cloud). Switching Memo Memory on or off on the
  glasses switches it here too. The Record tab shows whether it's recording or waiting for you to put the
  glasses on. Audio the glasses recorded while the phone was away is collected automatically when they
  reconnect, which also frees their storage. Each part is transcribed as it arrives, into the day's notes.
  The phone mic can be chosen instead (Record tab → Microphone).
- Meetings are saved as AAC audio (`.m4a`), Memo Memory as Ogg Opus (`.ogg`), in parts. Tap a recording → **Save to phone** to
  copy the audio to `Music/OpenMemo`, where file managers, players and sharing apps see it.
- Settings → Recordings also chooses the microphone (glasses or phone; the phone mic is used when the
  glasses' Bluetooth mic isn't available) and the part length.

### Transcription (Hebrew and English)

**Settings → Recordings → Transcription.** A finished meeting is transcribed automatically (switchable), or
tap a recording → **Transcribe**. The transcript shows under the recording, with **Copy** and **Share**, and
is also saved as `transcript.txt` next to the audio.

| Engine | Where | Notes |
|---|---|---|
| **On the phone (Whisper)** (default) | fully on the phone, offline | Runs [whisper.cpp](https://github.com/ggml-org/whisper.cpp). Pick and download a model in **Models**. |
| **Cloud or server** | OpenAI (`gpt-4o-transcribe`), ElevenLabs (Scribe) or any OpenAI-compatible server | Uses the keys and custom address from Settings → AI service → Speech to text. |

- **Language:** Hebrew (default), English or detect.
- **Send long recordings to the cloud:** with the phone engine, recordings over 15/30/60/120 minutes go to
  the cloud provider instead (much faster for long meetings).
- **Models** (Settings → Recordings → Models). Downloaded from Hugging Face inside the app; you can also add any
  whisper.cpp (ggml) model by URL.

  | Model | Download | Hebrew | Speed on a Pixel 9a |
  |---|---|---|---|
  | Whisper base | 60 MB | weak | ~2× faster than real time |
  | Whisper small | 190 MB | fair | between base and turbo |
  | **Whisper large-v3-turbo** (default) | 574 MB | very good | ~1.7× slower than real time (1 h of audio ≈ 1 h 40 min) |
  | ivrit.ai Hebrew large-v3-turbo | 1.6 GB | best (tuned for Hebrew by [ivrit.ai](https://www.ivrit.ai)) | slower than turbo |

  Measured on 18 s of Hebrew speech: turbo got it almost word for word; base made several spelling mistakes.
  Phone transcription runs in the background and uses a lot of battery; long meetings are a good fit for the
  cloud option.

**Your AI service** (optional): **Upload to my AI service** sends each part through your service
(`recording.uploadUrl`, see the protocol), which can return a summary that shows under the recording. Parts
wait on the phone until the service is connected.

### My day and the memory AI

With an OpenAI key (Settings → Recordings), the **My day** tab shows:
- a summary of the day, your tasks, the people you met, and questions that fill the gaps;
- a timeline of meetings and conversations, where you can set the people, add details and mark what matters.

The ask bar on My day is a memory agent. It runs on the phone, and its tools work on your files:
- search and read your days' notes, summaries, timelines and transcripts;
- keep its own notes;
- remember facts in **About me** (Settings → About me: work, family, people, places);
- check your calendar;
- with Google connected, search Drive and use Gmail.

The thinking is done by OpenAI with your key.

### Google account: Drive and Gmail

Settings → Storage:
- **Back up to Google Drive** keeps your memory files and recordings in an `OpenMemo` folder in Drive. The phone
  frees space after a week, but only once Drive has a copy. The app sees only the files it created there. Edits
  you make to those files in Drive come back to the phone.
- **Let the AI use my Gmail**: search, read, label, archive and trash mail, and write emails. An email the AI
  writes waits on My day until you tap **Send**. Nothing is deleted for good.

Google has to know the app that signs in. Use one of these two ways:

**A. OpenMemo's app (the phone's account picker).** Works when the APK is signed with the key registered in the
project's Google Cloud app. To use the same flow with your own build and project, register it as described in
[docs/GOOGLE_DRIVE.md](docs/GOOGLE_DRIVE.md) (Android OAuth client: package name + your signing SHA-1).

**B. Your own Google app, set in the app (no rebuild).**
1. In [Google Cloud Console](https://console.cloud.google.com/), create or pick a project.
2. Enable the **Google Drive API**, and the **Gmail API** if you want email.
3. Google Auth Platform → **Audience**: while it's in Testing, add your Google account as a test user.
4. **Data access** → add the scopes `.../auth/drive.file`, plus `https://mail.google.com/` for Gmail.
5. **Clients** → Create client → type **Desktop app**. Copy the client ID and the client secret.
6. In OpenMemo: Settings → Storage → **Google app**. Paste both, tap **Save**, then **Sign in**. Google's page
   opens in the browser; after you allow access it says "Signed in", and you go back to the app.

Notes for B:
- Google meant Desktop clients for computers. On the phone the sign-in comes back to the app itself
  (`http://127.0.0.1`).
- While the project is in Testing, Google ends the sign-in after 7 days; the app then asks you to sign in again.
- Switching Gmail on later asks you to sign in once more, so the sign-in covers it.
- Tap **Use OpenMemo's** to go back to A.

### Teleprompter

Prompter tab:
- **Start on Glasses** follows your voice.
- **Auto** scrolls at the words-per-minute speed you set.
- The phone's **volume keys** move 3 lines.

The current line always sits in the glasses' fixed focus box.

### Maps and Spotify

- **Maps:** start directions in Google Maps. Each turn shows on the glasses' navigation screen with
  distance, road and arrival time. Needs notification access. Closed the navigation screen on the glasses?
  Tap **Show on glasses** in Apps → Maps, or long-press the temple and say "show navigation".
- **Spotify:** Apps → Spotify shows the song with ⏮ ⏯ ⏭. New songs pop up on the glasses (switchable),
  and the voice commands and shortcuts panel control playback.

### Glasses settings

Settings → Glasses:
- **Pairing:** the paired glasses, **Unpair glasses** (to use them with another phone, or pair them again: OpenMemo
  disconnects and removes the Bluetooth pairing, like the official app's unpair) and a shortcut to Bluetooth settings.
- **Second device:** the glasses can stay connected to this phone and a second device (e.g. a Mac) at the same
  time. Turn on **Allow a second device for audio**, tap **Start pairing** (the glasses become visible for about a
  minute), then connect to *MemoMind One* from the other device's Bluetooth settings: it uses the glasses' speakers and mic, the phone keeps the display. The list shows the devices the
  glasses remember, with **Forget**.
- **Shortcuts panel:** reads the three slots from the glasses on connect. Change one slot, and OpenMemo reads the IDs back without replacing the other two. Reconnecting does not overwrite the menu.
- **Wake dashboard:** choose which built-in card opens when you raise your head, and show, hide or reorder up to four cards. You can put News first and still open on Calendar. Edit the phone draft, connect, then tap **Apply to glasses** to replace the native card list. An acknowledgement confirms receipt; the glasses do not report the dashboard order back.
- **Temple button:** what the long-press does (talk to the AI and voice commands, meeting recording, or next page).
- **Display:** brightness, auto brightness, image height and distance (live preview on the lens) and
  screen-on time.
- **Wake on head-up**, **wear detection** and the dashboard **clock style**.

## Apps (plugins)

Every app under the **Apps** tab is a plugin folder. Gradle finds the folders, compiles them and lists
them automatically.

| Folder | In git | In which build |
|---|---|---|
| `plugins/<name>/` | yes | every build (Maps, News, Spotify) |
| `local-plugins/<name>/` | no, git-ignored | every build on your machine, when the folder exists |

A plugin is a folder with `plugin.properties` (`class=...`) and a Kotlin `object` implementing
`OpenMemoPlugin`: a title, an icon, a Compose screen, and optional hooks for app start, notifications and
voice. Full guide and template: **[docs/PLUGINS.md](docs/PLUGINS.md)**. The Spotify and News plugins are
small examples to copy.

**Web mini-apps** don't need a build: open **Apps → My web apps** and paste HTML/JS. The page can call
`window.MemoGlasses.showText(text, title)` to put text on the glasses.

## Build from source

Requirements: JDK 17 and the Android SDK (`ANDROID_HOME` set, or `sdk.dir` in `local.properties`) with
NDK 27.2.12479018 and CMake 3.22.1 (`sdkmanager "ndk;27.2.12479018" "cmake;3.22.1"`). The first build downloads
whisper.cpp (pinned release) and compiles it.

```sh
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Private plugins in `local-plugins/` are included automatically.

**Releases:** GitHub Actions builds and tests every push. Pushing a `v*` tag (e.g. `git tag v0.2.0 && git push --tags`)
publishes the APK on the Releases page.

### Project layout

```
app/src/main/java/com/openmemo/glasses/
  bluetooth/   SPP connection, framing, auto-reconnect, Bluetooth mic routing
  protocol/    Glasses commands (MemoProtocol), TLV codec, Hebrew glyph engine
  ai/          Speech to text, voice commands, EmbeddingGemma, AI service client, reply player
  transcription/ Whisper models, audio decoding, recording transcription (phone or cloud)
app/src/main/cpp/  JNI bridge to whisper.cpp
  service/     Foreground service, notifications, recording + uploads, calendar, screenshots
  ui/          Compose screens
plugins/       Committed apps (maps, news, spotify)
tools/         Mock AI service, self-hosted Whisper server
docs/          Glasses protocol, AI service protocol, plugins guide
```

## Developer tools

Debug builds accept these broadcasts (`adb shell am broadcast -p com.openmemo.glasses -a <action> …`):

| Action | Extras | Does |
|---|---|---|
| `com.openmemo.glasses.ACTION_SNAP_GLASSES` | – | Saves what the lens shows to `/sdcard/Android/data/com.openmemo.glasses/files/screenshots/glasses_latest.png` |
| `com.openmemo.glasses.DEBUG_UTTERANCE` | `--es text '...'` | As if spoken after a long-press (runs commands for real) |
| `com.openmemo.glasses.DEBUG_CLASSIFY` | `--es text '...'` | Only logs which voice action EmbeddingGemma picks |
| `com.openmemo.glasses.DEBUG_RECOGNIZE_WAV` | `--es path /sdcard/...wav` | Feeds a 16 kHz mono WAV to the recognizer, as if it came from the glasses mic |
| `com.openmemo.glasses.DEBUG_SHORTCUT` | `--ei id 1` | As if a shortcuts-panel slot was picked |
| `com.openmemo.glasses.DEBUG_TRANSCRIBE` | `--es id <recording> [--es model turbo] [--es engine PHONE\|CLOUD] [--es download <model>]` | Downloads a model or transcribes a recording now |
| `com.openmemo.glasses.DEBUG_DASHBOARD` | `--ei type N --es json '[...]'` | Sends a raw dashboard card (`0x02/0x08`) |
| `com.openmemo.glasses.DEBUG_AI_CONFIG` | `--es url … --es key …` or `--es speech_provider CUSTOM --es speech_url …` | Configures the AI service or speech provider |

**Logcat tags:**

| Tag | What it logs |
|---|---|
| `OpenMemoProto` | every Bluetooth frame |
| `OpenMemoVoice` | speech |
| `OpenMemoCommands` | EmbeddingGemma |
| `OpenMemoAssistant` | commands and AI requests |
| `OpenMemoAiLink`, `OpenMemoReplies` | the AI service |
| `OpenMemoNews` | news |
| `OpenMemoPrompter` | teleprompter voice follow |
| `OpenMemoNav` | Maps |
| `OpenMemoTranscribe`, `OpenMemoWhisper`, `OpenMemoModels` | transcription and model downloads |

**Protocol reference:** [docs/PROTOCOL.md](docs/PROTOCOL.md).

## Known limitations

- The glasses' teleprompter screen always draws a focus box on rows 3–5. OpenMemo puts the current line there.
- The glasses' navigation screen always shows a "determine the direction of movement…" safety notice.
- The glasses can't delete a single notification, only clear all of them.
- The dashboard news card shows 3 headlines at a time.
- Hebrew speech through the glasses mic needs OpenAI, ElevenLabs or a Custom server (see [Speech to text](#speech-to-text)).
- Android allows background microphone use only while OpenMemo's foreground service runs. After installing
  an update, **open the app once**.
- OpenMemo and the official app can't be connected to the glasses at the same time.

## Contributing

Issues and pull requests are welcome. Run `./gradlew testDebugUnitTest` before opening a PR.
Features that send something to the glasses should be checked on real glasses; a lens screenshot in the PR
helps (see [Developer tools](#developer-tools)).

Ideas on the list:
- per-app actions for the temple button
- a full-screen AI conversation mode
- uploading recordings directly to S3 or Google Drive
- signed release builds

## Contact

Made by **Ilia German**. Questions, ideas or want to help? Get in touch:

- Email: [iliagerman@gmail.com](mailto:iliagerman@gmail.com)
- LinkedIn: [linkedin.com/in/iliagerman](https://www.linkedin.com/in/iliagerman/)
- Or open an [issue](../../issues).

## License

[MIT](LICENSE)
