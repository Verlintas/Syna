# Wireframes — Syna

Status: low-fidelity M0.1 proposals updated 2026-11-30 for UI feedback round 2
(`docs/00-decisions.md` §8.9). Not pixel specs. Tokens come from `design-system.md`; screen
IDs come from `information-architecture.md`. Diagram text is illustrative; Chinese strings
need 200% scale tests.

Android frames are 360×800dp with a 16dp margin. Desktop frames are 1280×800 with a 240dp
sidebar; the wizard is 720×560. `[ ]` is a control, `( )` an avatar, `(check)` the 12dp
circular verified check, `[G]` a gold server badge, `[B]` a blue server badge, `>` navigation,
`!` an error, `*` the current item. Gold and blue badges use the same centred SVG checkmark in
rounded-square badges; `[G]`/`[B]` only denote colour. Server badges carry a 6–8s low-contrast
shimmer in Chat rows, Server Profile, the badge sheet, and the server chip.
Tapping one opens the badge sheet (SRV-16). Reduced motion disables the shimmer.
**[H]** marks a hypothesis. Screen IDs are from `information-architecture.md`; the bottom
nav is Chats / Contacts / Profile.

## 1. Onboarding — three steps

### 1.1 Welcome

```
+--------------------------------------------+
| Syna                              EN  中文 |
|                                            |
|                                            |
|              (o)  syna                     |
|                                            |
|       A private place for                  |
|       your circle.                         |
|                                            |
|   End-to-end encrypted.                    |
|   Hosted by someone you trust.             |
|   No phone number. No email.               |
|                                            |
|   [ Create my identity ]                   |
|     I have an invite                       |
|                                            |
|   v2.0 · GitHub Releases                   |
+--------------------------------------------+
```

**Purpose.** Set the model in three claims and one action. **Decisions.** No "sign in",
no "restore", no terms wall. Language switch is visible before any commitment. The invite
path is secondary but present. **States.** Loading is the OS splash; no empty state.
**A11y.** The three claims are a single readable group; the logo is decorative.

### 1.2 Identity

```
+--------------------------------------------+
| <-                                         |
|                                            |
|   Your identity                2 of 3      |
|                                            |
|            (generated glyph)      [Add]    |
|                                            |
|   Name                                     |
|   [ Arjun                              ]   |
|                                            |
|   Keys are generated on this device.       |
|   No phone, email, or password.            |
|                                            |
|   [ Continue ]                             |
|                                            |
|   This name is visible to people on the    |
|   server you join. It is not unique.       |
|   A photo is visible to the server and its |
|   members; it is not end-to-end encrypted. |
+--------------------------------------------+
```

**Purpose.** Name plus a local key-generation moment. **Decisions.** Show the generated
Syna Glyph immediately so the identity feels real; **Add** is optional and opens the avatar
picker/fit (PRF-03). No password field. **States.** "Generating keys…" with a
determinate-looking progress state; process death resumes here with the draft name and
avatar choice. **A11y.** Announced as a form; the glyph says "Avatar preview for Arjun",
not a security claim; the optional photo says "Add profile photo, visible to your server".

### 1.3 No recovery

```
+--------------------------------------------+
| <-                                         |
|                                            |
|   Before you continue            3 of 3    |
|                                            |
|   This device is the only copy.            |
|                                            |
|   If you lose this phone, your identity    |
|   and history are gone. Syna cannot        |
|   reset them. No one can.                  |
|                                            |
|   [ ] I understand                         |
|                                            |
|   [ Continue ]   (disabled until ticked)   |
|                                            |
|   Optional: [ Set up app lock ]            |
|                                            |
|   There is no backup and no recovery.      |
+--------------------------------------------+
```

**Purpose.** Make the no-recovery policy impossible to miss once. **Decisions.** One
screen, no scroll, no illustrations, no "maybe later" escape. App lock is offered here but
can be skipped; notifications are not requested. **States.** Continue disabled until the
checkbox; app-lock failure falls back to device credential. **A11y.** The warning is a
heading plus body; the checkbox has an explicit label; Continue exposes its disabled state.

After step 3: **Chats (empty)** with **Join a server** and **New message**. A pre-onboarding
invite resumes at the join preview.

## 2. Chat list (CHT-01)

```
+----------------------------------------------+
| [(CF) Chen Home ● v]      Search      +    |
|----------------------------------------------|
| Pinned                                       |
| (MC) Mei Chen  Chen Home       14:32  (2)  |
|      Sent the photos                         |
|                                              |
| (SB) Saturday Book Club  Book Club  12:08    |
|      Lina: See you tomorrow                  |
|                                              |
| (AK) Aki  Chen Home             09:41      |
|      PDF · 1.2 MB                            |
|                                              |
|                                              |
|                         [ + New message ]    |
|----------------------------------------------|
|   Chats          Contacts          Profile   |
+----------------------------------------------+

Badged variant (same row, active server has an attestation; slow shimmer):
+----------------------------------------------+
| (MC) Mei Chen  Syna Dev [G]       14:32  (2) |
| (AK) Aki       Syna Dev [G]       09:41      |
+----------------------------------------------+
```

Gold and blue badges use the same centred SVG checkmark, not different shapes and not a
baseline text glyph; colour and the label distinguish them. Tapping a badge opens SRV-16
Badge sheet. Chat-row marks shimmer
over 6–8s; the sheen never becomes the only trust signal and stops under reduced motion.

**Purpose.** Scan what is new, where, and from whom. **Decisions.** The server chip is fixed
at 180dp: avatar, name (max 10 characters, ellipsized), connection dot, badge, and chevron;
the name never changes the chip width. Tapping the whole chip opens the **SRV-09 Server
switcher dropdown**; tapping the badge opens SRV-16 Badge sheet. The chevron is decorative,
not a separate target. Each row shows the chat avatar, chat name, and the small server name;
the slow-shimmer badge follows when the active server has a valid attestation. The full
server identity is in Chat Info/Server Home. Unread is a count; muted is neutral; no online
dots; no folders or archive in v1; no "Powered by" sentence on every row. **States.** Empty:
"No chats yet" with Join/New message. Loading: three skeleton rows, cached rows stay. Error:
inline banner, list readable. Offline: neutral banner, compose still queues. Locked: content
hidden, unlock overlay. **A11y.** Each row is one node: "Mei Chen, Chen Home, 2 unread, 14:32,
Sent the photos." When the server has a badge, insert "gold badge, developer reference
server" after the server name. Tapping the badge opens a bottom sheet; a long-press opens the
row context sheet with a server identity block and **About badges**. The 12dp mark has a 48dp
hit target. The chip's accessible label is "Chen Home, connected, server list"; the dropdown
announces active state and that selecting switches identity.

**Overflow.** Chat name ellipsizes first, then the server name inside the chip/row; the badge
and chevron never shrink. At 200% font on 320dp, the server label may truncate further; the
full name remains in Chat Info/Server Home and in the accessibility label. No second line is
added for the server name. The desktop prototype uses the same fixed-width chip.

### 2.1 Server switcher dropdown (SRV-09)

```
Chats top bar + anchored menu (no scrim)
+----------------------------------------------+
| [(CF) Chen Home ● v]      Search      +      |
|   +--------------------------------------+   |
|   | (CF) Chen Home  [G] ● Connected  ✓   |   |
|   |      srv:7k2m...            Active     |   |
|   | (SD) Syna Dev   [B] ● Online           |   |
|   |      srv:3p9q...                       |   |
|   | (BC) Book Club       ○ Offline         |   |
|   |      srv:8m1v...                       |   |
|   |----------------------------------------|   |
|   | + Add server                           |   |
|   | Server Home                            |   |
|   +--------------------------------------+   |
|                                              |
|  (Chats list continues underneath)           |
+----------------------------------------------+
```

