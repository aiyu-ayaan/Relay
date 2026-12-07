# Relay: desktop app

One Rust binary, `relay`, built from `apps/desktop` (UI) on top of `crates/relay-service`, which wires the
`relay-link`, `relay-store` and per-feature crates (`crates/features/*`, decision D10). Linux first (X11 and
Wayland), Windows second. macOS is "Later".

## 1. Stack

| Concern | Choice |
|---|---|
| UI | Slint 1.19 with Relay's own Material 3 components in `apps/desktop/ui/` themed by the generated `theme.slint` (D11) |
| Tray | Slint `SystemTrayIcon` (added in Slint 1.17, June 2026); fallback `ksni` (StatusNotifierItem) on Linux if the built-in tray misbehaves on a compositor (*verify* Wayland SNI support, S4) |
| Async runtime | tokio |
| Server | axum WebSocket over rustls (copied from Switchboard `backend/src/tls.rs`) |
| Discovery | `mdns-sd` |
| Store | SQLite via `rusqlite` |
| Secrets | `keyring` (Secret Service, Windows Credential Manager) |
| D-Bus (Linux) | `zbus`: MPRIS, PipeWire Telephony, BlueZ, notifications, logind |
| Windows APIs | `windows` 0.62 (WinRT XML/toast notifications; GSMTC and `Windows.ApplicationModel.Calls` planned for M4/1.0) and `windows-sys` 0.61 (Registry, Named Pipes, `WM_POWERBROADCAST`) |
| Notifications | Freedesktop Notifications over session D-Bus (`zbus`) on Linux; off-thread WinRT toast (`ToastNotificationManager` with unpackaged AUMID `com.aiyu.relay` registered under `HKCU\Software\Classes\AppUserModelId\com.aiyu.relay`) on Windows |

Decision record: D1 in [`12-decisions.md`](12-decisions.md).

## 2. Lifetime

- **Autostart**: Linux writes `~/.config/autostart/relay.desktop` with `Exec=<exe> --hidden` (dev profile:
  `relay-dev.desktop` with `--dev --hidden`); Windows writes `HKCU\Software\Microsoft\Windows\CurrentVersion\Run`
  value `Relay` (`"<exe>" --hidden`, or `Relay (Dev)` with `"<exe>" --dev --hidden`). Toggle in Settings, on by default.
- `--hidden` starts in the tray with no window. At login the shell's tray host can come up after Relay, so a hidden start
  waits up to 10 s for `org.kde.StatusNotifierWatcher` before building the tray. Closing the window hides to the
  tray. **Quit** is in the tray menu.
  Windows release builds set `#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]` so launching from
  Explorer or autostart does not open a console window.
- No tray host (stock GNOME without the AppIndicator extension: nobody owns `org.kde.StatusNotifierWatcher` on the
  session bus): `--hidden` (login) still starts headless; launching Relay again opens the window (single instance).
  Closing the window hides it as with a tray, so the phone link stays up; Settings › General shows **Quit Relay**.
- Single instance: a second `relay` focuses the existing window and exits, never failing open. Unix acquires an atomic
  `File::try_lock()` on `$XDG_RUNTIME_DIR/relay.lock` (or `relay-dev.lock`) before removing any stale socket and binding
  `relay.sock` (`relay-dev.sock`), retrying the socket briefly on contention; Windows acquires a per-user local-only
  named mutex (`Local\aiyu-relay-<user>` or `Local\aiyu-relay-dev-<user>`) before creating a
  `FILE_FLAG_FIRST_PIPE_INSTANCE` local-only named pipe (`\\.\pipe\aiyu-relay-<user>` or
  `\\.\pipe\aiyu-relay-dev-<user>` with `PIPE_REJECT_REMOTE_CLIENTS`), retrying the pipe on `ERROR_PIPE_BUSY` /
  `ERROR_FILE_NOT_FOUND` when the mutex already exists. Both platforms hold an RAII `InstanceGuard` until after service
  shutdown so the lock and IPC endpoint are released only after the listening port closes.
- Backend socket & graceful shutdown: `relay-service` constructs the TLS acceptor before binding `[::]:<port>` with
  `IPV6_V6ONLY = false` (dual-stack IPv4+IPv6; `SO_REUSEADDR` on Unix only, retrying briefly on `AddrInUse`, falling back
  to `0.0.0.0:<port>` only when IPv6 is unsupported). Startup or server errors emit `ServiceEvent::Fatal` with the error
  code and port and wait for `UiCommand::Retry` or shutdown. On exit, `ServiceHandle::shutdown()` signals the service
  watch channel, withdraws mDNS, closes the TCP listener and active connections, and joins the service thread
  (bounded ~2 s wait) before `InstanceGuard` is dropped.
