# Syna UI next — full redesign

Status: **new implementation**. Branch `ui/next`, created from `ui/glass-v0.2`.
v6 (`ui/glass-v0.2`, HEAD `91156e1`) is frozen and is **not** the design to iterate on.
`main` stays at v0.1.3 (`bc7fdfb`).

## Why v6 is rejected

The user's defects are real, not polish:

1. **“Worm” lines on buttons** — the continuous `GlassSpecularRim` arc that travels
   around every glass control. It reads as a moving larva, not light.
2. **Rainbow loop jumps** — `rememberGlassAccentBrush` resets a phase; the gradient does
   not wrap. The website already solved this once.
3. **Layout defects and new colour defects** — the UI was patched on top of the old
   production layout; fixed sizes, overlapping buttons, old spacing, old header rows.
4. **Theme colour not applied to every themed font/icon/image** — hardcoded coral and
   `Color(0x...)` values remain outside the token layer.
5. **Buttons overlap** — no responsive layout contract; no 200% font/small-width gate.
6. **Animation quality too low** — worm arcs, reset jumps, heavy recomposition; no
   proper motion system.
7. **Default Material controls remain** — buttons, inputs, switches, chips, sheets,
   menus and dialogs still use the old design in many places.

The conclusion: **redesign, do not patch**. New UI code only. Old UI remains for the
released app; the new debug app uses the new UI package and does not reuse v6 screens.

## Hard requirement

- **≥ 20,000 new Kotlin LOC under `android/app/src/main/java/com/syna/app/ui/next/`**
  (UI code, not docs/tests; verified with cloc / git diff --numstat).
- No padding/repetition to hit the number. The component/screen inventory below is
  sized to produce real code naturally.
- No edits to the old UI to make the new one work. The new package must stand alone.
- Reuse only the data/security/repository layer and the existing Backdrop dependency.
  Do not change encryption, protocol, server semantics, or the QR/perf data-layer fixes.

## Non-negotiable visual rules

### Light, not worms
- **No continuous travelling rim arc.** A static fixed specular edge on the top-left,
  a hairline rim, and a press-only short glint. Nothing crawls while idle.
- The background remains pure (black / deep grey / paper) or a custom nebula; no
  decorative fields behind content by default.
- Glass is the material of **controls**, not content panels/cards/rows/bubbles.
  But every interactive control must use the new glass kit; no default Material button,
  text field, switch, checkbox, chip, tab row, nav bar or sheet action.

### Rainbow that loops
- The accent is a **seamless periodic flow**, never a phase reset.
- API 33+: one AGSL RuntimeShader with a periodic palette / tiled gradient; time is a
  draw-only uniform; no per-frame recomposition or shader allocation.
- API <33: a static gradient, or a seamless crossfade; no jump.
- Reduced motion freezes to a static frame.
- Acceptance: a 10-second capture shows no discontinuity; no frame allocates a new
  shader; only the controls that need the accent animate.

### One token source
- All colours/typography/spacing/radii/motion come from `ui/next/theme/`.
- No `Color(0x...)`, `GlassCoral`, or literal accent in screens/components. A token
  audit script/test must fail the build on violations.
- All accent-coloured text, icons, glyphs, selected states, unread badges, server
  glyphs, empty-state illustrations and tinted images use the active token. User
  photos and QR codes keep their required colours.
- Theme changes must update every themed element, not just buttons.

### Responsive by construction
- New layout primitives: `FlowRow`, `BoxWithConstraints`, `WindowInsets.safeDrawing`,
  `navigationBarsPadding`, `imePadding`, min 48dp targets, no fixed heights that can
  overlap at 200% font or 320dp width.
- Acceptance matrix: 320dp, 360dp, 412dp; font 100% and 200%; light/dark; pure/nebula;
  IME open; reduced motion; API 35 and API 30. No overlapping bounds in UI tests or
  manual screenshots.

## Package layout

```
ui/next/
  theme/        tokens, typography, colour schemes, accent shader, motion, backgrounds
  glass/        glass material, static rim, press, shader uniforms, fallbacks
  controls/     buttons, icon buttons, FAB, segmented, tabs, nav, switch, checkbox,
                radio, slider, text field, search, dropdown, menu, sheet, dialog,
                toast, chip, badge, avatar, progress, tooltip, list rows, dividers
  layout/       responsive scaffolds, headers, safe-area content, bottom action bars
  screens/      onboarding, app lock, chats, contacts, profile, appearance, chat,
                group chat, search, settings, qr, media, about
  state/        UI models, derived state, navigation contract
  preview/      gallery screens and debug entry
```

## Control inventory (all new)

- GlassButton (primary/secondary/tonal/ghost/danger; sm/md/lg; icon start/end;
  pressed/focused/disabled/loading; haptic; 48dp target; no worm).
