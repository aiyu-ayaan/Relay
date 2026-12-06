# Relay

Your phone and your computer, one continuity layer. Notifications, clipboard, files, media and remote input like
KDE Connect, plus Apple-style continuity: continue a cellular call on the computer over Bluetooth, with music
pausing on its own.

- `apps/desktop`: Rust and Slint desktop app with a tray (binary `relay`).
- `apps/android`: native Kotlin and Jetpack Compose app.
- `crates/`: shared protocol, crypto, link, store and one crate per feature.

## Get started

You need Rust (pinned by `rust-toolchain.toml`), Node 22+ with pnpm, and for Android the Android SDK, JDK 21 and
`cargo-ndk`.

```bash
pnpm setup          # install dependencies and generate design tokens
pnpm dev            # run the desktop app and the Android app together
pnpm dev:desktop    # only the desktop app
pnpm dev:android    # only Android, on the connected device or emulator
pnpm test           # all tests
```

Dev builds use port 9438 and their own data folder, so they never touch an installed Relay.

## License

GPL-3.0-or-later. Bundled Inter font: SIL OFL 1.1. Material Symbols icons: Apache 2.0.
