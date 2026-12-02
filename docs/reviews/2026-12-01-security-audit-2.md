# Syna security & privacy review — 2026-12-01 (audit 2)

- **Tree:** `/Users/apple/orca/projects/Syna`, initial commit `8d71bce` plus the current untracked working tree.
- **Method:** read-only source and test review, then targeted tests. No code, test, or existing documentation was modified; this report is the only new file.
- **Tests run:** `cargo test -p syna-core --test vectors --test transcript_vectors --test group_event_vectors` and `cargo test -p syna-server --test bans --test owner_transfer` — all passed. Android JVM tests were not run and no emulator was used.
- **Ranking:** P0 = security/privacy/data-loss; P1 = correctness/robustness or a concrete abuse path; P2 = hardening/UX trust. “Confirmed” means the code path is present; “code-confirmed” means it was not reproduced against a live client/server pair.

## Summary

| ID | Severity | Finding | Status |
|---|---|---|---|
| F1 | **P0** | Any group member can bypass owner-only MLS membership control by labeling a commit as an application message | Confirmed by code |
| F2 | **P1** | Group burn is not applied to group attachments/voice; retrying a group burn message also drops burn | Confirmed by code |
| F3 | **P1** | Banning a group owner strands the group: the banned owner cannot authenticate and no one else can manage it | Confirmed by code |
| F4 | **P1** | MLS group log and KeyPackage upload have no quota/retention/rate bound; a member can exhaust server disk | Confirmed by code |
| F5 | **P1** | Hot backup can silently omit TLS/blobs, has no integrity/durability check, and can recurse into itself | Confirmed by code |
| F6 | **P1** | Ban is authentication-only: group membership, queued envelopes, and group ciphertext delivery survive it | Confirmed behavior; policy decision |
| F7 | P2 | Incoming burn messages never use the 24-hour fallback; docs say they do | Confirmed; docs mismatch |
| F8 | P2 | Burn expiry is not enforced by home preview/search/media filters; only a periodic purge removes it | Confirmed; bounded window |
| F9 | P2 | `/v1/auth` reveals ban/registration state before signature verification and is not rate-limited before signature | Confirmed by ordering |
| F10 | P2 | Profile fan-out re-sends to hidden/blocked contacts, retries permanent failures forever, and does not sync inactive servers | Confirmed by code |
| F11 | P2 | Notification reconciliation state is memory-only; sender names can survive process death and a privacy-mode change | Code-confirmed; OS lifecycle dependent |
| F12 | P2 | TLS pin rotation has no in-app recovery; backup without TLS turns this into a permanent client lockout | Confirmed known limitation |
| F13 | P2 | Restore is a manual file replacement with no token/ban revocation or backup verification contract | Confirmed; design limitation |

---

## Findings

### F1 — P0: MLS commit authorization is bypassed by the client-supplied `kind`

**Locations:** `server/src/api.rs:2296-2360`, `server/src/store.rs:2577-2597`, `core/src/mls.rs:366-371` and `:595-603`, `android/app/src/main/java/com/syna/app/data/SynaRepository.kt:4549-4678`.

**Scenario.** A normal member (not the group owner) uses its own MLS state to create a valid Commit — for example `remove_members(victim)` — and POSTs it to `/v1/groups/{gid}/messages` with `"kind": "application"`. The server authorizes only that the caller is a current member; it checks `kind == "commit"` or `"welcome"` for the owner-only rule. It never parses the MLS content type, so the request is accepted and appended as an application row. Every client then calls `handle.processMessageForGroup` for that row. A valid Commit is merged, `processed.epochAdvanced` is true, and the local MLS epoch is advanced even though `processed.application` is null. The server-side signed group state and `group_members` mirror are not updated.

**Impact.** The owner-only membership boundary is not cryptographically enforced. Any member can remove another member (including the owner), force epoch changes, split the signed roster from the MLS roster, lock members out, and make the group appear unmanageable. There is no special precondition: a normal authenticated group member is enough. This is the most serious finding in this review.

**Evidence.**
- `server/src/api.rs:2356-2360`: the owner check is gated on the untrusted JSON `kind`.
- `core/src/mls.rs:366-371` explicitly says: “Any group member can create a removal commit; OpenMLS does not enforce an owner or administrator role, so callers must authorize the request.”
- `core/src/mls.rs:595-603`: `StagedCommitMessage` is merged and returns `sender: None`; the client cannot compare the committer before the state change.
- `android/.../SynaRepository.kt:4665-4677`: any `epochAdvanced` from the `"application"` branch is accepted.
- `server/tests/mls.rs:1327-1370` tests only the metadata path (`kind: "commit"`); it does not test a real commit mislabeled as an application. This is a false-confidence test for this boundary.

