# Design System — Syna

Status: M0.1 proposal updated 2026-11-30. Tokens are implementation-ready but provisional
until the first usability test. **[H]** marks a hypothesis. `docs/00-decisions.md` wins over
this file.

The system is dark-first with **Graphite** as the default appearance preset, follows the
system theme when **System** is selected, and is shared between Android (Compose) and the
server GUI (Compose Desktop). One accent at a time: **Coral**, **Teal**, **Indigo**, or
**Amber**. Base presets are Graphite, Pure Black, Paper White, and System; Midnight Navy,
Warm Sand, and Forest are optional v1.1 presets. No glassmorphism, gradients, neon, padlock
wallpaper, or "military-grade" anything.

## 1. Brand hypothesis [H]

**Telegram's information architecture + Signal's restraint + a distinct Syna accent.**
Familiar structure, quiet surfaces, one signal color. The product should feel like a
well-made tool that a friend hosts, not a security bunker or an enterprise console.

- **Personality:** quietly confident, warm, exact. Calm under failure. Plain about
  consequences.
- **Metaphor:** a synapse is a signal across a small gap. Use connection imagery in the
  logo and empty states, never as decoration on every screen.
- **Accents: Coral (default), Teal, Indigo, and Amber.** Each is selectable, independent of
  the base preset: Coral `#FF8A70`/`#B83D0C`, Teal `#2DD4BF`/`#0F766E`, Indigo
  `#A78BFA`/`#5B21B6`, Amber `#FBBF24`/`#B45309` (dark/light). Exactly one is active at a
  time. Coral is distinct from Telegram blue, Signal blue, WhatsApp green, Discord blurple,
  and Element green; it reads human rather than corporate. Teal is the cooler signal. Indigo
  is a calm, slightly playful alternative. Amber is a warm highlight, not a warning state.
- **Risk:** coral can be mistaken for an error color, and amber sits near warning. Mitigation:
  errors use a separate crimson, always with an icon and text; warning keeps its own token
  plus icon and text; the accent is never the only signal of state. Test each preset against
  error and destructive states. Custom accent colours remain deferred until contrast
  validation is automated.
- **Voice:** specific and non-fearful. "This device is the only copy." Not "bank-grade
  security." Not "Your messages are safe" without qualification.
- **Logo [H]:** lowercase `syna` wordmark; app icon is a coral dot connected to a smaller
  dot on graphite. No shield, no lock, no globe.
- **Not:** hacker terminal, crypto wallet, corporate panel, or playful social app.

## 2. Color

Dark is the reference theme; light is designed, not inverted. **Graphite** is the default
appearance; **Pure Black**, **Paper White**, and **System** are selectable presets. Graphite
backgrounds are near-black graphite, not pure black (avoids OLED smear and harsh edges);
Pure Black exists for OLED users and strengthens borders. Paper White uses warm paper, not
sterile white. The accent is independent of the preset.

### Dark tokens (Graphite)

| Token | Hex | Use |
|---|---|---|
| `bg` | `#0C0E11` | App background, behind lists |
| `surface-1` | `#14171B` | Cards, app bar, nav |
| `surface-2` | `#1B1F25` | Incoming bubbles, inputs, sheets |
| `surface-3` | `#242A31` | Menus, pressed rows, file tiles |
| `border-subtle` | `#2A3038` | Default 1dp borders, dividers |
| `border-strong` | `#5F6A78` | Focused/selected containers; control boundaries |
| `text-primary` | `#F3F4F6` | Body, titles |
| `text-secondary` | `#AAB2BD` | Supporting copy, previews |
| `text-tertiary` | `#8B95A3` | Timestamps, metadata |
| `text-disabled` | `#5C6673` | Disabled labels (exempt) |
| `accent` | `#FF8A70` | Primary action, links, unread |
| `accent-hover` | `#FFA08A` | Hover/pressed feedback |
| `accent-pressed` | `#E56D55` | Pressed primary |
| `on-accent` | `#23100A` | Text/icons on accent |
| `accent-soft` | `#2C1914` | Outgoing bubble, selected row |
| `accent-soft-border` | `#4A2A21` | Border on soft accent surfaces |
| `danger` | `#FF6B6B` | Errors, destructive actions |
| `danger-soft` | `#2A1416` | Error banners, destructive rows |
| `success` | `#3DD68C` | Confirmed health, connected |
| `warning` | `#F0B429` | Attention, expiring invite |
| `warning-soft` | `#2A2110` | Warning banners |
| `success-soft` | `#10251C` | Healthy status background |
| `badge-gold` | `#F0B429` | Fixed developer/reference badge surface; same in every theme |
| `badge-gold-fg` | `#201400` | Fixed check/text foreground on `badge-gold` |
| `badge-gold-bg` | `#F0B429` | Fixed badge background; alias of `badge-gold` |
| `badge-blue` | `#5AA9FF` | Fixed verified badge surface; same in every theme |
| `badge-blue-fg` | `#0B1524` | Fixed check/text foreground on `badge-blue` |
| `badge-blue-bg` | `#5AA9FF` | Fixed badge background; alias of `badge-blue` |
| `scrim` | `#000000` at 60% | Sheets/dialogs |
| `skeleton` | `#20262E` | Loading blocks |

### Light tokens (Paper White)

| Token | Hex | Use |
|---|---|---|
| `bg` | `#F7F7F5` | Warm paper background |
| `surface-1` | `#FFFFFF` | Cards, app bar |
| `surface-2` | `#F0F1EE` | Inputs, incoming bubbles, sheets |
| `surface-3` | `#E7E9E4` | Menus, pressed rows, file tiles |
| `border-subtle` | `#DCDDD7` | Borders, dividers |
| `border-strong` | `#7E857D` | Focused/selected containers; control boundaries |
| `text-primary` | `#14171A` | Body, titles |
| `text-secondary` | `#5A6169` | Supporting copy, previews |
| `text-tertiary` | `#5F6872` | Timestamps, metadata |
| `text-disabled` | `#9AA1A9` | Disabled labels (exempt) |
| `accent` | `#B83D0C` | Primary action, links |
| `accent-hover` | `#A0340A` | Hover |
| `accent-pressed` | `#872A06` | Pressed |
| `on-accent` | `#FFFFFF` | Text/icons on accent |
| `accent-soft` | `#FDEBE4` | Outgoing bubble, selected row |
| `accent-soft-border` | `#F5C9B8` | Border on soft accent |
| `danger` | `#B42318` | Errors, destructive |
| `danger-soft` | `#FEECEB` | Error banners |
| `success` | `#067647` | Confirmed health |
| `warning` | `#B54708` | Attention |
| `warning-soft` | `#FEF3E2` | Warning banners |
| `success-soft` | `#E8F6EF` | Healthy status |
| `badge-gold` | `#F0B429` | Fixed developer/reference badge surface; same in every theme |
| `badge-gold-fg` | `#201400` | Fixed check/text foreground on `badge-gold` |
| `badge-gold-bg` | `#F0B429` | Fixed badge background; alias of `badge-gold` |
| `badge-blue` | `#5AA9FF` | Fixed verified badge surface; same in every theme |
| `badge-blue-fg` | `#0B1524` | Fixed check/text foreground on `badge-blue` |
| `badge-blue-bg` | `#5AA9FF` | Fixed badge background; alias of `badge-blue` |
| `scrim` | `#14171A` at 40% | Sheets/dialogs |
| `skeleton` | `#E7E9E4` | Loading blocks |

### Contrast checks

| Pair | Ratio | Result |
|---|---|---|
| Dark primary on bg | 17.5:1 | Pass AAA |
| Dark secondary on bg | 9.0:1 | Pass AAA |
| Dark tertiary on bg | 6.37:1 | Pass AA |
| Dark accent on bg | 8.4:1 | Pass AAA |
| On-accent on dark accent | 7.9:1 | Pass AAA |
| Light primary on bg | 16.8:1 | Pass AAA |
| Light secondary on bg | 5.85:1 | Pass AA |
| Light tertiary on bg | 5.28:1 | Pass AA |
| Light accent on bg | 5.28:1 | Pass AA |
| White on light accent | 5.66:1 | Pass AA |
| Fixed gold badge fg on fixed gold bg | 9.70:1 | Pass AAA; same in every theme |
| Fixed blue badge fg on fixed blue bg | 7.46:1 | Pass AAA; same in every theme |

Pure Black reuses the dark text/accent tokens on `#000000` / `#070707` / `#0E0E0E`; re-check
each pair, especially tertiary text and borders, at AA for text and 3:1 for graphics. Pattern
and wallpaper layers are checked on top of the resolved preset, not only on the base tokens.

