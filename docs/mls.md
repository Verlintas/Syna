# MLS group design (v1, single device)

Status: core, FFI, server storage/API, and Android wiring for new groups are
implemented. Legacy pair-wise groups still need migration. This document records the design decisions for
replacing pairwise group fan-out with MLS (RFC 9420) while keeping the existing
Syna identity, admission, and multi-server model.

## 1. Decision

- v1 remains **single-device**; no device certificates or multi-device sync.
- Groups target **50+ members**. Pairwise fan-out is no longer the message path.
- MLS is the group key agreement and message-protection layer.
- The Syna server is the **delivery service** for MLS messages. It routes and
  orders ciphertext; it never gets MLS secrets.
- Existing owner-signed `GroupMembership` state remains the membership mirror
  used by the server and UI until the MLS membership UI fully replaces it.

## 2. Identity mapping

- MLS BasicCredential identity = the 32-byte Syna ID.
- MLS signature key = the existing Syna Ed25519 identity key.
- The OpenMLS `SignatureKeyPair` is built with `from_raw(ED25519, seed,
  public)`, not a fresh key. This keeps one identity across 1:1 and groups.
- A group leaf is valid only if its credential bytes equal the authenticated
  sender's Syna ID.

## 3. Ciphersuite and state

- `MLS_128_DHKEMX25519_AES128GCM_SHA256_ED25519`.
- The PQ pilot (`MLS_128_MLKEM768X25519_AES128GCM_SHA256_Ed25519`, code
  point `0x004F`) is a feasibility spike only and is not compiled into any
  shipped build: the workspace toolchain (1.91.0) is below the OpenMLS 0.10
  MSRV (1.94.0), 0.9.2 and 0.10.0-rc.x cannot share a lockfile, and the
  provisional code point is not stable. Measurements, blockers, and retry
  conditions are in [security/mls-pq-pilot.md](security/mls-pq-pilot.md).
- A group's ciphersuite is fixed for its lifetime, so moving a group to the PQ
  suite is a new group, not an in-place update. Snapshots stay
  `MLS_STATE_VERSION` 2 because the suite lives in the MLS group context, not
  in Syna's CBOR wrapper.
- Ratchet tree is carried in the Welcome (`use_ratchet_tree_extension(true)`),
  so a joiner needs only the Welcome blob.
- Sender ratchet configuration: bounded out-of-order tolerance and forward
  distance; exact values are tuned in the core PoC.
- State lives in the OpenMLS provider storage. Syna snapshots the provider's
  key/value map into a versioned canonical CBOR blob and restores it on startup.
  No MLS secret is written outside the existing encrypted state store.

## 4. Group lifecycle

### Create

1. Owner client creates an MLS group with `group_id = Syna group_id` (16 bytes).
2. The owner posts the normal signed group state (existing server mirror).
3. No MLS message is needed for the empty group.

### Add members

1. Owner fetches one unused MLS KeyPackage per new member from the server.
2. Owner calls `add_members`; this produces one Commit and one Welcome.
3. Owner posts the Commit to the group log, then delivers each Welcome through
   the existing 1:1 ratchet (or the group log addressed to that member).
4. Existing members process the Commit and advance epoch.
5. New members process the Welcome and can decrypt messages from the new epoch.
6. The server updates the membership mirror only after the owner's signed group
   state is accepted.

Adding 49 members is one Commit + 49 Welcomes, not 49 encrypted message copies
per subsequent message.

### Remove / leave

- Owner removal: MLS `remove_members` Commit, posted to the group log. The server
  stops routing to the removed member after the signed membership update.
- Member self-leave: the member may generate a self-remove Commit if the
  OpenMLS policy allows it; otherwise the owner generates the removal Commit on
  next sync. Until the removal Commit lands, forward secrecy for future messages
  is not guaranteed against the leaving member; the server must not route after
  membership removal.
- Membership changes always rotate the MLS epoch. Old epoch ciphertext remains
  readable by members who held the old keys (normal MLS behavior).

## 5. Message path

Current 50-member path: 50 encrypts + 50 mailbox rows + 49 websocket wakes per
message. Target path:

1. Sender encrypts **once** with MLS and gets one `MlsMessageOut`.
2. `POST /v1/groups/{gid}/messages` stores one row in `group_messages` with
   `(group_id, seq, sender_tag, sender_sealed, epoch, ciphertext, created_at)`.
   `sender_tag` is the per-relay keyed index/quota value; `sender_sealed` is the
   non-indexed keyed copy served as the `sender_id` wire field (MET-03).