**Minimal fix direction.** Do not authorize MLS handshakes from the JSON `kind` alone. Defense in depth:
1. Server: parse the outer MLS message and require its content type to match `kind` (commit/welcome/proposal/application); reject mismatches. This can be a small helper in `core` used by the server and does not require group secrets.
2. Client/core: expose the MLS-authenticated committer for `StagedCommitMessage` and have `process_message_for_group` reject a commit before merge unless the committer is the signed group owner. Reject non-owner proposals under the v1 owner-managed policy as well.
3. Add a test that submits a real non-owner Remove commit with `kind: "application"` and asserts no client advances its epoch.

---

### F2 — P1: Group burn does not cover group attachments/voice, and retry drops burn

**Locations:** `android/app/src/main/java/com/syna/app/data/SynaRepository.kt:1924-1940`, `:2112-2154`; `android/app/src/main/java/com/syna/app/data/Models.kt:484-491`; `docs/group-burn.md:36-38`.

**Scenario.** A user selects burn-after-reading in a group and sends an image, file, or voice note. `sendAttachmentBytesLocked` builds the group `MessageBody` with `burnAfterReadMs = null` when `groupIdHex != null` (`:1936-1940`). The sender’s local row still gets `burnAfterReadMs = burnMsFor(group)` through `fanOutGroupBodyLocked`, so the sender’s UI believes burn is on. Recipients decode `burnAfterReadMs == 0`; `markGroupBurnVisible` never starts a timer. The recipient retains the attachment message and local attachment file indefinitely unless a disappearing TTL or manual clear applies.

The same loss occurs on retry: the group text branch and the group attachment branch pass `null` for burn (`:2121-2122`, `:2144-2145`) even though `originalBurnMs` was read at `:2112`. A failed group burn message that is retried is sent without burn and is stored locally with the current group setting rather than the original.

**Impact.** A photo, file, voice note, or retried text message that the user explicitly marked burn-after-reading remains on other devices. This directly contradicts `docs/group-burn.md` (“Burn is composable with attachments and voice notes”) and the UI copy.

**Evidence.** The FFI supports burn on attachments (`ffi/src/lib.rs:2488-2505` decodes `burn_after_read_ms = 30_000`); only the Android group call path nulls it. There is no JVM/integration test that sends a group attachment and asserts the received body’s burn value.

**Minimal fix direction.** Pass `burnMsFor(peerIdHex)` in the group branch of `encodeAttachmentMessage` (it is already the group key) and pass `originalBurnMs` in both group retry branches. Add tests that decode the MLS group body for attachment/voice/retry and assert `burnAfterReadMs` is preserved.

---

### F3 — P1: Banning a group owner strands the group

**Locations:** `server/src/store.rs:1559-1594`, `server/src/api.rs:2356-2360`, `server/src/api.rs:2658-2677`, `server/src/api.rs:2814-2920`; `server/tests/bans.rs:634-696`.

**Scenario.** The server owner bans a member who is the owner of an MLS group. `ban_identity` inserts the ban and deletes tokens, but deliberately leaves `identities` and `group_members` intact. The banned group owner can no longer authenticate. Group update/remove/rename requires the previous signed owner and an owner-authenticated MLS commit/welcome; other members get `403`. `leave_group` refuses an owner leaving while other members exist. The group therefore cannot be managed or deleted, and its log remains.

**Impact.** A moderation action can permanently brick a group, strand its members, and retain its ciphertext/log. If the ban is later lifted, the group comes back with the banned owner still in control. This is a concrete availability/data-retention problem, not just UX.

**Evidence.** The ban test asserts the group membership row is intentionally retained; the ban UI only says “It does not remove group membership; remove the member first if needed.” Removing a group owner is exactly the operation that requires the owner’s cooperation.

**Minimal fix direction.** In `ban_identity` (inside the transaction), reject the ban when the target owns any group, with a distinct error such as `group_owner_cannot_be_banned` and a UI action to remove/delete the group first. Alternatively, require an explicit group-ownership handoff, but group ownership transfer is not available in v1. Add a test that bans a group owner and asserts either a conflict or a defined recovery.

---

### F4 — P1: Unbounded, unrated MLS group log and KeyPackage storage

