# Syna launcher icons

These are the supplied Syna icon variants. The master artwork lives in
`/icons/` and is kept untouched; the Android resources below are generated from
it. `Black · Melting` is the default icon.

## Source artwork and generated resources

| Label | Storage id | Source artwork | Adaptive icon | Foreground | Legacy icons |
| --- | --- | --- | --- | --- | --- |
| Black · Blend | `black_blend` | `icons/Black- blend.png` | `mipmap-anydpi-v26/ic_launcher_black_blend.xml` | `drawable-nodpi/ic_launcher_black_blend_foreground.png` | `mipmap-*/ic_launcher_black_blend.png` |
| Black · Melting | `black_melting` | `icons/Black-Melting.png` | `mipmap-anydpi-v26/ic_launcher_black_melting.xml` | `drawable-nodpi/ic_launcher_black_melting_foreground.png` | `mipmap-*/ic_launcher_black_melting.png` |
| White · Blend | `white_blend` | `icons/White-blend.png` | `mipmap-anydpi-v26/ic_launcher_white_blend.xml` | `drawable-nodpi/ic_launcher_white_blend_foreground.png` | `mipmap-*/ic_launcher_white_blend.png` |
| White · Wave | `white_wave` | `icons/White-Wave.png` | `mipmap-anydpi-v26/ic_launcher_white_wave.xml` | `drawable-nodpi/ic_launcher_white_wave_foreground.png` | `mipmap-*/ic_launcher_white_wave.png` |
| Special · Gold | `special_gold` | `icons/Special-Gold.png` | `mipmap-anydpi-v26/ic_launcher_special_gold.xml` | `drawable-nodpi/ic_launcher_special_gold_foreground.png` | `mipmap-*/ic_launcher_special_gold.png` |
| Special · Trans | `special_trans` | `icons/Special-Trans.png` | `mipmap-anydpi-v26/ic_launcher_special_trans.xml` | `drawable-nodpi/ic_launcher_special_trans_foreground.png` | `mipmap-*/ic_launcher_special_trans.png` |

`mipmap-*` above means `mdpi` (48 px), `hdpi` (72 px), `xhdpi` (96 px),
`xxhdpi` (144 px), and `xxxhdpi` (192 px).

Each adaptive foreground is a transparent **432 x 432 px** PNG, laid out for the
108dp adaptive canvas (4x density). The safe zone is the central circle
**264 px in diameter** (66dp at 4x). Background colours are declared in
`res/values/icon_colors.xml` as `syna_icon_<storage id>_background`.

No monochrome layers were generated, so Android 13+ themed icons use the normal
adaptive icon rather than a system-tinted silhouette. See the optional step
below if a monochrome layer is supplied later.

## Launcher aliases

| Label | Component | Manifest default |
| --- | --- | --- |
| Black · Blend | `com.syna.app.LauncherBlackBlend` | disabled |
| Black · Melting | `com.syna.app.LauncherBlackMelting` | **enabled** |
| White · Blend | `com.syna.app.LauncherWhiteBlend` | disabled |
| White · Wave | `com.syna.app.LauncherWhiteWave` | disabled |
| Special · Gold | `com.syna.app.LauncherSpecialGold` | disabled |
| Special · Trans | `com.syna.app.LauncherSpecialTrans` | disabled |

All aliases target `com.syna.app.MainActivity`, which has no `MAIN`/`LAUNCHER`
filter so exactly one launcher entry is visible. Each alias declares
`android:icon` as `@mipmap/ic_launcher_<storage id>`; the adaptive layer supplies
the round mask on launchers that use one. `AppIconManager` enables the requested
alias first, then disables the other five with
`PackageManager.DONT_KILL_APP`. The selection is kept in app-private
SharedPreferences; there is no runtime-generated icon or gallery picker.

## Default / fallback icon

`res/mipmap-anydpi-v26/ic_launcher.xml` mirrors the Black · Melting adaptive
icon. It is used for app info, static shortcut icons, and as the app-level
fallback. Keep it in sync if the default variant changes.

## Updating or replacing artwork

The source images in `/icons/` are the inputs, not Android resources. To ship
new artwork:

1. Replace the six source images in `/icons/`, or regenerate the Android files
   from them. Keep the source filenames listed above.
2. For each variant, replace these matching resources without renaming them:
   - `res/drawable-nodpi/ic_launcher_<id>_foreground.png`: 432 x 432 px,
     transparent, safe-zone art inside the central 264 px circle.
   - `res/mipmap-mdpi/ic_launcher_<id>.png` at 48 px
   - `res/mipmap-hdpi/ic_launcher_<id>.png` at 72 px
   - `res/mipmap-xhdpi/ic_launcher_<id>.png` at 96 px
   - `res/mipmap-xxhdpi/ic_launcher_<id>.png` at 144 px
   - `res/mipmap-xxxhdpi/ic_launcher_<id>.png` at 192 px
   - `res/mipmap-anydpi-v26/ic_launcher_<id>.xml`: background + foreground
   - `res/values/icon_colors.xml`: the matching
     `syna_icon_<id>_background` value if the background changes.
3. If the default variant changes, set `android:enabled="true"` on that alias
   and `"false"` on all others, update `AppIconChoice.DEFAULT`, and update
   `res/mipmap-anydpi-v26/ic_launcher.xml` to mirror it.

No Kotlin or manifest changes are needed if resource names and alias names stay
the same. Renaming a storage id or alias breaks the persisted selection and
should be avoided.

### Optional monochrome layer

If monochrome artwork is supplied, add either a `108dp` vector or a
**432 x 432 px** transparent, single-colour PNG named
`res/drawable-nodpi/ic_launcher_<id>_monochrome.png`, then add inside that
variant's adaptive icon XML:

```xml
<monochrome android:drawable="@drawable/ic_launcher_<id>_monochrome" />
```

Android uses only the alpha silhouette and applies the system tint.

## Verification

```sh
cd android
./gradlew :app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug
./gradlew :app:assembleDebug
# Merged manifest: six activity-alias entries, exactly one enabled
# (LauncherBlackMelting).
$ANDROID_HOME/build-tools/<version>/aapt2 dump xmltree \
  app/build/outputs/apk/debug/app-debug.apk --file AndroidManifest.xml
```

## Limitations

- Launchers may cache the old icon for a moment; some need a restart. The icon
  may briefly move or reorder after a switch.
- `DONT_KILL_APP` keeps the process and open chats alive, but the launcher's
  component/icon cache is outside the app's control.
- Only the six built-in variants are offered. User gallery images and runtime
  icon generation are intentionally not supported.
- No monochrome layers are included yet, so themed icons are not tinted.
