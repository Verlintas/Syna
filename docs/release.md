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
>
> **v0.1.6 is the current Community build.** It adds the single relay data root,
> hardware-aware SQLite read-pool sizing, safe migration of existing server
> data, the restored Interface scale, and the client motion/light pass. The
> v0.1.5, v0.1.4 and v0.1.3 provenance records remain valid for those releases.
>
> **v0.1.2 is superseded for UI use.** It has bottom-navigation and Archived
> chats layout regressions; v0.1.3 fixes them. The v0.1.2 provenance record
> remains valid for that release.
>
> **v0.1.1 is withdrawn for security-sensitive use.** Its published binaries
> were rebuilt from post-tag commits and do not correspond to the tag. See
> [the v0.1.1 advisory](release-notes/v0.1.1.md).

## Release provenance rule

A release tag is `v<versionName>`, and every release artifact must be built from
the commit that tag peels to. CI enforces all of the following before signing or
packaging:

- the workflow ref is `refs/tags/v<clientVersion>` or
  `refs/tags/server-v<serverVersion>`; branch dispatch fails;
- `HEAD` equals `git rev-parse <tag>^{commit}`;
- the matching version source (`android/gradle.properties` for client tags,
  `server/version.properties` for server tags) equals `<version>`;
- the tag is annotated and the release notes file exists;
- the attached artifact run has `head_sha` equal to the tag commit.

Use the guard locally:

```sh
./scripts/verify-release-tag.sh v0.1.3 \
  --require-head --require-version --require-clean --require-notes
```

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
  - NDK **27.0.12077973** (the pinned release NDK; another NDK fails unless
    `SYNA_ALLOW_NDK_MISMATCH=1` is set for a non-release experiment).
- Rust **1.91.0** with the Android targets:

  ```sh
  rustup toolchain install 1.91.0 --profile minimal
  rustup target add --toolchain 1.91.0 \
    aarch64-linux-android x86_64-linux-android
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

There are two independent version sources:

```properties
# android/gradle.properties — Android client
syna.versionCode=9
syna.versionName=0.1.7

