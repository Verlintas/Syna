# Syna vX.Y.Z Community

<!--
Copy this template to a release-notes file, replace every <placeholder>, and
delete this comment. When pasted into a GitHub Release, relative links resolve
against the repository only if you use the full GitHub URL; update them or rely
on the repository copy. Keep the security status and known limitations: v1
Community is unaudited and the desktop packages are unsigned.
-->

Released: <YYYY-MM-DD> · Tag: `<vX.Y.Z>` · Previous release: `<vX.Y.W>`

<One-paragraph summary of what changed and who should upgrade.>

## Artifacts

| Platform | File | SHA-256 | Notes |
| --- | --- | --- | --- |
| Android APK | `app-release.apk` | `<sha256>` | Self-signed; installable outside the Play Store |
| Android AAB | `app-release.aab` | `<sha256>` | Optional; not directly installable |
| macOS | `Syna Server-<version>.dmg` | `<sha256>` | Unsigned; not notarized |
| Windows | `syna-server-gui_<version>.msi` | `<sha256>` | Unsigned; SmartScreen warning |
| Linux | `syna-server-gui_<version>_amd64.deb` | `<sha256>` | Unsigned; no APT repository |

Checksums: `SHA256SUMS` · Signature: `SHA256SUMS.asc` (Android checksums only,
when published) · GPG fingerprint: `<fingerprint>`

Verify before installing:

```sh
# macOS
shasum -a 256 -c SHA256SUMS

# Linux
sha256sum -c SHA256SUMS

# Optional, only when SHA256SUMS.asc is published
gpg --verify SHA256SUMS.asc SHA256SUMS
```

The desktop packages may have separate or combined checksum files; confirm the
file names on the release page. GPG authenticates only the file it signs, not
artifacts from another platform.

## Install notes

- **Android:** verify the checksum, enable **Install unknown apps** for the
  browser or file manager under **Settings → Apps → Special app access**, then
  open the APK. A self-signed community build is expected to trigger the
  unknown-source warning. An update must use the same signing key and a higher
  `versionCode`.
- **macOS:** verify the checksum, drag the app to `/Applications`, then
  right-click **Open** (or use **System Settings → Privacy & Security → Open
  Anyway**). The package is unsigned and not notarized. Only after verifying the
  checksum may you remove quarantine with
  `xattr -dr com.apple.quarantine "/Applications/Syna Server.app"`.
- **Windows:** verify the checksum, run the MSI, and if SmartScreen blocks it
  choose **More info → Run anyway**. The installer is per-user.
- **Linux:** verify the checksum, then install with
  `sudo apt install ./syna-server-gui_<version>_amd64.deb` or
  `sudo dpkg -i ./syna-server-gui_<version>_amd64.deb`. The DEB is unsigned and
  there is no hosted APT repository.

The cleanest macOS and Linux option remains building the relay and GUI from the
release tag as described in [community-release.md](community-release.md).

## Security status

- **Unaudited.** Syna v1 Community has no independent external security audit.
  Internal reviews and automated checks are not a substitute for an audit. See
  [SECURITY.md](../SECURITY.md) and the [audit packet](audit-packet.md).
- The Android APK is self-signed with the operator's key; it is not Play Store
  reviewed or endorsed by Google.
- macOS is not Developer ID signed, notarized, or stapled; Windows is not
  Authenticode signed; the Linux package has no repository signature.
- No account recovery, key escrow, multi-device linking, or hosted backup.
- No claim that this build is production-ready for sensitive communications.

## Known limitations

- Single-device v1. Losing the device loses the identity and local encrypted
  state; `allowBackup=false` means there is no system restore path.
- The relay sees routing metadata, group membership, timing, sizes, and
  ciphertext lengths. v1 does not provide anonymity or traffic-analysis
  resistance.
- UnifiedPush wake delivery needs a compatible distributor and does not support
  encrypted Web Push payload distributors in v1.
- Accessibility, localization, and large-font verification are incomplete.
- No automatic updates.

See [M1 implementation status](m1-status.md) for shipped behavior and known
deviations.

## Upgrade and rollback

- **Android:** install a build signed with the same key and a higher
  `versionCode`. A different key cannot upgrade the installed app; preserve the
  keystore and never reuse a published `versionCode`. To roll back, publish a
  new higher `versionCode` with the reverted code; normal installs cannot
  downgrade.
- **Desktop:** v1 has no auto-update. Keep the previous installer and checksums
  available; users reinstall the previous version to roll back. Server data is
  per-user and is not removed by uninstall.
- Keep the previous release and its checksums online. If a download channel is
  compromised, pull the release, publish an advisory, and publish a new build
  through a trusted channel.

## More information

- [Community release checklist](community-release.md)
- [Android release and signing](release.md)
- [Changelog](../CHANGELOG.md)
- [Third-party notices](../THIRD_PARTY_NOTICES.md)
