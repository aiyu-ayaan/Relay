<p align="center">
  <img src="design-system/brand/app-icon.svg" alt="Relay logo" width="96" />
</p>

# Relay

<p align="center">
  <b>Your phone and your computer, one continuity layer.</b><br>
  Notifications, clipboard, file sharing, recent photos, bidirectional media control, remote commands, and cellular call continuity over Bluetooth HFP — built with Rust (Slint) and native Android (Jetpack Compose, Material 3 Expressive).
</p>

<p align="center">
  <a href="https://github.com/aiyu-ayaan/Relay/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/aiyu-ayaan/Relay/ci.yml?branch=master&label=CI&logo=githubactions&logoColor=white" alt="CI" /></a>
  <a href="https://github.com/aiyu-ayaan/Relay/actions/workflows/release.yml"><img src="https://img.shields.io/github/actions/workflow/status/aiyu-ayaan/Relay/release.yml?branch=master&label=release&logo=githubactions&logoColor=white" alt="Release" /></a>
  <a href="https://github.com/aiyu-ayaan/Relay/releases"><img src="https://img.shields.io/github/v/release/aiyu-ayaan/Relay?include_prereleases&label=version&logo=github" alt="Latest release" /></a>
  <a href="https://github.com/aiyu-ayaan/Relay/commits/master"><img src="https://img.shields.io/github/last-commit/aiyu-ayaan/Relay/master" alt="Last commit" /></a>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Desktop-Rust%20%2B%20Slint-B7410E?logo=rust&logoColor=white" alt="Rust + Slint" />
  <img src="https://img.shields.io/badge/Android-12%2B%20(SDK%2037)-3DDC84?logo=android&logoColor=white" alt="Android 12+" />
  <img src="https://img.shields.io/badge/Compose-Material%203%20Expressive-6C47BA?logo=jetpackcompose&logoColor=white" alt="Material 3 Expressive" />
  <img src="https://img.shields.io/badge/platforms-Linux%20%7C%20Windows%20%7C%20Android-informational" alt="Linux, Windows, Android" />
  <img src="https://img.shields.io/badge/transport-LAN%20%2B%20Bluetooth%20HFP-0f766e" alt="LAN and Bluetooth HFP only" />
  <img src="https://img.shields.io/badge/license-GPL--3.0--or--later-494550" alt="GPL-3.0-or-later" />
</p>

---

Relay brings KDE Connect-class phone-to-computer integration together with Apple-style continuity, centered on **continuing a cellular phone call on the computer over Bluetooth HFP** while automatically pausing desktop media playback.

**No cloud, no account, no plaintext side channels.** Every device holds an Ed25519 identity key, pairs over your local network via QR code or a 12-character code, and exchanges encrypted frames (`ChaCha20-Poly1305`) through a shared Rust core (`relay-core`) compiled natively for Linux and Windows desktops and via JNI for Android.

> **Current status (`v0.1.0-alpha.1`):** Encrypted LAN link, QR/code pairing, always-on Android foreground service + Quick Settings tile, Linux & Windows desktop tray/autostart/sleep-wake reconnect, live battery & ping, notification mirroring (with app icons, per-app allow list, actions & inline reply), bidirectional clipboard sync, chunked resumable file sharing & link handoff, recent photos, two-way media control (MPRIS + Android sessions), live call state & dialer with call-time media pause, and ring/lock/run commands are implemented and emulator-verified. Real-phone Wi-Fi & PipeWire Bluetooth HFP verification, Windows hardware smoke testing, contacts sync, and 1.0 parity features are tracked in [`development/TODO.md`](development/TODO.md).

## Highlights