- GlassIconButton, GlassFab, GlassActionButton (promise state).
- GlassSegmentedControl, GlassTabs, GlassNavBar (3 destinations, moving lens).
- GlassSwitch (swell knob), GlassCheckbox, GlassRadio, GlassSlider.
- GlassTextField, GlassSearchField (focus, clear, error, helper, counter, IME).
- GlassSheet, GlassDialog, GlassMenu, GlassDropdown, GlassPopover, GlassToast.
- GlassChip, GlassBadge, GlassUnreadCount, GlassAvatar (online ring), GlassProgress.
- Plain content: list rows, message bubbles, settings cards, media cards, QR panel.
- Every control has a static gallery state + dark/light + 200% font + reduced motion.

## Screen inventory

- Onboarding: welcome, identity, server pairing, review, error/retry; no coloured
  headline word, no nested card, no icon tiles; glass CTA and inputs.
- App lock.
- Chats: server switcher (compact), title + count, search + compose, filters,
  conversation list, archived; no old header leftovers.
- Contacts: search, add, contact rows, empty state.
- Profile: open identity, copy/share/QR, edit name/photo, server card, settings rows,
  appearance entry.
- Appearance: pure black/deep grey/paper + custom nebulas; rainbow/ember/aurora/mono;
  every themed element updates live.
- Chat: header, text/voice/media/file/reply/edit/reactions, read state, composer.
- Group chat: membership, events, sender names, same bubbles/composer.
- Search, Settings sheets, QR viewer/scanner, media viewer, about.
- All secondary screens use the new controls/theme; no default Material UI.

## Milestones

1. **Foundation + gallery** — theme, accent shader, glass material, static rim,
   control kit, responsive layout primitives, gallery screenshots, token audit,
   seamless-loop proof, build/test. Target ~6–8k LOC.
2. **Home surfaces** — Onboarding, App lock, Chats, Contacts, Profile, Appearance,
   search structure + state mapping. Target ~5–6k LOC.
3. **Chat surfaces** — Chat, Group chat, composer, message types, media, QR, settings
   sheets/dialogs, secondary screens. Target ~5–6k LOC.
4. **Integration** — new debug entry, full-function wiring, tests, API 35/30,
   320/412dp, 200% font, reduced motion, screenshots, demo. Target ~2k LOC.

The new debug APK is delivered only after milestone 4. Do not produce another patched
v6 APK.

## Bug gates before delivery

- Rims: no moving arcs at rest; press glint only.
- Accent: seamless 10s loop; no reset; no shader allocation per frame.
- Theme: changing accent updates every themed text/icon/badge/illustration; no
  hardcoded accent left (token audit).
- Layout: no overlapping bounds at 320/412dp and 200% font; no clipped buttons;
  IME/sheet/nav coexist.
- Glass coverage: no default Material Button/TextField/Switch/Checkbox/Chip/TabRow/
  NavigationBar/Sheet action in the new UI.
- Motion: press 90ms, release/state transitions ≥260ms, no constant decorative
  movement; reduced motion freezes all nonessential motion.
- Tests: unit + UI screenshot/geometry checks; `assembleDebug`, tests, lint.
- **LOC: ≥20,000 new Kotlin UI LOC under `ui/next`**, reported with cloc.

## Branch rules

- `ui/next` only. Do not merge `main`.
- Do not edit `ui/glass/**` (the frozen v6), QR/server files, repository/encryption
  logic, or `main`.
- Each milestone commits new files; no amend of old commits.
- The old debug package remains as a baseline but is not the deliverable.

## Final implementation status

Delivered on `ui/next` at `8c71a2c`; `main` remains at `bc7fdfb` (v0.1.3) and is
not merged.

- **36,439 Kotlin code lines / 109 files** under `ui/next` (cloc, excluding
  blanks/comments); `git diff --numstat main..ui/next` shows +39,466 raw lines.
- Full app wired through `SynaNextApp(repository)`: onboarding, app lock,
  servers, chats, contacts, profile, appearance, search, 1:1/group chat,
  composer, attachments/voice, QR, settings, media, about.
- Debug package `com.syna.app.glass` 0.1.3 (5), launcher **Syna Debug**; separate
  **Syna Next Gallery** launcher; no v6 preview launcher.
- Final gates: `assembleDebug`, `testDebugUnitTest`, `lintDebug` pass; token
  audit passes 109 files; API 35 and API 30 launch; 412/320dp, 100/200% font,
  reduced motion and end-of-scroll states captured.
- Final visual-QA corrections: no membership strip repeating the group header;
  one glass surface for the nav (no nested capsule); adaptive Settings identity
  card; rows grow to six subtitle lines at 200% instead of clipping; compact
  empty states keep their action above the floating nav; one Contacts add action.
- Screenshots and the exact SHA are in `android/app/build/next-final-screenshots/`
  and `proof-gates.txt`.

Protocol gaps are unchanged and listed in the final screenshot README; none are
mocked in the UI.
