# Group burn-after-reading: v1 design

Status: implemented for MLS groups in the current tree. Group burn is a
local-retention feature: each member's client deletes its own copy, the sender
keeps a copy for up to 24 hours, and the relay may retain encrypted history.

## What "burn" means in a group

Group messages are MLS application messages stored in the server's append-only
group log. A burn setting can delete a member's **local** copy and attachment
cache after a timer, but it cannot make the relay forget ciphertext that other
members still need, and it cannot prove that every member's device deleted its
copy. Group burn is therefore a client-side retention policy, not a server-side
erase guarantee.

The UI must say this plainly: **"Deletes this message from this device after
it is opened. Other members' devices delete their own copies; the relay may
retain encrypted history."**

## v1 semantics

- The sender selects 8 s / 30 s / 2 min, exactly like 1:1.
- The disappearing setting travels inside the MLS plaintext
  (`MessageBody.disappearing`), so it is authenticated and encrypted but not
  visible to the relay.
- A member's timer starts only when the message is actually visible in the
  open, foregrounded conversation. Background prefetch, search, notification
  preview, and the chat-info media list do not start it.
- When the timer expires, the message row, local attachment `.enc` file, and
  decrypted cache copy are deleted. Tombstones are not kept in the message
  list.
- The sender keeps the message until every recipient has either burned it or
  the 24-hour fallback expires. Without group read receipts the sender cannot
  know per-member completion, so v1 uses the fallback for the sender and for
  members who never open the group.
- Burn is composable with attachments and voice notes: deleting the message
  deletes the local encrypted blob and any decrypted cache entry. It does not
  revoke a blob that another member has already downloaded.
- Group burn is off by default per group and is an owner/member local
  preference, not a signed group policy. A member who chooses not to burn
  cannot be forced to delete their copy.

## Why not group receipts in v1

A per-member burn receipt would tell the sender that a specific member opened
the message. That is new metadata, needs replay/idempotency rules, and creates
a receipt for every member on every burn message. For 50-member groups this is
more traffic and more state than v1 needs. The sender-side 24-hour fallback
already bounds local retention without it. Receipt aggregation can be added
later behind its own design if product requirements demand sender certainty.

## Server behavior

No new endpoint is required. The existing group log limits and blob GC rules
apply; the group log is capped per group and group posts are rate-limited. A
future retention policy (for example, owner-configured group history TTL) must
be a separate, explicit server setting; group burn must not silently delete
history that other members have not fetched.

## Tests and evidence

- Core: `MessageBody` already round-trips `disappearing`; the group send path
  encodes the selected burn value inside the MLS plaintext.
- Android JVM: the 24-hour fallback covers outgoing messages and incoming group
  messages that are never opened; 1:1 incoming messages wait for a receipt.
  Expired rows are filtered from chat views, unread counts, search, image/file
  lists, and links.
- Two-emulator text E2E (2026-12-01): 8 s burn; the recipient's bubble and Home
  preview disappeared, the sender kept its copy, and the relay retained the
  encrypted rows.
- Two-emulator image E2E (2026-12-01): `syna-test.png` in an 8 s group burn was
  visible on the recipient (`content-desc="syna-test.png"`) and disappeared after
  roughly 8-11 s; the sender kept both sends.
- Still to cover: 50-member burn traffic, process death while a timer is
  pending, voice media deletion, and notification-preview burn behavior.