- **Encrypted local link (`relay-core`)**: Ed25519 device identities, X25519 pairing key exchange with 5-minute / 5-attempt rate limiting, mutual fingerprint verification, and `ChaCha20-Poly1305` AEAD framing over TLS 1.3 WebSockets (port `9437`, dev profile `9438`).
- **Zero-config discovery & flexible pairing**: `_relay._tcp` (`_relaydev._tcp` in dev) mDNS discovery, camera QR scanning (CameraX + ML Kit), grouped 12-character code entry, manual IP fallback, and Android 17 `ACCESS_LOCAL_NETWORK` handling with a non-blocking fix-it card.
- **Always-on background connectivity**:
  - **Android**: `RelayService` (`connectedDevice` foreground service), Quick Settings `RelayTile` toggle, `BootReceiver` (boot & app-update restore), network/resume/mDNS reconnect triggers, and Keystore AES-GCM vault.
  - **Desktop (Linux & Windows)**: `SystemTrayIcon` (online / searching / paused), `--hidden` login autostart (XDG `.desktop` on Linux, `HKCU\...\Run` on Windows), sleep/wake reconnect (`org.freedesktop.login1` on Linux, `WM_POWERBROADCAST` on Windows), native notifications (freedesktop D-Bus / WinRT toast), and single-instance window handoff.
- **Notifications, clipboard, files, handoff & photos**:
  - Live phone notifications in a desktop toolbar panel and native popups with app icons, per-app allow list, dismiss/clear-all, action buttons, and inline reply.
  - Bidirectional text clipboard sync (Linux XFixes watcher with password-manager copy filtering, tray & Android tile/notification send).
  - Sealed, chunked, resumable file transfers both ways, "Open on computer" link/text handoff from the Android share sheet, and a live recent-photos grid on desktop.
- **Calls & two-way media control**:
  - Live call banner on desktop (answer/decline/hang up, call timer), recent call log, desktop dialer, automatic MPRIS media pause/resume during calls, and Linux PipeWire Telephony Bluetooth HFP handoff foundation.
  - Control phone media players from the desktop Media page, and control desktop MPRIS players from the Android Media remote screen.
- **Remote control, find & battery**: Ring your phone (even on silent) or ring your computer from either side, lock the computer, run user-defined desktop commands stored in SQLite (the phone sees names only), plus bidirectional Ping and live battery alerts (`≤15%` discharging).
- **Unified Material 3 Expressive design system**: [`design-system/gen.mjs`](design-system/gen.mjs) generates [`scheme.json`](design-system/scheme.json), Android [`Color.kt`](apps/android/core/designsystem/src/main/java/com/aiyu/relay/core/designsystem/theme/Color.kt), and desktop [`theme.slint`](apps/desktop/ui/theme.slint) from a single seed (`#7B4FD6`) alongside the Baton brand mark.

## Download & install