**Light-theme completeness.** Paper White and any light System or custom light base use a
**light device frame and light tokens for every surface**: window/launch background, status
and navigation bars, app bar, sheets, dialogs, menus, snackbars, inputs, bubbles, cards,
pressed/disabled states, scrims, and keyboard-adjacent surfaces. Badge fills are fixed below.
No component may fall back to a dark token merely because it lacks a light override; a
missing light token is a build/test failure, not an acceptable default. System bar icons use the dark-on-light
appearance, and no dark launch frame may flash before the light UI. Badge gold/blue keep the
fixed brand fills and fixed foregrounds above on every light base; they are never darkened or
overridden. Test Paper White, System in light mode, and a custom light background across chat,
Chats, Profile, Chat Info, sheets, dialogs, and validation/error states.

**Rules.** Accent covers at most ~10% of a screen: primary button, selected tab, unread
badge, focus ring, link, outgoing bubble tint. Never use accent for large decorative
areas. Danger means destructive or failed; warning means expiring/degraded; success means
confirmed. Never rely on hue alone. No dynamic color by default; it breaks semantic
contrast. Opt in only after v1.

Server badges are a trust mark, not body text and not a status color. `badge-gold` and
`badge-blue` are the default glyph tokens; badge surfaces use fixed foreground/background
pairs (`badge-*-fg` on `badge-*-bg`) rather than a raw gold/blue glyph dropped onto an
auto-tinted surface. Badge tokens are **fixed across themes**: Paper White and any light base
use the same `#5AA9FF` blue and `#F0B429` gold surfaces and the same `#0B1524`/`#201400`
foregrounds. They must not darken the fills, substitute a light-theme glyph, or override the
badge bg/fg. Never auto-tint or use a translucent wash. Gold and blue use the **same centred
SVG checkmark**; colour distinguishes them, so the badge shape is not a second code. On dark,
badge gold shares the `#F0B429` value with `warning`; the rounded-square check + badge label
versus the warning triangle/icon + text keep them distinct, and warning never relies on color
alone. Blue is distinct from the coral accent. A badge is decorative adjacency to meaning, never the only signal: the row's
accessibility label and the badge legend carry the words. An invalid, expired, or removed
badge is never drawn as a gray row badge; Server profile and the badge sheet surface an
**Unverified** warning. Verify badge text at 4.5:1 and the check at 3:1 against its fixed
badge fill; the fixed pairs above pass AAA. The badge fill's contrast against a light page is
not the only signal; the adjacent name and badge-sheet text carry the meaning. The 6–8s
shimmer changes only a low-contrast sheen and never the foreground/background pair.

**Identity palette (avatars only):** `#7C6CF0`, `#2F9E8F`, `#C27A3A`, `#B65C7A`, `#4F86C6`,
`#6B8E4E` (dark variants), with muted light equivalents. Wayfinding for Syna Glyphs,
group glyphs, and server monograms, never actions.

### Appearance presets, patterns, and wallpaper

Appearance is device-local, not server metadata. It never changes identity, server
provenance, or trust states. The mobile appearance settings do not restyle the Compose
Desktop server GUI, which keeps its calm admin surface. The full visual specification is in
[`themes.md`](themes.md).

| Preset | Background | Surfaces | Text | Notes |
|---|---|---|---|---|
| Graphite (default) | `#0C0E11` | `#14171B` / `#1B1F25` | `#F3F4F6` | Current dark tokens |
| Pure Black | `#000000` | `#070707` / `#0E0E0E` | `#F5F5F5` | OLED; slightly stronger borders |
| Paper White | `#F7F7F5` | `#FFFFFF` / `#F0F1EE` | `#14171A` | Current light tokens |
| System | follows OS | follows OS | follows OS | Resolves to one of the above |

- **Accent presets:** Coral (default), Teal, Indigo, or Amber, independent of the preset.
  Error remains a separate crimson with icon + text. Each accent resolves its own semantic
  `accent`, `accent-hover`, `accent-pressed`, and `on-accent` pair:

  | Accent | Dark `accent` | Dark `on-accent` | Light `accent` | Light `on-accent` |
  |---|---|---|---|---|
  | Coral | `#FF8A70` | `#23100A` | `#B83D0C` | `#FFFFFF` |
  | Teal | `#2DD4BF` | `#04211D` | `#0F766E` | `#FFFFFF` |
  | Indigo | `#A78BFA` | `#1B1233` | `#5B21B6` | `#FFFFFF` |
  | Amber | `#FBBF24` | `#211600` | `#B45309` | `#FFFFFF` |

  The tabulated pairs are at least 5:1; hover/pressed variants are derived and rechecked.
  Never mix an accent with another preset's `on-accent`. Custom accent colours remain
  deferred until contrast validation is automated; a custom background colour is allowed
  only if the app can validate body-text contrast and surface separation.
- **Base presets:** Graphite (default), Pure Black, Paper White, and System. Optional v1.1
  presets pending contrast validation: Midnight Navy, Warm Sand, and Forest; do not show
  them as selectable in v1 until they pass the same checks.
- **UI size:** Appearance also offers text size Small/Default/Large and density
  Comfortable/Compact. These are bounded presets (see §3–§4), not free-form zoom; 48dp targets
  and 200% system font support still hold.
- **Background patterns:** None (default), Dots, Grid, Waves, Noise, Crosshatch, Rings.
  Patterns are static tiles at roughly 2–6% opacity, never inside bubbles, inputs, or badges.
  No parallax, scroll animation, or animated pattern. Pattern assets are generated or
  vector, not user uploads.
- **Custom wallpaper:** pick a local image, square or portrait crop with pan/zoom, then apply
  dim (0–60%) and optional blur (0–20dp). Pre-render to screen size and cache. Store it
  locally, encrypted at rest with the client data key; never upload it to the server and never
  include it in notifications or recents. The image applies only to the **Chat conversation
  surface**, never the Chats list. The Chats list keeps the base preset and, at most, a subtle
  static pattern. v1 applies one wallpaper to all conversations on the device; per-chat
  wallpapers are v1.1. A wallpaper is appearance data, not a message attachment, and is not
  E2EE because it never leaves the device; avatars remain server-visible metadata and are
  separate.
- **Contrast guard:** body text stays at WCAG 2.2 AA over every preset, pattern, and wallpaper.
  A bright image automatically raises the dim overlay; warn instead of silently lowering
  readability. Patterns and wallpapers are never the only server identifier; the server name,
  badge, and text carry that meaning. Test at 200% font scale.
- **Acceptance:** every light theme renders a light device frame and light tokens on every
  surface (no dark fallback or dark launch frame); badge blue `#5AA9FF` and gold `#F0B429`
  keep their fixed bg/fg on light themes and are never darkened; Small/Default/Large text and
  Comfortable/Compact density keep 48dp targets, readable labels, and AA contrast at 200%
  system font.

## 3. Typography

| Role | Family | Size/line | Weight | Notes |
|---|---|---|---|---|
| Display | Manrope | 30/38 | 700 | Onboarding only; -0.4 tracking |
| H1 | Manrope | 24/32 | 700 | Root screen titles; -0.2 |
| H2 | Manrope | 20/28 | 600 | Dialogs, section titles; -0.1 |
| Body large | Inter | 17/26 | 400 | Onboarding body, long copy |
| Body | Inter | 16/24 | 400 | Default; ~16sp per decisions |
| Body strong | Inter | 16/24 | 600 | Names, emphasis |
| Label | Inter | 14/20 | 500 | Buttons, fields, rows |
| Caption | Inter | 12/16 | 400 | Timestamps, helper text |
| Overline | Inter | 11/16 | 600 | Latin only; +0.6 tracking |
| Mono | JetBrains Mono | 13/20 | 400 | IDs, fingerprints, logs |
| Mono large | JetBrains Mono | 16/24 | 500 | Safety number, setup code |

- **Inter** is the UI workhorse: excellent at small sizes, tabular numerals available;
  enable `tnum` for counters and timers.
- **Manrope** is display-only. It gives Syna a slightly geometric, human signature without
  making body text quirky.
- **Noto Sans SC** is the co-equal Chinese face, not a fallback afterthought. Bundle
  weights 400/500/700. Chinese headings use Noto Sans SC 700, not Manrope.
- **JetBrains Mono** is for values a human compares or types: Syna IDs, server
  fingerprints, safety numbers, invite/setup codes, audit timestamps. Never for body.
- **Chinese adjustments:** line height +2 (body 16/26), no letter spacing, no uppercase
  transform, full-width punctuation, `palt` proportional alternates where supported. Avoid
  justified text and hyphenation. Test strings with 汉字, Latin brand names, and numbers.
- **Bidi/RTL:** not a v1 locale, but use start/end, not left/right, in layout code.
- **Emoji:** system emoji; no bundled emoji font.
- **Text size (Appearance):** Small / Default / Large, bounded to roughly 0.9× / 1.0× / 1.15×
  of the **chat body, row-name, and preview type scale** **[H]**. It does not scale app-bar
  chrome, navigation labels, or the whole UI. This is a preset, not free-form pinch/zoom and
  never a layout scale. The system font scale still applies on top; test all three presets at
  200% system font on 320dp. Large must grow rows and wrap text, never clip labels or push
  actions off screen.

