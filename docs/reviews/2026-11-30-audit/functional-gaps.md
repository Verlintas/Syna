# 功能缺失审查（原始报告）

> 来源：subagent A，只读审查，2026-11-30。
> 下文为原始输出，未编辑（仅添加本标题）。行号基于当时工作树。

# Syna v1 functional gap review

Scope: read-only trace of documented v1 behavior against Android UI → repository → REST/FFI → server routes. All findings below were verified in code; no unverified suspicions are included.

## A. Confirmed missing or broken functionality

### 1. A server can admit only one member, ever — group journeys are capped at two people

- **Severity:** Critical
- **Expected:** A self-hosted server can issue multiple single-use invites, so a small circle can join and form a group. `docs/roadmap.md:52,66,93`; `docs/00-decisions.md:117,136`.
- **Actual:** `invite_used` is a process-wide one-shot flag. After the first member redeems the code it is persisted as used; on restart the server sets it back to used if any member exists, and there is no route to issue another invite. The GUI explicitly says invite rotation is absent. This makes the “five-person group” M2 exit criterion impossible.
- **Evidence:** `server/src/api.rs:630-665` (`redeem`, one `compare_exchange`, `mark_invite_used`), `server/src/api.rs:159-162` (restart keeps it used), `server-gui/src/main/kotlin/dev/syna/servergui/ui/OverviewScreen.kt:329`, `docs/m1-status.md:147`.
- **User impact:** Owner + exactly one member. A third person cannot join; group creation beyond two identities is impossible.
- **Fix:** Add DB-backed invites (issue/revoke/TTL/max-uses) per `docs/server.md:202-213`; replace static `invite_code`/`invite_used`; expose “create invite” in `OverviewScreen.kt`/`Common.kt`; keep Android redemption in `Onboarding.kt`.
- **Effort:** L

### 2. “Reset account” never deletes the server identity, and uses no typed confirmation

- **Severity:** Critical
- **Expected:** Reset deletes the server identity after owner/group preconditions, then wipes local keys/history/settings and returns to onboarding, with typed confirmation. `docs/00-decisions.md:344-346`; `docs/roadmap.md:56` names `DELETE /v1/identity`.
- **Actual:** `resetAccount()` only wipes local state, media, and the encrypted store. No identity-deletion request exists; the server route table has no delete-identity endpoint. The dialog openly says the server keeps the registered identity, and it only has Cancel/Reset buttons — no typed confirmation.
- **Evidence:** `android/.../data/SynaRepository.kt:1683-1711`; `android/.../ui/Home.kt:2493-2512`; `server/src/api.rs:309-362`; `docs/00-decisions.md:344-346`.
- **User impact:** An owner who resets is orphaned from their own server: the old identity remains registered, the setup code is spent, and the GUI/phone has no recovery path. This breaks “start over” and account lifecycle.
- **Fix:** `server/src/api.rs` + `store.rs` for authenticated `DELETE /v1/identity` with tombstones and group/owner checks; call it from `SynaRepository.resetAccount()` before `store.wipe()`; add typed confirmation in `Home.kt` `ResetDialog`.
- **Effort:** L

### 3. Burn-after-reading is absent; only send-time TTL is implemented

- **Severity:** High
- **Expected:** v1 ships both disappearing modes: per-chat TTL and burn-after-reading with 8s/30s/2m, recipient read/burn receipt, sender deletion on receipt, and per-member group burn. `docs/00-decisions.md:259-270`.
- **Actual:** The UI offers only Off / 1 hour / 1 day / 7 days. Repository validation rejects any other value, and no burn receipt type or read-triggered expiry exists.
- **Evidence:** `android/.../ui/Components.kt:82-89`; `android/.../data/SynaRepository.kt:1569-1578`; `docs/00-decisions.md:259-270`.
- **User impact:** The headline privacy feature is missing; “disappearing messages” is documented as shipped but only covers timer-from-send.
- **Fix:** Extend `Models.kt` with mode + duration; add burn UI in `Components.kt`; implement send/read receipt state and per-viewer expiry in `SynaRepository.kt`; add burn receipt payload/FFI in `core/`/`ffi/`.
- **Effort:** L

