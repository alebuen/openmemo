#!/usr/bin/env python3
"""Mock OpenMemo AI service (protocol v1, docs/AI_SERVICE_PROTOCOL.md).

A test tool: single user, all state in memory, one aiohttp app serving both the
WebSocket (/openmemo/v1) and the HTTP endpoints for audio and uploads.
"""
import asyncio
import io
import json
import math
import os
import random
import secrets
import shutil
import struct
import uuid
import wave
import tempfile
import subprocess
from datetime import datetime, timedelta, timezone
from pathlib import Path

from aiohttp import WSMsgType, web

# ---------------------------------------------------------------- config

HOST = os.environ.get("MOCK_HOST", "0.0.0.0")
PORT = int(os.environ.get("MOCK_PORT", "8787"))
API_KEY = os.environ.get("MOCK_API_KEY", "dev-key")
MIN_DELAY = float(os.environ.get("MOCK_MIN_DELAY", "5"))
MAX_DELAY = float(os.environ.get("MOCK_MAX_DELAY", "40"))
PROACTIVE_SECONDS = float(os.environ.get("MOCK_PROACTIVE_SECONDS", "300"))
# Base URL put into audioUrl / uploadUrl. Empty = derive from the Host header
# the phone used to reach us (works for LAN IPs, Tailscale names, adb reverse).
PUBLIC_URL = os.environ.get("MOCK_PUBLIC_URL", "").rstrip("/")
UPLOAD_DIR = Path(__file__).resolve().parent / "uploads"

# ---------------------------------------------------------------- state

state = {
    "seq": 0,             # last seq handed out (monotonic for the server run)
    "queue": [],          # unacked service->phone events, in seq order
    "clients": set(),     # websockets that completed the handshake
    "base_url": PUBLIC_URL or f"http://127.0.0.1:{PORT}",
    "settings": {},
    "idempotency": {},    # idempotencyKey -> response payload
    "tasks": {},          # requestId -> asyncio.Task producing its reply
    "cancelled": set(),   # requestIds cancelled by the phone
    "reply_kind": 0,      # rotates text / voice / both
    "audio": {},          # audio id -> wav bytes
    "uploads": {},        # token -> recording.uploadUrl params
    "stored_parts": {},   # (recordingId, part) -> file path
    "counter": 0,
}

REPLY_KINDS = ["text", "voice", "both"]

CANNED = [
    ("מחר", "מחר: 09:00 סטנדאפ\n11:00 רופא שיניים", "מחר יש לך סטנדאפ בתשע ורופא שיניים באחת עשרה."),
    ("Weather", "Tel Aviv: 24°C, clear", "It's twenty four degrees and clear in Tel Aviv."),
    ("תזכורת", "להתקשר לאמא בשש", "אל תשכח להתקשר לאמא בשש."),
    ("Done", "Added 'buy milk' to your list", "Okay, milk is on the list."),
]


def log(direction, data):
    ts = datetime.now().strftime("%H:%M:%S.%f")[:-3]
    print(f"{ts} {direction} {data}", flush=True)


def next_id(prefix):
    state["counter"] += 1
    return f"{prefix}-{state['counter']}"


