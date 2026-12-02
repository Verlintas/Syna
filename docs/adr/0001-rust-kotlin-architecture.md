# ADR 0001: Rust core with a Kotlin/Compose Android client

- **Status:** Accepted for v1
- **Date:** 2026-11-29
- **Source of truth:** [../00-decisions.md](../00-decisions.md)
- **Related:** [0002](0002-server-gui-compose-desktop.md)

## Context

The client handles identity keys, message plaintext, cryptographic state, and
local history. A memory-safety bug in that code can expose keys or messages.
The v1 client is Android-only, and the product needs a native, accessible UI
with a familiar messaging information architecture. The security-critical code
must be testable natively and suitable for fuzzing and an eventual external
audit.

Kotlin is a good fit for Android UI and platform integration. Implementing a
new cryptographic protocol and long-lived key handling directly in Kotlin/JVM
adds avoidable risk and gives less reuse with the Rust server. A single
cross-platform UI stack would add runtime and tooling complexity without
solving the security-critical part.

## Decision

1. Implement security-sensitive client logic in Rust under `core/`: identity
   and key handling, protocol state machines, encrypted storage, and
   networking.
2. Build the Android app in Kotlin with Jetpack Compose.
3. Expose the Rust core to Kotlin through UniFFI-generated bindings. Keep the
   FFI surface small, typed, and documented. Do not pass internal
   cryptographic state across the boundary by reference.
4. Keep UI, Android lifecycle, notifications, and foreground-service
   integration in Kotlin.
5. Build the server in Rust separately. Shared protocol definitions belong in
   Rust rather than being duplicated in Kotlin.
6. M0 defines only the workspace and primitive domain types. UniFFI and
   third-party crates are added in M1 after security, license, and
   supply-chain review.

## Consequences

- Parsing, cryptographic state, and protocol logic are implemented in a
  memory-safe language and can be tested without an Android device.
- One core can serve the Android client and later clients, and it can share
  protocol code with the Rust server.
- Build complexity increases: Android builds must compile Rust for each
  supported ABI and generate Kotlin bindings.
- The FFI boundary needs explicit typed errors. Panics must not unwind across
  the boundary, and blocking work must not run on the UI thread.
- Kotlin and Rust must agree on boundary data. Generated bindings reduce, but
  do not eliminate, serialization and versioning mistakes.
- The closed client cannot use AGPL libraries such as libsignal. Every
  dependency needs license and security review.

## Alternatives considered

- **All-Kotlin client:** simpler build, but a new protocol and long-lived key
  material in the JVM, with no native reuse.
- **All-Rust UI:** strong core integration, but the Android UI ecosystem and
  accessibility tooling are weaker, and Compose Desktop is Kotlin-first.
- **Flutter or React Native:** one UI codebase, but another runtime and bridge,
  with no reduction in the security-critical work.
- **C++ core:** mature crypto ecosystem, but manual memory safety and a harder
  audit story.
