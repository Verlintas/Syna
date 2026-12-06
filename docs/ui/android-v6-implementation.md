# Syna Android v6 — implementation brief

Status: **build this now**. Branch `ui/glass-v0.2`, HEAD `4bbb038`. Do not merge to `main`.
Preview package: `com.syna.app.glass`. Mock data only; never touch production state.

## What changed from v3

The visual direction was approved with one correction: the background is **pure**, and the
**theme colour is a flowing rainbow** on the controls. The Ion/Ember nebulas are **custom
appearance options only**, never the default. Default dark is **Deep Grey + Flowing
Rainbow**; default light is **Pure Paper + Flowing Rainbow**.

Use the web study as the visual reference:
- `/tmp/liquid-glass/src/components/syna/SynaPreview.tsx`
- `/tmp/liquid-glass/src/components/syna/syna.css`
- `/tmp/v6b-grey-rainbow-chats.png`, `v6b-grey-rainbow-chat.png`,
  `v6b-grey-rainbow-profile.png`
- `/tmp/v6b-paper-rainbow-chats.png`, `v6b-paper-rainbow-chat.png`,
  `v6b-paper-rainbow-profile.png`
- `/tmp/v6b-appearance-grey.png`
- `/tmp/v6c-grey-ember-chats.png`, `/tmp/v6c-grey-aurora-chats.png`
These are reference only; do not port React/WebGL into Compose.

The Cal Sans / Geist / Geist Mono TTFs are already in
`android/app/src/main/res/font/` (`cal_sans.ttf`, `geist_regular.ttf`,
`geist_medium.ttf`, `geist_semibold.ttf`, `geist_bold.ttf`,
`geist_mono_regular.ttf`, `geist_mono_medium.ttf`). They are OFL.

## Appearance model

- `GlassAppearance`: `PURE_BLACK`, `DEEP_GREY` (default), `PURE_PAPER`,
  `NEBULA_ION`, `NEBULA_EMBER`.
- `GlassAccent`: `RAINBOW` (default), `EMBER`, `AURORA`, `MONO`.
- Theme (`dark`) is derived: only `PURE_PAPER` is light; all others are dark.
- Pure appearances render **no aurora field**. The root backdrop records the solid canvas
  only. The nebula appearances render the existing `AuroraField` (ion palette; add a warm
  `Ember` variant) and nothing else.
- Default state: `DEEP_GREY` + `RAINBOW`. Persist only in `rememberSaveable` for the demo.

### Colours

Derived `GlassColors` per appearance:
- `DEEP_GREY`: canvas `#151518`, surface `#1B1C20`, raised `#23242A`, sunken `#101114`.
- `PURE_BLACK`: canvas `#050506`, surface `#121316`, raised `#1A1B1F`, sunken `#08080A`.
- `PURE_PAPER`: canvas `#F4F4F5`, surface `#FFFFFF`, raised `#F7F7F8`, sunken `#EFEFF2`.
- `NEBULA_ION`: canvas `#050506`, surface `#121316`; `NEBULA_EMBER`: canvas `#060505`.
- Text dark: ink `#F5F5F7`, secondary 68%, tertiary 46%; light: `#0B0B0C`, 66%, 48%.
- Keep coral `#FF6B5F` as the secondary accent for read ticks / pins / focus.
- Bubbles:
  - dark: incoming `#17181B` + white text; outgoing `#F1EDE4` + ink `#111214`.
  - light: incoming `#FFFFFF` + ink; outgoing `#111214` + `#F7F7F8`.
  - Add explicit `bubbleIncomingInk` / `bubbleOutgoingInk` (and meta colours) to `GlassColors`;
    the current code uses `colors.ink` for both and would make ivory text unreadable.
- Online ring stays mint `#7DF9D2` → cyan `#4DE1FF` (dark), `#17B394` → `#0B96BF`
  (light). 1.4–1.5 dp sweep, soft 4–6 dp glow, 3.6 s breathe. No red dot.

### Flowing Rainbow accent

- Build `rememberGlassAccentBrush(accent, dark)`:
  - `RAINBOW`: full-spectrum colours
    `#4DE1FF, #7C5CFF, #C44BFF, #FF4F9A, #FF6B5F, #FFD08A, #7DF9D2, #4DE1FF`.
    Animate the gradient start/end offset with one infinite transition (~7 s, linear).
    Freeze to a static gradient under reduced motion.
  - `EMBER`: coral → amber (`#FF6B5F, #FF9D4D, #FFD08A`), static or very slow.
  - `AURORA`: cyan → violet → magenta, static or very slow.
  - `MONO`: light/dark neutral gradient.
- Add `fillBrush: Brush?` to `GlassButton`, `GlassIconButton`, `GlassActionButton` and the
  composer `SendOrb`. Extend `glassControlBackground` with `brush: Brush?`; use
  `onDrawSurface = { if (brush != null) drawRect(brush) else drawRect(tint) }`.
  The lens/blur/rim/specular/shadow stay exactly as they are.
- Use the brush on:
  - Chats header compose control.
  - Composer send orb.
  - Profile copy button.
  - Unread count pills / nav unread cue.
  - Appearance sheet theme-colour chips.
  - Do not paint large panels, rows, bubbles, sheets or the nav bar with it.
- Icon tint on a rainbow fill: `colors.onAccent` (near-black) for legibility; keep the
  glass rim/specular above it.
- Unread: replace the 7 dp dot with an 18 dp pill showing the count, filled with a
  **pastel rainbow** brush (so the dark count stays readable): `#B9F6FF, #D5C8FF, #FFD1F0,
  #FFD6CC, #FFE9B8`.

## Type