## 4. Spacing and layout

Base unit 4dp. Scale: `2, 4, 8, 12, 16, 20, 24, 32, 40, 48, 64`.

- Screen margin 16. Section gap 24. Card padding 16. List row horizontal 16.
- App bar 56 (root) / 56 (chat). Bottom nav 62 minimum + navigation-bar inset; it grows
  with font scale and wrapped labels.
- Chat list row 72; settings row 56; member row 64; audit row 48 desktop / 64 mobile.
- **Density (Appearance):** Comfortable (default) / Compact. Comfortable keeps the values
  above; Compact reduces the chat list row to 64, settings row to 48, and member row to 56,
  and tightens vertical gaps. Density changes spacing and row height only: every touch target
  remains at least 48×48 with 8dp separation, text stays at the chosen text-size preset, and
  labels, badges, chevrons, and status are never hidden. Test Compact at 200% font on 320dp.
- Composer min 56, grows to 160 then scrolls. Inputs 52. Buttons 48 mobile / 36–40 desktop.
- Minimum touch target 48×48 with at least 8dp between targets.
- Reference phone width 360dp; content max 600dp on tablets; two-pane at ≥840dp.
- Media max width 78% of chat, capped 300dp. Bubble max 78%, min 64.
- Safe areas: edge-to-edge; `imePadding` on composer; never place actions under the
  gesture bar. Desktop window minimum 1024×700, sidebar 240.

## 5. Shape, elevation, motion

**Radius:** `6` bubble tail corner, `10` small chips, `16` buttons and inputs, `18` cards,
bubbles, sheets, and dialogs (per decisions), `999` pills/badges. Server and group avatars
use 28% corner radius; people are circles.

**Elevation:** flat by default. Dark mode conveys depth with surface luminance and 1dp
borders, not shadows. Light mode uses soft shadows.

| Level | Dark | Light |
|---|---|---|
| 0 | bg | bg |
| 1 card | surface-1 + border-subtle | white + `0 1 2 rgba(20,23,26,.06)` |
| 2 sheet | surface-2 + border | `0 4 12 rgba(20,23,26,.08)` |
| 3 dialog | surface-3 + border | `0 12 32 rgba(20,23,26,.12)` |
| 4 menu | surface-3 + strong border | `0 8 24 rgba(20,23,26,.12)` |

**Motion**

Motion is feedback, not decoration. Interactive state changes take at least 260ms so they
are perceptible against human reaction time; press-down acknowledgement is the one immediate
exception (90ms). The only intentional loops are indeterminate progress,
typing/recording/playback waveforms, and the 6–8s badge shimmer. One change happens at a
time: no staggered list entrances on primary lists, parallax, confetti, or animated
background. Scrolling never animates the wallpaper or pattern.

| Token | Duration | Use |
|---|---|---|
| `press` | 90ms | Press-down acknowledgement only |
| `micro` | 260ms | Toggle, selection, color |
| `fast` | 260ms | Send rise, selection, badge fade-in |
| `standard` | 280ms | Avatar crossfade/scale, fade/slide small elements |
| `switcher` | 280ms | Anchored server switcher dropdown fade/translate |
| `server-switch` | 300ms | Server chip/name crossfade, active-profile change |
| `sheet` | 320ms | Bottom sheet, dialog, badge sheet |
| `screen` | 320ms | Full-screen task |
| `appearance` | 320ms | Theme/accent/wallpaper crossfade; pattern 280ms |
| `onboarding` | 280ms | Step transitions, one per screen |

Easing: standard `cubic-bezier(0.2, 0, 0, 1)`; enter decelerate; exit accelerate. Sheets
use a critically damped spring; no bounce. The server switcher dropdown fades/translates over
280ms with no scrim. Message send is 8dp rise + fade, 280ms. Avatar
image changes use a 280ms crossfade with a 0.98→1.0 scale. Chat-list badges, the Server
Profile badge, and the badge sheet carry a constant 6–8s low-contrast surface shimmer; the
server chip badge uses the same slow sheen. The shimmer is a sheen, not a pulse, and is never the only
trust signal. A server switch crossfades the chip, title, and list header over 300ms; it
never slides sideways, which would imply a fourth tab. Theme, accent, and wallpaper changes
crossfade over 320ms after the image decodes; pattern changes crossfade over 280ms. The
wallpaper never scrolls or parallaxes. Server security states (pin change, new identity, key
error, invalid or removed badge) do not animate in; they appear immediately. Burn countdowns
tick without pulsing or flashing. Honor reduced motion: crossfade at 120ms or change
instantly; no scale, slide, spring, wallpaper crossfade, or badge shimmer. The badge check,
fg/bg pair, text, and countdown remain readable.

## 6. Iconography

24dp grid, 1.75dp stroke, rounded caps and joins; 20dp inline, 24dp navigation, 28dp
empty-state. Filled variants only for the active bottom-nav item and selected chips. A
curated set of ~50 icons, not the full Material library: chat, contacts, profile, server,
settings, search, new chat, back, more, attach, send, mic, play, pause, timer, image, file,
camera, reply, copy, retry, key, fingerprint, QR, link, ban,
user, users, plus, close, chevron, wifi-off, database, hard-drive, archive, pin, mute,
download, eye-off, lock, trash, warning, info, external-link, refresh, filter, badge,
badge-check, waveform.

- Use a **key** for safety-number verification and a **fingerprint** for server identity.
  The chat-header verified state uses the **12dp circular check**, not the key. Do not use a
  padlock on every chat; it would become wallpaper. No shield unless it represents a specific
  server pin state, and even then prefer fingerprint.
- The server badge mark is a **centred SVG checkmark** in a rounded-square badge surface,
  not a text character; use a 12×12 viewBox with the path optically centred. Gold and blue
  share the check; colour and the accessible label carry the distinction. The chat-header
  verified indicator uses the same check in a circle, not the rounded square.
- Icons never appear alone when the meaning is destructive; pair with a label.
- Every icon-only button has a `contentDescription` and a 48dp target.
- Flags are not language icons. Use "EN" and "中文".

## 7. Avatars and generated fallbacks

User, group, and server avatars are supported in v1. They are **server-visible metadata**,
not E2EE: the server stores the image and serves it to authenticated members. The Profile
edit screen, Group info, and the server privacy panel say so in plain language. E2EE
avatars remain a v2 possibility. A photo never replaces the Syna ID, fingerprint, or safety
number as the identity anchor.

- **People:** circle. 24dp inline in group messages, 32dp in the server chip/compact rows,
  40dp in lists and Contacts, 48dp in the chat header, 64dp in profile rows, 96dp on
  Profile detail, 128dp in the avatar editor preview. Default is a deterministic **Syna
  Glyph** when no uploaded avatar exists or the image fails to load.
- **Syna Glyph:** 5×5 mirrored grid seeded by the identity public key, three tones from the
  identity palette on `surface-2`, 2dp cell gap. It is a memory aid, not a verification
  mechanism. Content description: "Avatar for Mei". Never use it in the safety-number
  comparison.
- **Groups:** rounded square (28% corner radius). A group avatar is uploaded by the
  owner/admin; otherwise use a 2×2 collage of member avatars/glyphs, or a glyph seeded by
  the group ID. The group avatar appears in the chat header, chat list, and Group info, and
  member avatars appear beside messages (24dp, last bubble in a run). No generic "people"
  icon when a generated glyph is available.
- **Servers:** rounded square (28% corner radius). A server avatar is uploaded by the
  owner/admin in the Server GUI profile; Android shows it read-only. Otherwise use a 1–2
  letter monogram (first CJK character or Latin initials) on `surface-2`, with a 2dp ring in
  the server's identity color and an 8dp connection-state dot bottom-right (success
  connected, warning connecting, tertiary offline). Ring and dot are wayfinding, not trust.
  The server avatar appears in the top chip, Server Home, Server profile, and Chat Info
  Server section; the Chats row shows the chat avatar, not a second server avatar.
- **Chat header verified indicator:** a **12dp circular check** using the same centred SVG
  check as the server badge, shown beside a verified contact's name in the chat header. The
  check is neutral ink, not green, and appears only for a verified contact; it is not a
  global badge. The safety-number screen still uses the key icon as the verification action.
- **Server badge mark:** 12dp inline after the server name, 14dp on Server profile; see
  §8.8. It is a **rounded-square badge surface** with a centred SVG check (12×12 viewBox,
  centred path), shared by gold and blue; colour and label distinguish the issuer. The
  circular chat-header check and the rounded-square server badge are deliberately different
  shapes. It is not placed on the avatar, so a badge can never be
  confused with a verified contact key. The mark has an expanded 48dp hit target and opens
  the badge sheet.
- **Presence:** no online/last-seen in v1. Typing appears only inside the open chat when the
  user has typing enabled; read receipts follow the same privacy switches. Both are off by
  default.

