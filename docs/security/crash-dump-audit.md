# Crash-dump and backtrace audit (PRO-03)

This is the app-level audit behind PRO-03. It asks a narrow question: if the
client crashes, does Syna's own code send, print, or retain secrets in a crash
report, backtrace, log line, or exception message? It does **not** claim that a
rooted device, an OS-level tombstone, swap, or a physical memory dump cannot
contain live keys. That is outside the app's control and is recorded as residual
risk below.

Date: 2026-12-14. Scope: `android/app/src/main`, `ffi/src`, `core/src`.

## Method

```sh
# Crash reporters and app-level handlers
grep -RniE 'crashlytics|sentry|acra|bugsnag|setDefaultUncaughtExceptionHandler' \
  android/app/build.gradle.kts android/gradle/libs.versions.toml android/app/src/main

# Secret-looking values in Android logs
grep -RnE 'Log\.[dviwe]\(' android/app/src/main/java |
  grep -iE 'token|secret|password|passphrase|signingSeed|dhSecret|messageKey|plaintext'

# Panic/expect messages that interpolate secret state
grep -RnE 'panic!|expect\(|unwrap_or_else' core/src ffi/src |
  grep -iE 'secret|password|passphrase|token|message.?key'

# Debug output and FFI error strings
cargo test --locked -p syna-core --test secret_hygiene
cargo test --locked -p syna-ffi --lib secret_ffi_records_redact_debug_output
```

The Android hardening script enforces the first three checks on every run
(`scripts/check-android-hardening.sh`), and the Rust tests cover the last two.

## Findings

- **No third-party crash reporter.** The Gradle files and main sources contain
  no Crashlytics, Sentry, ACRA, or Bugsnag dependency, and no
  `setDefaultUncaughtExceptionHandler`. A crash is handled by Android, not by
  an uploader inside the app.
- **Release is not debuggable.** The release manifest does not set
  `android:debuggable`; debug builds are only for development.
- **Logs do not carry secrets.** Every `Log.*` call under `android/app/src/main`
  is free of token, secret, password, passphrase, signing-seed, DH-secret,
  message-key, and plaintext interpolation. Failure paths log the exception
  class, not its message or the request body; the relay's API errors do not
  echo bearer tokens.
- **FFI records redact `Debug`.** `IdentitySecrets`, `PreKeyMaterial`,
  `PreparedEnvelopeFfi`, `EncryptedBlobFfi`, `BlobEncryptionFfi`, and
  `AttachmentInfo` print `[redacted]` or do not derive `Debug`;
  `core/tests/secret_hygiene.rs` fails a new `Debug` derive on a secret-bearing
  type and a secret-looking field interpolated into an error string.
- **Panic messages do not interpolate secret state.** The source scan finds no
  `panic!`/`expect` message that names a secret value; errors carry a class or a
  stable code. A Rust panic that escapes FFI is converted to an internal error
  without the panic payload crossing into a user-visible message.
- **Process-kill recovery is tested.** `EncryptedStateDatabaseProcessKillInstrumentedTest`
  runs a writer in a separate process, SIGKILLs it after a partial save, and
  verifies that the last-good snapshot is restored and the database reopens.
  The test proves state recovery, not in-memory zeroization of the killed
  process.
- **Secrets are zeroized on normal paths.** Used message keys and replaced
  chains are zeroized on advance/eviction, the session `Drop` wipes root/chain/
  skipped keys, and handshake/root temporaries are `Zeroizing`. This is code
  review plus the source scan, not a runtime memory proof.

## Residual risk

- **OS-level crash dumps.** A tombstone, a kernel crash dump, a swap file, or a
  rooted/debuggable device can capture process memory while keys are live. Syna
  does not mlock key pages or scrub the allocator (that is PRO-08), so freed
  pages and swap are outside this control.
- **Freed storage.** Deletion unlinks rows and files; it does not overwrite
  SQLite freed pages, the WAL, filesystem snapshots, or backups.
- **A new crash reporter changes the answer.** Adding any crash-reporting SDK,
  uncaught-exception handler, or native crash handler requires re-running this
  audit before release.

## What this control does not claim

It does not claim that memory cannot be dumped, that a compromised OS cannot
read keys while the app is running, or that a crash dump is safe. It claims that
Syna's own crash/log path does not collect or print secrets, and that the
documented residual risks are accepted and tested.