**Locations:** `server/src/store.rs:32`, `:44`, `:2577-2597`, `:2721-2740`, `:2793`; `server/src/api.rs:2296-2360`, `:2441-2492`.

**Scenario.** Any authenticated group member can POST up to 1 MiB of MLS ciphertext to `/v1/groups/{gid}/messages`. `post_group_message` does not call `check_send_rate`, and `append_group_message` has no per-group row/byte cap and no TTL. A member can create many groups (no group quota) and fill each log. Separately, `PUT /v1/mls/keypackages` accepts up to 1 MiB per request with no upload rate limit and no per-identity live-package cap; packages expire after 30 days, and used rows are only removed when they expire (`sweep_expired_key_packages` deletes at most 256 per upload/fetch).

**Impact.** Disk exhaustion by any member, with a serialized SQLite write path; the server has no group-log GC even after a group becomes unmanageable (F3). For a 2-user self-hosted relay this is still an insider/compromised-token DoS; for a 50-member group it is a straightforward resource attack. The 1 MiB limit bounds one request, not total storage.

**Evidence.** `append_group_message` inserts and advances `next_group_seq` with no quota check. `store_key_packages` only checks the size/shape of one batch. There is no `check_send_rate` on the group post path, unlike `/v1/envelopes` (`server/src/api.rs:2214`).

**Minimal fix direction.** Add per-group and per-identity byte/row budgets (reject with `507`/`409`), a per-identity group count cap, and reuse the existing per-identity send bucket for group posts. Add a per-identity live KeyPackage cap and an upload rate limit; delete `used_at` rows after a short grace period. Add load tests that attempt the cap and assert a bounded DB size.

---

### F5 — P1: Hot backup can be silently incomplete and is not integrity-checked or fsynced

**Locations:** `server/src/backup.rs:52-97`, `:108-124`, `:127-151`; `server/src/main.rs:27-44`; `server-gui/src/main/kotlin/dev/syna/servergui/core/BackupRunner.kt:284-309`; `docs/backup.md:22-43`.

**Scenario / impact.**
- **Silent TLS omission.** Backup mode passes `Some(tls_dir)` when TLS is enabled, but `create_backup` filters with `is_dir()` (`backup.rs:84`). If the directory is missing, the backup succeeds, exits 0, and prints `TLS included: false`; if the directory exists but the key is missing, it still reports TLS included. `BackupRunner` treats exit 0 as success. Restoring either backup creates/rotates TLS material, so every client pin fails and clients have no re-pin path (F12).
- **Symlinked TLS key.** `copy_tree` copies only `file_type.is_file()`; symlinks are skipped. Let’s Encrypt-style `privkey.pem`/`fullchain.pem` symlinks therefore make `included_tls` true while the private key is absent.
- **Missing blobs/avatars.** Missing directories silently produce `blobs: 0`/`avatars: 0`; the manifest contains only counts, not a file list or hashes. A successful-looking backup can omit data referenced by the DB.
- **Not a consistent point in time.** The DB is snapshotted first (`:68-72`), then blob/avatar/TLS trees are copied. Concurrent avatar replacement or blob GC can delete/replace a file after the DB snapshot; the backup then references a file that is missing or contains different bytes. `docs/backup.md` calls this a hot backup but only the SQLite side is consistent.
- **No durability check.** There is no `sync_all`/directory fsync, no DB integrity check, and no manifest hash. A power loss after “Backup written” can leave a truncated file set.
- **Recursive destination.** If `SYNA_BACKUP_DIR` is inside `SYNA_BLOBS`, `SYNA_AVATARS`, or `SYNA_TLS_DIR`, `copy_tree` sees the newly created destination as a source subdirectory and recurses (each level copies the prior tree). This can fill the disk. The GUI chooser does not reject this.
- **Permissions are good when finished** (700/600, `:127-151`), but they are applied after creation/copy; a backup on a filesystem that ignores mode bits is weaker than the docs imply.
- **TLS key exposure is intentional but high impact.** The copied `tls/` tree includes the private key unencrypted; 0600/0700 protects it only while the host/volume permissions hold. A stolen backup gives full server impersonation. `docs/backup.md:26-28` and the Server GUI warn about this, so this is an accepted v1 design risk rather than a hidden bug; the checksum/encryption gap is the part that should be closed.

