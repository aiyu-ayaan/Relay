# Handoff: M1 + M2 foundation (branch `feat/m1-m2-foundation`)

Written for the next agent session. Delete or rewrite once M2 is closed after real-hardware verification. Tasks live in
`TODO.md`; this file holds the state, how to test, and the remaining real-hardware checks.

## Goal of this run

M1 + M2 end-to-end: the Android app pairs with the desktop, connects, shows in Your devices and in the desktop's
Devices page and tray, with Ping, battery reporting, low-battery alert, sleep/wake reconnect, autostart, `RelayTile`,
Android 17 `ACCESS_LOCAL_NETWORK` handling, and M3 Expressive UI polish across both apps.

## Done

| Commit | What |
|---|---|
| `02d6c17` | Cargo workspace and `relay-core` from Switchboard core |
| `c4f0bf1` | Colour tokens, Baton brand mark |
| `5e0de66` | Docs: modules by responsibility (D10) |
| `24e109e` | `relay-store`, `relay-link` (TLS, handshake, pairing, mDNS), feature seam, battery feature |
| `f92b902` | Desktop: Slint window, own M3 components, pairing dialog, tray |
| `75c308e` | pnpm scripts (`pnpm dev`, `dev:desktop`, `dev:android`, ...), README, no-tray fallback |
| `c41e269` | Android app: all modules, pairing UI, `RelayService`, `RelayTile`, `BootReceiver` |
| `3e6ea57` | `relay-link` / `relay-store` / `relay-feature-battery`: bidirectional user Ping/Pong, `on_wake()`, `<=15%` low-battery threshold, persistent autostart/theme settings |
| `171587d` | Desktop: Linux XDG autostart, `login1` `PrepareForSleep` watcher, `org.freedesktop.Notifications` alerts, tray toggle/`tray-off.svg`/Ping, static Inter 400–700 weights, M3 polish |
| `4f65efb` | Desktop: `DeviceCard` alignment/height, semantic error `Forget` + `ConfirmDialog`, `PairingDialog` timing |
| `7c8750f` | Android: fix `KeysTest` `assertNotNull` return type |
| `fa5f7ac` | Android: Android 17 `ACCESS_LOCAL_NETWORK` permission, onboarding request, NSD gate, Add a computer fix-it card, refusal state (`*verify*`, S7) |
| `c20be1c` | Android: bidirectional Ping/Pong, reconnect triggers, `RelayTile` refresh/long-press, battery exemption card & Settings permissions section, debug `127.0.0.1` prefill, M3 Expressive typography & layout polish |
| `e52207d` | Android: clean rounded paired fingerprint pill, untruncated `DeviceCard` at 1.0x/1.5x font scale, TalkBack `contentDescription` labels, grouped `DetailSheet` fingerprint card |

Android modules: `:app`, `:core:{strings,designsystem,model,native,data,link}`,
`:feature:{devices,pairing,onboarding,settings,battery}`. Root Gradle task `checkStringsOnlyInCoreStrings` fails
the build if any module other than `:core:strings` has `strings.xml`/`plurals.xml`.

## Verified on Linux desktop + Android 17 emulator (`emulator-5554`, `e52207d`)

- **Automated checks**: `cargo fmt --all -- --check`, `cargo clippy --workspace --all-targets -- -D warnings` (0
  warnings), `cargo test --workspace` (30 passed), `cargo build -p relay-desktop --bin relay`, and Android
  `./gradlew checkStringsOnlyInCoreStrings testDebugUnitTest :app:assembleDebug -Pabis=x86_64` all pass.
- **Pairing fixes & E2E**:
  - `GroupedCode` VisualTransformation formats `NT5YCKS3U2D3` as `NT5Y-CKS3-U2D3` without scrambling.
  - Wrong-code `onClosing` fix reports wrong code in `<2 s` (not 15 s timeout).
  - Typed-code pairing and QR URI pairing (`relay://pair?...`, decoded from the real desktop QR PNG) both pair
    end-to-end with matching fingerprints on both apps.
