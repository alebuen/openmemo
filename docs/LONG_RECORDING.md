# MemoMind One: "Memo Memory" / long recording, as the official app runs it

> **Verified on the glasses (2026-11-29), and used by OpenMemo's Memo Memory:** the audio channel is
> RFCOMM `0x2024`; it must be open before `0x01/0x7B [1]` + `0x01/0x32 [1]`; `0x01/0x3C` reports the real
> recording state; packets use the legacy 49-byte frame layout (no compact request needed); the audio is
> 16 kHz mono Opus (TOC `0xB8`) that decodes cleanly; it arrives in batches with the rest right after
> `0x32 [0]`; and the glasses record only while worn (`0x01/0x2D`). Still open: the offline channel
> (`0x2026`) for audio recorded while the phone is away.

Static analysis of the official app (`com.memomind.ai.aphrodite`, Flutter AOT `libapp.so`, blutter
pool `pp.txt`). Addresses are VAs in `libapp.so` (VA == file offset); `pp+0x…` are object-pool
offsets. Helper scripts live in `/tmp/mmdis/` (`dis.py`, `fnstr.py`, `refs.py`, `callers.py`,
`subs.py`, plus `fnrange.py`, added during this pass).

Confidence labels:
- **CONFIRMED**: read directly off the code path (builder, subscriber, or parser).
- **INFERRED**: deduced from neighbouring code, log strings, or naming. Verify on the glasses.

Frame and TLV encoding are the same as in [PROTOCOL.md](PROTOCOL.md) (TLV type codes: 1 Bytes,
2 String, 5 JSON, 8 Int8, …). In the Dart enum `hSa`, `@12f3671` is `BT_TLV_TYPE_INT8` (wire 8),
`@12f3691` is `BT_TLV_TYPE_STRING` (wire 2), and `@12f3651` is `BT_TLV_TYPE_JSON` (wire 5).

## 1. Architecture in one paragraph

The control plane runs on the normal SPP TLV channel (svc 0x01). **Audio does not travel on that
channel.** The official app opens a second Bluetooth "record" transport (`RecordBlueManager`,
protocol `wq_record_v2`). Over it the glasses stream 40-byte Opus frames live while the phone is
connected. Command byte `0x91` carries long-recording audio. The phone wraps the frames into an
Ogg Opus file ("Aphrodite Long Recording") and cuts it into segments. While the phone is away, the
glasses cache raw Opus. A third transport (`OfflineRecordBlueManager`, protocol
`wq_offline_record`) later downloads that cache as files, which become the same Ogg segments.

## 2. Bluetooth transports

| Role | Dart config class | iAP2 protocol (iOS) | Classic SPP UUID (uppercase in code) | Other UUIDs (lowercase, probably BLE) | Evidence | Confidence |
|---|---|---|---|---|---|---|
| Main control (TLV, svc/cmd) | `KSa` | `ql.iap2.protocol02` | `00001101-0000-1000-8000-00805F9B34FB`, also `00007033-…5F9B34FB` (legacy fallback socket) | `00002022-…`, `00002021-…`, `fb349b5f-8000-0080-0010-00002020…` | pp+0x45108..0x45130, getters 0x138a284..0x138a4cc | CONFIRMED (strings), INFERRED (roles) |
| Live record audio (`RecordBlueManager`, class `DWD.ZSa` / `EWD.aTa`) | `gTa` | `ql.iap2.protocol01` | `00002024-0000-1000-8000-00805F9B34FB` | – | pp+0x4c058/0x4c060, getter 0x1986c84; streams created in 0x1986738 / 0xbc94e4 | INFERRED-high |
| Offline file download (`OfflineRecordBlueManager`, class `CWD.XSa`) | `hTa` | `ql.iap2.protocol03` | `00002026-0000-1000-8000-00805F9B34FB` | `00002025-…`, `00002020-…` | pp+0x289d8..0x289f0, getters 0x1278da8..0x1278f28; class builds `DeviceOfflineAudioCachedStream` / `DeviceOfflineRawOpusCachedStream` (0x1278fb0) | INFERRED-high |
| OTA | – | – | `00002002-…`, `00002001-…`, `00007034-…` | – | pp+0x852f8..0x85308 | INFERRED |

