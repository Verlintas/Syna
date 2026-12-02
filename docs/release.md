# Android release process

This document covers producing, signing, verifying, and publishing a Syna
Android release. Syna is distributed **via GitHub Releases, outside the Play
Store**: the primary artifact is a signed APK published by the project or a
self-hosting operator.
The AAB is produced for future store use and is not directly installable on a
device.

Release packaging is implemented in `android/app/build.gradle.kts`; the version
is defined in `android/gradle.properties`. The keystore is never part of this
repository.

> **Pre-release warning:** Syna is unaudited and uses an unaudited
> cryptography/protocol implementation. Do not describe a release as
> production-ready or audited. See [`../SECURITY.md`](../SECURITY.md).

## v1 Community vs Hardened

Syna has two release tracks. **v1 Community** is the default, free path and the
only track supported in v1. **Hardened** is optional post-v1 work.

| | v1 Community (default) | Hardened (post-v1, optional) |
| --- | --- | --- |
| Android | Self-signed APK/AAB built with a locally generated keystore; published on GitHub Releases outside the Play Store | Play Store distribution or managed signing, plus reproducible-build review |
| macOS Server GUI | Unsigned DMG, or a local source build; Gatekeeper right-click Open or quarantine removal | Apple Developer ID, hardened runtime, notarization, and stapling |
| Windows Server GUI | Unsigned MSI; SmartScreen "More info → Run anyway" | Authenticode/EV or Azure Trusted Signing |
| Linux Server GUI | Unsigned DEB with SHA-256 checksums | GPG-signed repository metadata and a hosted package repository |
| Security review | Public design/security docs and self-review; **still unaudited** | Independent external audit (see the [audit packet](audit-packet.md)) |

v1 Community does **not** require an Apple Developer ID, notarization, a Google
Play account, Authenticode, a hosted package repository, or a paid external
audit. The Android APK is still *signed* — by the operator's own local key —
because Android requires a stable signing identity for installation and
upgrades; that key is not issued or endorsed by Google. Notarization and the
external audit are post-v1/optional and are not publication gates for a
community build.

The operator checklist for this path is
[`community-release.md`](community-release.md). The technical Android signing
and verification detail below still applies.

## 1. Prerequisites

- macOS or Linux with a current JDK **17**.
- Android SDK with:
  - platform 36 (`compileSdk`/`targetSdk` 36),
  - build-tools 36 (for `apksigner` and `aapt`),
  - NDK **27.0.12077973**, or set `SYNA_NDK_PATH` to another installed NDK.
- Rust with the Android targets:

  ```sh
  rustup target add aarch64-linux-android x86_64-linux-android
  ```