### 7.1 Avatar upload, fit, and preview

Entry points: Profile → identity card → **Change photo**; Group info (owner/admin) → group
avatar → **Change photo**; Server GUI → Server profile → server avatar → **Change photo**.
Android admin does not upload a server avatar in v1.

```
+--------------------------------------------+
| <-  Fit photo                              |
|--------------------------------------------|
|                                            |
|        +----------------------+            |
|        |                      |            |
|        |   complete-frame fit |            |
|        |         +            |            |
|        |       (drag)         |            |
|        +----------------------+            |
|                                            |
|   [ - ]  Zoom  [ + ]        [ Reset ]      |
|                                            |
|   Preview:  (24) (40) (96)                 |
|                                            |
|   This image is visible to the server      |
|   and its members. It is not end-to-end    |
|   encrypted.                               |
|                                            |
|   [ Choose another ]        [ Save ]       |
+--------------------------------------------+
```

- **Input:** JPEG, PNG, or WebP; maximum 2 MiB; complete-frame fit into a square canvas
  with a dimmed background. Reject unsupported types and oversized files before decode
  where possible. The fit/export step removes EXIF location and orientation metadata; this
  is defense in depth, not a privacy guarantee for the visible image.
- **Output:** a square image at the largest needed size (target 512×512, encoded quality
  chosen for clarity under 2 MiB). The exact encoder and whether the server re-encodes are
  implementation details; the preview must match the stored fit.
- **States:** no avatar → generated fallback + "Add photo"; loading → skeleton over the
  fallback, never a blank hole; uploading → 2dp progress ring + "Uploading"; success →
  180ms crossfade/scale; error → specific message + **Retry** or **Choose another**;
  offline → action disabled with "Connect to change avatar"; removed → fallback with a
  confirmation.
- **Ownership:** users change their own avatar; group owners/admins change the group
  avatar; server owners/admins change the server avatar in the desktop GUI. A member who is
  not an owner/admin sees the avatar but no edit affordance (not a disabled button).
- **Propagation:** the avatar reference is carried in the signed user/group/server profile
  update. Clients cache by content reference; a changed avatar crossfades, and an old cached
  image is never shown as current after a verified update. Offline caches may be stale; the
  UI does not animate a stale image as if it were new.

## 8. Core components

### 8.1 Message bubbles

- Incoming `surface-2`; outgoing `accent-soft`; both use `text-primary`. Outgoing is not a
  solid coral block; the tint is enough to read direction without shouting.
- Radius 18, with a 6dp corner on the sender's bottom corner. Padding 12×9. Max width 78%
  (300dp cap). Consecutive messages from one sender: 2dp gap, 8dp between groups.
- No timestamp or delivery tick inside a bubble. A centered timestamp appears only when at
  least five minutes have passed since the previous message or at a day/date boundary.
  Continuous messages do not repeat timestamps. Exact time lives in Message info and in the
  message's accessibility metadata.
- Delivery/read is one quiet `Sent`/`Seen` line below the last outgoing message or outgoing
  run, never on every bubble. `Sent` means the server accepted the envelope; `Seen` requires
  a read receipt. A server ACK never renders as device delivery or as Seen. Group
  per-member delivery/read details live in Message info. No clock, single-check, or
  double-check glyphs.
- Group chats: sender name 12/16 `text-secondary` semibold above the first bubble in a run;
  avatar only on the last bubble. No rainbow sender colors.
- Reply quote: 3dp accent bar, `surface-3` at 60%, one line of name + two of text; tapping
  scrolls to the original. The quote is not a second bubble.
- Media: 16dp radius, 4dp inner padding, caption below. File rows 64dp high, 40dp icon
  tile, name one line, size/status, 2dp progress bar.
- States: `Sending…` only while a network send is in flight; `Queued — not sent` is a
  distinct state for a message durably in the retry outbox. A queued row offers **Send now**
  (tap the status) and **Cancel**; cancellation asks for confirmation, removes the exact
  encrypted outbox entry, and leaves the bubble as `Cancelled — not sent`. The ratchet/MLS
  state is never rolled back, and a queued attachment keeps its local blob. `Sending…` is
  already in flight and cannot be cancelled. Both queued and sending states are part of the
  single bottom status line while the last outgoing run is unsent; failed messages keep a
  `danger` icon + **Retry** on the row. Deleting locally removes the bubble; "Message
  deleted" only appears if a remote delete event exists (post-v1 protocol question).
- System events: centered 12/16 `text-tertiary`, no bubble, e.g. "Lina created the group."
- Date separators and gap timestamps: centered caption; no horizontal rules through the
  message list.
- Accessibility: one semantic node per message: "You, text, sent 14:32." Expose the exact
  time even when the visual timestamp is hidden. Announce the single `Sent`/`Seen` line
  once, not per bubble; say "Seen" only with a read receipt. Failed messages expose a Retry
  action. Don't announce bubble alignment.

### 8.2 Buttons

- Primary: 48dp high, 16dp radius, accent fill, `on-accent` label 15/20 semibold, 16dp
  horizontal padding, optional 20dp icon + 8dp gap. Pressed `accent-pressed`; disabled 38%
  fill with `text-disabled`; focus 2dp accent ring offset 2.
- Secondary: `surface-2`, 1dp `border-strong`, `text-primary`. Tertiary: text-only accent.
  Destructive: outlined `danger` for reversible actions; filled `danger` only for the final
  irreversible confirmation ("Reset account"), after typed confirmation.
- Loading replaces the label with a 20dp spinner, preserving width. Full-width on mobile
  forms; 36–40dp height on desktop admin. Pills only for chips, never primary buttons.
- One primary action per screen. Two competing filled buttons is a bug.

### 8.3 Inputs

- 52dp high, 16dp radius, `surface-2`, 1dp `border-strong`, label above at 14/20
  `text-secondary` (persistent, not floating), placeholder `text-tertiary`.
- Focus: 2dp accent border, no glow. Error: 1dp danger border + 12/16 danger helper that
  names the fix. Disabled: `surface-1`, `text-disabled`.
- Search: 44dp pill, `surface-2`, 1dp `border-strong`, icon + field + clear. Focusing expands
  to a full-screen search task.
- Code/ID fields: JetBrains Mono 16/24, grouped formatting, paste-friendly, checksum error
  inline. Never auto-advance one character at a time.
- Composer: 52dp min, multiline, attach 48dp, send 48dp circular accent; send is disabled
  only when empty, not when offline (offline queues).

### 8.4 Lists

- Chat row 72dp: 48dp avatar, 12dp gap, name 16/24 semibold, preview 14/20 secondary
  (one line), time 12/16 tertiary, unread badge. Pinned section label 12/16 semibold;
  muted chats use `text-secondary` and a neutral badge. A terminal zero-member group row
  carries a quiet `Ended` label and the preview `Group ended — history only`; the row still
  opens local history. A group the user merely left keeps its last-message preview.
- Divider 1dp, inset 72dp; no dividers between cards.
- Swipe: archive (neutral) and mute (neutral); destructive delete stays in Chat Info with
  confirmation. Long-press opens a context sheet (mark read, pin, mute, info) with a server
  identity block and **About badges** when the row carries a server mark.
- Settings row 56dp: 24dp icon, title 16/24, optional subtitle 14/20, chevron 16dp.
  Admin table row 44dp desktop with 12/16 header.
- Empty list: 48dp line icon, 18/26 Manrope title, 14/20 secondary body, one primary and
  one secondary action, max 280dp wide.

### 8.5 Dialogs

- Phone max 320dp, desktop 420dp; 18dp radius, 24dp padding; title 20/28 Manrope 600;
  body 15/22; actions right-aligned, stacked full-width under 360dp.
- Destructive dialogs name the object and consequence: "Ban Arjun? They lose access to
  Chen Home. This cannot be undone." The confirm button repeats the verb ("Ban"), not
  "OK". Cancel is left/secondary. No close X; cancel is the escape.
- **Reset account** is a full-screen destructive flow, not a one-tap dialog. It names the
  user's identity on the active server (the server-side identity, not the server's `srv:`
  key), says that this identity is deleted (not only local data), that local keys, history,
  wallpapers, and settings are destroyed, that delivered messages cannot be recalled, and
  that there is no recovery. It requires typing `RESET` plus the device credential, and it is
  blocked while owner/group preconditions are unmet. The label is "Reset account", but the
  body says "your identity on Chen Home" so it never implies a recoverable account system or
  deletion of the server itself.
- New-identity and server-pin-change states are **full-screen blocking states**, not
  dialogs; they need room to explain and cannot be dismissed accidentally.

### 8.6 Sheets

- Top radius 18, drag handle 32×4, scrim, max 90% height, 16/24 padding, safe-area bottom.
- One sheet at a time. Selecting an item closes the sheet; it does not open another.
- **The server switcher is an anchored dropdown, not a bottom sheet**: 276dp wide, directly
  below the Chats/Contacts chip, no scrim, outside-tap to close, 160ms fade/translate.