Pre-built binaries are published on [GitHub Releases](https://github.com/aiyu-ayaan/Relay/releases) for Linux, Windows, and Android:

| Platform | Artifact |
|---|---|
| **Linux desktop** (x86_64) | One-line installer below, or `Relay-<version>-linux-x86_64.tar.gz` from [Releases](https://github.com/aiyu-ayaan/Relay/releases) |
| **Windows desktop** (x64) | `Relay-<version>-Setup.exe` (per-user installer, no admin) from [Releases](https://github.com/aiyu-ayaan/Relay/releases) |
| **Android** (12+ / API 31+) | `Relay-<version>.apk` (signed release APK) from [Releases](https://github.com/aiyu-ayaan/Relay/releases) |

### Linux desktop

Installs Relay for the current user (x86_64, no root) into `~/.local/share/relay-app` with a `relay` symlink in `~/.local/bin`, hicolor icons, and an applications menu entry. Re-running updates in place:

```bash
curl -fsSL https://raw.githubusercontent.com/aiyu-ayaan/Relay/master/scripts/install-linux.sh | sh
# ... | sh -s -- --channel alpha           # alpha builds (and beta/stable)
# ... | sh -s -- --channel beta            # beta builds (and stable)
# ... | sh -s -- --version 0.1.0-alpha.1   # a specific release
# ... | sh -s -- --from-file ./Relay-0.1.0-alpha.1-linux-x86_64.tar.gz
# ... | sh -s -- --uninstall               # remove it (pairings and settings stay in ~/.local/share/relay)
```

> During the pre-release phase, pass `--channel alpha` (or `--version <ver>`) to install an alpha build.

### Windows desktop

Download `Relay-<version>-Setup.exe` from the [Releases](https://github.com/aiyu-ayaan/Relay/releases) page and run it. The Inno Setup installer is per-user (no administrator privileges required), installs to `%LOCALAPPDATA%\Programs\Relay`, registers the Start Menu shortcut and Windows toast notification AUMID (`com.aiyu.relay`), and updates in place when you run a newer Setup.

### Android

Download `Relay-<version>.apk` from the [Releases](https://github.com/aiyu-ayaan/Relay/releases) page and open it to install (Android 12 / API 31 or higher).

## App surfaces & navigation

Android uses Compose Navigation with shared-element transitions across onboarding, device management, pairing, media remote, remote control, and settings; Desktop uses a responsive Slint `AppWindow` with a collapsible navigation rail, top notifications panel, live call banner, and system tray:

<p align="center">
  <img src="docs/surfaces-and-flow.svg" alt="Relay app surfaces and navigation" />
</p>

| Platform | Surface | Role |
|---|---|---|
| **Android** | **Onboarding** (`OnboardingScreen`) | Intro flow, `POST_NOTIFICATIONS` + `ACCESS_LOCAL_NETWORK` (API 37+) prompt, battery optimization exemption |
| **Android** | **Your devices** (`DevicesScreen`) *(Start)* | Device cards with status pills, Ping / Ring / Media / Control actions, `DetailSheet` (fingerprints, battery sharing, Forget), ExtendedFAB |
| **Android** | **Add a computer** (`PairingRoute`) | mDNS discovered list with API 37+ fix-it card, CameraX + ML Kit `ScanScreen`, and grouped 12-char `Enter code` |
| **Android** | **Media remote** (`MediaRemoteScreen`) | Control desktop MPRIS media players (artwork, title, play/pause, skip, seek) |
| **Android** | **Control** (`RemoteScreen`) | Ring computer, lock computer, and trigger desktop-defined Run Commands |
| **Android** | **Settings** (`SettingsScreen` + `NotifAllowListScreen`) | Material You dynamic colour toggle, per-app notification allow list, background & permissions, app version |
| **Android** | **System entry points** | Quick Settings `RelayTile`, share sheet `"Send to computer"` & `"Open on computer"` (`ShareActivity`), send-clipboard tile/action |
| **Desktop** | **Devices** (`DevicesPage`) *(Start)* | Online/offline `DeviceCard`s with battery/charging/low-battery chips, `Ping`, `Ring`, `Forget` (`ConfirmDialog`), Paused banner, `PairingDialog` (QR + code) |
| **Desktop** | **Phone** (`PhonePage` + `CallBanner`) | Live recent calls, desktop dialer, and persistent live call banner (Answer/Decline/Hang up, timer, Bluetooth HFP "Continue here") |
| **Desktop** | **Photos** (`PhotosPage`) | Live grid of the phone's 30 latest photos; click to save to `Downloads/Relay` and open |
| **Desktop** | **Files** (`FilesPage`) | Bidirectional transfer history with progress/cancel/open and system file chooser (`Send files`) |
| **Desktop** | **Media** (`MediaPage`) | Live phone media players with artwork, title/artist, play/pause/skip, and seek bar |
| **Desktop** | **Control** (`CommandsPage` + `RingDialog`) | Manage desktop-defined Run Commands (add/edit/delete) and stop incoming computer ring |
| **Desktop** | **Notifications** (`AlertsBell` + `AlertsPanel`) | Top toolbar bell and slide-out panel of phone notifications with app icons, dismiss, Clear all, actions, and inline reply |
| **Desktop** | **Settings** (`SettingsPage`) | `Start at login` autostart toggle, `System` / `Light` / `Dark` theme picker, device name & key fingerprint |

## Architecture

Relay separates platform UI from shared networking, persistence, features, and cryptography (`CLAUDE.md` decision D10):

<p align="center">
  <img src="docs/architecture.svg" alt="Relay cross-device architecture and module layout" />
</p>

- **Shared Rust crates (`crates/`)**:
  - **`relay-core`**: Ed25519/X25519 crypto, `ChaCha20-Poly1305` frame cipher, and protocol types — compiled as an `rlib` for desktop and a `cdylib` (`librelay_core.so`) via `cargo-ndk` for Android.
  - **`relay-store`**: SQLite store and migrations, OS keychain device identity (Secret Service / Windows Credential Manager), and persisted settings & commands.
  - **`relay-link`**: `axum` + `rustls` WSS server (`9437` / dev `9438`), mDNS (`_relay._tcp` / `_relaydev._tcp`), pairing state machine, ping/pong RTT, and `on_wake()` recovery.
  - **`relay-feature` & `crates/features/*`**: Trait boundary (`Feature`, `FeatureCtx`) and 9 modular feature crates: `battery`, `calls`, `notifications`, `media`, `photos`, `clipboard`, `share`, `find`, and `commands`.
  - **`relay-service`**: Combines store, link, sleep/wake watchers, autostart (Linux XDG / Windows Registry), and active features for the desktop process.
- **Desktop app (`apps/desktop`)**: Single Rust + Slint 1.19 binary (`relay`) with `SystemTrayIcon`, Linux D-Bus (`zbus`: MPRIS, PipeWire Telephony, notifications, logind) & XFixes clipboard, Windows WinRT toasts / named-pipe single instance / `WM_POWERBROADCAST`, and `UiCommand` / `ServiceEvent` channels separating the UI thread from Tokio. All user-visible strings live in `apps/desktop/ui/*.slint` via `@tr()`. Packaging lives in `apps/desktop/packaging/` (`relay.iss` for Windows Inno Setup, icons for Linux/Windows).
- **Android app (`apps/android`)**: Modular Gradle workspace:
  - `:app` (entry point, `MainActivity`, navigation, `RelayTile`, `BootReceiver`)
  - `:core:{strings,designsystem,model,native,data,link,listener}`
  - `:feature:{devices,pairing,onboarding,settings,battery,calls,notifications,media,photos,clipboard,share,remote}`
  - Features depend only on `:core/*` modules, never on each other; all strings live exclusively in `:core:strings` (enforced by Gradle task `checkStringsOnlyInCoreStrings`).

For full diagrams and protocol frame specs, see [`development/docs/04-architecture.md`](development/docs/04-architecture.md) and [`development/docs/05-protocol.md`](development/docs/05-protocol.md).

## Permissions explained

Android requests permissions in context ([`08-android.md`](development/docs/08-android.md) §3). Denied permissions disable only the gated capability and never block the rest of the app:

| Permission | Asked when | Purpose |
|---|---|---|
| `INTERNET` / network & Wi-Fi state | Install | Local encrypted WebSocket link (`9437` / `9438`) and mDNS discovery |
| `FOREGROUND_SERVICE_CONNECTED_DEVICE` | Active link | Keep `RelayService` alive while linked without `dataSync` time limits (*verify* [S3](development/docs/13-research-and-sources.md)) |
| `POST_NOTIFICATIONS` *(API 33+)* | Onboarding / Settings | Foreground service notification, incoming pings, file transfer & link status |
| `ACCESS_LOCAL_NETWORK` *(API 37+)* | Onboarding / Add a computer | NSD discovery and LAN connects on Android 17+ (*verify* on real hardware, [S7](development/docs/13-research-and-sources.md)) |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Onboarding / Settings | Reliable background connection and reconnect across Doze |
| `RECEIVE_BOOT_COMPLETED` | System broadcast | Restart `RelayService` after device reboot or app update (*verify* [S3](development/docs/13-research-and-sources.md)) |
| `CAMERA` *(Optional)* | Tapping Scan QR | Scan pairing QR code displayed by desktop |
| Notification Listener access *(Optional)* | Enabling notifications / media | Mirror notifications with inline reply and control phone media sessions |
| `READ_CALL_LOG`, `READ_CONTACTS`, `READ_PHONE_STATE`, `CALL_PHONE`, `ANSWER_PHONE_CALLS` *(Optional)* | Enabling Phone features | Live call state, caller name lookup, recent calls, dialing, and answering/declining calls |
| `READ_MEDIA_IMAGES` / `READ_MEDIA_VISUAL_USER_SELECTED` *(Optional)* | Enabling Photos | Stream recent photo thumbnails and send originals on click (honours Android 14+ partial selection) |
| `VIBRATE` | Install | Vibrate when ringing the phone via Find |

## Development & build

### Prerequisites

- **Rust** toolchain pinned by [`rust-toolchain.toml`](rust-toolchain.toml) (`stable`, `rustfmt`, `clippy`)
- **For Linux desktop**: `pkg-config`, `libfontconfig1-dev`, `libfreetype-dev`, `libwayland-dev`, `libxkbcommon-dev`, `libdbus-1-dev`, `libsqlite3-dev`, `libgl1-mesa-dev`
- **For Windows desktop**: MSVC toolchain (Windows 10 22H2+); Inno Setup 6 (`iscc`) to build `apps/desktop/packaging/relay.iss`
- **Node 22+** and **pnpm** (`12.x`)
- **For Android**: **JDK 21**, **Android SDK 37** (`compileSdk = 37`, `targetSdk = 37`, `minSdk = 31`), Android NDK, `adb`, `cargo-ndk`, and Rust targets `aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android`

### Commands

```bash
pnpm setup          # install node deps, fetch cargo crates, generate design tokens
pnpm dev            # run desktop and Android together
pnpm dev:desktop    # run desktop dev profile (port 9438, isolated data dir)
pnpm dev:android    # build librelay_core.so + dev APK, set adb reverse 9438, launch device/emulator
pnpm build          # release builds of desktop and Android
pnpm build:desktop  # cargo build -p relay-desktop --release
pnpm build:android  # ./gradlew :app:assembleProdRelease
pnpm tokens         # regenerate scheme.json, Color.kt, and theme.slint from design-system/
pnpm test           # cargo test --workspace + Android unit tests
pnpm lint           # cargo clippy --workspace --all-targets -- -D warnings + rustfmt check
```

Dev builds run on port `9438`, announce `_relaydev._tcp`, use package ID `com.aiyu.relay.dev` ("Relay Dev"), and store data in separate dev directories so they never interfere with an installed Relay instance.

## Privacy & security

- **Call audio stays on Bluetooth**: Relay's network link carries call state and control messages only — voice audio is never transmitted over IP.
- **No cloud, no telemetry**: Zero accounts, zero analytics, zero cloud relays; all pairing and messaging happens directly over your LAN.
- **Clipboard hygiene**: Desktop clipboard sync skips copies marked sensitive by password managers so secrets stay off your phone.
- **Untrusted peer inputs**: Peer-supplied file names, paths, and URLs are sanitized (path traversal refused, downloads confined to the received-files folder, handoff restricted to `http`/`https`).
- **Safe remote execution**: Run commands are defined strictly on the desktop (phones send command IDs, never raw shell strings); remote input (1.0) will be off by default.

## Related docs

- [`development/docs/01-vision.md`](development/docs/01-vision.md) — Product vision and Apple continuity mapping
- [`development/docs/02-features.md`](development/docs/02-features.md) — KDE Connect parity table and feasibility
- [`development/docs/03-mvp.md`](development/docs/03-mvp.md) — MVP scope, non-goals, and definition of done
- [`development/docs/04-architecture.md`](development/docs/04-architecture.md) — Component boundaries and process models
- [`development/docs/05-protocol.md`](development/docs/05-protocol.md) — Discovery, frame format, and message catalog
- [`development/docs/06-security-pairing.md`](development/docs/06-security-pairing.md) — Crypto handshake, pairing, and trust model
- [`development/docs/07-calls-and-media.md`](development/docs/07-calls-and-media.md) — PipeWire Telephony (HFP) and automatic media pause
- [`development/docs/08-android.md`](development/docs/08-android.md) — Android service, permissions, Quick Settings tile, and screens
- [`development/docs/09-desktop.md`](development/docs/09-desktop.md) — Slint UI, tray, sleep/wake, and platform backends
- [`development/docs/10-design-system.md`](development/docs/10-design-system.md) — Colours, typography, shapes, and motion tokens
- [`development/docs/11-data-model.md`](development/docs/11-data-model.md) — SQLite schema and vault settings
- [`development/docs/12-decisions.md`](development/docs/12-decisions.md) — Architectural decisions (`D1–D11`) and open sign-offs (`O1–O4`)
- [`development/docs/13-research-and-sources.md`](development/docs/13-research-and-sources.md) — Verified platform claims and open spikes (`S1–S7`)
- [`development/docs/14-build-test-release.md`](development/docs/14-build-test-release.md) — Toolchain, tests, manual MVP checklist, and release plan
- [`development/TODO.md`](development/TODO.md) — Milestone roadmap and task tracking

## License

GPL-3.0-or-later. Bundled Inter font: SIL OFL 1.1. Material Symbols icons: Apache 2.0.
