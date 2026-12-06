> **Superseded by v3.** The v2 prototype was real optical glass but still read as
> an editorial masthead with large glass panels. See
> [`liquid-glass-v3.md`](liquid-glass-v3.md) for the control-first rebuild.

# Liquid Glass v0.2.1 — preview notes

This branch is a design-led Android prototype for Syna's next visual language.
It is not integrated into the production screens and is built only into the
debug variant.

The first preview (v0.2, commit `f4001a9`) was rejected: it painted rainbow
rims, bloom and coloured glass instead of refracting the real screen. This
version replaces that with an actual optical backdrop.

## Direction

- **Neutral canvas.** Pure black (`#000000`) in dark mode, pure white
  (`#FFFFFF`) in light mode. One very slow, very low-opacity neutral light and
  a fine grain keep the surface from looking flat; there is no coloured aurora.
- **One accent.** Coral is the only chromatic colour. It marks unread counts,
  the active nav index, read ticks and the send action. Everything else is
  grey.
- **Real glass, used sparingly.** The root records one `LayerBackdrop` of the
  canvas and the active screen. Floating controls are composed as siblings
  above that layer and draw the backdrop with vibrancy, blur and a rounded
  lens. Glass is limited to the bottom navigation, chat composer, search
  field, one relay status card and the privacy sheet.
- **Solid content.** Conversation rows, message bubbles, profile identity and
  settings rows are neutral solids. They never draw a backdrop.
- **Type.** Instrument Serif appears only in the Chats masthead. Instrument
  Sans carries every other title, label, body and caption.

## Dependency

```kotlin
implementation("io.github.kyant0:backdrop:2.0.2")
```

[Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass),
Apache-2.0, published on Maven Central. The app uses:

- `rememberLayerBackdrop` + `Modifier.layerBackdrop` to capture the canvas and
  screen once at the root.
- `Modifier.drawBackdrop` with `vibrancy()`, `blur(5.dp)` and
  `lens(12.dp, 28.dp, depthEffect = true, chromaticAberration = true)`.
- The library's specular `Highlight` and `Shadow`, plus a translucent
  `onDrawSurface` tint for readability.

The library is built against the Compose Multiplatform 1.13 train, whose
Android artifacts are Compose 1.13.1. Because its AAR metadata requires
compileSdk 37.2, this branch moves the Android toolchain to:

| Tool | Version |
| --- | --- |
| Android Gradle plugin | 9.4.1 (built-in Kotlin) |
| Gradle | 9.9.3 |
| Kotlin Gradle plugin | 2.4.21 |
| Compose BOM | 2026.12.00 (Compose UI 1.13.1) |
| compileSdk | 37.2 |
| targetSdk | 36 |
| minSdk | 28 |

CMP wrapper dependencies are excluded from the app graph so Compose resolves
through the AndroidX BOM instead of a second copy.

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
| `GlassTheme.kt` | Neutral black/white/grey palettes, one coral accent, Instrument fonts, restrained type scale, 22–32dp shapes, spring motion tokens, system bar appearance. |
| `AuroraBackground.kt` | Neutral canvas, one slow neutral light, fine grain. No hue, no RenderEffect. |
| `GlassSurface.kt` | The real Backdrop wrapper. Chooses full lens (API 33+), blur-only glass (API 31–32), or a static fill + rim + shadow fallback (API <31). Also neutral cards, dividers and monogram avatars. |
| `GlassButton.kt` | Press spring, haptics, neutral header buttons, theme toggle, solid coral primary action. |
| `GlassNav.kt` | Floating three-tab glass bar, spring-moving inner capsule, one coral index dot. |
| `GlassComposer.kt` | Glass message tray with a focus rim and solid coral send control. |
| `GlassSheet.kt` | In-window glass sheet using the root backdrop, scrim, spring materialisation and `BackHandler`. |
| `GlassPreviewApp.kt` | Root backdrop, tab state, hoisted search/composer/sheet state, theme, keyboard and nav layout. |
| `GlassChatsScreen.kt` | Serif masthead, neutral list, floating glass search field. |
| `GlassChatScreen.kt` | Solid header and neutral/coral-washed bubbles, typing indicator, auto-scroll. |
| `GlassProfileScreen.kt` | Neutral identity and settings, floating glass relay card, privacy sheet content. |
| `GlassPreviewData.kt` | In-memory mock conversations and preview session state. |

## Layout / motion

- One root `rememberLayerBackdrop { drawRect(canvas); drawContent() }`.
  `GlassPreviewApp` composes the content layer first, then the nav, composer,
  search, relay status and sheet above it. No descendant draws its own
  ancestor's backdrop, so there is no glass-on-glass feedback loop.
- The nav capsule glides on a spring; press feedback is draw-time scale; the
  sheet enters with a spring and slides away with the exit easing; the
  composer only brightens its optical rim on focus. No ambient bloom.
- Glass surfaces carry a low shadow and a hairline specular highlight. There
  are no platform `Modifier.shadow` cards and no offscreen blur of cards.

## API behaviour

| API | Behaviour |
| --- | --- |
| 33+ | Full optical glass: backdrop capture, vibrancy, 5dp blur, rounded lens with depth and slight chromatic dispersion, highlight and shadow. |
| 31–32 | Real backdrop with vibrancy and blur, no RuntimeShader lens. Same highlight/shadow and surface tint. |
| <31 | No RenderEffect or RuntimeShader. A translucent fill, hairline rim and painted shadow keep the controls legible without crashing. |

The root layer backdrop itself only uses Compose graphics layers; the effect
guards keep API 30 on the static path.

## Verification

- `:app:assembleDebug` builds the debug APK.
- Manually verified on a Pixel-class API 35 emulator at 1080×2400: dark/light,
  three screens, nav spring, search focus, composer focus/send/auto-reply,
  privacy sheet and large fonts.
- Launched on an API 30 emulator to check the static fallback: no lens/blur but
  the same layout, rim and shadow, with no crash.
- `:app:testDebugUnitTest` covers the preview session (send, reply, drafts,
  empty sends).
- The preview does not enable `FLAG_SECURE`, so demo screenshots are allowed.

## Known limitations

- The whole preview is mock/in-memory. It does not touch `SynaRepository`,
  encrypted state, network, notifications or production navigation.
- The lens is a real capture of the composited screen, not a per-widget image.
  It is one root layer, so a glass surface inside another glass surface would
  need `exportedBackdrop`; the current design intentionally avoids nesting.
- API 31–32 has blur but no lens shader; API <31 is a static fallback. The
  prototype does not attempt to emulate refraction with a bitmap snapshot.
- `lens` requires a rounded-rect `CornerBasedShape`; the sheet uses a top-only
  rounded shape, and the other controls use capsules or 22–28dp corners.
- The toolchain move (AGP 9.4.1, Gradle 9.9.3, Kotlin 2.4.21, compileSdk 37.2)
  is required by the library's AAR metadata. It is broader than the UI change
  and must be reviewed with the rest of the Android build before merge.
- Instrument Sans is supplied as static TTF instances generated from the
  OFL-licensed Google Fonts sources. Both font licences are in
  `android/app/src/main/assets/fonts/OFL.txt`.
- The screen title serif is intentionally limited to Chats. Profile uses the
  Instrument Sans screen-title style; chat headers and sheet headings are sans.
