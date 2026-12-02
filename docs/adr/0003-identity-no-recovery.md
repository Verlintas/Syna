# ADR 0003: Identity has no recovery in v1

- **Status:** Accepted for v1
- **Date:** 2026-11-29
- **Source of truth:** [../00-decisions.md](../00-decisions.md)

## Context

Syna has no user accounts. Identity is a generated Ed25519 key pair, and a Syna
ID is derived from the public key so that fetched keys can be checked against
the ID. There is no phone number, email address, password, or global username
registry.

Recovery systems are a common account-takeover path: they create a second way
to obtain identity keys, add support and social-engineering surface, and often
require escrow or cloud storage. At the same time, losing a device without
recovery means permanently losing the identity and local history. This tradeoff
must be explicit, not discovered by users after data loss.

## Decision

1. Release builds provide no client-side identity backup, restore, migration,
   history export, or multi-device linking in v1.
2. The identity key pair is generated on the device and held only by the
   client. The server stores no client identity private keys and has no admin
   reset path.
3. Losing or wiping the device permanently loses the identity and local
   history. The user creates a new identity and must be re-added by contacts.
4. The no-recovery warning is shown once during onboarding and stated plainly.
   It is not hidden behind marketing language.
5. Release builds do not ship hidden recovery or export features. Development
   tooling, if any, is not a production recovery path.
6. An encrypted server backup is an operator disaster-recovery feature. It is
   not client identity recovery and cannot restore a user's keys or history.

## Consequences

- An entire class of account-recovery attacks and support procedures is
  removed. A server breach cannot yield client identity keys because the server
  never has them.
- Data loss is irreversible. A lost, wiped, or failed device means a new
  identity, lost local history, and contact re-verification. Support cannot
  restore access.
- Onboarding and help content must make the tradeoff clear. Some users will
  find this unacceptable, which is preferable to an unstated risk or a weak
  recovery backdoor.
- Tests and release checks must ensure that release builds do not expose
  accidental export, backup, or migration paths.
- Any future recovery or multi-device design requires a new ADR, protocol
  changes, a threat-model update, and explicit review. It is not a v1 feature
  flag.

## Alternatives considered

- **Mnemonic seed phrase:** portable, but users photograph, store, phish, or
  lose it. It also creates a second key-entry path and a new support burden.
- **Encrypted cloud backup:** risks provider access, password recovery, and
  key-escrow design. It weakens the guarantee that the server or cloud cannot
  obtain identity keys.
- **Social recovery:** introduces guardians, collusion, identity-proofing, and
  a complex new protocol surface.
- **Multi-device linking:** requires secure key sharing and ratchet state
  synchronization, expanding the attack surface and protocol scope.
- **Server-side escrow or admin reset:** directly violates the threat model and
  the "data may be lost, but it must not be stolen" priority.