**Evidence and test gap.** `server/src/backup.rs:163-213` tests only “copies files” and “rejects a non-empty destination”; it does not test permissions, TLS inclusion, symlinks, partial failure, fsync, or destination-inside-source. `BackupRunner` only removes an empty destination on failure (`:303-309`), so a failed/timed-out backup leaves a partial folder that looks like a backup; its default timeout is 120 s (`BackupRunner.kt:322`), which large data directories can exceed.

**Minimal fix direction.** Fail closed if TLS is enabled but the TLS directory/key is missing; reject destination paths under any source tree; include a schema version and per-tree file list + SHA-256 in `backup.json`; fsync the DB and files; take the file snapshot with a quiesce or at least record/verify a manifest. Make the GUI require `included_tls` when TLS is configured and verify the manifest before reporting success.

---

### F6 — P1: Ban is authentication-only; group ciphertext delivery survives it

**Locations:** `server/src/store.rs:1559-1594`, `server/src/api.rs:2205-2245`, `server/src/store.rs:2605-2625`, `android/app/src/main/java/com/syna/app/ui/SettingsSheets.kt:1307-1312`.

**Scenario.** A banned member remains in `group_members`. Other members can continue posting group messages; the group log keeps the ciphertext; the banned member’s mailbox can still receive 1:1 envelopes (`send_envelope` only checks `mailbox_exists`). After unban the client can fetch the backlog and read messages sent during the ban. Existing `/v1/events` sockets are not closed on ban; they only carry sequence notifications, not ciphertext, but they continue to leak activity metadata during the ban.

**Impact.** If the operator intends a ban as “stop this person from seeing the group,” it does not. The UI correctly says membership is not removed, but it does not explain that queued 1:1 envelopes (30-day TTL, `store.rs:22`) and group history remain accessible until unban/removal. The M0 server design also promises “stop delivery, purge queued envelopes after 7 days” (`docs/server.md:1151-1153`), which the shipped code does not implement.

**Minimal fix direction.** Make the policy explicit and testable. For a hard cutoff: delete/deny queued envelopes to the banned mailbox, exclude banned IDs from group event fan-out, and close/refuse event sockets on ban. If membership removal is required, keep the current additive behavior but document “unban restores the backlog” in the ban sheet and server docs, and add a test that sends a message during a ban and verifies the intended result.

---

### F7 — P2: Incoming burn messages never use the 24-hour fallback

**Locations:** `android/app/src/main/java/com/syna/app/data/Models.kt:484-491`; `docs/group-burn.md:32-35`; `android/app/src/test/java/com/syna/app/data/ModelsTest.kt:123-137`.

**Scenario.** `ChatMessage.burnFallbackExpired` requires `outgoing && burnAfterReadMs > 0 && expiresAt == 0 && now - timestamp >= 24h`. An incoming group burn message that is never rendered has `expiresAt == 0` and is never purged by `purgeExpiredMessagesLocked` (`SynaRepository.kt:2524-2541`). It stays in the local DB and attachment cache indefinitely. The JVM test explicitly asserts that incoming messages do not fall back, while `docs/group-burn.md` says the fallback covers “members who never open the group.”

**Impact.** A recipient who never opens the group retains a message the sender believes is bounded by 24 hours. The sender’s copy does delete, so this is a local-recipient retention/privacy mismatch, not a relay guarantee.

**Minimal fix direction.** Either extend the predicate to incoming messages with a receipt-independent fallback (and update the test), or change the doc/UI to say “never-opened messages remain until manual clear.” Add a test for an unopened incoming group burn message at 24h.

---

### F8 — P2: Burn expiry is not a hard invariant in Home, search, or media indexes

**Locations:** `android/app/src/main/java/com/syna/app/data/Models.kt:441-442`, `android/app/src/main/java/com/syna/app/data/Search.kt:19-45`, `android/app/src/main/java/com/syna/app/ui/MediaIndex.kt:17-28`, `android/app/src/main/java/com/syna/app/data/SynaRepository.kt:2524-2541`, `android/app/src/main/java/com/syna/app/ui/GroupChatScreen.kt:933`.

**Scenario.** `messagesFor`, `searchMessages`, `imageAttachments`, `fileAttachments`, and `extractLinks` look only at `state.messages`; none filter `expiresAt` or `burnFallbackExpired`. Purging is driven by the 700 ms chat/group loops and by `pollOnceLocked` every 2.5 s (5 s offline). When the user is on Home, in Search, or in Group Info, the chat/group body is not composed, so the 700 ms loop is not running. A burn/disappearing text, link, image, or file can remain searchable/visible until the next poll, and a materialized media thumbnail can stay on screen in Group Info during that window.

