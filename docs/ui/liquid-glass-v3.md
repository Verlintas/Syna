# Liquid Glass v3 — control-first preview

Status: debug-only prototype on `ui/glass-v0.2`, built as `com.syna.app.glass`.
It is not wired into production navigation, the repository, network or encrypted
state, and it is not merged to `main`.

v3 is a subtractive rebuild. v2 had genuine Backdrop refraction, but it still
read as a retro editorial masthead with glass panels around the content. v3
removes that layer of decoration and moves the optical material to the controls:
a living light field underneath, neutral content above, and glass buttons that
catch and bend the field.

## What was removed

- Instrument Serif from every app surface. The serif files are no longer bundled
  in the Android app and the type scale has no masthead role.
- `PRIVATE MESSAGING`, `YOUR SPACE`, `PINNED`, `RECENT`, `PREFERENCES`,
  `SECURITY` and the `LIQUID GLASS PREVIEW · V0.2.1` footer.
- The oversized 54sp editorial Chats masthead and the date/unread summary line.
- Glass conversation rows, glass message bubbles, glass settings rows, glass
  search pill, floating glass relay card and glass privacy sheet.
- The redundant third "Chat" nav destination; chat is opened from a conversation
  and the bottom nav is hidden while a thread is open.
- The red online dot and every per-row mini status dot.
- Hard dividers. Grouped content uses spacing and 0.5dp hairline rules at low
  opacity.
- Constant coloured bloom, rainbow rims and per-element glow.

## What remains

### One living light field

`AuroraField` is one full-screen Canvas/Shader layer behind all content:

- API 33+: an AGSL `RuntimeShader` with 40 soft additive metaballs, two-octave
  domain warp, upward flow, a halation pass, a sparse procedural sparkle and fine
  grain. Palette: cyan, mint, violet, magenta and coral. The field is the only
  decorative motion besides the glass specular.
- API <33: one Canvas with the same palette as a crossfaded multi-gradient
  field. It never constructs a RuntimeShader.
- The field is rasterised at ~38% linear resolution and scaled up by the GPU, so
  one full-screen shader pass costs roughly a third of the pixels.
- The update loop is capped at 30fps, pauses when the activity is not resumed,
  and freezes when system animations are disabled. Dark intensity is 0.16
  (0.12 in Chat); light is 0.085 (0.062 in Chat). Chat applies a shader mask
  that keeps the centre quiet for reading while the edges and composer stay
  luminous.
- The root `rememberLayerBackdrop` records this field only. Glass controls are
  siblings of that layer and sample it, so they refract light rather than text.

### Glass buttons, not glass panels

Every glass control shares `LocalGlassBackdrop` and `glassControlBackground`:

| API | Behaviour |
| --- | --- |
| 33+ | `drawBackdrop` with `vibrancy()`, small `blur()` and a button-sized `lens()` (12dp refraction height / 20dp amount, 16dp / 27dp while pressed/selected), plus specular `Highlight` and soft `Shadow`. |
| 31–32 | Real backdrop with vibrancy and blur; no RuntimeShader lens. |
| <31 | Translucent neutral fill, hairline rim and painted low shadow. No `RenderEffect` or `RuntimeShader`. |

Glass is limited to: search, theme toggle, back, attach, mic, send, copy, sheet
close, sheet Done, and the selected bottom-nav lens. The nav bar, composer tray,
sheet, chat header and all content surfaces are neutral. A slow specular glint
travels along the top of glass rims; it is drawn as short arcs, not a sweep
fill, so wide capsules cannot grow a diagonal reflection streak.

### Interaction model

`GlassButton` owns `pressed`, `focused`, `disabled`, `loading`, `selected` and
`dragging`, plus optional long-press progress:

- Press-down (65–90ms): scale to 0.955, stronger lens and rim, inner shade,
  70ms haptic tick.
- Release: spring through ~1.02 with a 460ms specular sweep. Send and sheet
  confirmation actions add a light release tick.
- Long press: a coral progress arc fills over 550ms; the optional action fires
  only through `combinedClickable`, so a short tap cannot trigger it. The theme
  toggle uses this to switch theme on a hold.
