# Relay: design docs

Relay is an Android and desktop ecosystem app: every KDE Connect feature, plus Apple-style continuity, including
continuing a phone call on the computer. Rust desktop app (Slint, Material 3), native Android app (Compose,
Material 3 Expressive), pairing by QR or code.

Status: `v0.1.0-alpha.1` — core link, notifications, clipboard, share/handoff, photos, two-way media, call state/dialer, find/commands/lock, Linux & Windows desktop packaging, and release CI implemented; real-phone Wi-Fi/HFP and Windows hardware checks open. Tasks: [`../TODO.md`](../TODO.md).

| # | Doc | What it answers |
|---|---|---|
| 01 | [Vision](01-vision.md) | What Relay is, principles, Apple feature mapping |
| 02 | [Features and parity](02-features.md) | Every KDE Connect plugin and Apple extra, per-platform feasibility, phase |
| 03 | [MVP](03-mvp.md) | MVP, 1.0 and later scope, non-goals, definition of done |
| 04 | [Architecture](04-architecture.md) | Components, repo layout, process models, data flows |
| 05 | [Protocol](05-protocol.md) | Discovery, transport, frames, message catalog, transfers |
| 06 | [Security and pairing](06-security-pairing.md) | Identities, QR and code pairing, handshake, Bluetooth bonding, permissions |
| 07 | [Calls and media](07-calls-and-media.md) | Call continuity over Bluetooth HFP, PipeWire Telephony, media pause |
| 08 | [Android app](08-android.md) | Service, Companion Device Manager, permissions, tile, Your devices, screens |
| 09 | [Desktop app](09-desktop.md) | Slint stack, tray, window, platform backends, paths |
| 10 | [Design system](10-design-system.md) | Colour, type, shape, motion on both apps |
| 11 | [Data model](11-data-model.md) | SQLite schema, Room entities, settings, vault |
| 12 | [Decisions](12-decisions.md) | Decision records D1–D9 and open sign-offs |
| 13 | [Research and sources](13-research-and-sources.md) | What was verified, open spikes S1–S7, prior art |
| 14 | [Build, test and release](14-build-test-release.md) | Toolchain, commands, test plan, MVP checklist, release flow |

Rules: update the matching doc and `TODO.md` in the same commit as any change that alters them. Unverified claims
carry a *verify* marker that points to a spike in doc 13.
