# Relay: calls and media

This is the feature KDE Connect lacks and the reason Relay exists: **answer, place and continue cellular calls on
the computer**, and **stop the music when a call starts**.

## 1. Why Bluetooth, not Wi-Fi

Android does not let a third-party app capture or inject cellular call audio: the `VOICE_CALL` audio source and
`CAPTURE_AUDIO_OUTPUT` are system-only. A non-dialer app also cannot move a call's audio route:
`InCallService.setAudioRoute()` and `Connection.setAudioRoute()` exist only for the default dialer and
`ConnectionService` owners (*verify* on Android 16, spike S1 in [`../TODO.md`](../TODO.md)). Replacing the user's
dialer is out of scope.

The phone already knows how to send a call to a car kit or headset: **Bluetooth Hands-Free Profile (HFP)**. So the
desktop becomes a hands-free unit (HFP **HF** role) and the phone stays the **Audio Gateway** (AG). Microsoft Phone
Link uses the same approach on Windows. Call audio goes phone ↔ desktop over Bluetooth SCO; Relay's Wi-Fi link
carries only call state and UI commands.

Limits that follow from HFP:

- Audio is narrowband (CVSD, 8 kHz), or wideband (mSBC, 16 kHz) when both sides support it. Expect headset
  quality, not hi-fi.
- Call *audio* on the computer: cellular calls, plus VoIP apps that register with Android Telecom
  (`ConnectionService`) and therefore route to Bluetooth. VoIP apps that bypass Telecom keep their audio on the
  phone. Call *state* is broader: app calls (WhatsApp, Telegram, Signal, Meet) ring in the desktop call window too,
  from their call-style notification (§4, *verify* S15), with Answer / Decline / Hang up firing that notification's
  own actions on the phone.
- Only call audio, never media: Relay connects the phone's HFP profile alone and drops A2DP from phones, so
  Instagram or YouTube on the phone keep playing on the phone (`apps/desktop/src/bluez.rs`, *verify* S1).
- The computer needs a Bluetooth adapter with a working SCO path (most built-in laptop adapters; some USB dongles
  lack SCO over HCI).

## 2. Linux backend: PipeWire Telephony

PipeWire **1.4.0** (2025-03-06; first in the 1.3.82 release candidate) added a native-backend Telephony D-Bus service for the HF role
(sources: PipeWire `NEWS`, `spa/plugins/bluez5/README-Telephony.md`, `telephony.c`, `telephony.h`, read
2026-12-06). Relay uses it through `zbus`. No oFono is needed, and oFono must not run: it conflicts with the native
backend.

| Item | Value |
|---|---|
| Service (session bus) | `org.pipewire.Telephony` |
| Manager object | `/org/pipewire/Telephony` (`org.ofono.Manager`: `GetModems`, `ModemAdded`, `ModemRemoved`; plus `ObjectManager`) |
| Audio gateway (the phone) | `org.pipewire.Telephony.AudioGateway1`: `Dial(s)`, `HangupAll()`, `SwapCalls()`, `HoldAndAnswer()`, `ReleaseAndAnswer()`, `SendTones(s)`; properties `Address`, `SpeakerVolume`, `MicrophoneVolume` |
| Audio transport | `org.pipewire.Telephony.AudioGatewayTransport1`: `Activate()` opens the SCO audio link (sends `AT+BCC` when codec negotiation is supported); properties `State`, `Codec`, `RejectSCO` (read/write) |
| Call | `org.pipewire.Telephony.Call1`: `Answer()`, `Hangup()`; properties `LineIdentification`, `IncomingLine`, `Name`, `Multiparty`, `State` (`incoming`, `dialing`, `alerting`, `active`, `held`, `waiting`, `disconnected`) |
| Errors | `org.pipewire.Telephony.Error.{Failed,NotSupported,InvalidFormat,InvalidState,InProgress,CME}` |

**Configuration.** WirePlumber enables `hfp_hf` in `bluez5.roles` and uses `bluez5.hfphsp-backend = "native"` by
default; the Telephony service (`bluez5.telephony-dbus-service`) defaults to on in `telephony.c`. Relay checks for
`org.pipewire.Telephony` on the session bus at start and, if it is missing, shows a fix-it card with this drop-in:

