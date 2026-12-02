# Syna security & privacy review — 2026-12-02 (audit 3)

> **Remediation status:** the P0 and P1 findings in this report are fixed. The
> authoritative fix and verification record is
> [`p0-progress.md`](2026-11-30-audit/p0-progress.md); remaining P2 items are
> tracked in [`m1-status.md`](../m1-status.md). This file is retained as the
> review snapshot, so its findings describe the tree as reviewed, not the
> current tree. The test-gap section below is superseded by the real-SQLite
> instrumentation suite (8 tests, including a separate-process SIGKILL after the
> first server batch); see `m1-status.md` and `p0-progress.md`.

- **Tree:** `/Users/apple/orca/projects/Syna`, initial commit `8d71bce` plus the current untracked working tree.
- **Method:** read-only source and test review, with targeted Rust and JVM unit tests. No code, test, or existing documentation was modified; this report is the only new file. No emulator or instrumentation test was used.
- **Tests run (all passed):** `cargo test -p syna-core --test group_owner_transfer --test group_admin --test blob_chunk_vectors`; `cargo test -p syna-server --test group_invites --test push`; `cargo test -p syna-server --test blobs`; `cargo test -p syna-server --test groups`; and `./gradlew :app:testDebugUnitTest --tests com.syna.app.data.StateMessageRowsTest --tests com.syna.app.data.EncryptedStateRowsTest`. The Android tests are JVM-only; the SQLite transaction/snapshot paths were not executed.
- **Snapshot note:** the secure-state files (`EncryptedStateDatabase.kt`, `StateMessageRows.kt`, `SecureStateStore.kt`, and their tests) were being changed while this review ran. All line references and conclusions below reflect the working tree as observed at **2026-12-02 00:19 CST**. If those files change again, re-check the P0 before acting.
- **Ranking:** P0 = security/privacy/data-loss; P1 = concrete abuse path or correctness failure with material impact; P2 = hardening, local-threat, or UX/trust issue. “Code-confirmed” means the path was traced in source but not reproduced against a live device/server pair.

## Summary

| ID | Severity | Finding | Status |
|---|---|---|---|
| F1 | **P0** | Batched state save never advances the last-good snapshot; a crash or one corrupt row can lose/resurrect messages | Code-confirmed |
| F2 | **P1** | Normal TLS verification never derives the server ID/fingerprint from `serverPub`; a TLS-key holder can impersonate the relay | Code-confirmed |
| F3 | **P1** | Legacy blob PUT buffers 100 MiB and has no upload rate/concurrency limit; any member can OOM the relay | Code-confirmed |
| F4 | **P1** | Client treats any `409` from blob completion as success and sends an unreadable attachment | Code-confirmed |
| F5 | **P1** | Per-message `payload_hash` is an unkeyed SHA-256 of plaintext JSON and is stored in clear; offline message-content confirmation | Code-confirmed mechanism |
| F6 | P2 | Message-level index stores peer/group IDs, timestamps, direction, kind, and expiry in plaintext | Documented tradeoff; confirmed |
| F7 | P2 | Message rows can be deleted/orphaned silently, and legacy-file adoption can overwrite a message-migrated DB | Code-confirmed; conditional |
| F8 | P2 | UnifiedPush wake body carries stable mailbox/group IDs even though the client ignores the body | Confirmed |
| F9 | P2 | Push endpoint lifecycle: ban/delete registration race, no registration rate limit, dead endpoints never retire, client suppresses re-registration | Code-confirmed; race is narrow |
| F10 | P2 | Admin bootstrap verifier does not check that the event produced the successor; forged owner/roster can be accepted by a new member | Code-confirmed; needs relay/admin collusion |
| F11 | P2 | Attachment resume does not verify `ciphertextSha256`; server ignores whole-blob hash and never re-hashes chunk files | Code-confirmed |
| F12 | P2 | Failed/abandoned attachment uploads leak server quota and local encrypted staging copies | Code-confirmed |
| F13 | P2 | Approved-but-not-added join requests disappear from the pending UI; owner has no retry target | Confirmed functional gap |
| F14 | P2 | Docs contradict current admin authority and current chunk/blob routes | Confirmed docs mismatch |

Outside the new state store, no P0 was found in push, invites, group transfer, blobs, or TLS that is remotely exploitable without a stolen key or a malicious relay operator. F1 is a real local data-loss P0 in the new message-level state store.

---

## Findings

### F1 — P0: The batched save snapshot is not a coherent last-good state

**Locations:** `android/app/src/main/java/com/syna/app/data/EncryptedStateDatabase.kt:264-429` (`saveInBatches`), `:476-485` (`readSnapshotAndPromote`), `:290-306` (no-op path), `android/app/src/main/java/com/syna/app/data/SecureStateStore.kt:127-140` (promotion on a failed save).

**Scenario.** A fresh database’s first save (and any save that triggers a full rewrite, including a damaged-snapshot recovery) runs `saveFullRewrite`, which makes the snapshot tables equal the current state. The first save after a v1→v2 migration runs `saveInBatches` with the legacy-snapshot flag and refreshes the snapshot once at the end. Every normal save after that runs `saveInBatches`:

- For each changed row it copies the **old live value** into the snapshot **before** writing the new value.
- New rows are only removed from the snapshot (`snapshotDeletes`); they are never added to the snapshot after a successful save.
- Unchanged rows are not touched at all.
- No normal successful save calls `replaceSnapshotWithCurrent`; that full refresh is only done for the first/full save and for the one-time legacy-snapshot upgrade.

Consequently, the snapshot is a patchwork of “the value each row had before its most recent change,” not the last fully committed state. A concrete sequence:

1. First save S0 contains message A.
2. Save S1 adds message B. B is written live and deleted from the snapshot; the snapshot still contains only A.
3. Save S2 edits/deletes another row and the process dies (or a live row fails to decrypt on the next launch). `save_in_progress` is set, so `SecureStateStore.loadDatabaseState` promotes the snapshot and returns S0: **B is gone**, even though S1 was a successful save.

