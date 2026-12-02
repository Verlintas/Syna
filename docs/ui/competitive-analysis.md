# Competitive Analysis — Syna

Status: M0.1 research input updated 2026-11-30. Not a specification.
`docs/00-decisions.md` wins over anything here.

Method: heuristic review of public builds, documentation, and admin demos (November
2026), plus prior hands-on use. No primary usability testing yet. Recheck feature claims
before each design cycle. Statements marked **[H]** are Syna hypotheses, not findings.

Syna's constraints make some best practice irrelevant: no phone/email, no recovery, no
multi-device, no cloud account, no federation, no public directory. The server is
self-hosted and invite-only. E2E is the default for every chat, not a mode. The useful
question is narrower: what makes a small, private, key-based circle feel ordinary enough
to use every day?

## Messenger profiles

### Telegram

**Onboarding** phone number, SMS/call code, name, optional photo; fast, cloud-shaped,
security deferred. **Chat list** the category benchmark: pinned, folders, archive,
unread, mute, drafts, online dots, swipe actions, high density with clear hierarchy.
**Chat** tail bubbles, replies, forwards, edits, reactions, scheduled messages, voice
notes, bots; the attachment sheet is a model of progressive disclosure. **Groups** up to
200k members, granular admin rights, invite links, join requests, topics, public
usernames; built for communities, not circles. **Attachments** photo grid plus file,
location, poll, contact; per-file progress and cancel. **Settings** exhaustive and
correspondingly long. **Privacy/security** granular audience controls, active sessions,
2FA; but E2E covers only Secret Chats and calls, and most users do not know that.
**Admin** no official self-hosted console; bot API and third-party MTProto servers only.
**Strengths** chat-list IA, attachment sheet, speed, folders, unread semantics.
**Weaknesses** phone identity, cloud metadata, two encryption classes, settings sprawl.

### Signal

**Onboarding** phone number plus optional PIN; usernames reduce number sharing but do
not remove the phone anchor. **Chat list** deliberately plain: avatar, name, snippet,
time, unread; no folders or online status. **Chat** clean bubbles, replies, reactions,
disappearing messages, voice notes; receipts and typing are on by default but easy to
disable. **Groups** up to 1,000, admin roles, mentions, calls; thin moderation and no
audit log. **Attachments** photos, files, voice, contact, location; quiet retry UX.
**Settings** short, each screen has one job. **Privacy/security** the reference: per-
contact safety numbers, QR verification, registration lock, screen security, honest
copy about what verification proves. **Admin** none; not self-hostable for private
circles. **Strengths** restraint, honest privacy copy, low cognitive load.
**Weaknesses** phone anchor, no self-hosting, limited group admin, weak discovery.

### WhatsApp

**Onboarding** phone, code, name; the fastest because the model is already known.
**Chat list** familiar, but now carries communities, channels, and status; less focused
than it was. **Chat** replies, reactions, voice notes, view-once, disappearing messages,
polls; the global baseline for "normal". **Groups** up to 1,024, admin controls, invite
links, join approval, communities. **Attachments** camera, gallery, document, location,
contact, poll; aggressive media compression. **Settings** account, privacy, chats,
notifications, storage, language; dense but familiar. **Privacy/security** E2E by
default, but cloud backups sit outside it unless encrypted backup is enabled; Meta
metadata is the structural weakness. **Admin** Business tools only; no self-hosted
console or group audit log. **Strengths** zero-learning-curve IA, understandable group
admin, reliable media, notification tuning. **Weaknesses** metadata, phone identity,
backup ambiguity, clutter.

### Discord

**Onboarding** email, optional phone, username, then an invite or "create a server";
assumes a community. **Chat list** two systems: server rail plus DM list; channels
replace the chat list. **Chat** channels, threads, replies, reactions, embeds, slash
commands, voice. **Groups** servers, categories, channels, roles, permission overwrites,
onboarding, AutoMod, audit log; the most capable and most complex admin model.
**Attachments** drag-and-drop, paste, inline previews, spoilers, generous sizes.
**Settings** user, server, channel, and role settings live in different places.
**Privacy/security** no E2E for messages; privacy is platform trust. **Admin**
best-in-class moderation, roles, audit, bans, invites. **Strengths** permissions,
audit, moderation at scale, desktop density. **Weaknesses** hierarchy mismatch,
complexity, no E2E, notification overload.

