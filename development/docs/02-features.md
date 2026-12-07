# Relay: features and parity

This table is built from the real plugin folders of KDE Connect (checked 2026-12-06 with
`gh api repos/KDE/kdeconnect-kde/contents/plugins` and the `kdeconnect-android` source tree), plus the Apple
Continuity features in [`01-vision.md`](01-vision.md). Every KDE plugin has a row, so nothing is dropped silently.

Phase: **MVP** (first usable release), **1.0** (full KDE Connect parity), **Later** (Apple extras and research).
Feasibility: **Yes**, **Limited** (works with a platform restriction, see the note), **No** (platform forbids it),
**Spike** (unknown until a prototype runs). Items marked *verify* are open research, tracked in
[`13-research-and-sources.md`](13-research-and-sources.md).

## 1. KDE Connect parity

| Feature | KDE plugin(s) | Direction | Android | Linux | Windows | Phase | Notes |
|---|---|---|---|---|---|---|---|
| Discovery and auto-connect | (core: UDP 1716 / mDNS) | both | Yes | Yes | Yes | MVP | Relay uses mDNS `_relay._tcp` plus a saved-address fallback, see [`05-protocol.md`](05-protocol.md) |
| Pairing | (core) | both | Yes | Yes | Yes | MVP | QR or 12-character code, copied from Switchboard ([`06-security-pairing.md`](06-security-pairing.md)) |
| Ping | `ping` | both | Yes | Yes | Yes | MVP | Also used as the liveness check |
| Battery report | `battery` | phone to desktop | Yes | Yes | Yes | MVP | Level, charging, low-battery notification on the desktop |
| Connectivity report | `connectivity-report` | phone to desktop | Limited | Yes | Yes | 1.0 | Network type and signal bars; needs `READ_PHONE_STATE` |
| Clipboard sync | `clipboard` | both | Limited | Yes | Yes | MVP | Android 10+ lets only the foreground app or the default keyboard read the clipboard. Desktop to phone is automatic; phone to desktop is a tile, a notification action or the share sheet |
| Share files, links, text | `share` | both | Yes | Yes | Yes | MVP | Android share sheet target, desktop drag-and-drop and file picker; resumable transfers |
| Notification mirroring | `notifications` (Android), `sendnotifications` (desktop) | both | Yes | Yes | Yes | MVP | `NotificationListenerService`; reply via `RemoteInput`; dismiss syncs both ways; per-app allow list |
| Media control: phone controls desktop | `mprisremote` (Android), `mpriscontrol` (desktop) | phone to desktop | Yes | Yes (MPRIS) | Yes (GSMTC) | MVP | Play, pause, seek, volume, artwork |
| Media control: desktop controls phone | `mpris` (Android), `mprisremote` (desktop) | desktop to phone | Yes | Yes | Yes | MVP | `MediaSessionManager` through the notification listener grant |
| Pause media during calls | `pausemusic` | phone event, desktop action | Yes | Yes | Yes | MVP | See [`07-calls-and-media.md`](07-calls-and-media.md) §5 |
| Call notifications | `telephony` | phone to desktop | Yes | Yes | Yes | MVP | Caller name from synced contacts |
| Call continuity (answer, place, move a cellular call) | none (KDE has no equivalent) | both | Yes | Yes (PipeWire 1.4+) | Spike | MVP (Linux) | Bluetooth HFP, desktop is the hands-free unit, see [`07-calls-and-media.md`](07-calls-and-media.md) |
| Mobile-network telephony on desktop | `mmtelephony` | n/a | n/a | n/a | n/a | Not planned | KDE plugin for Linux phones with ModemManager; irrelevant for Android |
| SMS | `sms` | both | Limited | Yes | Yes | 1.0 | `READ_SMS`/`SEND_SMS` are allowed for sideloaded builds; Google Play allows them only for default SMS apps. No RCS: Android has no public RCS API |
| Contacts sync | `contacts` | phone to desktop | Yes | Yes | Yes | MVP | vCards, needed for caller names; read-only on desktop |
| Find my phone | `findmyphone` | desktop to phone | Yes | Yes | Yes | MVP | Rings at full volume even on silent (uses the alarm stream) |
| Find this computer | `findthisdevice` (desktop), `findremotedevice` (Android) | phone to desktop | Yes | Yes | Yes | MVP | Plays a sound on the desktop |
| Run commands | `runcommand`, `remotecommands` | phone to desktop | Yes | Yes | Yes | MVP | Commands are defined on the desktop only; the phone sends an id, never a command string |
| Lock the computer | `lockdevice` | phone to desktop | Yes | Yes | Yes | MVP | `loginctl lock-session` / `LockWorkStation` |
| System volume | `systemvolume` (Android), `remotesystemvolume` (desktop) | phone to desktop | Yes | Yes | Yes | 1.0 | Per-sink volume; Switchboard already has the backends |
| Remote input (touchpad, keyboard) | `mousepad`, `remotekeyboard`, `mousereceiver`, `remotekeyboardime` | both | Yes | Limited | Yes | 1.0 | Off by default, enabled on the desktop. Wayland needs the RemoteDesktop portal (consent prompt) |
| Presenter mode | `presenter` | phone to desktop | Yes | Yes | Yes | 1.0 | Laser pointer overlay and slide keys |
| Drawing tablet | `digitizer` | phone to desktop | Yes | Limited | Spike | Later | Linux `uinput` tablet device; Windows needs a pen injection API |
| Browse phone files | `sftp` | desktop reads phone | Limited | Yes | Limited | 1.0 | Android 11+ scoped storage: needs `MANAGE_EXTERNAL_STORAGE` (sideload only) or SAF folder grants |
| Share input devices (use the desktop mouse on a tablet) | `shareinputdevices`, `shareinputdevicesremote`, `inputdevicesreceiver` | desktop to phone | Yes | Limited | Spike | Later | Needs the InputCapture portal on Wayland |
| Screensaver inhibit | `screensaver-inhibit` | phone state, desktop action | Yes | Yes | Yes | 1.0 | Keep the screen awake while the phone is connected (opt-in) |
| Virtual monitor | `virtualmonitor` | desktop to phone | Limited | Spike | Spike | Later | Phone as a second display (Sidecar); needs a virtual output and a video stream |
| Bigscreen / remote control | `remotecontrol` | phone to desktop | Yes | Yes | Yes | Later | TV-style remote; low priority |