**Impact.** Bounded (typically ≤2.5 s, longer if polling is blocked), but it breaks the simple “after the timer it is gone” expectation. The doc’s “chat-info media list does not start the timer” is consistent with this design, but it still leaves an expired item visible until the next poll. It is not a server leak; the recipient device is the source.

**Minimal fix direction.** Filter `expiresAt`/fallback in `messagesFor`, `searchMessages`, and the media index helpers, and make one lifecycle-aware sweep (not a per-screen loop) authoritative. Add a unit test that searches and builds a media index for an expired message and gets no result.

---

### F9 — P2: `/v1/auth` leaks ban/registration state before signature verification and is unrated before it

**Locations:** `server/src/api.rs:1899-1928`, `:1957-1958`, `:3165`.

**Scenario.** `authenticate` parses the request, then calls `is_banned(syna_id)` before loading the bundle or verifying the signature. With a syntactically valid body (any 32-byte nonces, any 64-byte signature, and the public TLS exporter from `/v1/server`), an unauthenticated caller can distinguish:
- banned ID → `403 {"code":"banned"}`;
- registered unbanned ID → `401` “invalid auth signature” (bundle exists);
- unknown ID → `401` “unknown identity” (no bundle).

`check_auth_rate` runs only after the signature verifies, so this probe path also bypasses the auth token bucket and serializes DB work under the global SQLite mutex. Reasons are not exposed; only status and registration are.

**Impact.** Owner-only ban metadata and registration state are observable by anyone who knows or guesses a Syna ID. The setup path deliberately requires a verified bundle “so a forged Syna ID cannot probe the ban list” (`api.rs:1318-1342`); `/v1/auth` lacks that protection. It also gives an unauthenticated DB-rate DoS path. IDs are 128-bit, so guessing is not practical; knowing a target ID is common in a small-circle deployment.

**Minimal fix direction.** Move the ban check after the bundle/signature check, or return the same generic 401 for pre-auth banned/unknown IDs while preserving the stable `banned` response only after proof of key possession. Apply a cheap per-IP/global rate limit before any DB lookup. Add tests for banned/unknown/known probes.

---

### F10 — P2: Profile fan-out re-sends to hidden/blocked contacts, retries permanent failures, and misses inactive servers

**Locations:** `android/app/src/main/java/com/syna/app/data/SynaRepository.kt:505-529`, `:3567-3611`, `:2394-2408`, `:2543-2568`, `:791-819`; `android/app/src/main/java/com/syna/app/data/Models.kt:427-438`.

**Scenario / impact.**
- **Hidden contacts.** `applyProfileIdentityLocked` queues every `sessions` peer with `contactFor(it) != null`; `contactFor` includes `hidden` contacts. `deleteContact` clears the queue once, but the next profile change re-adds the hidden peer and sends a new display name/avatar. A deleted contact still receives your profile updates.
- **Blocked contacts.** `setBlocked` does not remove `pendingProfilePeers`, and the fan-out does not check `blockedPeerIds`. Changing a name/avatar after blocking someone still sends them an encrypted profile update.
- **Permanent failures.** `sendProfileUpdatesLocked` treats every `sendEnvelope` exception as “try later”; a 404 (deleted peer) or 403 (banned) stays queued forever, re-encrypting and sending on every poll. The comment says “retry from the persisted advanced state,” but there is no terminal state.
- **Server switching.** A profile change is applied only while a server is active. `switchServer` restores the inactive snapshot’s old prekey bundle and does not call `syncProfileLocked`; the inactive server’s contacts keep the old signed profile until a change happens while that server is active. `syncProfilePending` is per-server (`Models.kt:208`, `:373`), so a globally changed identity is not propagated on switch.

**Evidence.** The only profile-queue test (`ModelsTest.kt:209-231`) is a serialization/round-trip test; it does not exercise contact deletion, block, retry, or server switching.

**Minimal fix direction.** Filter `!it.hidden && it !in current.blockedPeerIds` before enqueueing/sending; on a permanent 4xx response, remove the peer and surface a notice; when the profile changes, mark every saved server snapshot `profileSyncPending = true` and queue its contact sessions, and sync on switch. Extend `SynaRepository` tests (or a small pure policy) for these cases.

---

### F11 — P2: Notification reconciliation is memory-only; stale children/summaries survive process death