The deletion direction is worse: if a user clears a chat or deletes a burned message in S1, the snapshot still holds the old message; a later failed save promotes the snapshot and **resurrects deleted/burned content**.

**Impact.** Loss of messages, contacts, server snapshots, or settings after a process kill during a save, and resurrection of content the user deleted. A single corrupt/undecryptable live message row can trigger the same promotion, turning a one-row corruption into a rollback of the whole history since the first full rewrite. This is a data-loss P0, not merely a performance issue.

**Evidence.** `saveInBatches` copies old rows at `:314-389` (server snapshots at `:318-332`; message snapshots at `:439-473`), and the final transaction `:391-428` never refreshes unchanged/new rows. `replaceSnapshotWithCurrent` is only called at `:249`, `:296`, and `:415` (full rewrite/legacy paths). `promoteSnapshot` at `:633-648` deletes live rows and inserts the snapshot. `SecureStateStore.loadDatabaseState` at `:131-139` promotes on the `save_in_progress` marker. `StateMessageRowsTest` only tests pure diffs, and `EncryptedStateRowsTest` only tests the row cipher; neither exercises a multi-save database.

**Minimal fix direction.** Make the snapshot a true copy of the last successfully committed state. Either (a) in the final transaction after all per-server batches commit, refresh the snapshot to the new live rows (delete removed snapshot rows, insert/update new and changed rows; unchanged rows already match from the previous successful refresh), or (b) swap two full snapshot generations atomically. Add a real SQLite/instrumentation test that performs at least three saves, injects a failure between batches, and asserts that the load returns the last successful state (A+B), not the first state or a mix. Also test clear/delete resurrection.

**Status:** code-confirmed by control flow; not device-reproduced.

---

### F2 — P1: Normal TLS path trusts self-declared server identity fields

**Locations:** `android/app/src/main/java/com/syna/app/data/SynaRepository.kt:6271-6308` (`verifyServerInfoLocked`), `:6397-6418` (the pin-rotation probe, which does the check correctly), `ffi/src/lib.rs:1348-1369` (`verify_server_hello`), `android/app/src/main/java/com/syna/app/data/SynaApi.kt:1261-1308` (pinned trust manager).

**Scenario.** `/v1/server` returns `server_pub`, `server_id`, `fingerprint`, `nonce`, `tls_fingerprint`, and `hello_sig`. The signed hello covers `server_id`, `server_pub`, `nonce`, and the TLS certificate fingerprint, but **not** the identity `fingerprint`; the identity fingerprint is derived from `server_pub`. On normal traffic, `verifyServerInfoLocked`:

1. Compares `info.serverId` and `info.fingerprint` with the values stored on the device (both are public and can be copied).
2. Verifies `hello_sig` using `info.serverPub` (the key inside the same untrusted response).
3. Compares the observed TLS leaf fingerprint with `info.tlsFingerprint`.

It never checks that `info.serverId == derive(server_pub)` or that `info.fingerprint == derive(server_pub)`. An attacker who has the pinned TLS private key but **not** the server Ed25519 seed can generate a fresh Ed25519 key, copy the stored server ID and fingerprint into a signed hello, terminate TLS with the pinned certificate, and be accepted. The attacker then receives the client's auth transcript (signed for the copied server ID) and can return a fake token, fake server profile, and fake group/contact metadata. End-to-end message content remains protected by the ratchet/MLS keys, but the relay identity is fully impersonated.

The same derivation gap affects first-use onboarding: setup/invite links carry only the TLS fingerprint, not a server ID, so a TLS-key holder can present a new Ed25519 identity to a new client.

**Impact.** A partial server compromise (TLS key only, e.g. a copied `tls/key.pem` or a CA-issued certificate plus key) escalates to full relay impersonation, token capture, metadata manipulation, and denial/withholding. The rotation probe would reject the same attack, so the defense exists but is not applied on the main path.

**Evidence.** `probePinRotationLocked` explicitly derives both values and checks `info.serverId`/`info.fingerprint` at `:6405-6418`, with the comment “A probe has no trusted TLS pin yet, so the hello's self-declared server_id is not enough.” Normal `verifyServerInfoLocked` has no equivalent `serverIdFromPublicKey`/`serverFingerprintFromPublicKey` call at `:6301-6307`. `verify_server_hello` only verifies the signature over the supplied values. `TlsPinRotationTest.kt:224-237` tests the derivation helper in isolation but not the normal path.

**Minimal fix direction.** In `verifyServerInfoLocked`, after `verifyServerHello`, derive `serverIdFromPublicKey(info.serverPub)` and `serverFingerprintFromPublicKey(info.serverPub)` and require them to equal `info.serverId`, `info.fingerprint`, and the stored values. Optionally store `serverPub` as the root of trust. Add a test whose hello is signed by a different Ed25519 key while copying the stored ID/fingerprint; it should fail.

**Status:** code-confirmed; requires a TLS private key or first-use TOFU acceptance.

---

### F3 — P1: Legacy blob PUT buffers 100 MiB per request and is unrated

**Locations:** `server/src/api.rs:1177-1183` (route/body limit), `server/src/api/blobs.rs:158-163` (`body: Bytes`), `:170` (global write lock acquired after buffering), `:201`/`:921` (whole-body write), `server/src/store.rs:41` (1 GiB owner quota).

**Scenario.** Any authenticated member may reserve blobs. The legacy single-PUT route accepts up to 100 MiB and extracts `Bytes`, so axum/hyper buffers the entire body before `upload_blob` runs. The owner quota is 1 GiB, enough for ten 100 MiB reservations. A member can send ten concurrent full PUTs; each body is buffered independently, then `BLOB_WRITE_LOCK` serializes the disk writes. The same lock is held during the 100 MiB `write_blob_file` and during `complete_blob` assembly (`blobs.rs:363-397`), so blob downloads/reservations/status operations block behind a large upload.

