# Community release checklist (v1)

This is the free, self-hosted release path for Syna. It publishes the source
tree and official artifacts through **GitHub Releases**, with no Apple Developer
ID, no notarization, no Google Play account, no separately hosted package
repository, and no paid external audit. The Android app is signed with a keystore the operator
generates locally; the desktop packages are unsigned (macOS may carry only an
ad-hoc `jpackage` signature).

> **Warning:** Syna is unaudited and uses an unaudited
> cryptography/protocol implementation. There is no account recovery, no
> Play Store or Apple review, and no external security audit in v1. Do not
> describe a community build as audited, notarized, or production-ready. See
> [`../SECURITY.md`](../SECURITY.md).

For the technical Android signing and verification details, see
[`release.md`](release.md). For desktop packaging and Gatekeeper behavior, see
[`server-gui.md`](server-gui.md).

## What ships

| Platform | v1 Community artifact | Platform check |
| --- | --- | --- |
| Android | Self-signed APK (AAB optional, not directly installable), published on GitHub Releases outside the Play Store | The user enables "install unknown apps" for the browser/file manager |
| macOS | Unsigned DMG, or a local source build | Gatekeeper first-launch warning; right-click **Open** or remove quarantine after verifying the checksum |
| Windows | Unsigned MSI | SmartScreen "More info → Run anyway" |
| Linux | Unsigned DEB | Normal `dpkg`/`apt` install; verify the SHA-256 |

The external audit is post-v1/optional. The [audit packet](audit-packet.md) is preparation material, not a
publication gate for a community build.

## 1. Prepare the version

1. Set the release version in `android/gradle.properties`:
   `syna.versionCode` (integer, increment for every distributed build) and
   `syna.versionName` (for example `0.1.0`).
2. Make sure the Rust native libraries match the current `ffi/` and `core/`
   sources. From the repository root:

   ```sh
   ./android/scripts/build-rust.sh
   ```

3. Run the Android release checks once before publishing. The local release
   script below includes them.

## 2. Generate your own Android keystore (once, offline)

The project does not ship a keystore and the release script never creates one.
Generate it on a trusted machine, keep the password out of shell history where
possible, and keep at least two encrypted backups offline:

```sh
mkdir -p "$HOME/.syna/keys"
keytool -genkeypair -v \
  -keystore "$HOME/.syna/keys/syna-release.jks" \
  -storetype PKCS12 \
  -alias syna-release \
  -keyalg RSA \
  -keysize 4096 \
  -validity 10000 \
  -dname "CN=Syna Community Release, O=Syna, C=US"
```

Losing this key prevents upgrades of an installed app. Leaking it lets someone
else publish an update that Android will accept as the same app. Never commit
the keystore, a password file, or a decrypted backup; `.gitignore` excludes the
usual extensions, but that is not a substitute for care.

Export the four values in the release shell:

```sh
export SYNA_KEYSTORE="$HOME/.syna/keys/syna-release.jks"
export SYNA_KEYSTORE_PASSWORD='...'
export SYNA_KEY_ALIAS='syna-release'
export SYNA_KEY_PASSWORD='...'
```

With a PKCS12 keystore the key password normally equals the store password. Do
not put these values in `android/gradle.properties` or `local.properties`.

## 3. Build the signed Android APK/AAB

From the repository root:

```sh
./android/scripts/release-local.sh
```

The script requires all four `SYNA_*` signing variables and exits with the exact
`keytool -genkeypair` command if one is missing. It runs:

```sh
./gradlew --no-daemon :app:clean :app:testDebugUnitTest :app:lintDebug \
  :app:assembleRelease :app:bundleRelease :app:verifyReleaseConfig
```

It then verifies the APK with `apksigner` and `aapt` when the Android SDK tools
are available, stages the artifacts, and writes the checksums:

```text
android/app/build/outputs/community-release/app-release.apk
android/app/build/outputs/community-release/app-release.aab
android/app/build/outputs/community-release/SHA256SUMS
android/app/build/outputs/community-release/signing-cert-sha256.txt
android/app/build/outputs/community-release/apksigner-verify.txt
android/app/build/outputs/community-release/aapt-badging.txt
```

