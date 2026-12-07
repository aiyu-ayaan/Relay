# Relay: Android app

Package `com.aiyu.relay`; flavors `prod` and `dev` (`com.aiyu.relay.dev`, label "Relay Dev", dials port 9438, browses `_relaydev._tcp`), so a dev build never touches an installed Relay or its data. Kotlin, Jetpack Compose, Material 3
Expressive, Hilt, Room, DataStore, OkHttp, CameraX plus ML Kit barcode scanning. Modules are split by
responsibility (D10), extending Worth's three-module layout:

| Module | Package | Holds |
|---|---|---|
| `:app` | `com.aiyu.relay` | Application, `MainActivity`, navigation graph, manifest, icons, splash |
| `:core:strings` | `com.aiyu.relay.core.strings` | **All** `strings.xml` and `plurals.xml`; nothing else. A build check fails if a string resource appears elsewhere |
| `:core:designsystem` | `com.aiyu.relay.core.designsystem` | `RelayTheme`, generated `Color.kt`, `Dimens`, shapes, shared components |
| `:core:model` | `com.aiyu.relay.core.model` | Plain Kotlin types (devices, link state) |
| `:core:native` | `com.aiyu.relay.core` | `NativeCore` JNI bridge (package must stay `com.aiyu.relay.core` for JNI symbol names); builds `crates/relay-core` per ABI with `cargo-ndk` |
| `:core:data` | `com.aiyu.relay.core.data` | Vault (Keystore AES-GCM), DataStore settings, repositories |
| `:core:link` | `com.aiyu.relay.core.link` | `RelayService`, `DeviceLink`, discovery, `FeatureHandler` registry |
| `:core:listener` | `com.aiyu.relay.core.listener` | `RelayListener` (the one `NotificationListenerService`) and `Listener` callbacks, shared by the notifications and media features so they never depend on each other |
| `:feature:devices` | `com.aiyu.relay.feature.devices` | Your devices, device detail |
| `:feature:pairing` | `com.aiyu.relay.feature.pairing` | Add a computer, Enter code, Scan QR |
| `:feature:onboarding` | `com.aiyu.relay.feature.onboarding` | First-run pages, permissions |
| `:feature:settings` | `com.aiyu.relay.feature.settings` | Settings, about |
| `:feature:battery` | `com.aiyu.relay.feature.battery` | `battery.state` handler; each later feature gets its own `:feature:<name>` |
| `:feature:share` | `com.aiyu.relay.feature.share` | `share.*`: `ShareActivity` (Send to computer, Open on computer alias, direct share), files out as sealed chunks, files in as pending `Downloads/<app name>` entries published when complete, progress and result notifications (channel Files) |

Features depend on `core` modules only, never on each other. Performance first: R8 on release, a baseline profile
in `:app`, no main-thread I/O, crypto in Rust.

## 1. Always on: the service

- `RelayService` is a foreground service with `android:foregroundServiceType="connectedDevice"`. Android 14+
  requires a type-specific permission: `FOREGROUND_SERVICE_CONNECTED_DEVICE` plus one of `CHANGE_NETWORK_STATE`,
  `CHANGE_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`, `BLUETOOTH_CONNECT` (and others), or a Companion Device
  association (*verify* the exact list against the current docs, S3). Relay holds several of these anyway.
  Switchboard used `dataSync`, which Android 15 limits to 6 hours a day, so it is not an option here.
- The persistent notification is the `RelayService` notification: "Connected to Aiyu-Laptop" with **Pause** and
  **Send clipboard** actions. Minimum importance channel so it stays silent and collapsed.
- **Starts**: on app open; on `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED`; from the Quick Settings tile; and from
  Companion Device presence (§2). Background FGS starts on Android 12+ need an exemption; Relay relies on the
  companion device exemption and the battery-optimization exemption (*verify*, S3).
- **Battery optimization**: onboarding asks for `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` with a plain explanation,
  plus OEM-specific hints (Xiaomi, Samsung, OnePlus autostart screens), the same kind of guidance KDE Connect gives.
- **Power use while idle**: no wake locks; keepalive pings at 60 s with the screen off; mDNS browsing in short
  bursts only ([`05-protocol.md`](05-protocol.md) §1).

## 2. Companion Device Manager

After the Bluetooth bond for calls exists, Relay associates the computer with `CompanionDeviceManager.associate()`
using a `BluetoothDeviceFilter` on the computer's MAC address (received in `call.bt`). That gives:

- `REQUEST_COMPANION_RUN_IN_BACKGROUND` and `REQUEST_COMPANION_USE_DATA_IN_BACKGROUND`: background start and data
  exemptions.
- Presence: `startObservingDevicePresence()` (Android 12+; `ObservingDevicePresenceRequest` on newer releases)
  wakes `RelayCompanionService` when the computer's Bluetooth comes in range, which starts `RelayService` and
  triggers an immediate reconnect.

Without a Bluetooth bond (a user who skips call setup) Relay still works, relying on boot start, the tile and the
battery exemption. Whether a Wi-Fi-only association is possible is *verify* (S3).

## 3. Permissions, asked in context