There is no `check_send_rate` or blob-specific bucket on `/v1/blobs/reserve`, legacy PUT, chunk PUT, complete, or grants.

**Impact.** A single ordinary member can consume on the order of 1 GiB of relay memory and hold the blob write lock for the duration of 100 MiB fsyncs, causing OOM or a practical denial of service for all users. A 50-member group multiplies the memory pressure. This is an insider/compromised-token DoS, not an unauthenticated one, but group membership is enough.

**Evidence.** The route layer is `DefaultBodyLimit::max(blobs::MAX_BLOB_BYTES as usize)` at `api.rs:1182`; the handler’s `body: Bytes` at `blobs.rs:162` forces buffering. The lock is process-global at `:51` and acquired only at `:170`, after buffering. `reserve_blob` (`:86-151`) has no rate check. `server/tests/blobs.rs` tests sizes and quota but never concurrent 100 MiB bodies or memory use.

**Minimal fix direction.** Stream the legacy PUT into a bounded temporary file instead of `Bytes`, and add a global/per-owner upload semaphore or rate bucket before body extraction. Either lower the legacy cap substantially or require chunked upload for large blobs. Do not hold one global lock across 100 MiB disk writes; use a per-blob lock or release it for file I/O.

**Status:** code-confirmed; not load-tested.

---

### F4 — P1: Client swallows any 409 from blob completion

**Locations:** `android/app/src/main/java/com/syna/app/data/SynaRepository.kt:3310-3316`; server semantics at `server/src/api/blobs.rs:366-367`, `:382-395`, `:429-433`.

**Scenario.** After uploading chunks, the client calls `completeBlob`. The server returns `204` when the blob is already committed; it returns `409` for real failures such as `missing_chunks`, `chunk_data_mismatch`, and `blob_not_reserved`. The client catches every `ApiException` with status `409` and continues:

```kotlin
try { client.completeBlob(...) }
catch (failure: ApiException) {
    if (failure.status != 409) throw failure
}
upload = upload.copy(nextChunk = chunkCount, mode = "chunk")
```

It then marks the upload complete and sends the message with the descriptor. A missing chunk can occur after a crash/resume where the local `nextChunk` is ahead of the server, or when a chunk file/row was lost. The recipient then gets a 404/500 when opening the attachment, while the sender’s UI reports success.

**Impact.** Silent attachment data loss / permanently broken messages. The sender cannot tell the upload failed, and the pending state is cleared so retry is not automatic.

**Evidence.** The server’s only success path for completion is `204` (`:366-367`); all 409 paths are failures. The client checks status only, not `failure.code`, and has no test for a server returning 409. `BlobTransferTest` only tests arithmetic and state round-tripping.

**Minimal fix direction.** Treat only a successful 2xx as completion. On 409, query `/status` (if available) and retry the missing chunks, or surface a failure and keep the pending upload. Add a JVM test with `missing_chunks`/`chunk_data_mismatch` and assert no message is sent.

**Status:** code-confirmed.

---

### F5 — P1: Per-message `payload_hash` is an unkeyed plaintext digest

**Locations:** `android/app/src/main/java/com/syna/app/data/StateMessageRows.kt:151-168` (`payloadHash`), `android/app/src/main/java/com/syna/app/data/EncryptedStateDatabase.kt:733-758` (`writeMessageRow`), `:1190-1204` (table; `payload_hash BLOB NOT NULL`), `:20-21` (comment acknowledging the clear hash).

**Scenario.** The new message index stores in clear:

- `server_id`, `message_id`, `peer_id`, `timestamp`, `outgoing`, `kind`, `expires_at`, and
- `payload_hash = SHA-256("SynaMessageRow", "v1", all metadata fields, ChatMessage JSON)`.

The hash is not keyed. An attacker who can read `state.db` (root, a device backup that ignores `allowBackup`, forensic extraction, or a malicious app with access) gets the plaintext metadata plus a deterministic digest of the **plaintext** `ChatMessage` JSON. The JSON includes text, read/status flags, attachment references and local paths, reply content, and other message fields. Because the metadata fixes most of the JSON’s structure and values, the attacker can reconstruct candidate JSON for short/known messages and test guesses against the hash. This is a message-content confirmation oracle, not merely a metadata leak.

**Impact.** At-rest theft can confirm or recover low-entropy message text and message state despite AES-GCM row encryption. It also provides a stable equality signal across saves/backups. The old whole-server encrypted row did not expose a per-message content digest.

**Evidence.** `payloadHash` uses a plain `MessageDigest` and field concatenation; there is no HMAC/key argument. `writeMessageRow` stores the hex digest as a BLOB at `:749`. `decodeMessage` recomputes the same unkeyed hash at `:359-361`. `StateMessageRowsTest.payloadHashBindsSerializedMessageAndEveryPlaintextMetadataField` proves determinism and confirms every metadata field is included; no test covers a keyed or leaked-hash threat.

**Minimal fix direction.** Use a keyed HMAC (a separate Keystore-held HMAC key, or a key derived from the state key with a domain separator) for `payload_hash`, or move the digest inside the encrypted payload. The row still needs a clear index for diffing/expiry, but it must not be computable from plaintext alone. Add a test that a DB reader cannot derive the hash without the key.

**Status:** mechanism code-confirmed; offline guessing is a plausible local-attacker scenario, not device-reproduced.

---

### F6 — P2: The message index intentionally exposes social-graph and timing metadata

**Locations:** `android/app/src/main/java/com/syna/app/data/StateMessageRows.kt:12-31` (`MessageRowMetadata`), `android/app/src/main/java/com/syna/app/data/EncryptedStateDatabase.kt:1190-1204` (message table), `:1234-1244` (indexes on server/peer/timestamp/expiry).

**Scenario.** A DB reader sees, for every message: which server, which conversation peer (or group ID), when it was sent, whether it was outgoing, its kind (text/image/voice/file), and its expiry. The ciphertext length also reveals approximate plaintext length. Even if message text and attachment keys remain encrypted, the index reconstructs the user’s contact graph, group memberships, activity cadence, attachment usage, and disappearing-message behavior.

