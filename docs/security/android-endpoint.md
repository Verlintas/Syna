# Android endpoint hardening (G4 / CLI-01…CLI-11)

This page records what the Android client actually does for the endpoint
controls in [../security-upgrade-checklist.md](../security-upgrade-checklist.md)
section D, plus the decisions taken where a checklist item cannot be met as
written. It is the design note behind the register entries in
[controls.toml](controls.toml).

The client is unaudited and pre-release. Nothing here is a guarantee; every row
is an indicator or a best-effort mitigation.

## CLI-01 Keystore security level

`com.syna.app.security.KeystoreKeys` is the only place Syna creates at-rest keys.
After a key is created or loaded it reads the protection level with
`KeyInfo.getSecurityLevel()` on API 31+ (`KeySecurityLevel` maps the platform
constants), and falls back to `KeyInfo.isInsideSecureHardware()` below API 31.
The result is surfaced as a Settings → Security row:

| Reported level | Row text |
| --- | --- |
| StrongBox | `Encryption: Hardware-backed (StrongBox)` |
| TEE | `Encryption: Hardware-backed (TEE)` |
| software | `Encryption: Software-backed` |
| unknown / missing | `Encryption: Not available` |

A mixed set reports the **weakest** key (a software-backed HMAC key is enough to
weaken the row). The row is advisory: onboarding, identity creation and sending
never depend on it.

New keys try `setIsStrongBoxBacked(true)` **first** and fall back on
`StrongBoxUnavailableException`, `InvalidAlgorithmParameterException` or any
other provider rejection. Existing keys are **never** re-created or migrated: a
failed re-key would destroy the local identity, so an install that already has
software-backed keys keeps them and only the diagnostic row changes.

## CLI-03 At-rest key protection

- Every new AES-GCM key requests `setUnlockedDeviceRequired(true)` first
  (API 28+) and drops it only if the platform rejects it (for example a device
  with no secure lock screen).
- **Auth binding decision.** `setUserAuthenticationParameters` is *not* applied
  to the state, message-hash or attachment keys. The delivery foreground
  service decrypts state while the Syna UI lock overlay is up, so an
  auth-bound key would make background receipt fail closed. The trade-off is
  recorded in `KeyBindingMatrix.decideAuthBinding` and is a deliberate product
  choice, not an omission. The app lock itself is a device-credential gate
  (`KeyguardManager.createConfirmDeviceCredentialIntent`); no PIN is stored by
  Syna.
- **Rate limiting.** The platform throttles the credential itself, but a
  *cancelled* prompt can be retried as fast as the user can tap. `AppLockThrottle`
  adds a persistent cooldown after three failed/cancelled attempts (30 s,
  doubling, capped at 15 min) stored in `syna-app-lock-attempts` preferences.
  Only a counter and a deadline are stored.
- **Loss of device.** There is no recovery path by design: losing the Keystore
  key loses the identity, the same as reinstalling. Wiping local data also
  deletes the keys.

## CLI-02 Key attestation — evaluated, not implemented

Android key attestation is a signed certificate chain from the device's key
provisioning service. It is useful for a *server* that can verify a root of
trust. Syna's relay is self-hosted per operator; the app cannot assume the
server can verify Google's attestation roots, and a self-hosted operator who
cannot verify the chain gains nothing. A local-only attestation check proves
nothing to a remote peer. The downgrade-to-software case is covered by CLI-01
reading the security level, which is the part that is genuinely testable on the
device. Status stays `planned`; revisit only if a verifiable server trust root
exists.

## CLI-04 Device posture

`DevicePosture.evaluate` is a pure function over `DevicePostureInput`:

- `Build.TAGS` containing `test-keys` / `dev-keys` → warning
- `userdebug` / `eng` fingerprint or `Build.TYPE` → warning
- `ro.boot.verifiedbootstate` (read reflectively via `SystemProperties`, skipped
  when hidden) other than `green` → warning
- `ro.debuggable=1` → warning
- debuggable Syna build and emulator → informational
- `Build.VERSION.SECURITY_PATCH` below `MIN_SECURITY_PATCH` (currently
  `2026-06-01`) → warning

Findings appear in Settings → Security. They never block anything; identity and
keys are not gated on posture.

## CLI-05 Screen, notifications, clipboard

- `MainActivity` keeps `FLAG_SECURE`, and on API 33+ calls
  `setRecentsScreenshotEnabled(false)`.
