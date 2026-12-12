# Sealed sender: decision record (MET-07)

Status: **design only, not implemented**. This records why sealed sender is not a
v1 default, what it would cost, and the exact conditions under which it should
ship. Do not describe Syna as hiding the sender from the relay before this
lands.

## What the relay sees today

- **Who sent what**: the auth token identifies the sender for every request, and
  the 1:1 envelope header carries `sender`/`sender_device` in plaintext (see
  [envelope-header-confidentiality.md](envelope-header-confidentiality.md)).
  Group MLS messages hide the sender inside the ciphertext, but the relay still
  learns it from the authenticated connection. At rest, MET-03 (2026-12-12)
  stores only a per-relay keyed `sender_tag` in the group index and a
  non-indexed sealed value for the response; the raw sender is no longer a
  group index column.
- **To whom, when, how much**: recipient mailbox, timing, ciphertext size class,
  and connection metadata (IP) are all visible.
- **What it cannot read**: message bodies, attachment bytes, group ciphertext,
  private keys.

## Why a naive "hide the sender" is not enough

Removing the sender from the envelope while the relay still authenticates the
connection hides nothing: the token is the sender. A real design must let a
sender **deliver without proving its identity to the relay**, while still
preventing spam and allowing the recipient to authenticate the message
end-to-end. That is Signal's sealed sender: short-lived sender certificates and
per-recipient delivery tokens, with the message still signed inside the
ciphertext.

## Options

### A. Signal-style sealed sender (opt-in, contacts-only)

- Sender obtains a short-lived sender certificate from its identity key and a
  per-recipient delivery token from the recipient.
- The relay accepts an unauthenticated delivery to a token, verifies the token
  is unexpired/unused, and cannot tell who sent it.
- **Cost:** token distribution (a directory or pairwise exchange that itself
  leaks the contact graph), abuse controls (per-token buckets, recipient
  blocklists), a new server endpoint, and client UX.
- **Benefit:** the relay cannot link sender to ciphertext; combined with MET-13
  (header confidentiality) it removes the at-rest linkage too.
- **Limits:** the relay still sees recipient, timing, size, and IP; in a small
  self-hosted circle the set of possible senders is tiny, and one-sided hiding
  degrades across a conversation. Do not call it unlinkable or anonymous.

### B. Blind-signature credentials (Privacy Pass / KVAC)

- Recipients issue blind-signed tokens; the relay verifies a token without
  learning the identity.
- **Cost:** a new cryptographic protocol, issuance rate limits, revocation, and
  a much larger audit surface.
- **Benefit:** unlinkable retries and multi-recipient fan-out.
- **Limits:** still leaks timing/size/IP; too large for v1.

### C. Do nothing, but stop claiming

- Keep the current model, document that the relay sees the sender, and spend the
  effort on at-rest minimization (MET-03/MET-13) and split-view detection
  (MET-01), which address the adversaries a small self-hosted deployment
  actually has.

## Decision

For v1: **C**. For the first post-v1 privacy release: **A, opt-in and
contacts-only**, never on by default, and only after:

1. MET-03 (no stable sender in relay indexes) and MET-13 (recipient-encrypted
   headers) ship, otherwise sealing hides nothing at rest.
2. Per-token rate limits, recipient blocklists, and a revocation path exist and
   are tested against abuse (spam, griefing, token exhaustion).
3. A documented threat model states how small the set of possible senders is, the residual
   recipient/timing/size/IP metadata, and that this is not anonymity.
4. A user-visible toggle exists, defaulting off, with a clear explanation of the
   trade-off.

B is out of scope until there is a reason to protect fan-out unlinkability.

## Acceptance when implemented

- A sealed delivery cannot be linked to a sender by the relay's database, logs,
  or API responses.
- Non-contacts cannot use the sealed path (or are rate-limited to a documented
  budget).
- A blocked sender cannot bypass blocking via the sealed path.
- Tokens expire and are single-use per recipient; replay is rejected.
- A v1 client keeps working; sealed is an additive, capability-gated path.
- Docs state the residual metadata and do not claim anonymity.

## Non-goals

- Sender unlinkability against a global adversary, or protection from a
  compromised recipient.
- Hiding timing, size, or IP from the relay (separate controls).
- Replacing the identity/signature model: the recipient still authenticates the
  sender end-to-end.
