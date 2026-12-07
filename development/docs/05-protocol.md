# Relay: protocol

Protocol version **1**. Lives in `crates/relay-core/src/protocol.rs`. The crypto and handshake are in
[`06-security-pairing.md`](06-security-pairing.md); this file covers discovery, transport and messages.

## 1. Discovery

- The desktop advertises mDNS service **`_relay._tcp`** on port **9437** (dev profile: **9438**, as Switchboard
  uses 9427/9428). TXT records: `v=1`, `id=<host id>`, `n=<display name>`, `k=<host public key, base64url>`.
- Android browses with `NsdManager` while the service runs, and keeps a `WifiManager.MulticastLock` only during a
  browse burst (10 s on start, on network change and every 5 minutes while disconnected) to save battery.
- Fallback: the phone remembers the last addresses that worked per host and tries them directly. The QR code also
  carries the desktop's LAN addresses.
- IPv6 link-local addresses with a zone (`fe80::1%wlan0`) are dropped at discovery (a Switchboard crash lesson:
  OkHttp rejects zoned hosts).

## 2. Transport

- The phone connects to `wss://<addr>:9437/ws`. TLS uses a self-signed certificate made at desktop start; it hides
  metadata only. Authentication and confidentiality come from the inner handshake, which pins both static keys.
- After the handshake every WebSocket message is one encrypted frame. Text and binary WebSocket messages both carry
  ciphertext; the cleartext decides the meaning.
- Keepalive: `ping` every 20 s while the screen is on, every 60 s otherwise; two missed pongs mark the link down.
- Reconnect: exponential backoff 1, 2, 4, 8, 16, 30 s, capped at 30 s; reset immediately on network change, app
  resume, desktop wake from sleep, or a fresh mDNS sighting (another Switchboard lesson).

## 3. Frame cleartext

```json
{ "t": "share.offer", "id": 42, "re": null, "b": { ... } }
```

| Field | Meaning |
|---|---|
| `t` | Message type, `namespace.verb` |
| `id` | Request id when an answer is expected, else absent |
| `re` | Id of the request this answers, else absent |
| `b` | Body (object), defined per type below |

Answers are `{"t":"ok","re":42,"b":{...}}` or `{"t":"err","re":42,"b":{"code":"denied","msg":"..."}}`.

**Binary payloads** (file chunks, artwork, vCards in bulk) use a binary cleartext: 1 byte kind, 16 bytes transfer
id, 8 bytes offset (little-endian), then raw bytes up to 256 KiB. No base64, unlike Switchboard (decision D6). They
are sealed by the same session cipher as frames; a cleartext that does not start with `{` is a chunk, routed to the
feature that owns its kind (`1` = `share`, `2` = `screen`: transfer id = a random id per sharing session, offset =
presentation time in µs, payload = one H.264 Annex-B access unit). Unknown kinds are dropped.

## 4. Capabilities

The first encrypted frame from each side is `hello`:

```json
{ "t": "hello", "b": { "proto": 1, "app": "0.1.0", "os": "android-16",
  "caps": ["battery", "notif", "clip", "share", "media", "telephony", "call", "find", "cmd", "lock", "contacts"] } }
```

A side never sends a message whose namespace the peer did not list. The desktop lists `call` only when a working
call backend was found (PipeWire Telephony on Linux).

## 5. Message catalog (MVP)

Direction: P = phone to desktop, D = desktop to phone.

