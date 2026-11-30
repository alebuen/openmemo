# MemoMind One Bluetooth protocol (as used by OpenMemo)

A reference for developers who want to talk to the glasses. These are the commands OpenMemo
implements in [`MemoProtocol.kt`](../app/src/main/java/com/openmemo/glasses/protocol/MemoProtocol.kt)
and [`TlvCodec.kt`](../app/src/main/java/com/openmemo/glasses/protocol/TlvCodec.kt). Everything marked
**verified** was tested on real glasses. The rest matches the official app's behaviour but has not
been exercised end to end.

## Transport

- Bluetooth Classic **SPP (RFCOMM)**, UUID `00001101-0000-1000-8000-00805F9B34FB`.
- The glasses accept one SPP client at a time. **Close the official MemoMind app** or it keeps the channel.
- The glasses are also a normal Bluetooth headset (A2DP + HFP): phone audio plays in the glasses, and the
  glasses mic is available as a Bluetooth (SCO) mic.

### Frame

```
[0]        header     0xFA for the first/only chunk, then 0x01..0xEF cycling
[1..3]     length     uint24 big-endian = body bytes + 9
[4]        eventId    sequence number; the reply carries the same eventId
[5]        serviceId
[6]        commandId
[7..N-3]   body       TLV fields (max 642 bytes per chunk; larger packages are split)
[N-2..N-1] checksum   uint16 big-endian = sum of bytes [0..N-3] & 0xFFFF
```

### TLV field

```
[0]     type    1 Bytes, 2 String (UTF-8), 3 Int32, 4 Timestamp, 5 JSON, 6 Status, 7 Int16, 8 Int8
[1..3]  length  uint24 big-endian
[4..]   value
```

Most commands are acknowledged with a reply on the same service/command/eventId carrying one
`Status` TLV (`0` = OK).

## Services

| Id | Service |
|---|---|
| `0x01` | System / device settings |
| `0x02` | Dashboard (clock, calendar, to-do) |
| `0x03` | Live text (subtitle-style view, adds lines) |
| `0x04` | Teleprompter (8 rows x 36 chars, redrawn in place, fixed focus box on rows 3–5) |
| `0x05` | Notifications |
| `0x06` | Navigation |
| `0x09` | Second device |
| `0x0C` | Voice AI (native assistant UI) |

## Commands

### System (`0x01`)

| Cmd | Payload | Meaning |
|---|---|---|
| `0x01` | – | Main-channel probe (send first after connecting) **verified** |
| `0x06` | No fields → String containing JSON | Read settings. `hd_feature` is a **string** containing three Quick Menu IDs, e.g. `"[1,4,3]"`. `bat`, `brt`, `autobrt`, `pos`, `dist` and `light_ut` report battery and display state. Tested offline on stock 1.0.4.83. |
| `0x0A` | Int8 0..8 | Image height |
| `0x0B` | Int8 0..8 | Image distance, 1.0 m + 0.5 m per step |
| `0x0E` | Int8 1..10 | Screen brightness |
| `0x0F` | Int8 0/1 | Auto brightness |
| `0x10` | Int8 0/1 | Wear detection |
| `0x2D` | Int8 0/1 + Bytes (glasses → phone) | Glasses put on (1) / taken off (0) |
| `0x32` | Int8 0/1 | Long recording ("Memo Memory") on/off **verified**; open the audio channel first |
| `0x3C` | Int8 0/1 (glasses → phone) | Long recording actually running **verified** |
| `0x44` / `0x45` | Int (glasses → phone) / Int8 | Memo Memory switched on the glasses / reply 0 = done |
| `0x11` | JSON meta + Bytes per glyph | Upload 1-bpp font glyphs (how OpenMemo adds Hebrew) **verified** |
| `0x16` | Int8 5..20 | Seconds the screen stays on |
| `0x28` | – | Usage reporting, **not** device settings |
| `0x33` | Int8 0/1 | Wake on head-up |
| `0x34` | Int (glasses → phone) | A shortcuts-panel slot was picked; value = shortcut id |
| `0x37` | JSON `[left,middle,right]` | Shortcuts panel slots (shortcut ids) **verified (ACK)** |
| `0x65` / `0x66` | – / chunks | Request a screenshot of the lens framebuffer / LZ4 banded reply **verified** |
| `0x7B` | – / Int8 1 | Heartbeat; with Int8 1 enables the long-recording heartbeat **ACK verified** |

Shortcut ids: 0 Ask AI, 1 Recorder, 2 Teleprompter, 3 Translate, 4 Play/pause, 5 Previous, 6 Next,
7 Volume up, 8 Volume down, 9 Mute, 12 Brightness up, 13 Brightness down, 20 Pomodoro.

### Dashboard (`0x02`)

| Cmd | Payload | Meaning |
|---|---|---|
| `0x01` / `0x02` | Int8 | Clock preset. Both reach the stock style writer on 1.0.4.83. `0x02` is not timestamp sync. |
| `0x07` | Int8 wake card + JSON `[]` + JSON ordered IDs | Replace visible cards and select one independently of position. The firmware stores the order and selection separately. Tested offline against the stock handlers and launcher with simulated storage, not a physical reboot. |
| `0x08` | Int8 slot + JSON `[{"id","ti","ts","c"}]` | Calendar events (≤ 15); slot 2 + `[]` clears notifications **verified** |
| `0x08` | Int8 `6` + JSON `[{"c","id","src","t"}]` + Int8 `1` | News card: headline, positive id, source, time; the official app sends ≤ 3 **ACK verified** |