The source comment acknowledges the fields are “visible to anyone who can read the database file” and argues the app sandbox protects the file. That is a real tradeoff, but the app’s stated threat model includes at-rest DB theft and Keystore-backed encryption; this index weakens that guarantee.

**Impact.** Privacy loss under DB theft/backup/root; correlation across servers and over time. Not a remote vulnerability.

**Evidence.** The metadata is a dedicated plaintext struct, written as separate columns at `EncryptedStateDatabase.kt:740-750`, and indexed for peer/expiry at `:1234-1244`. `StateMessageRowsTest.serverPayloadDoesNotChangeWhenOnlyMessagesChange` explicitly verifies the server payload stays stable; the tests do not assess the privacy of the clear metadata.

**Minimal fix direction.** Keep only what a v1 query needs (server ID, message ID, timestamp) and store an HMAC of peer/kind rather than plaintext, or encrypt the metadata and decrypt for search. If the leak is accepted for v1, state it explicitly in the threat model and remove unnecessary fields such as `outgoing`/`kind` from the clear row. This is a minimization, not a redesign.

**Status:** confirmed; documented tradeoff, but still a privacy regression.

---

### F7 — P2: Message rows can disappear silently, and legacy adoption can roll back a migrated DB

**Locations:** `android/app/src/main/java/com/syna/app/data/EncryptedStateDatabase.kt:515-541` (`readState`), `:575-630` (`readMessages`), `:1190-1204` (no foreign key); `android/app/src/main/java/com/syna/app/data/SecureStateStore.kt:56-78` (backend decision), `:163-184` (`migrateLegacyState`), `EncryptedStateDatabase.kt:61-64`/`:840-855` (`migrationComplete` triggers migration).

**Scenario A — silent row deletion/orphan.** `readMessages` loads every `messages` row and groups by `server_id`. `assembleJson` attaches messages only for server IDs present in the `servers` table. If a message row is deleted, or a server row disappears while its message rows remain, the database read succeeds and the app simply shows fewer messages/servers; no count or root hash detects the missing row, and no snapshot fallback is triggered. Local tampering, a partial manual migration, or an interrupted external operation can remove data without an error.

**Scenario B — legacy adoption side effect.** `SecureStateStore.load` calls `database.migrationComplete()` before deciding whether to use the DB or `state.bin`. `migrationComplete()` calls `openDatabase()`, which runs `migrateMessagesIfNeeded` and writes v2 rows. If the marker is still false and a legacy `state.bin` exists, `decideStateStorageStart` chooses `MIGRATE_LEGACY`, `loadLegacyState` reads the old file, and `database.save(legacy, markMigrationComplete = true)` overwrites the just-touched DB. If the DB had newer messages than the legacy file, they are discarded. The decision and the side-effecting migration are not separated.

**Impact.** Local data loss/rollback; possible resurrection of old state after a legacy-file fallback. The exact scenario is conditional on a mixed/partially migrated directory, so this is lower confidence than F1.

**Evidence.** `migrationComplete()` at `:61-64` calls `openDatabase`, whose `:848-854` runs `migrateMessagesIfNeeded`; `SecureStateStore.load` at `:56-78` only later chooses the backend. `migrateLegacyState` at `:163-184` unconditionally saves the legacy state over the DB. There is no message-count/root check in `readState`.

**Minimal fix direction.** Read the marker (and schema version) without running the v2 row migration, choose the backend first, and run `migrateMessagesIfNeeded` only when the DB is authoritative. Add a per-server message count/root HMAC to the encrypted server row and verify it on load; reject or fall back if rows are missing/orphaned. The count/root also detects deletion tampering that the per-row hash cannot.

**Status:** code-confirmed; Scenario B is conditional on a mixed migration directory.

---

### F8 — P2: UnifiedPush wake body leaks stable mailbox/group IDs

**Locations:** `server/src/api.rs:185-209` (`PushPayload::body`), `android/app/src/main/java/com/syna/app/SynaPushService.kt:27-32` (payload ignored).

**Scenario.** The wake POST body is:

```json
{"server_id":"...","mailbox_id":"...","ttl":300}
```

or `{"server_id":"...","group_id":"...","ttl":300}`. The receiving app deliberately ignores the body and only uses the wake as a signal. The distributor therefore learns a stable recipient Syna ID or group ID, the relay server ID, and wake timing, none of which the app needs. For group wakes, the distributor can correlate a user with group activity; for mailbox wakes, it learns the user’s Syna ID (which may be public but is a stable identifier).

**Impact.** Third-party push metadata exposure beyond “a wake happened.” The server docs correctly say no message content is sent, but they do not make the stable-ID leak explicit. This is a privacy issue, not a message confidentiality break.

**Evidence.** The body is built at `api.rs:194-208`; `SynaPushService.onMessage` ignores the `message` parameter and calls only `wakeDelivery()` at `:27-32`. The client never needs the IDs because it authenticates and fetches over WebSocket/REST.

**Minimal fix direction.** Send an empty body or an opaque per-endpoint wake token that the relay stores with the endpoint; the app already ignores content. At minimum, document that mailbox/group IDs are visible to the distributor and consider a body with only a random wake ID.

**Status:** confirmed.

---

### F9 — P2: Push endpoint lifecycle is not atomic and has no retirement/rate policy

**Locations:** `server/src/api.rs:3199-3238` (`register_push`), `server/src/store.rs:2664-2668` (ban deletes endpoint), `:2380` (identity delete deletes endpoint), `:2603-2614` (`record_push_failure`), `android/app/src/main/java/com/syna/app/data/SynaRepository.kt:249-267` (`pushRegistrationServerKey` memo), `:4728-4732` (reset unregisters before deletion).

**Scenario/impact.**