Log strings that tie these together: "Recording SPP socket does not match the main device",
"Main SPP connection changed during recording", "Dispose offline SPP", "prepare offline SPP file
failed", "OfflineRecordBlueManager realSendAckTracked".

## 3. Sequence

```
Phone (official app)                          Glasses
 |                                              |
 |== SPP 00001101 (control, TLV) ===============|
 |== SPP 00002024 (record, wq_record_v2) =======|   opened by RecordBlueManager.initRecorder
 |-- compact-protocol request (record chan) --->|   "RecordBlueManager compact protocol request sent"
 |<-- protocol ack / mode ----------------------|   "[wq_record_v2] protocol ack mode=" (or inferred from audio)
 |                                              |
 |-- 01/7B [Int8 1]  LongRecordingHeartbeat --->|   enable heartbeat notification
 |-- 01/3B [JSON preset]  (optional) ---------->|   long-recording preset time
 |                                              |
 |   ---- turning Memo Memory ON ----           |
 | (a) from the app:                            |
 |-- 01/32 [Int8 1]  setLongRecordingEnabled -->|   then the app re-reads device settings to verify
 | (b) from the glasses (menu/shortcut):        |
 |<-- 01/44 [Int 0|1]  memo memory target ------|
 |-- 01/32 ... (app performs the switch) ------>|
 |-- 01/45 [Int8 0=ok | 1=fail] --------------->|
 |                                              |
 |<-- 01/3C [Int8 1]  long-recording actual ----|   phone: "Start long recording ... actual status is enabled"
 |                                              |
 |<== record chan: 0x52 0x91 … N×40 B Opus =====|   repeated; phone writes Ogg Opus, VAD, segments
 |                                              |
 |   ---- phone disconnected: glasses cache raw Opus ----
 |== SPP 00002026 (offline, wq_offline_record) =|   "initOfflineDownloader" → "offline file ready type=…
 |<== cached file(s): startTs/endTs/size =======|    startTs endTs durationSec fileSize receivedSize completed"
 |-- consume/ack processed file --------------->|   "offline source already processed; consume device file"
 |                                              |
 |   ---- turning OFF ----                      |
 |-- 01/32 [Int8 0]  or  <-- 01/44 [0] + 01/45 -|
 |<-- 01/3C [Int8 0] ---------------------------|   phone closes Ogg (closeReason=stop), flushes segment
```

## 4. Command table (control channel, svc 0x01)