**Locations:** `android/app/src/main/java/com/syna/app/SynaDeliveryService.kt:65-80`, `:98-145`, `:267-323`, `:426-443`; `android/app/src/main/java/com/syna/app/data/NotificationSelector.kt:304-332`.

**Scenario.** `activeMessageNotifications`, `summaryServerIds`, and `postedSummaryContents` are in-memory maps. When the service process is killed and recreated, `onCreate` does not clear or enumerate existing notifications. `seenMessageKeys` is persisted, so old messages are not re-selected; `reconcileMessageNotifications` iterates the empty map and `planNotificationSummaries` gets an empty `previousSummaryServerIds`. Existing child/summary notifications from before the kill remain in the shade.

**Impact.** After a restart, a conversation that was read/removed or a server that was removed can still show a stale child with a sender/group name. If the user enabled `hideNotificationDetails` while the service was dead, the old unredacted notification remains until manually dismissed. The same applies to a muted/read conversation. This is a privacy-mode trust issue, not a message-content leak (the content text is already name-only).

**Minimal fix direction.** Persist the active notification metadata (id, server, conversation, hideDetails) or query `NotificationManager.getActiveNotifications()` on startup, then cancel IDs in the message range and rebuild. Add an instrumentation test that kills/restarts the service with a notification present and toggles privacy mode/server removal.

---

### F12 — P2: TLS pin rotation has no recovery; a backup without TLS is a permanent client lockout

**Locations:** `android/app/src/main/java/com/syna/app/data/SynaApi.kt:832-853`, `android/app/src/main/java/com/syna/app/data/SynaRepository.kt:3674-3760`; `docs/deployment.md:122-129`; `docs/reviews/2026-12-01-ux-review.md:68-69`.

**Scenario.** The client pins the leaf certificate SHA-256 and rejects a changed certificate. A normal certificate renewal (especially ACME without the same key) changes the pin. There is no in-app old/new fingerprint review or re-pin; the docs say re-onboarding is required and that it wipes the local identity. If a server backup omitted the TLS key (F5), restoring it generates a new certificate and every already-paired client is locked out the same way. Server identity changes are correctly fail-closed; the recovery path for a legitimate change is the problem.

**Impact.** A routine server operation can strand all clients and force identity/data loss. The security behavior (no silent pin change) is correct; the UX and backup path make it destructive.

**Minimal fix direction.** Add a blocking security screen that shows old/new server ID/fingerprint, verifies the new certificate with the signed server hello and same server identity, and requires explicit confirmation before updating the pin. Ensure backup/restore preserves and verifies the TLS key so restore does not trigger the screen. This is already a P0 UX item; it should be treated as a security recovery requirement too.

---

### F13 — P2: Restore is an unverified file replacement; tokens and bans come back with the snapshot

**Locations:** `docs/backup.md:39-43`; `server/src/backup.rs:91-97`; `server/src/main.rs:27-44`; `docs/server.md:1208-1217` (target design).

**Scenario.** There is no restore command. An operator replaces `syna.db`, `tls/`, `blobs/`, and `avatars/` manually. The DB snapshot contains the `tokens` table and `bans` rows. Restoring within the 24-hour token lifetime keeps old token digests valid; an attacker holding a pre-backup raw token can still authenticate. Restoring an older backup removes bans created after the snapshot, potentially reviving a banned identity. The manifest has no file list, hashes, schema version, or server identity, so the operator cannot verify that the four trees belong together. `docs/server.md:1213-1215` says restore should revoke sessions/tokens and regenerate the admin token; the shipped manual path does not.

**Impact.** A restore can silently undo moderation and session revocation, and can combine a DB with the wrong TLS/blob set. This is a rollback/policy problem inherent to backups, but the current manifest gives no way to detect it.

**Minimal fix direction.** Add a restore helper that verifies manifest hashes/schema/identity, rejects mixed trees, revokes tokens/setup tokens, regenerates the admin token, and reports which bans/identities were resurrected. At minimum, document the token/ban rollback explicitly and add a post-restore checklist.

---

## Speculative / not counted as findings