**Purpose.** Switch server profiles without leaving Chats. **Decisions.** Anchored directly
below the whole fixed-width chip, 276dp wide, no dim scrim; tapping outside or Back closes,
and selecting a row closes it. Opens with a 160ms fade/translate (instant under reduced
motion). Rows show avatar, name, badge, `srv:` short ID, connection state, and an active check;
selecting a profile switches the active server after the visible 200ms switch state. Footer
actions are **Add server** and **Server Home** for the active profile; the active Server
Profile is reachable from Server Home/Chat Info. Row names and avatars are server-visible
metadata, not E2EE. No ALL row or toggle: ALL is v1.1. The badge in a row still opens SRV-16;
the chip badge is a separate target. **States.** No other servers shows "Add server" without
an empty list; offline rows stay legible but switch is disabled; failed switch stays on the
current server; near the screen edge the menu stays below the chip and scrolls within the safe
area. **A11y.** Rows announce name, `srv:` short ID, connection state, and "active" when
selected; selecting an inactive row announces the switch; focus moves to the active row when
the menu opens and returns to the chip when it closes; no drag-only path.

### 2.2 Contacts (CON-01)

```
+----------------------------------------------+
| [(CF) Chen Home ● v]      Search      +    |
|----------------------------------------------|
| Contacts                                     |
|                                              |
| (AK) Aki  syna:4f2c...        Verified  >    |
| (MC) Mei Chen  syna:7k2m...   Not verified > |
| (LW) Lina Wu  syna:9c81...               >   |
|                                              |
|                                              |
|   [ Add by QR ]        [ Add by exact ID ]   |
|                                              |
|   Groups are in Chats.                       |
|----------------------------------------------|
|   Chats          Contacts         Profile    |
+----------------------------------------------+
```

**Purpose.** The user's own contacts on the active server, not a server-wide directory.
**Decisions.** Rows show avatar, name, short Syna ID, and verification state. Add by QR or
exact ID; there is no name search, no address-book upload, and no enumeration. Group chats
stay in Chats and are not listed here. The fixed 180dp server chip is present for context;
tapping it opens the SRV-09 switcher dropdown for switching. **States.**
Empty: "No contacts yet" + Add by QR/ID; loading: three skeleton rows; offline: cached rows
readable, add disabled; invalid ID: inline checksum error, no server lookup. **A11y.** Each
row is one node: "Aki, Syna ID 4f2c…, verified"; the add actions are buttons, not icon-only.
Rows expose an overflow **Delete contact** action with a destructive confirmation. Deletion
is local-only and is not a block.

### 2.3 Add contact (CON-02)

```
+----------------------------------------------+
| <-  Add contact                            |
|--------------------------------------------|
|   [ Scan QR ]        [ Enter Syna ID ]     |
|                                            |
|   Contact preview                          |
|   (MC)  Mei Chen                           |
|         syna:7k2m... [copy]                |
|         Chen Home · Not verified         |
|                                            |
|   Names are not unique on Syna. The ID is  |
|   the identifier.                          |
|                                            |
|   [ Add contact ]                          |
+--------------------------------------------+
```

**Purpose.** Add exactly one person by their self-certifying ID or QR, with a preview.
**Decisions.** The QR encodes `syna://id`; a pasted ID is checksum-validated locally before a
server lookup. If the ID is on another server, the screen says so and offers the invite path;
it does not silently switch servers. Adding opens a TOFU chat; verification remains a
separate step. **States.** Checksum invalid, ID not found, ID on another server, adding
yourself, already a contact. **A11y.** The preview is grouped as name + ID + server; the
checksum error names the fix; the Add button is disabled until the ID resolves.

## 3. Chat (CHT-04)

```
+----------------------------------------------+
| <-  (MC) Mei Chen      (check)  ...          |
|          Verified · Chen Home                |
|----------------------------------------------|
|  Disappearing: 1 day                    i    |
|                  Today 14:31                 |
| +--------------------------+                 |
| | Did you get the files?   |                 |
| +--------------------------+                 |
|                 +--------------------------+ |
|                 | Yes, thanks.             | |
|                 +--------------------------+ |
| +--------------------------+                 |
| | [ photo ]                |                 |
| +--------------------------+                 |
|                 +--------------------------+ |
|                 | (▶) ▂▃▅▆▃▂  0:18 / 0:42  | |
|                 +--------------------------+ |
|                              Seen 14:34      |
| +--------------------------+                 |
| | Burn after reading       |                 |
| | [ Tap to view  0:30 ]    |                 |
| +--------------------------+                 |
|                                              |
|  ! Couldn't send.  Retry                     |
|----------------------------------------------|
| +   Message...                [timer] (mic)  |
+----------------------------------------------+
```

**Purpose.** Conversation first; attachments, voice, disappearing state, and verification
one tap away. **Decisions.** The three-dot action opens **CHT-05 Chat Info** as a full-screen
page; tapping the name/avatar opens the lightweight profile sheet (CHT-09). Outgoing uses the
soft accent tint, not a solid coral block. The 12dp circular check is quiet; the "Verified"
text carries the meaning. The safety-number screen keeps the key action. No call button. The composer stays enabled offline. The timer chip opens CHT-15;
the mic opens the voice recorder (CHT-13) when the text field is empty. The header server name
is small; full identity is in **Chat Info → Server**. Timestamps use the five-minute/day-
boundary rule: one centered stamp above the run, none inside bubbles. Delivery state is one
quiet `Sent`/`Seen` line below the last outgoing run; no per-bubble ticks. Exact times live in
Message info. **States.** Empty: "Say hello" plus safety state. Loading older: top spinner,
composer ready. Offline: `Sending`/`Queued — not sent` in the single bottom line, banner,
never a fake `Seen`; a queued message exposes **Send now** and **Cancel queued send** with
confirmation, and after cancellation reads `Cancelled — not sent`. Voice permission denied:
inline banner with **Open settings**. New identity: a full-screen blocking state replaces
the composer when a contact reinstalls; the old contact is unreachable and the action is
**Add new identity**. **Group variant.** Group avatar in the header; sender name above the
first bubble, 24dp member avatar on the last; the group avatar appears in the list and Chat
Info. When a sole owner leaves and the signed state reaches zero members, show **Group
ended**, hide the composer and all member/invite actions, keep history scrollable, and
leave **Back** working. The list row reads `Group ended — history only`; Group Info reads
**Group ended · no owner or members remain**. **A11y.** One announcement per message; failed messages
expose Retry; the exact time is announced even without a visible stamp; the photo says
"Photo, sent 14:33"; `Seen` is announced once only with a client read receipt; the voice says
"Voice message, 42 seconds, from Mei, sent 14:34, not played"; the burn cover says "Burn after
reading, 30 seconds. Tap to view."

Group variant:
```
+----------------------------------------------+
| <-  (SB) Saturday Book Club   (check) ...    |
|         12 members · Chen Home             |
|----------------------------------------------|
| (MC) Mei Chen                                |
| +--------------------------+                 |
| | See you tomorrow.        |                 |
| +--------------------------+                 |
|                 (LW) Lina Wu                 |
|                 +--------------------------+ |
|                 | I'll bring the books.    | |
|                 +--------------------------+ |
+----------------------------------------------+
```

The group avatar appears in the header and chat list; member avatars appear on the last
bubble in a run. The server name/badge remains a single small line, not a per-message label.
Group rows use the same timestamp-gap and single `Sent`/`Seen` rules; per-member details are
in Message info, never as per-bubble ticks.