```
# ~/.config/wireplumber/wireplumber.conf.d/90-relay-bluetooth.conf
monitor.bluez.properties = {
  bluez5.roles = [ a2dp_source bap_source hfp_hf hfp_ag ]
  bluez5.hfphsp-backend = "native"
}
```

The roles leave out `a2dp_sink` and `bap_sink` on purpose: with them the computer becomes a speaker for the phone
and every app's audio follows. Relay also drops A2DP at runtime for any bonded phone (BlueZ `DisconnectProfile`
0x110A whenever a `MediaTransport1` appears), so the default configuration of a distribution is covered too.

Which WirePlumber section passes the `bluez5.telephony*` keys to the plugin is *verify* (S1).

**`RejectSCO` is how a call stays on the phone.** With `RejectSCO = true` the desktop refuses the phone's audio
connection, so a call answered on the phone stays on the phone even while HFP is connected. Relay sets
`RejectSCO = true` on every AG it manages and calls `AudioGatewayTransport1.Activate()` only when the user picks
"Answer" or "Continue on computer". Without this, Android routes every call to the laptop as soon as HFP connects,
the usual annoyance of pairing a laptop with a phone.

**Landed, untested (*verify*, S1):** `apps/desktop/src/telephony.rs`. When a call starts, the desktop looks for an
`AudioGateway1` under `org.pipewire.Telephony` and sets `RejectSCO = true` on every transport. If one is there, the
call window offers **Answer here** / **Continue here**: `RejectSCO = false`, `Activate()`, then `Answer()` on an
`incoming` `Call1`. Otherwise the window says to connect the computer over Bluetooth. Not yet run: the dev machine
has PipeWire 1.0.5 and the emulator has no Bluetooth. Move to phone, guided bonding and default-device switching
are still to do.

## 3. Windows backend (spike S2)

Windows exposes HFP HF through `Windows.ApplicationModel.Calls`: enumerate HFP-capable phones, call
`PhoneLineTransportDevice.RegisterApp()` and `Connect()`, then use `PhoneLine.Dial` and the call events; the
`PhoneCallAudioDevice` enum distinguishes local from Bluetooth HFP audio. The open-source MyPhone project reports
that it could connect and place calls but **failed to get SCO audio** from its app package. Phone Link may also hold
the line exclusively. Until the spike proves two-way audio, Windows gets call notifications, media pause and
"answer on phone" only, and the desktop does not list the `call` capability.

## 4. User flows

### First-time setup (once)

1. Desktop Settings, Calls shows **Set up calls with <phone>** while that phone is online and not bonded; the call
   window has the same **Set up** next to its Bluetooth hint.
2. Guided Bluetooth bonding ([`06-security-pairing.md`](06-security-pairing.md) §4): the computer turns
   discoverable and sends `calls.bt {bond:true}`, the phone calls `createBond()`, both OSes show their passkey.
3. From then on, **Connect for calls automatically** (desktop Settings, Calls, on by default): whenever the phone
   comes online on the Relay link, the computer sends `calls.bt`, the phone answers `calls.bt_status {bonded, name}`
   and the computer runs BlueZ `ConnectProfile(HFP AG 0x111F)` on that phone, never `Connect()`, which would bring
   A2DP up too. Like a phone with its car kit: no trip to Bluetooth settings (*verify* S1).
4. Desktop Settings, Calls: **Ring on this computer** (on), **Ringtone**, **Media during calls** (pause, lower or nothing, §5).

### Incoming call

1. The phone's `TelephonyCallback` reports `RINGING` and sends `telephony.state {ringing, number, name}`.
   PipeWire raises a `Call1` with state `incoming` at about the same time, carrying the caller id in
   `LineIdentification`. The desktop treats both as one call when they arrive within 3 s of each other (a phone has
   one ringing call at a time), matching numbers when both sides have one; whichever arrives first starts the UI.
   Landed as `relay_feature_calls::merge`: while the phone reports a call its state wins and a missing caller id
   comes from `LineIdentification` (numbers compared on their last 9 digits); with the Relay link down, `Call1`
   alone shows the call, ringing before active. App calls are never merged (they do not ride HFP).
2. The desktop pauses media (§5) and shows the call window: its own small always-on-top window in the top-right
   corner, opened without taking focus (a plain notification cannot hold three buttons everywhere). The main
   window is never raised. Buttons: **Answer here** (with Bluetooth hands-free), **On phone**, **Decline**; it can
   be hidden for the current call or open Relay's Phone page (desktop doc 09 §4).