- **Android 17 `ACCESS_LOCAL_NETWORK` (emulator pass; real Wi-Fi still open, S7)**:
  - Fresh onboarding (`pm clear`) prompts both `ACCESS_LOCAL_NETWORK` (API 37+) and `POST_NOTIFICATIONS`, and shows
    the battery-exemption card.
  - Revoking `ACCESS_LOCAL_NETWORK` cleanly skips NSD (no crash, no forced system chooser popup), shows the M3
    "Allow local network access" fix-it card in Add a computer, and still allows manual pairing to debug-prefilled
    `127.0.0.1`.
- **Link, features & lifecycle**:
  - Bidirectional Ping/Pong: Android shows RTT snackbar + desktop shows ping snackbar; desktop shows RTT snackbar +
    Android posts `relay.ping` notification.
  - Live battery updates (`42% · Charging`) and low-battery (`12%` discharging) error-container chip + desktop alert.
  - Offline / auto-reconnect both ways, `RelayTile` click cleanly stops/restarts `RelayService` FGS, desktop Paused
    banner + Turn on, Forget with M3 `ConfirmDialog` -> Android semantic error `Not trusted` pill.
  - Desktop Settings: XDG `relay-dev.desktop` autostart write and System/Light/Dark picker persistence.
  - Android Settings: "Background & permissions" section.
- **Visual & accessibility**: light/dark parity on both apps, bold/semibold emphasized typography (static Inter
  400–700 on desktop; Bold 700 / SemiBold 600 on Android), 1.5x font scale without computer-name truncation, and
  TalkBack `content-desc` labels verified via `uiautomator`.

## How to test

```bash
# Desktop, dev profile, on the real session display (port 9438, data in ~/.local/share/relay-dev)
RELAY_PROFILE=dev RUST_LOG=info ./target/debug/relay &
# Find the window and grab it (X11):
W=$(xdotool search --name '^Relay$' | tail -1); eval $(xdotool getwindowgeometry --shell $W)
ffmpeg -f x11grab -video_size ${WIDTH}x${HEIGHT} -i $DISPLAY+$X,$Y -frames:v 1 out.png
# The first click on an unfocused window only focuses it; click again.

# Android: build, install, adb reverse 9438, launch
cd apps/android && node scripts/dev.mjs
# Screenshot: the emulator has two displays; pass the id
ID=$(adb shell dumpsys SurfaceFlinger --display-id | head -1 | awk '{print $2}')
adb exec-out screencap -d $ID -p > a.png
# Screen is 1080x2400. Typing: adb shell input tap X Y; adb shell input text CODE
# Fresh onboarding: adb shell pm clear com.aiyu.relay.dev
# QR path without a camera (debug manifest only):
adb shell am start -a android.intent.action.VIEW -d "relay://pair?v=1&id=..&n=..&k=..&t=..&a=127.0.0.1&p=9438"
```

## Remaining before closing M1 + M2

1. **Real phone over Wi-Fi (spike S7, `*verify*`)**: pair a real Android 17 phone over Wi-Fi (QR, code, found list)
   with `ACCESS_LOCAL_NETWORK` granted and denied. Emulator pairing uses `127.0.0.1` via `adb reverse` and does not
   prove LAN access. Once confirmed, move S7 to Verified in doc 13 and drop the `*verify*` marker in doc 08.
2. **Real-device boot FGS (spike S3, `*verify*`)**: verify `RelayService` (`connectedDevice` FGS) start from real
   `BOOT_COMPLETED` on Android 15+ hardware (`BootReceiver` catches `BFGS denied` on the emulator without crashing).
3. **Desktop tray host**: test `SystemTrayIcon` live under a real StatusNotifier host (KDE, or GNOME with AppIndicator).
4. **Windows desktop build (M1)**: verify desktop build/run on Windows (`pnpm dev:desktop` / `cargo build`).
5. **Sign-offs & push**: owner answers open sign-offs O1–O4 (`12-decisions.md`), and push `feat/m1-m2-foundation`
   only when the owner asks. Keep GitHub issues `#2` and `#3` **In Progress** until real-hardware checks and push land.

## M3 clipboard sync: landed (`63457d1`)

