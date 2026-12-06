# Relay: build, test and release

## 1. Toolchain

| Part | Tools |
|---|---|
| Rust | stable, pinned in `rust-toolchain.toml`; `cargo fmt`, `cargo clippy -D warnings` |
| Android | JDK 21, Android Gradle Plugin and Kotlin versions copied from Worth's `gradle/libs.versions.toml`; `cargo-ndk` for `relay-core` (arm64-v8a, armeabi-v7a, x86_64) |
| Linux runtime deps | PipeWire ≥ 1.4 with WirePlumber, BlueZ 5, a Secret Service provider (GNOME Keyring or KWallet), a StatusNotifierItem host |
| Windows | MSVC toolchain, Windows 10 22H2+; Android Gradle wrapper invoked via `apps/android/scripts/gradle.mjs` (`gradlew.bat` on Windows, `./gradlew` on POSIX) |

## 2. Commands

Node 22+ and pnpm drive every app from the root (`package.json`, `pnpm-workspace.yaml`); each app's
`package.json` holds its own `dev` and `build`, and `apps/android/scripts/gradle.mjs` dispatches to `gradlew.bat` on
Windows or `./gradlew` on POSIX (`.gitattributes` keeps `*.bat` as CRLF and source/shell files as LF).

```bash
pnpm setup              # pnpm install, cargo fetch, regenerate tokens
pnpm dev                # every app in dev mode at once (desktop on 9438, Android installed and launched)
pnpm dev:desktop        # cargo run -p relay-desktop -- --dev  (port 9438, data in relay-dev/)
pnpm dev:android        # build, install, adb reverse 9438, launch on the connected device or emulator
pnpm build              # release builds of every app
pnpm tokens             # design-system/gen.mjs: scheme.json, Color.kt, theme.slint
pnpm test               # cargo test --workspace, then Android unit tests
pnpm lint               # clippy -D warnings and rustfmt check
```

The underlying commands, for when pnpm is not wanted:

```bash
cargo build -p relay-desktop                       # desktop app, binary target/debug/relay
cargo run -p relay-desktop -- --dev                # dev profile (or RELAY_PROFILE=dev)
cargo test --workspace                             # core crypto vectors, protocol, store, transfer logic
cd apps/android && ./gradlew :app:assembleDevDebug # dev flavor: .dev id, "Relay Dev", 9438, _relaydev._tcp
cd apps/android && ./gradlew testDebugUnitTest
```

Desktop environment overrides: `RELAY_PORT`, `RELAY_DATA_DIR`, `RELAY_NO_KEYCHAIN=1` (key kept in the data dir,
for tests and CI), `RELAY_THEME=light|dark`. Test the desktop app on the real session display (`pnpm dev:desktop`),
not a virtual one: tray, keychain, notifications and window manager behaviour only show up there.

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
- CI (`.github/workflows/ci.yml`): runs on both `ubuntu-latest` and `windows-latest` (`cargo fmt --all --check`,
  `cargo clippy --workspace --all-targets -- -D warnings`, `cargo test --workspace`, `cargo build -p relay-desktop`,
  `node --check` on workspace scripts, and `pnpm tokens` freshness verification via `git diff --exit-code`), plus
  Android unit tests (`pnpm --filter relay-android test` with JDK 21 and `cargo-ndk`) on `ubuntu-latest`.

**Manual checklist (MVP)** — run on a real phone and desktop (Linux and Windows) before each release; record results
in the release PR. Note: the Windows desktop backends and scripts are implemented and verified in CI/cross-checks,
while real Windows hardware/UI manual smoke testing remains open (not run on a Windows machine yet).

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

Automated in `.github/workflows/release.yml` using commit-subject markers at the start of a commit on `master`
(`!alpha`, `!beta`, `!stable`, `!fix`, `!feat`, `!major`, or `!patch` to rebuild the current release in place; an
optional scope such as `!alpha(android)` or `!fix(desktop)` limits which targets are built). Version calculation
lives in `scripts/release-version.mjs` and version bumping in `scripts/set-version.mjs`.

1. Pushing a release marker opens (or updates) a release PR that bumps `version` and `build` in `package.json`,
   updates `Cargo.toml`, records targets in `.github/release-targets`, and prepends a `CHANGELOG.md` entry.
2. Merging that PR builds and publishes all artifacts to a GitHub Release once every job succeeds:
   - **Linux desktop**: `Relay-<version>-linux-x86_64.tar.gz` (built on `ubuntu-24.04` with a `GLIBC_2.39` ceiling check; installed per-user via `scripts/install-linux.sh`)
   - **Windows desktop**: `Relay-<version>-Setup.exe` (per-user Inno Setup installer built from `apps/desktop/packaging/relay.iss`)
   - **Android**: `Relay-<version>.apk` (signed `:app:assembleProdRelease` APK using repository secrets `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD`)

Versions follow SemVer, starting at `0.1.0-alpha.1`.
