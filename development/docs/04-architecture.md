# Relay: architecture

## 1. Overview

```
 Android phone                                         Desktop (Linux / Windows)
 ┌──────────────────────────────────┐                 ┌───────────────────────────────────────┐
 │ :app  MainActivity, manifest     │                 │ apps/desktop  (binary `relay`)        │
 │ :ui   Compose M3 Expressive      │                 │   Slint UI (Material 3 components)    │
 │       screens, tile, ViewModels  │                 │   SystemTrayIcon, notifications        │
 │ :core RelayService (FGS),        │   Wi-Fi / LAN   │        │ channels                      │
 │       NSD, OkHttp WebSocket,     │ ◄─────────────► │ crates/relay-service                  │
 │       feature handlers, Room     │  wss + Noise-   │   tokio, axum WebSocket server,       │
 │  └ librelay_core.so (JNI)        │  style E2E      │   mDNS, SQLite, feature handlers,     │
 │      handshake + frame cipher    │  frames         │   platform/{linux,windows}            │
 └──────────────┬───────────────────┘                 │ crates/relay-core (rlib)              │
                │                                     │   protocol types, crypto              │
                │      Bluetooth Classic (HFP)        └───────────────┬───────────────────────┘
                └──────────── phone = Audio Gateway ──────────────────┘ desktop = Hands-Free
                              call audio + call control                (PipeWire / Windows PhoneLine)
```

Two links exist between a phone and a computer:

1. **The Relay link** (Wi-Fi/LAN): everything except call audio. The phone is the client, the desktop is the
   server. All frames are end-to-end encrypted by `relay-core`.
2. **The Bluetooth HFP link**: only for calls. The OS Bluetooth stacks carry audio and call control; Relay just
   drives them and keeps the UI in sync over the Relay link ([`07-calls-and-media.md`](07-calls-and-media.md)).

## 2. Repository layout

Modules are split by responsibility (decision D10): one module per concern and one per feature, on both apps.

```
Relay/
├── Cargo.toml                  workspace
├── crates/
│   ├── relay-core/             protocol types, handshake, frame cipher; rlib + cdylib for Android (JNI)
│   ├── relay-store/            SQLite store, migrations, desktop identity (keychain or 0600 file)
│   ├── relay-feature/          the Feature trait and FeatureCtx every feature crate implements
│   ├── relay-link/             TLS, axum WebSocket server, handshake, pairing secret, mDNS, sessions
│   ├── features/
│   │   ├── battery/            relay-feature-battery: battery.state from the phone
│   │   ├── calls/              relay-feature-calls: calls.state, calls.recent, calls.dial, calls.cmd
│   │   ├── notifications/      relay-feature-notifications: notif.* mirroring, icons, actions, reply
│   │   ├── media/              relay-feature-media: bidirectional media.* player state & control
│   │   ├── photos/             relay-feature-photos: recent photos thumbnails & original fetch
│   │   ├── apps/               relay-feature-apps: launcher app list, icons, open on phone
│   │   ├── screen/             relay-feature-screen: screen.* and kind-2 video chunks to the decoder
│   │   ├── clipboard/          relay-feature-clipboard: bidirectional clip.set text sync
│   │   ├── share/              relay-feature-share: chunked resumable file transfers & link/text handoff
│   │   ├── find/               relay-feature-find: find.ring / find.stop both ways (the desktop owns the sound)
│   │   └── commands/           relay-feature-commands: cmd.list / cmd.run and lock.now (caps cmd and lock)
│   └── relay-service/          orchestrator: wires store, link and features; UiCommand / ServiceEvent
├── apps/
│   ├── desktop/                Slint app (binary `relay`): window, tray, autostart, single instance
│   │   ├── packaging/          Windows Inno Setup script (`relay.iss`) and app icons (`relay.ico`, `relay.svg`, `relay-512.png`)
│   │   └── ui/                 every user-visible desktop string, through @tr() (one place for i18n)
│   └── android/
│       ├── app/                Application, MainActivity, navigation graph, manifest, icons, RelayTile, BootReceiver
│       ├── core/strings/       every strings.xml / plurals.xml (one place for i18n; build check enforces it)
│       ├── core/designsystem/  RelayTheme, generated Color.kt, Dimens, shapes, shared components
│       ├── core/model/         plain Kotlin types shared by every module
│       ├── core/native/        NativeCore (JNI) and the cargo-ndk build of librelay_core.so
│       ├── core/data/          vault, DataStore settings, Room, repositories
│       ├── core/link/          RelayService, DeviceLink (OkHttp + cipher), discovery, FeatureHandler registry
│       ├── core/listener/      NotificationListenerService bridge for notifications & media sessions
│       ├── feature/devices/    Your devices, device detail
│       ├── feature/pairing/    Add a computer, Enter code, Scan QR
│       ├── feature/onboarding/ first-run pages and permissions
│       ├── feature/settings/   settings, per-app notification allow list, about
│       ├── feature/battery/    battery.state handler
│       ├── feature/calls/      live call state, recent calls, dialer & call actions
│       ├── feature/notifications/ notification mirroring, per-app filter, icons & inline reply
│       ├── feature/media/      phone media sessions & desktop Media remote screen
│       ├── feature/photos/     recent photos thumbnails & original fetch
│       ├── feature/apps/       launcher app list & icons, open apps (SYSTEM_ALERT_WINDOW)
│       ├── feature/screen/     MediaProjection consent, capture service, H.264 encoder
│       ├── feature/clipboard/  clipboard sync & Send clipboard tile/action
│       ├── feature/share/      ShareActivity ("Send to computer", "Open on computer") & chunked transfers
│       └── feature/remote/     Control screen: find (both ways), cmd and lock handlers
├── design-system/              seed colour, gen.mjs, generated tokens, brand mark
├── scripts/                    Linux user installer (`install-linux.sh`), release version scripts
├── development/                agent docs (this folder) and TODO.md
└── CLAUDE.md
```