- **Chat Info is a full-screen page**, not a sheet. The chat header's three-dot action opens
  it with media/files/links, members, the Server section, verification, mute, disappearing
  settings, and block/report. Tapping the header name/avatar opens a lightweight profile
  sheet instead.
- Attachment sheet: 4-column grid of 64dp tiles with 12/16 labels; recent media first,
  then camera, file, location (if v1), contact. No nested "more" for core actions.
- Desktop uses a side panel or modal, never a bottom sheet.

### 8.7 Toasts, banners, snackbars

- Snackbar: bottom, 16dp above the nav/IME, `surface-3`, 1dp border, 14/20 text, one accent
  action, 4s. One at a time; queue, don't stack. No snackbar for errors that need a
  decision; use inline or a dialog.
- Inline banner under the app bar: 40dp, 18dp icon, 14/20 text, optional action. Offline is
  neutral (`surface-2`), warning is `warning-soft`, failure is `danger-soft`.
- Never toast "Message sent" or "Copied" more than once per action; the state change is
  enough.

### 8.8 Badges

- Unread: accent fill, `on-accent`, 20dp high, 20dp min width, 10dp horizontal padding,
  11/14 semibold; 99+ cap. Muted unread: `surface-3` + `text-secondary`, no accent.
- Mention: accent-soft fill, accent text, `@`.
- Role: "Owner" outlined, "Admin" accent-soft; 11/14. No global "verified" badge for
  people.
- Status dot 8dp with 2dp background ring; always paired with text in accessibility.

**Server badge.** A 12dp mark after the server name in Chats rows and the server chip, and
14dp on Server profile/Server Home. Chat-list marks, the Server Profile badge, and the badge
sheet carry a constant 6–8s low-contrast shimmer; the chip badge uses the same sheen. The mark is a
**rounded-square badge surface** containing a **centred SVG checkmark** (12×12 viewBox, path
centred), never a baseline-shifted text glyph such as `✓`. Gold and blue use the same check;
colour and the accessible label distinguish them:

| State | Mark and token | Accessibility label |
|---|---|---|
| Gold / developer reference | Centred SVG check on a rounded-square gold badge, `badge-gold-fg`/`badge-gold-bg` | "Gold badge, developer reference server. Signed by the Syna developer release key. Not a security guarantee." |
| Blue / verified | Centred SVG check on a rounded-square blue badge, `badge-blue-fg`/`badge-blue-bg` | "Blue badge, verified server. Signed by the Syna verification key. Verification criteria are still being defined." |
| None | No glyph | No badge announced on ordinary rows; Server profile may show a neutral "Unverified" status with "No badge. No trust claim." |
| Invalid / expired / removed | No row glyph | On Server profile and badge sheet: "Unverified. A badge was presented but could not be verified, or a previously shown badge is no longer valid. The fingerprint is unchanged." |

- The server cannot self-issue; the client verifies the signed attestation against pinned
  issuer keys. An invalid, expired, or removed attestation never draws a row badge. If a badge
  was previously seen, Server profile and the badge sheet show an **Unverified** state with a
  warning and the unchanged fingerprint; never silently downgrade. Never draw a gray
  "unverified" badge in a row; for a server that never had a badge, absence is ordinary and
  no warning is shown.
- Tapping the badge, in Chats, the server chip, the join preview, Server Home, or Server
  profile, opens **SRV-16 Badge sheet**. When no row mark remains after invalidation, the
  Server profile badge area opens the same sheet with the Unverified state. Chat rows expand
  the 12dp mark to a 48dp hit target; long-press still opens the row context sheet with a
  server identity block and **About badges** (SRV-15). Desktop hover/focus or click opens the
  same sheet. Provide a TalkBack custom action "Open server badge details" on the row.
- The sheet shows the badge kind (gold developer / blue verified), issuer, subject `srv:` ID,
  server fingerprint, issued date and scope, and what the badge does **not** mean: it does not
  grant message access, prove an audit, or guarantee moderation. Actions are **View server
  profile** and **Close**. Treat it as a dialog: trap focus, return focus to the badge on
  close, and announce the badge kind and limitation text.
- The mark is never used for contact verification, message encryption, moderation, or
  "official". Gold marks the developer/reference instance, which has no protocol privileges.
  Gold/blue copy always includes the issuer and the "not a security guarantee" limit. No
  badge is not an error state.
- Chat-list badges, the Server Profile badge, and the badge sheet use a constant 6–8s
  low-contrast surface shimmer. It is a sheen, not a pulse, and must never reduce
  readability. The server chip badge uses the same slow sheen. Badge bg/fg is fixed in every theme: blue
  `#5AA9FF` and gold `#F0B429` are never darkened on Paper White/custom light bases, and no
  theme supplies a different bg/fg. Reduced motion disables the shimmer; the centred check,
  fixed fg/bg, and text remain. Invalid/removed states appear immediately and never animate
  in. The shimmer is never the only trust signal; the badge sheet text carries the meaning.

### 8.9 Security indicators

Three levels, deliberately quiet:

1. **Server identity.** Join shows the fingerprint; Server Home and Server profile show it
   persistently, and every Chat Info repeats it in the Server section. Pin provenance is
   stored per server and shown honestly: **Scanned from invite** (setup or invite QR/link),
   **First use — unverified certificate** (HTTPS trust-on-first-use; neutral warning),
   **Changed certificate — reviewed** (signed rotation proof plus explicit in-app review),
   and **Address changed — reviewed** (a new pin recorded by the address-change flow).
   Older pins show **Certificate recorded — source unknown**. None of these labels means the
   operator was verified: only comparing the SHA-256 fingerprint out of band is strong
   verification. A changed certificate is a blocking full-screen state. Never label a
   recorded fingerprint as verified, pinned, or “TLS 1.3” unless the connection actually
   measured that. Fingerprint is Crockford base32 in groups of five, same checksum encoding
   as Syna ID, set in JetBrains Mono 13/20.
2. **Contact verification.** Safety numbers are 12 groups of five decimal digits (60 digits).
   States: **Not verified** (neutral text, not red), **Verified on <date>** (12dp circular
   check + text), **New identity** (contact reinstalled; old identity unreachable; add and verify
   the new Syna ID before sending). Copy: "This proves both sides see the same identity
   keys. It does not prove who they are in real life." There is no same-ID "safety number
   changed" state in v1.
3. **Encryption and device.** Chat Info: "Messages are end-to-end encrypted. The server
   relays ciphertext. Names and avatars are server-visible metadata." Security Center: device
   lock status, no-recovery statement, server
   pins, verified contacts. No lock icon per chat; no green shield.

Admin surfaces state "Administrators cannot read messages" at the moderation action, not
as a footer. Never use the word "secure" as an unqualified badge.

### 8.10 Navigation components

- Bottom nav 62dp minimum + inset (grows with font scale and wrapped labels); icon 24,
  label 11/14 semibold; active accent + 56×28
  accent-soft pill; inactive `text-secondary`. Three items only: Chats, Contacts, Profile.
  v1 shows one active server and has no ALL toggle, aggregate inbox, or dead LAN switch.
- App bar 56dp: root title 20/28 Manrope 600; chat title 18/24 Inter 600 with 12/16
  subtitle (server name or verification state). A verified contact shows a 12dp circular
  check beside the name, with "Verified" text in the subtitle. Actions 48dp. In a chat, the
  three-dot action opens **Chat Info** as a full-screen page; the name/avatar opens a
  lightweight profile sheet.
- Server chip: fixed **180dp** width (excluding safe-area insets), 32dp high, 24dp server
  avatar/monogram, 14/20 name, 8dp connection dot, optional 12dp badge, 16dp chevron,
  `surface-2` on press. The name ellipsizes; the avatar, badge, and chevron keep fixed
  slots. The chip never grows or shrinks with the server name. The whole chip is one 48dp
  target that opens the **SRV-09 Server switcher dropdown**; the chevron is a visual
  affordance, not a separate action. The dropdown is anchored directly below the chip, 276dp
  wide, with no scrim; tapping outside closes it. It opens with a 160ms fade/translate.
  Rows show avatar, name, badge, `srv:` short ID, connection state, and an active check;
  selecting a profile switches the active server. It offers **Add server** and an active
  **Server Home** shortcut, and has no ALL row/toggle (ALL is v1.1). Profile has no top-right
  settings icon and no Servers list: settings are rows in Profile, server switching is via the
  chip, and server profile/management is via Chat Info or Server Home. Owner/admin management
  lives on the Server Profile page, not Server Home.
- Desktop sidebar 240dp, 36dp rows, 14/20 labels, active row accent-soft + 3dp accent bar.

### 8.11 Loading, empty, error

