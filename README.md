<p align="center">
  <img src="design-system/brand/app-icon.svg" alt="Relay logo" width="96" />
</p>

# Relay

<p align="center">
  <b>Your phone and your computer, one continuity layer.</b><br>
  Notifications, clipboard, file sharing, media control, and cellular call continuity over Bluetooth HFP — built with Rust (Slint) and native Android (Jetpack Compose, Material 3 Expressive).
</p>

<p align="center">
  <a href="https://github.com/aiyu-ayaan/Relay/commits/master"><img src="https://img.shields.io/github/last-commit/aiyu-ayaan/Relay/master" alt="Last commit" /></a>
  <img src="https://img.shields.io/badge/Desktop-Rust%20%2B%20Slint-B7410E?logo=rust&logoColor=white" alt="Rust + Slint" />
  <img src="https://img.shields.io/badge/Android-12%2B%20(SDK%2037)-3DDC84?logo=android&logoColor=white" alt="Android 12+" />
  <img src="https://img.shields.io/badge/Compose-Material%203%20Expressive-6C47BA?logo=jetpackcompose&logoColor=white" alt="Material 3 Expressive" />
  <img src="https://img.shields.io/badge/transport-LAN%20%2B%20Bluetooth%20HFP-0f766e" alt="LAN and Bluetooth HFP only" />
  <img src="https://img.shields.io/badge/license-GPL--3.0--or--later-494550" alt="GPL-3.0-or-later" />
</p>

---

Relay brings KDE Connect-class phone-to-computer integration together with Apple-style continuity, centered on **continuing a cellular phone call on the computer over Bluetooth HFP** while automatically pausing desktop media playback.

**No cloud, no account, no plaintext side channels.** Every device holds an Ed25519 identity key, pairs over your local network via QR code or a 12-character code, and exchanges encrypted frames (`ChaCha20-Poly1305`) through a shared Rust core (`relay-core`) compiled natively for desktop and via JNI for Android.

> **Current status (M1 + M2 foundation):** Discovery, mutual pairing (QR & code), encrypted WebSocket transport, always-on Android foreground service + Quick Settings tile, desktop tray + autostart + sleep/wake reconnect, bidirectional Ping, and live battery status with low-battery alerts are implemented and verified on Linux desktop + Android 17 emulator. Real-phone Wi-Fi and M3–M8 features are tracked in [`development/TODO.md`](development/TODO.md).

## Highlights

- **Encrypted local link (`relay-core`)**: Ed25519 device identities, X25519 pairing key exchange with 5-minute / 5-attempt rate limiting, mutual fingerprint verification, and `ChaCha20-Poly1305` AEAD framing over TLS 1.3 WebSockets (`9437`, dev profile `9438`).
- **Zero-config discovery & flexible pairing**: `_relay._tcp` mDNS discovery, camera QR scanning (CameraX + ML Kit), grouped 12-character code entry, manual IP fallback, and Android 17 `ACCESS_LOCAL_NETWORK` handling with a non-blocking fix-it card (`*verify*` on real hardware, [S7](development/docs/13-research-and-sources.md)).
- **Always-on background connectivity**:
  - **Android**: `RelayService` (`connectedDevice` foreground service), Quick Settings `RelayTile` toggle, `BootReceiver` (boot & app-update restore, `*verify*` on real hardware [S3](development/docs/13-research-and-sources.md)), network/resume/mDNS reconnect triggers, and Keystore AES-GCM vault.
  - **Desktop**: `SystemTrayIcon` (online / searching / paused), `--hidden` XDG autostart (`.desktop`), `org.freedesktop.login1` `PrepareForSleep` wake probe, and single-instance window handoff.
- **Bidirectional Ping & live battery**: Send and acknowledge RTT pings from either device with snackbar / desktop / Android notification feedback, plus live Android battery percentage, charging status, and desktop low-battery (`≤15%` discharging) alerts via `org.freedesktop.Notifications`.
- **Unified Material 3 Expressive design system**: [`design-system/gen.mjs`](design-system/gen.mjs) generates [`scheme.json`](design-system/scheme.json), Android [`Color.kt`](apps/android/core/designsystem/src/main/java/com/aiyu/relay/core/designsystem/theme/Color.kt), and desktop [`theme.slint`](apps/desktop/ui/theme.slint) from a single seed (`#7B4FD6`) alongside the Baton brand mark.
- **Planned roadmap (M3–1.0)**: Notification mirroring with inline reply, clipboard sync, chunked file sharing, link handoff (`M3`), MPRIS/GSMTC media control and contacts sync (`M4`), Linux PipeWire Telephony Bluetooth HFP call continuity (`M5`), ring-my-phone / run commands / lock (`M6`), and KDE Connect 1.0 parity (SMS, remote input, presenter mode).

## App surfaces & navigation

Android uses Compose Navigation across onboarding, device management, pairing, and settings; Desktop uses a responsive Slint `AppWindow` with a collapsible navigation rail and tray integration:

<p align="center">
  <img src="docs/surfaces-and-flow.svg" alt="Relay app surfaces and navigation" />
</p>