Missing grants surface where they matter, not only in Settings › Permissions: Your devices shows a fix-it card for
the always-on prerequisites (unrestricted battery, notifications, notification access, local network) and, on an
online computer's card, chips for feature grants (phone and call log, contacts, photos). Each chip asks for its grant
directly (the shared requester in `:feature:settings`, which opens App info when Android refuses at once); the card
links to the full Permissions page. Both are read off the main thread on every resume and come from
`:feature:settings` through `:app` slots, so `:feature:devices` depends on no other feature.

| Permission | Asked when | Feature |
|---|---|---|
| `POST_NOTIFICATIONS` | onboarding (API 33+; and Settings → Background & permissions) | service notification, incoming pings and files |
| `ACCESS_LOCAL_NETWORK` (Android 17+ / targetSdk 37) | onboarding (API 37+) and fix-it card in Add a computer | NSD discovery and LAN connects (*verify* exact gating and picker behaviour on real hardware, S7) |
| `CAMERA` | tapping Scan QR | pairing |
| `NEARBY_WIFI_DEVICES` (13+) / location (≤12) | first discovery, if NSD needs it on that OEM | discovery (*verify*, S3: plain NSD normally needs none) |
| Notification access (`BIND_NOTIFICATION_LISTENER_SERVICE`) | right after pairing (after the runtime permissions, it opens the system page for `RelayListener`), and Settings → Notification access | notifications, media control of phone players |
| `READ_CALL_LOG`, `READ_CONTACTS`, `CALL_PHONE`, `READ_PHONE_STATE`, `ANSWER_PHONE_CALLS` | right after pairing (all at once), or later from the desktop's "Call history is off" card | recent calls on the desktop, caller names, dialing from the desktop (`placeCall`, *verify* S8), live call state with the number (`calls.state`), Answer on phone / Decline / Hang up from the desktop (*verify* S10) |
| `BLUETOOTH_CONNECT`, `BLUETOOTH_SCAN` (12+) | Set up calls | bonding, HFP state |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | onboarding (and Settings → Background & permissions) | always-on |
| `READ_MEDIA_IMAGES`, `READ_MEDIA_VISUAL_USER_SELECTED` (14+) | right after pairing (all at once) | recent photos on the desktop; "Select photos" (partial access) is honoured and not asked again |
| `SYSTEM_ALERT_WINDOW` ("Display over other apps") | Settings → Open apps from your computer, pointed at by the desktop Apps page banner | opening phone apps from the desktop: the background-activity-start exemption (D12, S6). Relay draws no overlay |
| Screen capture consent (MediaProjection) | every time the computer asks (`screen.start`); whole screen only (Android 14+ is asked for the default display, no one-app choice) | phone screen on the computer: `ShareScreenActivity` shows the system dialog, `MirrorService` (foreground type `mediaProjection`) encodes H.264. *verify* on real phones (S6): encoder limits per OEM, consent behaviour on 16/17 |
| Accessibility service (`BIND_ACCESSIBILITY_SERVICE`, `RelayControlService`) | off by default (hard rule 4); user opts in via Settings → Control your phone from computer (Android Accessibility settings) | mouse/touch (`dispatchGesture`), Back/Home/Recents (`performGlobalAction`), and text/Backspace/Enter (`ACTION_SET_TEXT` / `ACTION_IME_ENTER`) on the mirrored screen; accepted only while `MirrorService` is streaming to that computer |
| `READ_SMS`, `SEND_SMS`, `RECEIVE_SMS` | 1.0, turning on SMS | SMS |
| `REQUEST_INSTALL_PACKAGES` | Settings > Updates, start prompt | GitHub Releases self-update (as Domus, Worth and Switchboard); Android asks to allow it on first install |

Each feature card shows a **Needs permission** chip until granted. Denied permissions never block other features.

