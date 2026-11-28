#!/usr/bin/env python3
"""End-to-end check of the mock AI service.

    python test_client.py --spawn          # starts server.py itself with short delays
    python test_client.py --url ws://127.0.0.1:8787/openmemo/v1 --key dev-key --max-delay 40

Exits 0 when every check passes, 1 otherwise.
"""
import argparse
import asyncio
import json
import os
import subprocess
import sys
import time
import uuid
from urllib.parse import urlparse
from pathlib import Path

import aiohttp

HERE = Path(__file__).resolve().parent


class Client:
    def __init__(self, session, url, key):
        self.session, self.url, self.key = session, url, key
        self.ws = None
        self.n = 0
        self.inbox = []  # frames received but not consumed yet

    async def open(self, last_seq):
        self.ws = await self.session.ws_connect(self.url, headers={"Authorization": f"Bearer {self.key}"})
        res = await self.request("connect", {
            "protocol": 1, "lastSeq": last_seq, "locale": "he-IL", "timezone": "Asia/Jerusalem",
            "client": {"app": "openmemo-test-client", "version": "0.1", "device": "cli"},
            "capabilities": {"tts": True, "stt": True, "audioFormats": ["mp3", "wav"], "glassesConnected": True}})
        return res

    async def close(self):
        await self.ws.close()

    async def send(self, frame):
        await self.ws.send_str(json.dumps(frame, ensure_ascii=False))

    async def recv(self, timeout):
        if self.inbox:
            return self.inbox.pop(0)
        msg = await asyncio.wait_for(self.ws.receive(), timeout)
        if msg.type != aiohttp.WSMsgType.TEXT:
            raise ConnectionError(f"socket closed: {msg.type}")
        frame = json.loads(msg.data)
        if frame.get("type") == "event":
            p = frame["payload"]
            kind = "+".join(k for k in ("display", "speech") if k in p)
            extra = f" kind={kind}" if frame["event"] == "reply" else ""
            print(f"   <- event seq={frame['seq']} {frame['event']} requestId={p.get('requestId')}{extra}")
        return frame

    async def request(self, method, params, timeout=5):
        """Send a req and wait for its res; events that arrive meanwhile are kept in the inbox."""
        self.n += 1
        rid = f"t-{self.n}"
        await self.send({"type": "req", "id": rid, "method": method, "params": params})
        stash = []
        while True:
            frame = await self.recv(timeout)
            if frame.get("type") == "res" and frame.get("id") == rid:
                self.inbox = stash + self.inbox
                return frame
            stash.append(frame)

    async def next_event(self, timeout):
        while True:
            frame = await self.recv(timeout)
            if frame.get("type") == "event":
                return frame

    async def ack(self, seq):
        await self.send({"type": "event", "event": "ack", "payload": {"seq": seq}})


failures = []


def check(cond, what):
    print(f"[{'PASS' if cond else 'FAIL'}] {what}")
    if not cond:
        failures.append(what)