| Platform | Surface | Role |
|---|---|---|
| **Android** | **Onboarding** (`OnboardingScreen`) | Intro flow, `POST_NOTIFICATIONS` + `ACCESS_LOCAL_NETWORK` (API 37+) prompt, battery optimization exemption |
| **Android** | **Your devices** (`DevicesScreen`) *(Start)* | Device cards with icon+text status pills, Ping `FlowRow`, `DetailSheet` (fingerprints, battery sharing, Forget), ExtendedFAB |
| **Android** | **Add a computer** (`PairingRoute`) | mDNS discovered list with API 37+ fix-it card, CameraX + ML Kit `ScanScreen`, and grouped 12-char `Enter code` |
| **Android** | **Settings** (`SettingsScreen`) | Material You dynamic colour toggle, Background & permissions section, app version |
| **Desktop** | **Devices** (`DevicesPage`) *(Start)* | Online/offline `DeviceCard`s with battery/charging/low-battery chips, `Ping`, `Forget` (`ConfirmDialog`), Paused banner, `PairingDialog` (QR + code) |
| **Desktop** | **Settings** (`SettingsPage`) | `Start at login` XDG autostart toggle, `System` / `Light` / `Dark` theme picker, device name & key fingerprint |
| **Desktop** | **Phone / Notif / Files / Media** | Placeholder `SoonPage` tabs wired into the navigation rail for M3–M5 |

## Architecture

Relay separates platform UI from shared networking, persistence, and cryptography (`CLAUDE.md` decision D10):

<p align="center">
  <img src="docs/architecture.svg" alt="Relay cross-device architecture and module layout" />
</p>

- **Shared Rust crates (`crates/`)**:
  - **`relay-core`**: Ed25519/X25519 crypto, `ChaCha20-Poly1305` frame cipher, and protocol types — compiled as an `rlib` for desktop and a `cdylib` (`librelay_core.so`) via `cargo-ndk` for Android.
  - **`relay-store`**: SQLite store and migrations, OS keychain device identity, and persisted `autostart` / `theme` settings.
  - **`relay-link`**: `axum` + `rustls` WSS server (`9437` / dev `9438`), mDNS (`_relay._tcp`), pairing state machine, ping/pong RTT, and `on_wake()` recovery.
  - **`relay-feature` & `crates/features/<name>`**: Trait boundary for modular features (currently `battery`).
  - **`relay-service`**: Combines store, link, sleep watcher, XDG autostart, and active features for the desktop process.
- **Desktop app (`apps/desktop`)**: Rust + Slint (`AppWindow`), system tray (`SystemTrayIcon`), `org.freedesktop.Notifications` alerts, and `UiCommand` / `ServiceEvent` channels separating the UI thread from Tokio. All user-visible strings live in `apps/desktop/ui/*.slint` via `@tr()`.
- **Android app (`apps/android`)**: Modular Gradle workspace (`:app`, `:core:{strings,designsystem,model,native,data,link}`, `:feature:{devices,pairing,onboarding,settings,battery}`). Features depend only on `:core/*` modules, never on each other; all strings live exclusively in `:core:strings` (enforced by Gradle task `checkStringsOnlyInCoreStrings`).

For full diagrams and protocol frame specs, see [`development/docs/04-architecture.md`](development/docs/04-architecture.md) and [`development/docs/05-protocol.md`](development/docs/05-protocol.md).

## Permissions explained

Android requests permissions in context ([`08-android.md`](development/docs/08-android.md) §3). Denied permissions disable only the gated capability and never block the rest of the app:

| Permission | Asked when | Purpose |
|---|---|---|
| `INTERNET` / network state | Install | Local encrypted WebSocket link (`9437` / `9438`) and mDNS discovery |
| `FOREGROUND_SERVICE_CONNECTED_DEVICE` | Active link | Keep `RelayService` alive while linked without `dataSync` time limits (*verify* [S3](development/docs/13-research-and-sources.md)) |
| `POST_NOTIFICATIONS` *(API 33+)* | Onboarding / Settings | Foreground service notification, incoming pings, and future notifications/files |
| `ACCESS_LOCAL_NETWORK` *(API 37+)* | Onboarding / Add a computer | NSD discovery and LAN connects on Android 17+ (*verify* on real hardware, [S7](development/docs/13-research-and-sources.md)) |
| `CAMERA` *(Optional)* | Tapping Scan QR | Scan pairing QR code displayed by desktop |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Onboarding / Settings | Reliable background connection and reconnect across Doze |
| `RECEIVE_BOOT_COMPLETED` | System broadcast | Restart `RelayService` after device reboot or app update (*verify* [S3](development/docs/13-research-and-sources.md)) |

## Development & build

### Prerequisites

- **Rust** toolchain pinned by [`rust-toolchain.toml`](rust-toolchain.toml) (`stable`, `rustfmt`, `clippy`) + `cargo-ndk` (for Android JNI builds)
- **Node 22+** and **pnpm** (`12.x`)
- **Android SDK 37** (`compileSdk = 37`, `targetSdk = 37`, `minSdk = 31`), **JDK 17+**, and `adb`

### Commands

```bash
pnpm setup          # install node deps, fetch cargo crates, generate design tokens
pnpm dev            # run desktop and Android together
pnpm dev:desktop    # run desktop dev profile (port 9438, isolated data dir)
pnpm dev:android    # build librelay_core.so + APK, set adb reverse 9438, launch emulator
pnpm tokens         # regenerate scheme.json, Color.kt, and theme.slint from design-system/
pnpm test           # cargo test --workspace + Android unit tests
pnpm lint           # cargo clippy --workspace --all-targets -- -D warnings + rustfmt check
```

Dev builds run on port `9438`, use package ID `com.aiyu.relay.dev`, and store data in separate dev directories so they never interfere with an installed Relay instance.

## Privacy & security

- **Call audio stays on Bluetooth**: Relay's network link carries call state and control messages only — voice audio is never transmitted over IP.
- **No cloud, no telemetry**: Zero accounts, zero analytics, zero cloud relays; all pairing and messaging happens directly over your LAN.
- **Untrusted peer inputs**: Peer-supplied file names, paths, and URLs are sanitized (path traversal refused, downloads confined to the received-files folder).
- **Safe remote execution**: Run commands (M6) are defined strictly on the desktop (phones send command IDs, never raw shell strings); remote input (1.0) is off by default.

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
