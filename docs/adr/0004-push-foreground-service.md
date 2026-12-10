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

## MET-06: what the distributor sees, and its limits

The v1.1 UnifiedPush path is deliberately the least informative wake the
protocol allows. The relay's POST body is the fixed 13-byte `{"wake":true}`;
its only headers are `content-type: application/json` and `ttl: 300`. It carries
no Syna ID, server ID, mailbox, group, sender, message, attachment, or ciphertext
value, and no timing hint inside the payload (the POST time itself is, of
course, the timing). The relay coalesces wakes to at most one per endpoint per
5 seconds and rate-limits them, so the wake rate does not mirror the message
rate one-for-one.

The distributor is still a metadata observer. It sees:

| Visible to the distributor | Not visible |
| --- | --- |
| The device endpoint (a capability URL, unique per registration) | Message content, sender, group or mailbox IDs |
| Wake timing, frequency, and coalescing pattern | Which device user or Syna identity owns the endpoint |
| The source IP of the relay's outbound POST (the relay host) | Why the wake happened (envelope, group append, join decision) |
| The `ttl` header and body size (both constant) | Tokens, server identity, or any long-term identifier |

The endpoint is a capability: anyone who learns it can cause a wake, but cannot
read messages. It must never be logged by the relay, the client, or the
distributor integration; the client's `PushRegistrationState` deliberately
omits it. IP-level linkage between the relay host and the distributor is
unavoidable without an anonymity network; MET-10 covers that research.

**Rotation.** A distributor can issue a new endpoint at any time. The client
re-registers through `PUT /v1/push` (one row per identity, replaced
transactionally), and the relay retires a dead endpoint after 10 consecutive
failures or a 7-day failure streak. Reinstall, distributor re-registration, and
provider changes therefore rotate the capability naturally; operators SHOULD
also force a re-registration at most every 30 days to bound how long a leaked
endpoint stays valid.

**Disable switch (in progress).** The relay side is complete and idempotent
(`DELETE /v1/push`). The Android client unregisters on sign-out, server
removal, and distributor unregistration, but there is no user-facing switch that
turns push off while leaving message delivery on the foreground service. Until
that UI exists, a user can disable the installed distributor (or uninstall it),
which stops wakes and leaves WebSocket/REST delivery working. The required
implementation is tracked in `docs/security-upgrade-checklist.md` MET-06 as
`in-progress`.

## Alternatives considered

- **FCM:** good delivery on Android, but depends on Google, exposes metadata,
  and conflicts with the self-hosted, minimal-dependency direction for v1.
- **UnifiedPush immediately:** avoids Google and is a plausible v1.1 upgrade,
  but adds provider selection and a less mature operational story to v1.
- **Periodic polling:** simpler process model, but adds latency and battery
  cost and still needs background scheduling.
- **Background-only WebSocket:** unreliable under Android background limits and
  gives users no visible indication that delivery is active.