3. **Answer**: `Activate()` then `Call1.Answer()`. Audio uses the HFP source and sink nodes; Relay makes them the
   default input and output for the call and restores the previous defaults afterwards.
   **Decline**: `Call1.Hangup()`. **Answer on phone**: hides the toast; the phone keeps ringing.
4. During the call the desktop shows a compact call bar: timer, mute (sets `MicrophoneVolume` to 0, then restores
   it), keypad (`SendTones`), volume, **Move to phone**, **Hang up**.

### Continue a call in progress

- **Phone to computer**: on the desktop call bar or tray, **Continue on computer** calls `Activate()`. On the phone,
  Relay's ongoing-call notification (quiet, shown only while a cellular call is offhook and a computer is online) has
  a **Continue on computer** action that sends `calls.handoff {to:"desktop"}`; the desktop then calls `Activate()`.
  Landed; emulator-verified up to the desktop's `Activate()` attempt (no PipeWire Telephony on the dev machine, S1). The phone cannot move the audio itself (§1), so the desktop always does it.
- **Computer to phone**: **Move to phone** closes the SCO link. Android then routes the call back to the earpiece
  (*verify* per OEM, S1: some phones keep the Bluetooth route; the fallback is the dialer's audio button, which the
  toast explains). How to close SCO from the HF side without hanging up is *verify* (S1): candidates are setting
  `RejectSCO` and dropping the transport, or switching the card profile away from HFP.

### Outgoing call from the desktop

The desktop **Phone** page has a dialer and a contact search (from `contacts.sync`). **Call** runs
`AudioGateway1.Dial(number)` after `Activate()`. Numbers are validated against `[0-9+*#,ABCD]{1,80}` before the
D-Bus call, the same rule PipeWire enforces.

## 5. Pause media during calls

Two signals; either is enough:

1. **Phone state over Relay** (works without Bluetooth): `calls.state` from the deprecated
   `PhoneStateListener.onCallStateChanged` (needs `READ_PHONE_STATE`; with `READ_CALL_LOG` it also hands over the
   number, which `TelephonyCallback` never does). Landed and emulator-verified (`LiveCall.kt`). If a later Android
   drops it, fall back to `TelephonyCallback` plus a `CallScreeningService` for the number (*verify*, S3).
2. **Local call objects** on Linux: any `Call1` appearing on `org.pipewire.Telephony`.

Behaviour (desktop Settings, Calls, **Media during calls**: Pause, Lower, Nothing):

| Option | Action |
|---|---|
| Pause media (default) | Pause every MPRIS player (Linux) or GSMTC session (Windows) whose status is `Playing`; remember their ids |
| Lower volume | Set each playing player's MPRIS `Volume` to 20 % of its own and remember the old value; a player that refuses or ignores the write (Chromium accepts and ignores it) is paused instead, its volume put back |
| Do nothing | |

The pause happens on ringing and on dialing. When the call ends (`idle`, or all `Call1` objects gone) Relay waits
2 s, then resumes **only the players it paused** that are still paused, and restores the volume. A player the user
started or stopped during the call is left alone. Browser video (YouTube in Firefox or Chrome) is covered because
browsers expose MPRIS and GSMTC sessions.

The phone needs no counterpart: Android already pauses its own media for calls.

**Landed (Linux, MPRIS):** pause or lower on `ringing` or `offhook`, undo after 2 s on `idle`: play only the players
Relay paused that are still `Paused`, restore a volume only while it still reads what Relay set (read back uncached,
polled up to 300 ms because VLC applies it asynchronously) (`apps/desktop/src/mpris.rs`). The Settings choice is the
`call_media` meta key (doc 11). Verified with VLC and Chromium for all three choices, including a volume changed
during the call (kept). Windows GSMTC is still to do.

## 6. Edge cases

- Two computers bonded: only the computer the user acts on calls `Activate()`; the others keep `RejectSCO = true`
  and only show the toast.
- Dual SIM: show `IncomingLine` when present.
- Call waiting: the toast shows **Hold and answer** (`HoldAndAnswer()`) and **End and answer** (`ReleaseAndAnswer()`).
- Withheld caller id: `LineIdentification == "withheld"` shows "Private number".
- Bluetooth off or out of range: call controls grey out with the reason; notifications and media pause still work
  over Wi-Fi.