- Skeletons: `surface-2` blocks, 8dp radius; fade in 120ms, then stay static. No looping
  shimmer. Show cached content immediately; never flash a skeleton over data that already
  exists.
- Empty states teach the next action, not the product's feelings. No illustrations of
  people hugging phones.
- Errors say what failed, why if known, and one next action. "Couldn't reach Chen Home.
  Check your connection or server address." Never "Something went wrong."

### 8.12 Avatar components

- **`Avatar`.** One component with a `kind` of `user`, `group`, or `server`; sizes 24, 32,
  40, 48, 64, 96, 128. User = circle; group/server = 28% corner radius. The component owns
  the fallback, loading, and error states so no screen invents its own.
- **`ServerChip`.** Fixed 180dp wide, 32dp high; 24dp server avatar, name 14/20 (ellipsized
  within the fixed slot), 8dp connection dot, optional 12dp badge, 16dp chevron. The chip
  never resizes with the server name. The whole chip is one 48dp target for the **SRV-09
  Server switcher dropdown**; the badge is a separate 48dp target for the badge sheet. The
  chevron is decorative. Its accessibility label reads "Chen Home, connected, server list"
  and, when a badge is present, "Chen Home, connected, gold badge, developer reference
  server, server list" (state and badge as text). At 200% font scale the name may truncate
  further; the full name stays in the accessible label and Server Home.
- **`ServerSwitcherDropdown`.** Anchored menu directly below the server chip; 276dp wide,
  max height bounded by the safe area; no scrim. Opens with 160ms fade/translate (instant
  under reduced motion); tapping outside or Back closes it, and selecting a row closes it.
  Rows show avatar, name, badge, `srv:` short ID, connection state, and an active check;
  row tap switches the active server with the 200ms switch state. Footer actions: **Add
  server** and **Server Home** for the active profile. No ALL row, aggregate toggle, or dead
  LAN switch; ALL is v1.1. Announce the active server and that selecting switches identity.
- **`ServerNameLabel`.** 12/16 `text-secondary`, max 10 characters, ellipsis; full value in
  the accessible label and in Server Home/profile. At extreme widths the visual label may be
  omitted entirely, but the badge and accessible name remain. It is not a link; the
  enclosing row or header handles navigation.
- **`AvatarEditor`.** Source picker → complete-frame fit/zoom → preview at 24/40/96 → Save.
  Progress, retry, and validation live in the editor, not in a toast. Desktop uses a modal
  fitter; Android uses a full-screen task (PRF-03).
- **Loading:** show the generated fallback immediately and crossfade to the image over
  180ms when it decodes. Never show a blank circle or a spinner-only avatar. A failed image
  keeps the fallback and logs no user-facing error unless the user opened the avatar.
- **A11y:** "Avatar for Mei", "Group avatar for Saturday Book Club", "Server avatar for Chen
  Family". A photo is never described beyond its owner; no face description. The image is
  decorative when the name is adjacent, but the component still exposes the label for
  standalone use.
- **Touch:** an avatar is never the only way to open a profile or change a photo; the row or
  an explicit **Change photo** action is also present.

### 8.13 Voice messages

Voice is an audio attachment (`kind: "voice"`, `duration_ms`, audio MIME type), not a call
or a separate mode. It is encrypted like any attachment; the server stores ciphertext and
does not transcribe it. The 5:00 maximum is a UI/product limit; codec and bitrate remain
open.

**Recording**

```
+----------------------------------------------+
|  ● 0:18 / 5:00   ▂▃▅▆▃▂▁▂▄▆▅▃   [lock] [x]  |
|     Slide up to lock · slide away to cancel  |
+----------------------------------------------+
```

- The composer shows a 48dp mic when the text field is empty. Attach stays to its left.
  Hold the mic to record; release to send. Slide up to lock, then **Stop** opens a preview
  with **Send** and **Delete**. Slide away/left cancels with a short "Cancelled" snackbar.
- Accessible alternative: tap the mic to start, then use **Stop**, **Send**, and **Delete**
  buttons. Hold-only is never the only path; Switch Access and TalkBack users get the same
  result.
