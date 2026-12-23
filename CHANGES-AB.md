# OpenMemo 0.9.4-ab: changes on top of upstream `main`

Status: builds on GitHub Actions and the unit tests pass. 0.2.0-ab was installed on a Galaxy A55; 0.2.1-ab is not tested on hardware yet.

## 0.4.0-ab (not tested on hardware)
- Call notes: a phone call recorded through the glasses is transcribed, summarized (Claude), and what stays pending with that
  person is remembered. When that person calls or is called, the lens shows the pending list. The assistant also knows these notes
  ("¿qué quedó pendiente con Juan?"). Switch: Settings → AI service → Call notes.
- 0.9.4 (nothing gets lost; not tried on the glasses yet):
  - The phone stays awake while the glasses record or a call is captured. On 22 Dec only 5.1 of 8.8 hours were captured and 10-minute parts stretched to 20. Each part now logs how much audio it got in how much time.
  - Calls and meetings that fail to transcribe are tried again, also after an app restart. A bad key, missing billing or quota holds everything for an hour instead of discarding audio; audio the service truly rejects is kept.
  - Calls get room for the better model's thinking, so short calls no longer come back empty; if it still ends early the cheap model tries.
  - Notes: blocks and calls that could not be summarized are kept on disk and tried again every 10 minutes.
  - The day's summary is written once, for the evening mail, with Claude Sonnet; opening the day earlier uses Haiku.
  - Daily email: every call is listed (before, only the last one per person), late notes and calls go in the next mail, a missed mail is sent later, doubtful names and numbers go in POR VERIFICAR, and HORAS SIN NOTAS says which hours are missing and why. The mail server's name is now checked.
  - Call notes: the caller also comes from the phone's call notification (outgoing and WhatsApp calls), name and number are saved together, and in WhatsApp calls the notes stay on the lens as text until you hang up.
  - Settings, Glasses, Sound mode: Harman or Quiet (which number is which is a guess).
  - Warning at 20% glasses battery. The monthly estimate counts calls and meetings. Map pictures are no longer logged. The unused ring remote and Gemini mirror were removed.