### Session

**Onboarding** no phone or email; a Session ID and a recovery phrase. The phrase is the
account, so key custody starts before the user has any reason to care. **Chat list**
standard, pinned, plain, less polished than Signal. **Chat** bubbles, attachments,
voice, replies, reactions, disappearing messages; occasional onion-routing latency.
**Groups** closed and open groups, admin controls, limited discovery and moderation.
**Attachments** images and files; speed depends on the route. **Settings** privacy,
notifications, appearance, recovery phrase, device linking. **Privacy/security** strong
identifier minimization and onion routing; no phone. The onion-routing design trades away
some ratchet properties users associate with Signal and adds latency; the UI rarely
explains this.
**Admin** no private self-hosted server product with an admin console. **Strengths** no
phone/email identity, metadata minimization, simple "Session ID = you". **Weaknesses**
recovery-phrase burden, performance, visual roughness, limited admin, calibration.

### SimpleX

**Onboarding** create a profile, then connect by invitation link or QR. No user ID to
share: excellent privacy, difficult social model. **Chat list** profiles, chats, groups
with clear connection state; multiple profiles are supported but their relationship is
not obvious. **Chat** replies, reactions, voice, disappearing messages, per-chat
settings; reliability varies with relay choice. **Groups** private groups, admin roles,
invite links; careful membership semantics, more concepts than mainstream.
**Attachments** images and files with progress and retry; self-hosted SMP/XFTP relays
possible. **Settings** notifications, privacy, appearance, profiles, servers; dense with
network concepts. **Privacy/security** best-in-class identifier minimization; the cost is
conceptual load. **Admin** relay operators can self-host, but no circle dashboard.
**Strengths** identifier-free design, invite-first connection, metadata story, profiles.
**Weaknesses** onboarding concepts, multi-device limits, notification reliability.

### Element (Matrix)

**Onboarding** homeserver URL, username, password, optional email, then device
verification, key backup, and room discovery; the hardest first ten minutes in the
category. **Chat list** spaces and rooms nested together; DMs and rooms share a list
with different semantics. **Chat** rich composer, threads, replies, reactions, polls,
files, voice, widgets; per-room E2E state is always present. **Groups** rooms with power
levels, roles, aliases, federation; capable and easy to misconfigure. **Attachments**
files, images, audio, video; encryption and key backup determine readability.
**Settings** enormous; labs, security, notifications, appearance, room and space
settings each have their own logic. **Privacy/security** E2E per room; verification and
key backup are a visible chore, and "unverified session" warnings train click-through.
**Admin** Synapse console, moderation, federation, retention, audit; built for operators.
**Strengths** self-hosting, federation, room model, operator controls. **Weaknesses**
complexity, performance, settings sprawl, verification fatigue, infrastructure leaking
into the UI.

### iMessage

**Onboarding** none: sign in with an Apple ID and the app is there; the benchmark for
invisible setup. **Chat list** simple, fast, OS-integrated; no folders or archive.
**Chat** bubbles, tapbacks, replies, edits, unsend, inline apps, voice, rich media.
**Groups** named groups, add/remove, mentions, tapbacks; no roles, audit, or admin.
**Attachments** photos, files, audio, location, apps; continuity is the killer feature
and the lock-in. **Settings** mostly in OS Settings; minimal per-conversation control.
**Privacy/security** E2E by default, Contact Key Verification for high-risk users,
Advanced Data Protection for backups; explains almost nothing, relies on Apple trust.
**Admin** none. **Strengths** zero-friction onboarding, polish, continuity, low-ceremony
groups, strong defaults without security UI. **Weaknesses** lock-in, no self-hosting or
admin, limited group control.

## Self-hosted admin tool profiles

Admin tools have no chat list, chat, groups, or attachments; the equivalent fields are
home, navigation, core workflow, and permissions. The rest of the frame is the same.