- **Ban/delete race.** `register_push` authenticates and releases the DB lock at `:3204`; it reacquires it at `:3229` and calls `upsert_push_endpoint`. `ban_identity`/`delete_identity` delete the endpoint row in their own transactions. A PUT that passes authentication before the ban/delete and commits after it can insert the endpoint row again. The banned identity cannot authenticate afterward, but the endpoint survives and the relay may keep sending wake metadata for group activity.
- **No registration rate limit.** `register_push`/`unregister_push` have no send/registration bucket. An authenticated member can serialize SQLite writes with a tight PUT/DELETE loop.
- **Dead endpoints never retire.** `record_push_failure` increments `failure_count` but `deliver_push` never disables/deletes after N failures. A dead or compromised endpoint continues receiving the stable wake body at up to 6 per minute forever (until re-registration, DELETE, ban, or identity deletion).
- **Client suppresses re-registration.** `syncPushRegistrationLocked` returns early when `key == pushRegistrationServerKey`. The server deletes the endpoint on ban/identity delete, but the client keeps the memo. After unban, or after `resetAccount` unregisters and then fails a group-owner precondition, the relay has no endpoint and the client will not register it again until the process restarts or the distributor sends a new endpoint.
- **No FGS test.** `SynaPushService.onMessage` starts a foreground service and catches Android 12+ background-start refusal; the 30-second repository wake window is the only fallback. This is not a security flaw, but it is untested on a real background start.

**Evidence.** The auth/upsert gap is visible between `api.rs:3204` and `:3229-3237`; the delete is inside `store.rs:2664-2668` and `:2380`. `record_push_failure` is a plain increment at `:2603-2614`; there is no threshold in `deliver_push`. The client memo is checked at `SynaRepository.kt:250`, set at `:257`, and never cleared by `resetAccount`’s unregister at `:4732`.

**Minimal fix direction.** Recheck `is_banned`/identity existence inside the same transaction as `upsert_push_endpoint` (or pass a registration transaction that includes the auth check). Add a small per-identity push-registration bucket. Delete/disable an endpoint after a bounded number of consecutive failures and require re-registration. Clear `pushRegistrationServerKey` after any successful DELETE or server-side deletion, and add tests for ban/unban and failed reset.

**Status:** code-confirmed; ban race is narrow but real.

---

### F10 — P2: Admin bootstrap verifier does not check the event→state transition

**Locations:** `core/src/group.rs:1894-1924` (`GroupUpdate::verify_admin_state`), `ffi/src/lib.rs:1169-1189` (`verify_group_admin_state`), `android/app/src/main/java/com/syna/app/data/SynaRepository.kt:7245-7253` (bootstrap call when `existing == null`), test `core/tests/group_admin.rs:599-613`.

**Scenario.** A member added by an admin has no previous local group state. On first sync the client calls `verify_group_admin_state`, which checks:

- event signature by the admin key,
- delegated action set,
- signer is an admin in the successor,
- event group/epoch/revision match the successor.

It does **not** check that applying the event to any predecessor produces the successor, because there is no predecessor. In particular, it does not check the event target/role/name/avatar against the state, nor that the owner is unchanged. A malicious admin can therefore sign a successor with a different owner or roster and pair it with an unrelated `Add`/`Remove`/rename event that merely matches group/epoch/revision. A new member with `existing == null` accepts it.

The honest relay blocks such a state: `update_group` verifies the admin transition against the stored predecessor and requires the signed owner to stay unchanged (`server/src/api.rs:3838-3886`). Existing members also use `verify_group_admin_update` with their predecessor and reject it. The attack therefore requires a malicious/colluding relay (or another out-of-band state source), not a single member against an honest relay.

**Impact.** A relay/admin collusion can show a new member a forged owner or roster, splitting the group’s view and enabling phishing/denial. It weakens the “signed membership is authoritative over the relay” guarantee for the bootstrap case.

**Evidence.** `verify_admin_state` at `core/src/group.rs:1894-1924` lacks an `apply_event` equality check; the FFI wrapper just forwards. The test at `core/tests/group_admin.rs:599-613` only tampers with the state name and expects a signature failure; it does not test a changed owner or a state/event mismatch.

**Minimal fix direction.** Prefer fetching the stored predecessor and running `verify_admin` for all members. If a bootstrap path is unavoidable, validate the delegated event against the successor (add target present with event role, remove target absent, name/avatar equal), require the event target to be the local new member, and reject a successor owner that is not the previously known signed owner. Add a test with a state carrying a different owner and an unchanged admin event; it must fail.

**Status:** code-confirmed verifier gap; exploitability requires a malicious/colluding relay or admin, so P2.

---

### F11 — P2: Attachment resume and server completion do not verify whole-blob/chunk content

**Locations:** `android/app/src/main/java/com/syna/app/data/SynaRepository.kt:3063-3086` (reuse by source key/size only), `:3189-3190` (store `ciphertextSha256`), `android/app/src/main/java/com/syna/app/data/SynaApi.kt:809-831` (sends unused `ciphertextHash`), `server/src/api/blobs.rs:53-60` (`ReserveRequest` has no hash field), `:267-277` (idempotent chunk returns 204 without checking the file), `:386-395` (complete checks sizes only), `:1008-1055` (assembles by size, no hash).

**Scenario.** The client computes and stores `ciphertextSha256` in `PendingAttachmentUpload`, but no code ever compares it. On retry it reuses the staging file if it exists and has the expected length. If the staging ciphertext was corrupted, truncated, or replaced by another same-length file, the client uploads those bytes; the per-chunk SHA headers match the corrupted bytes, so the server accepts them. `complete_blob` re-hashes nothing; it only checks sizes. The recipient later decrypts with the key/hash from the (authenticated) message descriptor and fails.

The server also ignores `ciphertextHash` in the reserve body; the client sends it but `ReserveRequest` drops unknown fields. There is no whole-blob digest at reserve/complete.

**Impact.** A corrupted local staging file or corrupted server chunk file (same size) produces a permanently unopenable attachment; the sender sees success (especially with F4), and the recipient gets a decryption failure. This is a data-integrity gap, not a confidentiality break.