### 3.1 Voice recorder (CHT-13)

```
+----------------------------------------------+
|  ● 0:18 / 5:00   ▂▃▅▆▃▂▁▂▄▆▅▃   [lock] [x]  |
|     Slide up to lock · slide away to cancel  |
+----------------------------------------------+

Locked / preview (idle or paused)
+----------------------------------------------+
|  Voice message                     0:18      |
|  ▂▃▅▆▃▂▁▂▄▆▅▃                      (▶)      |
|  [ Delete ]                         [ Send ] |
+----------------------------------------------+

Playing (same 40dp control)
+----------------------------------------------+
|  Voice message                     0:18      |
|  ▂▃▅▆▃▂▁▂▄▆▅▃                      (❚❚)     |
|  [ Delete ]                         [ Send ] |
+----------------------------------------------+
```

**Purpose.** Record and review a voice attachment without leaving the chat. **Decisions.**
Hold the mic to record and release to send; slide up to lock, then Stop for a preview with
Send/Delete. A tap-to-start alternative exposes Stop/Send/Delete for Switch Access and
TalkBack. Maximum 5:00; a warning appears at 4:30 and recording auto-stops at 5:00 into the
preview. Minimum 1s. The play control shows a play icon while idle, paused, or stopped and
swaps to a pause icon while audio is actually playing; the waveform is static while idle and
animates only during recording or active playback. Play/pause freezes and resumes the
waveform at the same position; stopping returns the control to play. Reduced motion uses a
static progress bar while the icon still reflects state. **States.** Permission denied →
inline banner + **Open settings**; mic busy → "Another app is using the microphone" + Retry;
app background/lock stops recording and keeps a ≥1s draft unsent; file/storage failure keeps
the draft with Retry; audio focus loss pauses playback, swaps to play, and keeps the position.
**A11y.** The timer is text, the waveform is decorative; start, 4:30, 5:00, cancel,
play/pause, and permission errors are announced; the control is labeled "Play voice message"
or "Pause voice message" to match state; not every tick.

### 3.2 Disappearing messages (CHT-14) and burn (CHT-15)

```
+----------------------------------------------+
| <-  Disappearing messages                   |
|----------------------------------------------|
|   New messages disappear for everyone after  |
|   the timer. Messages already sent keep      |
|   their timer.                               |
|                                              |
|   ( ) Off                                    |
|   ( ) 1 hour                                 |
|   (•) 1 day                                  |
|   ( ) 7 days                                 |
|                                              |
|   Changes post a system event in this chat.  |
|   The server expires queued ciphertext; it   |
|   cannot recall delivered copies.            |
|                                              |
|   [ Save ]                                   |
+----------------------------------------------+

Composer timer
+----------------------------------------------+
| Message timer                                |
| (•) Off                                      |
| ( ) Burn after reading  (receipts off)       |
|     8 seconds   30 seconds   2 minutes       |
|                                              |
| Burn needs a receipt so the sender knows     |
| when to delete. Receipts are off.            |
| [ Open Privacy ]                             |
+----------------------------------------------+
```

**Purpose.** Make the two disappearing modes distinct and the limits explicit.
**Decisions.** TTL options off/1h/1d/7d, starts at send, applies to new messages only; group
changes by owner/admin [H]. Burn options 8s/30s/2m, chosen per message; starts when the
recipient opens; requires a receipt from each recipient; group burn is per member. The
composer shows a selected burn chip before send. **States.** Burn options are disabled with
an explanation when the sender's receipts setting is off; if a recipient never returns the
receipt, the sender sees "Burn unconfirmed" and falls back to the chat TTL if set, otherwise a
bounded local fallback [H]; a burn recipient
sees a "Tap to view" cover, then a countdown banner
("Burns in 0:08") above the composer; expiry replaces the content with a "Burned" tombstone;
sender sees "Opened — deleting" then the tombstone; group Message info shows "Burned for 3 of
5". Offline send queues like any message; TTL expiry before delivery shows "Not delivered —
expired". **A11y.** TTL is read as "Disappearing messages, 1 day"; the burn cover says
"Burn after reading, 30 seconds. Tap to view"; countdown is announced at start, at 10s/3s
remaining where applicable, and at expiry; the honest-limits paragraph is on the same screen.

## 4. Group creation

```
+--------------------------------------------+
| <-  New group                              |
|--------------------------------------------|
|                                            |
|   [glyph]   Group name                     |
|    [Add]    [ Saturday Book Club        ]  |
|                                            |
|   Members   12 of 100                      |
|                                            |
|   [x] (MC) Mei Chen                        |
|   [x] (AR) Arjun                           |
|   [ ] (AK) Aki                             |
|   [ ] (LW) Lina Wu                         |
|                                            |
|   By default, new members can only read    |
|   messages sent after they join.           |
|                                            |
|   [ Create group ]                         |
+--------------------------------------------+
```

**Purpose.** Create a small group with explicit capacity and history consequences.
**Decisions.** Protocol maximum 100; server config may set a lower cap, shown before
creation. Only this server's contacts are selectable; adding is direct by an owner/admin
only, with no group invite link in v1; history limitation is stated here, not in docs.
**Add** is an optional group avatar; the owner/admin can change it in Group info. A group
avatar is server-visible metadata, not E2EE. **States.** No name or zero members disables
Create. Cap reached disables adding and explains why. Loading members shows rows with
skeleton names. Avatar upload failure keeps Create enabled and shows a retry on the avatar
tile. **A11y.** Checkbox list with selected count; the history note is associated with the
Create button; the avatar says "Group avatar for Saturday Book Club".

### 4.1 Group info / Chat Info — group variant (GRP-02 / CHT-05)

```
+--------------------------------------------+
| <-  Group info                         ... |
|--------------------------------------------|
|                                            |
|   (SB)  Saturday Book Club      [Change]   |
|         12 members · Chen Home             |
|                                            |
|   Disappearing messages       1 day    >   |
|   Media, files & links                 >   |
|   Mute                                 >   |
|                                            |
|   Members (this group)                     |
|   (MC) Mei Chen · Owner                    |
|   (LW) Lina Wu · Admin                     |
|   ...                                      |
|   [ Add members ]                          |
|                                            |
|   Verification                         >   |
|   Block / report                       >   |
|                                            |
|   Server                                   |
|   (CF) Chen Home          ● Connected    |
|   srv:7k2m...                              |
|   [ View server profile ]                  |
|   [ What this server can see ]             |
|   [ Leave server ]                         |
|                                            |
|   [ Leave group ]                          |
+--------------------------------------------+
```

**Purpose.** The group variant of the full-screen Chat Info page, plus the server context
that every group carries. **Decisions.** Opened by the header three-dot action; the header
avatar/name opens a lightweight group profile sheet. **Change** is visible only to the
owner/admin and opens the same fit/preview flow; a group avatar is server-visible metadata.
Media, files, and links are local; the Server section is identical to a DM's Chat Info.
**Leave group** and **Leave server** are separate actions with separate consequences; Leave
server affects every chat on that server. **States.** Member skeleton, avatar upload error,
offline actions disabled. **A11y.** The avatar says "Group avatar for Saturday Book Club";
the two leave actions are distinguished by their full labels, never just "Leave".

## 5. Server join