- **Notification ID collisions.** `notificationIdFor`/`notificationSummaryIdFor` use 32 bits of SHA-256 (`NotificationSelector.kt:73-104`). A collision would merge/overwrite two conversations or summaries, but the birthday probability is low at realistic counts and no collision was reproduced; treat this as a hardening note, not a present vulnerability.
- **Backup DB/file race.** The ordering issue in F5 is code-confirmed, but the window requires a concurrent avatar replacement/blob GC during the copy; it was not reproduced with a live server.
- **Group epoch replay/poison.** The server stores `request.epoch` without validating it against the group mirror (`store.rs:2577-2597`). Clients reject impossible epochs and skip a poison message after three attempts (`SynaRepository.kt:4684-4698`), so the demonstrated impact is log growth/noise rather than a state break; the owner-commit bypass (F1) is the confirmed security issue.

---

## Test gaps and false confidence

- **KAT coverage is primitives/transcripts, not the Syna wire protocol.** `core/tests/vectors.rs` and `core/tests/transcript_vectors.rs` correctly hard-code RFC 8032/7748/NIST GCM and transcript values, and the group-event vectors are real fixed bytes. But there is no KAT for the session KDF labels, ratchet message key/nonce derivation, envelope header/AAD, `MessageBody` (including group attachment burn), or MLS wire format. A change in a Syna-specific domain separator or group encoding would pass every vector and every same-code round-trip test.
- **`server/tests/mls.rs:1327-1370` only tests the untrusted `kind` metadata**, not a real MLS commit. It gives false confidence in the owner-only policy (F1).
- **`ModelsTest.kt:123-137` explicitly asserts incoming burn never falls back**, codifying F7 while the doc says the opposite.
- **Burn tests are limited to `burnFallbackExpired` and a manual two-emulator note.** There is no automated test for `markGroupBurnVisible`, visibility gating, process death, attachment/voice burn, retry, or media/search indexing. `docs/group-burn.md:65-72` admits several remain to cover; F2 is an additional untested case.
- **Ban tests cover auth, admission, token deletion, idempotence, and self-ban well**, but not concurrency with registration/auth, delivery/backlog behavior (F6), or a group-owner target (F3). `ban_does_not_delete_identity_or_group_membership` intentionally locks in current behavior without asserting a delivery policy.
- **Notification tests are pure-function tests.** `NotificationSelectorTest` covers IDs/keys/summaries and bounded dedupe, but not `SynaDeliveryService` restart, dismissal, permission changes, or actual `NotificationManager` state (F11).
- **Backup tests only cover the happy path and non-empty destination** (`server/src/backup.rs:163-213`); permissions, TLS, symlinks, partial failure, fsync, and recursive destinations are untested (F5).
- **Profile-queue tests only cover serialization/round-trip** (`ModelsTest.kt:209-231`); contact deletion, block, permanent errors, and server switching are untested (F10).
- **Session resilience tests are useful but self-referential** when they compare `to_state_bytes()` before/after; they prove deterministic serialization and no mutation, not interoperability. `mls_load.rs` uses OpenMLS on both sides; it is not an interop vector.

## What is solid

- **Ban enforcement on the server is careful.** `authenticate_bearer` rechecks the ban on every request (`api.rs:3151-3170`), setup and redeem check before code/registration state (`:1335`, `:1420`, `:1773`), and `insert_identity` rechecks inside the registration transaction (`store.rs:682-684`). Owner self-ban is rejected in both API and store. Tokens are stored as SHA-256 digests, ban deletes them, and the owner-transfer target cannot be banned/self/unknown (`store.rs:927-976`). `/v1/me` and the Android role refresh are implemented, including after owner transfer.
- **The signed group-state path is well defended.** Create/update/leave verify the owner signature, previous hash, epoch/revision progression, member event application, and group-avatar ownership. Group fetch/read requires membership; a non-member can read only its own Welcome. The MLS log has idempotency by client message ID and sender membership on fetch.
- **Profile version rollback is rejected on both sides.** `put_prekeys` rejects a lower `profile_version` (`api.rs:2019-2025`) and `upsertContactLocked` rejects a lower contact version (`SynaRepository.kt:5008-5018`); duplicate equal-version profile updates are therefore idempotent rather than a downgrade.
- **Core cryptography and canonical encoding are in good shape.** The CBOR decoder rejects trailing bytes, duplicate keys, non-shortest integers, and unsorted maps; RFC KATs and transcript/group-event KATs pass; the ratchet now has prepared/atomic state tests and used-ratchet-public bounds (`session_resilience.rs`).
- **Backup permissions and path handling are mostly sound.** Destination must be new/empty, files are 0600 and directories 0700, `copy_tree` does not follow symlinks (no traversal), and the backup is not exposed over HTTP. The remaining issues are completeness/durability (F5), not a remote path traversal.
- **Android transport and local storage are much stronger than the M0 design.** TLS 1.3 is pinned to the certificate and bound to the signed server hello, cleartext is disabled, `FLAG_SECURE` is set, app backup is disabled, state is Keystore AES-GCM, and local attachments are encrypted at rest with Keystore. Server identity changes fail closed.
- **Notification content privacy is good.** Message notifications contain only a sender/group name and cached avatar; `hideNotificationDetails` switches to “Syna”/“New message” with `VISIBILITY_SECRET`; IDs/group keys are hashed and per-server; the dedupe set is bounded and persisted; the permission check exists.
- **MLS 50-member behavior is exercised.** `mls_load.rs` covers additions/removals, replacement churn, snapshots, and decryption; the server has 50-member log pagination tests. The main gap is policy/storage (F1/F4), not the 50-member happy path.