The script refuses to overwrite an existing `SHA256SUMS`; remove the
`community-release` directory to publish a new build. To also sign the checksum
file with GPG, set `SYNA_GPG_KEY` to your key ID before running:

```sh
export SYNA_GPG_KEY='<your key id or fingerprint>'
```

That produces `SHA256SUMS.asc` and verifies it locally. If `SYNA_GPG_KEY` is not
set, the unsigned checksum path still succeeds even when GPG is not installed.
The script never prints passwords.

Optional AAB check (the AAB is for future store use, not direct installation):

```sh
unzip -Z1 android/app/build/outputs/community-release/app-release.aab \
  | grep -E '^META-INF/(MANIFEST.MF|[^/]+\.(RSA|DSA|EC))$'
```

## 4. Build the unsigned macOS DMG

Build the relay and package on the Mac that will produce the release:

```sh
cargo build --release -p syna-server

cd server-gui
./gradlew packageDmg verifyReleaseArtifacts
```

Expected artifact:

```text
server-gui/build/compose/binaries/main/dmg/Syna Server-1.0.0.dmg
```

The DMG is unsigned (or carries only `jpackage`'s ad-hoc signature) and is not
notarized. That is intentional for v1 Community. Record the SHA-256:

```sh
shasum -a 256 "server-gui/build/compose/binaries/main/dmg/Syna Server-1.0.0.dmg"
```

The desktop release workflow writes a per-installer `SHA256SUMS`; add this line
to a combined release checksum file if you publish one.

The cleanest user path is to build from source locally, which avoids the
download quarantine. For a downloaded DMG, the user should verify the checksum,
drag the app to `/Applications`, and then either right-click **Open**, use
**System Settings → Privacy & Security → Open Anyway**, or remove the quarantine
flag explicitly:

```sh
xattr -dr com.apple.quarantine "/Applications/Syna Server.app"
```

Only do that after verifying the checksum and trusting the download channel.

## 5. Windows and Linux packages

The same community policy applies on the other desktop platforms:

- **Windows:** build on Windows with JDK 17 and WiX Toolset 3.x:

  ```bat
  cargo build --release -p syna-server
  cd server-gui
  gradlew.bat packageMsi verifyReleaseArtifacts
  ```

  The MSI is unsigned. SmartScreen may show "Windows protected your PC"; the
  user chooses **More info → Run anyway** after verifying the checksum. The
  install is per-user.

- **Linux:** build on Linux with `dpkg-deb` and `fakeroot`:

  ```sh
  cargo build --release -p syna-server
  cd server-gui
  ./gradlew packageDeb verifyReleaseArtifacts
  ```

  The DEB is unsigned and has no APT repository metadata. That is normal for a
  community build; publish the SHA-256 and install with
  `sudo apt install ./syna-server-gui_0.1.0_amd64.deb` or `sudo dpkg -i ...`.

`verifyReleaseArtifacts` checks the app image for the GUI jar, bundled relay,
runtime modules, and the absence of databases, keys, tokens, and config.

## 6. Publish checksums and notes

Publish, for each platform:

- the signed Android APK (and optionally the AAB);
- the unsigned DMG/MSI/DEB;
- a `SHA256SUMS` for each platform (the Android script writes one for the
  APK/AAB; the desktop workflow writes one for its installer), or a combined
  file covering every published artifact;
- `SHA256SUMS.asc` if you used `SYNA_GPG_KEY`;
- `LICENSE.md`, `COMMERCIAL_LICENSE.md`, `THIRD_PARTY_NOTICES.md`, and `server/LICENSE` with the
  binaries, so the source-available/AGPL terms travel with the release;
- the release notes, version tag, supported OS/Android range, and install
  instructions;
- the R8 `mapping.txt` to a private release-engineering location for crash
  deobfuscation (not necessarily the public download page);
- the GPG key fingerprint on a stable channel separate from the download page;
- the previous release and mapping for rollback.

### GitHub Releases

GitHub Releases is the primary distribution channel: it hosts the source tag and
the release assets, so there is no separate package server or store review. The
checked-in helper validates the staged APK/AAB, checksums, optional signature,
and desktop artifacts, then creates a draft release:

```sh
./scripts/publish-github-release.sh v1.0.0 --draft
# review on GitHub, then:
gh release edit v1.0.0 --draft=false
```

It never builds or signs and never stores credentials; run it after
`android/scripts/release-local.sh` and the desktop package builds. The equivalent
manual command is:

```sh
TAG=v1.0.0
gh release create "$TAG" \
  android/app/build/outputs/community-release/app-release.apk \
  android/app/build/outputs/community-release/app-release.aab \
  android/app/build/outputs/community-release/SHA256SUMS \
  android/app/build/outputs/community-release/SHA256SUMS.asc \
  "server-gui/build/compose/binaries/main/dmg/Syna Server-1.0.0.dmg" \
  LICENSE.md COMMERCIAL_LICENSE.md THIRD_PARTY_NOTICES.md server/LICENSE \
  --title "Syna $TAG Community" \
  --notes-file release-notes.md
```

Omit `SHA256SUMS.asc` if GPG signing was not used. Attach the matching
DMG/MSI/DEB from their native build runs and a combined checksum file if you
publish all platforms together. The GitHub source archive is
automatically attached to the tag; make sure the tag points at the audited
`versionCode`/tree you built. Do not attach a production keystore, `mapping.txt`
unless you intentionally publish it, or any server data.

Users verify on macOS with `shasum -a 256 -c SHA256SUMS` and on Linux with
`sha256sum -c SHA256SUMS`. GPG verification:

```sh
gpg --verify SHA256SUMS.asc SHA256SUMS
```

## 7. Install instructions to publish

### Android (outside the Play Store)

1. Download the APK from the release page.
2. Verify its SHA-256 against `SHA256SUMS` (and the GPG signature if published).
3. Allow installs from the browser or file manager:
   **Settings → Apps → Special app access → Install unknown apps**, then enable
   the app you are installing from. The exact path varies by Android version and
   vendor.
4. Open the APK and confirm the install/update prompt. Android may warn that the
   app is from an unknown source; this is expected for a self-signed community
   build.
5. Optional developer install: `adb install -r app-release.apk`.

Android also verifies the APK signing certificate. An update must be signed with
the same key and have a higher `versionCode`.

### macOS (Gatekeeper)

The app is not Developer ID signed or notarized. On first launch macOS may say
it cannot verify the app. Verify the checksum, then right-click **Open** and
confirm, or use **System Settings → Privacy & Security → Open Anyway**. The
`xattr -dr com.apple.quarantine ...` command above is the explicit alternative.
Building locally is the cleanest option.

### Windows (SmartScreen)

The MSI is unsigned. After verifying the SHA-256, run it, choose **More info**
then **Run anyway** if SmartScreen blocks it. No administrator install is
needed; the app installs per-user.

### Linux

The DEB is unsigned. Verify the SHA-256, then install with
`sudo apt install ./syna-server-gui_0.1.0_amd64.deb` or `sudo dpkg -i ...`.

## 8. Rollback

- **Android app:** publish a new build with reverted code and a **higher**
  `versionCode`. Do not reuse a published version code and do not tell users to
  wipe data. An APK signed with a different key cannot upgrade the installed
  app; preserving the keystore is the only normal upgrade path.
- **macOS/Windows/Linux server GUI:** keep the previous installer and
  `SHA256SUMS` online; v1 has no auto-update, so users reinstall the previous
  version. Server data is per-user and is not removed by uninstall.
- **Lost or compromised Android key:** publish a new application ID or instruct
  users to uninstall (which deletes app-private state, including the encrypted
  store; `allowBackup=false` means there is no restore path). Do not rotate keys
  casually.
- **Compromised download channel:** pull the release, publish an advisory, keep
  the old checksums visible, and publish a new higher `versionCode` / rebuilt
  desktop package signed or checksummed through a trusted channel.

## 9. What is not included

- No external security audit. See the [audit packet](audit-packet.md) for scope and known gaps.
- No Apple Developer ID, notarization, or stapling.
- No Google Play Store, Apple App Store, or Microsoft Store review.
- No Authenticode certificate, GPG-signed Linux repository, or hosted package
  repository.
- No account recovery, key escrow, or hosted backup.
- No claim that the build is production-ready or audited.

These are optional post-v1 hardening items, not prerequisites for the community
release.
