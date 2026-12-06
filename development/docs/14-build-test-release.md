# Relay: build, test and release

## 1. Toolchain

| Part | Tools |
|---|---|
| Rust | stable, pinned in `rust-toolchain.toml`; `cargo fmt`, `cargo clippy -D warnings` |
| Android | JDK 21, Android Gradle Plugin and Kotlin versions copied from Worth's `gradle/libs.versions.toml`; `cargo-ndk` for `relay-core` (arm64-v8a, armeabi-v7a, x86_64) |
| Linux runtime deps | PipeWire ≥ 1.4 with WirePlumber, BlueZ 5, a Secret Service provider (GNOME Keyring or KWallet), a StatusNotifierItem host |
| Windows | MSVC toolchain, Windows 10 22H2+ |

## 2. Commands (once the code exists)

```bash
cargo build -p relay-desktop                       # desktop app, binary target/debug/relay
RELAY_PROFILE=dev cargo run -p relay-desktop       # dev profile (port 9438, separate data dir)
cargo test --workspace                             # core crypto vectors, protocol, store, transfer logic
cd apps/android && ./gradlew :app:assembleDebug    # debug APK (dials 9438)
cd apps/android && ./gradlew :core:testDebugUnitTest
```

Emulator testing (as Switchboard): `adb reverse tcp:9438 tcp:9438`, then pair with the QR address replaced by
`127.0.0.1`. Calls cannot be tested on an emulator: they need a real phone and Bluetooth.

## 3. Tests

**Automated**

- `relay-core`: handshake vectors (pair QR, pair code, resume, wrong PSK, replay, reorder), shared with the Android
  JNI tests so both sides prove the same bytes.
- `relay-service`: protocol encode/decode round trips; transfer resume and name cleaning (`..`, reserved names,
  collisions); pause/resume bookkeeping for media (only resume what Relay paused); number validation for `Dial`.
- Platform backends behind traits with fakes, so feature logic is tested without D-Bus.
- Android: handler unit tests with fake links; Room migration tests.

**Manual checklist (MVP)** — run on a real phone and a Linux laptop before each release; record results in the
release PR.

1. Pair by QR; forget; pair by code; wrong code 5 times locks the secret.
2. Reboot the laptop: phone reconnects within 10 s of login. Toggle airplane mode on the phone: reconnects.
3. Tile off: notification gone, desktop shows "Paused on phone". Tile on: reconnects. Tray toggle mirrors it.
4. Notification from a messaging app shows on desktop; reply from desktop arrives; dismiss on either side syncs.
5. Copy text on desktop: appears on phone clipboard. Tile/notification "Send clipboard" works phone to desktop.
6. Share a 2 GB file both ways; kill Wi-Fi mid-way; it resumes.
7. Media: control Spotify on desktop from phone and phone's player from desktop.
8. Music playing on desktop (Spotify and a YouTube tab). Incoming call: both pause; toast shows the contact name.
9. Answer on desktop: two-way audio. Move to phone. Continue on computer from the phone notification. Hang up:
   music resumes; a player the user paused during the call stays paused.
10. Place a call from the desktop dialer. Decline a call from the desktop.
11. Ring my phone on silent: it rings. Ring this computer from the phone.
12. Run a command and Lock from the phone.
13. Battery: low-battery notification on desktop at 15 %.
14. Idle 8 hours overnight with the screen off: Android battery use under 2 %; desktop RSS under 40 MB.

## 4. Release

Same marker flow as Switchboard (`!alpha`, `!beta`, `!stable` at the start of a commit subject on `master` opens a
release PR; merging builds and publishes). Artifacts: signed APK, AppImage, `.deb`, MSI. Changelog in
`CHANGELOG.md`. Versions follow SemVer, starting at `0.1.0-alpha.1`. The workflow files are written in M8.