| Type | Dir | Body | Notes |
|---|---|---|---|
| `ping` / `pong` | both | `{}` | liveness; `ping` with `{"user":true}` shows a toast |
| `battery.state` | P | `{level, charging, low}` | on change and every 10 min |
| `notif.posted` | P | `{key, app, appName, title, text, time, actions:[{id,title,reply}], silent, iconId?, icon?}` | skips blocked apps (per-app allow list), ongoing, foreground-service, group-summary and Relay's own; title 128, text 1024 chars, at most 3 actions. Only actions that work without opening an app (broadcast/service PendingIntents: Reply, Mark as read); activity actions are blocked from the background (BAL). `silent`: an update with `FLAG_ONLY_ALERT_ONCE`, no desktop popup. `iconId` (up to 64 ASCII id chars, SHA-256 prefix) identifies the notification/app icon; `icon` (unpadded base64url PNG, at most 64 px and 36 KiB raw / 48 KiB base64url) is sent once per connection per `iconId` |
| `notif.removed` | both | `{key}` | phone to desktop: gone on the phone; desktop to phone: dismiss (`cancelNotification`), and the phone's own `notif.removed` then clears the desktop |
| `notif.action` | D | `{key, action, reply?}` | `action` is the index from `actions`; `reply` fills every free-form `RemoteInput` (max 1024 chars) |
| `notif.snapshot` | P | `{items:[...], denied}` | on connect, on app resume and when notification access is granted; `denied` while access is off |
| `clip.set` | both | `{text}` or `{mime, xfer}` | text up to 256 KiB (empty or larger is dropped); desktop sends on every change, phone on request (service notification action, Send clipboard tile). Images as a transfer, once share lands |
| `share.offer` | both | `{xfer, kind:"file"|"url"|"text", name?, size?, url?, text?}` | `xfer` is 32 hex digits (the chunk's 16-byte id). URLs and text are inline and answered with `share.done` at once; the receiver opens only `http`/`https` links and declines the rest. Text up to 256 KiB goes to the clipboard |
| `share.accept` / `share.decline` | both | `{xfer, from?}` | `from` is the byte the receiver already holds (resume) |
| `share.done` / `share.cancel` | both | `{xfer}` | the receiver sends `done` once it holds `size` bytes and renamed the file; either side may cancel |
| `share.progress` | both | `{xfer, bytes}` | from the receiver every 1 MiB and at the end; the sender keeps at most 8 MiB past it in flight (flow control) |
| `photos.recent` | P | `{photos:[{id, name, time}], denied, partial}` | latest 30, on connect, app resume and MediaStore change (debounced 1 s). `id` is the MediaStore id (digits only); `partial` under Android 14+ "Select photos" |
| `photos.thumb` | P | `{id, data}` | one per frame after the list, base64 JPEG at most 256 px (q70, 128 KiB), once per connection per photo |
| `photos.get` | D | `{id}` | the desktop asks for the original |
| `photos.part` | P | `{id, seq, data, last, name?}` | the original in 256 KiB base64 chunks, in order, paced by the socket queue (2 MiB), at most 100 MiB. `name` on `seq` 0, cleaned on the desktop; written only into the received-files folder (temp file, renamed when `last`). Interim until binary `share` transfers land |
| `photos.failed` | P | `{id}` | not readable (deleted, no access) or the send failed |
| `apps.list` | P | `{apps:[{pkg, label}], canOpen}` | launcher apps (Relay excluded), sorted by label, at most 500; on connect, app resume and package change (debounced 1 s). `pkg` must be a valid Android package name, `label` up to 64 chars. `canOpen`: the phone holds "Display over other apps", so `apps.open` can start an activity from the background (D12) |
| `apps.icon` | P | `{pkg, data}` | one per frame after the list, base64url PNG 96 px (at most 64 KiB encoded, decoded with 256 px limits), once per connection per app |
| `apps.open` | D | `{pkg}` | the phone starts the app's launcher activity, only for a package in the list it sent |
| `apps.failed` | P | `{pkg, reason}` | `overlay` (no grant), `gone` (not in the list or uninstalled), `blocked` (the start threw) |
| `screen.start` | D | `{max, pkg?}` | asks the phone to share its screen, scaled so the long side is at most `max` (320 to 1920, default 1280). The phone brings up Android's consent dialog (directly with "Display over other apps", else through a notification); whole screen only (`MediaProjectionConfig.createConfigForDefaultDisplay`, Android 14+), so apps opened from the computer always show. `pkg`: open that launcher app once sharing starts. While already sharing with this computer: answers `screen.started` again and opens `pkg` |
| `screen.stop` | D | `{}` | stop sharing (the desktop window closed) |
| `screen.started` | P | `{w, h, control?}` | video size, multiples of 16, at most 4096 per side. `control`: whether `RelayControlService` (AccessibilityService) is enabled (off by default, hard rule 4). Video follows as kind-2 binary chunks: H.264 Constrained Baseline from `MediaCodec`, 30 fps, I-frame every 2 s, SPS/PPS before every key frame. Units over 256 KiB, or sent while more than 1 MiB is queued, are dropped until the next key frame. No audio (hard rule 1) |
| `screen.stopped` | P | `{reason}` | `denied` (consent cancelled), `ended` (stopped on the phone or the desktop), `busy` (sharing with another computer), `error` |
| `screen.control` | P | `{enabled}` | pushed while mirroring when `RelayControlService` connects or disconnects |
| `screen.input` | D | `{kind, ...}` | remote control while mirroring, ignored unless `MirrorService` is streaming to that computer and `RelayControlService` is enabled (off by default, hard rule 4). Normalized coordinates in `0..1`: `tap {x, y, ms?}` (10–2000 ms), `drag {x, y, x2, y2, ms?}` (30–2000 ms), `scroll {x, y, dx, dy}` (deltas clamped `-0.8..0.8`), `nav {action:"back"|"home"|"recents"}`, `text {text}` (UTF-8, max 1024 chars, sets/inserts on focused editable node), `key {key:"backspace"|"enter"}` |
| `handoff.open` | both | `{url}` | "Continue on computer/phone": opens in the default browser |
| `media.players` | both | `{players:[{id, name, playing, title, artist, album, pos, len, rate, canNext, canPrev, canSeek, artId, art?}], denied}` | pushed on every playback or metadata change (debounced 200 ms), never polled. `pos` is the position when sent, so no shared clock is needed; the receiver moves the bar by `rate` until the next update. `art` (base64 JPEG, at most 256 px, 256 KiB) is sent once per connection per `artId`. Stopped players are left out. Both directions landed: the desktop reads MPRIS (Linux; Windows GSMTC later), with artwork from local `file://` covers and public `http(s)` covers (every resolved address must be public, no redirects, 5 s, 8 MiB; fetched off the watcher thread, so the art follows in the next list) |
| `media.cmd` | both | `{player, cmd:"play"|"pause"|"next"|"prev"|"seek", value?}` | `seek` takes `value` in ms. The receiver acts only on a `player` id it sent in its last `media.players`; the desktop seeks with MPRIS `SetPosition` and re-reads its players after every command. Volume later |
| `calls.state` | P | `{state:"ringing"|"offhook"|"idle", number, name, dir:"in"|"out", app?}` | on connect and on every change; drives the desktop call window and media pause. `name` from contacts on the phone. `app` names the app carrying an app call (WhatsApp...), read from its call-style notification; absent or empty for cellular. A cellular call wins when both exist. Unknown states are dropped on the desktop |
| `calls.cmd` | D | `{cmd:"answer"|"decline"|"hangup"}` | about the phone's current call; `answer` picks it up **on the phone** (audio stays there, hard rule 1). Cellular needs `ANSWER_PHONE_CALLS` (*verify* S10); an app call fires its notification's answer / decline / hang-up intent (*verify* S15) |
| `calls.recent` | P | `{calls:[{number, name, kind:"in"|"out"|"missed"|"rejected", time, dur}], denied}` | last 50, on connect, on app resume and on every call-log change (debounced 500 ms); `denied` when the call-log permission is off. Desktop keeps 100, text cleaned and capped at 64 chars |
| `calls.dial` | D | `{number}` | digits with an optional leading `+`, 1 to 20 digits; never `*` or `#` (no MMI/USSD codes from a computer). Both sides validate. The call rings and is talked on the phone (hard rule 1) |
| `calls.handoff` | P | `{to:"desktop"}` | the phone's ongoing-call notification, **Continue on computer**: the desktop opens Bluetooth SCO (`Activate()`). Other `to` values are ignored; moving audio back is the desktop's own action. See [`07-calls-and-media.md`](07-calls-and-media.md) |
| `calls.bt` | D | `{mac, name, bond}` | the desktop's Bluetooth address and name, sent each time the phone comes online; `bond:true` only after the user pressed Set up, and then the phone starts bonding (doc 06 §4). The phone validates `mac` |
| `calls.bt_status` | P | `{bonded, name}` | answer to `calls.bt`, and again when a bond completes; `name` is the phone's own Bluetooth name (empty without `BLUETOOTH_CONNECT`). The desktop then connects HFP only, when "Connect for calls automatically" is on |
| `contacts.sync` | P | `{rev, xfer}` | vCard bundle as a transfer, sent when the revision changes |
| `find.ring` / `find.stop` | both | `{}` | landed. The phone rings on `USAGE_ALARM` at full alarm volume (restored after) with vibration and an ongoing notification whose tap, Stop and swipe all stop it, for at most 60 s; the desktop plays a generated chime (`pw-play`, `paplay` or `aplay`; `PlaySound` on Windows) with a Stop dialog, for at most 30 s. Whichever side stops sends `find.stop` so the other resets |
| `cmd.list` | D | `{cmds:[{id, name}]}` | landed: sent on connect and on every change; ids are SQLite integers. The phone keeps at most 100, names trimmed to 64 chars |
| `cmd.run` | P | `{id}` | landed: an id that is not in the desktop's list does nothing, so a phone string never reaches a shell. The desktop notifies "Your phone ran …" |
| `lock.now` | P | `{}` | landed: `loginctl lock-session`, then the user's display session from `loginctl show-user <user> -p Display` (autostart has no `XDG_SESSION_ID`), then `xdg-screensaver lock`; `LockWorkStation` on Windows |
| `unpair` / `revoked` | P / D | `{}` | see [`06-security-pairing.md`](06-security-pairing.md) |

1.0 and later messages (`sms.*`, `input.*`, `volume.*`, `fs.*`, `presenter.*`) are added with their feature and
recorded here in the same commit.

## 6. Transfers

- Sender sends `share.offer`. Receiver answers `share.accept {from}` with the byte it already has (resume) or
  `share.decline`.
- Sender streams binary chunks in order; the receiver writes to a hidden `.part` file, checks the final size and
  renames it to a free name (`a (1).jpg`). Nothing is overwritten.
- Names are reduced to a base name, control and reserved characters removed; folders keep their structure with
  every component cleaned and `..` refused (copied from Switchboard).
- Partial uploads are kept 24 h keyed by (device, cleaned name, size), so a file sent again after a drop resumes under
  a new `xfer`. The sender re-offers what it has not finished when the link comes back.
- Integrity: frames are authenticated, so a matching size is enough.

## 7. Versioning

`proto` in `hello` is the major version. A peer with a different major version gets
`err {code:"proto"}` and the UI asks to update. Minor additions are new message types gated by `caps`, never
changed bodies.
