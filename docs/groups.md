# Groups v1 (Rust backend)

Groups v1 use pairwise fan-out over existing 1:1 sessions. The server stores a
signed membership mirror for sync/routing and never stores group message
plaintext. There is no group key, sender key, or message storage in v1. The M1
implementation adds server-side invite links and a pending join-request queue
(below), but membership still changes only through the signed add/MLS path.

**M1 implementation note.** This document describes the legacy pairwise group
path and the signed membership mirror still used for sync/routing. New M1 groups
use MLS (`mls.md`), and their application plaintext is raw canonical
`MessageBody` bytes; the sender-signed `GroupMessage`/`body_hash` wrapper in
`protocol.md` §7 is not implemented on either path. Membership
`GroupEvent`/`SignedGroupState` signatures below are implemented.

## Wire objects

All protocol objects are canonical CBOR maps with integer keys. Hex is lowercase
and fixed-length. Base64 values are base64url without padding.

### GroupMembership

```text
{
  1: version: u64,          ; 1
  2: group_id: bstr16,
  3: name: tstr,            ; 1..64 scalars, <=256 bytes, no controls/bidi
  4: epoch: u64,
  5: members: [GroupMember],; sorted strictly by Syna ID
  6: created_at: u64,       ; Unix ms
  7: updated_at: u64,       ; Unix ms, >= created_at
  8: revision: u64,
  9: avatar_id: bstr16,     ; optional, paired with key 10
  10: avatar_hash: bstr32   ; optional, paired with key 9
}

GroupMember = {
  1: syna_id: bstr16,
  2: role: u64,             ; 1 owner, 2 admin, 3 member
  3: joined_at: u64
}
```

Exactly one member is the owner. The member list is non-empty, contains no
duplicate IDs, and holds at most 256 members.

`membership_hash = SHA-256(DS("Syna/v0.1/group-membership",
canonical_cbor({1: group_id, 2: epoch, 3: revision, 4: members})))`.

### SignedGroupState

```text
{
  1: membership: GroupMembership,
  2: signature: bstr64
}
```

`signature = Ed25519.Sign(signer_ik,
DS("Syna/v0.1/group-state", canonical_cbor(GroupMembership)))`.

Normal owner updates are signed by the owner and accepted only when the
signature verifies against the public key whose Syna ID is the state's owner.
Three transitions are exceptions:

- A member-initiated leave successor is signed by the leaving member and bound
  to the leave event by `GroupUpdate::verify_leave`.
- An admin-managed successor (add/remove ordinary member, rename, or avatar)
  keeps the signed owner unchanged but is signed by the acting admin with
  `SignedGroupState::sign_admin`. `GroupUpdate::verify_admin` checks both
  signatures against that admin key, requires the actor to be an admin in the
  previous state, requires the action to be one an admin may perform, requires
  the successor to keep the previous owner, and checks that applying the event
  yields exactly the successor state. A member who was added by an admin has no
  earlier local state and uses a bootstrap check instead: both signatures must
  verify against the admin key, the action must be delegated, the signer must
  be an admin in the successor, and the event must name the successor's group,
  epoch, and revision. Normal owner-state verification still rejects an
  admin-signed state.
- An ownership-transfer successor is signed by the outgoing owner and bound to
  the transfer event by `GroupUpdate::verify_transfer`. That verifier checks
  both signatures against the previous owner key, requires the event actor to
  be the previous state's owner, requires the target to be a different current
  member, checks that applying the event yields exactly the successor state,
  and requires the outgoing owner to be admin and the target to be owner.
  Normal owner-state verification is never relaxed: a transfer successor fails
  `SignedGroupState::verify` for both the old and new owner keys.

### GroupEvent

```text
{
  1: version: u64,          ; 1
  2: group_id: bstr16,
  3: epoch: u64,
  4: revision: u64,
  5: action: u64,           ; 1 create, 2 add, 3 remove, 4 update-name,
                            ; 5 update-avatar, 6 leave, 7 transfer-owner,
                            ; 8 role-change
  6: actor: bstr16,
  7: member: bstr16 / null,
  8: role: u64 / null,      ; 1 owner, 2 admin, 3 member
                            ; role-change sets 2 or 3
  9: name: tstr / null,
  10: previous_hash: bstr32,
  11: timestamp: u64,
  12: signature: bstr64,
  13: avatar_id: bstr16,    ; optional for update-avatar
  14: avatar_hash: bstr32   ; optional for update-avatar; both absent = clear
}
```

`signature = Ed25519.Sign(actor_ik,
DS("Syna/v0.1/group-event", canonical_cbor(GroupEvent without key 12)))`.

