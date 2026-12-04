# Information Architecture — Syna

Status: M0.1 proposal updated 2026-11-30 from `docs/00-decisions.md` §8 and §8.9 (UI
feedback round 2). It does not overrule the decisions. **[H]** marks a hypothesis to test.

Implementation note (2026-12-04): Android now has a verified join/claim preview
(SRV-02, without inviter/badge data), a device-credential App lock (LOCK-01/SET-09),
a tap-to-view burn cover (CHT-15 recipient side), message info, group member
profiles, a full-screen Server details page (including Leave server, member
directory, relay-visibility notes, and a verified Change server address flow),
and a Security view that reports
device-lock, app-lock, verified-contact, and server-pin state. The desktop admin
console remains a supervisor rather than the full admin surface described below;
the remaining server admin pages are partial.

## 1. Principles

1. **Three questions, always answerable.** Which server am I in? Which identity am I
   using? Is the app connected? Every primary screen carries server context: the server
   chip on Chats and Contacts, the identity card's active-server label on Profile.
2. **Chats are home; Contacts are people; Profile is you.** The server is a place, not a
   fourth tab. Server Home is reached from the server chip's anchored switcher dropdown or
   from the Server section in any Chat Info. Profile has no Servers list and no top-right
   settings icon; its rows are
   the settings, plus a discoverable **Reset account** action under Account & danger.
3. **One back stack, one page-level modal.** Chat Info is a full-screen page; profile sheets
   and pickers are lightweight overlays. One sheet or full-screen task at a time; no stacked
   modals. Back always returns to the thing the user was doing.
4. **Security is contextual, not a mode.** No "secure chat" toggle. Safety numbers and
   new-identity states appear at the relationship level; server fingerprints appear at
   join, in Chat Info, and in Server Home/profile.
5. **Protocol consequences are visible.** Per-server state, group history policy, member
   caps (100 maximum, server-configurable lower), queued delivery, voice duration, and the
   limits of disappearing messages are explained where they happen.
6. **The server profile is an identity object, not a settings page.** Name, avatar, `srv:`
   ID, fingerprint, description, admins, and badges are signed and readable; administration
   is a separate, limited action.
7. **Desktop admin is complete; Android admin is a convenience.** The Compose Desktop GUI
   owns setup, backup, storage, logs, server avatar, and bulk moderation.

## 2. Mental model

```
DEVICE
  app lock, device credential, local database, language
  appearance: theme preset, accent, pattern, local wallpaper
    (wallpaper applies to Chat conversations only, never the Chats list)
    └── SERVER PROFILE (one active at a time in v1)
          server identity: srv: ID + pinned fingerprint
          signed server profile: name (1-10), avatar, description, admins, version
          separate issuer attestations: server badges (not part of the profile signature)
          identity key pair + display name + Syna ID
          contacts, chats, groups, verification state, per-server settings
              └── CONVERSATION
                    messages, voice notes, attachments, disappearing timers
```

**[H]** The identity created at onboarding can be admitted to additional servers; the same
Syna ID is reused, while contacts, chats, groups, sessions, and unread state stay isolated
per server. The UI says "identity on this server", never "account". Switching servers is
switching social worlds; the chrome must say so.

Avatars (user, group, server) are **server-visible metadata** in v1. The server stores the
image and serves it to authenticated members; avatars are not E2EE. The privacy panel says
this plainly. A generated Syna Glyph, group glyph, or server monogram stands in when no
avatar exists or loading fails.

