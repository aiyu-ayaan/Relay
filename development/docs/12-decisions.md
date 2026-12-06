# Relay: decisions

Each decision has an id; later changes amend it ("D7 amending D3") instead of rewriting history.

## D1. Desktop UI: Slint with Material 3 components

**Decision.** The desktop app is pure Rust with Slint and the Slint Material 3 components (1.0, 2025-09-26), with
Slint's `SystemTrayIcon` (1.17, 2026-06-24) for the tray.

**Why.** The owner asked for a fully Rust desktop with Material 3. Slint is native-rendered (no webview), idles at
a small memory footprint suited to an always-running tray app, ships an official Material 3 component set, and now
has a built-in tray element.

**Rejected.**
- *Tauri 2*: Rust core but a webview UI in HTML/JS; heavier idle memory and two languages. Material 3 on the web
  (`@material/web`) is in maintenance mode.
- *Electron* (Switchboard's choice): not Rust, far heavier for an always-on app.
- *iced, egui, gpui*: no maintained Material 3 component set; tray needs separate crates.

**Caveats.**
1. Slint Material is plain M3, **not M3 Expressive**: no shape morphing, expressive motion scheme or wavy progress.
   The desktop matches Android by colour, type and shape tokens, not by every expressive component.
2. Tray behaviour on Wayland compositors without StatusNotifierItem hosts (plain GNOME needs the AppIndicator
   extension) must be tested (S4). Fallback: `ksni`.
3. **Licence**: Slint is available under GPLv3, a royalty-free licence (desktop apps allowed, requires attribution
   such as an "About Slint" notice) or a commercial licence. See O2.

## D2. Android: native Kotlin, Compose, Material 3 Expressive

Matches Worth, Findex, Clavis and Switchboard: same module split, theme rules, motion and components. No
cross-platform UI.

## D3. Own protocol, not KDE Connect compatible

**Decision.** Relay speaks its own protocol ([`05-protocol.md`](05-protocol.md)).

**Why.** KDE Connect's protocol (UDP 1716 identity broadcast, TLS with self-signed certificates trusted on first
pairing, JSON packets) has no PSK pairing by QR or code, and its packet set does not cover call continuity. The
owner asked for Switchboard's pairing. Building on Switchboard's audited core is faster and safer than
re-implementing KDE's protocol and then extending it.

**Cost.** Relay cannot talk to KDE Connect, GSConnect or Zorin Connect clients. A compatibility bridge could be a
later, separate crate.

## D4. `relay-core` is a copy of Switchboard's core, not a shared crate

**Decision.** Copy `Switchboard/core` (crypto, handshake, JNI bridge) into `crates/relay-core`, rename labels
(`relay/code`, `relay/v1`) and give it its own protocol version.

**Why.** Switchboard's protocol types are tied to its operations and its release cycle; sharing a crate would
couple two products' wire formats. The crypto is a few hundred lines. **Rule**: a security fix in either core is
ported to the other in the same week; `CLAUDE.md` says so.

## D5. Call continuity through Bluetooth HFP, desktop as hands-free unit

See [`07-calls-and-media.md`](07-calls-and-media.md) §1. Linux uses PipeWire's `org.pipewire.Telephony` (1.4+), with
`RejectSCO` to keep calls on the phone until the user moves them. Windows is a spike (S2).

## D6. Binary frames for bulk data

Switchboard sends file chunks as base64 inside JSON (33 % overhead). Relay sends file chunks, artwork and vCard
bundles as binary cleartext frames (25-byte header: kind, 128-bit transfer id, offset). JSON stays for control messages.

## D7. Phone is the client, desktop is the server

Same as Switchboard. The phone dials the desktop, so the desktop needs one listening port and Android needs no
inbound connections (which Android networks and battery rules make unreliable). The desktop asks a phone to
reconnect only through an existing link.

## D8. Distribution outside Google Play

Signed APKs on GitHub Releases with in-app update, AppImage and `.deb` for Linux, MSI for Windows. Play policies
restrict SMS, call log and broad storage permissions to narrow app categories.

## D9. Android minimum SDK 31 (Android 12)

`TelephonyCallback` and Companion Device presence observation (`startObservingDevicePresence`) need API 31.
Supporting API 29–30 would mean a second code path (`PhoneStateListener`, no presence wake-ups) for a shrinking
share of devices. Relay targets the latest stable SDK.

## D10. Modules by responsibility, one per feature

**Decision.** Both apps are split into many modules by responsibility instead of Worth's three (`:app`, `:ui`,
`:core`): Android `:app`, `:core:{strings,designsystem,model,native,data,link}`, `:feature:<name>`; desktop crates
`relay-core`, `relay-store`, `relay-feature`, `relay-link`, `features/<name>`, `relay-service`, `apps/desktop`.
All Android strings live in `:core:strings`; all desktop strings in `apps/desktop/ui` through `@tr()`.

**Why.** The owner asked for responsibility-wise modules and one place for strings so i18n stays easy. Feature
modules keep each capability isolated, build in parallel and can be gated by `caps` cleanly.

**Cost.** More Gradle and Cargo boilerplate; a little more build configuration time.

## D11 (amending D1). Relay's own Material 3 components in Slint

**Decision.** The desktop draws its Material 3 components in `apps/desktop/ui/` (navigation rail, cards, buttons,
chips, switches) from the generated `theme.slint` tokens, with Slint's built-in `material` style for the few std
widgets used (text input, scroll view). The separate Slint Material library is not used.

**Why.** It is not vendored in the toolchain, its token-override API is unverified (S4), and own components give
exact control over Relay's tokens, shapes and motion so the desktop matches Android.

## Open sign-offs (owner)

| Id | Question | Default if not answered |
|---|---|---|
| O1 | Seed colour Relay Violet `#7B4FD6` with coral tertiary? | Use it |
| O2 | Licence: GPLv3 (matches KDE Connect, satisfies Slint GPL) or Slint royalty-free with attribution? | GPLv3 |
| O3 | Ship Windows in the MVP without call continuity, or Linux-only MVP? | Ship Windows without calls |
| O4 | App name "Relay" final? (No trademark check done) | Keep |