### 4. Read receipts and typing are always on, with no opt-out

- **Severity:** High (privacy)
- **Expected:** Both are off by default and user-enableable; burn may force only the minimal receipt for its own message. `docs/00-decisions.md:163-164,270`.
- **Actual:** `markRead()` always sends receipts for every newly opened chat; `sendTyping()` always sends; ChatScreen fires `onTyping` on every text edit. `Settings` has no receipt/typing fields and Profile has no controls.
- **Evidence:** `android/.../data/SynaRepository.kt:1407-1426,1467-1495`; `android/.../ui/ChatScreen.kt:860`; `android/.../data/Models.kt:21-27`; `android/.../ui/Home.kt:1420-1455`.
- **User impact:** Opening a chat silently exposes that the user read it; typing is exposed with no consent. This contradicts the documented privacy default.
- **Fix:** Add settings fields in `Models.kt`, toggles in Profile/Settings sheets, and gates in `SynaRepository.markRead`/`sendTyping`; pass enabled state to `ChatScreen`/`GroupChatScreen`.
- **Effort:** M

### 5. Members cannot leave a group

- **Severity:** High
- **Expected:** Leaving sends a signed leave event, removes server membership, and keeps local history unless cleared. `docs/ui/information-architecture.md:866`; `docs/roadmap.md:93` lists leave/kick.
- **Actual:** Group Info shows member removal only to the owner. There is no Leave action for members, no repository method, and the server group update is owner-only. A member can only archive or delete the app.
- **Evidence:** `android/.../ui/GroupChatScreen.kt:735-785`; `android/.../data/SynaRepository.kt:989-1010`; `server/src/api.rs:963-1003`.
- **User impact:** A member who wants out keeps receiving group fan-out and remains visible to the owner; there is no consent-respecting exit.
- **Fix:** Add signed member-leave event handling in `core/` and a member-authorized server path in `api.rs`/`store.rs`; add `leaveGroup()` in `SynaRepository.kt`; add a destructive Leave row in `GroupChatScreen.kt`.
- **Effort:** M–L

### 6. Profile updates can re-serve an already-used one-time prekey

- **Severity:** High (protocol/security)
- **Expected:** The server MUST NOT return an OPK twice. `docs/protocol.md:153-157`.
- **Actual:** Every prekey-bundle upload calls `reset_opk_served`. The Android profile-sync path re-uploads the existing bundle after a name/avatar change, and `rebuildPrekeyBundle` only rebinds the identity document — it keeps the same OPK. The next new contact can therefore receive an OPK already given to someone else.
- **Evidence:** `server/src/api.rs:781-782`; `ffi/src/lib.rs:998-1017`; `android/.../data/SynaRepository.kt:501-509`; `docs/protocol.md:153-157`.
- **User impact:** Degraded forward secrecy and a protocol violation during the normal “change display name/avatar, then add a contact” journey. Not visible in UI.
- **Fix:** In `api.rs`, reset OPK state only when the uploaded OPK actually changed; or have profile sync upload a fresh bundle. Add a regression test that fetches twice around a profile update.
- **Effort:** S

### 7. Chat Info has no media/files/links section

- **Severity:** Medium
- **Expected:** Full Chat Info carries media/files/links, members, Server section, verification, mute, disappearing, and block/report. `docs/00-decisions.md:359`; `docs/ui/information-architecture.md:143-149`.
- **Actual:** Chat Info contains Encryption, Verify, On this device, and a static Server card. There is no media/file index or way to browse shared attachments; group info likewise has no shared-media view.
- **Evidence:** `android/.../ui/ChatScreen.kt:1035-1215`; `android/.../ui/GroupChatScreen.kt:735-860`.
- **User impact:** Users cannot find an old photo/file without scrolling the whole conversation.
- **Fix:** Build a media/files grid from stored `ChatMessage.attachment` rows in `ChatScreen.kt` (and group equivalent), with open/share actions.
- **Effort:** M

### 8. Search returns conversations, not message hits

