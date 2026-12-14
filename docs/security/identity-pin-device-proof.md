# PRO-06 device proof: contact pin, profile update, and identity-change block

This records the Android closeout for PRO-06: a contact's exact signed identity
document is pinned, a legitimate profile update advances the pin, and a DH-key
rotation under the same Syna ID is treated as an identity change that blocks
sending until the user compares and accepts the new safety number.

Date: 2026-12-14. Device: API 30 emulator (`sdk_gphone_arm64`), debug APK.

## Method

`scripts/android-pro06-device.sh emulator-5556`:

1. Starts the current relay on host loopback and runs
   `scripts/pq04/pqxdh_peer_profile.rs`, a v2 owner with fixed test seeds.
2. The probe joins with an invite, calls `addContact` with the owner's
   29-character Syna ID, and checks that the exact document is stored
   (`pinnedIdentityDocument`), with no warning.
3. The host publishes a **profile update**: same signing and DH keys,
   `profile_version 2`, new display name. The probe calls `refreshContact` and
   checks the name and pin advance with no warning.
4. The host rotates its **DH key** while keeping the signing key and Syna ID,
   publishes `profile_version 3` with a new SPK/PQSPK generation. The probe
   calls `refreshContact`, then attempts `sendMessage`.
5. After the blocked send, the probe calls `setContactVerified(true)` (the user
   compared the new safety number) and sends again.

## Measured output

```
PIN_ADD_OK owner=48cca97f... pinned=7300
PROFILE_UPDATE_OK kind=profile version=2
PIN_PROFILE_OK version=2
PROFILE_UPDATE_OK kind=rotate version=3
PIN_BLOCK_OK owner=48cca97f...
PRO-06 device proof passed
```

The third phase asserts `pinWarning == "identity_changed"`, `verified == false`,
a pending document, and that `sendMessage` throws a message containing
"identity changed" before verification. After verification the pending document
is promoted, the warning clears, and the send succeeds.

## What this proves

- The app stores the exact verified document per contact and advances it only
  through the core `PinnedIdentity` outcome (pin, unchanged, profile update, PQ
  upgrade).
- A DH-key rotation under the same Syna ID is not accepted as a profile update;
  it sets a warning and blocks new sends.
- The user's explicit verification adopts the reviewed document, so the warning
  does not reappear on every fetch.
- The relay accepts a signed profile update that changes the DH key, which is
  exactly the malicious-relay/served-document case the client pin must catch.

## What this does not prove

- Equivocation with two simultaneously served valid documents at the same
  version; the core/FFI test covers the outcome, but this probe uses a single
  relay and a sequential update.
- Physical-device Keystore/StrongBox coverage (TST-08/TST-10).
- A transparency log; v1 still has no append-only directory (MET-11).
