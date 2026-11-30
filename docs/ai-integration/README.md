# Connect your AI application to OpenMemo

This guide is for the developer (or coding agent) of an AI application that should answer what you say to
your MemoMind One glasses. The full wire format is in [`AI_SERVICE_PROTOCOL.md`](../AI_SERVICE_PROTOCOL.md).
This page says how to use it and how the current app behaves. **Where the two differ, this page describes
the app.**

## How it works

```
glasses ──Bluetooth── phone (OpenMemo) ──one WebSocket──> your AI application
```

- Your application is the **server**. The phone connects to it and keeps one WebSocket open.
- The phone turns speech into text. You receive text, never the voice clip.
- Voice commands (next song, pause, record meeting) run on the phone and are **not** sent to you, unless
  the user turned that command off.
- You answer when you are ready, with text, voice or both. You can also send messages nobody asked for.

## Quick start

1. Run a server (the example below, or [`tools/mock-ai-service`](../../tools/mock-ai-service)).
2. In OpenMemo open **Settings → AI service**, enter the address (`wss://your-host/openmemo/v1`) and the API
   key, then tap **Save & connect**. Both fields are required. The status should show **Online**.
3. Long-press the glasses temple and ask a question.

The phone must be able to reach the address. `ws://` works for testing on a trusted network. Use `wss://`
for anything else, because the key and your words travel on this connection.

## Minimal server

Python with `aiohttp` (`pip install aiohttp`). It echoes your question back as text. It keeps its queue in
memory, handles one phone and does not cover recordings.

```python
import asyncio, json, os, uuid
from aiohttp import web, WSMsgType

KEY = os.environ["OPENMEMO_KEY"]
last_seq = 0        # highest seq issued so far
queue = []          # events the phone has not acknowledged yet
phone = None        # the connected socket

async def emit(event, payload):
    global last_seq
    last_seq += 1
    frame = {"type": "event", "event": event, "seq": last_seq, "payload": payload}
    queue.append(frame)
    if phone is not None and not phone.closed:
        await phone.send_json(frame)

async def answer(request_id, text):
    await asyncio.sleep(1)                      # call your model here
    await emit("reply", {
        "replyId": str(uuid.uuid4()),           # unique, forever
        "requestId": request_id,
        "final": True,
        "display": {"title": "Echo", "text": text},
    })

async def handle(request):
    global phone
    if request.headers.get("Authorization") != f"Bearer {KEY}":
        raise web.HTTPUnauthorized()
    ws = web.WebSocketResponse()
    await ws.prepare(request)
    tasks = set()
    async for msg in ws:
        if msg.type != WSMsgType.TEXT:
            continue
        frame = json.loads(msg.data)
        params = frame.get("params", {})
        if frame["type"] == "event":
            if frame["event"] == "ack":
                queue[:] = [e for e in queue if e["seq"] > frame["payload"]["seq"]]
            continue
        if frame["type"] != "req":
            continue
        reply = {"type": "res", "id": frame["id"], "ok": True, "payload": {}}
        method = frame["method"]
        if method == "connect":
            seen = params["lastSeq"]
            if seen > last_seq:                 # we restarted and lost the numbering
                seen = 0
            pending = [e for e in queue if e["seq"] > seen]
            resume = pending[0]["seq"] if pending else last_seq + 1
            reply["payload"] = {"protocol": 1, "resumeFrom": resume}
            await ws.send_json(reply)
            for event in pending:
                await ws.send_json(event)
            phone = ws
            continue
        if method == "message.send":
            request_id = str(uuid.uuid4())
            reply["payload"] = {"requestId": request_id}
            await ws.send_json(reply)           # respond first, answer later
            task = asyncio.create_task(answer(request_id, params["text"]))
            tasks.add(task)
            task.add_done_callback(tasks.discard)
            continue
        if method not in ("settings.update", "message.cancel"):
            reply = {"type": "res", "id": frame["id"], "ok": False,
                     "error": {"code": "unknown_method", "message": method}}
        await ws.send_json(reply)
    return ws

app = web.Application()
app.router.add_get("/openmemo/v1", handle)
web.run_app(app, port=int(os.environ.get("PORT", "8787")))
```

```sh
OPENMEMO_KEY=choose-a-long-random-key python server.py
```

A real service must keep `seq` and the queue on disk, per user. `resumeFrom` is the next `seq` you will
send. If you ever lose your numbering, send a `resumeFrom` no higher than the phone's `lastSeq`, as the
example does, or the app drops your new events as duplicates.

## What you receive

| Frame | When | What to do |
|---|---|---|
| `connect` (request) | the socket opens | Respond `ok` within 15 s with `protocol: 1` and `resumeFrom`, then resend events with `seq > lastSeq` |
| `settings.update` (request) | after connect, and on change | Store `dailySummaryTime`, `timezone`, `locale`; respond `ok` |
| `message.send` (request) | you asked something | Respond within 20 s with `requestId`, then work |
| `message.cancel` (request) | Cancel tapped in the app | Stop work; respond `ok` |
| `ack` (event) | the phone stored an event | Drop queued events up to that `seq` |

