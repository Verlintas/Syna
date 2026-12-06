# Syna v6 — pure background, flowing rainbow theme

Status: **approved, implementing on Android**. Branch `ui/glass-v0.2`; `main` stays on v0.1.3.
Date: 2026-12-07
Reference study: `/tmp/liquid-glass` (React/WebGL Liquid Glass reference) and the v6 boards
in `/Users/apple/Downloads/Syna-v6-*.png`.

## The correction

- **The background is pure.** Ion and Ember nebulas looked like wallpapers; they are now
  **custom appearance options only**, never the default.
- **The rainbow is the theme colour, not the background.** The default dark theme is
  **Deep Grey + Flowing Rainbow**; the default light theme is **Pure Paper + Flowing
  Rainbow**. The rainbow lives on the interactive controls and flows across them.
- Glass remains a **control material**: buttons, the nav lens, the composer's attach/send,
  the appearance chips, the copy control. Panels, cards, rows, bubbles and sheets are solid.

## Appearance system

Backgrounds:
- **Deep Grey** `#151518` (default dark)
- **Pure Black** `#050506`
- **Pure Paper** `#F4F4F5` (default light)
- **Nebula Ion / Nebula Ember** — custom only

Theme colours:
- **Flowing Rainbow** (default): full-spectrum cyan → violet → magenta → coral → amber →
  mint, animated across the control surface.
- **Ember**: coral → amber.
- **Aurora**: cyan → violet → magenta.
- **Mono**: neutral light/dark gradient.

The Appearance sheet lives in Profile. It has:
1. Background: Pure Black / Deep Grey / Pure Paper (3 compact swatches).
2. Custom: Nebula Ion / Nebula Ember (2 swatches, clearly separate).
3. Theme color: Rainbow / Ember / Aurora / Mono chips.

Changing a background updates the whole app live; Done closes. The nebulas are not part of
the default path.

## Tokens

- Cal Sans: screen titles 32 sp, tracking −0.025 em; profile name 23 sp. One weight.
- Geist: UI/body. 15.5 sp row title, 15 sp body, 13 sp preview, 12 sp values, 11 sp meta.
- Geist Mono: Syna ID only.
- Deep Grey: canvas `#151518`, surface `#1B1C20`, raised `#23242A`.
- Pure Black: canvas `#050506`, surface `#121316`.
- Pure Paper: canvas `#F4F4F5`, surface `#FFFFFF`.
- Text: dark `#F5F5F7` / 68% / 46%; light `#0B0B0C` / 66% / 48%.
- Bubbles: dark outgoing ivory `#F1EDE4` + ink; incoming `#17181B` + white. Paper reverses.
- Coral `#FF6B5F` stays the secondary accent for read ticks, pins, focus. The rainbow is the
  main theme fill.
- Online ring mint `#7DF9D2` → cyan `#4DE1FF` (paper: `#17B394` → `#0B96BF`), 1.4–1.5 dp
  sweep, 4–6 dp glow, 3.6 s breathe. No red dot.
- 4/8 dp rhythm; 20 dp gutters; 76 dp chat rows; 48 dp avatars; 56 dp settings rows;
  20 dp bubbles with a 7 dp tail; 28 dp sheets.

## Screens

- **Chats:** header `Chats` + glass search + rainbow compose; flat list; unread count pill
  in a pastel rainbow; no dividers, no glass rows.
- **Chat:** solid bubbles; glass header controls; rainbow send orb; neutral composer tray;
  typing wave; coral read ticks; no encryption footer decoration.
- **Profile:** open identity block; solid Account/Security cards; Appearance row opens the
  sheet; rainbow copy control; settings glass. No theme toggle.
- **Contacts:** clean list, glass add, plain search; third nav destination.
- **Search:** the glass field + layer droplets remain a control-level demo.

## Motion

- Rainbow theme fill: slow gradient offset animation (~7 s). Frozen under reduced motion.
- Press: 0–80 ms compression, lens/specular increase, haptic.
- Release: 250–400 ms spring, rim glint, release tick.
- Nav lens travels; composer focus expands; send orb pulses; bubble enters on a spring;
  online halo breathes. No other decorative motion.

## Anti-slop

No eyebrows, tracked caps, coloured heading words, decorative dots, middle-dot meta,
card-in-card, emoji icons, glass cards/rows/bubbles/sheets, or a rainbow background as the
default. One system: one button style, one radius scale, one type hierarchy.

## Android

- Backdrop 2.0.2: API 33+ real lens; 31–32 blur; <31 translucent fallback.
- Pure appearances render no field. Nebula appearances are the only `AuroraField` use.
- Flowing rainbow is a Compose `Brush` with animated offsets, passed as the glass surface
  fill; the lens/rim/specular/shadow are unchanged.
- 48 dp hit targets, 200% font, reduced motion, TalkBack; haptics on press/release.
- Keep mock data and the preview package `com.syna.app.glass`. Do not merge the prototype
  or the Backdrop toolchain jump until the v0.2 migration review.

Implementation brief: `docs/ui/android-v6-implementation.md`.
