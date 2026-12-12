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
never depend on it. Syna does **not** hard-require TEE/StrongBox even though the
threat model prefers it: a software-backed Keystore key is still non-exportable
and app-sandboxed, and refusing to run on such a device would lock out users who
cannot recover an identity. The warning is the requirement, and the diagnostic
row is the only place it is asserted.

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
  Only a counter and a deadline are stored, and `AppLockAttemptStore` reloads
  and re-evaluates them on every read, so a killed process does not reset the
  budget.
- **Why no separate auth-bound wrapping key.** The checklist allows a
  non-auth-bound wrapping key for background sync. Syna does not need one: the
  Keystore AES-GCM key is itself the non-auth-bound key that wraps state and
  attachments, and it is the key the delivery service uses while the UI lock is
  up. Adding an auth-bound outer key around it would either be unusable in the
  background (the same failure the decision avoids) or add a second gate that
  buys nothing because the inner key is already non-exportable and
  unlocked-device-required. `KeyBindingMatrix.decideAuthBinding` records the
  decision and is unit tested for the requested/background/API-level cases.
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
device. **Decision (2026-12-11): `not-applicable` for v1.** Android key
attestation is not shipped; the testable minimum — detecting a downgrade to a
software-backed key — is implemented under CLI-01 (`KeySecurityLevel`), and the
diagnostic row reports it. Revisit only if a verifiable server trust root
exists.

What would make this shippable: a relay-side attestation verifier with a pinned
Google root (or an operator-supplied root bundle) and a documented policy for
what an attestation failure means for that server — plus a client that sends the
chain only to a server that advertises support, so older relays never see it. A
local-only check is not enough to move this out of `planned`.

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
  used here. It is invoked reflectively because the compile-SDK (37.2) stub
  annotates it with a newer `@RequiresApi` than the API 34 platform behaviour, so
  a direct call fails lint on a method that exists on API 34 devices; the
  runtime gate is `ClipboardPolicy.shouldExcludeFromRemoteClipboard`.
  `ClipboardPolicy` holds the pure decisions (`shouldMarkSensitive`,
  `shouldExcludeFromRemoteClipboard`, labels, the exact extra key) and is unit
  tested.
- Message notifications are always `VISIBILITY_PRIVATE` with a redacted
  `setPublicVersion` ("Syna" / "New message(s)") and `setLocalOnly(true)`.
  `NotificationPrivacy.plan` redacts sender, server and avatar when
  `hideNotificationDetails` is on **or** when app lock is armed, and suppresses
  reply/mark-read/archive actions in that state. Summaries follow the same rule.
- The connection/service notification is `VISIBILITY_SECRET` only when the user
  hides details; it carries no message content either way.
- **What these controls do not stop.** Screenshots are blocked by `FLAG_SECURE`
  and the recents snapshot by `setRecentsScreenshotEnabled(false)`, but a
  camera pointed at the screen, a rooted device, or a screen recorder that
  captures the compositor before the secure flag applies can still see content.
  Accessibility services are the larger gap: an enabled service can read the
  accessibility tree (message text included) and perform actions, and Android
  gives the app no reliable way to detect or block a hostile service. Syna does
  not claim protection against a malicious accessibility service, a compromised
  OS, or a hardware camera; the Settings → Security note says the indicators are
  advisory. Clipboard metadata is likewise a hint: any app holding the clip,
  clipboard managers and older Android versions can still read it.

## CLI-06 Duress / panic wipe — decided not to ship

A destructive panic wipe is not deniability and does not resist coercion. Adding
a hidden wipe gesture without UX review would let an accidental trigger destroy
the only copy of an identity that has no recovery path. The existing
"Reset local data" action is explicit and confirmed. Status stays `planned`; if
this is revisited it needs a documented threat model and a reversible confirm,
not a silent gesture. **Decision (2026-12-11): `not-applicable` for v1.** No
panic wipe ships; the explicit, confirmed "Reset local data" action is the
supported destructive path, and the product states that losing the only key copy
is unrecoverable.

