# Relay: research log and sources

What was checked, how, and what is still open. Read 2026-12-06 unless noted. Every *verify* marker in the other
docs maps to a spike here; close a spike by recording the result below and removing the marker in the same commit.

## 1. Verified

| Claim | How it was checked | Source |
|---|---|---|
| KDE Connect desktop plugin set | `gh api repos/KDE/kdeconnect-kde/contents/plugins` | https://github.com/KDE/kdeconnect-kde/tree/master/plugins |
| KDE Connect Android plugin set | `gh api repos/KDE/kdeconnect-android/git/trees/master?recursive=1` | https://github.com/KDE/kdeconnect-android |
| KDE Connect discovery: UDP broadcast identity packet on 1716, then TCP and TLS, identity re-sent after TLS in protocol 8 | Implementations' source | https://docs.rs/crate/kdeconnect-proto/0.2.0/source/src/transport/udp.rs , https://pkg.go.dev/github.com/bethropolis/kcd/internal/protocol |
| PipeWire Telephony D-Bus API added in 1.3.82 (release candidate), stable in 1.4.0 (2025-03-06) | PipeWire `NEWS` | https://raw.githubusercontent.com/PipeWire/pipewire/master/NEWS |
| Telephony service names, interfaces, methods, call states | README and source | https://github.com/PipeWire/pipewire/blob/master/spa/plugins/bluez5/README-Telephony.md , `telephony.c`, `telephony.h` |
| `AudioGatewayTransport1.Activate()` opens SCO (sends `AT+BCC`); `RejectSCO` property exists; `bluez5.telephony-dbus-service` defaults to true | Source read | `spa/plugins/bluez5/telephony.c`, `backend-native.c` (same repo) |
| WirePlumber default roles include `hfp_hf`; default backend `native` | Example config | https://github.com/PipeWire/wireplumber/blob/master/src/config/wireplumber.conf.d.examples/bluetooth.conf |
| oFono conflicts with the native backend | Distribution notes, issue reports | https://gitlab.freedesktop.org/pipewire/pipewire/-/issues/1026 |
| Windows HFP HF APIs: `PhoneLineTransportDevice.RegisterApp/Connect`, `PhoneLine.Dial`, `PhoneCallAudioDevice` | Microsoft docs | https://learn.microsoft.com/en-us/uwp/api/windows.applicationmodel.calls , https://learn.microsoft.com/en-us/uwp/api/windows.applicationmodel.calls.phonecallaudiodevice |
| A third-party Windows app placed HFP calls but failed to get SCO audio | Project README (one developer's report) | https://github.com/BestOwl/MyPhone |
| Slint Material 3 components 1.0 released 2025-09-26 | Slint blog | https://slint.dev/blog/material-comp-1.0 , https://material.slint.dev/ |
| Slint 1.17 (2026-06-24) added `SystemTrayIcon` | Slint blog and docs | https://slint.dev/blog/slint-1.17-released , https://docs.slint.dev/latest/docs/slint/reference/window/systemtrayicon/ |
| Switchboard pairing, handshake, file transfer, reconnect lessons | Local docs and git log | `../Switchboard/development/devdocs/security-pairing.md`, `architecture.md` |

## 2. Spikes (open)

| Id | Question | Plan | Blocks |
|---|---|---|---|
| S1 | Linux call path end-to-end: Telephony keys' WirePlumber section; `Activate()` then `Answer()` gives two-way audio; how to drop SCO without hanging up (Move to phone); per-OEM Android behaviour when SCO closes; confirm a non-dialer app cannot set a cellular call's audio route on Android 16 | `busctl --user tree org.pipewire.Telephony` with a real phone; small `zbus` CLI in `crates/relay-service/examples/call_probe.rs`; test on Pixel and one Samsung | M5 |
| S2 | Windows two-way call audio from an unpackaged or MSIX Rust app; coexistence with Phone Link | Port MyPhone's flow to the `windows` crate; test with Phone Link on and off | Windows calls (1.0) |
| S3 | Android background rules: exact `connectedDevice` permission list on Android 14 to 16; FGS start from boot and from CDM presence; Wi-Fi-only CDM association; clipboard read through a transparent activity on Android 16; incoming number via `CallScreeningService` with the screening role and outgoing number via the call log | Prototype in M2 on API 31, 34 and the latest image | M2 |
| S4 | Slint: token override for Material colours; `SystemTrayIcon` on GNOME (AppIndicator), KDE, Hyprland, Windows | Desktop skeleton in M1 | M1 |
| S5 | Auto unlock with phone proximity: PAM module vs logind; security model | Research only | Later |
| S6 | Per-app phone mirroring: which virtual-display APIs a third-party app may use | Answered (D12): launching another app onto an app-owned virtual display needs `allowEmbedded` on the target and the signature permission `ACTIVITY_EMBEDDING` ([AOSP activity launch policy](https://source.android.com/docs/core/display/multi_display/activity-launch)), so separate per-app windows are out. `MediaProjection` single-app sharing (Android 14 QPR2+, picked by the person in the system dialog, [docs](https://developer.android.com/about/versions/14/features/app-screen-sharing)) and full-screen capture are in. Opening apps uses the `SYSTEM_ALERT_WINDOW` BAL exemption ([docs](https://developer.android.com/guide/components/activities/background-starts)). Still open (*verify*): consent token reuse on 14+, encoder limits per OEM, BAL with SAW on Android 16/17 | Mirroring (D12) |
| S7 | Android 17 `ACCESS_LOCAL_NETWORK` (targetSdk 37, *verify*): runtime or install-time; which calls it gates (NSD browse, TCP to LAN IPs, loopback); what the system "Choose a device to connect" picker grants; behaviour when denied. Seen on the API 37 emulator: starting NSD discovery without it pops the picker. Loopback (`127.0.0.1` via `adb reverse`) is not gated, so emulator pairing does **not** prove Wi-Fi pairing | Landed in M2 (`:core:link` manifest, onboarding `RequestMultiplePermissions` on API 37+, `Discovery.acquire()` gated when denied, M3 fix-it card in Add a computer, `LocalNetwork` refusal on `SecurityException`/`EACCES`/`EPERM`) and verified on the API 37 emulator (granted and revoked). Still open (*verify*): pair a real Android 17 phone over Wi-Fi by QR, code and found list, with the permission granted and denied | M2 |
| S8 | `TelecomManager.placeCall` from the `connectedDevice` FGS with the app in the background or swiped away (*verify*): whether Android 14+ background-start rules hide the in-call UI or block the call; OEM dialers | Landed in M3 (`:feature:calls` `calls.dial`, `CALL_PHONE`). Verified on the API 37 emulator with the app open: the call starts and the dialer shows. Still open: app swiped away, real phones | M3 |
| S10 | `TelecomManager.acceptRingingCall` / `endCall` from a non-dialer app (*verify*): deprecated in API 29 but still honoured with `ANSWER_PHONE_CALLS`; behaviour with the app in the background and on OEM builds | Landed in M5 (`calls.cmd`). On the API 37 emulator with the app connected: Answer on phone picks the call up, Decline and Hang up end it. Still open: real phones, app swiped away | M5 |
| S9 | Notification actions from the listener with Relay in the background (*verify*): broadcast/service actions and `RemoteInput` replies across OEM apps; whether any activity action can be allowed (BAL opt-in via `ActivityOptions`) | Landed in M3 (`:feature:notifications`). On the API 37 emulator: dismiss works, Messages Reply sends the SMS, Mark as read shows; activity actions (dialer Call back) are blocked by BAL (`Background activity launch blocked`), so they are not offered. Still open: real phones, WhatsApp/Telegram replies | M3 |
| S11 | ML Kit document scanner (`GmsDocumentScanning`) from a background-started flow (*verify*): needs Play services; whether a notification can launch it on Android 14+ (BAL) | Prototype with Insert from phone | Insert from phone (1.0) |
| S12 | Do Not Disturb both ways (*verify*): Android `ACCESS_NOTIFICATION_POLICY` grant flow; desktop setters on GNOME (`org.gnome.desktop.notifications show-banners`), KDE (Notifications `Inhibit`), Windows (no public Focus Assist setter) | Research, then a small probe per desktop | DND sync, ringer control |
| S13 | Proximity lock (*verify*): BlueZ `Device1.Connected` and RSSI availability for a bonded phone without active scanning; false locks when the phone sleeps its radio | Probe on a real phone and laptop after S1 | Proximity (1.0) |
| S14 | Wake-on-LAN and Wi-Fi sharing (*verify*): magic packet from Android 17 with `ACCESS_LOCAL_NETWORK`; NIC WoL on Wi-Fi; NetworkManager `GetSecrets` consent; `WifiNetworkSuggestion` user prompt | Research and one probe each | Wake-on-LAN, Wi-Fi sharing |
| S15 | App calls from notifications (*verify*): which apps (WhatsApp, Telegram, Signal, Meet, Teams) post `Notification.CallStyle` with `EXTRA_ANSWER_INTENT` / `EXTRA_DECLINE_INTENT` / `EXTRA_HANG_UP_INTENT`, and which only `CATEGORY_CALL` with plain actions; whether firing an answer intent that starts an activity is allowed from the listener in the background (BAL rules, Android 15+); whether their audio routes to Bluetooth HFP (Telecom `ConnectionService` users) | Real phone with each app, ring from a second account | App calls in the desktop call window |

## 3. Prior art studied

| Project | What Relay takes | What Relay avoids |
|---|---|---|
| KDE Connect | Feature set, plugin breakdown, pause-music behaviour, run commands defined on desktop only | Trust-on-first-use TLS pairing; no call audio |
| Microsoft Phone Link | Calls through Bluetooth HFP with the PC as hands-free | Cloud account, Windows-only |
| Switchboard (owner's app) | Pairing, crypto, file transfer, reconnect logic, system backends, tile pattern | base64 chunks, Electron |
| Apple Continuity | Feature targets (calls, Handoff, AirDrop, Universal Clipboard) | n/a |