**Evidence.** The reuse condition is only `sourceKey`, `chatKey`, `plaintextSize`, and file length (`:3063-3070`); `ciphertextSha256` is only assigned (`:3190`) and serialized. The server’s idempotent chunk path returns 204 on matching metadata without reading the file (`:267-277`); `complete_blob` size checks at `:386-395`; assembly reads bytes and checks only sizes (`:1008-1055`). The only fixed vectors are for the Rust chunk primitives (`core/tests/blob_chunk_vectors.rs`); the resume/complete path is untested.

**Minimal fix direction.** Verify the staging file’s SHA-256 against `ciphertextSha256` before reuse (and before upload). Add a whole-blob hash to the reserve/complete contract (or a per-chunk manifest) and verify the assembled file. At minimum, re-hash each chunk file during `complete_blob` and compare to `blob_chunks.chunk_sha256`; on mismatch, delete/quarantine the chunk and return a conflict. Add tests for same-length staging corruption, idempotent re-upload after a corrupted file, and complete with a missing chunk.

**Status:** code-confirmed.

---

### F12 — P2: Failed attachment uploads leak server quota and local staging

**Locations:** `android/app/src/main/java/com/syna/app/data/SynaRepository.kt:3092-3097` (reserve before encryption), `:3208-3214` (failure deletes staging/local but not the reservation), `:3418-3429` (`pruneStaleUploadsLocked` deletes staging only), `android/app/src/main/java/com/syna/app/data/LocalAttachmentStore.kt:348-357` (staging path), `server/src/api/blobs.rs:44` (7-day TTL), `server/src/store.rs:2947-2980` (reservation counts quota).

**Scenario.** `prepareAttachmentUploadLocked` reserves the blob before it reads/encrypts the source. If the source changes, encryption fails, or the user abandons the send, the catch deletes the local staging and encrypted copy but there is no server cancel/abort endpoint. The reservation remains in `blobs` for seven days and counts toward the 1 GiB quota. Ten failed attempts at 100 MiB each exhaust the owner’s quota; the user then cannot send attachments until the sweep.

On the device, `pruneStaleUploadsLocked` removes the pending entry and `.upload-<id>.ct` staging file, but not the encrypted local attachment copy (`localAttachments.delete(upload.blobId)` is only in `abandonPendingUploadLocked`). A crash between creating the staging file and persisting the pending upload leaves an orphan `.upload-*` file; `LocalAttachmentStore` has no startup sweep for that prefix (only `pruneOpenCache` for `cache/syna-open`/`syna-download`).

**Impact.** A user can accidentally or maliciously exhaust their relay attachment quota with failed sends; local storage retains encrypted orphan copies/staging. The quota impact is bounded by the 1 GiB owner quota and 7-day TTL, so this is P2 resource/cleanup, not a confidentiality issue.

**Evidence.** Reservation at `:3092-3097`; catch at `:3208-3214`; stale prune at `:3418-3429`; `abandonPendingUploadLocked` at `:3404-3415` is the only path that deletes the local copy. The client catches `403/404/410` during upload and abandons (`:2970-2977`), but encryption/source failures before upload do not.

**Minimal fix direction.** Add a server-side cancel/abort for reservations (or a much shorter uncommitted TTL), and charge/limit reservation attempts. On the client, delete the local encrypted copy in `pruneStaleUploadsLocked` and add a startup sweep for `.upload-*.ct`/staging files. Add a test for “reserve, fail encryption, retry ten times” and assert the quota is not exhausted.

**Status:** code-confirmed.

---

### F13 — P2: Approved-but-not-added join requests disappear from the pending UI

**Locations:** `android/app/src/main/java/com/syna/app/ui/GroupChatScreen.kt:2238-2250` (refresh fetches only pending), `android/app/src/main/java/com/syna/app/data/SynaRepository.kt:1276-1284` (approval then add; add failure leaves approved).

**Scenario.** `approveGroupJoinRequest` first records the owner’s approval, then calls `addMemberToGroup`. If the target has no KeyPackage, is offline, or the MLS add fails, the error says “Retry with Add member,” but the request is already `approved`. The invite sheet only calls `listGroupJoinRequests(..., includeDecided = false)`, so the approved request disappears from the UI. The owner no longer sees the target ID or a retry action, and after going offline/reopening the sheet there is no record of the pending add. Membership remains incomplete.

**Impact.** The owner can approve a request that never becomes a member and cannot easily complete it; the queue’s state is not recoverable from the UI. This is a functional/UX gap, not a security boundary bypass, but it is directly in the “owner offline approval state” scope.

**Evidence.** `refresh` always requests the pending list at `GroupChatScreen.kt:2245-2249`; the sheet renders only `requests`, and `groupJoinRequestCanDecide` is true only for pending. `SynaRepository.kt:1276-1284` leaves the server decision approved when `addMemberToGroup` throws.

**Minimal fix direction.** Show approved-but-not-added requests (or a local “finish adding” task with the target ID) and provide a retry action that calls `addMemberToGroup`. Persist the approved request ID/target if the owner goes offline. Add a test where KeyPackage fetch fails and the owner can retry the same target.

**Status:** confirmed functional gap.

---

### F14 — P2: Documentation contradicts current admin and blob behavior

**Locations:** `docs/groups.md:427-429`; `docs/attachments.md:130-136`.

**Scenario.** The groups limitations section says “Owner-only signatures. Admins are mirrored but cannot sign changes in v1. Ownership transfer demotes the outgoing owner to admin, but admins still cannot rename, add/remove, or transfer on their own.” The current core explicitly documents delegated admin add/remove/rename/avatar (`core/src/group.rs:8-16`), `GroupUpdate::verify_admin` enforces the delegated set, and `server/tests/groups.rs:1418+` exercises it. An owner who grants admin believing the docs may be granting rename/member-add/remove authority.