# server/version.properties — Rust relay and desktop console
syna.server.versionCode=8
syna.server.versionName=0.1.6
```

- The client release tag is `v<clientVersion>` (for example `v0.1.7`).
- The server release tag is `server-v<serverVersion>` (for example
  `server-v0.1.6`). A client tag never rebuilds the relay packages.
- Compatibility is decided by the wire protocol version, not by matching
  release numbers. The generated [compatibility page](compatibility.html)
  (source: `compatibility.toml`) is the canonical client/relay matrix.
- `syna.versionCode` and `syna.server.versionCode` are positive integers.
  **Increment the relevant one for every distributed build**, including
  rebuilds of the same version after a packaging fix. Android refuses to
  install a lower `versionCode` over an existing install.
- The Server GUI reads `server/version.properties`; a hardcoded version is a
  policy error. CI enforces tag/version equality for both tags.
- A deliberate local override is possible with
  `./gradlew -Psyna.versionCode=10 -Psyna.versionName=0.1.8 ...`, but a release
  must be built from the committed values.
- Changing the application ID (`com.syna.app`) creates a different app. Existing
  users cannot upgrade to it, and their local state is not migrated.

Recommended client release flow:

1. Update `syna.versionName`; increment `syna.versionCode`.
2. Update release notes (`docs/release-notes/v<version>.md`) and regenerate native
   libraries if Rust changed.
3. Build and verify the APK.
4. Commit the version change. Create an annotated tag and sign it:
   `git tag -a v0.1.7 -m 'Syna v0.1.7 Community'` (prefer `-s`).
5. Workflow-dispatch the Android release workflow **from the tag ref**, review
   the draft, and publish only after the release gate is cleared. Leave the
   desktop run ID empty for a client-only release, or supply the last server
   run ID to attach the existing server assets.
6. If the build is bad, do not reuse the version code; publish a new build with
   a higher one.

Server releases follow the same steps with `server/version.properties`,
`docs/release-notes/server-v<version>.md`, and a `server-v<version>` tag.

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

`.github/workflows/android-release.yml` uses a protected GitHub environment
named `release`, never checked-in files:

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

**Repository settings that only the owner can change:**

1. **Settings → Environments → `release`**.
2. Add at least one **required reviewer**; enable **prevent self-review** when
   more than one maintainer is available.
3. Under **Deployment branches and tags**, choose **Selected branches and tags**
   and add the tag rule `v*`. Add no branch rules. This is the tag-only
   deployment policy.
4. Move the four `SYNA_*` values into **Environment secrets** for `release`, then
   delete any repository-level copies. A branch workflow must not be able to read
   the signing key.
5. Protect tags: **Settings → Rules → Rulesets** (or tag protection rules) so
   only release managers can create, update, or delete `v*` tags.
6. **Settings → Code security → Private vulnerability reporting → Enable**.

The signing job fails if any of the four environment secrets is missing. The
keystore is decoded into `$RUNNER_TEMP`, used, and deleted in an `always()` step.
The signed job also re-verifies the tag and the APK certificate; it does not
publish directly.

#### Expected APK certificate

The public SHA-256 fingerprint of the release signing certificate is committed
at [`scripts/android-release-signing-cert.sha256`](../scripts/android-release-signing-cert.sha256):

```text
00:B5:07:0B:1E:11:42:17:B5:5F:A7:B0:5F:FA:EC:2A:3D:E5:5E:63:72:A3:98:04:6C:70:21:CE:23:3F:71:DA
```

This is public verification material, not a secret. The release workflow and
`android/scripts/release-local.sh` run `apksigner --print-certs` and fail if the
certificate differs. Do not "fix" a mismatch by editing this file unless you are
performing the rotation procedure below.

### 3.4 Signing-key rotation

Android treats the signing key as the app identity. A new key cannot upgrade an
installed app; Android reports a signature mismatch. Rotate only for a planned
change or a suspected compromise.

**Planned rotation (new app identity):**

1. Generate the new keystore offline with the command in §3.1; keep two encrypted
   backups and never commit it.
2. Change the application ID (for example `com.syna.app2`) and bump
   `versionCode`; update the app label/migration copy.
3. Update `scripts/android-release-signing-cert.sha256` with the new public
   fingerprint in a dedicated reviewed commit.
4. Replace the four `release` environment secrets; remove the old values.
5. Publish an advisory that the new application ID is a new install and that the
   old app will not upgrade. Keep the old release and checksums online for
   rollback.
6. Run the normal tag/version guard. The workflow will reject the APK until the
   committed fingerprint matches.

**Compromise response:**

1. Disable the `release` environment or remove its secrets immediately; revoke
   GitHub access for anyone who could approve deployments.
2. Treat every artifact signed with the old key as suspect. Pull or mark the
   affected releases withdrawn and publish an advisory.
3. Do not publish a same-app-ID update signed with a new key: Android will reject
   it, and an attacker with the old key could still sign an accepted update.
4. Move users to a new application ID or instruct them to uninstall the old app
   (which deletes app-private state; `allowBackup=false` has no restore path).
5. Update the expected certificate file and release notes only after the new key
   and app identity are ready.

**Routine password change:** re-export the same key with a new store password,
update only the password environment secrets, and keep the certificate
fingerprint unchanged. Verify with `apksigner --print-certs` before publishing.

## 4. Native libraries

The Kotlin app loads `libsyna_ffi.so` from the UniFFI/JNA bridge. Native
libraries are generated, not committed, and must be rebuilt whenever `ffi/` or
`core/` changes.

The release inputs are pinned:

- Rust `1.91.0` from [`rust-toolchain.toml`](../rust-toolchain.toml);
- Android NDK `27.0.12077973`;
- Gradle `8.14.3` with `distributionSha256Sum` in the wrapper properties;
- Cargo build with `--locked` against the committed `Cargo.lock`.

```sh
# macOS example; use your SDK path on Linux.
export ANDROID_HOME="$HOME/Library/Android/sdk"
# Optional; defaults to $ANDROID_HOME/ndk/27.0.12077973
export SYNA_NDK_PATH="$ANDROID_HOME/ndk/27.0.12077973"

