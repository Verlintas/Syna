# Themes, Wallpapers & Badge Sheets

Status: M0.1 proposal. Complements `design-system.md` and `motion.md`. The interactive
reference is [`../../prototype/ui/syna-ui.html`](../../prototype/ui/syna-ui.html).

## 1. Theme presets

Keep both brand accents and make the base appearance independent:

| Preset | Background | Surfaces | Text | Notes |
|---|---|---|---|---|
| Graphite | `#0C0E11` | near-black graphite | `#F3F4F6` | Default; current design |
| Pure Black | `#000000` | `#070707` / `#0E0E0E` | `#F5F5F5` | OLED; slightly stronger borders |
| Paper White | `#F7F7F5` | `#FFFFFF` / `#F0F1EE` | `#14171A` | Warm paper, not sterile white |
| System | follow OS | follow OS | follow OS | Default if the user chooses |

Accent presets:

| Accent | Dark | Light | Notes |
|---|---|---|---|
| Syna Coral | `#FF8A70` | `#B83D0C` | Warm, brand default |
| Syna Teal | `#2DD4BF` | `#0F766E` | Calm, security-tool feel |
| Indigo | `#A78BFA` | `#5B21B6` | Cool, slightly playful |
| Amber | `#FBBF24` | `#B45309` | Warm highlight; error colour stays crimson |

All four remain selectable; custom accent colours are deferred until contrast validation
is automated. Error is always a separate crimson and always includes an icon + text.
Coral/teal/indigo/amber are never the only state signal.

Optional v1.1 presets (contrast validation pending):

- **Midnight Navy** `#0B1220` — cool dark; good with Teal.
- **Warm Sand** `#F3EDE3` — soft light; good with Coral.
- **Forest** `#0B1512` — deep green; good with Teal.

A custom background colour picker may be added if the app can validate contrast and
surface separation; until then, the presets above are the safe set.

## 2. Background patterns

Patterns are static, low-contrast tiles behind lists and chat surfaces:

| Pattern | Character | Opacity target |
|---|---|---|
| None | flat surface | — |
| Dots | small 2dp dots on a 24dp grid | 2–4% |
| Grid | 1dp lines on a 32dp grid | 2–3% |
| Waves | very soft repeating curves | 3–5% |
| Noise | monochrome grain | 2–4% |
| Crosshatch | two subtle diagonal line families | 2–3% |
| Rings | widely spaced concentric rings | 2–4% |

Rules:

- Pattern is behind content, never inside bubbles or text fields.
- No parallax, no scrolling animation, no animated pattern.
- Pattern must remain readable at 200% font scale and in both accents.
- Pattern assets are generated or vector; no per-user image upload for patterns.
- Provide a “None” option; default is None.

## 3. Custom wallpaper

- Pick from gallery/camera; square or portrait crop; pan/zoom.
- Apply dim (0–60%) and optional blur (0–20dp) so text keeps AA contrast.
- Store locally, encrypted at rest with the client data key; never upload to the server.
- Custom image wallpapers apply to the **Chat conversation surface only**, never the
  Chats list. The Chats list keeps the base colour and, at most, a subtle static pattern.
- v1: one global chat wallpaper per device. v1.1: per-chat wallpapers.
- Pre-render/compress to the screen size; cache; do not decode a full-resolution image on
  every scroll.
- Disable wallpaper on the lock screen and in recents; exclude it from notifications.
- If the user selects a very bright image, automatically raise the dim overlay to keep
  text contrast; warn instead of silently lowering readability.
- A wallpaper is appearance data, not a message attachment; it is not E2EE and never
  enters the server.

## 3.1 Text size and density

- Text size: Small / Default / Large. It scales chat body text, row names, and previews,
  not the whole UI. Default remains ~16sp body; Large must still fit a 10-character
  server name and 200% system font scale.
- Density: Comfortable / Compact. Compact reduces chat-row padding and list gaps, not
  touch targets below 48dp.
- The settings are device-local and apply immediately; no restart.
- Do not offer free-form layout or arbitrary UI zoom in v1; it breaks hit targets and
  accessibility.
- Theme/background/wallpaper persist across restarts; text size/density do too.

