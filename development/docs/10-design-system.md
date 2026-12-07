# Relay: design system

Material 3 on both apps, matching the owner's other apps. **Android**: Material 3 Expressive on Jetpack Compose,
same rules as Worth (`../Worth/development/docs/04-DESIGN-SYSTEM.md`) and Switchboard (`../Switchboard/design-system/MASTER.md`).
**Desktop**: Slint Material 3 components, themed from the same generated tokens. Where this file is silent, Worth's
design system applies on Android.

## 1. Colour

- **Seed**: Relay Violet **`#7B4FD6`**, tertiary from **`#E5654B`** (coral) for call and attention states. Switchboard
  and Worth use indigo and Findex uses teal, so violet tells Relay apart on the launcher and in the tray. Open
  sign-off O1 in [`12-decisions.md`](12-decisions.md).
- **Android**: dynamic colour on Android 12+ by default (Settings toggle); the seed scheme is the fallback.
- **Generation**: `design-system/gen.mjs` (copied from Switchboard's `gen2.mjs`) uses material-color-utilities to
  write `design-system/scheme.json` with light and dark schemes and the full surface container ladder. It also emits:
  - `apps/android/core/designsystem/.../theme/Color.kt`
  - `apps/desktop/ui/theme.slint` (globals the Material library reads; *verify* the token-override API of Slint
    Material 1.x, S4)
- **Status colour**: connected green `#1B6D3A` / `#8BD8A0` (Switchboard value) is the only colour outside the
  scheme. Status is never colour alone: always an icon and a word ("Connected", "Searching", "Off").

| Role | Use in Relay |
|---|---|
| `surface` | Screen and window background |
| `surfaceContainerLow` | Device cards at rest, list rows |
| `surfaceContainer` | Section cards, navigation rail (desktop) |
| `surfaceContainerHigh` | Bottom sheets, call bar, pairing dialog |
| `primaryContainer` | Connected device card highlight, active tile, selected nav item |
| `secondaryContainer` | Action pills (Send file, Clipboard, Ring), chips |
| `tertiaryContainer` | Incoming call toast, Ring my phone in progress |
| `errorContainer` | Forget, failed transfer, pairing failed |

## 2. Typography

Android: Roboto Flex (system default), emphasized roles for headlines as in Worth. Desktop: Slint Material's type
scale with Roboto Flex bundled (Linux desktops may lack it; Inter is the fallback). Body text never below 14 sp/px.
Battery levels, timers and transfer sizes use tabular figures.

| Role | Use |
|---|---|
| `displaySmall` (emphasized) | Call timer on the call bar, pairing code |
| `headlineMedium` (emphasized) | Screen titles (Your devices) |
| `titleMedium` | Card titles (device names) |
| `bodyLarge` / `bodyMedium` | Rows, notification text |
| `labelLarge` | Buttons, pills, tile subtitle |

The typed pairing code uses a monospace face at `displaySmall`, grouped `XXXX-XXXX-XXXX`.

## 3. Shape

Worth's shape scale applies. Relay-specific:

- Device icon containers use `MaterialShapes`: laptop `Cookie9Sided`, desktop tower `Clover4Leaf`, phone
  (on desktop) `Pill`. Press morphs to a circle (Android).
- Device cards: `largeIncreased` (20 dp). Grouped lists: 16 dp outer, 4 dp inner corners, 2 dp gaps (Findex rule).
- Call toast and pairing dialog: `extraLarge` (28 dp).
- Desktop: Slint Material defaults; the window uses 12 px corner radius where the platform allows.

## 4. Motion

Android: `MaterialExpressiveTheme(motionScheme = MotionScheme.expressive())`; specs from `MaterialTheme.motionScheme`
only, never ad-hoc tweens (Worth rule). Shared elements go through `:core:designsystem` `motion/Shared.kt`
(`relaySharedBounds`, `relaySharedElement`, `SharedKeys`); `:app` owns the `SharedTransitionLayout`. Bounds use
`slowSpatialSpec` for screen-sized containers, cross-fades `defaultEffectsSpec`.

| Interaction | Spec |
|---|---|
| Device connects | Status pill morphs (outline to filled) with `fastSpatialSpec`; icon container shape morphs once |
| Searching | `LoadingIndicator` (expressive) inside the device icon container |
| Onboarding to Your devices | Brand mark `sharedElement` (`SharedKeys.BRAND`); Get started morphs into the Add a computer FAB (`ADD`) |
| FAB to Add a computer | Container transform, `sharedBounds` (`ADD`); the screen remeasures, the FAB scales. The only container transform between destinations: the FAB *is* the thing it opens |
| Hierarchical screens (Settings, notification apps, media and remote control) | Shared axis X in the `NavHost` (`MainActivity`): forward slides in 30 dp from the end with a fade on `defaultSpatialSpec` / `defaultEffectsSpec`, back reverses. A gear icon is a command, not a container, so it never morphs into a screen |
| Scan QR / Enter code card to its step | Container transform inside the pairing `AnimatedContent` (`SCAN`, `CODE`) |
| Card to device detail | Plain bottom sheet: `ModalBottomSheet` draws in its own window, shared bounds cannot reach it |
| Transfer progress | `LinearWavyProgressIndicator` |
| Pairing success | Fingerprint chips stagger in, 30 ms apart |
| Incoming call (desktop toast) | Slides up 24 px and fades in over 200 ms; ring pulse on the avatar |
| Predictive back | `enableOnBackInvokedCallback` on; `NavHost` seeks its pop transitions with the gesture, so every screen previews the one beneath; the leaving screen shrinks to 90% and drifts with the finger. Inner `BackHandler`s are enabled only while they have an inner step to pop (pairing), otherwise they would swallow the preview |
| Desktop page switch | `Enter` (`components.slint`): fade over `Motion.medium` while rising 12 px and settling from 98% scale over `Motion.long`, emphasized decelerate; the flip is set by a one-frame `Timer` because a change made in `init` is not animated |
| Desktop alerts panel | Fade in and scale from 94% out of the toolbar edge, same specs |
| Desktop call window | Its card fades in and settles from 94% out of the top-right corner, same specs |
| Desktop Ringing dialog | Same as ConfirmDialog: scrim fade, card rises 16 px |

**Reduced motion**: Android `ANIMATOR_DURATION_SCALE == 0` and the desktop OS "reduce animations" setting turn
shape morphs and pulses into plain fades.

## 5. Spacing and layout

8 dp grid, Worth's `Dimens` (`xxs 2 · xs 4 · sm 8 · md 12 · lg 16 · xl 24 · xxl 32 · xxxl 48`). Touch targets
≥ 48 dp. Android layouts hold at 320 dp wide and 1.5 font scale. Desktop window minimum 720 × 520, navigation
rail collapses labels under 900 px.

## 6. Components (Android)

- Bottom sheets: Worth §7 rules (forms skip partial expansion, every sheet scrolls).
- Home uses a large top app bar plus an extended FAB (**Add a computer**). No bottom navigation: Relay has one main
  screen, unlike Worth's five tabs.
- Feature rows: `ListItem` with leading `MaterialShapes` icon, trailing `Switch` or chevron.
- Permission chips: `PermissionChip` (`:core:designsystem`), an `AssistChip` with a warning icon and the grant's
  name; TalkBack reads "Not allowed" as its state. Tapping asks for the grant (system dialog or its Settings page).
- Fix-it cards: `FixItCard`, tertiary shape icon, title, what breaks, then chips or a button (Add a computer's
  local-network card, Your devices' permissions card). Only for grants a feature cannot work without; opt-in grants
  (camera, Bluetooth, open apps, screen control) never get a card or chip outside Settings.

## 7. Brand mark

**"Baton"**: two arcs pass a dot between them, the moment a call, file or clipboard hops between devices. Built
with the `logo-design` skill from two 88-unit arcs and a 20-unit dot on a 256 grid (`design-system/brand/`, with a
README). The doc's first idea (phone and laptop rectangles joined by an arc) read as headphones or a padlock at
small sizes and was dropped. Primary on primaryContainer for the launcher tile; one-colour variants for the Android
themed icon and the tray (`tray-on.svg`, `tray-searching.svg`).

## 8. Accessibility

- Every icon-only button has a content description / Slint `accessible-label`.
- Status always has text, not colour alone.
- Call toast buttons are reachable by keyboard (Enter answers, Esc declines is **not** used: Esc dismisses only).
- Contrast: scheme roles only, checked at generation time (≥ 4.5:1 for text).