### Plex

**Onboarding** install, create/sign in to a cloud account, claim the server, add
libraries; friendly, but a cloud account is mandatory for a local server.
**Home** server status, libraries, recent activity, remote access, users; legible at a
glance. **Navigation** left sidebar of libraries and settings; familiar to media users.
**Core workflow** add library, scan, fix match, share. **Settings** organized by domain,
but remote access remains a recurring pain. **Trust/security** consumer language,
account-bound access; cloud dependency is the trust issue. **Admin** per-library
sharing, restrictions, stream limits. **Strengths** status cards, friendly copy,
remote-access wizard. **Weaknesses** account claim, settings maze, fragile remote access.

### Home Assistant

**Onboarding** web wizard, automatic discovery, areas, first dashboard; the best "it
found my things" moment in self-hosting. **Home** customizable cards; empty dashboards
intimidate, discovery gives the first win. **Navigation** Overview, Map, Logbook,
History, Settings, Developer Tools; clear for tinkerers. **Core workflow** add
integration, assign area, automate; wizards for common cases, YAML for the tail.
**Settings** integrations, devices, entities, users, backups, logs; occasional
inconsistency between old and new surfaces. **Trust/security** local-first, cloud
opt-in. **Admin** owner/admin/user roles, dashboard visibility, credentials.
**Strengths** discovery-led onboarding, plain wizards, visible health.
**Weaknesses** YAML escape hatch, density, dashboard overwhelm, power-user bias.

### Synology DSM

**Onboarding** browser wizard: admin, updates, storage pool, packages; clear sequence,
many decisions before value. **Home** desktop metaphor: windows, taskbar, widgets; fine
on a large screen, cramped on a phone. **Navigation** Control Panel, Package Center,
File Station, Storage Manager; each app has modal-heavy flows. **Core workflow** shared
folder, user, backup; strong wizards, weak cross-app navigation. **Settings** nested
panels, inconsistent naming, search helps. **Trust/security** certificate, firewall,
2FA, updates visible but rarely explained by consequence. **Admin** users, groups,
permissions, quotas, audit. **Strengths** storage health, setup wizards, backup.
**Weaknesses** desktop metaphor on mobile, modal stacking, notification noise.

### Grafana

**Onboarding** login, add a data source, build or import a dashboard; the blank canvas
assumes data literacy. **Home** panel grid; beautiful when populated, intimidating when
empty. **Navigation** Home, Starred, Dashboards, Explore, Alerting, Connections,
Administration; scales for operators. **Core workflow** connect, query, visualize,
alert. **Settings** orgs, users, teams, data sources; clean admin/viewer split.
**Trust/security** auth providers, roles, service accounts, audit; configured, not
explained. **Admin** org roles, folder and data-source permissions. **Strengths**
visualization, clear read-only states, admin/viewer separation. **Weaknesses** blank
canvas, query complexity, auth setup.

### Tailscale

**Onboarding** SSO, install clients, devices appear; magical when it works, opaque when
SSO or DNS misbehaves. **Home** machine list with online status, IPs, OS, tags, key
expiry; the clearest device inventory in self-hosting. **Navigation** Machines, Users,
Access Controls, DNS, Settings; flat, predictable, searchable. **Core workflow** add a
device, share a machine, write an ACL, approve a route. **Settings** keys, expiry, tags,
DNS, logging; well-grouped, jargon unavoidable. **Trust/security** device keys, expiry,
tailnet lock, audit; trust explained at device level. **Admin** owner/admin/member,
sharing, tags, ACLs. **Strengths** device/key status, flat navigation, empty states,
calm security language. **Weaknesses** SSO dependency, ACL complexity, network jargon.

## Patterns to adopt

1. **Chat-list-first density with a three-tab ceiling.** Telegram's list hierarchy,
   Signal's calm. Syna's three destinations are Chats / Contacts / Profile; the server is a
   contextual place reached from the chip and Chat Info, not a fourth tab.
2. **Invite-first connection with a preview.** Show server avatar, name, badge,
   description, fingerprint, inviter, and consequences before joining. Never auto-join from
   a link.