What would make this shippable: an explicit, non-hidden "Wipe local data now"
action in the lock screen and settings (not a disguised gesture) with a typed
confirmation, a documented statement that wiping the only key copy makes
messages unrecoverable and that it does not defeat forensic recovery or
coercion, and a tested path that also clears the Keystore aliases, the
attachment cache and the notification/app-lock state.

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
  this gate. Proxy plan: the client pins the Syna leaf certificate, so a
  TLS-terminating proxy is **not** supported today (documented in
  `docs/self-hosting.md`). Making it shippable means either (a) the proxy
  presents the pinned Syna leaf and the app keeps pinning the leaf, or (b) the
  app grows an explicit, user-confirmed "trust this proxy's certificate" step
  that is reviewed like a pin rotation. A blanket system-proxy trust is rejected
  because it would silently defeat pinning. The OkHttp client already honours
  the platform proxy selector; the missing piece is the trust decision, not
  routing.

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
- Device verification has exactly one treatment in Settings → Devices: a
  verified device shows a static "Verified" badge and an unverified one shows a
  single "Verify" action, so the state is never ambiguous.
- The metadata warning is visible twice for normal users: About → "Metadata
  minimised" (what is not uploaded) and the onboarding copy ("Names are
  server-visible metadata"), without a banner on every screen.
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

## TST-11 TEE failure-class matrix

The failure classes below are the ones Syna can distinguish without hardware.
`KeystoreFailureMatrix` is the pure decision table; it never resets state and
never turns key invalidation into a silent re-key. `KeySecurityLevel` reports
the actual backing, and `KeyBindingMatrix` owns creation order and the
auth-binding decision.

<!-- BEGIN TEE-FAILURE-MATRIX -->
| Failure class | Detected by | What the user sees | What is not protected | Coverage |
| --- | --- | --- | --- | --- |
| **TEE-only** | `KeyInfo.getSecurityLevel()` returns TEE on API 31+, or `isInsideSecureHardware()` is true below 31 (`KeySecurityLevel.TEE`). | Settings → Security: `Encryption: Hardware-backed (TEE)`. | A TEE firmware/OS compromise, a rooted unlocked device, or a malicious accessibility service can read what the app can read. TEE is not StrongBox. | JVM `KeySecurityLevelTest.teeOnlyDeviceReportsHardwareBackedTee`; instrumented/manual read on a TEE device. |
| **StrongBox** | Security level STRONGBOX (`KeySecurityLevel.STRONGBOX`); only reported when the platform confirms it. | Settings → Security: `Encryption: Hardware-backed (StrongBox)`. | StrongBox firmware/OS compromise and physical side channels remain out of scope; the row is advisory. | JVM `KeySecurityLevelTest.strongBoxDeviceReportsTheStrongBoxClass`; instrumented/manual check on a StrongBox device. |
| **software-backed** | Security level SOFTWARE, or the legacy flag is false (`KeySecurityLevel.SOFTWARE`). | Settings → Security: `Encryption: Software-backed`. The app continues to work; no lockout. | A compromised OS or app process can use the key while the device is unlocked. The key is still non-exportable and app-sandboxed, but there is no hardware boundary. | JVM `KeySecurityLevelTest.softwareBackedKeyIsReportedAsSoftware`; manual check on an emulator/old device. |
| **auth-bound** | `KeyBindingMatrix.decideAuthBinding()`: requested, no background decryption needed, API 30+. | The device credential is required to use a key created with that decision. | The state and message-hash keys are deliberately **not** auth-bound, because background delivery decrypts while the UI lock is up; an unlocked device after the credential prompt is not protected. | JVM `KeyBindingMatrixTest.authBindingAppliesWhenNoBackgroundUseExists` and the background/API-level cases; no instrumented credential test in CI. |
| **locked-device** | `setUnlockedDeviceRequired(true)` is attempted first (API 28+); use while locked raises `UserNotAuthenticatedException` (`KeystoreFailureClass.LOCKED_DEVICE`). | The state is not readable; the app must ask the user to unlock, and the key is not re-created (model message in `KeystoreFailureMatrix`). | If the device has no secure lock screen the parameter is dropped by the binding matrix; an unlocked device exposes the key to the app. | JVM `KeystoreFailureMatrixTest.lockedDeviceWaitsForUnlockInsteadOfRekeying`; manual lock/unlock check on a device with a secure lock. |
| **key invalidation** | `KeyPermanentlyInvalidatedException` or `UnrecoverableKeyException` (`KeystoreFailureClass.KEY_INVALIDATED`, for example after a lock-screen or biometric change). | Fail closed: the state cannot be read and Syna says it will not reset automatically; only the explicit "Reset local data" action starts over. | The old ciphertext is unrecoverable and the identity is lost. The app cannot distinguish a hostile OS from a legitimate lock-screen change. | JVM `KeystoreFailureMatrixTest.keyInvalidationFailsClosedWithoutResettingState`; instrumented/manual invalidation by changing the lock screen is still required. |
| **StrongBoxUnavailable fallback** | `StrongBoxUnavailableException` (or the parameter/provider rejection in `KeystoreKeys`) walks the ordered `KeyBindingMatrix.aesGcmAttempts`. | Settings → Security reports the level that actually succeeded (`TEE` or `Software-backed`); no failure dialog. | StrongBox-level isolation was not obtained. If every attempt fails, creation fails closed without deleting state. | JVM `KeystoreFailureMatrixTest.strongBoxUnavailableWalksToTheNextConfiguration` and `KeyBindingMatrixTest.unavailableStrongBoxFallsBackInsteadOfFailing`; instrumented check on a StrongBox-capable device. |
| **migration from state.bin** | `decideStateStorageStart()` chooses `MIGRATE_LEGACY`; `SecureStateStore` opens the old file with the existing state key, saves to SQLite under the same key, and archives `state.bin` as `state.bin.migrated`. | Nothing on screen; the first launch after upgrade looks like a normal start. | The archived file remains ciphertext; a key invalidation before or during migration is unrecoverable, and the migration does not mint a replacement key. | JVM `KeystoreFailureMatrixTest.legacyStateMigrationKeepsTheExistingKey` and `StateStorageDecisionTest`; no instrumented migration test in CI, so a device run on a real legacy install remains manual. |
<!-- END TEE-FAILURE-MATRIX -->