| Cmd | Dir | TLV layout | Meaning | Evidence | Confidence |
|---|---|---|---|---|---|
| `0x32` (50) | phone→glasses | `Int8` (arg value; 1 = on, 0 = off) | **Set long recording (Memo Memory) enabled.** Builder sits next to `setLongRecordingEnabled` and is called by the AiSetting long-recording path. After sending, the app re-reads the device setting to verify: "[AiSetting] Long recording verified on device", "… mismatch detected", rollback. | builder 0x12c71f8 (type `hSa@12f3671` INT8); caller 0x1efa418 also calls `setLongRecordingEnabled` 0x12c6fd0 (string pp+0x2a320); verify logic 0x1efa5a8 | builder/type CONFIRMED, meaning INFERRED-high |
| `0x3B` (59) | phone→glasses | **`JSON`** (`jsonEncode(value)`), not Int8 | Long-recording **preset time** (`setLongRecordingPresetTime`). The JSON value is a field of the setting object, probably minutes as a JSON number. | builder 0x12a4678 (`hSa@12f3651` JSON, `jsonEncode` 0x1cc168c); caller 0x1ee3cfc ("Skip stale long-recording preset before device send", "Long-recording preset send failed") | type CONFIRMED, value shape INFERRED |
| `0x3C` (60) | glasses→phone | `Int8` status (0/1) | **Long-recording actual status.** The handler sits in `LongRecordingService` (`aIE.Had`). Status 1 starts the online Ogg recorder ("Start long recording after online init because actual status is enabled"), and status 0 stops it. If no event arrives after connecting, the app reconciles from the device settings ("Reconcile long recording start because actual status event is missing", "… device setting is disabled … longRecordMode="). | subscribe 0x1a5704c → `subscribe(1,0x3C)` at 0x1a57090; payload mapped by int extractor `NRa` 0xbbe304; handler closures 0x1a570d4 / 0x1a571e0 / 0x1a59f64 ("Previous long recording status handling failed") | CONFIRMED (subscription and owner), values INFERRED |
| `0x44` (68) | glasses→phone | `Int` (0 or 1) | **Memo-memory target status**: the user asked from the glasses to switch Memo Memory off (0) or on (1). Values other than 0 or 1 are logged as "Invalid memo memory target status" and answered with failure. | `subscribe(1,0x44)` at 0x133356c (fn 0x1333528, owner `TBD.kV` 0x133a594); handler 0x1f2665c (`cbz` → 0, `cmp #1`, else invalid) | CONFIRMED |
| `0x45` (69) | phone→glasses | `Int8` result | Reply to `0x44`: **0 = switch succeeded, 1 = failed/rejected** (invalid value, null container, switch returned false "Memo memory switch rejected", or an exception). | builder 0x133a870 (Int8 of arg); sender 0x1f26b28 ("Sent memo memory target status result: "); result codes at 0x1f26978 (`mov x0,#0`), 0x1f269b8 / 0x1f26a38 / 0x1f26768 / 0x1f26868 (`#1`) | CONFIRMED |
| `0x7B` (123) | phone→glasses | `Int8` constant `1` | "**LongRecordingHeartbeat enable notification**" (PROTOCOL.md also lists 0x7B as the heartbeat). | builder 0xf69e6c (list `[1]` → Uint8List → gSa type 8); caller 0x1dfc8dc (pp+0x350b0/0x350b8) | CONFIRMED |
| `0x2D` (45) | glasses→phone | `Int8` wearing (0/1) + `Bytes(10/16)` | **Glass wear state**, not long recording. The official handler reads only the Int8 ("[morning_memo][deviceState] event=wear wearing=… previousWearing=… wakeEvent=… wearDetection=…"). The Bytes field is ignored there; it is probably raw proximity/IMU data. Example from the live log, `E3 09 D0 01 50 00 A7 0B 00 00`, reads as uint16-LE values 2531, 464, 80, 2983, 0. | `subscribe(1,0x2D)` at 0xf618d8 (fn 0xf61898, `mov x3,#0x2d`), handler 0xf618f0, int extractor 0xbbe3ac | CONFIRMED (wear state); Bytes layout INFERRED |
| `0x88` (136) | phone→glasses | none (empty TLV list) | **getPlatform query**, not a recording toggle. | builder 0xe7516c (empty `List<gSa>`); caller 0x1dd4fcc (strings "Ltf", "timeout", "getPlatform failed.") | CONFIRMED (no payload), meaning INFERRED-high |

Other `svc 0x01` subscriptions seen in the same scan (not recording-related as far as checked):
0x12, 0x13, 0x14, 0x19, 0x1D, 0x21, 0x28, 0x2C, 0x30, 0x34 (shortcut), 0x36, 0x3E, 0x49, 0x94
(full list: `/tmp/mmdis/subs_bb807c.txt`).

## 5. Audio transfer: live record channel (`wq_record_v2`)

Parser: 0x1981990 (packet validator) and 0x19a62fc (frame splitter). Dispatcher: closure 0xbcb3cc
("Record Received frame(").

Packet layout (CONFIRMED unless marked):

| Offset | Size | Field |
|---|---|---|
| 0 | 1 | magic `0x52` (the code compares the Smi-tagged value `0xA4`, which is 0x52 untagged) |
| 1 | 1 | **cmd**: `0x90` KWS/wake-word audio, `0x91` **long recording**, `0x92` "short" (normal recorder / AI voice), `0x93` phone call |
| 2..3 | 2 | unknown (probably length or sequence; INFERRED) |
| 4..11 | 8 | header bytes turned into an int by `0xbbe3ac` (sequence or timestamp; INFERRED) |
| 6 | 1 | **frameCnt**, 0..8 ("frameCnt out of range … (max 8)"). This byte sits inside the 4..11 range. |
| 12.. | frameCnt × 49 (legacy) **or** frameCnt × 40 (compact) | audio frames |