3. Server increments the group `next_seq` and publishes a group event.
4. Members fetch `GET /v1/groups/{gid}/messages?after_seq=...`, authorize by
   current membership, and process each MLS message locally.
5. Receipts/burn state remain separate; they are not MLS messages.

Server cost per message becomes O(1) storage plus O(members) notification
fan-out (websocket/resync only, no per-member ciphertext).

Handshake messages (Commit/Welcome/Proposal) use the same group log for members;
Welcomes may use the 1:1 ratchet to avoid exposing them to the whole group.

## 6. KeyPackage service

MLS Add requires a fresh KeyPackage per join. Add:

- `PUT /v1/mls/keypackages` (bearer): upload 1..100 serialized KeyPackages.
  Server stores ciphertext/public blobs only and caps per identity.
- `GET /v1/mls/keypackages/{syna_id}` (bearer, owner/member in the target
  group): returns one unused KeyPackage and marks it used.
- Replenishment: clients upload a batch when the server reports low stock.
- KeyPackages expire (e.g. 30 days) and are deleted with the identity.

A KeyPackage is public key material; the private init key stays in the client's
OpenMLS provider storage.

## 7. Server schema and API

Additive tables:

```sql
CREATE TABLE group_messages (
  group_id TEXT NOT NULL,
  seq INTEGER NOT NULL,
  sender_tag TEXT NOT NULL,               -- per-relay keyed tag, never the Syna ID
  sender_sealed BLOB NOT NULL,            -- non-indexed keyed sender for the wire field
  epoch INTEGER NOT NULL,
  ciphertext BLOB NOT NULL,
  created_at INTEGER NOT NULL,
  PRIMARY KEY (group_id, seq)
) STRICT;

CREATE TABLE mls_key_packages (
  syna_id TEXT NOT NULL,
  package_id TEXT NOT NULL,
  package BLOB NOT NULL,
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  used_at INTEGER,
  PRIMARY KEY (syna_id, package_id)
) STRICT;
```

Routes:

- `POST /v1/groups/{gid}/messages`
- `GET  /v1/groups/{gid}/messages?after_seq=&limit=`
- `PUT  /v1/mls/keypackages`
- `GET  /v1/mls/keypackages/{syna_id}`

Authorization: current group member for message send/read; owner (or the
target member for their own package) for KeyPackage upload/fetch. Existing owner
`PUT /v1/groups/{gid}` remains for membership metadata until MLS membership is
fully authoritative.

## 8. Client/FFI

Core exposes an `MlsClient` (provider + group state) with create/add/join/
message/process/export/import. UniFFI will expose an opaque stateful object or
encoded-state functions:

- `mls_new()`, `mls_key_package(identity)`, `mls_create_group(identity, gid)`
- `mls_add_members(identity, key_packages) -> {commit, welcome}`
- `mls_join_welcome(identity, welcome)`
- `mls_encrypt(identity, plaintext)`, `mls_decrypt(message)`
- `mls_export_state()`, `mls_import_state(bytes)`, `mls_members()`, `mls_epoch()`

Android keeps MLS state per group inside the existing per-server encrypted
state (or a separate encrypted MLS state file), and uses the group message log
instead of pairwise fan-out.

## 9. Migration

1. Core PoC: OpenMLS group create/add/join/encrypt/decrypt/state snapshot.
2. Server: group message log + KeyPackage endpoints; keep pairwise routes.
3. Android: feature flag `mlsGroups`; new groups use MLS, old groups remain
   pairwise until upgraded.
4. Upgrade an existing group: owner creates a new MLS group with the same
   Syna group ID/roster, sends Welcome/Commit, then switches message path.
5. Remove pairwise fan-out after all members have upgraded and old groups have
   migrated; keep a compatibility window.

Pairwise fan-out remains a fallback for small/legacy groups, not the 50+ path.

## 10. Threat model notes

MLS protects message content and group key material from the server and from
transport observers. It does not hide:

- group membership and message timing from the server;
- message size beyond MLS padding (configure a reasonable padding size);
- online/offline patterns;
- a member's own copy of plaintext.