## 4. Theme transitions

- Accent/background change: crossfade 240ms; no flash of incorrect text colour.
- Wallpaper change: crossfade 240ms; image decode should complete before the crossfade.
- Pattern change: crossfade 180ms.
- Do not animate large background images during scrolling or gestures.
- Reduced motion: instant or 80ms crossfade.
- Persist appearance settings locally; they are device-level, not server-level.

## 5. Badge sheet

Tapping a server badge opens a bottom sheet (240ms spring):

```
┌──────────────────────────────────────┐
│  ✓  Developer server                 │
│  ChenFamily                          │
│  srv:9c81k-7m2xq-4b3dz-...          │
│  Fingerprint 9c81k 7m2xq ...         │
│  Issued 29 Nov 2026                  │
│  Issuer: Syna developer release key  │
│                                      │
│  This badge means the server was     │
│  signed by the developer key. It     │
│  does not grant message access,      │
│  prove an audit, or guarantee        │
│  moderation.                         │
│                                      │
│  [ View server profile ]   [ Close ] │
└──────────────────────────────────────┘
```

- Blue verified: issuer Syna verification key; copy explains the review scope and its
  limits. The application process is TBD; ordinary users have no channel.
- Gold developer: issuer developer release key; “run by the developer”, not an audit.
- No badge: no sheet; Server Profile shows “Unverified” and a link to the fingerprint.
- A badge that disappears or fails signature verification shows a warning; never silently
  downgrade.

Ambient motion:

- Gold/blue badges carry a very slow constant shimmer (about 6–8s, low contrast) in the
  Server Profile and, subtly, in chat rows. The shimmer is a surface sheen, not a pulse;
  it must never reduce readability.
- Badge colours are fixed across themes: blue `#5AA9FF`, gold `#F0B429`, with fixed
  foregrounds. Paper White and custom light bases must not darken them. Test both accents
  and all badge states.
- Reduced motion disables the shimmer; the badge and text remain.
- Never animate a badge as the only signal of trust; the sheet text carries the meaning.

## 6. ALL and LAN Link (future)

**ALL** means the Chats screen aggregates messages from multiple server profiles while
receiving them simultaneously.

- v1 keeps one active server connection. Switching is explicit and reconnects.
- v1 saves multiple servers with explicit switching and optional inactive-server REST
  background sync.
- ALL is v1.1: one foreground service manages multiple WebSocket connections, per-server
  state remains isolated even when the same identity is reused, and notifications are
  per-server. It needs battery, connection-cap, and rate-limit controls, plus a clear “ALL”
  filter/server chip.
- Chats rows keep server name + badge, so aggregation never hides provenance.
- Sending from ALL must always name the target server before send.

**LAN Link** is serverless LAN discovery/messaging:

- Separate transport, discovery, identity, and threat model. It is not a v1 toggle.
- It belongs to v2 exploration; do not add a dead switch in v1.
- If it ships, it must be explicit about metadata, no offline delivery, and no server
  moderation.

## 7. Accessibility

- Theme/pattern/wallpaper changes must keep body text at WCAG 2.2 AA contrast.
- Never rely on pattern or wallpaper to identify a server; use name + badge + text.
- Badge sheet is a dialog with a clear title, readable issuer/fingerprint, and a close
  action; screen readers announce the badge kind and limit statement.
- Respect reduced motion and system font scale.
- 200% font scale must not clip the server name (max 10 chars) or badge legend.

## 8. Acceptance criteria

1. Coral/Teal and Graphite/Pure Black/Paper White/System all render without contrast loss.
2. Pattern presets and None are available; patterns never reduce readability.
3. Custom wallpaper can be cropped, dimmed, and blurred; it is local-only and encrypted at
   rest.
4. Theme/wallpaper changes crossfade; reduced motion is instant.
5. Tapping a gold/blue badge opens the verification sheet with issuer, `srv:` ID,
   fingerprint, date, and limitations.
6. Chat-list, Server Profile, and badge-sheet badges use the same fixed gold/blue colours
   and a slow ambient shimmer; reduced motion disables the shimmer.
7. ALL/LAN Link are absent from v1 UI; roadmap entries exist.