3. **One primary action per screen.** Join, group creation, and setup each have an
   obvious next step.
4. **Safety numbers as a relationship state.** Per-contact "not verified / verified",
   plus a distinct **new identity** state when a contact reinstalls, on the contact and chat;
   never a global trust badge. The chat header uses a 12dp circular check (same SVG check as
   server badges); server badges stay rounded squares, so the two are not confused.
   Reinstalling creates a new Syna ID; there is no same-ID key-change state.
5. **Discovery-led first run.** Detect data directory, interfaces, and certificate
   options before asking; Home Assistant and Tailscale do this well.
6. **Server health at a glance.** Queue depth, storage, last backup, identity; Plex and
   Synology prove the value of status cards.
7. **Destructive actions with explicit consequence copy.** Name what is lost and what
   cannot be undone for no-recovery, ban, remove, wipe, and **Reset account**; the reset
   names server-identity deletion, local keys/history/wallpapers/settings, and that delivered
   messages cannot be recalled.
8. **Teachable empty states.** Explain the next action for no chats, no contacts, no
   members, no invites, no backups.
9. **Device and key status as a first-class object.** Tailscale's machine list is the
   model for server fingerprint and this-device key.
10. **A calm admin console.** Status cards and admin/viewer separation, not a terminal.
11. **A server mark that is ambient, not a badge wall.** Telegram and Discord show
    verification marks, but a mark on every row becomes wallpaper. Syna puts the server
    name (max 10 characters) and a small signed badge after the chat name; gold and blue use
    the same centred SVG checkmark in a rounded-square badge, with colour and issuer text
    distinguishing them. The
    badge carries a very slow 6–8s low-contrast shimmer in Chat rows, Server Profile, and the
    badge sheet. Tapping it opens a badge sheet with kind, issuer, subject `srv:` ID,
    fingerprint, issued date/scope, and what it does not mean; full identity and limits also
    live in Chat Info and Server Profile. Badge blue `#5AA9FF` and gold `#F0B429` are fixed
    across themes, with fixed dark foregrounds; Paper White/light bases never darken or
    override them. Reduced motion disables the shimmer; animation is never the only trust
    signal. A badge is an issuer attestation, not an encryption or moderation guarantee.
12. **Avatars with a real fallback.** Signal, Telegram, and WhatsApp all assume a photo or
    initials; Syna needs a generated Syna Glyph, group glyph, and server monogram so a
    missing upload never looks like a broken profile. Avatars are server-visible metadata,
    so the upload screen says so.
13. **Voice as an attachment, not a mode.** WhatsApp, Signal, Telegram, Session, and
    SimpleX all treat voice as a first-class message. Syna should match the interaction
    (hold to record, duration, a static idle waveform, inline playback) without adding calls
    or transcription. The control shows play while idle/paused/stopped and swaps to pause only
    while audio plays; the waveform animates only then.
14. **Disappearing messages with an honest boundary.** Signal and WhatsApp normalize both
    per-chat timers and view-once/burn behavior. Syna should adopt the familiar controls
    but be more explicit than they are about screenshots, modified clients, notification
    previews, and server recall limits.
15. **No badge inflation.** A server badge is rare and signed; no gray "unverified" mark on
    every ordinary row, no badge for every ordinary self-hosted server, and no application
    flow for ordinary users in v1. If a previously shown badge fails or is removed, Server
    profile and the badge sheet say **Unverified** with a warning; the row shows no mark and
    nothing downgrades silently.
16. **Personalization without losing the hierarchy.** Signal and Telegram let users change
    wallpaper and theme without changing identity. Syna should offer Graphite/Pure Black/
    Paper White/System, Coral/Teal/Indigo/Amber accents, seven static low-contrast patterns
    (None/Dots/Grid/Waves/Noise/Crosshatch/Rings), text size Small/Default/Large, density
    Comfortable/Compact, and an optional local wallpaper with crop/dim/blur. UI size is
    bounded presets, not free-form zoom; 48dp targets and 200% system font still hold. Light
    presets render a light device frame and light tokens on every surface; no dark fallback.
    The wallpaper applies only to Chat conversations, never the Chats list. Appearance must
    never obscure the server name/badge or weaken contrast, and a wallpaper is local
    appearance data, never an uploaded or E2EE claim.