- Sleep and wake: on logind `PrepareForSleep(false)` (Linux) or a dedicated `HWND_MESSAGE` window on the
  `relay-sleep-watcher` thread handling `WM_POWERBROADCAST` (`PBT_APMRESUMEAUTOMATIC` / `PBT_APMRESUMESUSPEND`,
  deduplicated over a 2 s window) on Windows, re-announce mDNS (filtering Linux virtual prefixes and Windows virtual
  adapters such as `vethernet`, `vmware`, `virtualbox`, `hyper-v`, `wsl`, `tailscale`, `zerotier`) and tell connected
  phones to reconnect now.

## 3. Tray

Icon states: **connected** (filled), **searching** (outline), **off** (slashed), **call active** (phone glyph).

Menu:

```
Aiyu's Pixel · 82 % · Connected
───────────────
Relay is on                     [✓]   ← service toggle, mirrors the Android tile
Send file to phone…
Send clipboard to phone
Ring my phone
───────────────
Continue call on computer           (only during a call on the phone)
───────────────
Pair a phone…
Open Relay
Quit
```

Turning Relay off stops the server, mDNS advertising and the call backend watcher, and closes phone links with
a `paused` reason so the phones show "Paused on the computer" instead of retrying in a loop.

## 4. Window

Navigation rail (Material 3) with these destinations:

| Page | Content |
|---|---|
| Devices | Paired phones as cards (battery, network, connection), Pair a phone, per-device feature switches, Forget |
| Phone | The phone's recent calls, live (`calls.recent`), and a dialer (digits and a leading `+` only) that starts the call on the phone (`calls.dial`). States: no phone, call history off, loading, empty. Later: contacts search, call setup status (Bluetooth bond, HFP, PipeWire) |
| (toolbar) Notifications | Not a rail page: a bell in the top toolbar with the count, opening a panel of the phone's notifications with app/notification icons (decoded off-thread and cached by `iconId`), dismiss, Clear all, action buttons and inline reply. New ones also pop up as desktop notifications (body escaped for freedesktop markup, attaching `image-data` icon on Linux). States: no phone, access off, loading, all caught up |
| Apps | The phone's launcher apps as an icon grid with search (filtered in Rust). Click: the app opens on the phone and shows in the phone screen window (`screen.start` with `pkg`, or `apps.open` while already mirroring). **Show phone screen** button. A banner explains the "Open apps from your computer" grant when the phone lacks it (D12). States: no phone, loading, empty, no match |
| Phone screen window | `MirrorWindow` (mirror.slint), its own resizable window sized to the phone's aspect. Kind-2 chunks go to one decoder thread (OpenH264, started on the first unit, blocked on its channel when idle); only the newest picture is handed to the UI thread. States: waiting (consent on the phone), turned down, stopped, busy, offline, each with Share again. Closing it sends `screen.stop`. View only for now |
| Photos | The phone's 30 latest photos as a thumbnail grid, live. Click: the original is saved into the received-files folder (`Downloads/Relay`, `Downloads/Relay Dev` for the dev build) and opened with the default app; a second click opens the saved file. Open folder button. States: no phone, photos off, loading, empty, "photos you chose" (partial access) |
| Files | Transfers of this session both ways, newest first, with progress, Cancel and Open. Send files opens the system file chooser (`rfd`: xdg-desktop-portal on Linux, the common dialog on Windows); received files land in the received-files folder, with a snack and a desktop notification. Links from the phone open in the browser (http/https only), text goes to the clipboard. No drop zone: Slint 1.19's winit backend does not deliver files dropped from other apps |
| Media | The phone's players, live: artwork, title, artist, a position bar that moves on its own between updates (a 500 ms timer that runs only while this page shows something playing), play/pause, previous, next and click-to-seek. This computer's own players go to the phone's Media remote, not to this page |
| Control | Run commands the phone may start (name and command line, add, edit, delete; stored in `commands`); the phone sees only names. Devices cards have Ring / Stop ringing; a phone ringing this computer opens a Ringing dialog with Stop. Tray: Ring phone |
| Settings | General (autostart, theme), Calls (ring, ringtone, when a call starts), Files (folder), Commands, Advanced (ports, logs) |

Plus two special windows: the **pairing dialog** (QR and typed code side by side, countdown, fingerprint on
success) and the **call window** (`CallWindow` in `ui/call.slint`, driven by `src/call_window.rs`; see
[`07-calls-and-media.md`](07-calls-and-media.md) §4). It is a separate frameless, always-on-top window in the
top-right corner of the current monitor, like a phone's heads-up call card, so a call never raises or covers the
main window. It mirrors `AppWindow`'s `call-*` properties, opens without taking focus (winit `with_active(false)`
through the `BackendSelector` attributes hook) and is an X11 `_NET_WM_WINDOW_TYPE_NOTIFICATION` (no taskbar entry).
Its close button hides it for the current call; Open Relay shows the main window on the Phone page. Placement uses
the unstable `slint::winit_030` accessor (pinned `~1.19`); on Wayland the compositor decides placement and focus.

