# Mock OpenMemo AI service

A stand-in for the user's AI service, implementing the service side of
[`docs/AI_SERVICE_PROTOCOL.md`](../../docs/AI_SERVICE_PROTOCOL.md) (v1) so the Android app can be tested end to end.
Single user, all state in memory, plain `ws://` / `http://` (no TLS).

## Run

```bash
cd tools/mock-ai-service
python3 -m venv .venv
.venv/bin/pip install -r requirements.txt
.venv/bin/python server.py
```

It listens on `0.0.0.0:8787`. In the app set the URL to `ws://<your-machine-ip>:8787/openmemo/v1` and the API key to `dev-key`.
From the emulator use `ws://10.0.2.2:8787/openmemo/v1`. Over USB, `adb reverse tcp:8787 tcp:8787` lets the phone use `ws://127.0.0.1:8787/openmemo/v1`.

Every frame in and out, plus every audio/upload HTTP hit, is logged to stdout as one line.

## Environment variables

| var | default | meaning |
|---|---|---|
| `MOCK_API_KEY` | `dev-key` | expected `Authorization: Bearer <key>`; anything else gets HTTP 401 on the upgrade |
| `MOCK_HOST` | `0.0.0.0` | bind address |
| `MOCK_PORT` | `8787` | port |
| `MOCK_MIN_DELAY` / `MOCK_MAX_DELAY` | `5` / `40` | random reply delay range, seconds |
| `MOCK_PROACTIVE_SECONDS` | `300` | interval of the unsolicited reply (`requestId: null`) |
| `MOCK_PUBLIC_URL` | (empty) | base URL put into `audioUrl` / `uploadUrl`. Empty = the scheme+host the phone used to connect |

## Behaviour

- `connect`: answers `resumeFrom = lastSeq + 1`, then resends every queued event with `seq > lastSeq`. `lastSeq` also counts as an implicit ack. `protocol != 1` gets `unsupported_protocol`.
- `message.send`: immediate `res` with `requestId`, `etaSeconds`, `ackText`. Then `request.progress` events and a `reply` after a random delay. Reply kinds rotate text only → voice only → text+voice. Text containing `fail` produces `request.failed`. Repeating an `idempotencyKey` returns the original response.
- `message.cancel`: stops the pending reply for that `requestId`.
- `ack` event: drops queued events with `seq <= n`. Unacked events stay queued and are resent on reconnect. Events produced while the phone is offline are queued too.
- `settings.update`: stored and echoed back.
- `recording.uploadUrl` returns `PUT http://<host>/upload/<token>`. The file is saved as `uploads/<recordingId>_<fileName>`. `recording.confirm` returns ok only after the file is stored. The `recording.uploaded` event with `lastPart:true` on a `meeting` triggers a text+voice `reply` whose `requestId` is the `recordingId` and which carries a fake summary.
- Voice: `speech.audioUrl` points to `GET /audio/<id>.wav`, speech from the macOS `say` command, or a short sine tone where `say` is missing (`format: "wav"`, `durationMs` matches the clip).
- Some replies are in Hebrew (e.g. `מחר: 09:00 סטנדאפ`).
- `seq` is monotonic for the life of the process. A restart resets it to 0 and clears the queue, so clear the app's stored `lastSeq` after restarting the mock.

Not implemented: service → phone requests (`glasses.show`, `recording.start/stop`), the 90 s idle close, `all_day` recording summaries, and transcription of `audioUrl` messages (they get a canned reply).

## Test client

```bash
.venv/bin/python test_client.py --spawn --url ws://127.0.0.1:18787/openmemo/v1
```

`--spawn` starts `server.py` on the URL's port with 1–3 s delays. The client checks auth, connects, sends 3 messages back to back, acks only the first event and disconnects. It reconnects with `lastSeq` and checks the resend, then covers audio download, `fail`, cancel, idempotency, the meeting upload flow and an empty queue after full acks. It exits non-zero on any failure.
To test an already running server, drop `--spawn` and pass `--max-delay` matching its `MOCK_MAX_DELAY`.

Note: on this Mac OrbStack already listens on `127.0.0.1:8787`, so local tests against `127.0.0.1:8787` reach OrbStack instead of the mock, which is why the example uses port 18787. The phone reaching the Mac's LAN IP on 8787 still gets the mock.