The attachments doc says “the checked-in relay still implements only the single PUT/GET blob routes, so today the fallback path runs and upload resume across network loss restarts the single PUT; chunk resume is exercised against relays that implement the documented chunk routes.” The checked-in server now implements `/chunks/{i}`, `/status`, and `/complete` (`server/src/api.rs:1177-1191`), and its tests cover them (`server/tests/blobs.rs:725-1101`). The doc understates the live chunk path and the associated attack surface.

**Impact.** Security-relevant expectation mismatch for group admins and attachment behavior. Not a code vulnerability, but it can cause owners/operators to make incorrect trust or deployment decisions.

**Evidence.** The contradictory statements are in the cited doc lines; the code/tests are as above.

**Minimal fix direction.** Update the two docs: describe the delegated admin set (add/remove ordinary members, rename, avatar; no role changes/ownership/owner removal), and state that the relay now implements chunk/status/complete with legacy fallback. Keep the documented 20-active-invite Argon2 bound.

**Status:** confirmed.

---

## Speculative / lower-confidence notes

- **DNS rebinding in push endpoints remains possible.** `validate_push_endpoint_value` only checks the literal `Host` (`server/src/api.rs:4480-4498`); it does not resolve at send time. The docs acknowledge this (`docs/server.md:995-1002`). The URL parser canonicalizes numeric/octal/trailing-dot forms to `Ipv4` and rejects private literals (verified with the `url` crate during this review), so there is no trivial literal bypass; the remaining issue is a hostname that resolves to a private address. rustls certificate verification makes content exfiltration hard, but blind TCP/TLS probing and internal reachability checks are still possible. This is an accepted v1 limitation, not counted as a new finding; an egress firewall or resolution-time check is the fix.
- **Group invite candidate cap.** `GROUP_INVITE_MAX_CANDIDATES = 20` (`server/src/store.rs:123`, `:1798-1810`) and the docs say to revoke unused links after 20 active invites. A group with more than 20 active invites makes older valid codes unredeemable. Documented; not counted.
- **Owner-only check vs. write gap.** `create_group_invite` checks the caller is owner under one DB lock acquisition and inserts under a later one; `store::create_group_invite` does not recheck the role. A concurrent group transfer can let a just-demoted owner create a link. Approval still requires the new owner’s signed add, and the new owner can revoke, so impact is denial/spam, not membership. Similar small gaps exist for `revoke_group_invite` and `decide_group_join_request`. Hardening: recheck the role inside the store transaction.
- **Server-owner transfer nonce replay across restart.** `owner_transfer_nonces` is memory-only (`server/src/api.rs:72`, `:708-733`). A signed transfer that was already used, then a transfer back, then a relay restart within the 5-minute window, can be replayed while the original signer is owner again. The signer is the current owner, so this is a stale-action/policy issue, not privilege escalation; outside the group-transfer scope.
- **Blob download existence oracle.** A caller without a grant gets `403` for an existing blob and `404` for an unknown ID (`server/src/api/blobs.rs:507-517`), distinguishing existence. Blob IDs are 128-bit, so this is low risk.
- **Local tamper/rollback of the encrypted state DB.** Even with F5 fixed, an attacker with DB write access can restore old ciphertext rows or delete message rows; AAD binds row identity, not freshness. A per-server generation/root hash would be needed for tamper-evidence. This is a local-threat hardening item.
- **Foreground-service start rules.** `SynaPushService` starts `SynaDeliveryService` and catches `ForegroundServiceStartNotAllowedException`/similar (`SynaPushService.kt:50-60`). Android 12+ background-start restrictions can leave only the 30-second in-process wake window (`SynaRepository.kt:226`, `:8300`). No instrumentation test covers this; it is a delivery-reliability gap, not a security boundary.

---

## Test gaps and false confidence

- **No database test for the new state store.** `StateMessageRowsTest` tests pure split/diff/hash/migration planning; `EncryptedStateRowsTest` tests the AES-GCM row envelope with a JVM key. Neither constructs `EncryptedStateDatabase`, runs a batched save, injects a crash between server transactions, or exercises `save_in_progress`/snapshot promotion. The P0 F1 and F7 would pass the entire checked-in test suite. The `EncryptedStateRowsTest` comment itself says SQLite tables need an instrumented test.
- **`TlsPinRotationTest` tests only pure verdicts.** It covers `normalizeTlsFingerprint`, `tlsPinRotationVerdict`, `canConfirmTlsPinRotation`, and `findTlsPinMismatchCause`; it does not exercise `PinnedTrustManager`, `probeServerHello`, `confirmTlsPinRotation`, or the normal `verifyServerInfoLocked` path. It would not catch F2. Add a forged-hello test that copies stored IDs but signs with a different Ed25519 key.
- **`server/tests/push.rs` only tests literal SSRF shapes.** `push_registration_rejects_ssrf_shaped_endpoints` (`:384-413`) checks `localhost`, `.local`, literal private IPv4, `[::1]`, etc.; it does not test hostname resolution, DNS rebinding, redirects, or endpoint deletion on ban/identity delete. The test name overstates the guarantee.
- **`server/tests/blobs.rs` covers the happy chunk/range path well but not the client contract.** It does not test `complete_blob` returning 409 to a client that treats it as success (F4), two concurrent completes, a corrupted same-size chunk file (F11), a 100 MiB full PUT/memory bound (F3), or CID/token reuse across blobs. The test `upload_requires_matching_token_size_and_reservation_state` tests a random wrong token, not a token for another blob.
- **`server/tests/group_invites.rs` is strong but incomplete.** It covers lifecycle, owner-only create/list/decide, use/revoke/expiry, concurrent max-use, audit-no-code, and rate limiting. It does not test a request ID from group A used in group B, an already-member identity with a stale pending request, a banned requester approved after the ban, more than 20 active invites, or the approved-but-not-added retry (F13).
- **`core/tests/group_admin.rs` bootstrap coverage is a happy path.** `:599-613` asserts a valid admin bootstrap state verifies and a tampered *name* fails the signature; it does not test a changed owner/roster or an event that does not produce the state (F10). The predecessor-bound tests are much stronger.
- **`BlobTransferTest` is arithmetic only.** It tests chunk sizes, offsets, progress, resume offsets, status-prefix math, and pending-upload serialization; it does not exercise `downloadBlobToFile`, server 200-vs-206 handling, `completeBlob` 409, or the staging hash (F4/F11).
- **`LocalAttachmentStreamCryptoTest` is same-code round-trip with fixed nonces.** It encrypts and decrypts through the same Kotlin helpers with a caller-supplied nonce; it does not lock a fixed byte vector or exercise a producer/consumer mismatch. For a local-only format that is less critical than the wire vectors, but it is not independent evidence.
- **`StateMessageRowsTest.payloadHash...` demonstrates the F5 oracle.** It asserts the hash is deterministic and bound to every metadata field; there is no test that the hash is keyed or that a DB reader cannot compute it.
- **No FGS/background start instrumentation.** The push fallback is tested only as a pure status string (`PushRegistrationTest`), not with Android's background-start restrictions.