| Term | Meaning in UI | Never call it |
|---|---|---|
| Server | A self-hosted Syna instance, identified by address + `srv:` ID + fingerprint | Account, workspace, org |
| Server profile | The signed identity card of a server: name, avatar, description, admins, plus the badge area (tap for the badge sheet) | Server settings |
| Server Home | Your membership home for the active server: state, identity, switch, leave | Server settings page |
| Server badge | A signed attestation about a server, issued by the developer or verification key | Security guarantee, audit badge |
| Identity | The key pair and profile shared across the servers saved on this device | Account, login, user |
| Onboarding identity | The identity created on this device at first launch | Setup identity, account |
| Syna ID | Short self-certifying user identifier, with checksum | Username, handle |
| `srv:` ID | Short server identifier, same Crockford display encoding as Syna ID, distinct prefix | Server address |
| Invite | Single-use code/link/QR that joins a server | Setup code, password |
| Setup code | One-time code displayed by the server GUI and redeemed by the owner's client | Invite, password |
| Safety number | Per-contact comparison value: 12 groups of five decimal digits | Fingerprint (reserved for server) |
| Server fingerprint | Pinned server identity, Crockford base32 groups of five | Safety number, hex |
| Avatar | A user, group, or server image; server-visible metadata, not E2EE | Profile photo (when implying privacy) |
| Disappearing messages | Per-chat timer: off / 1 hour / 1 day / 7 days, starts at send | Burn after reading |
| Burn after reading | Per-message timer: 8 s / 30 s / 2 min, starts when the recipient opens | Disappearing messages, screenshot-proof |
| Voice message | An audio attachment with duration, recorded in the composer | Call, voice room |
| Chat Info | Full-screen page opened by the chat header's three-dot action: media/files/links, members, Server section, verification, mute, disappearing, block/report | Chat settings, three-dot sheet |
| Reset account | Deletes your identity on the active server (the server-side identity, not the server's `srv:` key) after owner/group preconditions, then local keys, history, wallpapers, and settings; returns to onboarding; irreversible | Sign out, log out, delete local data |

## 3. Navigation model

**Bottom navigation, three destinations, always visible: Chats · Contacts · Profile.**
There is no fourth destination and no Settings tab. Settings is a row inside Profile.
Badges appear on Chats (unread total); admin attention appears inside Server Home, never as
an engagement badge.

v1 keeps **one active server connection and one visible chat context**, while allowing
multiple saved servers to switch explicitly and optionally sync in the background. There is
no ALL toggle, aggregate inbox, or dead LAN Link switch in the v1 UI. **ALL** multi-server
aggregation is v1.1; **LAN Link** is a v2 exploration, not a v1 feature or a v1 screen. The
roadmap entries live in [`../roadmap.md`](../roadmap.md); when ALL is designed, Chats rows
keep server names/badges
and every send names the target server.

```
┌─────────────────────────────────────────────┐
│ [ (CF) Chen Home  ●  ▾ ]  search      +   │  Chats top bar
├─────────────────────────────────────────────┤
│                                             │
│  Chats                                      │
│                                             │
├─────────────────────────────────────────────┤
│   Chats         Contacts         Profile    │  bottom nav, 80dp
└─────────────────────────────────────────────┘
```

- **Server chip** (top-left on Chats and Contacts) has a fixed **180dp** width. It shows the
  server avatar, name (max 10 characters, ellipsized inside the fixed slot), a
  connection-state dot with a text label for accessibility, the server badge when present,
  and a chevron. The name never grows or shrinks the chip; the avatar, badge, and chevron
  keep their slots. Tapping the chip opens the **SRV-09 Server switcher dropdown** anchored
  directly below it: 276dp wide, no dim scrim, outside-tap closes, 160ms fade/translate.
  Rows show avatar, name, badge, `srv:` short ID, connection state, and an active check;
  selecting a profile switches the active server. The badge is a separate target for
  **SRV-16 Badge sheet**. The dropdown also offers **Add server** and a **Server Home**
  shortcut for the active profile. ALL is v1.1 and never appears as a row or toggle.
  The chip's accessible label reads "Chen Home, connected, server list"; each row announces
  active state and that selecting switches identity.
- **Chats** mixes DMs and groups for the active server. A row shows the chat avatar, chat
  name, a small server name (max 10 characters) plus badge after the name, preview, time,
  and unread count. Chat-list badges carry the same very slow 6–8s shimmer as Server Profile
  and the badge sheet; the chip badge uses the same slow sheen, and reduced motion disables it.
  Tapping one opens the badge sheet. Full
  server identity lives in Chat Info and Server Home, never in a "Powered by" sentence on
  every row.
- **Contacts** lists the user's contacts on the active server. It is not a server-wide
  member directory: no name search, no enumeration, no address-book upload. Add by QR or
  exact Syna ID. Group chats stay in Chats; groups are not listed as contacts.
- **Profile** contains the identity card (avatar, name, Syna ID/QR, active server),
  Settings, Security Center, App lock, the no-recovery notice, About, and an **Account &
  danger** section with **Reset account**. There is no top-right settings icon and no
  Servers card/list; settings are the rows in Profile. Server switching is via the
  Chats/Contacts chip.
- **Server Home** is the active server's membership home, reached from the chip's **Server
  Home** shortcut or a Chat Info Server section: name, avatar, badge, address, state, `srv:`
  ID, fingerprint, your identity, member count, a **Switch server** row that
  opens the same SRV-09 dropdown, View server profile, "What this server can see", and
  leave. The Address row also offers **Change address** (SRV-17). Ordinary users see the
  member count but no server-wide directory; group members see
  their group's member list inside Chat Info. Administration lives on the Server Profile page,
  not on Server Home.
- **Server profile (SRV-14)** is the signed public identity page: avatar, name, `srv:` ID,
  fingerprint, description, admins, badges, version, **Manage server** (owner/admin), and
  "What this server can see". It is reachable from Server Home and from the Server section of
  every Chat Info. Admin management lives on this page.
- **Chat Info (CHT-05; GRP-02 for groups)** is a full-screen page opened by the chat header's
  three-dot action. It carries media/files/links, members (group), the same **Server**
  section, verification, mute, disappearing settings, and block/report. The Server section
  has server avatar, name, badge, `srv:` ID, fingerprint, state, View server profile, What
  this server can see, and Leave server. Tapping the chat header name/avatar opens a
  lightweight profile sheet instead.
- **Settings** is device-global; server-specific settings live in Server Home, Server
  Profile, and Chat Info. Notifications holds global defaults and per-server channels. There
  is no Servers list in Settings or Profile.
- **Search** is local, over decrypted local data on the active server. There is no global
  search across servers and no server-side content search.
- **Compose** is a full-screen task from Chats (new message, new group). Attachments, voice,
  and burn selection are composer sheets.
- **Back** from a tab root exits the app; from a chat returns to the list preserving scroll;
  from a full-screen task returns to its origin.
- **Notification tap** routes through the server switch first if inactive, shows a 200 ms
  switching state, then opens the chat. Locked app unlocks first.
- **Tablet/foldable [H]:** two-pane list-detail at ≥ 840dp; phone layout is the v1 priority.
- **App lock** is a full-screen overlay above the nav graph, not a separate destination.
- **Android admin** is deliberately limited. **Manage server** opens ADM-01/ADM-02 (overview,
  invites, member ban/unban [H]); storage, backup, restore, logs, network/TLS, admin keys,
  server identity rotation, and server avatar upload stay in the Compose Desktop GUI.

### Chat row server mark

```
+--------------------------------------------------+
| (MC)  Mei Chen   Chen Home          14:32  (2) |
|       Sent the photos                            |
+--------------------------------------------------+

Badged variant (active server has a valid attestation):
+--------------------------------------------------+
| (MC)  Mei Chen   Syna Dev [G]         14:32  (2) |
| (AK)  Aki        Syna Dev [G]         09:41      |
+--------------------------------------------------+
```

The ordinary frame shows no badge, which is the normal self-hosted state. The variant shows
the slow-shimmer mark when an attestation is valid.

- Chat name 16/24 semibold, one line. Server name 12/16 `text-secondary`, max 10
  characters, preceded by an 8dp gap; no separator dot. Badge 12dp immediately after: a
  badge surface with a **centred SVG checkmark**, not a baseline text glyph. Gold and blue
  use the same check; colour and the accessibility label distinguish them.
- The badge is an icon, not a sentence, but it is tappable. Tapping it opens **SRV-16 Badge
  sheet**; the 12dp mark gets an expanded 48dp hit target without changing row height. Long-
  press opens the row's context sheet, which includes a server identity block and an **About
  badges** link to **SRV-15 Badge legend**. Desktop hover/focus opens the same badge sheet.
  Chat-list badges carry a constant 6–8s low-contrast sheen; reduced motion disables it. The
  sheen is never the only trust signal.
- Overflow: the chat name ellipsizes first; then the server name ellipsizes from the end;
  the badge stays. If less than 4 server-name characters fit (for example at 200% font on a
  320dp screen), the server name hides visually and the badge remains. Chat Info and Server
  Home always show the full value. The row is never made two lines for the server name.
- Accessibility label order: chat name, server name, badge meaning (only when a badge is
  present), unread/time, preview. Example: "Mei Chen, Chen Home, 2 unread, 14:32, Sent
  the photos." When the server has a badge, insert "gold badge, developer reference server"
  after the server name. No badge is not announced on every ordinary row; the legend
  explains the absence. If a previously seen badge is invalid or removed, Server profile and
  the badge sheet announce **Unverified**; the chat row simply shows no badge.

### Badge language

| State | Mark | Meaning | UI copy |
|---|---|---|---|
| Gold | Centred SVG check on a rounded-square gold badge | Developer/reference server; attestation signed by the developer release key | "Reference server. Signed by the Syna developer release key. Not a security guarantee." |
| Blue | Centred SVG check on a rounded-square blue badge | Verified server; attestation signed by the Syna verification key | "Verified server. Signed by the Syna verification key. Verification criteria are still being defined." |
| None | No mark | Ordinary self-hosted server | "No badge. No trust claim." Server profile may show a neutral "Unverified" status. |
| Invalid / expired / removed | No row mark; warning on Server profile and badge sheet | Attestation failed signature/issuer/expiry checks, or a previously shown badge is no longer valid | "Unverified. A badge was presented but could not be verified, or is no longer valid. The server fingerprint is unchanged. No trust claim." |

The server cannot issue a badge to itself. Clients verify the attestation against pinned
issuer keys shipped in the app; an invalid attestation shows no row badge, and a badge that
disappears is never silently downgraded: Server profile and the badge sheet show the
**Unverified** warning. Gold and blue intentionally use the same centred check glyph (12×12
viewBox, centred path) in a rounded-square badge; colour is not the only signal because the
row label, badge sheet, issuer, and legend text carry the meaning. A badge is a UI trust signal about the server's operator/issuer; it
is not an E2EE guarantee, an audit of the server, or a moderation guarantee. Gold marks the
developer/reference instance, which has no protocol privileges and no special client
behavior. Gold/blue are never used for warnings or for contact verification, and the contact
verification key remains a separate mark.

Tapping a badge, or the Server profile badge area, opens **SRV-16 Badge sheet**. The sheet
shows the badge kind (gold developer / blue verified), issuer, subject `srv:` ID, server
fingerprint, issued date and scope, and what the badge does **not** mean: no message access,
no audit, no moderation guarantee. Actions: **View server profile** and **Close**. The sheet
is local and works offline; it never turns the badge into a link or a self-claim. Chat-row
badges, the Server Profile badge, and the badge sheet carry a constant 6–8s low-contrast
surface shimmer; reduced motion disables it. Badge colours are fixed across themes: blue
`#5AA9FF`, gold `#F0B429`, with fixed dark foregrounds; Paper White/light bases never darken
the fills or override badge bg/fg. The shimmer is never the only trust signal, and a badge that
fails verification is never silently downgraded.

### Timestamps, receipts, and message info

- **Timestamp gap rule.** A centered timestamp appears only when at least five minutes have
  passed since the previous message, or at a day/date boundary. Continuous messages show no
  repeated per-bubble timestamps. The exact time remains in **CHT-07 Message info** and in
  each message's accessibility metadata.
- **Delivery/read.** One quiet `Sent` or `Seen` line sits below the last outgoing message or
  outgoing run, not on every bubble. `Sent` means the server accepted the envelope; `Seen`
  requires a client read receipt. A server ACK never renders as device delivery or Seen. In
  groups, per-member server acceptance, client delivery when receipts are on, and burn status
  live in Message info. No per-bubble clock/check/double-check glyphs.
- **Receipts off.** If read receipts are off, `Seen` never appears; `Sent` may still appear.
  Burn messages require their own minimal receipt regardless of the ordinary receipts
  setting. The UI never claims more than the protocol state proves.
- **Message info.** Opened by long-press on a message or via Chat Info; shows exact time,
  server acceptance, per-member client delivery/read when receipts are on, and per-member
  burn status for group burn messages.

## 4. Screen inventory

IDs are stable references. Existing IDs are retained; new screens are appended. `CHT-05` is
the full Chat Info page; `GRP-02` is its group variant.

**Bootstrap**
- **ONB-01 Welcome** — E2E, self-hosted, no account; create identity or use invite.
- **ONB-02 Identity setup** — name, optional avatar, generated glyph preview; Continue.
- **ONB-03 No recovery** — plain consequence + required acknowledgement; Continue.
- **ONB-04 Claim server / SRV-00** — setup-link preview from the desktop GUI QR or
  `syna://setup`: server, fingerprint, code; claim the first owner identity. Never reached
  from Join a server.
- **LOCK-01 Unlock** — biometric or device credential gate.
- **SRV-01 Join server** — invite link, invite code, QR, or manual address; go to preview.
  Setup codes are rejected here; an owner-only **Claim this server** link opens ONB-04.
- **SRV-02 Join preview** — server profile summary (avatar, name, badge, description,
  fingerprint), inviter, identity notice (first join reuses the onboarding identity; later
  servers create a new one); Join.
- **SRV-03 Join result** — connecting, success, or one specific failure.

**Chats, contacts, verification**
- **CHT-01 Chat list** — DMs and groups for the active server; server mark on each row.
- **CHT-02 Search** — local chats and messages on this server.
- **CHT-03 New message** — contact picker, shared with CON-02; scan QR, add by ID.
- **CHT-04 Chat** — messages, voice, attachments, replies, disappearing state, last-outgoing
  `Sent`/`Seen`, timestamp gaps, 12dp circular verified check in the header; Send.
- **CHT-05 Chat Info** — full-screen page from the header three-dot action: summary with
  media/files/links preview, members (group; contact row for a DM), verification, mute,
  disappearing settings, local **Block/Unblock**, and the **Server** section. Names and
  avatars shown here remain server-visible metadata. A local **Delete contact** action
  removes the 1:1 history and hides the contact without blocking them or changing group
  membership. Report is not implemented yet.
- **CHT-06 Media, files & links** — local gallery, file list, and link list for this chat,
  reached from Chat Info.
- **CHT-07 Message info** — exact time, server acceptance, per-member client delivery/read
  when receipts are on, and per-member burn status for group burn messages.
- **CHT-08 Safety number** — QR + grouped number; mark verified.
- **CHT-09 Contact profile sheet** — lightweight sheet from the chat header name/avatar:
  avatar, name, ID, server, verification; message or verify. Full profile actions stay one
  tap away; this is not a second Chat Info page.
- **CHT-12 New identity** — blocking notice: contact reinstalled with a new Syna ID; old
  contact is unreachable; add and verify the new identity.
- **CHT-13 Voice recorder** — composer overlay: hold to record, timer, waveform, preview
  play/pause (play icon idle/paused, pause icon only while playing), lock, cancel; 5:00
  maximum.
- **CHT-14 Disappearing messages** — per-chat timer: off / 1 hour / 1 day / 7 days; explains
  send-time start, client-side deletion on each device (an offline device deletes on next
  launch), and server queue expiry. In a group, the owner/admin changes it [H].
- **CHT-15 Burn-after-reading picker** — per-message sheet: off / 8 s / 30 s / 2 min;
  requires receipts; applies to the next message only.
- **CON-01 Contacts** — the user's contacts on the active server; add, search local contacts,
  no server directory. Each visible row has an overflow **Delete contact** action. Deletion is
  local-only, not a block, and keeps a hidden profile/ratchet session for shared groups or a
  later incoming message.
- **CON-02 Add contact** — scan QR or enter an exact `syna:` ID; preview with avatar, name,
  short ID, server; Add.

**Groups**
- **GRP-01 Create group** — name, optional group avatar, member selection, cap meter (max
  100, server may be lower); Create.
- **GRP-02 Group info** — the group variant of the full-screen Chat Info page: group avatar,
  name, members (this group only), roles, media/files/links, mute, disappearing, block/report,
  Server section, leave. Opened by the header three-dot action; the header avatar/name opens
  a lightweight group profile sheet instead.
- **GRP-03 Add members** — owner/admin direct add from this server's contacts; history
  warning; Add. No group invite link in v1.
- **GRP-04 Member actions** — promote, remove, message, verify.

**Profile and settings**
- **PRF-01 Profile** — identity card (avatar, name, Syna ID/QR, active server), Settings,
  Security Center, App lock, No-recovery, About, and **Account & danger** with **Reset
  account**. No top-right settings icon; no Servers card/list. The identity card's active
  server opens Server Home; server switching starts at the Chats/Contacts chip.
- **PRF-02 Edit profile** — display name and avatar; signed update; avatar is
  server-visible metadata.
- **PRF-03 Avatar fit & preview** — complete-frame fit, optional zoom, preview at chip/list/hero sizes;
  Save.
- **SET-01 Settings** — device settings; reached from Profile. No Servers list and no
  destructive account action; server-specific settings live in Server Home, Server Profile,
  and Chat Info.
- **SET-02 Appearance** — Graphite (default), Pure Black, Paper White, or System; optional
  Midnight/Sand/Forest presets when contrast-validated; Coral, Teal, Indigo, or Amber
  accent; static background pattern (None, Dots, Grid, Waves, Noise, Crosshatch, Rings);
  custom wallpaper (local-only, Chat conversations only, never the Chats list) with
  crop/dim/blur; text size Small/Default/Large (chat/row/preview type, not whole-UI zoom);
  density Comfortable/Compact; reduced motion. Light presets use a light device frame and
  light tokens for every surface, with no dark fallback on any component.
  Theme/accent/wallpaper changes crossfade over 240ms (pattern 180ms); no parallax or scroll
  animation.
- **SET-03 Notifications** — per-server channels, preview content, sound.
- **SET-04 Privacy** — read receipts and typing (both on by default; users can disable),
  burn receipt explanation, link previews, screen security.
- **SET-05 Chats, media & storage** — auto-download, Wi-Fi only, usage, clear cache.
- **SET-07 Language** — English / 简体中文 / system.
- **SET-08 Security center** — this device, verified contacts, server pins, no-recovery
  status. It links to Profile → Account & danger for Reset account; the destructive flow
  itself lives there, not as a second Security Center action.
- **SET-09 App lock** — enable, timeout, biometric vs credential.
- **SET-11 About** — version, protocol spec, licenses, audit status.
- **SET-12 Reset account** — full-screen destructive flow in Profile → Account & danger.
  Typed `RESET` plus device credential; deletes your identity on the active server (the
  server-side identity, not the server's `srv:` key) after owner/group preconditions (transfer
  server ownership; leave or transfer active groups first), then deletes local keys,
  database/history, cached media, wallpapers, and settings, and returns to onboarding. The
  confirmation says this deletes the server-side identity, not just local data; messages
  already delivered cannot be recalled; no recovery. Irreversible.
- **SET-13 Wallpaper crop & dim** — local image picker, square/portrait crop with pan/zoom,
  dim 0–60% and optional blur 0–20dp, contrast preview. Saved locally and encrypted at rest
  with the client data key; never uploaded. Applies to all Chat conversations in v1, never
  the Chats list; per-chat wallpapers are v1.1. Excluded from recents and notifications.

**Server**
- **SRV-04 Server Home** — server avatar, name, badge, address, state, `srv:` ID,
  fingerprint, your identity, member count, **Switch server**, View server profile, What this
  server can see, notifications, and leave. No admin rows: administration lives on the Server
  Profile page. No member directory for ordinary users.
- **SRV-05 Members (admin)** — full server member list with role and verification; search;
  reached from Server Profile → Manage server.
- **SRV-06 Member profile** — name, ID, avatar, role; message or moderate. Reached from
  admin Members or a group's member list.
- **SRV-07 Invites (admin)** — list + detail: create, label, QR, revoke; reached from Server
  Profile → Manage server.
- **SRV-09 Server switcher dropdown** — anchored directly below the Chats/Contacts server
  chip, 276dp wide, no dim scrim, outside-tap closes, 160ms fade/translate. Rows show avatar,
  name, badge, `srv:` short ID, connection state, and an active check. Selecting a row
  switches the active server (200ms switch state). Footer: **Add server** and **Server Home**
  for the active profile. Row names/avatars are server-visible metadata; the dropdown never
  implies E2EE for them. No ALL row/toggle; ALL is v1.1. It is not a Profile list or bottom
  sheet.
- **SRV-10 Leave server** — removes the profile and local history from this device. It does
  not delete your identity on that server; use **Profile → Account & danger → Reset account**
  while this server is active if server-side identity deletion is intended. Server-side queued
  ciphertext and metadata remain subject to retention, and messages already delivered cannot
  be recalled.
- **SRV-11 Server identity changed** — blocking pin mismatch; no one-tap accept.
- **SRV-12 What this server can see** — routing, timing, sizes, IPs, signed display names,
  group names, server/group/user avatar images, membership, and server profile metadata.
  Not message text, voice content, file keys, or attachment MIME/duration.
- **SRV-13 Server not found** — unreachable, wrong address, TLS error, banned.
- **SRV-14 Server profile** — the View target from Chat Info/Server Home: signed profile
  with avatar, name, `srv:` ID, fingerprint, description, admins, badge area (opens SRV-16),
  version; **Manage server** (owner/admin) and the limited Android admin surface;
  What this server can see. This is the admin management home.
- **SRV-15 Badge legend** — gold, blue, no badge, invalid/removed state; issuer language; no
  self-claim; verification process TBD; 6–8s badge-shimmer and reduced-motion rules.
- **SRV-16 Badge sheet** — bottom sheet from any badge tap or the Server profile badge area:
  badge kind (gold developer / blue verified), issuer, subject `srv:` ID, fingerprint, issued
  date and scope, and what the badge does not mean (no message access, no audit, no
  moderation guarantee). Actions: View server profile, Close. Invalid/removed badges show
  Unverified and a warning; never a silent downgrade. Works offline from the cached
  attestation.
- **SRV-17 Change server address** — Server Home → Address → **Change address** for the
  active saved server, used when a relay or its FRP node moves but the server identity stays
  the same. Address changes are HTTPS-only. A new `http://` address is refused because
  release builds disable cleartext; a server already saved over plain HTTP cannot be changed
  in place and must be removed and re-added from a debug build. The dialog never claims a
  signed server identity for plain HTTP. The new address is normalized; an address already
  used by another saved server is refused. Snapshots of the same active server identity
  (legacy keys, blank keys, or case variants) are merged onto the canonical active key so a
  later switch cannot restore the old address, and a second saved server cannot be silently
  re-bound to the same identity; a differently-keyed saved server that claims the active
  server ID is refused for manual repair. The probe contacts only the new address, sends no admission
  code or token, refuses 301/302/307 and any cross-host redirect, and permits an unknown
  certificate so a changed FRP TLS terminator can be reviewed. The signed hello must derive
  the saved `srv:` ID and server fingerprint, and the advertised TLS fingerprint must match
  the certificate actually presented. A changed certificate shows old and new fingerprints
  and requires an explicit "I verified this certificate change" check; a malformed or blank
  HTTPS fingerprint fails closed, an existing pin is reviewed even for a legacy HTTP state,
  and a different server ID is always refused and points to **Add server**. **Use new
  address** re-runs the probe under the repository lock and compares the reviewed canonical
  URL, server ID, and TLS fingerprint before writing. The new state is persisted before the
  API client or active state is replaced and before polling stops, so a persist failure
  leaves the old address and connection intact; a repeat apply for the current address,
  identity, and pin succeeds as a no-op. After commit, an authentication failure keeps the
  new address saved, restarts polling, and says reconnecting will retry; cancellation after
  commit also restarts polling. Apply swaps the transport address and certificate pin in the
  active state and all matching saved snapshots, reconnects, and keeps the identity, token,
  contacts, groups, messages, sessions, prekeys, drafts, pins, pending sends, unread state,
  and a non-blank custom server name. The old address need not be reachable. Success is
  announced with a warning that previously shared setup and group invite links still use the
  old address and must be regenerated; Server details keeps a dismissible one-time notice,
  and existing invite links are never revoked silently. The old relay's UnifiedPush endpoint
  is unregistered on a best-effort basis without blocking the change if that address is
  offline. Probe, identity, and reconnect errors remain explicit.

**Admin (Android, limited v1.x concept)**
- **ADM-01 Overview** — health, queue, storage, last backup, alerts. Read-only except
  **Create invite** and **Revoke invite**; ban/unban lives in ADM-02.
- **ADM-02 Invites & members** — compact list; create invite; ban/unban behind confirmation
  [H].
- **ADM-03 Audit & storage** — read-only on Android; deep-link or instruct to desktop for
  changes. Server avatar upload is desktop-only.

## 5. State matrix

| Screen | Empty | Loading | Error | Offline | Locked |
|---|---|---|---|---|---|
| Chat list | "No chats yet" + Join/New message | 3 skeleton rows; cached rows stay | Inline banner; cached list readable | Banner "Offline"; compose allowed; queued counts | Content hidden; app-lock overlay |
| Contacts | "No contacts yet" + Add by QR/ID | 3 skeleton rows | Inline error + Retry | Cached contacts readable; add disabled | Hidden |
| Profile | Never empty (identity exists) | Instant; avatar lazy | Avatar fallback; retry only in the avatar sheet | Works; avatar upload disabled | Hidden |
| Reset account | Blocked state lists owner/group preconditions | Checking preconditions | Specific failure + Retry; local data kept until server-side identity deletion succeeds | Blocked: "Connect to delete your identity on the server"; local wipe is not offered silently | Hidden |
| Chat | "Say hello" prompt; safety state | Older messages spinner; composer ready | Send failure per bubble with Retry | Sending/queued in the single bottom line; banner; no fake `Seen` | Last screen restored after unlock |
| Chat Info | Impossible (chat exists) | Section skeletons; cached sections stay | Section-level error + Retry | Cached media/metadata; network actions disabled | Hidden |
| Group info (Chat Info variant) | Impossible (group exists) | Member skeleton | "Couldn't load members" + Retry | Cached members; actions disabled | Hidden |
| Server Home | Never empty (server exists) | Status skeleton | Connection card + diagnostics | "Can't reach server"; cached metadata | Hidden |
| Server profile | Never empty (server exists) | Header skeleton | "Couldn't load profile" + cached copy | Cached signed profile; "last verified" label | Hidden |
| Badge legend / badge sheet | n/a | Instant from cached attestation | "Badge details unavailable" + fingerprint still shown | Works fully (local copy) | n/a |
| Appearance | Preset list always available | Instant; wallpaper thumbnail lazy | Wallpaper decode failed + Choose another; presets still work | Local appearance works offline | Hidden |
| Server switcher dropdown | "No other servers" + Add server; active check | Instant from cached profiles | Specific switch error; stay on current | Cached rows; switch disabled | Hidden |
| Wallpaper crop | n/a | Decode/crop skeleton | Unsupported/too large/write failed + Retry | Local-only; no network needed | Hidden |
| Members (admin) | Admin only; empty only when filtered | List skeleton | Retry; cached list | Cached list, actions disabled | Hidden |
| Invites | "No active invites" + Create | Button spinner | Specific error; existing invites remain | Create disabled; copy works | Hidden |
| Security center | "No verified contacts yet" + explainer | Local, instant | "Couldn't read key status" + Retry | Works fully (local) | Hidden |
| Disappearing settings | Off is a valid value | Instant local | Save failed; keep previous value + Retry | Saved locally; sync event queued | Hidden |
| Voice recorder | n/a | Level meter starts while recording; idle waveform static | Mic permission denied / mic busy / no input + one next step | Records locally; send queues | Stops; draft < 1 s discarded, longer draft stays unsent |
| Voice playback | Play icon; static waveform | Pause icon + animated waveform only while playing | Audio focus lost → pause + play icon; missing file → Retry | Downloaded voice plays; streaming unavailable | Paused; control returns to play |
| Avatar upload | Generated fallback | Decode/fit skeleton | Too large / unsupported / upload failed + Retry | Disabled: "Connect to change avatar" | Hidden |
| Join preview | n/a | Fingerprint resolving | Expired / used / unreachable / mismatch | "Server unreachable" + Retry | Pending link held until unlock |
| Claim server | n/a | Verifying setup link + fingerprint | Expired / used / already claimed / mismatch | "Server unreachable" + Retry | Pending setup link held until unlock |
| Admin dashboard | "No alerts"; health cards show | Cards skeleton | Card-level errors, not a blank page | Cached metrics + "stale" label | Hidden |
| Settings | n/a | Instant | Section-level error | Local settings work | Hidden |

## 6. Key flows

### First launch to first chat

```
Install → Welcome
       ├─ Create identity ─┐
       ├─ I have an invite ─┤ held
       └─ Setup link ───────┤ held for ONB-04
                            ↓
              Identity (+ optional avatar) → No recovery → App lock
                            ↓
        Chats (empty) / held invite → Join preview
                      / held setup link → ONB-04 Claim server
                            ↓
                  Contacts → Add by QR/ID → Chat → Send
```

Failure: key generation resumes at ONB-02; a pre-onboarding invite resumes at SRV-02 after
ONB-03; a pre-onboarding setup link resumes at ONB-04.

### Join server

```
Invite link/QR → SRV-02 Preview
                   ├─ expired/used → "Ask for a new invite"
                   ├─ unreachable → Retry / check address
                   ├─ fingerprint mismatch → Do not connect
                   └─ Join → SRV-03 Connecting
                                  ├─ success → Server Home + empty Chats
                                  └─ failure → specific reason + diagnostics
```

No auto-join; the token never appears in logs or notifications. Setup codes are never accepted
here; a setup link or QR opens ONB-04/SRV-00. After a successful join, the server chip shows
the new server and the app lands on Chats for that server.

### Claim server (owner)

```
Desktop GUI setup code/QR → ONB-04 Claim server (SRV-00)
                              ├─ expired/used → "Ask the host for a new code"
                              ├─ fingerprint mismatch → Do not claim
                              └─ Claim → signed claim with nonce → owner
```

The desktop GUI displays the code; the Android client redeems it. SRV-01 rejects setup
codes. A local, audited break-glass `reset-owner`/`unclaim` path exists for the host; it
cannot decrypt content.

### Add contact and verify

```
Chats → New message / Contacts → Add contact
                                     ↓
                         Scan QR / Add by exact ID
                                     ↓
                    Contact preview (avatar, Syna Glyph, ID, server)
                                     ↓
                         Add contact → Chat (TOFU)
                                     ↓
                 Chat header ⋯ → Chat Info → Verify safety number
                                     ↓
             Scan / compare → Mark verified → 12dp circular check in header
```

Branches: checksum invalid, ID on another server ("This ID is not on Chen Home"), duplicate
name (show short ID), contact reinstalled (CHT-12 new identity, old contact unreachable; add
and verify the new Syna ID). Contacts never becomes a server-wide name directory.

### Create group and add a member

```
Chats → New group → Select members (this server) → Name + optional avatar
                          ↓
                    Capacity meter → Create
                          ↓
                    Group chat + system event
                          ↓
          Chat Info (group) → Add members → History warning → Add
```

Branches: cap reached (100 maximum, server-configurable lower), member offline (per-member
delivery), non-contact, member removed. v1 adds members directly as an owner/admin; there is
no group invite link or join-request flow. The group avatar is optional and owner/admin
editable.

### Send a voice message

```
Chat → hold mic (or tap for accessible mode)
        ├─ slide up to lock → Stop → Preview → Send
        ├─ slide away → Cancel
        └─ release → Send (if ≥ 1 s)
                          ↓
             Audio attachment, duration, E2EE like a file
                          ↓
             queued → Sent; Seen only with a read receipt
```

At 4:30 show a one-line warning; at 5:00 auto-stop and open the preview. Voice does not
autoplay. The control shows a play icon while idle, paused, or stopped and swaps to a pause
icon while audio is actually playing; the waveform is static while idle and animates only
during recording or active playback. Play/pause freezes and resumes playback and the waveform
at the same position; stopping returns the control to play. Reduced motion uses a static
progress bar while the icon still reflects state. The control's accessible label follows the
state ("Play voice message" / "Pause voice message"); progress is announced on request.
Transcription is not in v1.

### Set disappearing messages and burn

```
Chat header ⋯ → Chat Info → Disappearing messages (CHT-14)
              ├─ Off / 1 hour / 1 day / 7 days
              ├─ "New messages only" + system event
              └─ Burn explanation + receipts requirement
                          ↓
Composer → timer icon (CHT-15)
              ├─ Off
              ├─ Burn after reading: 8 s / 30 s / 2 min
              └─ Requires receipts; disabled when the sender's receipts are off
```

TTL starts at send and each client deletes its local copy at expiry (an offline device on
next launch); the server envelope TTL covers the queue. Burn starts when the recipient opens
the message; the recipient sends a burn receipt;
the sender deletes after the receipt or the fallback. Group burn is per member. A recipient
that never returns a receipt leaves the sender at "Burn unconfirmed" and the chat TTL
fallback. The UI shows
a countdown/banner and states that screenshots, modified clients, notification previews,
and recipients can retain content; the server cannot recall delivered copies.

### Open Chat Info and the lightweight profile sheet

```
Chat header → ⋯ (three-dot) → CHT-05 Chat Info (full-screen page)
                                ├─ media / files / links → CHT-06
                                ├─ members (group; contact row for a DM)
                                ├─ verification → CHT-08
                                ├─ mute
                                ├─ disappearing → CHT-14 / CHT-15
                                ├─ block / report (DM; group report)
                                └─ Server section

Chat header name/avatar → lightweight profile sheet (CHT-09)
                            ├─ avatar, name, Syna ID, server, verification
                            └─ Message / Verify / View full profile
```

The three-dot action no longer opens a sheet. Chat Info is a full-screen page so media,
members, server identity, and safety settings have room without stacked modals. Tapping the
name/avatar is the quick profile check. Names and avatars are server-visible metadata; this
page never implies otherwise.

### Open server identity from a chat

```
Chat header ⋯ → Chat Info → Server section
                            ├─ avatar, name, badge, srv: ID, fingerprint, state
                            ├─ View server profile → SRV-14
                            ├─ What this server can see → SRV-12
                            └─ Leave server → SRV-10

Server profile → Manage server → ADM-01 (owner/admin; desktop for full admin)
```

The same Server section is present for every DM and group. Server Home and Server Profile are
reached from the chip and from Chat Info; there is no Profile → Servers list. Tapping the
badge in the row, chip, chat header, or Server section opens the badge sheet (SRV-16); the
badge does not replace the fingerprint.

### Inspect a server badge

```
Chats row badge / server chip badge / Chat Info Server badge / Server profile badge
                             ↓
                    SRV-16 Badge sheet
        kind (gold developer / blue verified), issuer,
        subject srv: ID, fingerprint, issued date/scope
        "Does not grant message access, prove an audit,
         or guarantee moderation."
                             ├─ View server profile → SRV-14
                             └─ Close → previous context
```

The sheet is local and works offline from the cached attestation. No badge means no sheet;
Server profile still shows the fingerprint. If an attestation is invalid, expired, or was
removed, the sheet shows **Unverified** and a warning, never a silent downgrade. Chat-list
badges, the Server Profile badge, and the badge sheet carry a constant 6–8s low-contrast
shimmer; reduced motion disables it. Badge blue `#5AA9FF` and gold `#F0B429` keep their fixed
bg/fg on every theme; light bases never darken or override them. The shimmer is never the only
trust signal.

### Switch server

```
Chats/Contacts server chip (whole chip) → SRV-09 Server switcher dropdown
  anchored below the chip; 276dp; no scrim; 160ms fade/translate
  rows: avatar, name, badge, srv: short ID, state, active check
                            ↓
                  Select a profile → 200 ms crossfade
                            ↓
              Connecting as <name> (<short ID>)
                            ↓
              Fetch queued → Chats for that server
```

The chip is fixed at 180dp: its name ellipsizes, while avatar, badge, and chevron keep
their slots. The whole chip is one target; the chevron is decorative. The dropdown footer
offers **Add server** and **Server Home** for the active profile. Tapping outside closes the
dropdown. Profile has no Servers list.
Branches: target unreachable (stay on current), inactive-server notification (switch visibly,
then route), send in progress (finish or warn). Reduced motion replaces the crossfade with an
instant state change. v1 switches one authenticated connection at a time and never shows an
ALL row/toggle; ALL aggregation is v1.1.

### Reset account

```
Profile → Account & danger → Reset account (SET-12)
                                ↓
                 Preconditions checked online
                 ├─ server owner → transfer ownership first
                 ├─ active group member → leave or transfer group
                 └─ otherwise continue
                                ↓
        Full-screen consequence review (not a one-tap dialog):
        "This deletes your identity on Chen Home, not just local
         data. Your local keys, history, wallpapers, and settings
         are destroyed. Messages already delivered cannot be
         recalled. There is no recovery."
                                ↓
             Type RESET + device credential → deleting
                                ↓
             Server identity deleted → local wipe → onboarding
```

Reset account is irreversible. It deletes your identity on the active server (the server-side
identity, not the server's `srv:` key) only after the owner/group preconditions are met; the
server deletes that identity record, mailbox, queued ciphertext, prekeys, pending uploads,
sessions, and grants. Locally it destroys keys,
database/history, cached media, wallpapers, drafts, and appearance/settings, then clears the
back stack and returns to onboarding. If the server cannot be reached, the flow stops before
local deletion and asks the user to reconnect; it never silently downgrades to "delete local
data". Multi-server handling (inactive profiles removed locally without server-side identity
deletion) remains an open question and must be named in the confirmation.

### Upload an avatar

```
Profile → identity card avatar → Change photo
  Chat Info (group variant; owner/admin) → group avatar → Change photo
  Server GUI → Server profile → server avatar → Change photo
                            ↓
              Pick JPEG/PNG/WebP (≤ 2 MiB)
                            ↓
              Complete-frame fit + zoom → preview at 24/40/96dp
                            ↓
              Save → signed profile/group update → uploading → crossfade
```

On error: too large, unsupported type, decode failure, or upload failure with Retry. Offline:
the action is disabled and says "Connect to change avatar". Server avatar upload is
desktop-only in v1; Android admins can view it but not replace it.

### Change appearance and wallpaper

```
Profile → Settings (SET-01) → Appearance (SET-02)
   ├─ Preset: Graphite / Pure Black / Paper White / System
   │  (optional v1.1: Midnight / Sand / Forest, after contrast validation)
   ├─ Accent: Coral / Teal / Indigo / Amber
   ├─ Pattern: None / Dots / Grid / Waves / Noise / Crosshatch / Rings (static, 2–6%)
   ├─ Wallpaper: None / Choose image → SET-13 crop → dim 0–60% / blur 0–20dp
   ├─ Text size: Small / Default / Large (bounded preset, not free-form zoom)
   ├─ Density: Comfortable / Compact (48dp targets retained; labels never hidden)
   └─ Reduced motion
                             ↓
             Live preview at 200% font scale, body text AA; light frame/tokens when light
                             ↓
             Save locally → 240ms theme/wallpaper crossfade; pattern 180ms
             (instant under reduced motion)
```

Appearance is device-local and independent of server identity. v1 applies one wallpaper to
all Chat conversations on the device; it never appears on the Chats list, which keeps the
base preset plus at most a subtle static pattern. Per-chat wallpapers are v1.1. The image is
stored encrypted at rest with the client data key and never uploaded. A pattern or wallpaper
is never the only server identifier; the server name and badge remain visible. No parallax
or scroll animation.

### Admin invite and ban (desktop)

```
Server profile → Manage server → Dashboard → Invites → Create → Label + expiry → Link/QR
                                                        ↓
                                               Created → Redeemed / Expired / Revoked

Server profile → Manage server → Members → Member → Ban → Consequence + avatar/Syna Glyph
                                                        ↓
                                               Bans list + Audit entry
```

The Members destination is the admin-only full directory; ordinary users only see the
member count on Server Home, and group members see their own group's list. Android exposes
only the limited ADM-01/ADM-02 actions from Server Profile → Manage server; the full console
is desktop.

## 7. Component inventory

**Foundation:** AppBar, ServerChip (fixed 180dp; avatar, name, state, badge, chevron),
ServerSwitcherDropdown, BottomNav, ListRow, Avatar (user/group/server), AvatarEditor
(fit/preview), SynaGlyph, GroupGlyph, ServerMonogram, BadgeMark, BadgeSheet, ServerNameLabel,
Badge, Button, IconButton, TextField, SearchField, Switch, Checkbox, SegmentedControl, Chip,
Divider, EmptyState, ErrorState, Banner, Snackbar, Dialog, BottomSheet, ProgressBar, Skeleton,
CopyField, QRDisplay, QRScanner, FingerprintBlock, ThemePicker, AccentPicker, PatternPicker,
WallpaperPreview, WallpaperCropper, DimBlurControl, ResetAccountFlow.

**Chat:** MessageBubble, MessageMeta, SentSeenLine, TimestampGap, ReplyQuote, AttachmentRow,
ImageMessage, VoiceRecorder, VoiceMessage, VoicePlayPause, VoiceWaveform, BurnCover, BurnCountdown,
BurnBanner, DisappearingNotice, TTLPicker, DateSeparator, UnreadDivider, SystemEvent,
Composer, AttachmentSheet, TypingIndicator, ScrollToBottom, ChatInfoPage,
ChatHeaderVerifiedCheck,
LightweightProfileSheet, MessageInfoSheet, SafetyNumberCard, NewIdentityBanner,
OutboxSummary, ConnectionBanner.

**Server/admin:** ServerCard, ServerProfileHeader, BadgeLegendSheet, MemberRow, RoleBadge,
InviteCard, ExpiryCountdown, HealthCard, StatTile, CapacityMeter, BanDialog, AuditRow,
StorageBar, RedactedLogViewer.

**Desktop-only:** Sidebar, DataTable, WizardStep, SetupCodePanel, QRTicket, BackupPanel,
ProcessStatusCard, ReachabilityCheck, AvatarFitter (desktop).

## 8. Deep links, invite links, and codes

**Scheme:** `syna://` for app-opened actions. HTTPS app links cannot cover arbitrary server
domains; no `assetlinks.json` in v1.

```
syna://setup?v=1&h=<https-url>&fp=<fingerprint>&c=<code>
syna://invite?v=1&h=<https-url>&fp=<fingerprint>&i=<invite-id>&c=<code>
syna://id?v=1&h=<https-url>&id=<syna-id>
syna://server?v=1&h=<https-url>&fp=<fingerprint>
syna://verify?v=1&h=<https-url>&id=<syna-id>
```

- **Always preview, never auto-join.** An invite link opens SRV-02 with the parsed values;
  the user taps Join. A setup link opens ONB-04/SRV-00, never SRV-02. Missing fingerprint
  fails closed with "This link is not pinned to a server identity."
- **`syna://server`** opens SRV-04 Server Home when the profile is already a member; otherwise
  it opens SRV-02 Join preview. It never skips pin verification. It does not auto-switch an
  active connection without a visible switch state.
- **`syna://id`** opens a contact preview (avatar, name, short ID, server); Add is explicit.
  If the ID belongs to another server, the preview says so and offers the invite path.
- **Fingerprint binding.** The link's fingerprint must match the presented server key before
  the preview says "Verified invite". A mismatch opens SRV-11 and cannot be bypassed with
  one tap. The fingerprint is Crockford base32 in groups of five.
- **Verification links.** A `syna://verify` link only selects the contact and server; the
  client computes the safety number from its local identity keys and compares it locally.
  Never trust a number carried in the link. The custom `syna://` scheme is a convenience,
  not a security boundary.
- **Badges have no URI.** A gold/blue badge is not a link and cannot be "claimed" by a
  server; it is an attestation the client verifies locally against pinned issuer keys.
  Tapping it opens the local badge sheet (SRV-16); it never navigates to an issuer site.
- **Codes.** Crockford base32, grouped `XXXXX-XXXXX`, checksum, no `I/L/O/U`. Setup token:
  10 characters (9 random + checksum), 15-minute TTL, one use, stored as an Argon2id hash.
  Invite: 10 characters, 7-day default TTL, one use, revocable, labelled. The desktop
  server GUI displays the setup code and QR; the Android client redeems it through ONB-04/
  SRV-00, reached from the link/QR or the owner link on SRV-01. Setup codes are never
  accepted by the normal join screen.
- **Group links.** Group invite links are v1.1 and are not part of the v1 URI scheme. v1
  adds group members directly as an owner/admin.
- **QR.** Encodes the same URI. Scanner accepts setup, invite, ID, server, and verify URIs;
  anything else shows "Not a Syna code". A user avatar QR on Profile encodes `syna://id`; it
  does not encode an avatar image.
- **Expiry and reuse.** SRV-03 distinguishes expired, already redeemed, revoked, wrong
  server, and banned. "Ask for a new invite" copies a short request without revealing the
  failed token. The claim screen distinguishes expired, used, already claimed, and
  fingerprint mismatch.
- **Hygiene.** Never log tokens; exclude them from notification text and recents; clear
  pasteboard after 60 seconds when the app copied an invite; rate-limit redemption.
- **Fallback.** Invite text should include the server address and a Releases link. No web
  join.

## 9. Admin surfaces

**Desktop (primary).** Sidebar: Overview, Invites, Members, Bans, Groups, Storage, Logs,
Audit, Backup, Settings, Updates. Server Settings includes **Server profile**: avatar
upload/crop, name (1-10 characters), description, admins, and badge status. The Members
destination is the admin-only full member list; rows show signed display name (metadata)
plus Syna ID and avatar, and group rows may show the group name plus group ID. A persistent
status strip shows process state, version, uptime, queue depth, storage, and last backup.
Destructive actions are confirmed with the target's name, short ID, and avatar/Syna Glyph.
Restore and wipe require typing the server name. Logs are redacted and downloadable only as
a diagnostics bundle the admin explicitly creates. Server avatar is stored as
server-visible metadata, not E2EE.

**Android (limited v1.x).** ADM-01 Overview is read-only except **Create invite** and
**Revoke invite**. Member ban and unban may be allowed behind a confirmation [H]; storage,
backup, restore, log access, network/TLS, admin keys, identity rotation, and server avatar
upload stay desktop-only. **Manage server** lives on the Server Profile page and says "Full
administration is in the desktop app" at the point of the missing action, not in a footer.

**Permissions.** Owner and admin roles; no role can read message content. Every action is
attributed to a local GUI session or a remote admin identity key. The audit log is
append-only relative to the application; it is not root-tamper-evident. A local break-glass
CLI exists and is documented, not surfaced in the GUI.

**Anti-patterns.** No content moderation queue, no message preview, no "view reported
message", no bulk export of member data, no badge application flow for ordinary users in
v1.

## 10. Edge cases and resilience

- **Locked + notification:** unlock first, then route; preview text follows the
  notification privacy setting.
- **Process death:** restore the nav stack, draft text, scroll position, and pending invite
  or setup link. Never re-run key generation if keys exist.
- **Banned or removed:** the profile remains readable offline with a persistent "No access"
  state; sending is disabled; the user can leave/remove the profile.
- **Contact reinstalled:** the old contact is unreachable; a new Syna ID must be added and
  verified. There is no same-ID key-change state in v1.
- **Leaving a group:** sends a signed leave event; server membership is removed; local
  history remains unless cleared; messages already delivered cannot be recalled.
- **Leaving a server:** removes the profile and local history from this device; see SRV-10.
  It does not delete your identity on that server; use Profile → Account & danger → Reset
  account while the server is active if server-side identity deletion is intended. Server-side
  retention still applies to queued ciphertext/metadata.
- **Server pin changed:** block all network operations for that profile until reviewed;
  local history remains readable.
- **Changing server address:** HTTPS-only; a new HTTP address is refused, and a server
  already saved over HTTP must be removed and re-added from a debug build. Probe only the new
  address (redirects are refused, so a 3xx cannot downgrade or move the request to another
  host) and keep local state. If its signed identity differs, refuse and direct the person to
  **Add server**; if the certificate changed for the same identity, require explicit
  fingerprint confirmation. A failed apply before commit leaves the old address and
  connection intact; a failure after commit leaves the new address saved, restarts polling,
  and shows a "saved, reconnecting will retry" message with **Reconnect** available. A
  repeated apply for the same address, identity, and pin is a successful no-op. Warn that
  setup and group invite links shared before the move keep the old address and must be
  regenerated; never revoke them silently.
- **Server badge invalid, expired, or removed:** show no row badge; Server profile and the
  badge sheet show an **Unverified** warning and keep the fingerprint. A previously seen badge
  never silently downgrades; do not substitute a gray row badge.
- **Badge shimmer:** 6–8s constant, low contrast, in Chat rows, Server Profile, and the badge
  sheet; the chip badge uses the same slow sheen. Reduced motion disables it. Badge blue `#5AA9FF`
  and gold `#F0B429` keep their fixed bg/fg on every theme; light bases never darken or
  override them. The centred check and text remain when shimmer is off.
- **Server name overflow:** the chip is fixed at 180dp; ellipsize the name, keep avatar,
  badge, and chevron slots, and never grow/shrink on name length. The chat row ellipsizes in
  the same order. Full value in Server Home/profile; the signed 10-character limit applies at
  storage, not just the label.
- **Timestamp gaps:** if the clock moves backward or messages arrive out of order, render
  by local receipt order and inject a timestamp only at the day boundary or a five-minute
  gap from the prior displayed message. Do not insert a timestamp into a continuous run.
- **Delivery truth:** `Sent` is server acceptance; `Seen` needs a client receipt. A group
  `Seen` is per-member in Message info; the single below-run line never implies every member
  saw it unless the protocol says so. A server ACK never becomes a checkmark or "Seen".
- **Chat Info vs profile sheet:** the three-dot action always opens the full page; the
  header name/avatar opens the lightweight sheet. Do not route one to the other or stack the
  two.
- **Avatar missing or failed:** generated fallback; never block the chat or profile on an
  image request. Cached avatars may be stale offline; the name/ID remains authoritative.
- **Avatar too large/unsupported:** error before upload with the limit and accepted types;
  do not silently downsample a corrupt file.
- **Wallpaper undecodable or missing:** fall back to the plain preset background, keep body
  text at AA, and offer **Choose another**; never block the app or show a blank chat list.
  Wallpaper is local-only, Chat conversation only, encrypted at rest, and never uploaded. The
  Chats list never shows the image; it keeps the base preset plus at most a subtle pattern.
- **Pattern/wallpaper contrast:** automatically raise the dim overlay and warn rather than
  silently lowering readability; test 200% font scale. A pattern or wallpaper is never the
  only server identifier.
- **Light theme completeness:** Paper White and light System/custom bases use a light device
  frame and light tokens for every theme-resolved surface (status/nav bars, app bar, sheets,
  dialogs, menus, inputs, bubbles, scrims, pressed/disabled). A component missing a light
  override must not render a dark token; that is a defect, not a fallback. Badge fills are
  fixed and are not theme-resolved.
- **Voice permission denied:** inline explanation + "Open settings"; never a dead mic
  button. Mic busy or interrupted by a call stops recording with a clear state.
- **Voice reaches 5:00:** auto-stop, keep the recording, open preview; no silent truncation.
- **Voice playback interruption:** the control swaps play/pause with actual audio state; pause
  freezes the waveform and progress at the current position, resume continues from there, and
  stop returns to play. Audio focus loss or a call pauses; only one voice plays. Reduced motion
  keeps a static progress bar but still swaps the icon.
- **Disappearing message expires before delivery:** sender sees "Not delivered — expired";
  the server only expired queued ciphertext, not any delivered copy.
- **TTL expires while a device is offline:** that client deletes the local copy on next
  launch; the server queue expiry is separate. A modified client can retain its copy.
- **Burn receipt missing:** sender sees "Burn unconfirmed" and falls back to the chat TTL if
  set, otherwise a bounded local fallback [H]; the recipient's local copy still burns on
  open. The UI never claims remote deletion.
- **Burn in a group:** per-member state; a removed member's copy is out of scope; the
  sender's copy remains until all current members burn or the TTL/bounded fallback.
- **Screenshot / modified client:** the UI states that burn is client-enforced, not DRM;
  screen security can deter capture on Android but is not a guarantee.
- **Low storage:** pause attachment downloads, keep text, show a banner linking to SET-05.
- **Clock skew:** order by local receipt sequence, not wall clock; never reorder old
  messages on a time correction. Apply the five-minute/day-boundary timestamp rule to the
  displayed receipt order.
- **Reset account with unmet preconditions:** block with the exact next action (transfer
  server ownership; leave or transfer each active group); do not offer a bypass. The identity
  cannot be deleted while it is still an owner/member.
- **Reset account offline:** stop before local deletion and ask the user to reconnect; do not
  silently replace server-side identity deletion with a local wipe. If the server-side
  identity deletion succeeds but the local wipe fails, retry the local wipe without recreating
  the identity.
- **Reset account with multiple servers:** the active identity is deleted server-side; other
  profiles are local-only and their keys are destroyed by the local wipe. The confirmation
  names this; whether inactive server identities can be deleted in one flow is open.
- **Inactive-server notification:** switch with visible progress; if the target is
  unreachable, show a non-destructive error and keep the current server.

## Open questions

- Android admin scope in v1.x: overview/invites only, or ban/unban too? The IA assumes
  overview + invites + ban/unban [H]; the desktop remains the full console.
- Avatar moderation: can an admin clear a group or server avatar, and is there a report/
  remove policy for user avatars? Not specified in M0.1.
- Server badge criteria/process, issuer key rotation, and how a blue badge is reviewed.
  Ordinary users have no application channel in v1; the legend and badge sheet must say the
  process is TBD rather than imply an audit. Also open: exact sheet copy, issued date/scope
  wording, shimmer intensity within the decided 6–8s constant, and the removed-badge warning.
- Burn fallback when the sender is offline, group burn completion semantics, and whether a
  burn receipt is independent of the ordinary receipts switch. Current IA: burn is
  unavailable while receipts are off, and a burn message sends only its own minimal
  receipt.
- Voice codec/bitrate and whether waveform data is shipped or only a progress track. The
  5:00 cap is fixed for UI; codec remains open.
- Server description length/format and whether links are allowed. The IA assumes plain text,
  max 280 characters [H], no rich text.
- Server switcher dropdown: the whole chip opens it, so switching is one tap from Chats. Test
  the active check, `srv:` short ID, 276dp width, outside-tap dismissal, and **Server Home**
  placement; at 200% font the chip stays fixed at 180dp. Row density, edge flipping, and
  whether Server Home is header or footer remain open. No ALL row/toggle in v1.
- Text size/density: Small/Default/Large and Comfortable/Compact are fixed options; exact
  multipliers/row heights need validation at 200% system font on 320dp. 48dp targets and label
  visibility are not optional.
- Contacts discoverability: the IA is resolved as Chats / Contacts / Profile; test whether
  users understand Contacts is their personal list on the active server, not a server
  directory.
- Archive and folders: useful at scale, unnecessary for 10–20 chats. Defer until pilot data.
- Does the first server always bind the onboarding identity automatically, or ask first?
  Later servers create new identities by default.
- Should group receipts/typing be exposed in v1.x, or 1:1 only? Current defaults are on.
- Should chat search include attachment filenames and captions, and voice transcripts?
  Local only either way; no transcription in v1.
- Where does "delete for everyone" live if the protocol supports it? Today the IA assumes
  local delete only; burn is not delete for everyone.
- Reset account: offline behavior, multiple-server handling, the exact owner/group
  preconditions, whether a fresh identity signature is required in addition to typed `RESET`
  and the device credential, and how failure after partial local wipe is recovered. Delivered
  messages cannot be recalled in every case.
- Chat Info page density: stacked sections vs tabs for media/files/links, members, server,
  verification, mute, disappearing, and block/report. The lightweight profile sheet for a DM
  vs a group is also open.
- Timestamp/receipt semantics: five minutes and day boundary are fixed for v1; group `Seen`
  threshold (all current members vs any) is open. Exact time must remain in Message info and
  accessibility metadata regardless.
- Accents: Coral, Teal, Indigo, and Amber are selectable; custom accent colours are deferred.
  Test all four against error and destructive states. Optional Midnight/Sand/Forest bases
  remain contrast-pending.
- Appearance details: custom background contrast limits, wallpaper encryption/backup,
  per-chat wallpapers (v1.1), and pattern asset ownership. v1 is one wallpaper across Chat
  conversations; the Chats list never shows it.
- **ALL** multi-server aggregation (v1.1) and **LAN Link** (v2): scope, gating, and test
  plan. v1 supports multiple saved servers with explicit switching but remains one active
  server, with no ALL toggle, aggregate Chats screen, or dead LAN switch; roadmap entries are
  in [`../roadmap.md`](../roadmap.md).