**Right after pairing** (like Phone Link) the pairing flow shows one *Bring your phone to <computer>* screen: every
runtime permission the installed features declare (`FeatureHandler.permissions`), grouped (Calls and contacts,
Photos, Notifications), each with its state spelled out, and one **Allow all** button that asks for the missing ones
together. *Not now* skips it; nothing is blocked. The screen is skipped when everything is already granted. When the
app comes back to the foreground, every feature gets `onAppForeground()` and resends what a new grant unlocked (the
desktop's call list fills in without reconnecting).

## 4. Quick Settings tile and Your devices

Switchboard's tiles (`mobile/.../quick/Tiles.kt`) are action tiles (mute, play/pause, lock). Relay's main tile is a
**toggle**, like the system Bluetooth tile:

- **`RelayTile`** (`TileService`, `ACTIVE_TILE` meta-data so it updates on demand):
  - Active: service running. Subtitle "Aiyu-Laptop" when one computer is connected, "2 devices" for more,
    "Searching…" when none.
  - Inactive: service stopped (no discovery, no sockets, no notification).
  - Tap toggles. Long press opens Your devices (`android.service.quicksettings.action.QS_TILE_PREFERENCES`).
  - Unavailable: no paired computer yet; tap opens Add a computer.
- Optional action tiles (added later from the tile editor): **Send clipboard**, **Ring computer**.

**Your devices** is the home screen, modelled on Android's "Connected devices" page and on Switchboard's
`SystemsScreen` cards:

```
┌ Your devices ─────────────────────── ⚙ ┐
│ ┌──────────────────────────────────┐   │
│ │ ◉ Aiyu-Laptop          Connected │   │   card: MaterialShapes icon container (laptop),
│ │   Linux · Wi-Fi · Bluetooth       │   │   status pill, transport chips
│ │ [Send file] [Clipboard] [Ring]    │   │   quick action pills
│ │ ▸ Calls ready  ▸ Media: Spotify   │   │   feature rows open detail screens
│ └──────────────────────────────────┘   │
│ ┌──────────────────────────────────┐   │
│ │ ○ Desktop-PC         Last seen 2h │   │
│ └──────────────────────────────────┘   │
│              [ + Add a computer ]      │   extended FAB
└────────────────────────────────────────┘
```

Device detail: features list with switches (per-device feature toggles), permissions state, Bluetooth and calls
setup, fingerprint, rename, **Forget this computer**.

## 5. Screens

| Screen | Purpose |
|---|---|
| Onboarding (3 pages) | What Relay does, `POST_NOTIFICATIONS` / `ACCESS_LOCAL_NETWORK` (API 37+) and battery exemption, pair |
| Your devices | Home, see §4 |
| Add a computer | Found on network list (with local-network fix-it card when denied on API 37+), **Scan QR code**, **Enter code** (Switchboard `AddScreen`, `ScanScreen`, `CodeScreen`) |
| Device detail | Feature switches, calls setup, info, forget |
| Media remote | `media/{computer}`, opened from the device card's Media button: the computer's players (`RemoteMedia`, from its `media.players`) with artwork, a live position bar, seek, previous / play-pause / next; empty state when nothing plays, an offline state (computer name, cloud-off icon) when its link drops while the screen is open. Volume later |
| Files | `files`, opened from the folder icon in the Your devices top bar (`:feature:share` `FilesScreen`): In progress (wavy progress, Waiting with its reason, cancel) and Recent (Sent / Received / Didn't finish / Cancelled, in words, with a relative time); a received file opens in its app; Clear finished. History in `Transfers` (doc 11 §2) |
| Control | `remote/{computer}` (`:feature:remote`), opened from the device card's Control button: Ring (toggles to Stop ringing), Lock, and the computer's commands from `cmd.list` (tap to run, snackbar feedback). Empty state points to the desktop's Control page. Find my phone rings from the same module (`FindHandler`, `StopRingReceiver`) |
| Settings | Theme (dynamic colour), Background & permissions (notifications, allowed apps list with search/filter and M3 switches, local network on API 37+, battery exemption), received-files folder, Updates (status card, download and install, release channel Stable/Beta/Alpha, release notes; a prompt at start offers a newer release, "Later" remembered per version; dev builds never update), about |

Screen specs follow [`10-design-system.md`](10-design-system.md).

## 6. Entry points

- `ShareActivity`: `ACTION_SEND` / `ACTION_SEND_MULTIPLE` for any MIME type; a **direct share** shortcut per
  connected computer (dynamic shortcuts, `share-target` merged onto `MainActivity`); "Open on computer"
  (`activity-alias`, `text/plain`): an `http`/`https` link opens in the computer's browser, other text goes to its
  clipboard. With several computers online it asks which one. The file is opened while the share grant is alive and
  kept open until sent, so a resume after a drop reads the same descriptor (a non-seekable stream cannot resume).
  Received files resume across a dropped link and an app restart: `Transfers` keeps the pending entry's uri, and a
  new offer of the same file (computer, name, size) accepts from the entry's current size. A transfer cancelled on the
  phone sends `share.cancel`; a waiting receive cancelled while the computer is away is declined when the computer
  re-offers it. Sends cannot resume after a restart (the share grant is gone) and show as Didn't finish.
- `RelayListener`: posts (filtered by the per-app allow list, default allow-all with per-app opt-out; records seen packages for Settings alongside `<queries>` launcher apps; extracts bounded 64 px PNG icons off the main thread), removals, `RemoteInput` replies, `MediaSessionManager` sessions.
- `TelephonyCallback.CallStateListener` registered by `RelayService` (state only).
- `RelayCallScreeningService`: reads the incoming number and always allows the call unchanged.
- `RelayControlService`: optional `AccessibilityService` (`:feature:screen`, off by default) for pointer gestures, global navigation, and focused-field text input during active screen mirroring.
- `ClipboardHelper`: reads the clipboard only when Relay is in the foreground (tile tap opens a transparent
  activity for one frame, then reads; *verify* this still works on Android 16, S3) or from the notification action.
- Debug-only `relay://pair` deep link (`app/src/debug/AndroidManifest.xml`): `ACTION_VIEW` on `MainActivity`
  accepting the QR pairing URI (`relay://pair?v=1&id=...&n=...&k=...&t=...&a=...&p=...`) so emulator testing can
  exercise the QR pairing path without a camera; omitted from release builds.