- Timer `M:SS / 5:00` uses tabular numerals. A one-line warning appears at 4:30 ("30
  seconds left"); at 5:00 recording auto-stops and opens the preview. The recording is
  never silently truncated.
- Minimum 1s. Shorter clips are discarded with "Hold a little longer" (or "Recording too
  short" for the tap path). Live waveform is amplitude-only and decorative; the timer is
  the source of truth.
- Permission: ask on first use with a one-line reason ("Syna records only while you hold
  the mic"). Denied → inline banner + **Open settings**; permanently denied → the same, with
  "Microphone access is off in Android Settings". Mic busy (call/another app) → "Another app
  is using the microphone" + Retry. No background recording: leaving the app or locking the
  screen stops recording; a clip ≥ 1s stays as an unsent draft, a shorter one is discarded.
- Sending while offline is allowed; the voice row queues like any attachment. Upload
  progress is per row with cancel/retry.

**Playback**

```
Idle/paused:  (▶)  ▂▃▅▆▃▂▁▂▄▆▅▃▂   0:18 / 0:42
Playing:      (❚❚) ▂▃▅▆▃▂▁▂▄▆▅▃▂   0:18 / 0:42
```

- Voice bubble: one 40dp play/pause control, static waveform (or a 2dp progress track),
  elapsed/total duration. The control shows a **play** icon while idle, paused, or stopped,
  and swaps to a **pause** icon while audio is actually playing. The icon swap is an 80ms
  crossfade at the same target; it never animates if playback has not started.
- The waveform is static while idle. It animates only during active playback (or recording);
  pausing freezes the waveform and progress at the current position, and resuming continues
  from there. Stopping returns the control to play and freezes/resets the progress according
  to the player state.
- Playback does not autoplay. Only one voice plays at a time; a call or another app takes
  audio focus, pauses playback, and swaps the control back to play. Seeking by drag is
  optional [H]; the play/pause target is mandatory.
- Reduced motion: use a static progress bar with elapsed/total text, no bar animation, and
  no decorative motion during playback. The control still swaps play/pause, and the position
  still advances.
- No transcription, captions, or speed control in v1. A waveform is not a substitute for
  duration; both the label and the text show the length.
- Group voice messages use the same sender name/avatar rules as other messages. The bubble
  is a single semantic node: "Voice message, 42 seconds, from Mei, sent 14:33, not played."
  Playback controls are separate actions; progress is announced on request, not every
  second.
- Burn voice: the bubble is covered by a **Tap to play and burn** cover. Tapping play starts
  the burn timer and playback; pausing does not pause the burn timer. Once burned, the
  bubble becomes a non-playable "Burned" tombstone. This is client-enforced, not
  screenshot-proof.

### 8.14 Disappearing messages

Two distinct modes, never merged in copy:

1. **Per-chat timer (TTL).** Off / 1 hour / 1 day / 7 days. Starts at send; each client
   deletes its local copy at expiry (an offline device deletes on next launch). The server
   envelope TTL covers the queue. It is shown in Chat Info as "Disappearing messages: 1
   day"; changes apply to new messages only and post a system event. TTL does not require
   receipts.
2. **Burn after reading.** Off / 8 s / 30 s / 2 min, chosen per message in the composer.
   Starts when the recipient opens the message; the recipient sends a burn receipt; the
   sender deletes after the receipt or a fallback. Group burn is per member. Burn requires
   receipts from each recipient; if the sender's receipts setting is off, the option is
   disabled with an explanation. If a recipient's client cannot return a receipt, the
   sender sees "Burn unconfirmed" and falls back to the chat TTL if set, otherwise a bounded
   local fallback [H].

```
Composer timer sheet
+--------------------------------------------+
| Message timer                              |
|--------------------------------------------|
|  ( ) Off                                   |
|  ( ) Burn after reading                    |
|      8 seconds · 30 seconds · 2 minutes    |
|                                            |
|  Burn needs a receipt so the sender knows  |
|  when to delete. Receipts are off in       |
|  Privacy. [ Open Privacy ]                 |
|                                            |
|  TTL for this chat: 1 day             >    |
+--------------------------------------------+
```

- The per-chat TTL picker uses radio rows, one primary **Save**, and a plain explanation:
  "New messages disappear for everyone after 1 day. Messages already sent keep their
  timer." In a group, only the owner/admin can change it [H]. The system event is visible to
  all members.
- The burn cover is a neutral `surface-2` tile with a small timer icon and **Tap to view**;
  no lock wallpaper, no blur that implies encryption. On open, content reveals immediately
  (no entrance animation) and a countdown banner sits above the composer: "Burns in 0:08".
  The countdown uses tabular numerals; it does not pulse or flash. At expiry the content is
  replaced by a quiet "Burned" tombstone with no recoverable text.
- Sender state before open: "Burns after Mei opens it." After the receipt: "Opened — deleting"
  then the tombstone. Group state: "Burned for 3 of 5" in Message info; the bubble remains
  for members who have not opened it. A removed member is out of scope.
- Honest limits, shown in the TTL screen and in the burn legend: screenshots, modified
  clients, notification previews, and recipients can retain content; the server cannot
  recall delivered copies and only expires queued ciphertext. Never say "screenshot-proof",
  "unsend", or "delete for everyone".
- Motion: security states (burn start, expiry, invalid/removed badge, pin change) appear
  immediately. Countdown text updates without animation. Reduced motion changes nothing
  about the timer.

## 9. Accessibility

- **Contrast:** WCAG 2.2 AA minimum. Body 4.5:1, large text 3:1, icons/controls 3:1. The
  token pairs above pass; disabled text is exempt but still legible.
- **Touch:** 48×48dp minimum, 8dp separation. Swipe actions have visible alternatives in
  long-press menus. No drag-only interactions.
- **TalkBack:** logical traversal; merge chat rows into one announcement ("Mei, Chen
  Family, 2 unread, last message…") and insert the badge phrase only when a badge is
  present; messages announce sender, content, exact time, and the single `Sent`/`Seen`
  state when relevant; visual gap timestamps are not repeated; decorative icons are hidden;
  avatars say "Avatar for X"; server fingerprints
  (Crockford base32) and safety numbers read in groups of five; safety numbers are 12
  groups of five decimal digits (60 digits); new-identity notices use an alert dialog
  announcement.
- **Contact check:** the chat-header verified indicator is a 12dp circular check, announced
  as "Verified contact" plus the verification date; it is never announced as a server badge
  and is never color-only. The safety-number screen keeps the key action.
- **Server marks:** the badge is never color-only. Its label includes the badge meaning and
  the issuer ("gold badge, developer reference server, developer release key"), and the row
  offers an "Open server badge details" custom action. The server name is announced even when
  visually hidden by overflow. Do not announce "no badge" on every ordinary row; do announce
  an **Unverified** warning when a previously seen badge is invalid or removed. The badge
  sheet announces kind, issuer, subject `srv:` ID, fingerprint, issued date/scope, and the
  three limitations; focus is trapped and returns to the badge on close.
- **Appearance:** theme, accent, pattern, and wallpaper changes keep body text at WCAG 2.2 AA
  at 200% font scale. Offer base presets Graphite/Pure Black/Paper White/System; accents
  Coral/Teal/Indigo/Amber; patterns None/Dots/Grid/Waves/Noise/Crosshatch/Rings. The custom
  wallpaper applies to the Chat conversation surface only, never the Chats list. Never use a
  pattern or wallpaper as the only server identifier; the server name, badge, and text remain
  authoritative. Expose theme/accent/pattern/wallpaper controls as labeled lists or radio
  groups, not color swatches alone. Announce the active preset and accent, and keep the
  text-size preview readable.
- **Voice:** the mic is "Record voice message"; recording state announces start, the 4:30
  warning, the 5:00 stop, and cancel/permission errors, but not every timer tick. Playback
  is "Voice message, 42 seconds, from Mei"; the waveform is decorative, and elapsed/total
  duration is text. The control is labeled "Play voice message" while idle/paused/stopped and
  "Pause voice message" while playing; state changes are announced, progress on request. A
  tap-to-start alternative exists for every hold gesture.
- **Disappearing:** the TTL setting is read as "Disappearing messages, 1 day"; the burn
  cover says "Burn after reading, 30 seconds. Tap to view." The countdown is announced
  politely at start, at 10 seconds and 3 seconds remaining (or the nearest thresholds), and
  at expiry—not every second. The honest-limits paragraph is part of the same screen, not a
  tooltip.
- **Font scaling:** support 200% without clipping. No fixed-height text containers;
  buttons and rows grow; test 320dp width, 1.0/1.3/2.0 scale. Keep 16sp body default.
- **Color independence:** unread is bold + badge; error is icon + text; verified is circular
  check + text (the safety-number page keeps the key action); connection is dot + label. Never
  color alone.
- **Reduced motion:** honor system animation scale; replace slides with 120ms fades or
  instant state; no wallpaper crossfade, parallax, or badge shimmer; keep progress
  indicators and timer text. Chat-list/Server Profile/badge-sheet badges keep their shape,
  fg/bg pair, and text; only the ambient sheen is disabled.
- **Focus (desktop):** visible 2dp accent ring, logical tab order, Esc closes sheets/dialogs,
  Enter sends, Shift+Enter newline.
- **Haptics:** light on send, reject on failure, selection tick on long-press; respect
  system settings.

## 10. Localization

- This pre-release ships English UI copy only. Simplified Chinese is planned but not
  claimed: most security and destructive copy is still hardcoded in the Compose screens,
  and a partial migration would break formatting and plural handling. Correct this claim
  before advertising Chinese support. When it lands: use ICU MessageFormat, plurals, and
  named placeholders; no string concatenation; no hardcoded "1 message".
- Allow 30% expansion for buttons and labels; Chinese is often shorter but taller.
- Chinese typography: Noto Sans SC, +2 line height, no letter spacing, no uppercase,
  full-width punctuation, no hyphenation, no justified text. Test mixed strings:
  "Mei 发来 3 条消息".
- Dates: locale-aware; respect 12/24-hour system setting; relative under 7 days, absolute
  after. Server audit timestamps use locale + timezone.
- Names: one display-name field, 1–50 characters, no first/last split, no "real name"
  requirement. Do not transliterate.
- Server name: 1–10 Unicode scalar values, signed. Chinese names may use all 10 characters,
  so test 10 CJK characters in the chip, chat row, and Server Home; the signed value is
  never truncated at storage time, only ellipsized in a given layout.
- Terminology glossary (freeze before translation): identity 身份, server 服务器, server
  profile 服务器资料, server badge 服务器徽章, reference server 参考服务器, verified
  server 已验证服务器, avatar 头像, invite 邀请, setup code 管理员设置码, safety number
  安全号码, fingerprint 指纹, verification 验证, voice message 语音消息, disappearing
  messages 限时消息, burn after reading 阅后即焚, recovery 恢复, backup 备份, Chat Info
  聊天信息, Reset account 重置账户（删除你在该服务器的身份与本地数据）, Sent 已发送,
  Seen 已读.
  Never translate "Syna", "Syna ID", or `srv:`.
- Badge copy: "Reference server. Signed by the Syna developer release key. Not a security
  guarantee." → "参考服务器，由 Syna 开发者发布密钥签名。这不是安全保证。" "Verified
  server. Verification criteria are still being defined." → "已验证服务器。验证标准仍在
  制定中。" Do not translate "verified" as "安全" or "官方".
- Disappearing copy: "New messages disappear for everyone after 1 day." → "新消息将在 1 天后
  为所有人消失。" "Burns 8 seconds after Mei opens it." → "Mei 打开后 8 秒焚毁。" Keep
  the distinction between 限时消息 and 阅后即焚; do not use 阅后即焚 for the chat TTL.
- No flags for language. Language changes apply immediately, no restart.
- Layout uses `start/end`; RTL is not v1 but should not require a rewrite.

## 11. Compose implementation notes

- **Token sharing:** put raw tokens in a pure-Kotlin `:design-tokens` module used by Android
  and Compose Desktop. Put shared composables in `:design-compose` only if Compose
  Multiplatform is adopted; otherwise keep thin platform wrappers over the same tokens. Do
  not fork hex values. **[H]** CMP for shared components may be worth it for the server
  GUI's cards and typography.
- **Theme:** Material 3 as the substrate, wrapped in
  `SynaTheme(preset, accent, textSize, density)`. `preset` is Graphite (default), Pure Black,
  Paper White, or System; `accent` is Coral, Teal, Indigo, or Amber, each resolving its own
  semantic pair; `textSize` is Small/Default/Large; `density` is Comfortable/Compact. System
  resolves through `isSystemInDarkTheme()`; an explicit preset is stored locally in Settings.
  Disable dynamic color. Expose `LocalSynaColors`, `LocalSynaTypography`, `LocalSynaShapes`;
  components never use raw `Color(0x...)`. A light preset must provide every surface token;
  do not fall back to a dark token when a light override is missing.
- **Appearance:** persist theme, accent, pattern, text size, density, reduced motion, and the
  wallpaper reference locally. Draw patterns as static 2–6% tiles behind content;
  decode/pre-render the wallpaper once, apply dim/blur as an overlay, and store the image
  encrypted at rest with the client data key. The wallpaper is drawn only on the Chat conversation surface, never the Chats
  list. Exclude it from recents and notifications; never upload it. Crossfade themes,
  accents, and wallpapers over 240ms and patterns over 180ms after decode; never animate the
  wallpaper during scroll, and swap instantly under reduced motion. Avatars remain
  server-visible metadata and are not part of appearance storage.
- **Typography:** bundle Inter variable (or 400/500/600), Manrope 600/700, Noto Sans SC
  400/500/700, JetBrains Mono 400/500. Build `FontFamily` lists so Latin falls back to
  Noto for CJK glyphs. Android: `PlatformTextStyle(includeFontPadding = false)` and
  `LineHeightStyle(Alignment.Center, Trim.None)`; verify CJK clipping at 200%.
- **Spacing/shape:** objects, not a CompositionLocal per value. `SynaSpacing.md` etc.
  Shapes via `RoundedCornerShape`; bubble corner via per-corner shape.
- **Insets:** edge-to-edge; `Scaffold`; `imePadding()` on the composer;
  `navigationBarsPadding()` on bottom nav; `WindowInsets.safeDrawing`.
- **Lists:** `LazyColumn` with stable keys and `contentType`; reverse layout for messages;
  preserve scroll on new messages only when at bottom; `rememberSaveable` drafts; avoid
  item animations on first load. Chat rows and the fixed 180dp server chip must survive a
  10-CJK-character server name and 200% font scale without reflow, growth, or clipping the
  badge/chevron; ellipsize the name, not the fixed slots. Implement the timestamp gap rule
  in the list model, not by measuring text: inject a centered timestamp when the previous
  message is at least five minutes older or the local date changed.
- **Navigation:** Navigation Compose with a single back stack; predictive back; bottom nav
  is Chats / Contacts / Profile only. Chat Info is a full-screen destination pushed from the
  chat header; the name/avatar profile sheet is a separate lightweight overlay. Profile has
  no settings icon and no Servers list. Deep links map to SRV-02 preview, ONB-04 claim, or
  SRV-04 for a known `syna://server` membership; unknown servers go to SRV-02, never
  auto-join. Pending invite or setup link survives
  process death via saved state, encrypted at rest. Setup codes are never accepted by
  SRV-02.
- **Avatars:** use one image-loading pipeline with a deterministic fallback and a
  content-keyed cache; crossfade 180ms, no scale under reduced motion. Fit with the
  platform photo picker; do not request broad storage permission for a single image. Strip
  EXIF on export where the decoder exposes it. Cap input at 2 MiB and validate the decoded
  dimensions before upload.
- **Voice:** record to app-private storage, not shared storage; stop on lifecycle
  background/lock; release the mic immediately after stop. Use a single audio-focus owner
  for playback and pause on calls. Keep the idle waveform static; drive animation only while
  recording or playing, freeze it on pause, and resume from the same phase/position. Bind the
  icon to the player state: play when `isPlaying == false`, pause only when `isPlaying ==
  true`; swap within the same 40dp target. Under reduced motion draw a static 2dp progress
  track with elapsed/total text; the icon still reflects play/pause. Do not autoplay, loop, or
  transcribe. Show duration from the attachment metadata, not from a local guess after
  decrypt.
- **Disappearing:** schedule deletion from the local message record and the chat TTL; a
  process restart must not resurrect an expired message. Burn countdown uses a monotonic
  clock, not wall clock. Never render a screenshot-proof claim.
- **Accessibility:** `semantics(mergeDescendants = true)` on rows; `liveRegion` for the
  connection banner (polite, not assertive); custom actions for swipe and "Open server badge
  details"; `contentDescription` for every icon-only button; test with TalkBack and Switch
  Access. Test hold-to-record with Switch Access and the tap alternative. Trap focus in the
  badge sheet and return it to the badge on close.
- **Badge shimmer:** use one shared `rememberInfiniteTransition` per visible badge group,
  6–8s linear, low-contrast gradient sheen clipped to the badge surface; do not animate the
  glyph's color or the text. Cancel when the row/screen leaves composition. Disable under
  reduced motion and when the app is not resumed. The centred check, fg/bg pair, and
  accessible label must be complete with the shimmer removed.
- **Reset account:** the flow must stop network work, require typed `RESET` and the device
  credential, sign the server-side identity deletion request while keys still exist, then
  clear encrypted local stores (keys, DB/history, cached media, wallpapers, drafts, settings)
  and navigate to onboarding with the back stack cleared. Never leave a cached "restored"
  profile or wallpaper after success. Failure before server-side identity deletion keeps
  local data so the user can retry; report the failure specifically.
- **Security:** `FLAG_SECURE` on Security Center, safety-number, setup/claim, invite QR, and
  (optionally) chat when screen security is on. Never render token values in recents or logs.
  Screen security may deter capture but is not a burn guarantee; say so in copy.
- **Desktop:** no bottom nav; 240dp sidebar, 44dp table rows, 36dp controls, window min
  1024×700. Reuse tokens, type scale, and card components; desktop can be slightly denser
  (0.9× spacing) but not a different brand. Keyboard-first: focus ring, Esc, Enter.
- **Testing:** Paparazzi/Roborazzi screenshots for Graphite/Pure Black/Paper White, all four
  accents, Small/Default/Large text, Comfortable/Compact density, 1.0/1.3/2.0 font scale, and
  key screens; Compose UI tests for states; manual TalkBack pass per release. Add fixtures
  for: 10-CJK-character server name in the fixed 180dp chip and chat row, all badge states
  (gold, blue, none, invalid, removed) with the shared centred check and fixed `#F0B429`/
  `#5AA9FF` fills on every theme, and the badge sheet with shimmer on/off, circular chat-header
  verified check, avatar fallback/loading/upload error, pattern/wallpaper contrast (including
  a bright image, chat-only wallpaper scope, and reduced motion), light-frame completeness
  (no dark token/launch frame/surface on Paper White, System light, or a custom light base),
  voice idle/recording/playing/paused with play/pause icon swap and reduced motion, timestamp
  gap at 4m59s/5m/day boundary, Sent/Seen below the last outgoing run, Chat Info full page,
  server switcher dropdown with active check and switch, and reset-account
  preconditions/typed confirmation/failure. Baseline profiles for chat list and chat open.
  No blur or heavy shadows on scrolling surfaces.

## Open questions

- Custom accent colours are deferred until contrast validation is automated. Coral, Teal,
  Indigo, and Amber are retained and must be tested for false error/destructive
  associations; this is validation, not an accent choice. Optional Midnight/Sand/Forest
  bases remain pending contrast validation.
- Appearance details: wallpaper contrast limits, whether wallpaper is included in any local
  backup path, per-chat wallpapers (v1.1), and pattern asset ownership. The scope is resolved:
  wallpaper is Chat conversation only, never the Chats list.
- Badge shimmer intensity and exact sheen phase; 6–8s constant is decided. Exact badge-sheet
  copy, including issued date/scope wording, remains open. Default stays calm.
- Badge gold `#F0B429` equals the dark-theme `warning` token. Test that the rounded-square
  check + badge label is not read as a warning; warning keeps its icon + text.
- Reset account: offline behavior when the server cannot confirm identity deletion; whether
  inactive server profiles are deleted locally without server-side identity deletion; exact
  owner/group preconditions and copy; whether reset requires a fresh identity signature plus
  typed `RESET` or typed `RESET` plus device credential. Delivered messages cannot be
  recalled regardless.
- Chat Info information density: full page in v1, but tabs vs stacked sections for
  media/files/links, members, server, and settings; lightweight profile sheet content for
  DMs vs groups.
- Group `Seen`: whether the single below-run status means all current members or at least one;
  Message info carries per-member detail either way. Read receipts remain off by default.
- Server switcher dropdown: row density, whether the active **Server Home** shortcut lives
  in the header or footer, how the 276dp menu flips/scrolls when the chip is near the screen
  edge, and its 200% font layout. The chip stays fixed at 180dp; ellipsize the name or allow
  a compact icon-only state with the full name in the accessible label.
- Text size/density values are hypotheses: 0.9×/1.0×/1.15× and the Compact row heights need
  validation on 320dp at 200% system font; 48dp targets and label visibility are fixed.
- Manrope for titles only, or all headings including chat names? Current proposal: roots
  and dialogs only.
- Avatar output size/encoder and whether the server re-encodes; avatar moderation policy
  (who can clear a group/server avatar, how user avatars are reported) is still open.
- Server badge criteria/process and issuer key rotation. The legend and badge sheet say
  criteria are TBD; do not ship copy that implies an audit or "verified safe".
- Voice codec/bitrate and whether waveform amplitude data ships in the attachment or the UI
  draws a simple progress track. The 5:00 maximum is fixed.
- Burn countdown announcement thresholds and group completion fallback; whether a burn
  receipt is independent of the ordinary receipts switch.
- Server name counting: Unicode scalar values per protocol vs user-perceived grapheme
  clusters. A 10-emoji name can exceed the visual budget; test the counter and overflow.
- Group receipts/typing exposure in v1.x: 1:1 only first, or group-wide opt-in? Default is
  off either way.
- Dynamic color: never, opt-in, or Android-only? Current recommendation: no.
- Token sharing via Compose Multiplatform vs duplicated wrappers; decide with M1.
- Is 18dp too round for dense admin tables? Test consistency.