- 0.9.3 (accuracy; not measured yet): the first daily email had names misheard and one claim turned around (62 clients London lost on price became "62 projects"). Transcription now gets the names and terms from About me for spelling, writes [inaudible] instead of guessing, has an output ceiling tied to the audio length and drops sentences repeated in a loop. About me has a box to paste many facts at once. Calls and meetings use Gemini 3.8 Flash; the all-day parts stay on Flash-Lite. Notes and the digest are told the transcript is imperfect: no joining of fragments, numbers keep the claim they belong to or are quoted literally, doubtful items carry (?).
- 0.9.2: Daily email: a "Send to" field, so the mail can go to another address than the Gmail account that sends it.
- 0.9.1: Seen in the 16 Dec log with 0.9.0: no link drops in 4 hours with the heartbeat (17 the same morning without it); Memo Memory parts arrive from the glasses and are transcribed. Fixed: two empty parts from 9 Dec were sent to Google every minute (about 100 rejected requests an hour); empty parts are now skipped, audio Google rejects is not asked again, and a refusal for quota or payment pauses calls and meetings for an hour too. New, not tested: past-call notes are sent to the glasses' own call screen (0x0E/0x10, the official "Call Memory assistant" packet; its exact format is inferred, so AI service has a choice "As text / As lines / Off"), when the glasses name the caller and again when the call is answered. New, not tested: a daily email after 21:00 with the day's summary, tasks, wishes, people and calls, through Gmail with an app password (Settings, recordings page, "Daily email"; "Send now" tests it).
- 0.9.0 (not tested on hardware): Bluetooth: the documented heartbeat is sent every 15 s (the glasses were closing the link 10 to 30 s after the last packet); after a drop OpenMemo waits up to 20 s for the glasses to bring the calls link back before it reopens its data link, and asks Android to connect calls if they are still on the phone 25 s later; link changes are now really logged (the listener was deaf) and checked twice a minute. Memories: Memo Memory (all-day recording from the glasses) is on by default; quiet parts are not sent; parts are transcribed on Wi-Fi with Gemini Flash-Lite, with a 9 USD monthly cap and a one-hour pause when Google answers "out of quota" (audio is kept); notes use Claude Haiku, the day digest Claude Sonnet; the digest has a "Wishes" list, also kept in notes/wishes.md; "Ask my memory" works with the Claude key; when someone calls, the lens shows the last call's summary as well as what is pending. Groq works as a free speech service (custom server https://api.groq.com/openai). The in-app AI no longer reads notifications by default.
- 0.8.0: Gemini opens like with earbuds: a long press (or "Hi Memo") simulates holding a headset button, so Gemini opens listening hands-free through the glasses; a click within a minute ends its Bluetooth voice session and silences it. No accessibility services any more (banking apps refused to run while the app declared them), so Gemini's text no longer shows on the lens. Reconnecting is gentler: only the two documented channels, waits growing from 15 s to 3 min, and an immediate attempt when Android sees the glasses connect on their own (the constant paging may have kept the calls link from coming back). The calls and media links are written to the activity log, and Home shows "Calls on the glasses".
- 0.7.0: an activity log kept as a file on the phone (every packet to and from the glasses and the app's own notes; no audio, no keys), with "Share" and "Mark this moment" in Settings → Advanced. Home shows a check list (glasses, notification access, Gemini mirror, assistant permission, battery) with a "Fix" shortcut for each. The glasses' model, firmware and capabilities are read on connect. The notification format test is gone.
- 0.6.7: navigation "Only around turns" (Maps screen, on by default): the directions open for each new instruction and for the last 300 m before a turn, close 15 s later, and reopen by themselves, so the lens is dark in between and the messages panel is reachable.
- 0.6.6: closing Gemini from the glasses also silences it: it presses Gemini's own stop button when there is one and mutes the phone's media sound until Gemini has finished talking (20 s at most). The packet log lists the buttons Gemini showed ("GEM buttons").
- 0.6.5: notifications follow MemoMind's published protocol (github.com/memomind-open/plugin-open-platform): they are sent as App notifications (type 0) with local-time seconds. Until now they went out as type 1, which the protocol calls "simulated"; that is the likely reason they popped up but never stayed in the Notifications card.
- 0.6.4: Settings → Advanced → "Glasses settings" reads the glasses' own settings into the packet log (to see their notification auto-clear time, a setting found in the official app).
- 0.6.3: closing Gemini from the glasses presses its own Close button and takes the sound away from it, so it stops talking. Any event the glasses send about our text page counts as a click (stop). The automatic list push of 0.6.2 is gone (it did not fill the card); Settings → Advanced has a "Notification card test" with seven variants to find the format the glasses accept.
- 0.6.2: after each notification the glasses' Notifications card also gets the list of the latest ones (experimental: the pop-up alone did not stay in the card; the entry format is a guess).
- 0.6.1: a single temple click while the assistant (in-app or Gemini) is listening, answering or showing text stops everything. Experimental: it relies on the packets a click sends (0x02/0x0C, or the teleprompter page turn while our text is up).
- 0.6.0: fixes from a full review of the branch. A press or a newer question now really discards the answer in flight (before, it was still spoken and reopened the microphone); the microphone no longer reopens after a stop; a press while it is only listening cancels; a stop takes the text off the lens. The voice stops when the glasses come off, disconnect or lose their audio link, and nothing is spoken or listened to without them. A drafted reply is never confirmed by the automatic listening: it needs a press. Silence is not sent to the speech service, and a spoken question gives up after 20 to 30 s instead of minutes. OpenMemo's own status banners share one entry in the glasses' notification list. Gemini mirror: stricter microphone-button and text rules, updates in order, the session ends by itself, a press only closes Gemini when OpenMemo opened it. The app's own voice turns are no longer mistaken for a WhatsApp call.
- 0.5.1: answers no longer pile up. A new question or a press cancels the request in flight and drops the answers still waiting to be shown, so nothing arrives minutes late.
- 0.5.0: Gemini on the lens. With "OpenMemo Gemini mirror" on in Accessibility, the long press opens the phone's Gemini already listening and copies what it hears and answers to the glasses; a press while Gemini is open closes it. A press while the in-app AI is talking stops it, and one press no longer counts twice. Notifications now stay in the glasses' list (auto-dismiss off by default). Experimental: the mirror guesses Gemini's screen layout; the packet log shows lines starting with GEM.
- 0.4.1: WhatsApp and other app calls are recorded too, while the phone shows a call notification (experimental).
- Limits: only calls whose audio goes through the glasses are recorded; the person's name comes
  from the phone's call notification; a call that is not recorded leaves no notes.

## 0.3.0-ab (not tested on hardware)
- Recordings are transcribed by Gemini by default (Settings → Recordings → Transcription): Spanish and English in the same recording.
  Uses the same Gemini key as the assistant. Untested: whether Gemini accepts the glasses' Ogg Opus audio as sent.
- Gemini is also a choice for live speech-to-text (Settings → AI service → Speech to text), the reliable way to mix both languages when asking.
- Notes and summaries of the day use Claude (claude-sonnet-5-5) when a Claude key is saved; the OpenAI key still works. "Ask my memory" on the My day tab still needs an OpenAI key.
- Conversation mode: after an answer the assistant listens again. Silence, a long press or "gracias" ends it (Settings → AI service → Keep listening after each answer).
- "Hi Memo" opens the assistant like a long press (experimental; Settings → Glasses → Glasses wake word).

## 0.2.1-ab
- "Gemini" now asks Android for the phone's assistant the way the phone's own gesture does (0.2.0 opened the Google app's search).
- Long-press dictation of replies is off by default, so a long press always opens the assistant.
- The lens title says who answered: Claude or Gemini.
- While the AI thinks, the lens shows what the speech recognizer understood.
- Long answers are paged on the lens at about speaking pace instead of showing only the first screen.
- Speech language "Spanish + English": the default. The phone's free recognizer switches where it supports it; a cloud provider detects the language per sentence.
- One fixed signing key: builds from now on install over each other (0.2.0-ab must be uninstalled once).

## Spanish
- Speech language: Spanish (Mexico) is the default; English stays selectable (Settings → AI service → Replies). Hebrew is removed from the menus.
- Voice commands in Spanish: "graba la reunión", "deja de grabar", "siguiente", "canción anterior", "pausa", "pon música".
- Transcription language: Spanish is the default; "Detect" still exists for mixed recordings.
- Quick replies: Spanish defaults replace the Hebrew ones.
- The Hebrew letter pack is no longer sent to the glasses on every connect; accented letters (á, ñ, ¿) are still sent on demand.
- Teleprompter voice-follow uses the chosen speech language instead of always English.
- Google Maps navigation: Spanish wording ("Gira a la derecha en…", "Da vuelta en U", "Mantente a la izquierda").
- The app's own screens stay in English.

## Claude / Gemini inside the app
- Settings → AI service → Assistant → "Who answers": Claude, Gemini, or your own WebSocket service (the old behaviour).
- Your API key is stored encrypted on the phone. Requests go only to api.anthropic.com or generativelanguage.googleapis.com.
- Answers are shown on the lens and read aloud by the phone's text-to-speech (toggle).
- Short conversation memory (about 10 minutes).
- Default models: `claude-haiku-5-5`, `gemini-3.8-flash` (editable text fields).

## WhatsApp and other messages
- The in-app AI can see the last 3 hours of notifications (toggle): "¿qué me escribió Majo?", "resume mis mensajes".
- "Contéstale que llego en 10": the AI drafts the reply, the lens shows it, and nothing is sent until you
  long-press again and say "enviar" (or "cancelar"). The draft expires after 90 seconds.
- Dictated replies (long-press within 45 s of a message) work as before; "descartar" / "cancelar" dismiss.

## Commanding the phone with Gemini
- Long-press and say "Gemini" (or set the long press to "Phone assistant") to open the phone's own assistant,
  which can send messages, call, set timers and create events.
- Needs: Gemini as the phone's default assistant, and "Display over other apps" allowed for OpenMemo
  (Settings → Glasses → "Let OpenMemo open the phone assistant").
- Untested on hardware: whether Gemini then listens through the glasses microphone depends on Android's audio routing.

## Safer defaults
- Recording uploads are off until you turn them on.
- Encrypted connections only; plain `ws://` / `http://` is accepted only for a server on the phone itself.
- Android backup of app data is off.
- The CI build is no longer debuggable (app data can't be read over USB debugging; the hidden debug intents are off).

## Not done yet
- Relay on a laptop/server for tools such as Todoist: the WebSocket service option is kept for it.
- The Home screen still shows "Not configured" for the AI service when the in-app AI is used.
