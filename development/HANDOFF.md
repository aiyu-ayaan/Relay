# Handoff: M1 + M2 foundation (branch `feat/m1-m2-foundation`)

Written for the next agent session. Delete or rewrite once M2 is done. Tasks live in `TODO.md`; this file holds the
state, how to test, and the open bugs.

## Goal of this run

M1 + M2 end-to-end: the Android app pairs with the desktop, connects, shows in Your devices and in the desktop's
Devices page and tray. Owner asked for: native Kotlin (performance first), one module per feature on both apps,
all strings in one place, pnpm scripts, beautiful non-generic UI (skills `ui-ux-pro-max`, `material-3`), every
stage tested by the agent (emulator), proper commits, and tracking on the GitHub board.

## Done

| Commit | What |
|---|---|
| `c4f0bf1` | Colour tokens, Baton brand mark |
| `5e0de66` | Docs: modules by responsibility (D10) |
| `24e109e` | `relay-store`, `relay-link` (TLS, handshake, pairing, mDNS), feature seam, battery feature |
| `f92b902` | Desktop: Slint window, own M3 components, pairing dialog, tray |
| `75c308e` | pnpm scripts (`pnpm dev`, `dev:desktop`, `dev:android`, ...), README, no-tray fallback |
| next | Android app: all modules, builds green, pairing UI reaches the desktop |

Android modules: `:app`, `:core:{strings,designsystem,model,native,data,link}`,
`:feature:{devices,pairing,onboarding,settings,battery}`. Root Gradle task `checkStringsOnlyInCoreStrings` fails
the build if any module other than `:core:strings` has `strings.xml`/`plurals.xml`.

## Verified on the emulator (API 37, `emulator-5554`)

- `./gradlew :app:assembleDebug -Pabis=x86_64` is green; `node scripts/dev.mjs` installs and launches.
- Your devices empty state renders (Cookie9 mark, ExtendedFAB).
- Add a computer and Enter code screens render.
- `GET /info` probe to `127.0.0.1:9438` works (phone showed "Pairing with AiyuWithLinux").
- The handshake reaches the desktop. It failed only because of the code-field bug below. A **successful pair has
  not happened yet**.

## Open bugs (fixed in code, not yet re-tested)

1. **Code field scrambled input.** Rewriting the value with dashes moved the cursor: typed `NT5YCKS3U2D3` became
   `NT5Y-KS3U-D32C`. Fix: the field holds the raw code; `GroupedCode` VisualTransformation shows the dashes
   (`feature/pairing/.../PairingRoute.kt`).
2. **Wrong code showed "Can't reach the computer" after 15 s.** The desktop sends a WebSocket Close. OkHttp calls
   `onClosed` only after the client answers, and `DeviceLink` had no `onClosing`, so the attempt hit its timeout.
   Fix: `onClosing` closes and calls `finish()`, which reports `WrongCode` (`core/link/.../DeviceLink.kt`).

## Open bug: Android 17 local network permission (spike S7, not fixed)

- On the API 37 image, starting NSD discovery (Add a computer calls `Discovery.acquire()`) pops a system dialog,
  "Choose a device to connect". The SDK (`platforms/android-37.0/android.jar`) has
  `android.permission.ACCESS_LOCAL_NETWORK`. With targetSdk 37 it gates local network access (*verify*, S7).
- **Emulator tests go through `adb reverse tcp:9438` and `127.0.0.1`. Loopback is not gated, so emulator pairing
  does not prove pairing over Wi-Fi.** A real phone over Wi-Fi must be tested before M2 counts as done.
- Planned fix:
  1. Add `<uses-permission android:name="android.permission.ACCESS_LOCAL_NETWORK" />` to
     `core/link/src/main/AndroidManifest.xml`.
  2. In `OnboardingScreen`, use `RequestMultiplePermissions`: POST_NOTIFICATIONS, plus ACCESS_LOCAL_NETWORK when
     `Build.VERSION.SDK_INT >= 37`. Add a short reason string to `:core:strings`.
  3. In `Discovery.acquire()`, skip NSD when the permission is not granted. In Add a computer, show a fix-it row
     with a button to request it. Typed-address pairing still works.
  4. `LinkManager` and `DeviceLink`: if LAN connects fail with the permission denied, show `Refused` or a fix-it
     message, not an endless backoff.
  5. Confirm the facts on a real device, then update doc 08 (permissions table) and doc 13 (move S7 to Verified).
- Until confirmed, keep a *verify* marker on every claim about this permission (hard rule 9).

## How to test (no access to the owner's screen needed)

```bash
# Desktop, dev profile, headless in Xvfb :99 (never touches the owner's display)
S=/tmp/<scratch>; Xvfb :99 -screen 0 1280x800x24 &
DISPLAY=:99 SLINT_BACKEND=winit-software RELAY_PROFILE=dev RELAY_NO_KEYCHAIN=1 RELAY_DATA_DIR=$S/data \
  RELAY_THEME=light XDG_RUNTIME_DIR=$S/rt ./target/debug/relay &
# Move the window to 0,0 with xdotool; click with mousedown, sleep 0.1, mouseup; grab with
ffmpeg -f x11grab -video_size 1040x700 -i :99+0,0 -frames:v 1 out.png
# Rail "+" (pair) is at about (48,104).

# Android: build, install, adb reverse 9438, launch
cd apps/android && node scripts/dev.mjs
# Screenshot: the emulator has two displays; pass the id
ID=$(adb shell dumpsys SurfaceFlinger --display-id | head -1 | awk '{print $2}')
adb exec-out screencap -d $ID -p > a.png
# Screen is 1080x2400. Typing: adb shell input tap X Y; adb shell input text CODE
# Fresh onboarding: adb shell pm clear com.aiyu.relay.dev
# QR path without a camera (debug manifest only):
adb shell am start -d "relay://pair?v=1&id=..&n=..&k=..&t=..&a=127.0.0.1&p=9438"
```

## Remaining for M1 + M2 (in order)

1. Re-test both fixed bugs, then pair by code and by QR URI. Screenshot the desktop DeviceCard (online with
   battery chip, offline, after Forget) and the phone (light, dark, font scale 1.5, onboarding).
2. Fix the local network permission (above).
3. Polish found in screenshots: emphasized type looked regular weight; debug builds could prefill `127.0.0.1`.
4. Tile and boot receiver: check them on the device. FGS start from `BOOT_COMPLETED` for `connectedDevice` on
   Android 15+ is unverified (spike S3).
5. Docs: doc 08 says `:core:native` NativeCore lives in package `com.aiyu.relay.core` (JNI symbol names). Also add
   the permission and the debug-only deep link. Tick `TODO.md`.
6. Board: update the scope boxes on issues #2 and #3. Leave them In Progress. Do not close them before push and
   real-phone verification.
7. Call the advisor before declaring done.

## Notes for the final report to the owner

- The logo concept checkpoint was skipped (Baton chosen). The owner can still swap it.
- The tray needs a StatusNotifier host. GNOME needs the AppIndicator extension. Without one, closing the window
  quits Relay.
- The FGS/boot rules and `ACCESS_LOCAL_NETWORK` still need verification on a real phone.
- Release builds are signed with the debug key until M7 (marked `shortcut:` in `app/build.gradle.kts`).