- The packet length must equal `12 + 49·frameCnt` (legacy) or `12 + 40·frameCnt` (compact).
  Otherwise the code logs "package length mismatch … expectedLegacy … expectedCompact".
- Legacy frames are 49 bytes: a 9-byte per-frame prefix, then 40 bytes of Opus. Compact frames
  are 40 bytes of Opus (0x19a636c compares the frame length against 49, payload offset 9 or 0, and
  slices with `+0x28`).
- The phone asks for compact mode with a request on the record channel (static payload
  `fTa.nKl`, send 0x20d48a4, "RecordBlueManager compact protocol request sent"). It also accepts
  "protocol mode inferred from audio". The request bytes were not decoded.
- Routing (0xbcb3cc): `0x91` → `DeviceAudioCachedStreamLong` (tag "long") → `LongRecordingService`
  online Ogg writer (`tIE.mbd`, "accept frame", 0x1a57f74). `0x92` → `DeviceAudioCachedStream`
  ("short"). `0x90` → `DeviceKwsAudioCachedStream`. `0x93` → `PhoneCallAudioCachedStream`
  ("phone-call").

### Audio format
- **Codec: Opus, one 40-byte packet per frame.** CONFIRMED: the frame size comes from the
  parser; the Opus usage from "Skip malformed raw Opus frame.", "offline raw Opus pipeline",
  `opus_decode*` FFI, and the Ogg writer.
- The likely sample rate is 16 kHz mono with 20 ms frames (40 B at 16 kbit/s CBR), and the 0xbcc8c0
  init area contains constants 200 / 4000 / 1000 next to "Opus initialization failed". The rate
  and channels were not read off `opus_decoder_create` (INFERRED). Check them from the TOC byte of
  a live frame.
