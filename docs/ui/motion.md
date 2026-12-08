# Motion & Micro-interactions — Syna

Status: M0.1 proposal. Complements `design-system.md`; the tokens and component rules there
win if they conflict. The interactive reference is
[`../../prototype/ui/syna-ui.html`](../../prototype/ui/syna-ui.html).

## 1. Principles

1. **Purposeful.** Every animation explains a state change: sent, delivered, joined,
   switched, expired, verified. If it does not explain something, remove it.
2. **Perceptible.** Human visual reaction time is roughly 200–250ms, so an
   interactive state change shorter than that can be over before it is registered.
   State changes, reveals, and transitions therefore use **≥260ms**. The one
   exception is press-down feedback: direct manipulation must acknowledge the
   finger immediately (90ms) and is not a transition the user waits for.
3. **Consistent.** The same event uses the same motion everywhere. A send is a send, a
   sheet is a sheet, a server switch is a server switch.
4. **Quiet.** Motion supports trust and calm. No confetti, bouncing logos, looping glow,
   parallax, or looping security-badge pulses. A slow low-contrast badge sheen is allowed;
   security states themselves are immediate.
5. **Accessible.** Respect reduced motion, never rely on animation alone, keep focus and
   screen-reader announcements correct, and avoid motion that can trigger vestibular
   discomfort.
6. **Cheap.** Animate transform and opacity, not layout. Keep lists at 60/120fps on
   mid-range Android devices.

## 2. Tokens

| Token | Duration | Use |
|---|---|---|
| `press` | 90ms | Press-down acknowledgement only |
| `micro` | 260ms | Toggle, selection, color, small state change |
| `fast` | 260ms | Send, status line, badge, small fade |
| `switcher` | 280ms | Anchored server switcher dropdown |
| `standard` | 280ms | Avatar crossfade, row state, tab content |
| `server-switch` | 300ms | Server chip/name crossfade |
| `sheet` | 320ms | Bottom sheet, dialog, drawer |
| `screen` | 320ms | Full-screen task, onboarding step |
| `reveal` | 280ms | QR/card/badge reveal |
| `slow` | 400ms | Rare onboarding illustration only |

The Compose implementation names these `SynaMotion.PressMs`, `StateMs`,
`StateSlowMs`, `ScreenMs`, `SheetMs`, `RevealMs`, `ToastMs`, and
`InteractiveMinMs`; keep this table and `Motion.kt` in sync. New interactive
animations must use a token at or above `InteractiveMinMs`, except press-down.

Easing: standard `cubic-bezier(0.2, 0, 0, 1)`; enter decelerate; exit accelerate. Sheets use
a critically damped spring (`dampingRatio = 0.9`, `stiffness = 500`), no bounce. Security
states are `0ms` and appear immediately.

Reduced motion: replace movement with a 120ms crossfade or instant state. Keep progress
indicators and timer text. No looping animation except purposeful indeterminate progress,
typing dots, voice recording, and the slow badge sheen; all three freeze under reduced
motion.

Haptics: light impact on send; selection tick on long-press; warning notification on
failure; no haptics for passive animations. Respect system haptics settings.

## 3. Global choreography

| Moment | Motion | Duration | Notes |
|---|---|---|---|
| App launch | Content fade in from 0.98 scale | 320ms | No splash animation; OS splash only |
| Tab switch | Content crossfade + 4dp rise; active pill morph | 280ms | Keep scroll positions |
| Open chat | Shared-axis horizontal slide (list → chat) | 320ms | Predictive back reverses |
| Back | Reverse shared-axis slide | 300ms | No fade-through |
| Open sheet | Spring up + scrim fade | 320ms | Drag to dismiss |
| Dialog | Scale 0.96 → 1 + fade | 280ms | Not for security states |
| Snackbar | Slide up 12dp + fade | 280ms | One at a time |
| Server switch | Server chip crossfade; chat list fade 260ms | 300ms | Old connection closes; show connecting state |
| Theme / wallpaper change | Crossfade colours and wallpaper | 320ms | Decode before crossfade; no flash |
| Server switcher | Anchored dropdown under the chip; active check | 280ms | Full profile list; one active in v1 |
| Badge sheet | Spring up + scrim | 320ms | Verification details |
| Connection loss | Banner slide down 8dp; status dot fades to warning | 300ms | Do not animate repeatedly |
| Reconnect | Dot crossfade to success; banner fades | 300ms | No celebratory animation |

