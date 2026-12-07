# Relay: roadmap and tasks

Tick items as they land, in the same commit. Design docs: [`docs/README.md`](docs/README.md). Spikes S1–S7 are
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
- [x] Cargo workspace: `crates/relay-core`; `rust-toolchain.toml`
- [x] Copy Switchboard `core/` into `relay-core`; rename labels to `relay/code`, `relay/v1`; port its tests
- [x] `design-system/gen.mjs` from Switchboard's `gen2.mjs`; seed `#7B4FD6`; emit `scheme.json`, `Color.kt`, `theme.slint`
- [x] Brand mark (logo-design skill), launcher, monochrome, tray icons
- [x] Desktop skeleton: Slint window (own M3 components, D11) with navigation rail, `SystemTrayIcon`, `--hidden`, single instance (spike S4)
- [x] Android skeleton: modules by responsibility (D10), `RelayTheme` (MaterialExpressiveTheme, dynamic colour), strings only in `:core:strings`
- [x] `cargo-ndk` Gradle task builds `librelay_core.so` (JNI used live by the handshake; no separate smoke test yet)
- [ ] `pnpm dev` / `dev:desktop` / `dev:android` done (Windows `gradlew.bat` wrapper via `apps/android/scripts/gradle.mjs`, `.gitattributes`); debug APK builds; desktop on Linux done; Windows desktop backends landed (autostart `HKCU\...\Run`, `WM_POWERBROADCAST` sleep/wake watcher, named-pipe single instance, WinRT toast with unpackaged AUMID, Windows virtual adapter filter, `Relay`/`Relay-dev` data dir, release GUI subsystem) — real Windows hardware/UI manual smoke test still open (not run on Windows yet)

## M2: Link: pairing, discovery, always-on
- [x] Desktop: identity in keychain, SQLite store and migrations, axum wss server on 9437/9438, mDNS `_relay._tcp`
- [x] Desktop: pairing dialog (QR and code, 5 min, 5 attempts), Devices page, Forget, `revoked`
- [x] Android: vault, Add a computer (found list, Scan QR, Enter code), handshake via JNI, `hello` capabilities
- [x] Android: `RelayService` (`connectedDevice` FGS), boot and update receivers, reconnect backoff and triggers (spike S3: emulator FGS/tile/reconnect verified; real-device `BOOT_COMPLETED` FGS still open)
- [x] Android: `RelayTile` toggle, Your devices screen, device detail, onboarding with battery exemption
- [x] Desktop: tray toggle mirrors the tile, sleep/wake reconnect, autostart
- [x] Ping, battery state, low-battery notification
- [x] Dev/prod separation: Android `dev`/`prod` flavors (`.dev` id, "Relay Dev", 9438, `_relaydev._tcp`); desktop dev profile announces `_relaydev._tcp` and titles itself "Relay Dev"
- [x] Persistence on the emulator: link survives swipe-away, process kill (`START_STICKY`, back in ~5 s), desktop restart, and reboot (FGS from `BOOT_COMPLETED` without opening the app)

### M2 open bugs and checks (see `HANDOFF.md`)
- [x] **Android 17 local network permission (spike S7, emulator pass)**: declared `ACCESS_LOCAL_NETWORK`, requested in onboarding (API 37+), `Discovery.acquire()` gated when denied, M3 fix-it card in Add a computer, refusal surfaced on LAN denial (real-phone Wi-Fi check still open below)
- [ ] Pair a **real phone over Wi-Fi** (QR, code, found list) with `ACCESS_LOCAL_NETWORK` granted and denied (spike S7); emulator pairing goes through `127.0.0.1` and proves nothing about LAN access
- [ ] Verify `RelayService` `connectedDevice` FGS start from real `BOOT_COMPLETED` on Android 15+ hardware (spike S3) and StatusNotifier tray host on a desktop session
- [x] Re-test wrong-code path after the `onClosing` fix (verified: fails in <2 s with wrong-code error)
- [x] Re-test code field after the `VisualTransformation` fix (verified: `NT5YCKS3U2D3` renders as `NT5Y-CKS3-U2D3`)
- [x] Successful pair on the emulator (typed code and QR URI), desktop DeviceCard screenshots (online with battery chip, low-battery alert, offline, Paused banner, ConfirmDialog, after Forget)
- [x] Android screenshots: light, dark, font scale 1.5, onboarding after `pm clear`, local-network fix-it card, detail sheet, Settings
- [x] Commit, update board issues #2/#3 scope boxes (kept In Progress pending push and real-hardware checks)