- A clean checkout and enough disk space for Rust and Gradle outputs.
- Your release keystore and its credentials, stored outside the repository.
  See [Signing](#3-signing).

Set the SDK location once, for example:

```sh
# macOS example; use your SDK path on Linux.
export ANDROID_HOME="$HOME/Library/Android/sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
```

`android/local.properties` may also contain `sdk.dir=...`; it is gitignored.
Do not put signing secrets there: this build reads signing values from the
environment or Gradle properties, not from `local.properties`.

## 2. Versioning

`android/gradle.properties` is the single source of truth:

```properties
syna.versionCode=1
syna.versionName=0.1.0
```

- `syna.versionCode` is a positive integer. **Increment it for every build you
  distribute**, including rebuilds of the same version after a packaging fix.
  Android refuses to install a lower `versionCode` over an existing install.
- `syna.versionName` is the user-visible version. Use a tag such as `v0.1.0`
  that matches it.
- Both are read by `android/app/build.gradle.kts`. CI does not override them.
  A deliberate local override is possible with
  `./gradlew -Psyna.versionCode=2 -Psyna.versionName=0.1.1 ...`, but a release
  should be built from the committed values.
- Changing the application ID (`com.syna.app`) creates a different app. Existing
  users cannot upgrade to it, and their local state is not migrated.

Recommended tag/release flow:

1. Update `syna.versionName`; increment `syna.versionCode`.
2. Update release notes and regenerate native libraries if Rust changed.
3. Build and verify the APK.
4. Commit the version change and tag it (`git tag v0.1.0`).
5. Publish the APK, checksums, signatures, and notes.
6. If the build is bad, do not reuse the version code; publish a new build with
   a higher one.

## 3. Signing

### 3.1 Generate a release keystore (once, offline)

Generate the keystore on a trusted machine and keep at least two encrypted
backups offline. Losing it prevents upgrades of an installed app; leaking it
lets an attacker publish a malicious update.

```sh
mkdir -p "$HOME/.syna/keys"
keytool -genkeypair -v \
  -keystore "$HOME/.syna/keys/syna-release.jks" \
  -storetype PKCS12 \
  -alias syna-release \
  -keyalg RSA \
  -keysize 4096 \
  -validity 10000 \
  -dname "CN=Syna Release, O=Syna, C=US"
```

`keytool` prompts for the store password. With PKCS12, keytool uses the store
password for the key as well, so set `SYNA_KEYSTORE_PASSWORD` and
`SYNA_KEY_PASSWORD` to the same value. If you use a JKS keystore with a separate
key password, set both accordingly. A 27-year validity avoids an expiry surprise
for a self-hosted app, but verify the certificate date before publishing.

The repository's `.gitignore` excludes `*.jks`, `*.keystore`, `*.p12`, `secrets/`,
and `.env*`. Never force-add a keystore, a password file, or a decrypted
keystore backup.

### 3.2 Provide signing inputs

The build reads these names from the environment first, then from Gradle
properties:

| Variable | Meaning |
| --- | --- |
| `SYNA_KEYSTORE` | Absolute path, or a path relative to `android/`, to the `.jks`/`.keystore` file. |
| `SYNA_KEYSTORE_PASSWORD` | Keystore store password. |
| `SYNA_KEY_ALIAS` | Key alias, for example `syna-release`. |
| `SYNA_KEY_PASSWORD` | Key password (often the same as the store password). |

Recommended for a local release shell:

```sh
export SYNA_KEYSTORE="$HOME/.syna/keys/syna-release.jks"
export SYNA_KEYSTORE_PASSWORD='...'
export SYNA_KEY_ALIAS='syna-release'
export SYNA_KEY_PASSWORD='...'
export SYNA_REQUIRE_RELEASE_SIGNING=1
```

`SYNA_REQUIRE_RELEASE_SIGNING=1` (or `-Psyna.requireReleaseSigning=true`) makes
"unsigned" an error. It is intended for release scripts and CI.

You can also use Gradle properties, but avoid the committed
`android/gradle.properties`:

```sh
# Shell history and process listings can expose -P values; prefer the environment.
./gradlew -PSYNA_KEYSTORE="$HOME/.syna/keys/syna-release.jks" ...
```

or put the four properties in `~/.gradle/gradle.properties` (outside the
repository, mode `0600`). Values in the committed project properties file would
leak into source control.

Behaviour:

- **No signing values:** `assembleRelease` produces
  `app-release-unsigned.apk`; `bundleRelease` produces an unsigned AAB. This is
  the default for local and pull-request builds.
- **All four values:** release APK/AAB are signed with the release key. The
  debug signing key is never used for release.
- **Some but not all values:** release packaging fails before writing artifacts
  with a message listing the missing names. Debug builds are unaffected.
- **`SYNA_REQUIRE_RELEASE_SIGNING=1` with missing values:** fails clearly.
- **Keystore path missing or unreadable:** fails before packaging.

Run the check by itself:

```sh
cd android
./gradlew :app:validateReleaseSigning
```

### 3.3 CI signing secrets

`.github/workflows/android-release.yml` uses repository secrets, never checked-in
files:

| Secret | Contents |
| --- | --- |
| `SYNA_KEYSTORE_BASE64` | Base64 of the keystore file, single line. |
| `SYNA_KEYSTORE_PASSWORD` | Store password. |
| `SYNA_KEY_ALIAS` | Key alias. |
| `SYNA_KEY_PASSWORD` | Key password. |

Create the base64 value locally without printing it into logs:

```sh
# macOS
base64 -i "$HOME/.syna/keys/syna-release.jks" | tr -d '\n'
# Linux
base64 -w0 "$HOME/.syna/keys/syna-release.jks"
```

Paste the result into the `SYNA_KEYSTORE_BASE64` secret. The workflow decodes it
into `$RUNNER_TEMP`, builds, verifies, uploads only the signed APK/AAB (and the
R8 mapping), and removes the temporary keystore in an `always()` step. If the
four secrets are absent, the signed job is skipped; the unsigned job still
builds and verifies the release variant.

## 4. Native libraries

The Kotlin app loads `libsyna_ffi.so` from the UniFFI/JNA bridge. Native
libraries are generated, not committed, and must be rebuilt whenever `ffi/` or
`core/` changes.

```sh
# macOS example; use your SDK path on Linux.
export ANDROID_HOME="$HOME/Library/Android/sdk"
# Optional; defaults to $ANDROID_HOME/ndk/27.0.12077973
export SYNA_NDK_PATH="$ANDROID_HOME/ndk/27.0.12077973"

./android/scripts/build-rust.sh
```

The script cross-compiles `syna-ffi` in release mode and copies:

```text
android/app/src/main/jniLibs/arm64-v8a/libsyna_ffi.so   # physical devices
android/app/src/main/jniLibs/x86_64/libsyna_ffi.so      # emulators / x86_64
```

Both ABIs are packaged in the APK by default. Physical-device releases only need
`arm64-v8a`; do not delete the x86_64 file if emulator testing still matters.
Verify the APK contents after building:

```sh
unzip -l android/app/build/outputs/apk/release/app-release.apk \
  | grep 'lib/.*/libsyna_ffi.so'
```

If the `.so` files are absent, the app will fail at startup. Re-run the Rust
script and rebuild from a clean release output.

## 5. Build commands

All commands run from `android/` unless noted.

### 5.1 Debug, unit tests, and lint

```sh
cd android
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

Artifact: `app/build/outputs/apk/debug/app-debug.apk`.

### 5.2 Unsigned release (local or PR verification)

```sh
cd android
./gradlew :app:assembleRelease :app:bundleRelease :app:verifyReleaseConfig
```

Expected artifacts:

```text
app/build/outputs/apk/release/app-release-unsigned.apk
app/build/outputs/bundle/release/app-release.aab
```

The exact APK file name is `app-release-unsigned.apk` when no signing config is
present. Check `app/build/outputs/apk/release/output-metadata.json` if a signed
build used a different name.

### 5.3 Signed release

With the four signing variables exported (or supplied as Gradle properties):

```sh
cd android
./gradlew :app:clean :app:assembleRelease :app:bundleRelease :app:verifyReleaseConfig
```

Expected artifacts:

```text
app/build/outputs/apk/release/app-release.apk
app/build/outputs/bundle/release/app-release.aab
```

`clean` is optional but recommended for a release so stale Kotlin/R8 outputs are
not reused.

For a one-command community build, export the four signing variables and run
`./android/scripts/release-local.sh` from the repository root. The script never
creates or stores a keystore; it runs the same clean, unit-test, lint, assemble,
bundle, and `verifyReleaseConfig` tasks, verifies the APK with `apksigner` and
`aapt` when the SDK tools are present, stages the APK/AAB plus `SHA256SUMS`
under `android/app/build/outputs/community-release/`, and optionally signs the
checksum file with GPG when `SYNA_GPG_KEY` is set. It refuses to overwrite an
existing checksum file.

### 5.4 Release checks

`verifyReleaseConfig` reads the merged release manifest and fails unless all of
the following hold:

- `applicationId` is `com.syna.app`;
- `versionCode`/`versionName` match `android/gradle.properties`;
- `minSdkVersion` is 28 and `targetSdkVersion` is 36;
- `android:allowBackup="false"`;
- `android:usesCleartextTraffic="false"` (the debug manifest's plain-HTTP
  overlay is not merged into release);
- the release manifest is not `debuggable` or `testOnly`.

`assembleRelease`, `bundleRelease`, and the AGP package tasks depend on this
check, so a normal release build cannot silently drift from these values.

### 5.5 Minification and mapping files

Release builds enable R8 minification and resource shrinking. Rules live in
`android/app/proguard-rules.pro` and conservatively keep JNI/JNA/UniFFI, Compose,
kotlinx.serialization, ZXing, and `FileProvider`. R8 full mode is disabled in
`android/gradle.properties` because JNA marshals structures by reflection.

If a release-only crash appears after obfuscation, keep the mapping file for
that exact APK and use it to deobfuscate the stack trace:

```text
app/build/outputs/mapping/release/mapping.txt
app/build/outputs/mapping/release/configuration.txt
app/build/outputs/mapping/release/seeds.txt
app/build/outputs/mapping/release/usage.txt
```

Archive `mapping.txt` with the release (not necessarily publicly). If you
change rules, rebuild and test the APK on a physical device; a successful
compile does not prove reflection survived R8.

## 6. Verifying artifacts

Use the SDK tools directly. `apksigner` and `aapt` are in
`$ANDROID_HOME/build-tools/36.0.0`.

### 6.1 APK signature

```sh
APK=android/app/build/outputs/apk/release/app-release.apk
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify \
  --verbose --print-certs "$APK"
```

For a signed build, the output must say `Verifies` and list the expected
certificate SHA-256. For an unsigned build, `apksigner verify` is expected to
fail with `DOES NOT VERIFY`; that is not a release artifact.

Optionally check the AAB's JAR signature:

```sh
AAB=android/app/build/outputs/bundle/release/app-release.aab
jarsigner -verify "$AAB"
unzip -Z1 "$AAB" | grep -E '^META-INF/(MANIFEST.MF|[^/]+\.(SF|RSA|DSA|EC))$'
```

Both `jarsigner -verify` and `keytool -printcert -jarfile` can exit successfully
for an unsigned AAB, so do not use their exit status as the assertion. The
`unzip -Z1` check must list a root `META-INF/MANIFEST.MF` and a signature block
such as `META-INF/SYNA.RSA`.

### 6.2 Badging and manifest

```sh
AAPT="$ANDROID_HOME/build-tools/36.0.0/aapt"
"$AAPT" dump badging "$APK" | head -n 8
"$AAPT" dump xmltree "$APK" AndroidManifest.xml \
  | grep -E 'versionCode|versionName|minSdkVersion|targetSdkVersion|allowBackup|usesCleartextTraffic|debuggable'
```

Confirm `package: name='com.syna.app'`, the expected version, `sdkVersion:'28'`,
`targetSdkVersion:'36'`, and that cleartext/debuggable are false/absent.

### 6.3 Native libraries and contents

```sh
unzip -l "$APK" | grep -E 'lib/.*/libsyna_ffi.so|META-INF/.*\.(RSA|DSA|EC)$'
```

The release APK should contain `lib/arm64-v8a/libsyna_ffi.so` (and normally
`x86_64`), plus APK signing block output reported by `apksigner`.

### 6.4 Device smoke test

On a physical device with developer options enabled:

```sh
adb install -r "$APK"
adb shell am start -n com.syna.app/.MainActivity
```

Test onboarding, connecting to a relay, sending/receiving a message, an
attachment, a QR scan, and a notification. Record the device/Android version.
Do not use an emulator as the only release verification.

## 7. Checksums and publication

Publish the signed APK, its SHA-256, and a detached signature over the checksum
file. This lets users verify both integrity and origin independently of the
transport used to download it. **GitHub Releases is the primary distribution
channel**; see the `gh release create` commands in
[community-release.md §6](community-release.md#github-releases).

```sh
cd android/app/build/outputs/apk/release
shasum -a 256 app-release.apk > app-release.apk.sha256
gpg --armor --detach-sign app-release.apk.sha256
# or sign the APK itself:
gpg --armor --detach-sign app-release.apk
```

Publish:

- `app-release.apk` (the installable artifact),
- `app-release.apk.sha256` and `app-release.apk.sha256.asc`,
- the release notes and the version/tag,
- the mapping file to a private or release-engineering location, not necessarily
  the public download directory,
- optionally the AAB for future store use (not directly installable).

For the v1 Community path, this signed APK, `SHA256SUMS`, optional GPG
signature, and release notes are the publication set. macOS notarization and an
external audit are not publication gates. See the
[community release checklist](community-release.md).

Verification instructions for users:

```sh
shasum -a 256 -c app-release.apk.sha256
gpg --verify app-release.apk.sha256.asc app-release.apk.sha256
```

Publish the GPG key fingerprint in a separate, stable channel from the download
page. Users enabling "install unknown apps" are trusting the APK signature and
your distribution channel; there is no Play Store review layer.

## 8. Rollback

- **Bad app release:** keep the previous APK and mapping. Publish a new build
  with a **higher** `versionCode` containing the reverted code. Android will not
  install an older `versionCode` over a newer one during normal upgrades.
- **Local testing only:** `adb install -r -d` can force a downgrade on some
  builds, but do not rely on it for users and do not ask users to wipe data.
- **Lost or rotated keystore:** an APK signed with a different key cannot
  upgrade the installed app; Android reports a signature mismatch. Preserve the
  key. If it is compromised, publish a new application ID or tell users to
  uninstall (which removes app-private state, including the encrypted store;
  `allowBackup=false` means there is no restore path). Do not rotate keys
  casually.
- **Bad relay/server release:** this document covers the Android artifact. Keep
  the previous APK available while the server rollback/redeploy is handled
  separately; the client's saved server state is local and encrypted.
- **Version drift:** never reuse a published `versionCode`, even if the previous
  APK was pulled. Increment it so upgrade ordering stays unambiguous.

## 9. CI workflows

- `.github/workflows/ci.yml` runs on pushes and pull requests. Its Android job
  builds debug, unit tests, lint, the unsigned release APK/AAB, and
  `verifyReleaseConfig` with JDK 17 and Gradle caching.
- `.github/workflows/android-release.yml` runs on `v*` tags and manual dispatch.
  It builds an unsigned release and, only when all signing secrets are present,
  a signed APK/AAB. Signing material is decoded into `$RUNNER_TEMP`, used, and
  deleted. Artifacts are uploaded without secrets. A signed job requires the
  four secrets listed in [CI signing secrets](#33-ci-signing-secrets).
- `.github/workflows/server-gui-release.yml` builds the desktop DMG/MSI/DEB on
  native macOS/Windows/Linux runners, runs `verifyReleaseArtifacts`, and uploads
  the installer plus SHA-256 checksums. It does not sign or notarize the desktop
  packages.

A v1 Community release does not depend on CI signing secrets:
`android/scripts/release-local.sh` signs locally with the operator's own
keystore. The signed CI job is optional, and the unsigned CI job is enough to
validate the build.

## 10. Release checklist

- [ ] `ffi/`/`core/` unchanged since native libraries were built, or
      `./android/scripts/build-rust.sh` rerun.
- [ ] Community path confirmed: no Apple Developer ID, Play Console,
      notarization, hosted package repository, or paid audit is required;
      unsigned desktop artifacts are published with checksums.
- [ ] `syna.versionCode` incremented and `syna.versionName` updated.
- [ ] `./gradlew :app:testDebugUnitTest :app:lintDebug` passes.
- [ ] Optional: `./gradlew :app:connectedDebugAndroidTest` passes on an API 35 emulator.
- [ ] `./gradlew :app:assembleRelease :app:bundleRelease :app:verifyReleaseConfig`
      passes.
- [ ] Signed APK verifies with `apksigner` and the expected certificate.
- [ ] Manifest check shows applicationId, SDK levels, version, no cleartext,
      no debuggable, `allowBackup=false`.
- [ ] Native `.so` present for arm64-v8a.
- [ ] Physical-device smoke test passed.
- [ ] SHA-256 and detached signature produced and published.
- [ ] SBOM/dependency inventory generated and published, if supported.
- [ ] Release build metadata (JDK, NDK, Gradle, Cargo.lock hash) recorded.
- [ ] Mapping file archived with the release.
- [ ] Previous APK/mapping retained for rollback.

## 11. SBOM, provenance, and reproducible builds

These are release-engineering aids, not a substitute for the external security
audit. Publish them next to the APK when the release process supports it.

### 11.1 Dependency inventory (SBOM)

There is no committed SBOM generator dependency. A release operator can produce
an inventory from the locked inputs:

```sh
# Rust workspace (Cargo.lock is authoritative)
cargo metadata --locked --format-version 1 > syna-cargo-metadata.json

# Android dependency graph
cd android
./gradlew :app:dependencies --configuration releaseRuntimeClasspath \
  > syna-android-dependencies.txt
```

If `cargo-cyclonedx` or another CycloneDX/SPDX generator is installed, emit a
machine-readable SBOM from `Cargo.lock` and attach it to the release. Do not
hand-edit the SBOM, and do not claim a package is present unless the lockfile or
Gradle graph contains it.

### 11.2 Reproducible-build expectations

Syna does not currently claim bit-for-bit reproducible Android APKs. The
following reduce drift and make a rebuild comparable:

- build from a clean checkout at the release tag, not a dirty working tree;
- use the locked Rust toolchain (`rust-toolchain.toml`) and the pinned JDK 17;
- run `./android/scripts/build-rust.sh` from the same NDK version;
- use `--no-build-cache --rerun-tasks` for the release build;
- record `syna.versionCode`, `syna.versionName`, NDK version, JDK vendor/version,
  Gradle wrapper version, and the `Cargo.lock` hash;
- archive the R8 mapping file with the release.

Compare a rebuild by installing both APKs and checking `apksigner verify
--print-certs`, the manifest from `aapt dump badging`, and a functional smoke
test. Equal SHA-256 is a bonus, not a guarantee; timestamps and packaging tools
can differ.

### 11.3 Publication manifest

At minimum publish:

- `app-release.apk` and its SHA-256;
- a detached signature over the checksum file (see §7);
- the version/tag, supported Android SDK range, and release notes;
- the SBOM or dependency inventory, if generated;
- the previous release and mapping for rollback.

A signed update **manifest** is not consumed by an in-app updater in v1. If one
is published for self-hosters, it should include the application ID,
`versionCode`, `versionName`, artifact SHA-256, signing-certificate SHA-256, and
a detached signature; verify it independently of the download transport.