MLS provides forward secrecy and post-compromise security at epoch boundaries.
Removal is only forward-secure once the removal Commit is applied; the UI should
show that a removed member may still read old messages but not new ones. The owner
client reconciles the MLS roster against the signed membership state so a member
who leaves via the signed `Leave` path is removed by a commit on the next owner
sync even if their self-remove proposal was not delivered.

## 11. Commit authorization

MLS application, proposal, and Commit messages are all encrypted private
messages; the relay cannot inspect the inner content type. The server therefore
enforces the owner-only policy for the honest-client path (`kind = commit` or
`welcome` requires the current signed group owner) but cannot prove that a row
labeled `application` is not a member-authored Commit.

Clients close that gap before merging. `process_message_for_group_authorized`
takes the owner Syna ID from the signed group state, compares it with the
MLS-authenticated committer credential, and rejects a Commit from any other
member with `UnauthorizedCommit` without advancing the epoch. Android passes the
owner ID on every group-log message. Member-authored proposals remain allowed
(self-remove proposals are part of v1); only the owner can commit them. A
mislabeled row is still stored by the relay and counts against the group log
quota, but it cannot change membership on an updated client.

## 12. Performance targets

- 50-member group: one message encrypt, one server row, O(1) sender work.
- Server: one transaction per group message; no per-member envelope inserts.
- Android: message send not blocked on 49 pairwise ratchets; group sync is
  incremental by `seq`.
- KeyPackage add of 49 members: one Commit + 49 Welcomes, one-time cost.

### 50+ member load and churn

Two integration tests exercise a realistic 50-member group with real state:

- `core/tests/mls_load.rs::fifty_member_group_churn_and_snapshots_stay_usable`
  creates an owner plus 49 members in two Add/Welcome batches, then checks
  every member decrypts current-epoch traffic from at least three senders. It
  runs three churn rounds (remove 3-5 members, add replacements from fresh
  KeyPackages, deliver Commit + Welcome, converge), includes a member
  self-remove proposal committed by the owner, and exports/imports the state
  snapshot for the owner and two members mid-churn, then continues message
  traffic with the restored clients. Every round asserts the remaining roster
  and epoch converge, remaining members decrypt post-churn messages, and
  removed members can neither decrypt nor send.
- `server/tests/mls.rs::fifty_member_group_log_pagination_and_owner_commits`
  builds the 50-member signed membership mirror, appends 220 application
  messages from authenticated members through the real Axum routes, and pages
  the log with `after_seq` to check every row is returned exactly once and in
  order while each page respects the 1..=100 limit clamp. At 50 members a
  member's Commit and Welcome are rejected with 403 while the owner's are
  accepted.

On a local debug build the core test takes about 7 seconds and the server test
about 20 seconds, with no sleeps. The server test keeps all 50 members in the
signed mirror but authenticates eight of them as message authors, avoiding the
invite-redemption rate limiter. Both tests are in-process: they do not spawn
network listeners, FFI calls, Android instrumentation, or multi-device clients,
and they do not measure 50 concurrent websocket clients or server CPU under
load.

## 13. Implementation status

- Core `MlsClient`: create group, one-time KeyPackages, add members/commit/welcome,
  join, application encrypt/decrypt, multi-group state snapshot v2, 50-member
  smoke, churn, and snapshot load tests.
- FFI: `MlsHandle`, `mlsImportState`, add/join/message/process/state methods.
- Server: `group_messages`, `mls_key_packages`, one-time KeyPackage fetch, ordered
  group log, per-message idempotency and handshake metadata.
- Android: new groups use MLS; message log sync, welcome join, owner removal,
  member self-remove proposals, and owner membership reconciliation are live.
- Remaining: legacy pair-wise group migration, group burn (design in
  [group-burn.md](group-burn.md)), MLS-level owner/admin policy enforcement,
  group invite links, and removal of the pairwise fallback.

## 14. Open questions

- Self-leave policy: OpenMLS self-remove vs owner-generated removal.
- Welcome delivery: 1:1 ratchet vs group log with per-member access.
- Whether to keep the owner-signed `GroupMembership` as the server mirror or
  derive membership from MLS Commits.
- Burn-after-reading in MLS groups: v1 plan is local per-member deletion with a
  sender 24-hour fallback; per-member receipt aggregation is deferred. See
  [group-burn.md](group-burn.md).
- Server storage retention/GC for old epochs and used KeyPackages.