## 5. Platform backends (`relay-service/src/platform/`)

| Feature | Linux | Windows |
|---|---|---|
| Media players | MPRIS over D-Bus (`mpris.rs`): signal-driven watcher (`NameOwnerChanged`, `PropertiesChanged`, `Seeked`, 200 ms debounce), `local_media.rs` sends to each online phone, art once per connection | GSMTC `Windows.Media.Control` (not yet) |
| Call continuity | PipeWire `org.pipewire.Telephony` | `Windows.ApplicationModel.Calls` (spike S2) |
| Bluetooth adapter info and discoverable | BlueZ `org.bluez.Adapter1` | `Windows.Devices.Bluetooth` |
| Default audio device switch for calls | `wpctl set-default` / PipeWire metadata | `IPolicyConfig` (undocumented; *verify*, S2) or leave to Windows |
| Clipboard | `arboard`, one long-lived handle; watched with XFixes `SelectionNotify` (no polling). Wayland sessions rely on XWayland mirroring the clipboard (*verify* on KDE and Hyprland, S3); pure Wayland without XWayland has no watcher, the tray item still sends. A copy offering `x-kde-passwordManagerHint` in its targets is not sent | `arboard`; `GetClipboardSequenceNumber` checked once a second (cheap counter; move to `AddClipboardFormatListener` if idle CPU shows it); a copy carrying `ExcludeClipboardContentFromMonitorProcessing` is not sent |
| Notifications out | freedesktop Notifications | WinRT toast |
| Lock | `loginctl lock-session`, then the display session from `loginctl show-user`, then `xdg-screensaver lock` | `LockWorkStation` |
| Find this computer | Generated chime WAV in the data dir, looped with `pw-play`, `paplay` or `aplay` (`apps/desktop/src/ring.rs`) | `PlaySoundW` with `SND_LOOP` |
| Run command | `sh -c` with the user's command from the Control page | `cmd /C` |
| Volume (1.0) | `wpctl`/`pactl` (Switchboard) | Core Audio (Switchboard) |
| Remote input (1.0) | `enigo` on X11; RemoteDesktop portal on Wayland | `SendInput` |

Switchboard's `backend/src/system/` already implements media, volume, lock and stats for both OSes; port those
modules rather than rewriting them.

## 6. Strings

Every user-visible desktop string lives in `apps/desktop/ui/*.slint` inside `@tr()`. The service and features send
codes and data in `ServiceEvent`, never sentences, so translation happens in one place.

## 7. Profiles and paths

| | Release | Dev (`RELAY_PROFILE=dev`) |
|---|---|---|
| Port | 9437 | 9438 |
| Data (Linux) | `~/.local/share/relay/relay.db` | `~/.local/share/relay-dev/` |
| Data (Windows) | `%APPDATA%\Relay\relay.db` (`data_dir_name` = `Relay`) | `%APPDATA%\Relay-dev\` (`data_dir_name` = `Relay-dev`) |
| Received files | `~/Downloads/Relay` | `~/Downloads/Relay-dev` |
| mDNS type | `_relay._tcp` | `_relaydev._tcp` (only the Android `dev` flavor browses it) |
| Window title | Relay | Relay Dev |
| Single instance | `relay.lock` / `relay.sock` | `relay-dev.lock` / `relay-dev.sock` |
| Autostart | `relay.desktop` | `relay-dev.desktop` |
| Host key | keychain `relay` / `host-key:<host_id>` | same service, its own `host_id` |

`RELAY_PORT` and `RELAY_DATA_DIR` override. Logs: `tracing` to a rolling file in the data dir, 5 × 1 MB.

## 8. Updates (`apps/desktop/src/update.rs`)

Settings > Updates checks this repository's GitHub Releases 5 s after start and every 12 hours (a sleeping
thread, no timer on the UI), and again on Check again or a new channel. A new version also raises one desktop
notification per version per run.

| | Linux | Windows |
|---|---|---|
| Asset | `Relay-<v>-linux-x86_64.tar.gz` | `Relay-<v>-Setup.exe` |
| Install | `relay/relay` from the tarball replaces the running binary (staged beside it, renamed over it), then Relay quits, frees the single-instance lock and `exec`s the new binary | the installer runs `/SILENT /relaunch=1`; Relay quits; `relay.iss` starts the new one when `relaunch=1` |
| Can't write the install folder | "Open releases page" | same |

- Channels as on Android: Stable, Beta, Alpha; a channel also takes every steadier release. Unset follows the
  installed build. Stored as `update_channel` in `meta` (doc 11).
- The download is checked against the asset's SHA-256 `digest` from the GitHub API when it has one.
- Dev profile and debug builds never check.
- Release notes show as plain text with Markdown headings and list marks simplified (Slint has no Markdown text).
