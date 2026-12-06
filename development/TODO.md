# Relay: roadmap and tasks

Tick items as they land, in the same commit. Design docs: [`docs/README.md`](docs/README.md). Spikes S1–S6 are
described in [`docs/13-research-and-sources.md`](docs/13-research-and-sources.md); decisions and open sign-offs in
[`docs/12-decisions.md`](docs/12-decisions.md).

Board: GitHub project "Aiyu Dev Board" (#4), once the `aiyu-ayaan/Relay` repository exists. Planned: one
`[tracking] Relay MVP` issue with one sub-issue per milestone.

---

## M0: Research and design docs
- [x] Vision and Apple feature mapping (`01-vision.md`)
- [x] Feature parity table from the real KDE Connect plugin lists (`02-features.md`)
- [x] MVP, 1.0, later, non-goals, definition of done (`03-mvp.md`)
- [x] Architecture, repo layout, process models (`04-architecture.md`)
- [x] Protocol and message catalog (`05-protocol.md`)
- [x] Security and pairing, copied from Switchboard (`06-security-pairing.md`)
- [x] Call continuity and media pause, PipeWire Telephony research (`07-calls-and-media.md`)
- [x] Android app spec: service, CDM, tile, Your devices (`08-android.md`)
- [x] Desktop app spec: Slint, tray, backends (`09-desktop.md`)
- [x] Design system (`10-design-system.md`)
- [x] Data model (`11-data-model.md`)
- [x] Decisions D1–D9 (`12-decisions.md`)
- [x] Research log and spikes (`13-research-and-sources.md`)
- [x] Build, test and release plan (`14-build-test-release.md`)
- [x] `CLAUDE.md`, `.gitignore`, this TODO
- [x] Create the GitHub repository `aiyu-ayaan/Relay`, link it to board #4, open the tracking issue and milestone sub-issues
- [ ] Owner answers open sign-offs O1–O4

## M1: Scaffold and design tokens
- [x] Cargo workspace: `crates/relay-core`, `crates/relay-service`, `apps/desktop`; `rust-toolchain.toml`
- [x] Copy Switchboard `core/` into `relay-core`; rename labels to `relay/code`, `relay/v1`; port its tests
- [x] `design-system/gen.mjs` from Switchboard's `gen2.mjs`; seed `#7B4FD6`; emit `scheme.json`, `Color.kt`, `theme.slint`
- [x] Brand mark (logo-design skill), launcher, monochrome, tray icons
- [ ] Desktop skeleton: Slint Material window with navigation rail, `SystemTrayIcon`, `--hidden`, single instance (spike S4)
- [ ] Android skeleton: `:app`, `:ui`, `:core` (Worth layout), `RelayTheme` (MaterialExpressiveTheme, dynamic colour), strings only in `:ui`
- [ ] `cargo-ndk` Gradle task builds `librelay_core.so`; JNI smoke test
- [ ] `run.sh` (build, install, launch), debug APK builds, desktop runs on Linux and Windows

## M2: Link: pairing, discovery, always-on
- [ ] Desktop: identity in keychain, SQLite store and migrations, axum wss server on 9437/9438, mDNS `_relay._tcp`
- [ ] Desktop: pairing dialog (QR and code, 5 min, 5 attempts), Devices page, Forget, `revoked`
- [ ] Android: vault, Add a computer (found list, Scan QR, Enter code), handshake via JNI, `hello` capabilities
- [ ] Android: `RelayService` (`connectedDevice` FGS), boot and update receivers, reconnect backoff and triggers (spike S3)
- [ ] Android: `RelayTile` toggle, Your devices screen, device detail, onboarding with battery exemption
- [ ] Desktop: tray toggle mirrors the tile, sleep/wake reconnect, autostart
- [ ] Ping, battery state, low-battery notification

## M3: Notifications, clipboard, share, handoff
- [ ] Notification listener, per-app allow list, `notif.*` messages, desktop notifications with reply and dismiss
- [ ] Clipboard sync (desktop watcher, phone tile and notification action)
- [ ] Share: binary chunks, resume, name cleaning, Files pages on both sides, Android share target and direct share
- [ ] Handoff: "Open on computer", tray "Send current link"

## M4: Media and contacts
- [ ] Desktop MPRIS / GSMTC backends (port Switchboard `system/`), `media.*` both ways, artwork
- [ ] Android media sessions through the listener, Media remote screen
- [ ] Contacts sync (vCard bundle, revision, normalized numbers)

## M5: Calls (Linux)
- [ ] Spike S1: `call_probe` example proves Answer, Dial, Activate and move to phone on real hardware
- [ ] Guided Bluetooth bonding (`call.bt`, discoverable, `createBond`, passkey shown in both apps)
- [ ] Companion Device association on the bonded computer; presence wakes the service
- [ ] PipeWire Telephony backend (`zbus`): AGs, calls, `RejectSCO` management, fix-it card when missing
- [ ] `TelephonyCallback` state to `telephony.state`; merge with D-Bus call objects
- [ ] Call toast, call bar, Phone page (dialer, contacts search), default device switching and restore
- [ ] "Continue on computer" notification action on Android (`call.handoff`)
- [ ] Media pause on call: pause, lower volume, or nothing; resume only what Relay paused
- [ ] Call history table on desktop

## M6: Find, commands, lock
- [ ] Ring my phone (alarm stream, works on silent), ring this computer
- [ ] Commands page on desktop, `cmd.list` / `cmd.run`, Run commands screen on Android, Lock

## M7: MVP polish and checks
- [ ] Permission chips and fix-it cards everywhere
- [ ] Reduced motion, accessibility, narrow screen and large font passes
- [ ] Manual MVP checklist (`14-build-test-release.md` §3) on a real phone and a Linux laptop

## M8: Release
- [ ] GitHub Actions: Rust checks, Android build, release markers, signed APK, AppImage, `.deb`, MSI
- [ ] In-app update (Android) from GitHub Releases
- [ ] Battery and memory measurements recorded (targets in `01-vision.md`)
- [ ] `0.1.0-alpha.1`

## 1.0: KDE Connect parity
- [ ] SMS (read threads, send)
- [ ] Connectivity report
- [ ] System volume
- [ ] Remote input (off by default; RemoteDesktop portal on Wayland)
- [ ] Presenter mode
- [ ] Browse phone files
- [ ] Screensaver inhibit, proximity state
- [ ] Spike S2, then Windows call continuity if it succeeds

## Later
- [ ] Phone screen and app mirroring (not MVP, by the owner's request)
- [ ] Continuity camera (phone as webcam)
- [ ] Virtual monitor, drawing tablet, share input devices
- [ ] Auto unlock (spike S5), instant hotspot helper, photo offers, clipboard history
- [ ] macOS desktop