## M3: Notifications, clipboard, share, handoff
- [x] Notification listener (`:core:listener`), `notif.*` messages, toolbar bell and panel with dismiss, actions and inline reply, desktop popups; access asked after pairing and in Settings (emulator-verified: live post, dismiss, SMS reply, access off/on)
- [x] Per-app allow list (default allow-all with per-app opt-out, Settings › Allowed apps with search and All/Allowed/Muted filters, listener filtering) and notification icons (bounded 64 px PNGs from the phone, decoded off the UI thread on the desktop for the panel and popups); emulator-verified: icons in the panel, muting Shell hides its notifications
- [ ] Spike S9: notification icons and allow list on real phones
- [x] Clipboard sync, text (`clip.set`): desktop XFixes watcher sends every copy, tray "Send clipboard to phone"; phone notification action and Send clipboard tile through a one-frame activity (emulator-verified both ways with host clipboard sharing off, tile included). Images wait for share
- [x] Share: sealed binary chunks with an 8 MiB window, resume after a drop, name cleaning, desktop Files page (system file chooser; Slint has no external drop), Android share target and direct share, Downloads/<app> on the phone (emulator-verified: 20 MB phone to desktop, 30 MB and 100 MB desktop to phone with a pause at 40 MB, all byte-identical)
- [x] Android Files screen (transfer history in `transfers.json`); phone-side cancel; received-file resume across an app restart (emulator-verified: 100 MB desktop to phone, app process killed at 38 MB, resumed from 40 MB, sha256 match; phone to desktop cancel removes the desktop's partial; Clear finished; light, dark, 1.5x)
- [x] Verified on the emulator: cancel an active desktop-to-phone receive (stopped at 8 MB, no pending Downloads entry left), and cancel a waiting receive with Relay off, then turn it on (re-offer declined, no new download)
- [ ] Desktop Files page: a send the phone cancelled or declined disappears instead of showing as cancelled. Labels landed (Cancelled, Cancelled on the phone, Declined by the phone; unit-tested); the disappearance is not reproduced or explained yet (only a fresh `start` removes a row): check on the emulator
- [x] Handoff: "Open on computer" share entry, link opens in the desktop browser (http/https only), other shared text to the desktop clipboard (emulator-verified)
- [ ] Tray "Send current link" (needs the browser's current URL; the clipboard already carries copied links; the browser extension idea below fixes it)
- [x] Photos: recent photos grid with live thumbnails, click to save into the received-files folder and open (`photos.*`, chunked and paced; emulator-verified with a 5 MB photo, byte-identical)

## M4: Media and contacts
- [x] Desktop MPRIS backend: players sent to every online phone on signals only (`NameOwnerChanged`, `PropertiesChanged`, `Seeked`, debounced 200 ms), `file://` artwork downscaled to 256 px JPEG, `media.cmd` limited to players Relay sent, a phone "play" drops the player from the call-paused set (emulator-verified with VLC: live title, artwork and position, pause, seek while paused, play, quit)
- [x] http(s) cover art: public addresses only (resolver drops private, loopback, link-local, CGNAT and mapped forms; no redirects; 5 s; 8 MiB), fetched on its own thread (unit-tested; live fetch of a public PNG and refusal of localhost and 169.254.169.254 checked; not yet seen on the phone with a real browser player)
- [ ] Windows GSMTC players
- [x] Android media sessions through the listener (`:feature:media`), desktop Media page with live position, artwork and controls (emulator-verified with YouTube: live, pause, play, seek)
- [x] Android Media remote screen for desktop players (device card Media button)
- [x] Media remote: show the computer as offline when its link drops while the screen is open (emulator-verified: desktop stopped and restarted with the screen open, light and dark)
- [ ] Contacts sync (vCard bundle, revision, normalized numbers)

## M5: Calls (Linux)
- [ ] Spike S1: `call_probe` example proves Answer, Dial, Activate and move to phone on real hardware
- [ ] Guided Bluetooth bonding (`call.bt`, discoverable, `createBond`, passkey shown in both apps)
- [ ] Companion Device association on the bonded computer; presence wakes the service
- [ ] PipeWire Telephony backend (`zbus`): AGs, calls, `RejectSCO` management, fix-it card when missing. Started: `telephony.rs` (`ready`, `continue_here`), banner Answer here / Continue here and a Bluetooth hint; untested, needs PipeWire 1.4+ and a real phone (S1)
- [x] Live call state to the desktop (`calls.state`, `PhoneStateListener` with number and contact name); emulator-verified
- [x] Merge `calls.state` with D-Bus `Call1` objects: signal-driven watcher on `org.pipewire.Telephony` (ObjectManager, PropertiesChanged, owner changes), pure `merge` (phone wins, Bluetooth fills the caller id, Bluetooth alone keeps the call when the link is down; unit-tested). The call window and media pause follow the merged call. Checked against a fake Telephony service on the session bus (call window opens and closes); *verify* with PipeWire 1.4+ and a real phone (S1)
- [ ] Call toast, call bar, Phone page (dialer, contacts search), default device switching and restore
- [x] "Continue on computer" notification action on Android (`calls.handoff`): quiet ongoing-call notification while offhook with a computer online; the desktop runs Continue here (emulator-verified: fake call, action tap reaches the desktop, notification clears on hang-up; the audio move itself needs S1)
- [x] Call banner on the desktop: Answer on phone, Decline, Hang up (`calls.cmd`), timer, popup; emulator-verified
- [x] Calls over Bluetooth without system settings: `calls.bt` / `calls.bt_status`, desktop Set up (guided bonding), "Connect for calls automatically" (HFP only via BlueZ `ConnectProfile`), A2DP dropped from phones so phone media stays on the phone. Builds and unit-tested; *verify* on a real phone (S1)
- [x] App calls (WhatsApp etc.) ring in the desktop call window from call-style notifications; Answer / Decline / Hang up fire the notification's actions (`calls.state.app`). *verify* per app (S15)
- [x] Call window: own always-on-top window in the top-right corner, no focus steal, main window no longer raised (X11-verified on GNOME; Wayland placement is the compositor's)
- [x] Media pause on call (MPRIS): pause on ringing/offhook, resume only what Relay paused, 2 s after idle; verified with VLC
- [x] Media pause setting (pause, lower volume, nothing): Settings › Calls › Media during calls, `call_media` meta key; lower falls back to pause for players that ignore `Volume` (Chromium); verified with VLC and Chromium
- [ ] Media pause on Windows (GSMTC)
- [x] Phone page: live recent calls (`calls.recent`, call-log observer, no polling) and a dialer that rings on the phone (`calls.dial`, digits and leading `+` only); emulator-verified both ways
- [ ] Spike S8: `placeCall` with the app swiped away and on real phones

## M6: Find, commands, lock
- [x] Ring my phone (alarm stream, works on silent), ring this computer (emulator-verified both ways, stop from either side)
- [x] Control page on desktop (commands stored in SQLite), `cmd.list` / `cmd.run`, Control screen on Android (emulator-verified: list arrives, run creates the file, feedback both sides)
- [ ] Lock: `lock.now` wired with a session fallback; not run against the real session yet (Windows `LockWorkStation` and `PlaySoundW` build only in CI)

## M7: MVP polish and checks
- [x] Android shared-element transitions: onboarding to Your devices, FAB container transform, pairing option cards (emulator-recorded at 1x and 3x)
- [x] Android shared axis X for hierarchical screens (gear no longer morphs into Settings) and predictive back on every destination (emulator-verified gesture preview)
- [x] Permission chips and fix-it cards: `FixItCard` / `PermissionChip` in `:core:designsystem`; Your devices card for always-on grants, chips on the computer card for feature grants, Add a computer card on the shared component (emulator-verified: revoke and grant each of contacts, photos, battery, notification access, local network; light, dark, 1.5x at 320 dp)
- [ ] Reduced motion, accessibility, narrow screen and large font passes
- [ ] Manual MVP checklist (`14-build-test-release.md` §3) on a real phone and a Linux laptop

## M8: Release
- [ ] GitHub Actions: Rust checks, Android build, release markers, signed APK, AppImage, `.deb`, MSI (Windows + Linux verification CI landed in `.github/workflows/ci.yml`; release packaging still open)
- [x] In-app update (Android) from GitHub Releases: Settings > Updates and a start prompt, channels, FileProvider handoff to the installer (emulator-verified with a faked older version: prompt, download, installer; #28)
- [x] In-app update (desktop) from GitHub Releases: Settings > Updates, 12-hour check and notification, Linux binary swap and restart, Windows silent installer with relaunch (#29; Windows path verified by CI build only)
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
- [ ] Auto-copy one-time codes from phone notifications (desktop-side detection over `notif.posted`)
- [ ] Insert from phone: desktop asks for a photo or document scan, file returns over `share.*` (spike S11)
- [ ] "Send to phone" in Nautilus/Dolphin and Windows Send To (`relay --send`, single-instance channel)
- [ ] Clipboard images over `share.*`
- [ ] Lock the computer when the phone leaves (with proximity, spike S13)
- [ ] Desktop battery on the phone and a Glance widget for Your devices
- [ ] Wake-on-LAN from the device card and tile (spike S14)
- [ ] Phone ringer and volume from the tray (spike S12)
- [ ] Spike S2, then Windows call continuity if it succeeds

## Phone apps and mirroring (D12)
- [x] Spike S6: per-app windows need `ACTIVITY_EMBEDDING`; single-app capture and SAW launch instead
- [x] App list: phone sends launcher apps and icons, desktop Apps page with search
- [x] Open an app on the phone from the desktop (`SYSTEM_ALERT_WINDOW` grant; Android Settings row "Open apps from your computer"). Verified on the API 37 emulator, grant off and on
- [x] View-only mirroring: `MediaProjection` + `MediaCodec` H.264, binary chunks, desktop decode window (OpenH264). Verified on the API 37 emulator: whole screen, consent turned down, Share again, app tile opens the app in the window, closing stops the phone, idle CPU 0 %
- [ ] Mirroring on real phones (S6): encoder limits per OEM, the whole-screen-only dialog on OEM skins, rotation (the video keeps the size it started with)
- [ ] Mouse and keyboard control through an `AccessibilityService`, off by default

## Later
- [ ] Continuity camera (phone as webcam)
- [ ] Virtual monitor, drawing tablet, share input devices
- [ ] Auto unlock (spike S5), instant hotspot helper, photo offers, clipboard history
- [ ] Browser extension "Send tab" (native messaging host)
- [ ] Do Not Disturb sync (spike S12), share Wi-Fi networks (spike S14)
- [ ] macOS desktop
