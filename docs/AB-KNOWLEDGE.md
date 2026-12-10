# What is known about MemoMind One, and how (2026-12-09)

Sources, strongest first:
1. Manufacturer's public protocol: github.com/memomind-open/plugin-open-platform (GlassSDK/docs). Cloned at /home/claude/re/pop.
2. Alejandro's own packet logs from his glasses (OpenMemo, Settings → Advanced), firmware 1.0.4.x, Galaxy A55.
3. OpenMemo upstream reverse engineering (docs/PROTOCOL.md etc.). Unverified unless listed under 2.
4. Strings of the official app 1.3.85 (Flutter; logic not readable) and its diagnostic logcat.
5. Other people's code: bparish0619-cyber/plugin-open-platform (AndroidClient), Fraydon-gpt/glasses-app: both talk SPP 00007033 / 00001101 with the GM frame format; neither covers buttons, the dashboard card, recording or calls.

## Documented by the manufacturer
- Transport: classic SPP, commands on 00007033 (fallback 00001101), recording on 00002024. Frame ceiling 512 bytes. Heartbeat 0x01/0x01. Info 0x01/0x02, status 0x01/0x06.
- Text: translation view 0x03 (0x01 start, 0x03 provisional, 0x04 final [translation, source], 0x02 stop); teleprompter 0x04 with start array [width,height,cachePages,mode,fontSize,lineWidth,scene]; glasses→app page request 0x04/0x03 (1 previous, 2 next).
- Notifications: 0x05/0x01 INT8 style (1 detailed, 2 compact) + JSON {id,a,type (0 App, 1 simulated, 2 schedule),ts (local seconds),c,ti,pkg_name}; 0x05/0x03 switch 0/1; 0x05/0x04 speed.
- Meeting recording: 0x01/0x2F (noise mode, pickup mode) then raw "52 .." control on the recording link; Opus mono 16 kHz, 40-byte packets.
- Navigation command ids (0x06), not the payloads.

## Seen on Alejandro's glasses (packet logs)
- Long press: RX 0x0C/0x20 once per press; then 0x0C/0x2A [0], 0x0C/0x22 [0].
- Dashboard: clicks send 0x02/0x0C [card]: 9 to-do, 10 calendar, 4 stocks, 2 notifications. Display on/off: 0x01/0x21 [1/0, timestamp]. 0x01/0x12 [4] / [6] follow the display state.
- "Hi Memo": 0x0E/0x0A [1] (one log).
- Gemini mirror: the accessibility service finds the button "Microphone" (id ending in "assist…"), and reads Gemini's answer text; Gemini does not expose what it heard. Gemini has its own "Close" button.
- Teleprompter text as OpenMemo sends it does display (start array differs from the documentation but works on this firmware).

## Not documented and not yet verified on his glasses
- Whether a type 0 notification stays in the Notifications card (0.6.5 tests this). The official app has a glasses-side "auto clear" time (status key noti_auto_clear_min) and a dashboard notification switch; their commands are unknown.
- What a click sends while our text page is up (documentation says 0x04/0x03).
- All-day recording (Memo Memory), call recording, whether the far side of a call is captured, wear on/off event, stored recordings: only OpenMemo's reverse engineering.
- A plugin inside the official app cannot do the job: no access to other apps, notifications, wake word or calls, and buttons only while it is in the foreground.