`message.send` params: `text`, `lang` (`he-IL` or `en-US`), `source` (currently always `glasses_voice`),
`context.activeApp`, `idempotencyKey`, `clientMessageId`. Answer in the language of `lang`.

An optional `ackText` in your response shows on the lens right away.

## What you send

Every event needs a **numeric `seq` that only goes up**. Events without `seq` are ignored.

### `reply`

```json
{"type":"event","event":"reply","seq":43,"payload":{
  "replyId":"a-555",
  "requestId":"q-901",
  "final":true,
  "priority":"normal",
  "display":{"title":"Tomorrow","text":"09:00 Standup\n11:00 Dentist"},
  "speech":{"audioUrl":"https://your-host/audio/a-555.mp3","format":"mp3","transcript":"You have two meetings."},
  "expiresAt":"2027-01-01T19:00:00Z"
}}
```

| Field | Notes |
|---|---|
| `replyId` | Must be unique forever. A resend with the same text and request is ignored; reusing an ID for new text overwrites the earlier message |
| `requestId` | The one you returned for the request. `null` for a message nobody asked for |
| `final` | `false` if more replies will follow for this request |
| `priority` | `urgent` interrupts the current playback. Anything else queues |
| `display` | Text for the lens. Leave out for voice only |
| `speech` | Audio for the glasses speakers. Leave out for text only |
| `expiresAt` | Optional ISO 8601 time. After it, the reply is stored but not shown or played |

**Lens space is small:** a title and about 5 lines of 36 characters. The rest is cut on the glasses (the
app's AI tab keeps the full text). Text stays up for about 15 seconds. A text-only reply holds the lens for at
least 6 seconds before the next one is shown, unless that one is `urgent`.

**Voice:** you generate the audio; the phone does no text-to-speech. Use `mp3`, `ogg_opus` or `wav`. The
phone downloads `audioUrl` **without your Authorization header**, so use an unguessable, short-lived signed
URL, and finish the download within 30 seconds. Always include `transcript`.

**Messages nobody asked for** (`requestId: null`) are not played or shown on the lens if the user turned off
**Allow proactive messages**. They still appear in the AI tab.

### `request.progress` and `request.failed`

```json
{"type":"event","event":"request.progress","seq":44,"payload":{"requestId":"q-901","text":"Searching calendar…"}}
{"type":"event","event":"request.failed","seq":45,"payload":{"requestId":"q-901","message":"Calendar unavailable"}}
```

Progress is shown, never spoken.

### Requests you can send to the phone

Send a `req` frame with your own `id`; the phone answers with a `res`.

| Method | Params | Effect |
|---|---|---|
| `glasses.show` | `{"title":"Timer","text":"5 minutes left"}` | Shows text without saving it to history |
| `recording.start` | `{"title":"Design review"}` | Starts a meeting recording; returns `recordingId` |
| `recording.stop` | `{}` | Stops the meeting recording |

`recording.start` starts at once, without asking the user. Only send it when the user asked for it.

## Recordings (optional)

This happens only while **Settings → Recordings → Upload to my AI service** is on.

1. `recording.uploadUrl` (request): `recordingId`, `part`, `lastPart`, `kind` (`meeting`, `all_day` or
   `call`), `title`, `fileName`, `contentType` (`audio/mp4` or `audio/ogg`), `sizeBytes`, `startedAt`,
   `durationMs`, `idempotencyKey`. Respond with `{"uploadUrl":"https://…","method":"PUT","headers":{}}`.
2. The phone sends the file to that URL, then a `recording.uploaded` event.
3. `recording.confirm` (request) with `recordingId` and `part`. Respond `ok` only once the file is safely
   stored.
4. When a meeting or call arrives with `lastPart: true`, summarize it and send a `reply` whose `requestId`
   is the `recordingId`. The summary then shows under that recording. `all_day` parts never set `lastPart`.

Parts upload one at a time. A part you keep failing is retried, with growing delays up to 10 minutes, and
holds back the ones after it.

## Reliability rules

- **Keep events until acknowledged,** and resend them after the next `connect`.
- **Respect `idempotencyKey`:** a repeated key must not start the work twice.
- **Send well-formed frames.** A malformed event is logged on the phone, skipped and not acknowledged.
- **Reject a bad key with HTTP 401** on the upgrade. The app then stops retrying and shows **Check API key**.
- **After a lost connection** the phone retries with growing delays, up to 60 seconds, and right away when
  the phone's network comes back. If only your server was down, expect up to 60 seconds of lag.
- Ping/pong must work: the phone pings every 25 seconds.

## Test it

- Watch the phone's side: `adb logcat -s OpenMemoAiLink OpenMemoReplies OpenMemoAssistant`
- Debug builds can send a question without speaking (it also runs voice commands for real):
  `adb shell am broadcast -p com.openmemo.glasses -a com.openmemo.glasses.DEBUG_UTTERANCE --es text 'what is on my calendar'`
- [`tools/mock-ai-service`](../../tools/mock-ai-service) shows delayed replies, voice, proactive messages and
  recording uploads.