Dependency direction: `app → feature/* → core/*`; features never depend on each other. On the desktop
`apps/desktop → relay-service → {relay-link, relay-store, features/*} → relay-feature → relay-core`. A feature
crate or module only sees `relay-feature` / `core:link`'s handler interface, never the socket.

`relay-core` starts as a copy of Switchboard's `core/` (crypto and handshake), renamed and given its own protocol
version (decision D4 in [`12-decisions.md`](12-decisions.md)).

## 3. Desktop process model

One process, two worlds:

- **Main thread**: the Slint event loop (required by Slint and the tray). It owns windows, the tray icon and
  desktop notifications.
- **tokio runtime** on worker threads: `relay-service` (server, discovery, store, features, platform calls).

They talk through two channels: `UiCommand` (UI to service: pair, forget, toggle service, send file, answer call)
and `ServiceEvent` (service to UI: device list, call state, transfer progress, errors). UI updates are posted
with `slint::invoke_from_event_loop`. No local TCP port is opened for control, so no other local process can drive
Relay (same rule as Switchboard).

The window is created on demand and destroyed when closed; the tray stays. `--hidden` starts with no window
(used by autostart). A second launch focuses the running instance (single-instance lock on a Unix socket or
named pipe in the user's runtime dir).

## 4. Android process model

- `RelayService`: a foreground service of type `connectedDevice` that owns one `DeviceLink` per paired computer
  (OkHttp WebSocket plus the JNI cipher), discovery (`NsdManager`) and the feature handlers.
- Feature handlers are plain classes registered in a map by message namespace (`battery`, `notif`, `clip`, ...).
  Each declares the Android permission it needs and is skipped, with a "needs permission" chip in the UI, until
  granted.
- System entry points feed the service: `NotificationListenerService`, `TileService`, the share target activity,
  `TelephonyCallback`, `CompanionDeviceService` (presence), boot and package-replaced receivers.
- UI (`:ui`) observes `StateFlow`s exposed by repositories in `:core`; it never talks to sockets directly.

Details: [`08-android.md`](08-android.md).

## 5. Data flow examples

**Incoming call (Linux):**

```
Phone rings ─► TelephonyCallback (RINGING) ─► telephony.state{ringing, number?, name?} ─► desktop
                                                          │
             HFP AG sends RING/+CLIP ─► PipeWire ─► org.pipewire.Telephony Call1 (state "incoming")
                                                          │
desktop: merge both signals (3 s window, number if known) ─► pause MPRIS players ─► corner call window [Answer] [Decline]
[Answer] ─► Call1.Answer() over D-Bus ─► SCO audio opens ─► PipeWire HFP nodes become default for the call
hang-up ─► Call1 removed / telephony.idle ─► resume players Relay paused
```

**Share a file phone to desktop:** share sheet ─► `ShareActivity` ─► `RelayService` ─► `share.offer` ─► desktop
accepts per settings ─► binary chunks ─► `Downloads/Relay` ─► desktop notification with "Open" and "Show in
folder".

## 6. Threading and failure rules

- Every feature handler runs off the socket read loop; a slow handler never blocks pings.
- A platform backend that is missing (for example no PipeWire Telephony service) reports the feature as
  unavailable in the capability list instead of failing at use time.
- A device link drop never loses data: transfers resume ([`05-protocol.md`](05-protocol.md) §6), notifications
  are re-sent as a snapshot on reconnect.

Diagrams are ASCII so they stay diffable; keep them in sync with the code in the same commit as any change.