async def run(url, key, max_delay):
    http_base = url.replace("ws://", "http://").replace("wss://", "https://").split("/openmemo")[0]
    wait = max_delay + 3
    async with aiohttp.ClientSession() as s:
        # 0. auth
        try:
            await s.ws_connect(url, headers={"Authorization": "Bearer wrong"})
            check(False, "bad key rejected with 401")
        except aiohttp.WSServerHandshakeError as e:
            check(e.status == 401, f"bad key rejected with 401 (got {e.status})")

        # 1. connect fresh, send 3 messages back-to-back
        c = Client(s, url, key)
        print("\n== connection 1")
        res = await c.open(last_seq=0)
        check(res["ok"] and res["payload"]["protocol"] == 1, f"connect ok: {res['payload']}")
        # drain anything left over from a previous run of this server
        while True:
            try:
                ev = await c.next_event(0.3)
                await c.ack(ev["seq"])
            except asyncio.TimeoutError:
                break

        res = await c.request("settings.update", {"dailySummaryTime": "21:30", "timezone": "Asia/Jerusalem"})
        check(res["ok"], "settings.update ok")
        res = await c.request("nope.nope", {})
        check(not res["ok"] and res["error"]["code"] == "unknown_method", "unknown method -> unknown_method")

        texts = ["מה יש לי מחר בבוקר?", "What's the weather?", "Remind me to call mom"]
        c.n += 1
        base = c.n
        for i, t in enumerate(texts):  # truly back-to-back: no waiting between sends
            await c.send({"type": "req", "id": f"t-{base}-{i}", "method": "message.send", "params": {
                "idempotencyKey": str(uuid.uuid4()), "clientMessageId": f"u-{i}",
                "source": "phone_text", "text": t, "lang": "he-IL"}})
        request_ids, events = [], []
        while len(request_ids) < 3 or len(events) < 2:
            f = await c.recv(5)
            if f["type"] == "res":
                print(f"   <- res {f['id']} {f['payload']}")
                request_ids.append(f["payload"]["requestId"])
            else:
                events.append(f)
        check(len(set(request_ids)) == 3, f"3 distinct requestIds: {request_ids}")

        acked = events[0]["seq"]
        await c.ack(acked)
        print(f"   -> ack seq={acked}; NOT acking seq={events[1]['seq']}; disconnecting mid-way")
        await c.close()

        print(f"   (offline for {wait:.0f}s while the service keeps working)")
        await asyncio.sleep(wait)

        # 2. reconnect with lastSeq; unacked + offline events must be resent
        print("\n== connection 2 (lastSeq=%d)" % acked)
        c = Client(s, url, key)
        res = await c.open(last_seq=acked)
        check(res["payload"]["resumeFrom"] == acked + 1, f"resumeFrom == lastSeq+1 ({res['payload']['resumeFrom']})")
        resent = []
        while True:
            try:
                resent.append(await c.next_event(1.0))
            except asyncio.TimeoutError:
                break
        seqs = [e["seq"] for e in resent]
        check(bool(resent) and resent[0]["seq"] == events[1]["seq"], f"first resent event is the unacked seq {events[1]['seq']}")
        check(seqs == sorted(seqs) and len(seqs) == len(set(seqs)) and all(s > acked for s in seqs),
              f"resent seqs ascending, unique, > lastSeq: {seqs}")
        replies = {e["payload"]["requestId"]: e for e in resent if e["event"] == "reply"}
        check(set(request_ids) <= set(replies), "a reply for each of the 3 requests arrived after reconnect")
        kinds = {("display" in e["payload"], "speech" in e["payload"]) for e in replies.values()}
        check(kinds == {(True, False), (False, True), (True, True)}, "replies cover text-only, voice-only, text+voice")
        if seqs:
            await c.ack(seqs[-1])

        # 3. audio download
        speech = next(e["payload"]["speech"] for e in replies.values() if "speech" in e["payload"])
        async with s.get(speech["audioUrl"]) as r:
            body = await r.read()
            check(r.status == 200 and body[:4] == b"RIFF" and body[8:12] == b"WAVE" and speech["format"] == "wav",
                  f"audio GET {speech['audioUrl']} -> {r.status}, {len(body)} bytes WAV")

        # 4. failure, cancel, idempotency
        print("\n== failure / cancel / idempotency")
        res = await c.request("message.send", {"idempotencyKey": str(uuid.uuid4()), "text": "please fail"})
        fail_id = res["payload"]["requestId"]
        key_ = str(uuid.uuid4())
        res = await c.request("message.send", {"idempotencyKey": key_, "text": "cancel me"})
        cancel_id = res["payload"]["requestId"]
        dup = await c.request("message.send", {"idempotencyKey": key_, "text": "cancel me"})
        check(dup["payload"]["requestId"] == cancel_id, "same idempotencyKey -> same requestId")
        res = await c.request("message.cancel", {"requestId": cancel_id})
        check(res["ok"], "message.cancel ok")

        # 5. meeting recording upload
        print("\n== recording")
        rec_id = f"rec-{uuid.uuid4().hex[:6]}"
        res = await c.request("recording.uploadUrl", {
            "idempotencyKey": str(uuid.uuid4()), "kind": "meeting", "fileName": "meeting_part001.m4a",
            "contentType": "audio/mp4", "sizeBytes": 2048, "recordingId": rec_id, "part": 1,
            "lastPart": True, "title": "Design review"})
        up = res["payload"]
        check(res["ok"] and up["method"] == "PUT", f"uploadUrl: {up['uploadUrl']}")
        async with s.put(up["uploadUrl"], data=os.urandom(2048), headers=up["headers"]) as r:
            check(r.status == 200, f"PUT upload -> {r.status}")
        await c.send({"type": "event", "event": "recording.uploaded",
                      "payload": {"recordingId": rec_id, "part": 1, "lastPart": True}})
        res = await c.request("recording.confirm", {"recordingId": rec_id, "part": 1})
        check(res["ok"], "recording.confirm ok")

        # Collect events for a full delay window (cancelled request must stay silent the whole time).
        got = {}
        loop = asyncio.get_running_loop()
        deadline = loop.time() + wait
        while loop.time() < deadline:
            try:
                ev = await c.next_event(deadline - loop.time())
            except asyncio.TimeoutError:
                break
            await c.ack(ev["seq"])
            got.setdefault(ev["payload"].get("requestId"), []).append(ev["event"])
        check("request.failed" in got.get(fail_id, []), "text with 'fail' -> request.failed")
        check("reply" not in got.get(cancel_id, []), "cancelled request sent no reply")
        check("reply" in got.get(rec_id, []), "meeting lastPart -> reply with requestId=recordingId")
        await c.close()

        # 6. everything acked -> reconnecting resends nothing
        print("\n== connection 3")
        c = Client(s, url, key)
        res = await c.open(last_seq=0)
        leftovers = []
        while True:
            try:
                leftovers.append(await c.next_event(1.0))
            except asyncio.TimeoutError:
                break
        check(not leftovers, f"after acking everything the queue is empty ({len(leftovers)} resent)")
        await c.close()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--url", default="ws://127.0.0.1:8787/openmemo/v1")
    ap.add_argument("--key", default=os.environ.get("MOCK_API_KEY", "dev-key"))
    ap.add_argument("--max-delay", type=float, default=float(os.environ.get("MOCK_MAX_DELAY", "40")),
                    help="server's MOCK_MAX_DELAY, used to size the offline wait")
    ap.add_argument("--spawn", action="store_true", help="start server.py with short delays for the test")
    args = ap.parse_args()

    proc = None
    if args.spawn:
        env = dict(os.environ, MOCK_MIN_DELAY="1", MOCK_MAX_DELAY="3", MOCK_PROACTIVE_SECONDS="3600",
                   MOCK_API_KEY=args.key, MOCK_PORT=str(urlparse(args.url).port or 8787))
        args.max_delay = 3
        proc = subprocess.Popen([sys.executable, str(HERE / "server.py")], env=env)
        time.sleep(1.5)
    try:
        asyncio.run(run(args.url, args.key, args.max_delay))
    except Exception as e:
        failures.append(f"exception: {e!r}")
        print(f"[FAIL] exception: {e!r}")
    finally:
        if proc:
            proc.terminate()
            proc.wait()
    print(f"\n{'ALL CHECKS PASSED' if not failures else f'{len(failures)} FAILED: {failures}'}")
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