17. **One Chat Info page, one quick profile.** Telegram's chat info page and Signal's
    contact sheet solve different needs. Syna's three-dot action opens a full-screen Chat
    Info page for media/files/links, members, server identity, verification, mute,
    disappearing, and block/report; the header name/avatar opens a lightweight profile sheet
    for a quick identity check. This avoids stuffing a page into a bottom sheet.
18. **Quiet receipts and WeChat-style timestamp grouping.** Signal/WhatsApp tick marks create
    per-bubble noise, and WeChat's timestamp grouping keeps continuous messages readable.
    Syna shows a centered timestamp only after a five-minute gap or at a day/date boundary,
    and one quiet `Sent`/`Seen` line below the last outgoing run. Exact times and group
    per-member delivery live in Message info. A server ACK is never device delivery or Seen.
19. **A reset flow that says what it deletes.** Most apps bury account deletion or describe
    it as clearing data. Syna should put **Reset account** in Profile under Account & danger,
    state that it deletes your identity on the server (not just local data, and not the
    server's `srv:` key), require typed confirmation and a credential, enforce owner/group
    preconditions, and say plainly that delivered messages cannot be recalled and there is no
    recovery.

## Patterns to avoid

1. **Phone/email identity and cloud account claim.** Every major messenger and Plex
   anchors identity externally. Key-based identity is the product.
2. **Discord's hierarchy.** Servers, categories, channels, roles, and overwrites are the
   wrong shape for a 50-person circle.
3. **Settings sprawl on primary surfaces.** Keep advanced controls one level down.
4. **Two classes of encryption.** One class only: E2E, always.
5. **Mnemonic-first onboarding and recovery.** No phrase, no recovery illusion.
6. **Blank-canvas dashboards.** Populate the admin home with real state.
7. **Desktop metaphors on mobile.** Native navigation and full-screen tasks on Android.
8. **Engagement badge inflation.** Unread counts are information, not engagement; this is
   separate from the rare, signed server attestation.
9. **Security theater.** No "military-grade", no padlock wallpaper, no fake audit badges.
10. **Silent backup exceptions.** No backup in v1; say it everywhere it matters.
11. **Modal stacking and notification noise.** One sheet or dialog, then return.

## Implications for Syna

- **Identity is per server, so server context is a primary object.** "Which server, which
  identity?" must be visible at all times. Chats, Contacts, and verification do not cross
  servers. The fixed 180dp server chip carries avatar, name (ellipsized), connection state,
  badge, and chevron; tapping the whole chip opens an anchored 276dp switcher dropdown with
  avatar, name, badge, `srv:` short ID, connection state, and an active check. The chevron is
  decorative; there is no scrim, outside tap closes, and the 160ms fade/translate is quiet.
  Selecting a profile switches the active server. Profile has no top-right settings icon and no Servers list, so switching
  starts at the chip. Server profile/management lives in Chat Info → Server Profile and Server
  Home, with admin management on the Server Profile page. ALL stays v1.1 with no v1
  row/toggle. This resolves the IA question: the three destinations are Chats / Contacts /
  Profile.
- **No recovery is a design moment, not an error.** Put it in onboarding, in Profile as
  "This device is the only copy", and in destructive confirmations. **Reset account** belongs
  in Profile → Account & danger with explicit deletion of your server-side identity (not the
  server's `srv:` key), typed confirmation, owner/group preconditions, local
  keys/history/wallpapers/settings destruction, and a return to onboarding. No "Restore" or
  "Recover account" button for a capability that does not exist, and no "delete local data"
  euphemism.
- **The server is part of the brand.** The Compose Desktop GUI is the admin's main
  surface and many users' first impression. Share tokens and language with Android; a
  hacker-terminal aesthetic would contradict the product. Give the server a signed profile
  with avatar, name, description, admins, and badges; the GUI is where the server avatar and
  full admin live.
- **Group fan-out shapes the group UI.** Member caps (100 protocol maximum,
  server-configurable lower), per-member delivery, direct add by an owner/admin (group invite
  links are v1.1), and "new members see messages from now on" are protocol consequences.
  Hiding them creates support tickets and distrust. Group avatars and member avatars are
  identity furniture, not a new social graph. The full-screen Chat Info group variant is
  where roles, members, media, server context, and safety actions live; the chat header
  three-dot action opens it.
- **Foreground-service push makes connection state a UI primitive.** Offline is normal.
  Show queued, `Sent`, and `Seen` honestly, and never fake either. One quiet `Sent`/`Seen`
  line sits below the last outgoing run; per-bubble ticks are removed. Group per-member
  detail is in Message info. Timestamps group on a five-minute/day-boundary rule, WeChat-
  style, so continuous messages stay readable; exact time is in Message info and
  accessibility metadata. Voice and disappearing messages inherit the same honest states:
  "Not delivered — expired" is a valid outcome.
- **Metadata honesty belongs in the product.** A short "What this server can see" panel
  that names routing, timing, sizes, IPs, signed display names, group names, avatar images,
  and membership is more trustworthy than a zero-metadata claim. Do not imply the server
  cannot see names or avatars.
- **A server is not a directory; Contacts is not a directory either.** Ordinary users see a
  member count, not a server-wide member list; the full list is admin-only for moderation,
  and group members see only their own group. Contacts is the user's own address list on the
  active server, added by QR or exact ID, not a searchable people directory.
- **Server badges need a legitimacy story, not just a color.** Telegram/Discord-style
  verification marks train users to read "verified" as "safe". Syna's gold/blue marks must
  name the issuer, distinguish developer reference from verified, show no badge for ordinary
  self-hosted servers, and repeat that a badge is not E2EE or moderation. Gold and blue share
  a centred SVG checkmark; colour and issuer text distinguish them, never shape or colour
  alone. A badge carries a slow 6–8s low-contrast shimmer in Chat rows, Server Profile, and
  the badge sheet; reduced motion disables it, and it is never the only trust signal. Tapping
  it opens a sheet with
  kind, issuer, subject `srv:` ID, fingerprint, issued date/scope, and the limits. Badge blue
  `#5AA9FF` and gold `#F0B429` keep fixed bg/fg on every theme; light bases never darken or
  override them. An invalid or removed attestation shows no row mark and an **Unverified**
  warning in Server Profile and the sheet; never a silent downgrade.
- **Appearance is personal, provenance is not.** Base presets Graphite/Pure Black/Paper
  White/System, accents Coral/Teal/Indigo/Amber, seven static low-contrast patterns, bounded
  text size (Small/Default/Large) and density (Comfortable/Compact), and a local wallpaper let
  users make the app theirs without changing the information hierarchy. Size presets are not
  free-form zoom; 48dp targets and 200% system font still hold.
  The wallpaper applies only to Chat conversations, never the Chats list. Light presets use a
  light device frame and light tokens for every theme-resolved surface; a missing light
  override or dark fallback is a defect. Badge fills are fixed, not theme-resolved: blue
  `#5AA9FF`, gold `#F0B429`, with fixed dark foregrounds, never darkened on light bases. Keep
  the server name/badge and body text
  legible over every background; patterns/wallpapers never identify a server. Store a wallpaper
  locally and encrypted, never upload it, and do not imply it is E2EE; avatars and names are
  still server-visible metadata. Crossfade theme/wallpaper changes over 240ms, never animate
  them during scroll, and honor reduced motion.
- **Voice and disappearing messages are table stakes, but they carry scope.** Both are in
  v1 (M2 implementation). Voice needs permission, duration, playback, and offline behavior;
  the idle waveform is static, the control swaps play/pause with actual audio state, animation
  runs only during recording/active playback, pause freezes and resume continues, and reduced
  motion uses a static progress bar. Disappearing needs two
  distinct modes, receipts for burn, group per-member state, and honest limits. Shipping a
  half-explained version is worse than not shipping it.
- **Avatars are identity furniture with a metadata cost.** Users expect photos; generated
  glyphs alone read as "no profile". Support upload/fit/preview for user, group, and server
  avatars, but say plainly that the server stores and serves them. Do not imply E2EE.
- **Chinese/English from day one changes typography and truncation.** CJK line height,
  fallback, string expansion, and a 10-character server name are design inputs, not patches.
  Test 10 CJK characters in the chat row and fixed 180dp chip; ellipsize the name, never the
  badge/chevron slots.
- **No analytics means research-based metrics.** Moderated tests, pilot interviews,
  support conversations, opt-in diagnostics without content.

## Open questions

- Contacts discoverability after resolving the IA as Chats / Contacts / Profile: test
  whether users understand Contacts is a personal list on the active server, not a
  server-wide directory, and whether the server chip reads as navigation rather than a
  status badge.
- Server badge criteria/process: what does blue attest, who reviews it, and how are issuer
  keys rotated? Ordinary users have no application channel in v1. Until this exists, the
  legend and badge sheet must say the process is TBD, not imply an audit. Also open: exact
  sheet copy, issued date/scope wording, and shimmer intensity within the decided 6–8s
  constant.
- Reset account: offline behavior, multi-server handling, exact owner/group preconditions,
  and typed-confirmation details. The IA requires explicit server-identity deletion,
  credential confirmation, and a return to onboarding; no recovery.
- Chat Info: stacked sections vs tabs, and profile-sheet density for DMs vs groups. The
  three-dot page and header-sheet split is decided.
- Timestamp/receipts: five-minute/day-boundary grouping and one below-run `Sent`/`Seen` are
  decided; group `Seen` threshold remains open. A server ACK is never device delivery.
- Server switcher dropdown: row density, edge flipping/scrolling near the screen edge, and
  whether **Server Home** lives in the header or footer. The whole chip opens the 276dp
  anchored menu; selecting switches; no ALL row/toggle in v1.
- Appearance: wallpaper contrast limits, encryption/backup behavior, per-chat wallpapers
  (v1.1), and pattern asset ownership. Wallpaper is Chat-conversation only. Coral, Teal,
  Indigo, and Amber are selectable; custom accent colours are deferred until contrast
  validation is automated; optional Midnight/Sand/Forest bases remain contrast-pending.
  Text size/density multipliers and compact row heights need validation at 200% system font.
  Light presets must use a light frame and light tokens everywhere; a dark fallback is a bug.
- ALL multi-server aggregation (v1.1) and LAN Link (v2): scope and gating only. v1 keeps one
  active server with no ALL toggle or dead switch; roadmap entries are in
  [`../roadmap.md`](../roadmap.md).
- Avatar moderation: can an admin clear a group/server avatar, how are user avatars
  reported, and does the server re-encode uploads? The privacy cost is already stated.
- Voice notes ship in v1. Remaining details: codec/bitrate, whether waveform amplitude data
  is shipped, and how playback behaves with screen readers. Idle is static, the control swaps
  play/pause with actual audio state, animation only during recording/active playback, pause
  freezes/resumes, reduced motion uses a static progress bar. The 5:00 cap is fixed.
- Disappearing messages ship in v1 with TTL and burn. Remaining details: burn fallback when
  the sender is offline, group completion semantics, and whether a burn receipt is
  independent of the ordinary receipts switch.
- Read receipts and typing: default off for metadata minimization; burn is unavailable while
  receipts are off in the current IA. Test whether users can discover the opt-in and whether
  group exposure is needed in v1.x.
- The first server binds the onboarding identity, and later servers reuse the same identity
  by default with isolated per-server state. A future profile-management surface may allow
  deliberately creating a separate identity per server; that exception remains undefined.
- Does Android get a real admin dashboard in v1, or only "admin later"? The current IA
  assumes a limited overview/invites/ban [H], with desktop as the full console.
- Coral, Teal, Indigo, and Amber are selectable accents. Badge gold/blue use separate
  semantic fg/bg tokens, not the accent tokens. Custom accent colours are deferred; test all
  four accents against error and destructive states.
