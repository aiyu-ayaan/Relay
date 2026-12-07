# Relay: MVP scope

The MVP proves the three things that make Relay worth installing: it connects by itself, it moves things between
devices, and **a phone call can continue on the computer** while music stops on its own.

Target platforms for the MVP: **Android 12 (API 31) and newer** (min SDK 31, target the latest stable SDK; D9) and
**Linux desktops with PipeWire 1.4+ and BlueZ 5** (GNOME, KDE Plasma, Hyprland/Sway). Windows builds and runs in
the MVP, but call continuity on Windows is a research spike (S2 in [`../TODO.md`](../TODO.md)).

## In the MVP

1. **Pairing** by QR scan or 12-character code, exactly like Switchboard
   ([`06-security-pairing.md`](06-security-pairing.md)).
2. **Always-on link**: desktop starts at login into the tray; Android runs a `connectedDevice` foreground service;
   both reconnect on their own after sleep, network change or app restart.
3. **Service toggles**: Android Quick Settings tile and desktop tray switch turn the link on and off.
4. **Your devices** screen on Android, **Devices** page on desktop.
5. **Battery and status** of the phone on the desktop (tray tooltip, low-battery notification).
6. **Notification mirroring** from phone to desktop, with reply, dismiss and a per-app allow list.
7. **Clipboard sync**: automatic desktop to phone, one tap phone to desktop.
8. **Share**: files, links and text both ways; "Open on computer"; resumable transfers.
9. **Media control** both ways.
10. **Call notifications** with caller name (contacts sync).
11. **Pause media during calls** and resume only what Relay paused.
12. **Call continuity on Linux**: answer, decline, place and hang up cellular calls on the desktop, and move the
    audio of a call in progress between phone and desktop ([`07-calls-and-media.md`](07-calls-and-media.md)).
13. **Find my phone / find this computer**, ping.
14. **Run commands and lock** the computer from the phone.

## Phone apps and mirroring (D12)

Phone app list on the desktop, open an app on the phone, view-only screen mirroring in its own window, then
opt-in mouse and keyboard control. One window per app is not possible for a third-party app (S6).

## Version 1.0 (full KDE Connect parity)

SMS, connectivity report, system volume, remote input, presenter, browse phone files, screensaver inhibit,
proximity state, Windows call continuity (if spike S2 succeeds).

## Later

Continuity camera, virtual monitor, drawing tablet, share input devices,
auto unlock, instant hotspot helper, photo offers, clipboard history, macOS desktop.

## Non-goals

- Cloud sync, accounts, connections across the internet.
- iOS.
- KDE Connect wire compatibility.
- Google Play distribution in the MVP: SMS, call log and broad file permissions are restricted there. Relay ships
  as signed APKs on GitHub Releases with in-app update, like Switchboard and Worth.

## Definition of done for the MVP

- A fresh phone and computer pair in under 30 seconds with either method.
- After a reboot of either side, the link is back within 10 seconds of both being on the same network, with no
  user action.
- An incoming call shows on the desktop within 1 second of ringing, music on the desktop pauses, the call can be
  answered on the desktop with two-way audio, moved back to the phone, and the music resumes after hang-up.
- Every MVP row in [`02-features.md`](02-features.md) passes the manual checklist in
  [`14-build-test-release.md`](14-build-test-release.md) §3.