- Clipboard writes go through `SensitiveClipboard`. Sensitive content (message
  text, Syna ID, invite links, TLS fingerprints) sets
  `ClipDescription.EXTRA_IS_SENSITIVE` on API 33+; on API 34+ it is additionally
  marked `setExcludedFromRemoteClipboard(true)`.
  The checklist names `ClipDescription.Builder.setConfidential(false)`, which is
  **not** a public SDK method; the real API is the remote-clipboard exclusion
  used here. `ClipboardPolicy` holds the pure decisions (`shouldMarkSensitive`,
  labels, the exact extra key) and is unit tested.
- Message notifications are always `VISIBILITY_PRIVATE` with a redacted
  `setPublicVersion` ("Syna" / "New message(s)") and `setLocalOnly(true)`.
  `NotificationPrivacy.plan` redacts sender, server and avatar when
  `hideNotificationDetails` is on **or** when app lock is armed, and suppresses
  reply/mark-read/archive actions in that state. Summaries follow the same rule.
- The connection/service notification is `VISIBILITY_SECRET` only when the user
  hides details; it carries no message content either way.

## CLI-06 Duress / panic wipe — decided not to ship

A destructive panic wipe is not deniability and does not resist coercion. Adding
a hidden wipe gesture without UX review would let an accidental trigger destroy
the only copy of an identity that has no recovery path. The existing
"Reset local data" action is explicit and confirmed. Status stays `planned`; if
this is revisited it needs a documented threat model and a reversible confirm,
not a silent gesture.

## CLI-07 Network posture

- `android:usesCleartextTraffic="false"` in the main manifest and
  `res/xml/network_security_config.xml` with
  `cleartextTrafficPermitted="false"`. The debug overlay has its own
  `network_security_config.xml` that permits cleartext for a local relay; release
  can never inherit it.
- `verifyReleaseConfig` now also fails the release build when the merged manifest
  does not reference `network_security_config`.
- Certificate-fingerprint pinning lives in the JVM `SynaApi`/`SynaRepository`
  layer (pinned fingerprint plus explicit user-confirmed rotation). Pinning is
  per-server TOFU-then-pin; there is no silent re-pin.
- Proxy support and pinning inside the Rust/FFI fetch paths are out of scope for
  this gate.

## CLI-08 Attachment cache lifecycle

- Encrypted attachment files under `files/attachments/<serverId>`; plaintext
  copies only under `cache/syna-open` while the UI opens them.
- On store creation every plaintext open-copy is overwritten with zeros and
  deleted (`AttachmentCachePolicy.eraseDirectory`); the one-hour
  `pruneOpenCache` sweep and `pruneUnreferencedOpenCopies` also overwrite before
  deleting. This is best-effort overwrite-then-delete: flash wear-levelling may
  retain an old block, and Syna makes no claim of physical erasure.
- Download partials (`cache/syna-download`) are ciphertext, expire after 24 h,
  and are namespaced by server.
- Backups: `allowBackup=false`, `fullBackupContent=false` and
  `data_extraction_rules.xml` exclude every domain, so neither the encrypted
  attachments nor the plaintext cache leave the device in a backup.

## CLI-09 Release build hygiene

- Release: R8 + resource shrinking, `isDebuggable=false`, signing only from
  environment/Gradle properties (unsigned without them, never the debug key),
  `verifyReleaseConfig` checks application id, version, SDK levels, backup,
  cleartext, `networkSecurityConfig` and non-debuggable.
- Components: only `MainActivity` (share targets) and the launcher aliases are
  exported; services, receivers and the FileProvider are `exported="false"`.
- Logging: no message text, keys or tokens are logged. Debug-only
  `BuildConfig.DEBUG` logs cover navigation ids and posture, and are compiled
  out of release.

## CLI-10 Security UX

- Settings → Security status shows encryption backing, device-posture findings,
  the patch level versus the floor, and an explicit **Unaudited** row.
- Key-change / certificate rotation already has a blocking review dialog
  (`NextTlsPinRotationDialog`); this gate did not change that flow.
- The app-lock screen now states the retry cooldown instead of silently failing.

## CLI-11 Key binding matrix

`KeyBindingMatrix.aesGcmAttempts(apiLevel, strongBoxSupported)` returns the
ordered creation attempts (StrongBox+unlocked, StrongBox, unlocked, plain) and
`decideAuthBinding` records the auth-binding decision. Both are pure and unit
tested on the JVM (no device required) for TEE, StrongBox, software and
auth-bound decisions. Instrumented hardware verification is not available on CI;
the device-side read is the CLI-01 diagnostic row.