- **Severity:** Low–Medium
- **Expected:** Local search over chats and messages, with matching messages discoverable. `docs/ui/information-architecture.md:277` (CHT-02).
- **Actual:** The query filters conversations by contact name or “any message contains query,” then shows only conversation rows; tapping opens the chat without a message hit or scroll target.
- **Evidence:** `android/.../ui/Home.kt:1790-1835`.
- **User impact:** Searching a phrase tells you which chat contains it, but not where; long conversations remain hard to search.
- **Fix:** Change `SearchPage` results to message rows with snippets and a target message ID; extend `onOpenChat` to accept an anchor.
- **Effort:** M

### 9. Chat Info Server section is non-interactive

- **Severity:** Low
- **Expected:** Server section opens Server Home/profile and exposes View server profile / Leave server. `the docs/ui/information-architecture.md:143-149`.
- **Actual:** The section is a static row; no click handler, no server-home navigation, no leave action.
- **Evidence:** `android/.../ui/ChatScreen.kt:1186-1214`.
- **User impact:** Users cannot inspect server identity/fingerprint from the chat context as documented; they must back out to Profile.
- **Fix:** Make the card clickable and wire it to the existing server sheet/Server Home; add the documented server actions.
- **Effort:** S

### 10. Avatar responses lack ETag/304/private cache headers

- **Severity:** Low
- **Expected:** Avatar GET returns `ETag`, supports `If-None-Match`/304, and sends `Cache-Control: private, max-age=86400`. `docs/protocol.md:840-843`.
- **Actual:** User and group avatar fetches return only content type and `nosniff`; no cache validators.
- **Evidence:** `server/src/api/avatars.rs:98-104,199-205`.
- **User impact:** Extra bandwidth and re-downloads; clients cannot cheaply revalidate cached avatars.
- **Fix:** Add headers in `avatars.rs` fetch handlers using the stored hash as ETag.
- **Effort:** S

## B. Explicitly excluded out-of-scope items

- Group invite links — v1.1 (`docs/roadmap.md:92`; `docs/00-decisions.md:84`).
- Admin-signed group changes, owner/admin roles, separate GroupProfile, event history — documented M1 deviations (`docs/m1-status.md:154`).
- Report/moderation, server-side bans, abuse controls — M3/roadmap hardening (`docs/roadmap.md:125`; `docs/m1-status.md` contacts deviation).
- Server GUI dashboard/invites/members/bans/storage/backup, admin API, remote admin, ACME, signed profile/avatar/badge editor — excluded by `docs/server-gui.md` M1 implementation note and `OverviewScreen.kt:329`.
- Removing/disabling saved servers and per-server storage controls — documented remaining work (`docs/m1-status.md` “Before v1 is complete”).
- Simultaneous multi-server WebSockets/ALL aggregation and OS push — v1.1/remaining (`docs/00-decisions.md:319-327`; `docs/m1-status.md:203-207`).
- Recovery, multi-device, cloud backup, message export — explicit non-goals (`docs/00-decisions.md:193`).
- Attachment streaming/resumable ranges/quota UI, Unicode normalization, separate GroupProfile — M1 deviations (`docs/m1-status.md:151-156`).
- Server-side OPK pool/atomic multi-OPK claim — documented remaining (`docs/m1-status.md:213`); item A6 is the current single-OPK reuse bug, not the future pool.
- Voice transcription — listed v1.1 follow-up (`docs/m1-status.md:203`).
- Full “Leave server” UX — documented remaining; A2 covers the missing server-side identity deletion promised by Reset account.

## C. Top five highest-impact gaps

1. **Only one member can join a server** — blocks the core small-circle and five-person group journey outright. (`api.rs` invite).
2. **Reset account leaves the server identity behind** — owners can permanently orphan their server with no in-app recovery. (`resetAccount`).
3. **Burn-after-reading is missing** — the v1 privacy promise is half-shipped. (`Components.kt`/`SynaRepository.kt`).
4. **Receipts and typing are always on** — privacy default is inverted, with no user control. (`markRead`/`sendTyping`).
5. **Members cannot leave groups** — no consent-respecting exit from group fan-out. (`GroupChatScreen.kt`).