./android/scripts/build-rust.sh
```

The script fails if the NDK revision is not the pinned one; a non-release
experiment can set `SYNA_ALLOW_NDK_MISMATCH=1`, but such a build must not be
published. It cross-compiles `syna-ffi` in release mode with `cargo build
--locked` and copies:

```text
android/app/src/main/jniLibs/arm64-v8a/libsyna_ffi.so   # physical devices
android/app/src/main/jniLibs/x86_64/libsyna_ffi.so      # emulators / x86_64
```

Both ABIs are packaged in the APK by default. `verifyReleaseConfig` fails
release packaging when either library is missing or empty, and
`release-local.sh` inspects the final APK for both entries. Verify manually:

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
creates or stores a keystore. It:

- rebuilds the Rust Android libraries when either `.so` is missing or older than
  `core/src`, `ffi/src`, `Cargo.toml`, or `Cargo.lock`; a build that remains
  stale fails;
- requires `apksigner`, `aapt`, `unzip`, and an Android SDK;
- runs the same clean, unit-test, lint, assemble, bundle, and
  `verifyReleaseConfig` tasks with the Gradle build cache disabled;
- verifies the APK version, both native ABIs, and the committed signing
  certificate fingerprint;
- stages the APK/AAB, `build-info.json`, `native-libs-sha256.txt`, certificate
  evidence, and `SHA256SUMS` under
  `android/app/build/outputs/community-release/`;
- optionally signs the checksum file with GPG when `SYNA_GPG_KEY` is set.

It refuses to overwrite an existing checksum file. A tag-aware build can set
`SYNA_RELEASE_TAG=v0.1.3`; the script then requires `HEAD` to equal the tag
commit and `syna.versionName` to equal `0.1.3`.

### 5.4 Release checks

`verifyReleaseConfig` reads the merged release manifest and fails unless all of
the following hold:

- `applicationId` is `com.syna.app`;
- `versionCode`/`versionName` match `android/gradle.properties`;
- `minSdkVersion` is 28 and `targetSdkVersion` is 36;
- `android:allowBackup="false"`;
- `android:usesCleartextTraffic="false"` (the debug manifest's plain-HTTP
  overlay is not merged into release);
- the release manifest is not `debuggable` or `testOnly`;
- both `src/main/jniLibs/arm64-v8a/libsyna_ffi.so` and
  `src/main/jniLibs/x86_64/libsyna_ffi.so` exist and are non-empty
  (`verifyReleaseNativeLibraries`).

`assembleRelease`, `bundleRelease`, and the AGP package tasks depend on this
check, so a normal release build cannot silently drift from these values or
package an APK without the native libraries.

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

Archive `mapping.txt` with the release in a **private** release-engineering
location for crash deobfuscation. Never upload it as a public Actions artifact or
a public GitHub Release asset: R8 mapping files disclose class, method, and field
names and make reverse engineering easier. The release workflows no longer upload
it. If you change rules, rebuild and test the APK on a physical device; a
successful compile does not prove reflection survived R8.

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

Use the checked-in helper to compare the certificate, version, and native ABIs in
one step:

```sh
./scripts/verify-apk-release.sh \
  android/app/build/outputs/apk/release/app-release.apk 0.1.3 5
```

The expected fingerprint is public verification material in
`scripts/android-release-signing-cert.sha256`; the private key is never in this
repository.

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

The release APK must contain `lib/arm64-v8a/libsyna_ffi.so` and
`lib/x86_64/libsyna_ffi.so`, plus APK signing block output reported by
`apksigner`. `release-local.sh` and `check-apk-contents.sh` fail when either
entry is missing or when the APK contains a forbidden database, keystore, key,
token, `.env`, or R8 mapping file.

### 6.4 Device smoke test

On a physical device with developer options enabled:

```sh
adb install -r "$APK"
adb shell am start -n com.syna.app/.MainActivity
```

Test onboarding, connecting to a relay, sending/receiving a message, an
attachment, a QR scan, and a notification. Record the device/Android version.
Do not use an emulator as the only release verification.

## 7. Checksums, signatures, and publication

Publish the signed APK, a combined SHA-256 checksum file, and a signature over
that checksum file. This lets users verify both integrity and origin
independently of the transport used to download it. **GitHub Releases is the
primary distribution channel**; see the `gh release create` commands in
[community-release.md §6](community-release.md#github-releases).

Checklist:

- `syna-community-<version>.apk` (the installable artifact),
- `syna-community-<version>.aab` (optional),
- `SHA256SUMS` covering every published file by basename,
- `SHA256SUMS.sigstore.json` from CI keyless signing (preferred), or
  `SHA256SUMS.asc` from an offline GPG key,
- `build-info-*.json` with toolchain versions, action commit pins, and the
  `Cargo.lock` SHA-256,
- release notes and the version/tag,
- the R8 mapping file to a **private** release-engineering location, never the
  public download directory,
- the previous release and mapping for rollback.

**Integrity vs origin.** `sha256sum -c SHA256SUMS` proves that the files match
the checksum file. It does not prove who produced the checksum file: an attacker
who can replace the download can usually replace the checksum too. The Sigstore
bundle binds the checksum file to the GitHub Actions workflow identity and tag;
a GPG signature binds it to the key whose fingerprint you published on a separate
stable channel. Verify one of those before trusting a build.

CI release verification (preferred):

```sh
cosign verify-blob \
  --bundle SHA256SUMS.sigstore.json \
  --certificate-identity \
    "https://github.com/Verlintas/Syna/.github/workflows/attach-release-assets.yml@refs/tags/v0.1.3" \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com \
  SHA256SUMS