## Three highest-value fixes for the next cycle

1. **Close the MLS commit-authorization bypass (F1).** Make the server verify the MLS content type against `kind` and enforce owner-only commits/welcomes, and make the core/client refuse a commit whose MLS-authenticated committer is not the signed group owner before merging. Add a real mislabeled-commit test; do not rely on `server/tests/mls.rs:1327`.
2. **Make group burn match the promise (F2, with F7/F8 tests).** Encode `burnAfterReadMs` for group attachments/voice and preserve it on retry; decide and implement the never-opened incoming fallback; filter expired rows in search/media/home. Add an end-to-end group attachment burn test.
3. **Make server durability and storage fail closed (F4/F5).** Add per-group/per-identity MLS log and KeyPackage caps plus a group-post rate limit, and make backup reject missing TLS/blobs/symlinked keys, verify a manifest, fsync, and refuse destinations inside a source tree. In the same pass, reject bans that would strand a group owner (F3) and document the unban/backlog policy (F6).

*Read-only review; all references are to the current working tree. No code, tests, or existing docs were changed.*

---

## Remediation status (same day)

| Finding | Status | What changed |
|---|---|---|
| F1 MLS commit authorization | **Fixed client-side** | `process_message_for_group_authorized` rejects a Commit whose MLS committer is not the signed owner before merge; Android passes the owner ID. Relay remains unable to inspect encrypted private content types; documented in `docs/mls.md` and the server test comment. |
| F2 group attachment/voice/retry burn | **Fixed** | Group attachment bodies now encode `burnAfterReadMs`; both retry branches preserve the original burn value. Two-emulator image E2E: recipient copy disappeared after ~8 s, sender copy remained. |
| F3 banning a group owner | **Fixed** | `ban_identity` rejects any identity owning a group with `409 group_owner_cannot_be_banned`; API/android copy updated and a server test added. |
| F4 group log/KeyPackage storage | **Partially fixed** | Group posts and KeyPackage uploads use the send bucket; per-group 10,000-row/256 MiB caps; per-identity 1,000 live KeyPackage cap. Retention, per-identity group caps, and KeyPackage upload-specific buckets remain open. |
| F5 backup fail-closed | **Partially fixed** | Missing TLS key/cert, symlinks/special files, and destinations inside source trees fail; DB/files fsync; manifest records database SHA-256. Full file-list hashing, snapshot quiescing, and a restore verifier remain open. |
| F6 ban delivery policy | **Documented** | Ban sheet and backup docs state that queued 1:1 envelopes and group history survive until unban/removal. Hard cutoff remains a policy decision. |
| F7/F8 burn fallback and expired views | **Fixed** | Incoming group burn messages now use the 24 h fallback; `messagesFor`, unread/last-message, search, image/file/link media views filter expired rows. Three JVM tests added. |
| F9 auth ban probing | **Fixed** | Ban check moved after signature verification; unauthenticated probes no longer reveal ban state. Test covers invalid-signature versus valid banned auth. |
| F10 profile fan-out privacy | **Mostly fixed** | Hidden/blocked peers are not queued; block removes queued peers; permanent 4xx failures drop; profile changes mark all saved servers for sync. Remaining: no repository-level test for server switching. |
| F11 stale notifications after process death | **Fixed for startup** | The service cancels its own prior message/summary notifications on create and rebuilds from the current snapshot. Instrumentation coverage remains absent. |
| F12 TLS re-pin recovery | **Open** | Still no in-app old/new fingerprint review. |
| F13 restore token/ban rollback | **Documented** | `docs/backup.md` now requires manifest verification and token revocation before restart and warns about ban rollback; no restore helper yet. |
