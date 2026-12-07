# Relay: vision

Relay links an Android phone and a desktop computer (Linux first, Windows next) into one ecosystem, the way
iPhone and Mac work together. It covers everything KDE Connect does and adds the Apple Continuity features that
Android lacks, above all **continuing a phone call on the computer**.

Relay is two small apps that share one Rust protocol core:

- **Relay for desktop**: a single Rust binary with a Slint UI and Material 3 components. It lives in the system
  tray, starts at login, and its window opens only when you ask for it.
- **Relay for Android**: a native Kotlin and Jetpack Compose app in Material 3 Expressive, matching the owner's
  other apps (Worth, Switchboard, Findex, Clavis). It runs a foreground service, offers a Quick Settings tile to
  turn the link on and off, and has a "Your devices" screen.

## Principles

1. **Invisible when it works.** After a one-time pairing, the phone and computer find each other and connect
   without any action, on any shared network. No accounts, no cloud, no internet.
2. **Private by design.** Every byte is end-to-end encrypted between paired devices with keys that never leave
   them. Call audio never touches the network: it travels over Bluetooth only.
3. **Small and always on.** Targets: the desktop app idles under 40 MB RSS and near 0 % CPU; the Android service
   costs under 2 % battery a day while idle. Both are measured in M8 ([`../TODO.md`](../TODO.md)).
4. **One look.** Material 3 on both sides: M3 Expressive on Android, Slint Material on desktop, colours generated
   from one seed ([`10-design-system.md`](10-design-system.md)).
5. **Honest about platform limits.** Where Android or the desktop OS forbids something (background clipboard,
   hotspot toggling, call audio over Wi-Fi), Relay says so in the UI and offers the closest working path. The
   limits are listed in [`02-features.md`](02-features.md).

## Who it is for

The owner first: someone with an Android phone and a Linux (and sometimes Windows) machine who wants the iPhone
and Mac experience without changing either.

## What "Apple-like" means here

| Apple feature | Relay equivalent | Phase |
|---|---|---|
| Continuity calling (answer and place iPhone calls on the Mac) | Call continuity over Bluetooth HFP, the desktop is the hands-free unit | MVP (Linux) |
| Handoff | "Continue on computer / phone" for links and shared text | MVP |
| AirDrop | Share sheet target and drag-and-drop onto the window | MVP |
| Universal Clipboard | Clipboard sync (automatic from desktop, one tap from phone) | MVP |
| iPhone notifications on Mac | Notification mirroring with reply and dismiss | MVP |
| Find My (play sound) | Ring my phone, ring my computer | MVP |
| Messages on Mac | SMS from the desktop | v1.0 |
| Continuity Camera | Phone as a webcam | Later |
| iPhone Mirroring | App list, open apps, screen mirroring (one app or whole screen) | MVP (D12) |
| Sidecar | Phone or tablet as an extra display | Later |
| Auto Unlock | Unlock the computer when the paired phone is near | Later (research) |
| Instant Hotspot | Show and join the phone hotspot; Android blocks third-party toggling | Later (limited) |

The full parity table with KDE Connect and per-platform feasibility is in [`02-features.md`](02-features.md).
Phases are defined in [`03-mvp.md`](03-mvp.md).
