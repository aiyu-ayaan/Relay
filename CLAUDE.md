# Relay

Android and desktop ecosystem app: every KDE Connect feature (notifications, clipboard, share, media, find, run
commands, SMS, remote input) plus Apple-style continuity, above all **continuing a cellular call on the computer**
over Bluetooth HFP, with media pausing automatically during calls. Rust desktop app (Slint, Material 3 components,
tray, always running), native Android app (Kotlin, Compose, Material 3 Expressive, foreground service, Quick
Settings tile, "Your devices" screen). Pairing by QR scan or typed code, copied from Switchboard (`../Switchboard`).
UI matches the owner's apps Worth (`../Worth`) and Switchboard.

Status: M1/M2 in progress (workspace, relay-core, tokens, brand mark landed). Tasks: `development/TODO.md`.

## Read first

| Need | File |
|------|------|
| What and why, Apple mapping | `development/docs/01-vision.md` |
| Feature parity with KDE Connect, feasibility, phase | `development/docs/02-features.md` |
| MVP scope, non-goals, definition of done | `development/docs/03-mvp.md` |
| Components, repo layout, process models | `development/docs/04-architecture.md` |
| Discovery, frames, message catalog, transfers | `development/docs/05-protocol.md` |
| Pairing, handshake, Bluetooth bonding, what a phone may do | `development/docs/06-security-pairing.md` |
| Call continuity (PipeWire Telephony, `RejectSCO`), media pause | `development/docs/07-calls-and-media.md` |
| Android service, permissions, tile, screens | `development/docs/08-android.md` |
| Desktop stack, tray, window, platform backends | `development/docs/09-desktop.md` |
| Colours, type, shape, motion | `development/docs/10-design-system.md` |
| SQLite schema, Room, settings | `development/docs/11-data-model.md` |
| Decisions D1–D9, open sign-offs O1–O4 | `development/docs/12-decisions.md` |
| Verified claims, sources, open spikes S1–S6 | `development/docs/13-research-and-sources.md` |
| Toolchain, tests, MVP checklist, release | `development/docs/14-build-test-release.md` |

Update the matching doc and `TODO.md` in the same commit as any change that alters them. Architecture changes
update the diagrams in `04-architecture.md`; new messages go into the catalog in `05-protocol.md`.

## Layout (see `04-architecture.md`, decision D10: modules by responsibility)

- `crates/relay-core`: protocol types and crypto; rlib for the desktop, cdylib for Android (JNI). Copied from
  Switchboard `core/` (D4).
- `crates/relay-store` (SQLite, identity), `crates/relay-feature` (Feature trait), `crates/relay-link` (TLS, server,
  handshake, pairing, mDNS), `crates/features/<name>` (one crate per feature), `crates/relay-service` (wires them).
- `apps/desktop`: Slint UI and tray, binary `relay`; every user-visible string in `ui/*.slint` via `@tr()`.
- `apps/android`: `:app` (`com.aiyu.relay`), `:core:strings` (**all `strings.xml`**), `:core:designsystem`,
  `:core:model`, `:core:native` (JNI), `:core:data`, `:core:link` (service), `:feature:<name>` per feature.
- `design-system/`: seed, `gen.mjs`, generated `scheme.json`, `Color.kt`, `theme.slint`, brand mark.
- `development/`: agent docs and `TODO.md`.

## Hard rules

1. Call audio never goes over the network; only Bluetooth HFP carries it. The Relay link carries call state and
   commands only.
2. Every byte between devices goes through the `relay-core` frame cipher. No plaintext side channels, no cloud.
3. Paths, names and URLs from a peer are untrusted: clean names, refuse `..`, write only into the received-files
   folder, fetch artwork only from `file://` or public `http(s)`.
4. Run commands are defined on the desktop; a phone sends an id, never a command string. Remote input is off by
   default.
5. Resume only the media players Relay paused.
6. Android: strings only in `:core:strings`; features never depend on each other; colours only through `MaterialTheme.colorScheme`; spacing through `Dimens`;
   motion through `MaterialTheme.motionScheme`; status never by colour alone.
7. Desktop: strings only in `apps/desktop/ui` via `@tr()`; Slint UI on the main thread, service on tokio; communicate through the `UiCommand` / `ServiceEvent`
   channels. No local control port.
8. A security fix in `relay-core` or Switchboard's `core` is ported to the other (D4).
9. Unverified platform claims carry a *verify* marker that points to a spike in doc 13.

## Priorities

Performance first on both apps (always-on service and tray): no main-thread I/O, R8 and baseline profile on
Android, idle desktop near zero CPU. UI must look deliberate, tested on the emulator before commit.

## Conventions

- Commits: `type(scope): summary` in the imperative, under 72 characters, with a body for anything not obvious.
  Types: `feat`, `fix`, `docs`, `refactor`, `test`, `chore`, `build`, `ci`, `perf`, `style`, `revert`. Scopes:
  `android`, `desktop`, `core`, `service`, `calls`, `devdocs`, `design`, `root`, `ci`.
- Never add a co-author trailer or AI attribution. Commit with the repository's git identity.
- Do not push unless the owner asks.
- `development/` is for AI agents: docs in `development/docs/`, tasks in `development/TODO.md`.
- Track work on the "Aiyu Dev Board" (GitHub project #4) under `[tracking] Relay MVP`, once the repository exists.

## Commands (see `14-build-test-release.md`)

```bash
pnpm setup         # install everything once
pnpm dev           # desktop and Android together; pnpm dev:desktop / pnpm dev:android for one
pnpm test          # cargo test --workspace, then Android unit tests
pnpm lint          # clippy -D warnings, rustfmt check
```
