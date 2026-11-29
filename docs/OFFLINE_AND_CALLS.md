# MemoMind One: offline recording cache and phone-call audio

> **Verified on the glasses (2026-11-29), used by OpenMemo's `StoredRecordingsDownloader`:** with RFCOMM
> `0x2026` open, the glasses announce a stored file every ~6 s with `0E/30` [Int8 type (2 = Memo Memory),
> Timestamp start, Timestamp end (Unix seconds, BE), Int32 size, Int32 offset, Int8 13]. `0E/31 [Int8 1, Int8 1]`
> starts the transfer (2.9 MB in ~2 min). `0E/32 [0]` ends it, and the glasses then announce the **next** file
> and never the downloaded one again: a completed download frees their space. Packet layout correction:
> `52 32`, u16 **BE** body length, 2 unknown bytes, frame count at **byte 6**, u32 BE Unix seconds at bytes
> 7..10, 1 unknown byte, then frames of `[u16 **little-endian** length][Opus]` (40 B, TOC `0xB8`). The audio
> decodes cleanly (23 min from a 29 min window: silence is dropped).


Static analysis of the official app (`com.memomind.ai.aphrodite`, Flutter, `libapp.so`, VA == file
offset). Nothing here was sent to the glasses. **CONFIRMED** = read directly from code (constants,
compares, builder bytes). **INFERRED** = deduced from names, log strings or data flow; each one has
a live test in section 5.

Frame and TLV encoding are the ones in [PROTOCOL.md](PROTOCOL.md) (FA frame, `[type][len u24 BE][value]`
TLV, `Int8` = type `0x08`). The live record channel (`0x2024`) is described in
[LONG_RECORDING.md](LONG_RECORDING.md) section 5.

Short version:

- The offline cache is a **service `0x0E` (14)** feature on the **main control channel (0x1101)**.
  The glasses announce a cached file with `0E/30`. The phone starts the transfer with `0E/31 [Int8 1, Int8 1]`.
  The bytes arrive on **RFCOMM `0x2026`** in packets that start `0x52 0x32`. The glasses report the end
  with `0E/32 [status]`, where `0` = OK.
- **No delete command exists.** The official app "consumes" a file it already has by downloading it
  again and throwing the bytes away. So the glasses free the file once a transfer completes
  (INFERRED-high, from the consume path).
- Phone-call audio is also service `0x0E`. The glasses send `0E/0C [1]` when a call starts. The phone
  sends `0E/13` (empty body) when it starts call ASR. Audio arrives on `0x2024` as stream type `0x93`,
  in the same packets and the same Opus frames as `0x91`. The phone stops with `0E/0D [Int8 0]`.

---

## 1. Transport (A.1)

| Item | Value | Evidence | Status |
|---|---|---|---|
| Offline channel UUID | `00002026-0000-1000-8000-00805F9B34FB` (classic SPP/RFCOMM, uppercase string like the other SPP UUIDs) | config class `hTa`, getter `0x1278e98`; the same class has `ql.iap2.protocol03` (iOS, `0x1278da8`) and lower-case `00002025-…`/`00002020-…` (`0x1278ee0`, `0x1278f28`, probably BLE, unused on Android) | string CONFIRMED, use for RFCOMM INFERRED-high |
| Manager class | `CWD.XSa` (singleton `XSa.Vof`, pp+0x24138), protocol enum `PSa.wq_offline_record` (=3, pp+0x241a0), log tag `[Speech] [OfflineRecordManager]` | `0x1278fb0` builds `DeviceOfflineAudioCachedStream` / `DeviceOfflineRawOpusCachedStream` | CONFIRMED |
| Downloader class | `BWD.WSa`, log tag `[Speech] [OfflineDownloader] [` (`0x12789fc`) | states enum `VSa`: initial=0, ready=1, start=2, pause=3, dispose=4 (pp+0x24108..0x274c8) | CONFIRMED |
| Opened when | `LongRecordingOfflineService` (`oIE.dbd`) init → "initOfflineDownloader" → XSa connect. It retries every 5 s ("Init … service failed, retry after 5 seconds"). It is torn down by "disconnect offline service" / "Dispose offline SPP". It runs next to the online service (`tIE.mbd`, which owns `0x2024`), and both are started by `aIE.Had` (LongRecordingService). | pp+0xa1fb0..0xa22d0 | INFERRED-high: **all three sockets (0x1101, 0x2024, 0x2026) are open at the same time** |
| Direction of data | glasses → phone only. The phone never writes to `0x2026`. All phone→glasses control goes through svc `0x0E` on `0x1101`. Before each start, the phone clears the 0x2026 RX buffer (`XSa` `0x1277598` → `0x127761c` "[wq_offline_record] !! reset rx buffer: reason=start download fileType=…"). | `0x1ec845c` | INFERRED-high (no write path to XSa found) |
| "OfflineRecordBlueManager realSendAckTracked" | **Not** an offline-channel ack. The string is a copy-paste log prefix in the generic SPP writer `eWD.tSa` (`0x1d9b220`, `0x1d9d54c`, `0x217a6e4`), which is also used for the main channel. | refs to pp+0x36cc8 | CONFIRMED |