- The app stores the audio as **Ogg Opus**: OpusHead plus OpusTags (vendor "Aphrodite Long
  Recording"), one Opus packet per Ogg segment (0x1a58454..0x1a58bd4). `LongRecordingAudioFormat`
  has a single value, `ogg` (`qbd@12e4611`). CONFIRMED.
- "Convert long recording segment to PCM failed" belongs to the offline-ASR demo: Ogg Opus is
  decoded to `.pcm` for sherpa-onnx. The **IMA-ADPCM** code (`ima_adpcm`, `adpcm_bytes`,
  `chunk_index`/`total_chunks`, checksum) belongs to **`GlassWakewordAudio`** (wake-word clips),
  **not** to long recording.

## 6. Audio transfer: offline cache (`wq_offline_record`)

- Separate transport class `CWD.XSa` (SPP `00002026-…`, INFERRED) with streams
  `DeviceOfflineAudioCachedStream` and `DeviceOfflineRawOpusCachedStream` (0x1278fb0).
- Packet checks (0x19a5de0, 0x19813d0): "invalid body layout in toDataPackage: frameCnt=",
  "invalid frame layout: frameDataLength=", "package length mismatch: expected/actual",
  "package frame mismatch: frameCnt/bodyLen". This is the same frame-batch idea as
  `wq_record_v2`; the exact header was not decoded.
- Flow, from strings in `LongRecordingOfflineService` (`oIE.dbd`, 0x1a5a6b8..0x1a5b6ac, pool
  pp+0xa2100..0xa2270):
  1. "initOfflineDownloader" (retries every 5 s: "Init … service failed, retry after 5 seconds").
  2. The device announces a file: "offline file ready type=… startTs = … endTs = … durationSec=…
     fileSize=… receivedSize=… completed=".
  3. Raw Opus frames go to an Ogg writer (`.active-offline-…`), with "offline raw Opus frame
     write failed" on errors.
  4. When done, the app tells the glasses to delete the file: "offline source already processed;
     consume device file", "processed file consume interrupted status=".
  5. Errors: "offline raw Opus download failed after transfer status=", "offline downloader
     error msg=".
- The command ids for list, request, and consume on this channel were **not** recovered.

## 7. After the segments arrive (brief; OpenMemo replaces this)

- Segments close on: `stop`, `interrupted`, `vadFailure`, `dateChanged`, `fileTooLarge`,
  `mediaDuration`, `wallClockDuration`, or `silence` (`LongRecordingCloseReason`, `sbd`).
- VAD state per segment: `filtered`, `failOpen`, or `disabled`. A closed-output journal with
  manifest recovery stores `sourceSegmentId`, `audioFormat`, `startUtc`, `endUtc`,
  `mediaDurationMs`, `closeReason`, and `vadState`.
- `LongRecordingSegmentUploadTask(file, isOnline, audioFormat, createTimeMs, finishTimeMs,
  boundarySpanMs, segmentIndex, owner)` uploads each segment to `jwt/memo/recording/submit` (cloud
  ASR and summary), with retries and rate limiting.
- `LongRecordingOfflineService` / offline-ASR demo: converts Ogg to PCM and runs local sherpa-onnx
  ASR (feature flag `long_recording_offline_asr_demo_enabled`).

## 8. Membership gate

- No code shows the glasses checking membership. The **phone** decides, then (a) sends `0x32`
  and (b) answers `0x44` with `0x45`.
- `MemoDisable` service (0x141c0ec..0x141c7c8): "[MemoDisable] Check Memo state:
  memoAvailable=". When Memo is unavailable it "closing Memo memory" (sends the disable),
  "close request rejected", "closed auto meeting", and "requested head-move shortcut
  replacement". `longRecordMembershipGuardProvider` guards the enable path.
- **What OpenMemo must answer:** reply to `01/44 [v]` with `01/45 [Int8 0]` after applying the
  switch (send `01/32 [Int8 v]`). Replying `1` reports failure, and the glasses probably revert.
  Keep the record channel open and consume `0x91` frames whenever `01/3C` reports 1.

## 9. Unknown / to verify on the glasses

| # | Item | Live test that settles it |
|---|---|---|
| 1 | `0x32` really toggles long recording (and Int8 0/1 is the right encoding) | Send `01/32 [Int8 1]`; expect ACK plus `01/3C [Int8 1]`, then `01/32 [Int8 0]` → `01/3C [Int8 0]`. Also query `01/06` before and after for `long_record` in its STRING-wrapped status JSON. |
| 2 | What the physical button does | With OpenMemo logging, press the button with the glasses on your head, without taking them off. If only `0x3C` arrives, the button toggles recording; `0x2D` comes from the wear sensor. |
| 3 | `0x2D` Bytes layout | Log `0x2D` while slowly putting the glasses on and taking them off; see which uint16 values track proximity. Not needed for recording. |
| 4 | Record channel UUID `00002024` | Open RFCOMM to `00002024-0000-1000-8000-00805F9B34FB` (official app closed) and hex-dump RX while `0x3C`=1. Expect packets starting `52 91`. If nothing arrives, try `00007033`. |
| 5 | Header bytes 2..11 and frameCnt position | From several `52 91` packets, check that byte 6 equals (len−12)/40 or /49, and see which bytes increase (sequence, timestamp). |
| 6 | Compact versus legacy mode, and the compact request bytes | Count frame bytes: is (len−12) a multiple of 40 or 49? If 49, capture what the official app sends after connecting on 00002024 (btsnoop HCI log) to get the compact request. |
| 7 | Opus parameters | Decode the first frame's TOC byte (config, stereo bit, frame count) and run frames through libopus at 16 kHz mono; confirm with btsnoop of the official app if it sounds wrong. |
| 8 | Whether audio flows without `0x7B [1]` | Connect, open 00002024, enable recording without sending `01/7B [Int8 1]`, then send it and compare. |
| 9 | `0x3B` JSON shape | btsnoop the official app while changing the preset; expect the body `05 00 00 0n "<number>"`. |
| 10 | Offline download protocol (00002026) | Record while the phone has Bluetooth off, reconnect, open RFCOMM 00002026 and dump. A btsnoop of the official app syncing gives the request/consume commands. |
| 11 | What the glasses do on `0x45 [1]` | Send `01/45 [Int8 1]` after a glasses-initiated `0x44 [1]` and see whether `0x3C` stays 0 or the UI shows an error. |