`clip.set` text both ways (`relay-feature-clipboard`, desktop XFixes watcher and tray item, Android
`:feature:clipboard` notification action and Send clipboard tile). Emulator-verified with the emulator's host
clipboard sharing **off** (`clipboardSharing=false` in `~/.config/Android Open Source Project/Emulator.conf`, then
restart the emulator; set it back to `true` afterwards): desktop to phone (pasted into a phone text field), phone to
desktop through the Quick Settings tile, and the desktop snack "Copied text from {phone}".

Password-manager hints are honoured: a copy whose owner offers `x-kde-passwordManagerHint` (X11, KeePassXC and
KWallet) or `ExcludeClipboardContentFromMonitorProcessing` (Windows) stays on the computer. Verified on X11 with a
test owner that offers the hint; still to verify with real KeePassXC (hinted copies did not reach the phone, plain ones did; the same text re-owned
without the hint, as a clipboard manager does, is not sent; a secret copy landing while an earlier owner is still
being asked is checked instead of the earlier one); Windows untested. Any other
desktop app that writes the clipboard (a terminal status line did during testing) still reaches the phone.

## Regression pass, 2026-12-06 (API 37 emulator + Linux desktop, `63457d1`)

All green: link back after an emulator reboot without opening the app; Ping both ways; clipboard both ways and the
tile; notification mirror, bell count, panel and dismiss from the desktop; incoming call banner and Decline from the
desktop; live recent calls; dial from a recent call, call bar and Hang up; Photos grid and save of a 7 MB original;
Media page live with YouTube, pause and play from the desktop; low battery (12 %) chip.

Testing tips: the desktop screenshot must use `xwininfo` absolute coordinates of the client window (with
`xdotool getwindowgeometry` the 56 px toolbar is cut off). Quick Settings tiles move between the collapsed and the
expanded shade: tap by label through `uiautomator dump`, not by fixed coordinates.

## Notes for the owner

- The logo concept checkpoint was skipped (Baton chosen). The owner can still swap it.
- The tray needs a StatusNotifier host. GNOME needs the AppIndicator extension. Without one, closing the window
  quits Relay.
- The FGS/boot rules (S3) and `ACCESS_LOCAL_NETWORK` over Wi-Fi (S7) still need verification on a real phone.
- Release builds are signed with the debug key until M7 (marked `shortcut:` in `app/build.gradle.kts`).
- Minor UI note: on fresh Android onboarding (`1080x2400`), the battery-exemption card's "Allow" button sits right at
  the bottom scroll fold (reachable by scrolling).

Swarm worktree note: the notification allow list came from the Gemini worktree `swarm-notif-allowlist-dbd34feb`.
Exporting its patch ran `git add -N . && git reset -q` there, which unstaged anything the swarm had staged; its
working tree is unchanged. Next time read it with `git diff` and `git ls-files --others` only.

## Session 2026-12-06: share, allow list, clipboard hints, media remote

Landed and emulator-verified (commits `62b461e`..`51df5ff`, not pushed):
- Share both ways with resume (20 MB phone to desktop; 30 MB and 100 MB desktop to phone, paused at 40 MB and
  resumed; all byte-identical), text and "Open on computer" links.
- Per-app notification allow list and app icons (merged from the swarm worktree, reviewed, verified).
- Password-manager clipboard hints honoured (X11 verified with a test owner; Windows untested).
- Desktop players (MPRIS) on the phone's Media remote: live position, artwork, pause, seek, play, quit (VLC).
- Fixes found while testing: desktop switches losing their binding after the Paused banner's Turn on; a stale
  "Receiving" notification on the phone after a dropped link.

Media checked both ways at once: the desktop Media page showed only the phone's YouTube player and the phone's
remote only VLC; a desktop pause reached YouTube (it reports an inline feed preview as STOPPED, so the row went away).
Hard rule 5 with a call (`adb emu gsm call`): VLC paused by the call, played and paused again from the phone, stayed
paused after the call ended; without the phone's play it resumed. Remote and device card checked in dark mode at
font scale 1.5.
Open next: contacts sync (M4), M5 parts that need no hardware, GSMTC on Windows.