def now_iso():
    return datetime.now(timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z")


# ---------------------------------------------------------------- audio

def make_tone_wav(seconds=1.5, freq=660.0, rate=16000):
    """Mono 16-bit PCM tone with a short fade in/out, as WAV bytes."""
    n = int(seconds * rate)
    fade = int(0.05 * rate)
    frames = bytearray()
    for i in range(n):
        env = min(1.0, i / fade, (n - i) / fade)
        frames += struct.pack("<h", int(12000 * env * math.sin(2 * math.pi * freq * i / rate)))
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        w.writeframes(bytes(frames))
    return buf.getvalue()


def say_wav(transcript):
    """Speaks the transcript with the macOS `say` voice (Carmit for Hebrew, Samantha otherwise)."""
    voice = "Carmit" if any("\u0590" <= ch <= "\u05ff" for ch in transcript) else "Samantha"
    with tempfile.TemporaryDirectory() as tmp:
        out = os.path.join(tmp, "speech.wav")
        subprocess.run(
            ["say", "-v", voice, "-o", out, "--file-format=WAVE", "--data-format=LEI16@16000", transcript],
            check=True,
        )
        with open(out, "rb") as f:
            return f.read()


def make_speech(transcript):
    """A `speech` object: spoken audio on macOS, a short tone elsewhere."""
    audio_id = uuid.uuid4().hex[:12]
    data = say_wav(transcript) if shutil.which("say") else make_tone_wav()
    with wave.open(io.BytesIO(data), "rb") as w:
        duration_ms = int(w.getnframes() * 1000 / w.getframerate())
    state["audio"][audio_id] = data
    return {
        "audioUrl": f"{state['base_url']}/audio/{audio_id}.wav",
        "format": "wav",
        "durationMs": duration_ms,
        "transcript": transcript,
    }


# ---------------------------------------------------------------- outgoing

async def send_frame(ws, frame):
    text = json.dumps(frame, ensure_ascii=False)
    log("OUT", text)
    await ws.send_str(text)


async def emit(event, payload):
    """Queue a service->phone event with a fresh seq and push it to live clients."""
    state["seq"] += 1
    frame = {"type": "event", "event": event, "seq": state["seq"], "payload": payload}
    state["queue"].append(frame)
    for ws in list(state["clients"]):
        try:
            await send_frame(ws, frame)
        except Exception as e:  # socket died; the event stays queued
            log("ERR", f"send failed: {e}")
            state["clients"].discard(ws)


def build_reply(request_id, title, text, transcript, kind):
    payload = {
        "replyId": next_id("a"),
        "requestId": request_id,
        "final": True,
        "priority": "normal",
        "expiresAt": (datetime.now(timezone.utc) + timedelta(hours=1)).isoformat(timespec="seconds").replace("+00:00", "Z"),
    }
    if kind in ("text", "both"):
        payload["display"] = {"title": title, "text": text}
    if kind in ("voice", "both"):
        payload["speech"] = make_speech(transcript)
    return payload


def next_reply_kind():
    kind = REPLY_KINDS[state["reply_kind"] % len(REPLY_KINDS)]
    state["reply_kind"] += 1
    return kind


# ---------------------------------------------------------------- request processing

async def process_message(request_id, text):
    delay = random.uniform(MIN_DELAY, MAX_DELAY)
    try:
        await asyncio.sleep(min(0.5, delay / 4))
        if request_id in state["cancelled"]:
            return
        await emit("request.progress", {"requestId": request_id, "text": "Thinking…"})

        if "fail" in (text or "").lower():
            await asyncio.sleep(delay / 2)
            if request_id not in state["cancelled"]:
                await emit("request.failed", {"requestId": request_id, "message": "Mock failure (text contained 'fail')"})
            return

        await asyncio.sleep(delay / 2)
        if request_id in state["cancelled"]:
            return
        await emit("request.progress", {"requestId": request_id, "text": "מחפש ביומן…"})
        await asyncio.sleep(delay / 2)
        if request_id in state["cancelled"]:
            return
        title, body, transcript = random.choice(CANNED)
        kind = next_reply_kind()
        body = f"{body}\n(you said: {text})" if text else body
        await emit("reply", build_reply(request_id, title, body, transcript, kind))
    finally:
        state["tasks"].pop(request_id, None)


async def meeting_summary(recording_id, title):
    await asyncio.sleep(random.uniform(MIN_DELAY, MAX_DELAY) / 2)
    parts = sorted(p for (rid, p) in state["stored_parts"] if rid == recording_id)
    text = (f"סיכום פגישה: {title or recording_id}\n"
            f"• {len(parts)} part(s) received\n• החלטה: ממשיכים עם גרסה 1.4\n• Action: Ilia to send the deck")
    await emit("reply", build_reply(recording_id, "Meeting summary", text,
                                     "Here is the summary of your meeting. You agreed to ship version 1.4.", "both"))


async def proactive_loop():
    while True:
        await asyncio.sleep(PROACTIVE_SECONDS)
        kind = next_reply_kind()
        await emit("reply", build_reply(None, "תזכורת", "בעוד 15 דקות: שיחה עם דנה",
                                        "Reminder: call with Dana in fifteen minutes.", kind))


# ---------------------------------------------------------------- method handlers
# Each returns a payload dict (ok) or raises ProtoError.

class ProtoError(Exception):
    def __init__(self, code, message, **extra):
        super().__init__(message)
        self.code, self.message, self.extra = code, message, extra


def idempotent(params, make_payload):
    key = params.get("idempotencyKey")
    if key and key in state["idempotency"]:
        return state["idempotency"][key]
    payload = make_payload()
    if key:
        state["idempotency"][key] = payload
    return payload


async def m_message_send(params):
    text = params.get("text")
    if not text and not params.get("audioUrl"):
        raise ProtoError("bad_request", "text or audioUrl required")

    def start():
        request_id = next_id("q")
        delay_hint = int((MIN_DELAY + MAX_DELAY) / 2)
        state["tasks"][request_id] = asyncio.create_task(
            process_message(request_id, text or "(audio message)"))
        return {"requestId": request_id, "etaSeconds": delay_hint, "ackText": "On it"}

    return idempotent(params, start)


async def m_message_cancel(params):
    request_id = params.get("requestId")
    if not request_id:
        raise ProtoError("bad_request", "requestId required")
    state["cancelled"].add(request_id)
    task = state["tasks"].pop(request_id, None)
    if task:
        task.cancel()
    return {"requestId": request_id, "cancelled": task is not None}


async def m_settings_update(params):
    state["settings"].update(params)
    return {"settings": state["settings"]}


async def m_recording_upload_url(params):
    for field in ("recordingId", "part", "fileName"):
        if field not in params:
            raise ProtoError("bad_request", f"{field} required")

    def make():
        token = secrets.token_urlsafe(12)
        state["uploads"][token] = params
        content_type = params.get("contentType", "application/octet-stream")
        return {
            "uploadUrl": f"{state['base_url']}/upload/{token}",
            "method": "PUT",
            "headers": {"Content-Type": content_type},
            "expiresAt": (datetime.now(timezone.utc) + timedelta(hours=1)).isoformat(timespec="seconds").replace("+00:00", "Z"),
        }

    return idempotent(params, make)


async def m_recording_confirm(params):
    key = (params.get("recordingId"), params.get("part"))
    if key not in state["stored_parts"]:
        raise ProtoError("bad_request", f"no upload stored for {key}")
    return {"recordingId": key[0], "part": key[1], "stored": True}


METHODS = {
    "message.send": m_message_send,
    "message.cancel": m_message_cancel,
    "settings.update": m_settings_update,
    "recording.uploadUrl": m_recording_upload_url,
    "recording.confirm": m_recording_confirm,
}


# ---------------------------------------------------------------- phone events

async def on_phone_event(name, payload):
    if name == "ack":
        seq = payload.get("seq", 0)
        state["queue"] = [e for e in state["queue"] if e["seq"] > seq]
    elif name == "recording.uploaded":
        rid, part = payload.get("recordingId"), payload.get("part")
        meta = next((m for m in state["uploads"].values()
                     if m.get("recordingId") == rid and m.get("part") == part), {})
        if payload.get("lastPart") and meta.get("kind", "meeting") == "meeting":
            asyncio.create_task(meeting_summary(rid, meta.get("title")))
    # unknown events are ignored (§3)


# ---------------------------------------------------------------- websocket

def authorized(request):
    return request.headers.get("Authorization", "") == f"Bearer {API_KEY}"


async def ws_handler(request):
    if not authorized(request):
        log("ERR", f"401 from {request.remote}")
        return web.json_response({"error": {"code": "unauthorized", "message": "bad api key"}}, status=401)
    if not PUBLIC_URL:
        state["base_url"] = f"{request.scheme}://{request.host}"

    ws = web.WebSocketResponse()
    await ws.prepare(request)
    log("---", f"ws open from {request.remote}")
    try:
        async for msg in ws:
            if msg.type != WSMsgType.TEXT:
                continue
            log("IN ", msg.data)
            try:
                frame = json.loads(msg.data)
            except ValueError:
                continue
            if frame.get("type") == "event":
                await on_phone_event(frame.get("event"), frame.get("payload") or {})
            elif frame.get("type") == "req":
                await handle_req(ws, frame)
    finally:
        state["clients"].discard(ws)
        log("---", f"ws closed ({ws.close_code})")
    return ws


async def handle_req(ws, frame):
    req_id, method, params = frame.get("id"), frame.get("method"), frame.get("params") or {}

    if method == "connect":
        if params.get("protocol") != 1:
            await send_frame(ws, {"type": "res", "id": req_id, "ok": False, "payload": {"supported": [1]},
                                  "error": {"code": "unsupported_protocol", "message": "only protocol 1"}})
            return
        last_seq = int(params.get("lastSeq") or 0)
        if last_seq > state["seq"]:
            # The phone saw more than this server ever sent: the server restarted. Its numbering wins.
            last_seq = 0
        # lastSeq means the phone already has everything up to it: treat as an implicit ack.
        state["queue"] = [e for e in state["queue"] if e["seq"] > last_seq]
        resume_from = state["queue"][0]["seq"] if state["queue"] else state["seq"] + 1
        await send_frame(ws, {"type": "res", "id": req_id, "ok": True, "payload": {
            "protocol": 1, "serverTime": now_iso(), "resumeFrom": resume_from}})
        for event in list(state["queue"]):
            await send_frame(ws, event)
        state["clients"].add(ws)
        return

    if ws not in state["clients"]:
        await send_frame(ws, {"type": "res", "id": req_id, "ok": False,
                              "error": {"code": "bad_request", "message": "send connect first"}})
        return

    handler = METHODS.get(method)
    if handler is None:
        await send_frame(ws, {"type": "res", "id": req_id, "ok": False,
                              "error": {"code": "unknown_method", "message": f"unknown method {method}"}})
        return
    try:
        payload = await handler(params)
        await send_frame(ws, {"type": "res", "id": req_id, "ok": True, "payload": payload})
    except ProtoError as e:
        await send_frame(ws, {"type": "res", "id": req_id, "ok": False,
                              "error": {"code": e.code, "message": e.message, **e.extra}})


# ---------------------------------------------------------------- http

async def audio_handler(request):
    audio_id, ext = request.match_info["id"], request.match_info["ext"]
    data = state["audio"].get(audio_id)
    log("HTTP", f"GET /audio/{audio_id}.{ext} -> {'200' if data and ext == 'wav' else '404'}")
    if not data or ext != "wav":
        raise web.HTTPNotFound()
    return web.Response(body=data, content_type="audio/wav")


async def upload_handler(request):
    token = request.match_info["token"]
    meta = state["uploads"].get(token)
    if not meta:
        log("HTTP", f"PUT /upload/{token} -> 404")
        raise web.HTTPNotFound()
    body = await request.read()
    UPLOAD_DIR.mkdir(exist_ok=True)
    safe_name = Path(str(meta["fileName"])).name
    path = UPLOAD_DIR / f"{meta['recordingId']}_{safe_name}"
    path.write_bytes(body)
    state["stored_parts"][(meta["recordingId"], meta["part"])] = path
    log("HTTP", f"PUT /upload/{token} -> 200 ({len(body)} bytes -> {path.name})")
    return web.json_response({"ok": True, "bytes": len(body)})


async def on_startup(app):
    app["proactive"] = asyncio.create_task(proactive_loop())


def main():
    app = web.Application(client_max_size=1024 ** 3)  # allow large recordings
    app.router.add_get("/openmemo/v1", ws_handler)
    app.router.add_get(r"/audio/{id}.{ext:(wav|mp3)}", audio_handler)
    app.router.add_put("/upload/{token}", upload_handler)
    app.on_startup.append(on_startup)
    log("---", f"mock AI service on ws://{HOST}:{PORT}/openmemo/v1 key={API_KEY!r} "
               f"delay={MIN_DELAY}-{MAX_DELAY}s proactive={PROACTIVE_SECONDS}s")
    web.run_app(app, host=HOST, port=PORT, print=None)


if __name__ == "__main__":
    main()