```

Local GPG release verification:

```sh
shasum -a 256 -c SHA256SUMS
gpg --verify SHA256SUMS.asc SHA256SUMS
```

Publish the GPG key fingerprint in a separate, stable channel from the download
page. Users enabling "install unknown apps" are trusting the APK signature and
your distribution channel; there is no Play Store review layer.

**Immutable releases.** Enable **Settings → General → Releases → Enable release
immutability** (GitHub feature) so published assets and tags cannot be replaced.
This is a repository setting only the owner can change. The attach workflow is
defensive even when the setting is off: it only creates drafts, never uses
`--clobber`, and refuses to touch a published release.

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

- `.github/workflows/ci.yml` runs on pushes and pull requests. It installs the
  exact Rust toolchain and NDK, uses `cargo --locked`, builds debug, unit tests,
  lint, the unsigned release APK/AAB, and `verifyReleaseConfig`, and runs the
  release metadata/site-policy checks. It does not have signing secrets.
- `.github/workflows/android-release.yml` runs only from a `v*` tag (push or
  workflow dispatch with that tag selected). It verifies the tag commit and
  version, builds an unsigned check, then builds and verifies a signed APK/AAB in
  a job behind the protected `release` environment. Signing secrets are
  environment secrets; the keystore is decoded into `$RUNNER_TEMP`, used, and
  deleted. The job uploads APK/AAB, `build-info.json`, native-library hashes,
  certificate evidence, and checksums. It never uploads the R8 mapping.
- `.github/workflows/server-gui-release.yml` runs only from a `v*` tag. It runs
  `cargo test --locked` and Gradle tests before packaging, builds the relay with
  `cargo build --release --locked`, opens the final DMG/MSI/DEB, scans the
  payload, and uploads per-platform checksums and build info.
- `.github/workflows/attach-release-assets.yml` is a tag-only dispatch that
  takes the two successful run IDs, verifies their `head_sha` equals the tag
  commit and their workflow path/name is expected, downloads the artifacts,
  re-verifies checksums/APK/build info, stages tag-derived names, signs the
  combined `SHA256SUMS` with Sigstore, and attaches to a **draft** only. It
  refuses to modify a published release and never clobbers an existing asset.
- Actions are pinned to full commit SHAs in `.github/workflows/`;
  `scripts/check-release-workflows.sh` fails CI on a floating action tag,
  `--clobber`, a public mapping upload, or a missing wrapper checksum.

A v1 Community release does not depend on CI signing secrets for a local build:
`android/scripts/release-local.sh` signs locally with the operator's own
keystore. The CI workflow is the release path that produces Sigstore provenance.

## 10. Release checklist

- [ ] `ffi/`/`core/` unchanged since native libraries were built, or
      `./android/scripts/build-rust.sh` rerun with the pinned NDK.
- [ ] Community path confirmed: no Apple Developer ID, Play Console,
      notarization, hosted package repository, or paid audit is required;
      unsigned desktop artifacts are published with checksums.
- [ ] `syna.versionCode` incremented and `syna.versionName` updated.
- [ ] `docs/release-notes/v<version>.md` exists and matches the tag.
- [ ] `./scripts/verify-release-tag.sh v<version> --require-head --require-version --require-clean --require-notes`
      passes.
- [ ] `./gradlew :app:testDebugUnitTest :app:lintDebug` passes.
- [ ] Optional: `./gradlew :app:connectedDebugAndroidTest` passes on an API 35 emulator.
- [ ] `./gradlew :app:assembleRelease :app:bundleRelease :app:verifyReleaseConfig`
      passes.
- [ ] Signed APK verifies with `apksigner` and the expected certificate
      (`./scripts/verify-apk-release.sh ...`).
- [ ] Manifest check shows applicationId, SDK levels, version, no cleartext,
      no debuggable, `allowBackup=false`.
- [ ] Native `.so` present for arm64-v8a and x86_64 in the APK.
- [ ] Physical-device smoke test passed.
- [ ] Combined SHA-256 produced, Sigstore/GPG signed, and verification material
      published.
- [ ] `build-info.json` records the tag commit, toolchain versions, action SHAs,
      and `Cargo.lock` hash.
- [ ] Final DMG/MSI/DEB opened and checked for the bundled relay, version, and
      forbidden files.
- [ ] Mapping file archived privately; no public mapping artifact.
- [ ] Previous APK/mapping retained for rollback.
- [ ] Security gate: run `./scripts/check-security-release-gate.sh`. If the
      release claims a gate (for example "G2 closed"), it must report that gate
      ready; otherwise either close the control with evidence and a test, add an
      expiring waiver, or drop the claim. Never mark a control `verified` to make
      the release pass.
- [ ] Release attached to a draft and reviewed; published only after approval.

## 11. SBOM, provenance, and reproducible builds

These are release-engineering aids, not a substitute for the external security
audit. Publish them next to the APK when the release process supports it.

### 11.1 Dependency inventory (SBOM)

The Rust workspace SBOM is generated deterministically from `Cargo.lock` by
`scripts/generate-sbom.py` (CycloneDX 1.5 JSON, no extra tool install):

```sh
python3 scripts/generate-sbom.py --output build/sbom/syna-rust.cdx.json
python3 scripts/generate-sbom.py --check build/sbom/syna-rust.cdx.json   # reproducible
python3 scripts/generate-sbom.py --verify build/sbom/syna-rust.cdx.json --lock Cargo.lock
```

- `--check` regenerates and diffs; CI runs it, so a changed lockfile without a
  regenerated SBOM fails.
- `--verify` confirms the released SBOM names exactly the crates in the tagged
  `Cargo.lock` (use `--lock -` with `git show <tag>:Cargo.lock`). The attach
  workflow does this against the tag before publishing.
- The release workflows attach `sbom-rust-<version>.cdx.json`, it is listed in
  `SHA256SUMS`, and it is covered by the Sigstore signature.
- The SBOM timestamp comes from `SOURCE_DATE_EPOCH` (or the commit time), so it
  is stable for a tag instead of changing on every run.

Android and native inventories are still a `gradlew :app:dependencies` dump,
which is not yet a CycloneDX component list. That gap is recorded in SUP-02.

### 11.2 Reproducible-build expectations

**Rust relay: verified byte-for-byte.** `scripts/verify-reproducible-relay.sh`
builds `syna-server` twice in separate target directories with the
reproducible-build environment and fails unless both binaries hash identically.
As of 2026-12-11 that comparison passed on macOS aarch64 with Rust 1.91.0, so
the relay binary itself is reproducible. The scheduled workflow
`.github/workflows/reproducible.yml` re-runs it weekly and on `release/**`
branches; it is deliberately not on the pull-request path because it builds the
dependency graph twice.

**APKs and installers: not yet claimed.** The following reduce drift and make a
rebuild comparable:

- build from a clean checkout at the release tag, not a dirty working tree;
- use the locked Rust toolchain (`rust-toolchain.toml`, currently `1.91.0`) and
  the pinned JDK 17;
- run `eval "$(scripts/reproducible-build.sh)"` before the Rust build. It sets
  `SOURCE_DATE_EPOCH` to the commit time, `CARGO_INCREMENTAL=0`, and
  `--remap-path-prefix` for the workspace, the Cargo registry, and the rustc
  sysroot so absolute paths do not enter the binary;
- run `./android/scripts/build-rust.sh` with NDK `27.0.12077973`;
- use `--no-build-cache --rerun-tasks` for the release build;
- record `syna.versionCode`, `syna.versionName`, NDK version, JDK vendor/version,
  Gradle wrapper version and checksum, `Cargo.lock` hash, and action commit pins
  in `build-info.json`;
- archive the R8 mapping file privately with the release.

`scripts/generate-build-info.sh` emits that metadata. It is included in the
combined checksums and verified again by the attach workflow (tag, version,
commit, and `Cargo.lock` hash must all match).

Known non-reproducible inputs today:

- the Android/Gradle packaging step embeds tool timestamps and the APK signing
  block, so the APK is not yet bit-for-bit reproducible;
- the desktop installers (DMG/MSI/DEB) embed packaging-tool metadata;
- `aws-lc-rs` compiles C/assembly with the host compiler, so the exact compiler
  version is an input to the Rust shared library.

Compare a rebuild by installing both APKs and checking `apksigner verify
--print-certs`, the manifest from `aapt dump badging`, and a functional smoke
test. Equal SHA-256 is a bonus, not a guarantee; timestamps and packaging tools
can differ. For the Rust relay, `scripts/verify-reproducible-relay.sh` is the
comparison; report any difference with the inputs above.

### 11.3 Build provenance attestations (SUP-12)

The attach workflow publishes SLSA build provenance with
`actions/attest-build-provenance` for every staged asset and verifies its own
attestation with `gh attestation verify` before creating the draft. Verify a
downloaded release asset with:

```sh
gh attestation verify syna-community-<version>.apk \
  --repo <owner>/<repo> \
  --signer-workflow <owner>/<repo>/.github/workflows/attach-release-assets.yml
```

Keyless OIDC binds the attestation to the workflow run, the repository, and the
commit. It **still trusts the GitHub account and repository permissions**: a
compromised maintainer account or a malicious workflow change can produce a
valid attestation. Provenance proves "this workflow built this digest", not
"this code is safe". Store the expected workflow path out of band.

### 11.4 Publication manifest

At minimum publish:

- `syna-community-<version>.apk` and its SHA-256;
- a signature over the combined checksum file (see §7);
- `build-info-*.json`;
- `sbom-rust-<version>.cdx.json` and its entry in `SHA256SUMS`;
- the version/tag, supported Android SDK range, and release notes;
- the previous release and mapping for rollback.

The per-release checklist and the verification commands for a reader of a
release are in [`security/transparency.md`](security/transparency.md); this
section is the process, that page is the artefact list.

A signed update **manifest** is not consumed by an in-app updater in v1. If one
is published for self-hosters, it should include the application ID,
`versionCode`, `versionName`, artifact SHA-256, signing-certificate SHA-256, and
a detached signature; verify it independently of the download transport.

## 12. Server GUI release version and installers

The Server GUI reads `syna.server.versionName` from `server/version.properties`;
there is no second server version constant. The numeric package version is the
version without a prerelease suffix. jpackage rejects macOS package versions
with major zero, so the macOS short version is mapped monotonically:

| Server version | macOS package version | DMG build version |
| --- | --- | --- |
| `0.1.6` | `1.1.6` | `8` (`syna.server.versionCode`) |
| `0.1.5` | `1.1.5` | `7` |
| `0.1.4` | `1.1.4` | `6` |
| `0.1.3` | `1.1.3` | `5` |
| `0.1.2` | `1.1.2` | `4` |
| `1.0.0` | `2.0.0` | versionCode |

Artifacts are renamed by the attach workflow to
`syna-server-macos-<serverVersion>.dmg`, `syna-server-windows-<serverVersion>.msi`,
and `syna-server-linux-<serverVersion>.deb`, so the original jpackage filename
is not the published name.

Build and verify the **Release** installers from `server-gui/`:

```sh
cargo build --release --locked -p syna-server
cd server-gui
./gradlew test packageReleaseDmg verifyReleaseArtifacts --no-build-cache
# Use packageReleaseMsi on Windows or packageReleaseDeb on Linux.
```

Release packaging writes to
`build/compose/binaries/main-release/{dmg,msi,deb}` and the verified app image is
`build/compose/binaries/main-release/app`. The debug `packageDmg`/`packageMsi`/
`packageDeb` tasks write under `build/compose/binaries/main/` and are for
development only. `ensureBundledServerExecutable` runs for
`createReleaseDistributable` and every `packageRelease*` task.

`scripts/verify-installer.sh` opens a DMG or DEB, checks the bundled relay and
launcher, verifies the embedded version, and scans for forbidden files.
`scripts/verify-installer-msi.ps1` performs the same checks for an MSI. The
scanner rejects databases by extension (`.db`, `.sqlite`, `.sqlite3`), keystores
and keys (`.jks`, `.keystore`, `.p12`, `.pfx`, `.pem`, `.key`), token/env files,
`server-gui.json`, backup metadata, `mapping.txt`, and R8 `configuration.txt`,
`seeds.txt`, and `usage.txt`, regardless of path.

## 13. Repository settings only the owner can change

These cannot be committed to the repository; the release process depends on
them:

- **Protected `release` environment:** required reviewers, prevent self-review,
  tag-only deployment rule `v*`, and the four signing secrets stored as
  environment secrets.
- **Tag protection/ruleset:** restrict creation, update, and deletion of `v*`
  tags to release managers. Signed tags are strongly recommended.
- **Required status checks:** mark `Supply chain audit` (and the rest of CI) as
  required in **Settings → Branches → Branch protection rules**. The job and its
  policy live in the repository and are checked by
  `scripts/check-ci-supply-chain-job.sh`; only the "required" flag is a
  repository setting, so a red audit run blocks a merge only once this is on.
- **Private vulnerability reporting:** **Settings → Code security → Private
  vulnerability reporting → Enable**. The public link is
  <https://github.com/Verlintas/Syna/security/advisories/new>.
- **Release immutability:** **Settings → General → Releases → Enable release
  immutability**.
- **v0.1.1 release status:** because the repository cannot rewrite the published
  release, the owner should edit the existing v0.1.1 GitHub release and mark it
  **pre-release**, or unpublish/delete it, until the security reporting channel
  and provenance process are live. Do not silently replace its assets; the
  advisory explains that the published binaries are not from the tag.
- **Website deployment:** the current live site was uploaded manually through the
  Cloudflare dashboard (2026-12-02) and is not reproducible from the repository.
  `site/wrangler.toml` and `site/deploy.sh` define the intended Wrangler path;
  the owner must configure Cloudflare credentials and deploy it. Until then, the
  dashboard upload remains a documented manual limitation. HSTS `preload` also
  requires submitting `syna.software` at <https://hstspreload.org/> after the
  header is live.

## 14. Third-party action pins

Workflows use full commit SHAs so a moved tag cannot change release code. The
mapping at the time of this change is:

| Action | Pin |
| --- | --- |
| `actions/checkout` | `11bd71901bbe5b1630ceea73d27597364c9af683` (v4.2.2) |
| `actions/setup-java` | `c5195efecf7bdfc987ee8bae7a71cb8b11521c00` (v4.7.1) |
| `actions/upload-artifact` | `ea165f8d65b6e75b540449e92b4886f43607fa02` (v4.6.2) |

Update a pin in a dedicated reviewed change, confirm the new SHA from the
action's repository, and run `scripts/check-release-workflows.sh`. The release
build info records every pin found in the workflows.

## 15. v0.1.1 provenance advisory

The tag `v0.1.1` (commit `f7c7522`) records `versionCode` 2. The published APK
is `versionCode` 3 built from post-tag commit `e186a5f`; the published MSI/DEB
were built from post-tag commit `8935737`. The published assets therefore do not
correspond to the tag and must not be presented as reproducible or as provenance
for that source tree. v0.1.1 is withdrawn for security-sensitive use and is not
recommended for groups with untrusted members. This cannot be fixed by rewriting
the published release; the repository advisory and the v0.1.2 process are the
remediation. See [`release-notes/v0.1.1.md`](release-notes/v0.1.1.md).

## 16. Compatibility and upgrade (v0.1.2)

- **Upgrade the Android client and relay together.** v0.1.2 relays require
  signed prekey/profile updates; older clients fail to refresh prekeys/profile.
- **SPK-only sessions now use responder identity DH5.** Old/new endpoints cannot
  complete SPK-only sessions; OPK sessions are unchanged.
- **Ownership transfer needs consent.** The target accepts in
  **Group Info → Accept ownership transfer**.
- **Group WebSocket events use `type=group`.** Older clients may miss wakeups
  until their next poll.
- **Relays enforce aggregate storage budgets.** Expect `429` with
  `Retry-After`, or `507`; clients should update.
- **Backup manifests changed.** They gained `schema`, `complete`, `server_id`,
  and per-file hashes; use the v0.1.2 Server GUI for v0.1.2 backups.
- **Prekey-update signature domain was corrected.** Out-of-tree clients must use
  `DS("Syna/v0.1/prekey-update")`.
- **Old admin-signed group caches are not a trust anchor.** Use a full invite
  link if owner trust cannot be established.