**Physical-device gap.** The JVM tests pin the decision table, not the
hardware. A real StrongBox/TEE read, a locked-device use, a forced key
invalidation (change the lock screen or enroll a biometric), and a migration
from an install that actually has `state.bin` still require an instrumented or
manual device run. TST-11 therefore remains `implemented`, not `verified`, until
that run is recorded.

## Device matrix (TST-08)

The instrumented suite (`:app:connectedDebugAndroidTest`, 14 tests: Keystore/DB
migration, blind-index copy read, snapshot/process-kill recovery, app lock)
runs on every emulator AVD available in CI. Last run 2026-12-12:

| AVD | API | Form factor | Result |
| --- | --- | --- | --- |
| `test30` | 30 | Phone | 14/14 pass |
| `test35` | 35 | Phone | 14/14 pass |
| `fold35` | 35 | Foldable | 14/14 pass |
| `tablet35` | 35 | Tablet | 14/14 pass |

What this proves: the app starts, migrates, stores, and recovers on two API
levels (30 and 35) and three window-size classes, with the bundled Conscrypt
provider active on API 35.

What it does **not** prove, and what stays manual:

- **Real TEE/StrongBox.** Emulator Keystore is software-backed; the
  `KeySecurityLevel` diagnostic and the hardware-backed guarantees need at
  least one TEE device and one StrongBox device.
- **Vendor KeyMint/TEE bugs** (the 2025–2026 Keystore CVE classes) are
  device-specific and cannot be reproduced on an emulator.
- **Locked-device use, forced key invalidation** (lock-screen/biometric
  change), and **migration from a real legacy install** remain manual checks.

Until those run, TST-08 stays `implemented`; the emulator matrix is the
reproducible part.