```
+--------------------------------------------+
| <-  Join a server                          |
|--------------------------------------------|
|                                            |
|   [ Paste invite link or invite code     ] |
|                                            |
|   [ Scan QR ]                              |
|   Owner? [ Claim this server ]             |
|                                            |
|   ── or enter the address manually ──      |
|   [ chat.example.com                     ] |
|                                            |
|   Invite preview                           |
|   (CF) Chen Home                         |
|        chat.example.com:8443               |
|        "A home for the Chen family."        |
|        Invited by Mei Chen                 |
|        [ About badges ]                    |
|                                            |
|   Server fingerprint                       |
|   9c81k 7m2xq 4b3dz                        |
|   7e55a 2c6en a19x                         |
|   [ Pinned to this invite ]                |
|                                            |
|   You'll join as Arjun.                    |
|   First server uses your onboarding        |
|   identity.                                |
|   Contacts and chats stay on this server.  |
|                                            |
|   [ Join Chen Home ]                     |
+--------------------------------------------+
```

**Purpose.** Turn an invite into an informed decision. **Decisions.** Always preview;
never auto-join. Avatar, name (max 10), badge, one-line description, and fingerprint are
visible before the action; tapping the badge opens SRV-16 Badge sheet, and **About badges**
opens the legend. The identity note is one sentence. Setup codes are never accepted
in this field; the owner link opens ONB-04 Claim server. **States.** Expired/used: "Ask Mei
for a new invite" with a copyable request. Setup code pasted here: "Setup codes only work in
Claim this server" with a link to ONB-04. Unreachable: Retry and address editing. Fingerprint
mismatch: blocking SRV-11, no join button. A badge that fails verification is not shown in
the preview; if a previously shown badge is removed, the sheet/Server profile says
**Unverified**, not a gray mark. Already a member: open the existing server instead. Locked:
pending link held until unlock. **A11y.** Fingerprints are Crockford base32 read in groups of
five; the pinned state is text, not only color; the badge is announced with its issuer and
the "not a security guarantee" limit.

## 6. Server Home and Server profile

### 6.1 Server Home (SRV-04)

```
+--------------------------------------------+
| <-  Server Home                            |
|--------------------------------------------|
|                                            |
|   (CF)  Chen Home                        |
|         chat.example.com:8443             |
|         Connected · 9 members             |
|         srv:7k2m...                [copy]  |
|                                            |
|   Your identity                            |
|   (AR) Arjun · syna:7k2m...         [QR]   |
|                                            |
|   Server fingerprint              [copy]   |
|   9c81k 7m2xq 4b3dz ...                    |
|                                            |
|   View server profile                  >   |
|   What this server can see             >   |
|   Switch server                        >   |
|   Notifications                        >   |
|                                            |
|   [ Leave server ]                         |
+--------------------------------------------+
```

**Purpose.** The active server's membership home, reached from the server chip's switcher
dropdown (**Server Home**) or a Chat Info server section. **Decisions.** Avatar, name, badge,
address, state, `srv:` ID, identity, and fingerprint are visible without a submenu. Ordinary
users see the member count but no server-wide directory; group members only see their group's
list in Chat Info. There are no admin rows here: **Manage server** lives on the Server Profile
page (owner/admin only), and the full console is desktop. **Switch server** opens SRV-09, the
same anchored dropdown as the whole chip; Profile has no Servers list. Leave is separated and
confirmed with consequence copy:
it removes the local profile/history but does not delete your identity on that server;
**Profile → Account & danger → Reset account** handles server-side identity deletion while
this server is active.
**States.** Connecting, offline, banned/no access, pin changed (blocking), server not found.
Cached metadata stays readable offline; a failed avatar shows the monogram. **A11y.**
Fingerprint copy action is labeled; member count is read as "9 members", not a bare number;
the server badge is announced with its meaning.

### 6.2 Server profile (SRV-14)

```
+--------------------------------------------+
| <-  Server profile                         |
|--------------------------------------------|
|                                            |
|   (CF)  Chen Home                        |
|         srv:7k2m...                [copy]  |
|         Fingerprint                [copy]  |
|         9c81k 7m2xq 4b3dz ...              |
|         Version 2.0                        |
|                                            |
|   "A home for the Chen family."            |
|   Description is server-visible metadata.  |
|                                            |
|   Badges                                   |
|   Unverified (no badge)                    |
|       Ordinary self-hosted server.         |
|       No trust claim.                      |
|       [ About badges ]                     |
|                                            |
|   Admins                                   |
|   (MC) Mei Chen · Owner · syna:7k2m...     |
|   (AR) Arjun · Admin · syna:9c81...        |
|                                            |
|   [ What this server can see ]             |
|   [ Manage server ]  (owner/admin only)    |
|     Members · Invites · Dashboard          |
+--------------------------------------------+
```

**Purpose.** The signed public identity of a server and the admin management home.
**Decisions.** Name (1–10 characters), avatar, `srv:` ID, fingerprint, description, admins,
badges, and version are the profile. The wireframe shows the ordinary no-badge state; a valid
attestation replaces that row with a tappable `[G] Reference server` (developer release key)
or `[B] Verified server` (verification key, criteria TBD). Tapping it opens SRV-16 Badge sheet
with issuer, subject `srv:` ID, fingerprint, issued date/scope, and the limitations. The
profile is signed by the server key; badges are separate issuer attestations. Android is
read-only except **Manage server** for owner/admin, which opens the limited admin surface;
full management (including server avatar upload) is desktop. **States.** No badge is a
normal state, not an error: Server profile may show a neutral **Unverified** status with "No
badge. No trust claim." and the fingerprint. An invalid/expired/removed attestation shows no
row mark and an **Unverified** warning here and in the badge sheet: "This badge could not be
verified, or is no longer valid. The fingerprint is unchanged." Never silently downgrade.
The badge carries a constant 6–8s low-contrast shimmer. Badge blue `#5AA9FF` and gold
`#F0B429` keep their fixed bg/fg on every theme; Paper White/light bases never darken or
override them. Reduced motion disables the shimmer. An empty description shows "No
description" rather than a blank block. A missing avatar shows
the monogram. Cached profiles show "last verified" offline; a pin change blocks. **A11y.**
Badge rows are text, not color alone; the badge row opens a dialog with focus trapped; admins
read as name + role + short Syna ID; description is not a trust claim.

### 6.3 Chat Info (CHT-05) and lightweight profile sheet

```
Chat Info (opened by the header three-dot action)
+--------------------------------------------+
| <-  Chat Info                              |
|--------------------------------------------|
| (MC) Mei Chen      (check) Verified 29 Nov |
| syna:7k2m... · Chen Home                   |
| [media] [media] [media]          See all   |
|--------------------------------------------|
| Media, files & links                    >  |
| Members                                 >  |
|   (MC) Mei Chen · contact                  |
| Verification                            >  |
| Mute                                Off [ ]|
| Disappearing messages               1 day> |
| Block / report                          >  |
| Delete contact                          >  |
|--------------------------------------------|
| Server                                     |
| (CF) Chen Home          ● Connected        |
|      srv:7k2m...                           |
|      Fingerprint 9c81k 7m2xq 4b3dz ...     |
|      [ View server profile ]               |
|      [ What this server can see ]          |
|      [ Leave server ]                      |
+--------------------------------------------+

Header name/avatar → lightweight profile sheet
+--------------------------------------------+
|                  (MC)                      |
|               Mei Chen                     |
|      (check) Verified · Chen Home          |
|          syna:7k2m...               [QR]   |
|          [ Message ]   [ Verify ]           |
|          View full profile              >  |
|                                            |
|  Name and photo are visible to the server  |
|  and its members; they are not E2EE.       |
+--------------------------------------------+
```