Field rules:

| Action | member | role | name | previous_hash | epoch/revision |
|---|---|---|---|---|---|
| create | actor | owner | required | 32 zero bytes | initial values |
| add | target | admin/member | null | previous membership hash | previous + 1 |
| remove | target | null | null | previous membership hash | previous + 1 |
| update-name | null | null | required | previous membership hash | epoch unchanged or +1, revision + 1 |
| update-avatar | null | null | null | previous membership hash | epoch unchanged or +1, revision + 1; avatar both present or both absent (clear) |
| role-change | target | admin/member | null | previous membership hash | previous + 1 |
| transfer-owner | target | null | null | previous membership hash | previous + 1 |

The owner may sign every action (except self-`leave` while others remain). An
admin may sign `add` for an ordinary member, `remove` for an ordinary member,
`update-name`, and `update-avatar`; an admin cannot add or remove another admin,
remove the owner, change roles, or transfer ownership. Only the owner may sign
`role-change` and `transfer-owner`. `role-change` targets a current non-owner
member other than the actor and may set only `admin` or `member`; the owner is
created only by `transfer-owner`. `remove` cannot target the actor (use
`leave`) or the owner. Adding an existing member and changing a role to its
current value are rejected. Applying an event verifies its signature against
the event actor key, the actor's role for the action, and its `previous_hash`
against the current membership hash. `transfer-owner` additionally rejects a
target equal to the actor, requires the target to be a current member, demotes
the old owner to `admin`, and promotes the target to `owner`. Avatar-bearing
states and events omit keys 9/10/13/14 when absent, so pre-avatar bytes and
signatures remain unchanged.

## Server endpoints

All endpoints require `Authorization: Bearer <token>`.

### `POST /v1/groups`

Body:

```json
{
  "state": "<base64url SignedGroupState>",
  "event": "<base64url GroupEvent>" // optional create event
}
```

The caller must be the sole owner in the signed state. The state signature and
the optional create event are verified before insertion. Returns `200 OK`:

```json
{"group_id": "<32 lowercase hex>", "state": "<base64url>", "event": "<base64url latest signed GroupEvent>", "event_actor": "<lowercase hex actor>", "event_actor_public": "<64 lowercase hex chars>", "updated_at": 0}
```

### `GET /v1/groups/{group_id}`

Returns `200 OK` to a current member:

```json
{"group_id": "<hex>", "state": "<base64url latest canonical SignedGroupState>", "event": "<base64url latest signed GroupEvent>", "event_actor": "<lowercase hex actor>", "event_actor_public": "<64 lowercase hex chars>", "updated_at": 0}
```

`event` and `event_actor` identify the latest signed event that produced
`state`, including an admin-managed update, a member-signed leave event, or an
outgoing-owner-signed transfer. Clients use them to verify a non-owner
transition against their previous local state. For an admin update,
`event_actor_public` is the admin key that verifies both the event and successor
state; for a transfer it is the outgoing owner key. (`event_actor` is the
32-hex-character Syna ID; `event_actor_public` is the 64-hex-character Ed25519
signing key.) `event_actor_public` lets a client verify the event after the
actor's signed bundle has been deleted from the relay, without relying on a
local contact key. These fields are omitted when no event was supplied or
retained, such as legacy rows migrated before event storage; `state` is still
returned. A row migrated from a build that stored `event`/`event_actor` but not
the actor key omits only `event_actor_public`.

Returns `403 Forbidden` when the caller is authenticated but not a member, and
`404 Not Found` for an unknown group.

### `PUT /v1/groups/{group_id}`

`PUT /v1/groups/{group_id}` takes the same JSON body as create. It accepts
owner-signed ordinary updates, admin-signed member/name/avatar updates, and the
owner-signed transfer transition. The state signature and path group ID are
verified. `revision` must strictly increase, `epoch` must not decrease, and a
changed member list must increase `epoch`. A supplied event must verify, match
the submitted epoch/revision and path, match the stored membership hash in
`previous_hash`, and produce the submitted member list/name/avatar. The state
row and member role rows are replaced atomically, so a `role-change` takes
effect for later MLS commit/welcome authorization. Returns `204 No Content`.

For an admin update the caller must be the admin that signed the event and the
submitted state. The server verifies the event and successor state with the
caller's key using the dedicated admin transition, requires the signed owner to
stay unchanged, and applies the same core policy (no admin add/remove, no
removal of the owner, no role or ownership change). A plain member's PUT is
rejected. A stale predecessor hash returns `409 membership_changed`, and a
policy violation returns `403`.