- Cal Sans: screen titles, profile name, sheet headings. One weight; 32 sp title,
  tracking −0.025 em; 23 sp profile name.
- Geist: row titles 15.5 sp / 500–600, body 15 sp, preview 13 sp, values 12 sp,
  meta 11 sp.
- Geist Mono: Syna ID only. Never labels.
- Keep `glassDisplaySp` / `glassControlScale` for 200% font. Button/nav hit targets ≥48 dp.

## Screens / components to change

### `GlassPreviewApp.kt`
- Replace `dark` state with `appearance` / `accent` state (enum names saved as strings).
- `showAppearance` state; `GlassTheme(appearance, accent)`.
- The root backdrop still records the canvas; render `AuroraField` only for nebulas.
- `GlassNav` gains a Contacts tab. Chat remains hidden while open.
- Pass `onOpenAppearance`, `onCompose` and the accent through.
- Keep the privacy sheet; add the appearance sheet host.

### `GlassTheme.kt`
- Add `GlassAppearance` / `GlassAccent` enums with labels.
- Replace color constants with `glassColorsFor(appearance)`; add bubble ink/meta fields.
- Add Cal Sans/Geist/Geist Mono `FontFamily`s; change `GlassType` as above.
- `GlassTheme(appearance, accent, content)`; `dark` derived. Provide a
  `LocalGlassAccent` (enum + brush) or pass the brush explicitly.
- Update Material scheme.

### `GlassChatsScreen.kt`
- Header: `Chats` + glass search + **rainbow compose** (opens Contacts). Remove the
  theme toggle.
- Remove `PINNED/RECENT` labels if present. Rows 76 dp, 48 dp avatars, no dividers.
- Unread count pill (pastel rainbow) instead of the dot. Pinned/muted glyphs stay.
- Keep the neutral search field; no glass rows.

### `GlassChatScreen.kt`
- Bubble fills/ink from the new color fields. Outgoing ivory/ink, incoming graphite/white
  (reverse in Paper). Radius 20 dp with a 7 dp tail.
- Header back/call glass; online halo. Composer send orb uses the flowing brush.
- Keep the voice note, typing wave, read ticks coral.

### `GlassProfileScreen.kt`
- Open identity block (no `GlassPanel` around avatar/name/handle), copy button uses the
  flowing brush. `Amber Relay, 24 ms` in mint; no middle-dot meta.
- Account card: `Appearance` row (subtitle `Deep Grey, Rainbow`) opens the appearance
  sheet; Notifications. Security card: Privacy & security, Linked devices, Data & storage.
- Header: settings glass icon opens the same appearance sheet. Remove the theme toggle.
- Solid cards only.

### `GlassNav.kt`
- Add `CONTACTS("Contacts", ..., Icons.Rounded.Group/People)`. Three entries.
- Keep the neutral floating bar + glass lens; selected label/icon.
- Nav text 13 sp; labels Chats/Contacts/You.

### New `GlassContactsScreen.kt`
- Header `Contacts` + glass add button; plain search field; 64 dp rows from
  `MockConversations` (name + mono-like handle); tapping opens the thread. No glass rows.

### New appearance sheet content
- Plain `colors.sheet` panel; `Done` is a glass action button.
- Background: Pure Black / Deep Grey / Pure Paper as 3 small swatch cards; Custom:
  Nebula Ion / Nebula Ember as 2 cards. Swatch previews use the same colors/images;
  selected border + check.
- Theme color: Rainbow / Ember / Aurora / Mono chips with the corresponding brush;
  selected ring. Rainbow chip shows the full spectrum and is the default.
- Tapping updates the state live; Done dismisses. Keep it scrollable at 200% font.

### `AuroraField.kt`
- Render only for nebula appearances. Add `warm: Boolean = false` for Ember:
  - Shader: add `uWarm` and a warm palette (amber/coral/rose/violet/mint).
  - Gradient fallback: warm palette when `warm`.
- Keep 30 fps cap, lifecycle pause, reduced-motion freeze, API <33 fallback.

### `GlassSurface.kt`
- Add `brush: Brush?` to `glassControlBackground` and the button APIs.
- Add explicit bubble ink fields? Only colors.
- Keep the press/rim/release/haptic system. The brush is a surface fill, not a new effect.

## Acceptance checks

- Default launch: Deep Grey canvas, no aurora, rainbow compose/unread; flowing gradient
  visibly shifts on the primary controls (freeze under reduced motion).
- Chats → chat: ivory outgoing bubbles with ink text, graphite incoming with white text;
  rainbow send orb; send + auto-reply; back.
- Profile → Appearance: sheet opens; select Pure Paper → whole app becomes light paper,
  rainbow controls; select Nebula Ion → custom field appears; select Deep Grey + Ember →
  warm gradient controls. Done closes.
- Contacts tab opens a clean list; nav lens travels across 3 tabs.
- 200% font: no clipped buttons/labels; nav labels hide only if required; all controls
  remain reachable.
- API 35 and API 30 emulator: no crash; API 33+ lens, 31–32 blur, <31 fallback.
- `:app:assembleDebug`, `:app:testDebugUnitTest`, `:app:lintDebug` pass.
- Report commit SHA, APK path, screenshots, API behavior, known limitations.

## Rules

- Do not merge to `main`; do not touch v0.1.3.
- Do not put glass on cards, rows, bubbles, sheets or the whole nav bar.
- No decorative labels/eyebrows, no tracked caps, no middle-dot meta, no emoji icons.
- Keep mock data and the existing Backdrop dependency/toolchain. The toolchain jump is
  still a separate merge review.
- Commit on `ui/glass-v0.2`; do not amend the old commits. Record screenshots for the
  parent to review; do not record the final demo.