**Purpose.** The three-dot action opens a full page with room for media, members, server
identity, verification, mute, disappearing, and safety actions; the header name/avatar is a
quick profile check instead. **Decisions.** Every DM and group Chat Info carries the same
Server section, so "which server is this?" never requires leaving the chat. Manage server is
**not** in Chat Info; it lives on Server Profile (owner/admin only). Leave is separated with
the SRV-10 consequence copy. Group info adds the group avatar/name/members above this
structure. The profile sheet says names/avatars are server-visible metadata and does not
imply E2EE for them. **States.** Connected/connecting/offline/pin changed; offline keeps
cached server identity and disables network actions; media sections show section-level
errors. **A11y.** The page is a set of labeled sections; the Server section reads "Server,
Chen Home, connected"; View/Leave are distinct actions, not one tappable row; focus returns
to the header control when the sheet closes.

### 6.4 Badge legend (SRV-15)

```
+--------------------------------------------+
| <-  About server badges                    |
|--------------------------------------------|
| [G]  Reference server                      |
|      Gold badge. Signed by the Syna        |
|      developer release key. This marks the |
|      developer/reference instance. It has  |
|      no protocol privileges and is not a   |
|      security guarantee.                   |
|                                            |
| [B]  Verified server                       |
|      Blue badge. Signed by the Syna        |
|      verification key. Verification        |
|      criteria are still being defined.     |
|      It is not an E2EE or moderation       |
|      guarantee.                            |
|                                            |
| (no mark)  No badge                        |
|      Ordinary self-hosted server.          |
|      No trust claim.                       |
|                                            |
| !    A badge that fails signature, issuer, |
|      or expiry checks is not shown.        |
|      If a shown badge disappears, Server   |
|      profile says Unverified; it never     |
|      downgrades silently.                  |
|                                            |
| A server cannot issue a badge to itself.   |
| The app verifies issuer keys shipped with  |
| the release.                               |
+--------------------------------------------+
```

**Purpose.** Make the three badge states and the invalid/removed state understandable
without turning the badge into a security claim. **Decisions.** Gold = developer/reference,
blue = verified, no mark = ordinary, invalid/expired/removed = no row mark plus an
**Unverified** warning on Server profile and in the badge sheet. No badge is shown on Server
profile as a neutral **Unverified** status, not a warning. The server cannot self-issue;
clients verify against pinned issuer keys. Tapping a badge opens SRV-16 Badge sheet; the
legend remains the explainer. Gold and blue use the **same centred SVG checkmark** (12×12
viewBox, centred path) in a rounded-square badge; colour and the text/issuer distinguish them,
never colour alone. The chat-header verified indicator is the same check in a 12dp circle.
Chat-row badges, the Server Profile badge, and the badge sheet carry a constant 6–8s
low-contrast shimmer; reduced motion disables it. Badge blue `#5AA9FF` and gold `#F0B429`
keep fixed bg/fg on every theme; light bases never darken or override them. **A11y.** Each row
is text; the label names gold/blue and the issuer; the shimmer is never the only signal; the
legend is reachable from the chat row long-press,
Server profile, Chat Info, and
the badge sheet. No badge application flow is exposed in v1.

### 6.5 Badge sheet (SRV-16)

```
+--------------------------------------------+
|                  [  ]                      |
|  Server badge                        [X]   |
|--------------------------------------------|
| [G]  Gold · Developer server               |
|      Chen Home                             |
|      srv:7k2m...                   [copy]  |
|      Fingerprint 9c81k 7m2xq ...   [copy]  |
|      Issued 29 Nov 2026 · scope: server    |
|      identity, not messages or people      |
|                                            |
|      Issuer                                |
|      Syna developer release key            |
|                                            |
|      This badge means the server profile   |
|      was attested by the issuer. It does   |
|      not grant message access, prove an    |
|      audit, or guarantee moderation.       |
|                                            |
|      [ View server profile ]      [ Close ]|
+--------------------------------------------+
```

**Purpose.** Explain one badge without leaving the current context. **Decisions.** Opened by
tapping the badge in a Chats row, the server chip, the join preview, Server Home/profile, a
Chat Info Server section, or the Server profile badge area when no row mark remains. Shows
kind (gold developer / blue verified), issuer, subject
`srv:` ID, fingerprint, issued date and scope, and the three limitations. **States.** Invalid
or removed: header becomes `! Unverified`, explains that the attestation failed or is no
longer valid, keeps the unchanged fingerprint, and still offers **View server profile** and
**Close**; no silent downgrade. No badge: the sheet is not shown; Server profile shows a
neutral **Unverified** status with the ordinary-state explanation. Cached attestation works
offline. The badge itself carries the same 6–8s low-contrast shimmer as Chat rows and Server
Profile; the text is the trust signal. **A11y.** Dialog with a title; issuer, subject,
fingerprint, date/scope, and limitations are read as text; focus returns to the badge on
close; reduced motion disables the sheet spring and the shimmer.

## 7. Admin dashboard — Android (limited post-v1 concept)

```
+--------------------------------------------+
| <-  Admin · Chen Home                    |
|--------------------------------------------|
|                                            |
|   Healthy                      09:41       |
|   [ Queue 12 ] [ Storage 1.2G ] [ Members 9 ]|
|                                            |
|   Last backup      2h ago           [OK]   |
|   Fingerprint      9c81k...         [View] |
|                                            |
|   Alerts                                   |
|   ! 1 invite expires today             >   |
|                                            |
|   Invites                              >   |
|   Members                              >   |
|   Bans                                 >   |
|   Audit                                >   |
|                                            |
|   Storage, backup, and logs are managed    |
|   in the desktop app.                      |
+--------------------------------------------+
```

**Purpose.** Limited server health and access on a phone.
**Decisions.** Read-only health; create/revoke invite; ban/unban behind confirmation [H].
The Members destination is the admin-only full directory; ordinary users never see it.
Audit is append-only relative to the application, not root-tamper-evident. No message
content, ever. Server avatar upload, backup, restore, storage, logs, network/TLS, admin keys,
and identity rotation are desktop-only and say so at the action. Desktop is the complete
console. **States.** No alerts still shows health cards. Stale/offline: label metrics "last
updated 09:12". Error: card-level, not a blank page. Locked: hidden. **A11y.** Stat tiles
read as label + value + status; charts have text summaries; "desktop only" is text, not a
grayed icon alone.

## 8. Profile and Settings

### 8.1 Profile (PRF-01)

```
+--------------------------------------------+
| Profile                                    |
|--------------------------------------------|
|                                            |
|              (AR)  [Change photo]          |
|              Arjun                         |
|              syna:7k2m...          [QR]    |
|              On Chen Home         >      |
|                                            |
|   Settings                             >   |
|   Security center                      >   |
|   App lock           On                >   |
|   No recovery                          >   |
|   About                                >   |
|                                            |
|   Account & danger                         |
|   Reset account                        >   |
|                                            |
|   No backup. This device is the only copy. |
|--------------------------------------------|
|   Chats          Contacts         Profile  |
+--------------------------------------------+
```

**Purpose.** The user's identity on the active server, device settings, and a discoverable
way to start over. **Decisions.** There is no top-right settings icon: settings are the rows.
There is no Servers card/list: server switching starts at the fixed-width Chats/Contacts chip
(whole chip → SRV-09 switcher dropdown), and server profile/management lives in Chat Info →
Server Profile and Server Home. The identity card shows the avatar, name, Syna ID/QR, and active-server row;
tapping the server row opens Server Home. Settings opens SET-01; Security Center opens SET-08;
App lock opens SET-09; No recovery opens the plain explainer; About opens SET-11. **Reset
account** is under Account & danger, not buried in Security Center. The no-backup statement is
persistent, not dismissible. **States.** Avatar loads lazily; a failed image keeps the Syna
Glyph and shows a small retry only when the user opens the avatar. Offline: local rows work;
avatar upload is disabled; Reset account is blocked before local deletion. **A11y.** The
identity card is one group: "Arjun, Syna ID 7k2m…, identity on Chen Home"; the avatar says
"Avatar for Arjun"; the no-backup note is read as a statement, not a missing value; Reset
account states its consequences before the typed confirmation.