## 4. Micro-interaction catalog

### 4.1 Buttons and tabs

- **Press:** scale 0.97–0.98, 90ms; release 260ms. Use `graphicsLayer`, not layout.
- **Primary action:** no ripple beyond the platform; a subtle accent glow is optional and
  only on press.
- **Tab:** icon lifts 1–2dp and the active pill scales 0.9 → 1; 280ms. No bounce.
- **Long-press:** scale 0.98 + selection haptic; context sheet after 300ms.
- **Disabled:** no animation; crossfade to 38% opacity 260ms.

### 4.2 Chats list

- **New message:** row preview crossfades 260ms; unread badge pops 0.8 → 1.08 → 1, 260ms.
- **Reorder:** animate item placement 180ms; no wobble.
- **Read:** unread badge fades/scales down 260ms; bold name crossfades to regular.
- **Mute:** bell icon crossfades; row color 120ms.
- **Press:** background 260ms; scale 0.995.
- **Server badge:** appears once on data load with 280ms fade/scale 0.9 → 1; then a slow
  6–8s ambient sheen (see §4.6). Invalid/removed badge disappears with 80ms fade; no bounce.

### 4.3 Message send and delivery

- **Send:** bubble rises 8dp + fades 0 → 1, 280ms; composer clears immediately.
- **Send button:** scale 1 → 0.88 → 1 with a slight rotate (-8°), 280ms; light haptic.
- **Delivery status:** there are no per-bubble ticks. The quiet below-run `Sent`/`Seen`
  line crossfades in 260ms when the last outgoing message changes. Never show `Seen`
  without a client receipt.
- **Retry:** failed icon shakes 2dp twice? No. Use a 260ms danger crossfade and a visible
  Retry action; no shake.
- **New incoming:** bubble rises 8dp + fades, 280ms; if the user is at the bottom, scroll
  follows; otherwise show a “new messages” pill.
- **Group send:** per-member delivery counts crossfade, not spin.

### 4.4 Typing and voice

- **Typing:** three dots translate up 3dp and fade; 1.1s loop while typing. Reduced motion:
  static dots plus “typing” text.
- **Voice record:** mic button scales 1.08 and pulses a 7dp accent ring; 1s loop only while
  recording. Waveform bars animate 55ms stagger only while recording; timer text updates
  each second.
- **Voice idle:** the waveform is static. Do not animate it before playback.
- **Voice playback:** bars animate only while playing; play/pause crossfades 80ms and
  freezes the waveform on pause. Progress advances linearly. Only one voice plays.
- **Voice send:** waveform collapses into the bubble with 260ms fade; no slide.
- **Voice arrival:** same as incoming message; no autoplay.

### 4.5 Avatars and profiles

- **Avatar update:** old image crossfades to new with a 1.02 → 1 scale, 280ms. The edit
  badge fades out during upload and back in on success.
- **Avatar upload:** progress ring around the avatar; determinate if bytes are known.
- **Fit screen:** image settles with a 280ms spring; no bounce.
- **Profile open:** avatar shared-element transition 320ms if the platform supports it;
  otherwise crossfade.
- **QR reveal:** card scales 0.98 → 1 + fade, 280ms; no spinning QR.

### 4.6 Server identity and badges

- **Server switch:** chip name/avatar crossfade 300ms; list content fades 260ms; connection
  dot animates only while connecting.
- **Server profile:** avatar/header crossfade 280ms; fingerprint appears immediately (no
  typewriter effect).
- **Badge reveal:** badge fades/scales 0.9 → 1, 280ms; one-shot.
- **Badge ambient:** gold/blue badges use a very slow 6–8s low-contrast sheen in chat rows,
  Server Profile, and the badge sheet. It is a surface highlight, not a pulse. Reduced
  motion disables it. Never use ambient motion as the only trust signal.
- **Badge legend / verification sheet:** 240ms spring; badge rows fade in with 40ms
  stagger, max 4 rows; issuer/fingerprint text appears immediately.
- **Pin change / new identity / key error:** **no animation**. Full-screen or banner state
  appears immediately; haptic warning. Do not animate security warnings.

### 4.7 Disappearing messages

