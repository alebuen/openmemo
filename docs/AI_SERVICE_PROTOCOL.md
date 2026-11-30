# OpenMemo ↔ AI Service Protocol (v1)

Status: draft, 2026-11-28. Both sides (the OpenMemo Android app and the user's AI service) implement this document.

## 1. Goals

- Voice-activated requests from the glasses, answered by the service seconds or minutes later.
- Replies can be **text**, **voice**, or **both**, and the service decides per reply.
- Multiple requests in flight; the service can also push messages nobody asked for.
- Nothing is lost when the phone drops off the network: replies are queued on the service until the phone acknowledges them.
- The glasses never wait. The phone app owns the connection, the queues and the playback.

## 2. Transport

- One persistent **WebSocket over TLS**: `wss://<user-provided-host>/openmemo/v1`. The URL is a user setting in the app.
- The phone is always the client (outbound connection; works on mobile data, Wi-Fi, Tailscale).
- Text frames, UTF-8 JSON. Binary frames are not used in v1. Audio travels as HTTPS URLs (see §6).
- Auth: `Authorization: Bearer <api key>` header on the WebSocket upgrade request. The key is entered once in the app and stored encrypted (Android Keystore / EncryptedSharedPreferences).
- Keep-alive: WebSocket ping every 25 s from the phone; the service closes connections silent for 90 s.
- Reconnect: exponential backoff 1 s → 2 → 4 … capped at 60 s, plus jitter. Reconnect immediately when the network comes back.

## 3. Envelope (borrowed from the OpenClaw gateway protocol)

The frame shapes follow the OpenClaw gateway protocol (`req` / `res` / `event`, see https://docs.openclaw.ai/gateway/protocol). We do **not** implement OpenClaw's pairing, roles or scopes; only the envelope and its conventions are reused, so a future OpenClaw bridge is a thin adapter.

```jsonc
// Request (either direction)
{"type":"req","id":"r-123","method":"<name>","params":{...}}
// Response to a request
{"type":"res","id":"r-123","ok":true,"payload":{...}}
{"type":"res","id":"r-123","ok":false,"error":{"code":"bad_request","message":"..."}}
// Event (either direction, no response expected)
{"type":"event","event":"<name>","seq":42,"payload":{...}}
```

Rules:
- `id` is unique per sender per connection (a counter is fine).
- Every **service → phone** event carries a monotonically increasing `seq` per user (persisted on the service). Phone → service events have no `seq`.
- Side-effecting requests carry `params.idempotencyKey` (a UUID). Retrying with the same key must not create a second request.
- Unknown `method` → `res` with `ok:false, error.code:"unknown_method"`. Unknown `event` → ignore. Unknown fields → ignore (forward compatibility).

## 4. Handshake

1. Phone opens the socket and sends:
```json
{"type":"req","id":"r-1","method":"connect","params":{
  "protocol":1,
  "client":{"app":"openmemo-android","version":"1.4.0","device":"Pixel 9a"},
  "lastSeq":41,
  "capabilities":{"tts":true,"stt":true,"audioFormats":["mp3","ogg_opus","wav"],"glassesConnected":true},
  "locale":"he-IL",
  "timezone":"Asia/Jerusalem"
}}
```
2. Service replies:
```json
{"type":"res","id":"r-1","ok":true,"payload":{"protocol":1,"serverTime":"2026-11-28T18:00:00Z","resumeFrom":42}}
```
3. The service then re-sends, in `seq` order, every queued event with `seq > lastSeq`.
4. `resumeFrom` is the next `seq` the service will send. If it is lower than or equal to the phone's `lastSeq`, the service lost its queue (reset/migration); the phone then adopts `resumeFrom - 1` as its `lastSeq` instead of discarding the new events as duplicates.

## 5. Phone → service

### 5.1 `message.send` (request): user spoke or typed something
```json
{"type":"req","id":"r-7","method":"message.send","params":{
  "idempotencyKey":"5f0c…",
  "clientMessageId":"u-17",
  "source":"glasses_voice",          // glasses_voice | glasses_button | phone_text | phone_voice
  "text":"מה יש לי מחר בבוקר?",       // present when STT ran on the phone
  "audioUrl":null,                   // reserved, always null (see 5.2)
  "lang":"he-IL",
  "context":{"activeApp":"teleprompter","location":null}
}}
```
Response (sent immediately, before processing):
```json
{"type":"res","id":"r-7","ok":true,"payload":{"requestId":"q-901","etaSeconds":30,"ackText":"On it"}}
```
`ackText` is optional. If present the phone speaks or shows it right away, otherwise the phone uses its own local "working" cue (§7).

### 5.2 Speech-to-text happens before `message.send`
- The phone turns speech into text itself, with Android's recognizer or with the transcription provider the user picked in the app, and sends `text`.
- The phone doesn't upload voice clips with a request, so the service needs no speech-to-text for requests. `audioUrl` is reserved.
- The phone also decides whether the words are a local command (recording, music) or a request. Only requests reach the service.

### 5.3 `message.cancel` (request)
`{"method":"message.cancel","params":{"requestId":"q-901"}}`. The service stops work if it can and sends no further replies for that request.

### 5.4 `ack` (event)
`{"type":"event","event":"ack","payload":{"seq":42}}`. The phone sends it after an event is **stored locally**; it doesn't wait for playback. The service may drop queued events with `seq <= 42`.

### 5.5 `settings.update` (request)
Lets the service know user preferences it needs for scheduled work:
```json
{"method":"settings.update","params":{"dailySummaryTime":"21:30","timezone":"Asia/Jerusalem","locale":"he-IL"}}
```

### 5.6 `recording.uploadUrl` (request), see §8.

## 6. Service → phone

### 6.1 `request.progress` (event): optional status while working
```json
{"type":"event","event":"request.progress","seq":42,"payload":{"requestId":"q-901","text":"Searching calendar…"}}
```
The phone shows it on the glasses' AI status line. It is never spoken unless `speak:true`.

### 6.2 `reply` (event): the answer, or a proactive message
```json
{"type":"event","event":"reply","seq":43,"payload":{
  "replyId":"a-555",
  "requestId":"q-901",               // null for proactive messages
  "final":true,                      // false = more replies for this request will follow
  "priority":"normal",               // low | normal | urgent  (urgent interrupts current playback)
  "display":{"title":"Tomorrow","text":"09:00 Standup\n11:00 Dentist"},   // omit = voice only
  "speech":{"audioUrl":"https://…/a-555.mp3","format":"mp3","durationMs":4200,"transcript":"You have two meetings…"},  // omit = text only
  "expiresAt":"2026-11-28T19:00:00Z" // optional; phone skips playback after this time
}}
```
- **Text only:** `display` present, `speech` absent.
- **Voice only:** `speech` present, `display` absent (the phone still stores `speech.transcript` in history).
- **Both:** both present. The displayed text and the spoken audio do not have to match.
- Voice is produced by the service (`audioUrl`, HTTPS, short-lived signed URL is fine). The phone downloads it before playing. If the download fails it falls back to showing `speech.transcript` as text.

### 6.3 `request.failed` (event)
`{"event":"request.failed","seq":44,"payload":{"requestId":"q-901","message":"Calendar unavailable"}}`. The phone shows the message briefly and plays an error tone.

### 6.4 Requests the service may send to the phone
| method | params | phone does |
|---|---|---|
| `glasses.show` | `{text, title?, durationMs?}` | show text without storing in history (e.g. a timer) |
| `recording.start` | `{kind:"meeting", title?}` | start a meeting recording (asks the user first if the setting requires it) |
| `recording.stop` | `{}` | stop the active meeting recording |

## 7. Phone behaviour (for reference; it doesn't change the wire format)

1. Trigger (glasses wake word, temple shortcut, or app button) → glasses show **"Listening…"**.
2. STT finishes → glasses show the recognised text, phone sends `message.send`, plays a short "working" chime through the glasses (Bluetooth audio), glasses show **"Thinking…"**.
3. `reply` events go into a persistent local **inbox** (Room DB) and then into a **playback queue**:
   - one item plays at a time, in `seq` order; `urgent` interrupts;
   - before playing a late reply (>10 s after the request) the phone plays a notification chime and shows the title;
   - text goes to the glasses Voice-AI answer view (`0x0C`), or to a notification card (`0x05`) if another glasses app (teleprompter, guitar) owns the display;
   - audio plays through the phone's media output, which is the glasses speakers when connected.
4. If the glasses are disconnected, replies stay in the inbox (and an Android notification is posted). Nothing is dropped.

## 8. Recordings (meetings and all-day)

Recordings are uploaded to storage the user defines; the phone never holds storage credentials. Uploading is optional: the user can switch it off, and the phone can transcribe recordings on its own. Switched off, nothing in this section happens and queued parts wait on the phone.

1. Phone asks for an upload slot:
```json
{"method":"recording.uploadUrl","params":{"idempotencyKey":"…","kind":"meeting","fileName":"meeting_20261128_101500_part001.m4a","contentType":"audio/mp4","sizeBytes":5242880,"startedAt":"2026-11-28T10:15:00+02:00","durationMs":600000,"recordingId":"rec-77","part":1,"lastPart":false,"title":"Design review"}}
```
2. Service answers with a presigned URL (S3-compatible or any HTTPS PUT target):
```json
{"type":"res","id":"r-9","ok":true,"payload":{"uploadUrl":"https://…","method":"PUT","headers":{"Content-Type":"audio/mp4"},"expiresAt":"…"}}
```
3. Phone uploads with `PUT`, then sends `{"type":"event","event":"recording.uploaded","payload":{"recordingId":"rec-77","part":1,"lastPart":false}}`.
4. The phone deletes the local file only after a successful upload and an `ok` response to a second request, `recording.confirm {recordingId, part}`.
5. Processing is the service's job:
   - `kind:"meeting"`: transcribe and summarise when `lastPart:true` arrives; send the summary back as a `reply`.
   - `kind:"all_day"`: hold until `dailySummaryTime`, then transcribe and summarise the day and send one `reply` (proactive).

Uploads are retried with backoff and only on Wi-Fi if the user enables "Upload on Wi-Fi only". Unuploaded files stay on the phone and are listed as "Pending upload".

## 9. Error codes

`unauthorized`, `bad_request`, `unknown_method`, `rate_limited` (include `retryAfterMs`), `unavailable`, `internal`. On `unauthorized` the phone stops reconnecting and shows "Check API key" in the app.

## 10. Versioning

`protocol` is an integer. The service rejects unsupported versions with `res ok:false error.code:"unsupported_protocol"` and `payload.supported:[1]`. Adding optional fields does not bump the version.