### 8.2 Settings (SET-01)

```
+--------------------------------------------+
| <-  Settings                               |
|--------------------------------------------|
|   Appearance       Graphite · Coral    >   |
|   Notifications                        >   |
|   Privacy                              >   |
|   Chats, media & storage               >   |
|   Language           English           >   |
|                                            |
|   Security center                      >   |
|   App lock           On                >   |
|                                            |
|   About                                >   |
|                                            |
|   No backup. This device is the only copy. |
+--------------------------------------------+
```

**Purpose.** Device settings, reached from Profile; server-specific settings live in Server
Home, Server Profile, and Chat Info. **Decisions.** Appearance opens SET-02 (preset, accent,
pattern, wallpaper, text size, reduced motion); the row summarizes the current preset and
accent. There is no Servers row and no destructive account action here. No "Chat backup" row
that teases a capability; instead a plain statement. Reset account lives in Profile → Account
& danger, where its confirmation states that your identity on the server is deleted (not just
local data, and not the server's `srv:` key), the server deletes the identity record/mailbox/
queued ciphertext/prekeys/pending uploads/sessions/grants, it is blocked while the identity is
an active group member or server owner, local keys/history/wallpapers/settings are destroyed,
delivered messages cannot be recalled, and there is no recovery. **States.** Local settings work offline; section-level errors only.
**A11y.** Rows are single nodes with role and value; the no-backup note is not dismissible.

### 8.3 Avatar fit and preview (PRF-03)

```
+--------------------------------------------+
| <-  Fit photo                              |
|--------------------------------------------|
|                                            |
|        +----------------------+            |
|        |                      |            |
|        |   complete-frame fit |            |
|        |         +            |            |
|        |       (drag)         |            |
|        +----------------------+            |
|                                            |
|   [ - ]  Zoom  [ + ]        [ Reset ]      |
|                                            |
|   Preview:  (24) (40) (96)                 |
|                                            |
|   This image is visible to the server      |
|   and its members. It is not end-to-end    |
|   encrypted.                               |
|                                            |
|   [ Choose another ]        [ Save ]       |
+--------------------------------------------+
```

**Purpose.** One fit/preview flow for Profile, Group info, and the Server GUI.
**Decisions.** JPEG/PNG/WebP, max 2 MiB, complete-frame fit without automatic crop; preview at the real display sizes;
save uploads with progress. Server avatar upload is desktop-only. **States.** Too large,
unsupported type, decode failure, upload failure with Retry; offline disables Save.
**A11y.** Zoom is a labeled slider with +/− alternatives; the preview is described by
size, not color; the privacy sentence is part of the form.

### 8.4 Appearance (SET-02)

```
+--------------------------------------------+
| <-  Appearance                             |
|--------------------------------------------|
| Base appearance                            |
| (•) Graphite    ( ) Pure Black             |
| ( ) Paper White   ( ) System               |
|                                            |
| Accent                                     |
| (•) Coral  ( ) Teal  ( ) Indigo  ( ) Amber |
|                                            |
| Chat background                            |
| Pattern                                    |
|   None · Dots · Grid · Waves · Noise       |
|   · Crosshatch · Rings                     |
|   [ None                            v ]    |
| Wallpaper  None            [Choose]        |
|   +--------------------------------+       |
|   |   preview: Chat conversation    |      |
|   +--------------------------------+       |
|   Dim   [ --------o-------- ]  35%         |
|   Blur  [ ---o------------- ]  8dp         |
|                                            |
| Text size           Default          >     |
| Density             Comfortable      >     |
| Reduced motion      Off              [ ]   |
|                                            |
| Body text sample: The server relays        |
| ciphertext. This device is the only copy.  |
|                                            |
| [ Save ]                                   |
+--------------------------------------------+
```

**Purpose.** Make the app comfortable and personal without weakening hierarchy or trust.
**Decisions.** Presets are Graphite (default), Pure Black, Paper White, and System; optional
Midnight/Sand/Forest appear only after contrast validation. The accent is Coral, Teal,
Indigo, or Amber, independent of the preset. Pattern is static and low-contrast (2–6%);
None is the default; the set is None/Dots/Grid/Waves/Noise/Crosshatch/Rings. Wallpaper is
optional, local-only, cropped/dimmed/blurred in SET-13, and applies only to Chat conversations
in v1; it never appears on the Chats list. Per-chat wallpapers are v1.1. Text size is
Small/Default/Large over chat/row/preview type, not whole-UI zoom; density is
Comfortable/Compact. Both are bounded presets, not free-form pinch/zoom or layout scaling.
Density keeps 48dp targets and never hides labels; 200% system font still applies. Reduced
motion lives here. **States.** Live preview; save failure keeps the previous appearance; a
bright wallpaper auto-raises dim and warns; body text stays AA at 200% scale with Large +
Compact. **A11y.** Presets and accents are radio lists with text labels,
not color swatches alone; patterns are named; text size/density are labeled lists; the
preview includes readable sample text and explicitly shows the Chats list without the
wallpaper.

**Light-theme completeness.** Paper White and light System/custom bases use a light device
frame and light tokens for every theme-resolved surface: status/navigation bars, app bar,
sheets, dialogs, menus, inputs, bubbles, cards, scrims, and pressed/disabled states. No
component may fall back to a dark token because it lacks a light override; missing light
tokens are a test failure. Badge fills are fixed and are not theme-resolved: blue `#5AA9FF`,
gold `#F0B429`, with fixed dark foregrounds; light themes never darken or override them. The
preview must not flash a dark launch frame.

### 8.5 Wallpaper crop and dim (SET-13)

```
+--------------------------------------------+
| <-  Wallpaper                              |
|--------------------------------------------|
|   +----------------------------+           |
|   |       image crop           |           |
|   |           +                |           |
|   +----------------------------+           |
|   [ - ]   Zoom   [ + ]      [ Reset ]      |
|                                            |
|   Dim   [ --------o-------- ]  35%         |
|   Blur  [ ---o------------- ]  8dp         |
|                                            |
|   Preview with chat rows and 200% text     |
|                                            |
|   This image stays on this device, is      |
|   encrypted at rest, and is never uploaded.|
|   It is not E2EE because it never leaves   |
|   the device.                              |
|                                            |
|   Applies to Chat conversations in v1,     |
|   never the Chats list.                    |
|   Per-chat wallpapers are v1.1.            |
|                                            |
|   [ Choose another ]        [ Save ]       |
+--------------------------------------------+
```

**Purpose.** Keep text legible over a personal image without turning it into a server asset.
**Decisions.** Square or portrait crop with pan/zoom; dim 0–60% and optional blur 0–20dp;
pre-render to screen size. The image is stored locally, encrypted at rest with the client data
key, never uploaded, and excluded from recents and notifications. It is drawn only on the Chat
conversation surface; the Chats list keeps the base preset and at most a subtle static pattern.
Dim automatically rises if the image would break body-text AA; warn rather than silently
lowering readability. A pattern or wallpaper never identifies the server; the server
name/badge remain visible. Theme and wallpaper changes crossfade over 240ms, pattern over
180ms, after decode; no parallax or scroll animation; reduced motion swaps instantly.
**States.** Unsupported/too large/decode/write error keeps the previous wallpaper and offers
Retry or Choose another. **A11y.** Zoom is a labeled slider with +/−; dim and blur are labeled
sliders; the privacy note is part of the form; at 200% font scale the crop preview keeps
readable sample text.

## 9. Security center

```
+--------------------------------------------+
| <-  Security center                        |
|--------------------------------------------|
|   This device                              |
|   App lock             On                  |
|   Screen security      Off                 |
|   Recovery             None                |
|     This device is the only copy.          |
|                                            |
|   Identity                                 |
|   Arjun · syna:7k2m...              [QR]    |
|                                            |
|   Verified contacts                        |
|   Mei Chen             Key · 29 Nov    >   |
|   Lina Wu              Not verified    >   |
|                                            |
|   Server pins          2 pinned       >   |
|                                            |
|   [ Lock now ]                             |
|                                            |
|   Reset account lives in Profile →         |
|   Account & danger.                        |
+--------------------------------------------+
```

**Purpose.** Device, contacts, and server trust in one place. **Decisions.** "Not verified" is
neutral, not an error. The chat-header verified state uses a circular check and a date; the
safety-number screen keeps the key action. Fingerprints are copyable. The
Server pins row opens pin details/Server Profile for review, never a switcher. The
destructive **Reset account**
flow lives in Profile → Account & danger; Security Center points there instead of duplicating
it. **States.** Works fully offline; no verified contacts shows an explainer. **A11y.**
"Recovery: none" is read as a statement, not a missing value.

## 10. Server GUI — first-run wizard

The wizard has seven screens: 1 welcome/language · 2 data folder · 3 network · 4 TLS ·
5 start + setup code · 6 owner claim · 7 first invite + connection test. The three phases in
J8 are groups of these screens, not three screens. The server name is 1–10 characters and
is signed; the avatar is optional and can be added later in **Settings → Server profile**.

### 10.1 Start and setup code (step 5)

```
+--------------------------------------------------------+
| Syna Server                                      _ [] X |
+--------------------------------------------------------+
| Step 5 of 7 · Start server                             |
|                                                        |
|  Start the server and show the setup code               |
|                                                        |
|    Setup code                                          |
|    +--------------------------------------------+      |
|    |   K7M2X-9QXAB               [ QR code ]    |      |
|    +--------------------------------------------+      |
|                                                        |
|    Expires in 14:32 · one use. The first client to      |
|    redeem this code becomes the owner. Only a hash is   |
|    stored.                                              |
|                                                        |
|    [ Copy code ]   [ Regenerate ]   [ Start server ]    |
|                                                        |
|    Advanced: bind an administrator public key           |
|                                                        |
|                              [ Back ]   [ Continue ]    |
+--------------------------------------------------------+
```

**Purpose.** Start the server and bind ownership without a cloud account. **Decisions.**
The desktop GUI displays the code and QR; the Android client redeems it. Setup code and
invite flow are never interchangeable; the code is prominent, with TTL and QR; the headless
path prints the same code and writes a 0600 file. **States.** Expired code shows Regenerate;
port/permission errors are caught in the network/TLS steps. **A11y.** The code is
selectable, copyable, and read in grouped characters; the countdown is not the only TTL
cue.

### 10.2 Owner claim — Android (ONB-04 / SRV-00)

```
+--------------------------------------------+
| <-  Claim this server                      |
|--------------------------------------------|
|                                            |
|   [CF] Chen Home                         |
|        chat.example.com:8443               |
|                                            |
|   Setup code                               |
|   [ K7M2X-9QXAB                        ]   |
|   [ Scan QR ]                              |
|                                            |
|   Server fingerprint                       |
|   9c81k 7m2xq 4b3dz ...                    |
|   [ Pinned by this setup link ]            |
|                                            |
|   This makes you the owner of Chen Home. |
|   Only claim a server you or someone you   |
|   trust operates.                          |
|                                            |
|   [ Claim server ]                         |
+--------------------------------------------+
```

**Purpose.** Redeem the desktop setup code from the phone. The link
`syna://setup?v=1&h=<url>&fp=<fingerprint>&c=<code>` opens this screen, never the normal
join screen; the code can also be entered manually or scanned from the desktop QR.
**Decisions.** The fingerprint is checked before claim; the claim signature includes the
server nonce and the setup token; the code is one use. **States.** Expired/used: ask the host
to regenerate. Already claimed: no takeover; show the existing owner. Fingerprint mismatch:
block. Unreachable: Retry. **A11y.** Code grouped and copyable; countdown not the only TTL
cue; fingerprint read as Crockford base32 groups of five.

After the owner claim, step 7 creates the first invite and runs a connection test from the
dashboard.

### 10.3 Server GUI — Server profile (Settings)

```
+--------------------------------------------------------+
| Syna Server · Settings · Server profile                 |
+--------------------------------------------------------+
|                                                        |
|   (CF)  Chen Home                      [Change]      |
|         9 characters · signed                          |
|                                                        |
|   Name        [ Chen Home________________ ]  9/10    |
|   Description [ A home for the Chen family.  ]         |
|                                                        |
|   srv:7k2m...                                  [copy]  |
|   Fingerprint 9c81k 7m2xq 4b3dz ...            [copy]  |
|   Version 2.0                                          |
|                                                        |
|   Badges                                               |
|   No badge                                              |
|       Ordinary self-hosted server. No trust claim.      |
|       Badges are issuer attestations, never self-set.   |
|       [ About badges ]                                 |
|                                                        |
|   Admins                                               |
|   (MC) Mei Chen · Owner · syna:7k2m...       [Manage]  |
|                                                        |
|   [ Save profile ]                                     |
+--------------------------------------------------------+
```

**Purpose.** Give the server a signed, human-readable identity and manage its avatar. The
avatar uses the same complete-frame fit/preview flow as user and group avatars (2 MiB, JPEG/PNG/
WebP); **Change** opens the fitter and previews the 24/40/96dp sizes. The name field is
limited to 10 characters and shows a counter. **Decisions.** The profile is signed by the
server key; a badge is a separate issuer attestation and cannot be set here. The screen says
"Server name and avatar are visible to members and stored by the server; they are not
end-to-end encrypted." **States.** Saving shows progress and keeps the old profile on
failure; an invalid/removed attestation shows **Unverified** and is never silently
downgraded; a name over 10 characters disables Save with an inline error. **A11y.** Name
counter is text; the avatar has a "Change server avatar" label; preview sizes are labeled;
the badge row reads its issuer and the "not a security guarantee" limit.

## 11. Server GUI — dashboard

```
+--------------------------------------------------------------------+
| Syna Server · (CF) Chen Home             Connected   v2.0  _ [] X |
+----------------+---------------------------------------------------+
| * Overview     |  Health                                           |
|   Invites      |  [ Process OK ] [ Queue 12 ] [ Storage 1.2G ]     |
|   Members      |  [ Last backup 2h ] [ Uptime 4d ]                 |
|   Bans         |                                                   |
|   Groups       |  Traffic (24h)          Envelopes (24h)           |
|   Storage      |  +----------------+     +----------------+        |
|   Logs         |  |      /\        |     |   |  |         |        |
|   Backup       |  |  /\_/  \___    |     |  |  |         |         |
|   Audit        |  +----------------+     +----------------+        |
|   Settings     |                                                   |
|   Updates      |  Alerts                                           |
|                |  ! 1 invite expires today             [Review]    |
|                |                                                   |
|                |  Recent admin actions                             |
|                |  Mei created invite "For Arjun"         09:12     |
|                |  Mei banned "Kai"                       08:40     |
|                |                                                   |
|                |                                                   |
+----------------+---------------------------------------------------+
```

**Purpose.** Calm, complete administration. **Decisions.** Persistent status
strip; sidebar of eleven destinations; health cards before charts; admin actions show
metadata only, never message content. Destructive actions live in Members/Bans with
avatar/Syna Glyph confirmation; restore/wipe require typing the server name. **States.** First run
with no data: health cards still populate, charts show "No traffic yet". Backup missing:
warning card, not a modal. Offline: "Server process unreachable" banner with restart
action. **A11y.** Charts have summary text; status is icon + label; tables are keyboard
navigable with visible focus.

## Cross-screen states

```
OFFLINE BANNER (under app bar)
+----------------------------------------------+
| ! Offline — messages will send when connected|
+----------------------------------------------+

APP LOCK (full screen, content hidden)
+----------------------------------------------+
|                 (o) syna                     |
|              Unlock Syna                     |
|           [ Use fingerprint ]                |
|           Use device PIN                     |
+----------------------------------------------+

NEW IDENTITY (blocking full screen, no composer)
+----------------------------------------------+
|  Mei has a new Syna ID                       |
|  Her old identity is unreachable. This can   |
|  happen after a reinstall. Add and verify    |
|  the new identity to continue.               |
|  [ Add new identity ]   [ Not now ]          |
+----------------------------------------------+

BADGE INVALID OR REMOVED (Server profile / badge sheet; no row mark)
+----------------------------------------------+
| !  Unverified                                |
|    This badge could not be verified, or is   |
|    no longer valid. The fingerprint is       |
|    unchanged. No trust claim.                |
|    [ View server profile ]        [ Close ]  |
+----------------------------------------------+

VOICE PERMISSION (inline, above composer)
+----------------------------------------------+
| ! Microphone access is off.                  |
|   [ Open settings ]              [ Dismiss ] |
+----------------------------------------------+

BURN COUNTDOWN (above composer, in chat)
+----------------------------------------------+
|  Burn after reading · 0:08 remaining         |
+----------------------------------------------+

BURNED TOMBSTONE (message placeholder, no content)
+----------------------------------------------+
|  Burned · 30 seconds                         |
+----------------------------------------------+

UPLOADING AVATAR (over the avatar)
+----------------------------------------------+
|  (AR)  [ 2dp progress ring ]  Uploading…     |
|  [ Cancel ]                                  |
+----------------------------------------------+

RESET ACCOUNT (full screen, final step)
+----------------------------------------------+
| <-  Reset account                          |
|--------------------------------------------|
|  This deletes your server-side identity    |
|  on Chen Home, not just local data.        |
|                                            |
|  - Your identity record, mailbox, and      |
|    queued ciphertext are deleted.          |
|  - Local keys, history, wallpapers, and    |
|    settings are destroyed.                 |
|  - Messages already delivered cannot be    |
|    recalled. There is no recovery.         |
|                                            |
|  Type RESET to confirm                     |
|  [ ______________ ]                        |
|                                            |
|  [ Cancel ]          [ Reset account ]     |
+----------------------------------------------+
```

**State rules.** Cached content is readable offline; only network actions are disabled.
Locked hides content before any animation. Blocking security states have no one-tap accept
and no dismiss by tapping outside. Security states (pin change, new identity, invalid or
removed badge) appear immediately; they do not animate in. Every error names the failed
action and one next step. **Delivery state is one quiet `Sent`/`Seen` line below the last
outgoing message/run, never a per-bubble tick.** `Sent` means the server accepted the
envelope; `Seen` requires a client receipt. A server ACK never becomes device delivery or
`Seen`; group per-member detail lives in Message info. **Timestamps** appear only at a
five-minute gap or day/date boundary, centered; continuous messages repeat none; exact time
is in Message info and accessibility metadata. A burn countdown is text; it does not pulse or
flash. A "Burned" tombstone means the local copy is gone, not that the recipient's copy is
gone. Reset account is a full-screen typed-confirmation flow, not a toast or a single dialog.
Light themes must render the device frame and every surface with light tokens; a dark fallback
is a defect. Text size/density presets never shrink a touch target below 48dp or hide a
label, badge, chevron, or status.

## Open questions

- Onboarding identity vs first-server identity: frames assume the first join binds the
  onboarding identity; later servers create new. Needs a protocol decision.
- Do group history gaps start at join? The frames assume yes; confirm with membership
  design.
- Android admin scope: frames assume overview/invites plus ban/unban behind confirmation
  [H]; the desktop remains the full console. Does ban/unban ship in v1.x?
- Server badge verification criteria/process, issuer key rotation, badge-sheet copy, and
  shimmer intensity within the decided 6–8s constant. The frames show gold, blue, no badge,
  invalid, and removed; the blue criteria are explicitly TBD. Badge blue `#5AA9FF` and gold
  `#F0B429` keep fixed bg/fg on every theme; light bases never darken or override them.
- Avatar moderation/removal and whether the server re-encodes uploads. The frames show
  owner/admin edit and a generated fallback; they do not show a report flow.
- Burn receipt semantics vs the ordinary receipts switch, group completion fallback when a
  member never opens, and whether the sender's copy deletes on first receipt or all
  receipts. The frames assume all current members / TTL or bounded fallback.
- Voice codec/bitrate and whether the waveform uses real amplitude data or a simple progress
  track. The 5:00 cap is fixed.
- Chat row/server chip at 200% font with a 10-CJK-character server name: ellipsize inside the
  fixed 180dp chip and keep the badge/chevron, or collapse to an icon-only chip? Current
  frames ellipsize and keep the full value in Chat Info/Server Home.
- Chat Info density: stacked sections vs tabs for media/files/links, members, server,
  verification, mute, disappearing, and block/report. The lightweight profile sheet for a DM
  vs a group is also open.
- Server switcher dropdown: row density, whether **Server Home** sits in the header or
  footer, edge flipping/scrolling near the screen edge, and the 200% font layout. The whole
  180dp chip opens the 276dp anchored menu; no ALL row/toggle exists.
- Text size/density: Small/Default/Large and Comfortable/Compact are bounded presets; exact
  multipliers and compact row heights need validation at 200% system font on 320dp.
- Light theme completeness: every theme-resolved surface must use a light token on Paper
  White/System light/custom light bases; a dark fallback or dark launch frame is a defect.
  Badge fills are fixed by design and must not be darkened or overridden on light themes.
- Reset account: exact owner/group preconditions, offline behavior, multi-server handling,
  and whether the typed `RESET` is paired with a fresh identity signature in addition to the
  device credential. The frames require both typed confirmation and a credential.
- Timestamp/receipt rules are fixed at five minutes/day boundary and one below-run
  `Sent`/`Seen`; group `Seen` semantics (all members vs any) remain open.
- Should the server fingerprint use QR as well as text? Recommended on desktop and join.
- Appearance: wallpaper contrast limits, encryption/backup behavior, per-chat wallpapers
  (v1.1), and pattern asset ownership. v1 is one wallpaper across Chat conversations; the
  Chats list never shows it.
- ALL multi-server aggregation (v1.1) and LAN Link (v2): no v1 frame is designed; v1 keeps
  one active server. When ALL is drawn, rows keep server names/badges and every send names
  the target server. Roadmap: [`../roadmap.md`](../roadmap.md).
- Coral, Teal, Indigo, and Amber are selectable accents; custom accent colours are deferred.
  Optional Midnight/Sand/Forest bases remain contrast-pending. Badge gold/blue have separate
  semantic fg/bg tokens, never the accent tokens.