- Selected: tint morphs to the stronger glass fill and icons swell slightly.
- Nav: the selected lens travels on a spring, the icon brightens/swells, and a
  very soft light trail follows the lens.
- Send: the orb compresses and expands with a single coral ring pulse; a fresh
  outgoing bubble enters on a spring with a brief coral glow.
- Composer focus: the neutral tray grows 4dp, a light segment travels along the
  top rim, and attach/mic icons brighten.
- Focus keyboard: a 1dp accent ring. Loading: a small ring with content dimmed.
- Reduced motion: no specular, no overshoot, no fill pulse, static halo and field;
  motion reduces to short fades/scale-lite. Haptics respect the view setting.

### Type and colour

- **Space Grotesk** (OFL) is bundled under `android/app/src/main/res/font/` for
  titles, labels, nav labels and buttons. **Instrument Sans** carries body copy.
- Screen titles are 30sp semibold with -0.9sp tracking; chat headers are 17sp;
  sheet headings are 20sp. Titles cap at 1.5× font scale; body copy and buttons
  honour the full system scale.
- Dark: `#050506` neutral base, `#0F0F11` surfaces, one coral `#FF6B5F`.
  Light: `#F7F7F8` pearl base, white cards, coral `#D94B3A`. Mint/cyan is only the
  online ring and the tiny relay dot.
- Online presence is a 1.5dp mint→cyan ring with a 4–6dp soft glow and a 3.6s
  breathing pulse. Offline has no ring. A group gets the ring when the group has
  an online member; there are no individual mini dots.

### Screens

- **Chats**: 20dp side margins, 76dp minimum rows, 48dp avatars, flat rows, 30sp
  `Chats` title, plain glass search/theme controls, no section labels. Pinned
  conversations lead, separated by spacing rather than a label. One coral cue
  for pins and unread.
- **Chat**: transparent header until the thread scrolls, then a neutral opaque
  tint. Solid neutral/coral bubbles with a hairline rim. No glass bubbles. The
  composer is the one hero control strip: neutral tray plus glass attach, mic
  and send.
- **Profile**: solid grouped cards, generous spacing, identity plus Syna ID in
  one card, quiet relay line, no floating glass relay card, no version footer.
- **Privacy sheet**: neutral solid sheet with a spring entrance; glass close and
  Done buttons; no section labels.

## Font licensing

Space Grotesk is Copyright 2020 The Space Grotesk Project Authors, SIL OFL 1.1.
Instrument Sans is Copyright 2022 The Instrument Sans Project Authors, SIL OFL
1.1. The combined notice is in `android/app/src/main/assets/fonts/OFL.txt` and
the repo-level notice is in `THIRD_PARTY_NOTICES.md`.

## Verification

- `:app:assembleDebug` builds `android/app/build/outputs/apk/debug/app-debug.apk`.
- `:app:testDebugUnitTest` covers the preview session state.
- Captured on an API 35 emulator at 1080×2400 in dark and light, and on an API
  30 emulator for the gradient/static fallback.
- Verified at 200% font scale for Chats, Profile and Chat; navigation, search,
  composer, send/reply, theme toggle, long-press progress and the privacy sheet
  were exercised manually.
- Sanity screenshots: `android/app/build/glass-v3-screenshots/`.

## Known limitations / risks

- The AGSL field is visually tuned on the emulator; different GPU drivers may
  render the additive field slightly brighter or band. The low-resolution
  upscale and grain are deliberate, but final tuning should happen on the
  target phone.
- API 31–32 has blur but no lens shader; API <31 is a static fill. The prototype
  does not emulate refraction with a bitmap snapshot.
- Glass controls intentionally sample the shared aurora backdrop, not the exact
  pixels immediately under the control. This keeps text legible and avoids
  glass-on-glass; it is a design choice, not per-widget optical correctness.
- No drag interactions, chips or segmented tabs exist in this preview, so the
  dragging state is implemented but not demonstrated.
- Haptic strength is device- and system-setting dependent. The prototype checks
  `View.isHapticFeedbackEnabled` and never runs a repeating vibration.
- The debug preview remains mock/in-memory. Production integration, repository
  wiring and the toolchain review are separate work.
