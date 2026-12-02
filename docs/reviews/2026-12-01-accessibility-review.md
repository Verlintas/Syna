# Android accessibility pass (2026-12-01)

Status: semantics and touch-target work is in the tree; real-device TalkBack,
contrast, large-font, and localization checks are still open.

## What changed

Shared Compose helpers in `ui/Components.kt`:

- `headingSemantics()` marks page, sheet, and section titles for heading
  navigation.
- `politeLiveRegion()` announces changing errors, progress, and status text.
- `a11yLabel()` gives controls without visible text a stable label.
- `sheetDismissSemantics()` exposes a dismiss action for scrim/swipe sheets.

Applied across the client:

- Bottom tabs are `selectable` with `Role.Tab` and announce their selected
  state; duplicate icon labels were removed where the visible tab text already
  names the control.
- Icon-only actions have concise descriptions. Decorative avatars no longer
  repeat the adjacent display name.
- Header/back, composer attach/voice/send, remove-member, copy, and unarchive
  targets were raised to at least 48 dp without enlarging the glyphs.
- Text fields with example-only placeholders get a separate semantics label.
- Switches, checkboxes, radio rows, and server/chat options expose selection
  state and labels.
- Errors, sending/upload/join/repair states, and busy labels are polite live
  regions; destructive confirmations keep explicit labels.
- Photo viewer, QR sheet, voice recorder, archived chats, server/contact/group
  sheets, and dialogs expose dismiss actions.
- The QR canvas announces “Syna ID QR code”; the loading spinner and fatal
  error screen have labels.

The Server GUI sidebar now uses selectable tab semantics as well.

## Verification

```text
cd android && ./gradlew :app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug
BUILD SUCCESSFUL
433 JVM tests, 0 failures (current tree)
lint: 0 errors (none are accessibility rule IDs)
```

The 33 lint warnings are pre-existing dependency/version, manifest
orientation, custom trust-manager, locale, KTX, and Compose modifier warnings.

A device hierarchy dump on `emulator-5554` shows the active Chats tab's
clickable parent with `selected="true"` and a 48 dp (360×163 px at this density)
bounds, while the other tabs are unselected. This is a semantics check, not a
TalkBack run.

## Remaining gaps

- No instrumented TalkBack run. Heading traversal, selection announcements,
  live-region verbosity, and switch/field label duplication need a real device.
- Muted text on the default and paper backgrounds was raised from ~4.41:1 to
  ~4.66:1 by darkening `mutedText`; light-theme danger text is ~4.56:1. Gold
  warning/verified icons still sit around 1.7:1 on paper and need a darker
  light-theme variant or a non-color cue. Other accent/background combinations
  were not measured.
- Large-font layout was not tested. Fixed-height pills, two-line caps, and
  compact sheets may clip at maximum font scale.
- Almost all strings remain hardcoded in Kotlin; `strings.xml` only contains
  `app_name`. RTL layout was not audited.
- Some compact non-icon controls remain below 48 dp: inline “Scan QR” pills,
  `InfoPill`/`ProfilePill`, disappearing-message rows, menu rows, inline notice
  actions, and “Remove photo”.
- Several sheets rely on scrim/back/swipe plus a semantics dismiss action rather
  than a visible Close button.
- Live regions for fast-changing states (typing, multiple downloads) may be
  chatty and need tuning on device.