A `transfer-owner` PUT remains owner-only. The caller must be the stored
state's owner, the event target must be a different current member, and the
submitted state must name that target as owner. The event and the successor
state are both verified with the caller's key using the dedicated transfer
transition; the target-signed ordinary state path is rejected. On success the
member mirror is replaced in the same transaction (`owner=2` for the outgoing
owner, `owner=1` for the target), so subsequent MLS commit/welcome checks use
the new owner role. Invalid, stale, replayed, or non-member transfers are
rejected before any mirror row changes. A `role-change` PUT is likewise
owner-only; admins cannot promote or demote anyone.

### `POST /v1/groups/{group_id}/leave`

Takes the same JSON body as create/update:

```json
{
  "state": "<base64url successor SignedGroupState>",
  "event": "<base64url signed leave GroupEvent>"
}
```

`event` is required and must be a signed self-leave event (`action = leave`,
`actor = member = caller`) whose `previous_hash` matches the current stored
membership hash. `state` must be the caller-signed successor state produced by
applying that event. The caller must be a current member. The server verifies
the event signature against the caller's identity document and verifies the
successor state and transition using the core leave rules.

An owner with other members remaining cannot leave; the server returns
`409 owner_transfer_required` (the core transition check also blocks it). After
a transfer, the outgoing owner is an admin and may leave; the new owner may
transfer again or remove the old admin like any other non-owner member.
Non-members, stale/replayed events, and wrong-epoch or wrong-revision events are
rejected without changing the mirror. Returns `204 No Content`.

The signed state and member mirror row update atomically. The caller's signing
public key is stored next to the leave event and returned as
`event_actor_public` by `GET /v1/groups/{group_id}`, so a remaining member can
verify the leave without fetching the departed actor's bundle (which may be
gone after account deletion). The terminal zero-member state produced by a sole
owner's leave is not retained: the group row, its member rows, pending group
avatar rows, and avatar files are deleted best-effort.

### `DELETE /v1/groups/{group_id}`

An owner-only shortcut for deleting a group when the caller is its sole member.
It skips the signed-state transition, so the owner can delete a group whose last
state was signed by a leaving member. Returns `204 No Content`; returns
`409 group_not_empty` if other members remain. The group row, member rows,
pending avatar rows, and avatar files are deleted.

### `GET /v1/groups`

Returns groups the caller belongs to:

```json
{"groups": [{"group_id": "<hex>", "name": "...", "epoch": 0, "revision": 0, "updated_at": 0}]}
```

### Group avatars

Group avatars are owner-uploaded server-visible metadata. The current M1
implementation embeds the avatar reference directly in the signed membership
state; it does not yet implement the separate `GroupProfile` object described in
the protocol design.

```
POST /v1/groups/{group_id}/avatars
  raw JPEG/PNG/WebP, 1 byte..2 MiB
  -> {"avatar_id": hex16, "avatar_hash": hex64, "mime": "image/jpeg"}

GET /v1/groups/{group_id}/avatars/{avatar_id}
  authenticated current group member -> image bytes
```

The upload endpoint accepts the owner or an admin. Fetch returns `404` to
non-members and to a member of a different group, so the endpoint is not a
membership or existence oracle. Uploads are container-sanitized before hashing
and storing: JPEG APP1/APP3–APP15/COM segments (EXIF, XMP, IPTC, comments),
PNG `eXIf`/`tEXt`/`zTXt`/`iTXt`/`tIME` chunks, and WebP `EXIF`/`XMP` chunks are
removed. Pixel data is copied without re-encoding. A file with no removable
metadata is stored byte-for-byte, so the returned `avatar_hash` is unchanged for
clients that already strip locally.

Upload does not delete the previous image; the old file is deleted only after a
signed state with action `update-avatar` commits the new reference. Clearing
uses a signed update-avatar event with both avatar fields absent. Clients verify
the image SHA-256 against the verified group state before displaying it.

**Metadata residual.** `groups.name`, `groups.avatar_id`, and the signed
membership bytes are relay-visible, and v1 does not encrypt the signed
`GroupMembership`. The mirror is required by the shipped wire format
(`GET /v1/groups` returns the name, and invite redemption returns it to a holder
of the code) and is not indexed. It is never written to logs (verbose group
lines carry only `log_id(group_id)`), never returned to a non-member, and only
the current value is kept in the mirror. Removing the plaintext name/avatar
mirror needs a protocol change and remains tracked as the remaining MET-08 item.

### Group invite links and join requests

A group invite is **not** a membership grant and does not carry a new encrypted
control message. The relay keeps a server-side invitation and a queue of join
requests. Redeeming a link only creates a pending request; the group owner or
an admin must approve it and then submit the normal signed membership update and
MLS commit/welcome. A link can therefore never bypass
`POST /v1/groups/{gid}/events` or the owner/admin MLS commit rules.