---

## What is solid

- **Push endpoint registration surface is careful.** The endpoint is authenticated, never returned by any API, never logged in full, and is deleted with the identity inside the ban/delete transaction (`store.rs:2380`, `:2664-2668`). The URL validator rejects non-HTTPS, userinfo, fragments, control characters, private/link-local/documentation literals, and the obvious metadata names; the outbound client uses `https_only`, no redirects, bounded timeouts, and rustls verification (`api.rs:371-384`). The per-identity gate coalesces to one wake per 5 seconds, allows one in-flight wake, and bounds relay-wide concurrency (`api.rs:141-183`, `:4827-4846`).
- **Group invites are well defended at the server.** Codes are 48-bit random Crockford strings stored only as Argon2id digests with per-invite salts; redemption is group-scoped, conditional on expiry/revocation/uses, and `uses`/request insertion share an immediate transaction (`store.rs:1655-1920`). Pending requests are unique per group/identity, revoke expires pending requests, approval is owner-only, and audit metadata contains IDs, not raw codes. The integration tests pass (`server/tests/group_invites.rs`).
- **Group ownership transfer and admin delegation are strongly verified in core/server.** Transfer signatures are bound to the previous owner and checked against the exact predecessor transition; normal owner verification rejects the transfer successor; admin updates keep the owner unchanged and apply the delegated action set; old-owner/admin demotion and 50-member cases are tested (`core/tests/group_owner_transfer.rs`, `core/tests/group_admin.rs`, `server/tests/groups.rs:1003-1415`, `:1418+`). The server’s update path checks previous hash, revision/epoch progression, signature, event application, and mirror consistency. F10 only weakens the first-sync bootstrap verifier.
- **The chunked blob server’s core safety properties are good.** Upload tokens are bearer capabilities scoped to one blob and stored as SHA-256 hashes; chunk indices are decimal and bounded; blob IDs are strict lowercase hex; chunk sizes are exact; per-chunk SHA-256 is verified against the body; legacy and chunk modes cannot interleave; ranges are strict and overflow-safe; paths are generated from parsed IDs. Expiry deletes rows, grants, chunks, and then files. The tests cover the happy path, quota, ranges, idempotency, conflicting chunks, oversized chunks, legacy mixing, and expired partial cleanup.
- **The TLS rotation design is sound when exercised.** The probe is credential-free and unpinned, verifies a fresh signed hello, derives server ID/fingerprint from `server_pub`, compares the observed certificate to the advertised fingerprint, and `confirmTlsPinRotation` re-probes and requires the reviewed fingerprint plus `identityMatches` (`SynaRepository.kt:6359-6441`, `:4535-4610`). F2 is the missing derivation on the normal path, not a flaw in the rotation probe.
- **The encrypted state row primitives are correct.** AES-256-GCM with Keystore-generated random IVs, AAD binding meta/server/message row keys and schema version, magic/version/tag validation, and no plaintext in the sealed row. Snapshot tables intentionally share AAD with live tables. The message AAD binds both server and message IDs, and `decodeMessage` re-checks plaintext metadata and the row hash. The flaws are in snapshot generation and the clear hash/index, not the row cipher.
- **Streaming attachment crypto is careful.** The local v2 format stores a random file nonce in the AAD header and a random per-chunk nonce; each chunk’s AAD binds the header, blob ID, and index; plaintext is zeroed after use. Upload staging is ciphertext; downloads are ciphertext until verified; only `cache/syna-open` holds plaintext and it is pruned. The Rust blob chunk format has fixed vectors (`core/tests/blob_chunk_vectors.rs`). The gaps are resume/complete integrity and cleanup, not the AEAD construction.

---

## Three highest-value fixes for the next cycle

1. **Make the encrypted-state snapshot a coherent last-good state (F1).** This is the only P0: a crash during a batched save, or one corrupt live row, can drop messages/servers and resurrect deleted/burned content. Refresh the snapshot after every successful save (or use two atomically swapped generations), and add a real SQLite/instrumentation test with three saves plus an injected failure. Do this before relying on the new message-level store.
2. **Bind the normal TLS path to the signed server public key (F2).** Derive `serverId` and the identity fingerprint from `info.serverPub` in `verifyServerInfoLocked`, compare them to the response and the stored values, and add a forged-hello test. This closes the partial-TLS-key impersonation path and makes the rotation probe’s check consistent with normal traffic.
3. **Harden the attachment upload pipeline (F3/F4/F11).** Stream legacy PUTs with a bounded upload semaphore/rate, treat only 2xx from `complete` as success (reconcile 409s), and verify the staging ciphertext hash plus server-side chunk/whole-blob integrity. These are the remaining concrete P1 paths in the newest attachment code: one can OOM the relay, one silently sends unreadable attachments, and one accepts content-corrupted resume data.

*Read-only review; all references are to the current working tree. No code, tests, or existing documentation were changed; this report is the only new file. No emulator was used.*