RX buffering on `0x2026` (`0x19840f8`): bytes are kept until a full packet parses. A buffer older
than 2000 ms is dropped ("drop stale rx buffer"), and it is cleared above 65536 bytes ("rx buffer
overflow"). On a bad header the parser resyncs by scanning for the next `0x52 0x32`
("resync: drop N"). Several packets in one read are allowed ("sticky packets").

## 2. Sequence (A.2, A.3)

```
Phone (official app)                                            Glasses
 |== SPP 0x1101 main TLV =========================================|
 |== RFCOMM 0x2024 live audio (wq_record_v2) =====================|
 |== RFCOMM 0x2026 offline (wq_offline_record) ===================|  opened by LongRecordingOfflineService init
 |                                                                 |
 |<-- 0E/30  OfflineRecordingInfo [type,startTs,endTs,fileSize,offset,(f5)]  "offline file ready type=…"
 |     phone: accept if downloader state==initial and (mode==all or type==mode) → state=ready
 |     phone: owner/SN checks; key "offline:<SN>:<startTs>:…"
 |                                                                 |
 |  (A) new file:                                                  |
 |-- 0E/31  [Int8 0x01][Int8 0x01]  "start download" ----------->|  state=start, rx buffer reset
 |<== 0x2026: 52 32 LEN LEN ?? ?? CNT SEQ SEQ SEQ SEQ ?? | CNT×(len16 + 40/49 B) ==|  repeated
 |     phone: raw Opus → Ogg ".active-offline-…", VAD, segments     |
 |<-- 0E/32  [Int  status]   0 = completed, ≠0 = failed/interrupted |
 |     phone: "offline raw Opus download failed after transfer status=" if ≠0
 |     glasses free the file (INFERRED: no explicit delete exists)  |
 |<-- 0E/30  next file (if any) ...                                 |
 |                                                                 |
 |  (B) file already imported earlier ("offline source already processed; consume device file"):
 |-- 0E/31  [Int8 0x01][Int8 0x01] ---------------------------->|  same start, frame sink = no-op
 |<== 0x2026 frames (discarded) ===================================|
 |<-- 0E/32  [status]   ≠0 → "processed file consume interrupted status="
 |                                                                 |
 |  pause (e.g. sign-out / owner change):                          |
 |-- 0E/31  [Int8 0x00]  "[pause]" ----------------------------->|  state=pause, resumable via start
 |  stop: phone just resets state to initial, no command           |
```

No phone→glasses "list files" or "storage status" request exists in svc `0x0E`: the only svc-14
builders are cmds 1, 13, 14, 16, 19, 49, and none of them is a query. The glasses push `0E/30` on
their own, probably when a cache file exists and the phone is connected (INFERRED). No glasses
storage/space/full command or string was found. The only "freeDiskSize/totalDiskSize" strings are
the phone's Android `device_info` (`0xb0b2dc`).

## 3. Packet / command table

### 3.1 Main channel (0x1101), service `0x0E`

| svc/cmd | Dir | Body (TLV fields in order) | Meaning | Evidence | Status |
|---|---|---|---|---|---|
| `0E/30` (48) | G→P | **≥ 6 fields** (fewer are ignored). f0 = **type** (1 = phone call, 2 = vad / memo memory, 3 = all; enum `USa`), f1 = **startTs**, f2 = **endTs**, f3 = **fileSize** (bytes), f4 = **offset** (resume offset; INFERRED), f5 = not read. Every value is read as an unsigned **big-endian** integer of any width (`0xbbe3ac`), so the TLV type byte doesn't matter (probably Int32/Timestamp). | "Offline file ready". Builds `RSa` = `OfflineRecordingInfo{type,startTs,endTs,fileSize,offset,receivedSize=0,isCompleted=false}`. durationSec in the log is computed. | subscribe `0x12768d4` (`subscribe(14,0x30)` on main dispatcher `CSa.Vof`), parser `0x1276960`, handler `0x1276de8` → `0x12770c8` (state→ready, "Offline recording info:"), app log `0x210d624` | field order CONFIRMED; units (s vs ms) INFERRED |
| `0E/31` (49) | P→G | `[Int8 0x01][Int8 0x01]` | **Start/resume download** of the announced file. Only sent in state ready or pause, else "Remote file is not ready:". Both bytes are constants (`hSa@12f3671` INT8 "1", and `1.toString()`). Field roles: f0 = action (1 start / 0 pause), f1 = probably "all/next" (INFERRED). | builder `0x127995c`, caller `0x1ec81b0` ("start download fileType="), send `0x12798dc` | bytes CONFIRMED |
| `0E/31` (49) | P→G | `[Int8 0x00]` | **Pause download** ("[pause] Downloader did not start:") | builder `0x14a0a20`, caller `0x1fe1dbc` | bytes CONFIRMED, meaning INFERRED-high |
| `0E/32` (50) | G→P | `[Int status]` | **Transfer finished**. Status 0 = OK; any other value = failed/interrupted. Delivered to the completion callback together with the current info. If no transfer is active, it logs "!! download error: status, info". | subscribe `0x127684c` (`subscribe(14,0x32)`, int extractor), handler `0x1276bc0`; `cbz` on status in `0x210e8f8` | CONFIRMED (0 = success); non-zero codes unknown |
| `0E/01` (1) | P→G | (Int8 field, built by `0x14a8d04`) | "[Cancel Record]": cancels the normal voice recorder. Sent when the glasses report a call via `01/30` "Phone call cmd received". | `0x1fe4328`, `0x1a73278` | CONFIRMED caller, payload not decoded |
| `0E/0C` (12) | G→P | `[Int state]` | **Phone-call record state**: 1 = glasses ask to start phone-call recording ("Phone call record start command accepted" → `_triggerPhoneCallRecordStart`), 0 = stop/call ended (`0x1a65388`). Other values: "ignored … invalid_or_interval_gate". | subscribe `0xe86394`, handler `0x143045c` | CONFIRMED |
| `0E/0D` (13) | P→G | `[Int8 0x00]` | **Stop phone-call record on device** ("Stop phone-call record on device before local stop"), with a timeout | builder `0x101e228`, caller `0x1e51518` ← `0x1e65250` | CONFIRMED |
| `0E/0E` (14) | P→G | `[String …]` | Phone-call ASR text/status to the glasses (callers in the phone-call ASR handler, e.g. "Phone call ASR error received") | builder `0x142fae8`, callers `0x142f9fc`, `0x142fbc4` | type CONFIRMED, meaning INFERRED |
| `0E/0F` (15) | G→P | JSON map `{ "phone_number": …, "contact_name": … }` | **Phone call info** (incoming/outgoing number). The app looks up the contact and syncs it back. | subscribe `0x14305e4`, handler `0x1fca3b0` | CONFIRMED keys |
| `0E/10` (16) | P→G | `[JSON …]` | Contact info / **call-memory glass summary** to the glasses ("Sync call contact info to device", "Send call memory glass summary") | builder `0x1430da4`, caller `0x1430c40` | INFERRED |
| `0E/13` (19) | P→G | *(no fields)* | Sent by `PhoneCallAudioHandler.startPhoneCallAsr` just before `_initAacFileWriter`. Probably "start call-audio streaming" | builder `0x1430298`, caller `0x1fc70f4`, sent via `0xbba2e0` | bytes CONFIRMED, meaning INFERRED |
| `0E/0A` (10), `0E/02` (2) | G→P | Int | 0x02 = "Exit collect voiceprint cmd"; 0x0A is in `_Hda` (not offline-related) | subs list | not relevant |
| `01/30` (48) | G→P | Int | "Phone call cmd received": a call started on the glasses side; the app cancels the voice recorder / voiceprint | subscribe `0xc4f508`, handler `0x1a73278` | CONFIRMED |

### 3.2 Offline data packet on RFCOMM 0x2026 (G→P)

Validator `0x19813d0`, frame walker `0x198170c`, to-TLV converter `toDataPackage` `0x19a5de0`.

| Offset | Size | Field | Status |
|---|---|---|---|
| 0 | 1 | magic `0x52` | CONFIRMED (`cmp x6,#0x52`) |
| 1 | 1 | magic/type `0x32` (fixed; unlike 0x2024, where this byte is the stream type) | CONFIRMED (`cmp x7,#0x32`) |
| 2..3 | 2 | **bodyLen**, uint16 BE = total − 12 ("ignore package length mismatch: expected: actual:") | CONFIRMED |
| 4..5 | 2 | read by `sublist(4,6)` but the value is never used (reserved/CRC?) | CONFIRMED unused |
| 6 | 1 | **frameCnt** | CONFIRMED |
| 7..10 | 4 | uint32 BE: stored in the package and passed to the app as the first body field (the 4 bytes re-encoded BE by `0x19a6228`). Probably a running byte offset or sequence number. | read CONFIRMED, meaning INFERRED |
| 11 | 1 | not read | CONFIRMED unused |
| 12.. | bodyLen | `frameCnt` × { **len** uint16 BE, `len` bytes } | CONFIRMED |

- Minimum packet length is 14. `len` must be **40 (0x28) or 49 (0x31)** and the same for every frame
  ("expected uniform per-frame data length 40 or 49"), and the frames must fill the body exactly.
- 49-byte frames: skip the 9-byte prefix and keep 40 bytes of Opus (`0x19a6028`: `cmp #0x31`, start 9,
  `+0x28`). 40-byte frames are plain Opus. That gives the same 16 kHz mono CELT 40-byte Opus
  packets as live `0x91`. `DeviceOfflineRawOpusCachedStream` feeds them to the Ogg writer
  (`.active-offline-…`, "offline raw Opus pipeline selected").
- The phone sends **no per-packet ack** on 0x2026.

Example (one legacy frame), with the INFERRED parts marked:
```
52 32 00 33 ?? ?? 01 SS SS SS SS ??  00 31  <9-byte prefix> <40 B Opus>
         └ bodyLen = 2+49 = 51
```

## 4. Phone-call audio (B)

- **Trigger**: automatic on HFP calls, started by the glasses. The glasses send `01/30` (call cmd;
  the app cancels other recording), `0E/0F` (number/contact JSON), and `0E/0C [1]` (record start).
  The app (`PhoneCallAudioScene` / `PhoneCallMemory`) then runs `startPhoneCallRecord` →
  `startPhoneCallAsr`, which sends `0E/13` (empty) and opens an AAC writer
  (`phone_call/…`, PCM → M4A, `0x1fc7890`). `0E/0C [0]` or a local stop (`0E/0D [Int8 0]`) ends it.
  The order of `0E/0C` vs `0E/13` is CONFIRMED from code paths. Whether audio flows without
  `0E/13` is unknown.
- **Transport/format**: stream type `0x93` on `0x2024`. It goes to `PhoneCallAudioCachedStream`
  (tag "phone-call"), which is the same `Caa<Uint8List>` class that `0x90/0x91/0x92` use (`0xbc94e4`).
  So it has the same `0x52` header, the same length check, and the same 40/49-byte Opus frames
  (CONFIRMED for the parser; same codec INFERRED-high). The app's audio-source enum has `phoneCall = 4`
  next to `phone, device, deviceVad, deviceKws`.
- **Both sides or wearer only**: **unknown** from the code. The app treats it as one mono stream,
  runs ASR on it (websocket `/asr/paraformer?`, `PhoneCallAsrSession`), and builds a summary of the
  call. A summary of a call only makes sense with both parties, and the glasses are the HFP endpoint
  (they have both the downlink and the mic), so a mix is likely. The live test in 5.6 settles it.
- **What the official app does with it**: the **"Call Memory"** feature. It records the call to M4A,
  streams ASR, uploads to `jwt/memo/call-memory/submit` (needs Memo enabled plus an unlimited membership:
  "Skip call memory submit: Memo disabled or membership inactive"), pulls a summary
  (`pullSummaryContentsForAllPhoneCallInfo`), and sends a "call memory glass summary" to the glasses
  (`0E/10`, gated by the setting "call memory assistant"). The calls are stored in `PhoneCallInfoDb`.
  The offline cache also has a file type **1 = phone**, so the glasses can cache call audio while
  the phone is away and send it later the same way as memo audio.

## 5. Live tests (exact bytes)

Frames use eventId `0x10..0x13`. Any free eventId works, but the checksum changes with it. Open
0x1101, 0x2024 **and 0x2026** first, and log everything that arrives on all three.

1. **Passive announce (no send).** Connect all three channels with long recording on, and wait
   about 30 s. Expect `0E/30` with ≥6 fields. Check f0 ∈ {1,2,3}, whether f1/f2 are seconds or ms, and
   that f3 = fileSize. If nothing arrives, reconnect 0x2026 *after* 0x1101 and try again (that tests
   whether the announcement is tied to the 0x2026 socket).
2. **Start download** (only after test 1 delivered an info):
   `FA 00 00 13 10 0E 31 08 00 00 01 01 08 00 00 01 01 01 70`.
   Expect a Status reply on 0E/31, then packets `52 32 …` on 0x2026. Check bodyLen = total−12, the frame
   size (40 vs 49), and that the sum of the Opus bytes ≈ fileSize. Check whether bytes 7..10 grow by
   the bytes sent (offset) or by 1 (sequence). Save every byte to disk **before** going on, because
   finishing probably deletes the file.
3. **Completion and deletion.** Expect `0E/32` with status `0` at the end. Then expect either a
   new `0E/30` for the next file or nothing. Reconnect: the same file (same startTs) must **not** be
   announced again, and the storage warning should go away after all files are pulled. If it *is*
   announced again, the delete needs something more (look again for an ack of `0E/32`).
4. **Pause/resume.** During test 2, send `FA 00 00 0E 11 0E 31 08 00 00 01 00 01 61` (pause).
   The 0x2026 data should stop. Send the start frame from test 2 again. Data should resume, and
   bytes 7..10 / `0E/30`.offset should show where.
5. **Call-audio request**: during a real call, after `0E/0C [1]` arrives, send
   `FA 00 00 09 12 0E 13 01 36` (empty `0E/13`). Watch 0x2024 for type `0x93`. Also try a second
   call *without* sending it, to learn whether `0E/13` is needed.
6. **Call content.** Decode the `0x93` Opus (same decoder as `0x91`) to WAV, and check whether the
   far-end voice is audible. Check the TOC byte (`0xB8` = 16 kHz CELT mono 20 ms).
7. **Stop call recording**: `FA 00 00 0E 13 0E 0D 08 00 00 01 00 01 3F` (`0E/0D [Int8 0]`).
   Expect the `0x93` stream to stop and/or `0E/0C [0]`.

## 6. Still unknown

- The roles of the two `0x01` bytes in `0E/31` start, and whether other values select a file type.
- `0E/30` field 5, and the units of startTs/endTs (s or ms).
- Header bytes 4..5 and 11 of the 0x2026 packet, and the exact meaning of bytes 7..10.
- `0E/32` non-zero codes.
- Whether the glasses really delete after a completed transfer (strongly implied by "consume
  device file" being a plain re-download, but not proven). There is no storage-level query.
- Phone-call audio: whether it contains both sides, and whether `0E/13` is required.