- **TTL set:** timer chip fades in 260ms; chat header shows a small timer icon.
- **Countdown ring:** 1s linear rotation/trim; last 3 seconds a subtle 1.02 pulse, not a
  flashing red.
- **Expiry:** bubble fades and scales 0.98 over 280ms, then collapses height with
  `animateContentSize` 280ms. No explosion, no “poof” illustration.
- **Burn after reading:** on open, the ring starts; after the timer, the same quiet
  expiry. The sender’s copy expires after the burn receipt or fallback.
- **Screenshot/screen record:** no animation; show a quiet notice.
- **Reduced motion:** text countdown only; no ring animation.

### 4.8 Contacts and presence

- **Add contact:** QR scan success scales the avatar 0.9 → 1 + fade, 280ms.
- **Verification:** key icon fades in 260ms; no green shield burst.
- **Block:** row crossfades to muted 260ms; no slide.
- **Online/connection:** status dot crossfades; no pulsing except while connecting.

### 4.9 Server GUI

- **Wizard step:** content crossfades 280ms; progress dots move 280ms; no page slide on
  desktop.
- **Setup code:** code appears immediately; countdown ring animates 1s linear; regenerate
  crossfades 120ms.
- **Dashboard cards:** numbers count up only on first load, 240ms; updates crossfade 260ms.
  No continuous charts animation.
- **Server avatar upload:** same crossfade 180ms; fit dialog 240ms.
- **Badge:** read-only; 260ms fade on load; invalid badge shows a warning, no animation.
- **Destructive dialogs:** 280ms scale/fade; the confirm button does not pulse.

## 5. Motion anti-patterns

- No confetti, fireworks, sparkles, or particle effects.
- No looping pulse or confetti on security badges, verified marks, or server identities;
  only the slow low-contrast sheen described above.
- No animated padlocks, shields, or “encryption” wallpaper.
- No typewriter text for fingerprints, IDs, or setup codes.
- No bounce on sheets or dialogs; no elastic overshoot on lists.
- No layout animations on every message; only on expiry/collapse.
- No animation that delays reading a security warning.
- No interactive state transition below 250ms; use `SynaMotion.InteractiveMinMs`.
  Press-down acknowledgement is the only immediate exception.
- No auto-playing voice/video; no animated thumbnails that consume CPU while scrolling.
- No skeleton shimmer on content that is already cached.
- No motion that implies a message is delivered/read before the protocol says so.

## 6. Compose implementation

- Use `animateFloatAsState`, `animateColorAsState`, `AnimatedVisibility`,
  `AnimatedContent`, `Crossfade`, and `animateContentSize`.
- Use `Modifier.graphicsLayer` for scale/translation; avoid animating padding/size in hot
  paths.
- Use `LocalMotionDurationScale` / `MotionDurationScale` to honor system animation scale.
  This build reads `Settings.Global.ANIMATOR_DURATION_SCALE` because the Compose version in
  use does not expose a composition-local; Compose still scales standard animation specs.
- Use `rememberInfiniteTransition` only for typing dots, voice recording, and
  indeterminate progress. Cancel when the screen is not visible.
- Use stable keys in `LazyColumn`; animate item placement only when necessary.
- Sheet: `ModalBottomSheet` with a critically damped spring; scrim 180ms.
- Shared element transitions: opt-in per platform, with a crossfade fallback.
- Test on a mid-range Android device at 60Hz and a flagship at 120Hz; profile with
  Macrobenchmark/Perfetto.
- Respect `prefers-reduced-motion` equivalent (`Settings.Global.ANIMATOR_DURATION_SCALE`
  / Compose motion scale). This pre-release honors the system setting; a separate in-app
  reduced-motion switch is not implemented yet.

## 7. Interaction prototype

Open `prototype/ui/syna-ui.html` in a browser. It includes:

- Coral/Teal accent switch; theme/background presets are specified in `themes.md`
- Chats / Chat / Profile & Server screens
- Click-to-send with bubble rise and below-run Sent/Seen line
- Press-to-record voice with waveform pulse
- Server chip switch with crossfade
- Gold/blue badge reveal
- Avatar upload/crossfade
- Full Chat Info page; name/avatar opens a lightweight profile sheet
- 8-second disappearing message countdown and quiet expiry
- Motion lab buttons for each micro-interaction
- Reduced-motion media query

This is a design prototype, not production code. The Compose implementation must follow
the tokens and accessibility rules above.
