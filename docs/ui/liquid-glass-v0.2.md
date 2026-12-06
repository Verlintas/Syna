# Liquid Glass v0.2 — preview notes

This branch is a design-led Android prototype for Syna's next visual language.
It is not integrated into the production screens and is built only into the
debug variant.

## Direction

- Neutral canvas: pure black (`#000000`) in dark mode, pure white (`#FFFFFF`) in
  light mode.
- A slow, low-opacity ambient light field drifts above the canvas. It is drawn
  with three radial gradients plus a cached grain bitmap; there is no
  full-screen translucent page and no per-frame blur.
- Colour lives inside the glass: coral, peach, mint, cyan, violet and rose,
  expressed through tinted fills, a sweep-gradient chromatic rim, a white
  specular cap and a soft coloured halo.
- Type is Instrument Serif for display and Instrument Sans for everything else.
  Corners are 24–32dp; motion is spring-led.

## Entry point

Debug application id: `com.syna.app.glass` (side-by-side with release
`com.syna.app`). Debug app name: **Syna Glass Preview**.

The debug launcher opens `GlassPreviewActivity`. It can also be launched
explicitly:

```sh
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.syna.app.glass/com.syna.app.debug.GlassPreviewActivity
```

The debug overlay removes the six production launcher aliases so the `.glass`
variant has exactly one launcher entry, the preview. `MainActivity` and the
production code are otherwise still present in the debug APK for normal
development, and release identity is unchanged.

## Components

All under `android/app/src/main/java/com/syna/app/ui/glass/`.

| File | Responsibility |
| --- | --- |
| `GlassTheme.kt` | Pure black/white/grey palettes, full-colour spectrum, Instrument fonts, type scale, 24–32dp shapes, spring motion tokens, display-size accessibility cap, system bar appearance. |
| `AuroraBackground.kt` | Slow ambient field at ~30fps, tiled grain, vignette; freezes under reduced motion; no blurs. |
| `GlassSurface.kt` | Neutral glass chrome: translucent fill, spectrum wash, chromatic sweep rim, specular cap, caustic detail, soft halo, optional API 31+ refraction bloom; `GlassCard`, `LuminousGlassSurface`, `GlassDivider`, `GlassAvatar`. |
| `GlassButton.kt` | Shared press spring (draw-time scale, no offscreen layer), illumination, haptics, `GlassIconButton`, primary/secondary `GlassButton`, theme toggle. |
| `GlassNav.kt` | Floating three-item glass nav with a movable tinted lens and hidden labels at large font sizes. |
| `GlassComposer.kt` | Attach / text / mic glass tray and luminous send lens, four-line growth. |
| `GlassSheet.kt` | Bottom-anchored modal glass sheet with scrim and entrance motion. |
| `GlassPreviewApp.kt` | Dark-first root, three-tab navigation, theme state, keyboard handling, screen transitions. |
| `GlassChatsScreen.kt` | Serif Chats masthead, search reveal/filter, five conversation rows, unread/pinned/muted states. |
| `GlassChatScreen.kt` | Glass contact header, incoming neutral glass / outgoing luminous warm bubbles, voice note, timestamps, receipts, typing indicator, composer, auto reply for the demo. |
| `GlassProfileScreen.kt` | Large identity hero, Syna ID chip, relay/server card, grouped settings, privacy & security sheet. |
| `GlassPreviewData.kt` | Mock conversations, threads and the preview-only session state. |

## Accessibility / performance choices

- Body text honours 100%–200% system font scale. Display type is capped at 1.4x
  so single-word headings stay on one line while content remains fully scalable.
- Nav labels are replaced by accessible content descriptions at large font
  sizes; icon targets stay 44dp or larger.
- Security copy uses body/secondary ink with comfortable contrast on glass.
  Outgoing bubbles use a light warm fill with deep ink, not white on pastel.
- Message entry uses draw-time vertical placement, not a LazyColumn item layer;
  press scale uses draw-time scaling, not offscreen `graphicsLayer` compositing.
  This avoids observed translucent-layer paint artefacts on API 35 emulators.
- Only the nav lens moves continuously. Ambient drawing is ~30fps; typing dots
  are a single Canvas. At most two surfaces opt into the API 31+ refraction
  bloom on a screen.
- Conversation previews wrap to two lines (three at large font) rather than
  using a single ellipsized line; this also avoids an observed text-overflow
  paint glitch with the Instrument Sans build on the API 35 emulator.

## Known limitations / migration notes

- The whole preview is mock/in-memory. It does not touch `SynaRepository`,
  encrypted state, network, notifications or the production navigation graph.
- The API 31+ “backdrop” effect is a cached synthetic refraction bloom on the
  glass surface, not a true snapshot/blur of the live composable behind it.
  Below API 31 the surface falls back to the neutral fill, rim, specular and
  halo. A true captured backdrop would need a shared graphics layer or a
  `RenderNode` capture pass and should be benchmarked on target hardware.
- Platform elevation shadows (`Modifier.shadow`) were deliberately not used:
  in the API 35 emulator they produced dark rectangles inside translucent
  surfaces. The custom halo is a draw-only substitute.
- Production screens still use the existing `SynaTheme` components. Migrating
  chat, settings and onboarding would require mapping production state and
  semantics onto these preview components one screen at a time.
- Haptics respect the device's haptic settings and may be disabled in the
  emulator.
- Instrument Sans is supplied as static TTF instances generated from the
  OFL-licensed Google Fonts sources. Both font licences are in
  `android/app/src/main/assets/fonts/OFL.txt`.

## Verification

- `:app:assembleDebug` builds the debug APK.
- Manually verified on a Pixel-class API 35 emulator at 1080×2400:
  dark/light toggle, three screens, nav lens movement, search/filter, send and
  auto-reply flow, privacy sheet, and 200% font scale.
- Launched on an API 30 emulator to check the no-blur fallback: the preview
  renders without the API 31+ refraction bloom and without crashes.
- `:app:lintDebug` and `:app:testDebugUnitTest` pass; the preview session has
  unit coverage for send, reply, drafts and empty-send handling.
- The preview does not enable `FLAG_SECURE`, so demo screenshots are allowed.