The editor offers Notifications (2), Calendar (10), Stocks (4), News (6), Idea Notes (8), Media/lyrics (12) and To-Do (9). Example: `10`, `[]`, `[6,10,4,2]` selects Calendar with News first. OpenMemo keeps a phone draft because `01/06` does **not** report the dashboard list. It never sends this draft on reconnect. A dashboard ACK confirms receipt only. Quick Menu readback confirms the three reported IDs, not that every ID resolves to a native action.

The Android unit tests share a packet and stock status fixture with an optional offline check. With the local 1.0.4.83 inspection folder and its `music-profile` Unicorn scripts, run `python tools/verify-native-settings.py /path/to/inspection-1.0.4.83` from the project root. This runs the packet through the original settings handlers and compares the launcher's restored order and selection. It does not use a Bluetooth radio.

### Live text (`0x03`)

`0x01` open (header string) · `0x04` add lines · `0x02` close · `0x13` JSON `{brt,pos,dist}` display settings.
Every `0x04` adds lines under the previous ones, so it suits subtitles, not pages.

### Teleprompter (`0x04`)

| Cmd | Payload | Meaning |
|---|---|---|
| `0x01` | JSON `[font, spacing, mode, speed, brightness, position, timer, 2]` | Open **verified** |
| `0x05` | Int8 page + JSON `["row1\nrow2\n..."]` | Show a page (replaces the screen) **verified** |
| `0x0B` / `0x0A` | – | Resume (hides "Tap to start") / pause **verified** |
| `0x02` | – | Close **verified** |

### Notifications (`0x05`)

`0x01`: Int8 action + JSON `{"id","a","type","ts","c","ti","pkg_name","nd"}`, which adds a notification **verified**.
There is **no per-notification delete**. Sending this command with only an `id` creates an empty
entry dated 1970. Clear everything with `0x02 / 0x08` (slot 2, `[]`).

### Navigation (`0x06`)

| Cmd | Payload | Meaning |
|---|---|---|
| `0x01` | JSON `[0,1,216,0,168,102,0,176,600,160,1]` (constant) | Open the navigation screen **verified** |
| `0x03` | Bytes | Overview image 600x160 |
| `0x04` | Bytes | Small image 168x102 |
| `0x06` | JSON `{"id","dtn","sch","rd","et","rc","ik","type"}` | Turn-by-turn state **verified** |
| `0x02` | – | Close |

- **Images:** 4-bit grey from the green channel, 2 pixels per byte with the first pixel in the high nibble, then a raw LZ4 block. The screen shows "Map is loading…" until both images arrive.
- **`id` (maneuver icon):** 1 straight, 2 left, 6 slight left, 15 right, 19 slight right, 28 keep left, 30 keep right, 32 U-turn, 46 arrive, 55 ferry.
- **`rc`:** the screen prints it as "Enter `rc`", so send a road name.

### Second device (`0x09`)

| Cmd | Payload | Meaning |
|---|---|---|
| `0x01` | Int8 1/0 | Allow a second connected device (audio) **ACK verified** |
| `0x02` | – | Query; reply Int8 1/0 **verified** |
| `0x03` | – | Query; reply JSON `[{"mac","n","sta","cod"}]` (name, `sta` 1 = connected) **verified** |
| `0x06` | String mac | Forget that device |

### Voice AI (`0x0C`)

`0x20` (glasses → phone): temple long-press. `0x21` open, `0x26` show prompt, `0x27` show answer, `0x28` close.

Verified on MemoMind One: a long-press opens the glasses' own view ("I'm listening, please speak.") and it keeps
their microphone, so the Bluetooth headset mic gives silence until `0x28` closes it (`0x2A [0]` follows the close).
That view ignores text sent with `0x26`/`0x27`.

## Audio channel (long recording)

A second RFCOMM socket, UUID `00002024-0000-1000-8000-00805F9B34FB`, carries the glasses' own recording
(`bluetooth/RecordChannel.kt`, details in [LONG_RECORDING.md](LONG_RECORDING.md)). **Verified on MemoMind One:**

- Open this socket **before** `0x01/0x7B [1]` and `0x01/0x32 [1]`; otherwise the glasses ACK but don't record.
- Packets: `0x52`, type (`0x91` = long recording, `0x01` = keep-alive every 10 s), 12-byte header with the
  frame count at byte 6, then up to 8 frames of 49 bytes: a 9-byte prefix (byte 4 = 40) and 40 bytes of Opus.
- Opus TOC `0xB8`: CELT, 16 kHz, mono, 20 ms frames (decodes cleanly with ffmpeg / Android).
- Audio arrives in batches, not live; the rest comes right after `0x32 [0]`. The glasses only record while worn.

## Stored recordings (service `0x0E`, channel `0x2026`)

Recordings the glasses kept in their own memory (Memo Memory while the phone was away, calls). Verified:
`0E/30` (glasses → phone, every ~6 s) announces a file [type, start, end, size, offset, ?];
`0E/31 [Int8 1, Int8 1]` starts the transfer on RFCOMM `00002026-…`; `0E/32 [0]` ends it and frees the
space. Packets: `52 32`, u16 BE body length, byte 6 frame count, bytes 7..10 Unix seconds (BE), frames of
`[u16 LE length][Opus]`. Details in [OFFLINE_AND_CALLS.md](OFFLINE_AND_CALLS.md).

## Tools

- `GlassesScreenshotManager` grabs exactly what the lens shows. In debug builds:
  `adb shell am broadcast -a com.openmemo.glasses.ACTION_SNAP_GLASSES` saves it to
  `/sdcard/Android/data/com.openmemo.glasses/files/screenshots/glasses_latest.png`.
- Logcat tag `OpenMemoProto` prints every TX/RX frame in hex.