Only the current group owner or an admin may manage links or decide requests:

```
POST   /v1/groups/{gid}/invites                    (create; 10-char code)
GET    /v1/groups/{gid}/invites                    (list metadata; no code/hash)
DELETE /v1/groups/{gid}/invites/{invite_id}        (revoke)
GET    /v1/groups/{gid}/join-requests?status=pending|all&limit=N
POST   /v1/groups/{gid}/join-requests/{request_id}/approve
POST   /v1/groups/{gid}/join-requests/{request_id}/reject
```

Any authenticated relay member may redeem a link for a group they do not belong
to:

```
POST /v1/groups/{gid}/invites/redeem
{"code": "<10 Crockford characters>"}
-> {"group_id": "<hex>", "name": "...", "owner_id": "<hex>",
    "request_id": "<hex>", "status": "pending"}
```

The server verifies that the caller is a live relay member, that they are not
already in the group, and that the invite exists, is unexpired, unrevoked, and
has uses left. The `uses` increment and request insert share one immediate
transaction. A repeated redemption while a request is pending returns the same
request and does not spend another use.

Request states are `pending`, `approved`, `rejected`, and `expired`. At most one
pending request exists per group and identity. Requests whose invite expires or
is revoked become `expired` before listing or decision, so a manager cannot
approve a stale link's request. Repeating the same decision is idempotent; the
opposite decision returns `409 join_request_decided`. Approval only records the
deciding owner or admin in `decided_by`. Membership still requires that manager's
client to fetch a KeyPackage, add the member with the existing admin-or-owner
signed state, and deliver the Welcome. The approved request remains available
until the client completes that add, so a failed MLS add can be retried.

Link format (strict client parsing):

```
syna://group?v=1&h=<urlencoded-base-url>&fp=<tls-cert-sha256>&gid=<32hex>&c=<code>
```

`fp` is optional for local HTTP development. A client must compare `h` and `fp`
with the server it is already connected to before redeeming; it must never use
the link to switch servers or replace the stored TLS pin. Invite codes are
10 Crockford characters, TTL defaults to 7 days (1..30 accepted), and uses are
1..100. Codes are stored only as Argon2id digests with a per-invite salt, and
audit rows record invite/request identifiers and group IDs, never raw codes.
Redemption verifies at most the 20 newest active links for a group, which bounds
Argon2 work; revoke unused links if a group accumulates more than that.

## Storage

SQLite STRICT tables:

```sql
CREATE TABLE groups (
  group_id TEXT PRIMARY KEY,
  name TEXT NOT NULL,
  epoch INTEGER NOT NULL,
  revision INTEGER NOT NULL,
  membership_hash BLOB NOT NULL,
  state BLOB NOT NULL,
  updated_at INTEGER NOT NULL,
  avatar_id TEXT,
  avatar_hash BLOB
) STRICT;

CREATE TABLE group_avatars (
  avatar_id TEXT PRIMARY KEY,
  group_id TEXT NOT NULL,
  uploader TEXT NOT NULL,
  hash BLOB NOT NULL,
  mime TEXT NOT NULL,
  created_at INTEGER NOT NULL
) STRICT;

CREATE TABLE group_members (
  group_id TEXT NOT NULL,
  syna_id TEXT NOT NULL,
  role INTEGER NOT NULL CHECK (role IN (1, 2, 3)),
  PRIMARY KEY (group_id, syna_id)
) STRICT;

CREATE TABLE group_invites (
  invite_id TEXT PRIMARY KEY,
  group_id TEXT NOT NULL,
  code_salt BLOB NOT NULL,
  code_hash BLOB NOT NULL,
  created_by TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  max_uses INTEGER NOT NULL CHECK (max_uses BETWEEN 1 AND 100),
  uses INTEGER NOT NULL DEFAULT 0,
  revoked_at INTEGER
) STRICT;

CREATE TABLE group_join_requests (
  request_id TEXT PRIMARY KEY,
  group_id TEXT NOT NULL,
  syna_id TEXT NOT NULL,
  invite_id TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  status TEXT NOT NULL
    CHECK (status IN ('pending', 'approved', 'rejected', 'expired')),
  decided_by TEXT,
  decided_at INTEGER
) STRICT;

-- At most one pending request per group and identity.
CREATE UNIQUE INDEX group_join_requests_pending
  ON group_join_requests (group_id, syna_id)
  WHERE status = 'pending';
```

## Session routing

