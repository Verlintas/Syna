# PQ-04 device proof: QR identity to suite-2 message

This records the device-level closeout for PQ-04: the shipped Android client
starts from the 29-character Syna ID that the identity QR encodes, fetches the
peer's v2 bundle, verifies the composite document and PQ prekeys, and initiates
a PQXDH suite-2 session that the peer accepts and decrypts.

Date: 2026-12-14. Device: API 30 emulator (`sdk_gphone_arm64`), debug APK.

## Method

`scripts/android-pq04-device.sh emulator-5556`:

1. Starts the current relay from this tree on host loopback (HTTP, debug
   transport) and reads its setup code and server ID.
2. Runs `scripts/pq04/pqxdh_peer.rs` against this tree's `core`. The peer
   creates a v2 identity document, a dual-signed classical SPK, a dual-signed
   ML-KEM-768 PQSPK, and a PQ-OPK; admits itself as owner; and creates an invite.
3. Clears the app's data, starts the instrumented probe with the owner's Syna
   ID, invite, and server ID.
4. The probe joins with the invite, calls `addContact(ownerId)` with exactly the
   QR payload (no extra server/PQ material), then `sendMessage`.
5. The host peer fetches its mailbox, accepts the SESSION_INIT, decrypts the
   first ratchet message, and checks the plaintext contains the sent text.

## Measured output

```
PQXDH_ANDROID_SEND_OK server_id=45cb4a1d6eeaf214b90a11632cba4444 \
  identity=ec26db69ff63bc072db12b6c51fbdede peer=141440a4ac5a93a6ed8c58d07dd7167e
PQXDH_PEER_READY owner=141440a4ac5a93a6ed8c58d07dd7167e
PQXDH_PEER_OK suite=2 header_confidential=true body_len=30 text_present=true
```

## What this proves

- The QR payload is only the Syna ID; the client fetches the signed document and
  PQ material afterwards rather than scanning a large v2 document.
- `addContact` verifies the dual-signed v2 identity document, the dual-signed
  classical SPK, the dual-signed PQSPK, and the PQ-OPK before storing the
  contact.
- A new 1:1 session to that peer is suite 2, header-confidential (envelope v2),
  and its first ratchet message decrypts on the recipient with the expected
  text.
- The relay serves the v2 bundle only to the negotiating client and the app's
  admission uploaded its own v2 material (the invite redemption succeeded with
  the app's v2 bundle).

## What this does not prove

- Physical-device camera scanning, StrongBox/TEE key storage, and a release APK
  on a real handset remain in TST-08/TST-10.
- PQ forward secrecy: PQXDH establishment plus a classical ratchet is not a PQ
  ratchet (PQ-07).
- A production relay deployment and rollback drill; this uses a local relay and
  a temporary data root.
