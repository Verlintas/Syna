# Release key custody and platform signing (SUP-05, SUP-06)

Status: plan for the keys that sign releases. The repository can describe and
check the procedure; provisioning an HSM, an Apple Developer ID, or a Windows
code-signing certificate is an operator action that cannot be committed here.
Until those exist, the affected controls stay `implemented` and the releases say
so.

## Keys and what a compromise means

| Key | Signs | Blast radius | Current storage |
| --- | --- | --- | --- |
| Android APK signing key | The installable app | Malicious updates for every installed user; a new key is a new app identity | Self-signed keystore on release infrastructure; certificate SHA-256 committed in `scripts/android-release-signing-cert.sha256` |
| Rust release / container attestation | Sigstore bundle and provenance for release assets | Publish a release that verifies | GitHub Actions OIDC (keyless) |
| macOS Developer ID (when available) | DMG/`.app` | Gatekeeper-trusted distribution | Not provisioned |
| Windows code-signing (when available) | MSI | SmartScreen trust | Not provisioned |

## Custody rules

1. **Offline or HSM.** The Android signing key and any platform signing key
   must live on an offline machine or an HSM/KMS, never in a CI secret that a
   pull request can exfiltrate. CI may hold only a *reference* to a signing
   service, never the key bytes.
2. **Split custody.** Two people are needed to use the release key: one holds
   the hardware token, one approves the release. A single person must not be
   able to sign alone.
3. **No copying.** The key is generated on the token and never exported. Backup
   is a second token in a separate physical location, not a file.
4. **Continuity.** Android requires every update to be signed by the same key.
   The certificate SHA-256 is committed and checked by
   `scripts/verify-apk-release.sh`; losing the key means a new package name or a
   signing-key-rotation lineage (API 28+ supports rotation, but it must be
   planned before the first release, not after key loss).
5. **Rotation.** Plan for rotation in advance: publish the new certificate
   fingerprint, ship one release signed with the old key that includes the
   rotation lineage, then switch. A rotation without a prior release is a new
   app identity.
6. **Revocation.** If a key is suspected compromised, stop signing, publish an
   advisory, yank the affected artifacts, and rotate with the lineage above.
   Keyless Sigstore identities are tied to the GitHub account: revoking the
   workflow run does not revoke a published bundle, so yank the release.

## Platform signing (SUP-06)

- **macOS:** the DMG is currently unsigned and not notarized. When an Apple
  Developer ID exists, the release workflow must run
  `codesign --options runtime` on every Mach-O, `notarytool submit --wait`,
  `stapler staple`, and gate on `spctl -a -vvv`. Nested binaries must each be
  signed.
- **Windows:** the MSI is unsigned. When a code-signing certificate exists, sign
  with a timestamped `signtool`, verify with `signtool verify /pa`, and keep the
  old certificate for rollback.
- **Linux:** no platform signing beyond checksums and Sigstore; document it.
- **Unsigned fallback:** until the above, the release notes must state
  "unsigned, not notarized" and give the verification instructions; never
  imply Gatekeeper/SmartScreen trust.

## What the repository can check

`scripts/check-release-key-custody.sh` fails if:

- this document or the Android certificate pin disappears;
- the APK verification script stops checking the pinned certificate;
- the release workflow stops publishing checksums/Sigstore/provenance;
- the docs stop stating that the desktop artifacts are unsigned.

It cannot check that a human actually used an HSM. That remains an operator
attestation recorded in the release checklist.

## Acceptance

- [ ] Android signing key on an HSM or offline machine, split custody
      documented with names/roles in the operator record.
- [ ] Certificate pin committed and verified by the release script.
- [ ] Rotation lineage tested in a dry run before it is needed.
- [ ] macOS notarization and Windows signing gated on real credentials, or the
      unsigned status stated in every release note.
- [ ] Key-compromise runbook updated with the release-key steps
      ([key-compromise-runbook.md](key-compromise-runbook.md)).
- [ ] The checker above passes in CI.