`Session::encrypt_group(payload, group_id, group_epoch, membership_hash, now_ms)`
produces a normal RATCHET envelope with the three group header fields set. The
header is authenticated as AEAD associated data, so changing any group field
fails decryption. Existing `Session::encrypt` behavior is unchanged and emits
null group fields. Group messages are still delivered over pairwise sessions.

## Member removal and revocation (PRO-05)

Removal is a signed membership transition: `GroupEvent::remove` produces the
next epoch/revision, the owner (or an admin, for an ordinary member) signs the
successor state, and the relay replaces its member mirror in the same
transaction. MLS groups additionally receive a removal commit that advances the
MLS epoch. Those are two related but different facts:

| Question | Answer |
| --- | --- |
| Do new messages reach the removed member? | No. The remaining senders encrypt to the post-removal roster and the MLS removal commit advances the epoch. A removed member does not have the new epoch secret. |
| Can the removed member decrypt messages sent *before* removal? | Yes. Removal is not cryptographic erasure. A member who kept their pre-removal MLS state (or never processed the removal commit) still holds the old epoch secrets and can decrypt every message that was encrypted under them, indefinitely. |
| Does the relay still serve the group to a removed member? | No. Every group endpoint re-checks the membership mirror (`GET` state, event history, message log, avatars, and send), so a removed member gets `403` (or `404` for avatars) even while the old bearer token is still valid. The relay never serves the log to a non-member. |
| What if the sender is malicious? | Removal is **sender-enforced** for new messages: the remaining clients decide the roster they encrypt to, and the MLS epoch check rejects an old-epoch application message. A compromised remaining member can still send 1:1 ciphertext to a removed member out of band; Syna cannot prevent that. |

The relay enforcement is real, but it is not the property that protects history.
A removed member already has the ciphertext of messages that were delivered
before removal, and the keys to decrypt it. Deleting the member row removes
future access; it cannot revoke past plaintext.

**Full cryptographic revocation is out of scope for v1.** Proving that a
removed member cannot read *any* earlier message would require erasing every
copy of the old ciphertext and every client's old epoch state, plus a key-update
protocol that covers offline members. Syna has neither message expiry nor remote
key erasure, so this is tracked as an accepted limitation rather than claimed. Removing a member must not be presented as "deleting their
access to the conversation" or as cryptographic erasure.

The clients therefore surface the limitation at both points where a user could
otherwise over-read the action:

- the removal confirmation dialog says the member "will stop receiving new
  group messages" and that they can still read messages sent before the
  removal (`GROUP_REMOVAL_READ_WARNING` in
  `android/.../data/GroupSystemEvents.kt`);
- the verified `remove` system event carries the same sentence after
  "`<actor>` removed `<target>`", so the timeline never implies erasure.

Tests pin the reality in `core/tests/mls.rs`
(`removed_member_keeps_read_access_to_pre_removal_epoch`) and
`server/tests/mls.rs` (`removed_member_cannot_send_or_fetch_after_removal`). The
core test asserts both directions deliberately: a removed member cannot decrypt
post-removal messages, and an archived pre-removal state can still decrypt
messages sent before the commit.

## Limitations

- Removal is not revocation of history; see "Member removal and revocation"
  above. Full cryptographic revocation and remote key erasure are not v1 goals.
- Delegated admin signatures: an admin can add/remove ordinary members, rename
  the group, and change the group photo. Admins cannot manage other admins,
  remove the owner, change roles, transfer ownership, or delete the group.
- Group invite links exist, but membership still requires the owner or an admin
  to be online: approval records the decision and that manager's client must
  complete the admin-or-owner signed state and KeyPackage/MLS add. Admins may
  manage invite links and approve requests but still cannot change roles,
  transfer ownership, or delete the group.
- Role change is owner-only; ownership transfer demotes the outgoing owner to
  admin. Group message storage is the MLS application log; legacy pairwise group
  storage is not a v1 target.
- The server stores the latest signed state plus a bounded signed event history
  (newest 1,000 events and at most 30 days per group; older rows are pruned on
  append). The current signed state is never pruned. Clients verify every
  historical event's signature and actor binding before displaying it, and a
  client whose cursor fell behind the window resyncs the current state.
- Group names are signed but server-visible; the server does not log them.
- Group member lists are returned only to current members: `GET
  /v1/groups/{gid}`, the event history, the message log, and group avatars all
  authorize against `group_members`. The owner-visible `/v1/members` directory
  lists identities, roles, and join times but deliberately omits signed display
  names and avatar references.
- Unicode NFC normalization is not enforced because the core crate does not
  currently depend on a normalization library; controls and bidi overrides are
  rejected.
