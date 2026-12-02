# ADR 0004: Android delivery via a foreground service and offline queue

- **Status:** Accepted for v1; UnifiedPush is an optional v1.1 upgrade
- **Date:** 2026-11-29
- **Source of truth:** [../00-decisions.md](../00-decisions.md)

## Context

The Android client must receive messages while it is backgrounded. Android
restricts background execution, and a socket owned only by a background
process is not reliable. v1 excludes FCM/OEM push, and the server is
self-hosted. Delivery must therefore work without Google services while
keeping metadata exposure minimal and not depending on a central push
provider.

The server already needs an offline queue so that messages can be delivered
after reconnect. The client needs a visible, predictable process that holds the
connection while delivery is enabled.

## Decision

1. The Android client runs a user-visible foreground service with an ongoing
   notification while the user is signed in and message delivery is enabled.
2. The service holds a WebSocket connection to the active server, reconnects
   with backoff, and receives queued ciphertext from the server's offline
   queue.
3. The server queues ciphertext per destination according to the protocol and
   server documents. Queue expiry and retry semantics are specified there, not
   invented by the client.
4. The client decrypts locally. No plaintext is written to service logs.
   Notification content follows the user's privacy settings.
5. UnifiedPush / ntfy is an optional v1.1 upgrade. FCM is only considered later
   if a public reference server for non-technical users is operated.
6. A background socket without a foreground service, or periodic polling, is
   not the primary delivery mechanism.

## Consequences

- Delivery works without Google services, and metadata stays with the user's
  chosen self-hosted server.
- Users see a persistent notification and may see increased battery use. The
  service can still be killed by the OS, so delivery is not guaranteed while
  the service is not running.
- Android notification permission, foreground-service lifecycle, Doze behavior,
  and reconnect handling need explicit implementation and testing.
- The service must distinguish multiple server profiles while keeping only one
  active connection in v1. Switching profiles reconnects and fetches queued
  messages.
- A later UnifiedPush provider may see push metadata. That tradeoff must be
  documented before the upgrade.

## Alternatives considered

- **FCM:** good delivery on Android, but depends on Google, exposes metadata,
  and conflicts with the self-hosted, minimal-dependency direction for v1.
- **UnifiedPush immediately:** avoids Google and is a plausible v1.1 upgrade,
  but adds provider selection and a less mature operational story to v1.
- **Periodic polling:** simpler process model, but adds latency and battery
  cost and still needs background scheduling.
- **Background-only WebSocket:** unreliable under Android background limits and
  gives users no visible indication that delivery is active.