## 2. Apple-style extras (not in KDE Connect)

| Feature | Android | Linux | Windows | Phase | Notes |
|---|---|---|---|---|---|
| Your devices screen and Quick Settings tile | Yes | n/a | n/a | MVP | Tile turns the whole service on and off ([`08-android.md`](08-android.md) §4) |
| Tray entry to toggle the service | n/a | Yes | Yes | MVP | Slint `SystemTrayIcon` ([`09-desktop.md`](09-desktop.md)) |
| Handoff: continue a link or text on the other device | Yes | Yes | Yes | MVP | "Open on computer" share target; desktop tray "Send current link" (clipboard URL) |
| Proximity: "phone nearby" state | Yes | Yes | Spike | 1.0 | Bluetooth connection state of the bonded phone |
| Auto unlock with the phone | n/a | Spike | Spike | Later | Unlocking a session needs a PAM module or a privileged logind call; security review first |
| Instant hotspot | Limited | Yes | Yes | Later | Third-party apps cannot toggle tethering (`TetheringManager` is a system API). Relay can open the tethering settings and send the hotspot credentials the user typed once |
| Continuity camera (phone as webcam) | Yes | Yes (`v4l2loopback`) | Spike | Later | CameraX stream over the encrypted link |
| Phone screen and app mirroring | Yes (`MediaProjection`) | Yes | Yes | MVP (D12) | App list, open on phone (`SYSTEM_ALERT_WINDOW`), view-only H.264 mirror, opt-in control via `AccessibilityService`. No window per app: needs `ACTIVITY_EMBEDDING` (S6) |
| Photos: latest photo on the desktop | Yes | Yes | Yes | Later | Offer new camera photos for one tap |
| Shared clipboard history | Yes | Yes | Yes | Later | Last 20 items, local only |
| Auto-copy one-time codes | Yes | Yes | Yes | 1.0 | A 4 to 8 digit code in a phone notification (or SMS, once SMS lands) goes to the desktop clipboard with a toast. Detection runs on the desktop over `notif.posted` text, so no new message; off for apps on the allow list's mute list. Apple: "AutoFill from Messages" |
| Insert from phone (photo or document scan) | Yes | Yes | Yes | 1.0 | Desktop asks, the phone opens the camera (`ACTION_IMAGE_CAPTURE`) or the ML Kit document scanner (*verify*, S11), the file comes back over `share.*`. Apple: "Insert from iPhone" |
| "Send to phone" in the file manager | n/a | Yes | Yes | 1.0 | Nautilus script / Dolphin service menu and Windows "Send To" entry run `relay --send <files>`, handed to the running instance through the single-instance channel (no local control port, hard rule 7) |
| Browser extension "Send tab" | Yes | Yes | Yes | Later | Native-messaging host is the `relay` binary; fixes the open "Tray Send current link" item, which needs the browser's URL |
| Clipboard images | Limited | Yes | Yes | 1.0 | Was "images wait for share"; share has landed, so images go as a `share` transfer tagged for the clipboard. Same Android 10+ read limit as text |
| Do Not Disturb sync | Limited | Spike | Spike | Later | Phone DND on turns desktop DND on and back. Android `setInterruptionFilter` needs `ACCESS_NOTIFICATION_POLICY` (a special access grant); desktop DND has no common API (GNOME `show-banners`, KDE `org.freedesktop.Notifications.Inhibit`, Windows Focus Assist has no public setter) (*verify*, S12). Apple: Focus sharing |
| Lock the computer when the phone leaves | n/a | Yes | Yes | 1.0 | Part of the proximity row: lock when the bonded phone's Bluetooth link drops or its RSSI stays low (*verify*, S13). Safer than auto unlock: it can only lock |
| Desktop battery on the phone | Yes | Yes | Yes | 1.0 | `battery.state` desktop to phone (laptop only) and a Glance home-screen widget for Your devices: battery, online, charging |
| Wake-on-LAN | Yes | Limited | Limited | 1.0 | Desktop sends its MAC once; the phone sends a magic packet from the device card or tile. Needs `ACCESS_LOCAL_NETWORK` on Android 17 (S7) and WoL on in firmware and NIC (*verify*, S14) |
| Share Wi-Fi networks | Limited | Yes | Spike | Later | Desktop reads a saved network from NetworkManager (`GetSecrets`, needs polkit consent) and the phone offers it via `WifiNetworkSuggestion` (*verify*, S14). Apple: Wi-Fi password sharing |
| Phone ringer and volume from the tray | Yes | Yes | Yes | 1.0 | Silent, vibrate, normal and media volume; silent needs `ACCESS_NOTIFICATION_POLICY` (S12) |

## 3. Things Relay will not do

- Carry cellular call audio over Wi-Fi. Android gives no third-party app access to call audio
  (`CAPTURE_AUDIO_OUTPUT` and the `VOICE_CALL` source are system-only), so Bluetooth HFP is the only path. Microsoft
  Phone Link uses the same Bluetooth approach.
- Send or read RCS messages.
- Use a cloud relay or an account. Devices connect only over the local network (and Bluetooth for calls).
- Be wire-compatible with KDE Connect (decision D3 in [`12-decisions.md`](12-decisions.md)).
