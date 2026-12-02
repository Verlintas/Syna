# Personas & Journeys — Syna

Status: M0.1 research hypotheses updated 2026-11-30 for UI feedback round 2
(`docs/00-decisions.md` §8.9). No interviews. These composites come from the decisions and
the competitive review; test them, do not trust them.

## Personas

### P1 — Mei, the self-hoster admin

**36, platform engineer, Shenzhen. Android flagship + Linux laptop. Chinese-first. Runs
Home Assistant, Plex, and a small VPS for friends.**

Mei is the person who says "I can host that." Her Syna server has 9 friends and family,
two of whom will never read a README. She is not a cryptographer.

**Goals:** stand up a server in under 30 minutes; invite without a tutorial; see delivery,
storage, and backup health at a glance; remove an abusive member without reading anyone's
messages; delegate admin work from the Server Profile page; give the server a recognizable
avatar and name so members know which circle they are in; know that a member's **Reset
account** is blocked until group/owner preconditions are resolved, so a server cannot lose
its owner by accident.

**JTBD:** "When my circle wants to leave big platforms, I want to run a server I can
explain and afford, so I can offer a private home without becoming a 24/7 help desk."

**Pains:** DNS, TLS, CGNAT, port forwarding; setup code vs invite code; silent delivery
failures; logs that might leak secrets; cloud-account assumptions; admin that is read-only
when something breaks at dinner; a server badge that members read as "this server is safe"
or "this server is official".

**Quote:** "I don't need it to be clever. I need to know it's working, and I need to be
able to explain it to my aunt."

### P2 — Arjun, the privacy-conscious friend

**29, policy researcher, Berlin. Mid-range Android, travels monthly. Uses Signal, avoids
ad-tech, will pay for privacy but will not study cryptography.**

Arjun joins Mei's server because he trusts Mei. He wants his phone number out of the
identity layer and he wants to know who he is talking to.

**Goals:** join by link or QR; verify once and have it stick; know what the server can and
cannot see; understand what happens if he loses his phone and find a **Reset account** action
that deletes his identity on the server, not just local data; switch servers without mixing
identities from a stable server chip; open one full **Chat Info** page for media, members,
server identity, and safety actions; read one quiet `Sent`/`Seen` line instead of decoding
ticks; send a quick voice note without a call and scrub it with clear play/pause feedback;
set a chat to disappear without believing it is screenshot-proof; make the app comfortable
outdoors and at night without losing contrast; choose among Coral/Teal/Indigo/Amber and keep
a wallpaper off the Chats list; open a server badge and understand the issuer, subject, and
limits.

**JTBD:** "When I move a sensitive conversation off mainstream apps, I want to know who I
am talking to and what the server can see, without becoming a cryptographer."

**Pains:** jargon ("safety number", "fingerprint", "TOFU"); ambiguity about whether a chat
is encrypted; expired invites with no explanation; losing everything on a wipe; a reset flow
that sounds like "clear cache" when it actually deletes his identity on the server; per-bubble ticks
and repeated timestamps that are hard to read; a server chip that jumps around when the
server name changes; a gold or blue server badge that looks like a security certification;
"disappearing" copy that overpromises what the server can recall.

**Quote:** "Tell me what it protects and what it doesn't. Then let me get on with my day."

### P3 — Lina, the small-group organizer

**41, community organizer, Taipei. Android mid-range, Chinese UI. Runs a 26-person
neighborhood book club and a tenants' chat.**

Lina is the group's memory and moderator. She is not technical, but she is an expert at
people.

**Goals:** create a group in two minutes; add people directly as owner/admin; give the group
a recognizable avatar; find members, media, and the server in one full-screen Chat Info page;
share photos, PDFs, and voice updates; remove a disruptive member; promote a co-admin; set a
group timer for sensitive logistics; keep the group private; keep the same server chip
position when a server name is long.

**JTBD:** "When I move our group off WhatsApp, I want the group to feel the same on day
one, so members don't drift back."

**Pains:** adding someone who is not yet a contact; no history for new members; member
caps; no "delete for everyone"; expecting a WhatsApp-style group link that v1 does not have;
admin actions that feel dangerous; no backup when the phone dies; burn messages that she
cannot verify were read before they vanish; voice notes that are hard to scrub through.

**Quote:** "If it takes three explanations, the group stays on WhatsApp."

## Journey conventions

Each journey gives the trigger, observable steps, what breaks, and the design response.
Qualitative success metrics follow. Screen references point to `information-architecture.md`.
Journeys are tested in moderated sessions; nothing here is production telemetry. Twelve
journeys; no-recovery is folded into first launch, invite/ban into one admin flow, voice plus
disappearing messages into J11, and Reset account into J12. J4/J5 also carry the new features
in daily use.

### J1 — First launch, identity, and no-recovery

**Trigger:** Arjun installs the GitHub APK after Mei sends the release link.

1. Android warns about sideloading. Syna opens in his system language.
2. Welcome: "End-to-end encrypted. Hosted by someone you trust. No phone number or email."
   Primary **Create my identity**; secondary **I have an invite**.
3. He enters a display name and may add an avatar. The fit screen previews the 24/40/96dp
   sizes and says: "This image is visible to the server and its members. It is not
   end-to-end encrypted." He can skip and keep the generated Syna Glyph.
4. "Keys are generated on this device" shows briefly.
5. No-recovery screen: "This device is the only copy. If you lose it, your identity and
   history are gone. Syna cannot reset them." Continue is disabled until **I understand**
   is ticked.
6. Optional app lock, then an empty state: **Join a server** with **Scan invite** and
   **Paste link**.

**Breaks:** process death mid-generation; expectation of "restore"; tapping through the
warning; a notification-permission prompt before any value; an avatar picker that demands
broad storage access or fails silently on a large photo.

**Design:** generate locally and show the avatar/Syna Glyph immediately; never show a Restore
button; require a deliberate check, not a pre-checked box; defer notification and battery
prompts until after the first message; resurface the warning in Settings before any
destructive action (Profile → Account & danger → Reset account); avatar is optional and the
fallback is never "no profile".

### J2 — Join a server from an invite

**Trigger:** Mei sends a link over another channel, or shows a QR at dinner.

1. Tapping the link opens a preview, not a chat.
2. Preview: server avatar, name ("Chen Home"), badge (if any), one-line description,
   address, inviter, server fingerprint in Crockford base32 groups of five, and "You'll join
   as Arjun." First server uses his onboarding identity; later servers create new. Display
   name and avatar are prefilled.
3. The badge is explained only if present: "Reference server. Signed by the Syna developer
   key. Not a security guarantee." Gold and blue use the same centred checkmark in a
   rounded-square badge, with fixed brand colours (`#F0B429`/`#5AA9FF`); colour and the
   issuer text distinguish them. Tapping the badge opens a sheet with the badge kind,
   issuer, subject `srv:` ID, fingerprint, issued date/scope, and the limits (no message
   access, no audit, no moderation guarantee), with **View server profile** and **Close**.
   Tapping **About badges** opens the legend; the fingerprint remains the verification anchor.
4. **Join Chen Home** shows a connecting state naming the server and identity.
5. Expired link: "This invite expired on 6 Dec" and **Ask Mei for a new one** (copyable
   message), not a generic retry.

**Breaks:** expired or redeemed invite; unreachable server; TLS failure; fingerprint
mismatch; already a member; link opens in a browser; a badge is mistaken for a safety
certificate or for the server fingerprint.

**Design:** four distinct errors with different next actions; fingerprint before join; no
auto-join; one sentence on identity (first server reuses, later servers create new); paste
fallback needs code + address; never log or retain the token; badge copy names the issuer
and the limit, and never replaces the fingerprint; a badge that fails or is removed shows
**Unverified** in Server profile/badge sheet rather than disappearing silently.

### J3 — Add a contact and send the first message

**Trigger:** Arjun wants to talk to Mei on the same server.

1. **Contacts** (or **New message**) offers **Add by QR** and **Add by exact ID**. It lists
   only his contacts on this server, not a server directory.
2. Scanning Mei's QR shows her avatar/Syna Glyph, name, short Syna ID, server, and **Safety
   number not verified**.
3. **Add contact** opens the chat: "Say hello. Mei will see your message." He sends a first
   message.
4. States: one quiet `Sent` line below his last outgoing run when the server accepts it, then
   `Seen` only when a client read receipt arrives. There are no per-bubble ticks and no
   repeated timestamps; a centered time appears only at a five-minute gap or day boundary.
   If receipts are off, `Seen` never appears and the UI never claims device delivery from a
   server ACK. Long-press opens Message info for exact time and per-member detail.

**Breaks:** mistyped ID; duplicate display names; an ID from another server; adding
himself; a contact who has not opened the app; a search that looks like a server-wide
directory.

**Design:** inline checksum validation with a specific error; avatar/Syna Glyph and short ID
under every search result; "Names are not unique on Syna"; cross-server IDs say "This ID is
not on Chen Home. Ask for an invite to their server." No address-book upload, no name
search across the server.

### J4 — Daily 1:1 chat

**Trigger:** ongoing conversation with a friend.

1. Chat opens at the last read position. Header: avatar, name, verification state, a quiet
   key, and a three-dot action. The small server name plus badge live on the list row and in
   Chat Info; the list-row badge carries the slow shimmer, and the same shimmer appears on
   Server Profile and in the badge sheet. The chip/header marks stay calm. The server identity
   is one tap away in **Chat Info → Server**; tapping the badge
   opens its sheet; neither is repeated as a sentence on every message. Tapping the
   name/avatar opens a lightweight profile sheet; the three-dot action opens the full
   **Chat Info** page.
2. He sends text, a photo, a PDF, and a 42-second voice note. Each attachment has its own
   progress row and cancel; voice records with hold-to-record and shows a duration and a
   static idle waveform. The control shows play until playback starts, swaps to pause while
   playing, and back to play on pause/stop; the waveform animates only while playing, freezes
   on pause, and resumes at the current position. A failed upload keeps the row with **Retry**.
3. Reply shows a 3dp accent bar in the composer; sending clears it.
4. He sets the chat to **Disappearing: 1 day** in Chat Info. A system event appears for both
   sides; new messages carry a small timer icon with the TTL. For one sensitive line he uses
   the composer timer → **Burn after reading: 30 s**; the bubble stays covered until Mei
   opens it, then a countdown runs and the copy is replaced by a "Burned" tombstone.
5. Continuous messages show no per-bubble timestamps; a centered time appears only at a
   five-minute gap or the next day. Below his last outgoing run, one quiet `Sent` becomes
   `Seen` when her read receipt arrives. Group per-member detail, exact times, and burn
   status are in Message info, not on every bubble.
6. Background notification is generic by default ("New message from Mei"), or shows text if
   he opted in. Burn/notification preview interaction follows the privacy setting; the app
   never claims a notification was not retained.
7. Outdoors he opens **Profile → Settings → Appearance**, chooses Paper White, an Indigo
   accent, Large text, Compact density, and a low-contrast Dots pattern; the entire device
   frame turns light, including status/navigation bars, and no surface falls back to a dark
   token. The server name and badge stay legible. At night he returns to Graphite or Pure
   Black with Coral or Amber. The wallpaper he tries is stored only on the device, is never
   uploaded, applies only to Chat conversations, and does not move when he scrolls; the Chats
   list stays on the base theme.

**Breaks:** offline mid-send; OS kills the app; file over the limit; server queue full;
contact unavailable; microphone permission denied; a 5:00 voice note; receipts off, so burn
is unavailable; recipient opens a burn message but never sends the receipt; a bright
wallpaper washes out body text or the server label; a long server name pushes the badge or
chevron out of the chip; a per-bubble tick suggests delivery the protocol has not confirmed.

**Design:** outbox rows look different from sent rows; retry per item; connection banner
below the app bar, never over the composer; one below-run `Sent`/`Seen` line instead of
ticks; timestamps only at gaps/day boundaries; voice has a tap-to-record alternative and a
static idle waveform; burn is disabled with a one-tap explanation when receipts are off; the
UI states that screenshots, modified clients, and recipients can retain content. Appearance
is device-local and never replaces the server name/badge; the fixed 180dp chip ellipsizes the
name and keeps badge/chevron slots; the wallpaper never touches the Chats list; contrast is
enforced at 200% font scale and reduced motion removes the crossfade and badge shimmer.

### J5 — Create and use a group

**Trigger:** Lina moves the book club.

1. **New group** → pick members from this server's contacts, name it, add an optional group
   avatar (upload/fit; owner/admin can change it later). Counter reads "12 of 100" (protocol
   maximum 100; server config may be lower).
2. Create. System event: "Lina created the group." The full-screen **Chat Info** group variant
   shows the group avatar, roles, members, media/files/links, and a plain note: "By default,
   new members can only read messages sent after they join."
3. She sends text, a photo, and a 30-second voice update. One member is offline; her last
   outgoing run shows one quiet `Sent`; Message info shows server acceptance for 11 of 12 and
   marks a member delivered only when a client receipt arrives. No per-bubble ticks.
4. She sets **Disappearing: 7 days** for the group from Chat Info; the system event is visible
   to everyone. For one sensitive address she sends a burn-after-reading message (30 s). Group
   burn is per member: Message info shows "Burned for 3 of 5"; the bubble remains for members
   who have not opened it.
5. As owner, she adds a member later; the add repeats the history warning. She promotes a
   co-admin; the event is visible to everyone. Tapping the header name/avatar gives a
   lightweight group profile sheet; the three-dot action stays the path to Chat Info.

**Breaks:** adding a non-contact; hitting the cap; a member leaving mid-send; partial
delivery mistaken for failure; someone expecting a group invite link in v1; an avatar upload
too large for a member's data plan; burn receipts missing for offline members; a member
screenshotting a burn message.

**Design:** member picker shows only this server; cap visible before creation (100 maximum,
server-configurable lower); direct add by an owner/admin only, with no group link in v1;
history limitation at add time, not in docs; per-member delivery one tap from the message in
Message info, never ticks on every bubble; admin confirmations name the person and
consequence; group avatar is server-visible metadata and says so; group burn is per member
and falls back to the group TTL if set, otherwise a bounded local fallback [H], when receipts
are missing; the UI never claims remote deletion.

### J6 — Offline, retry, and delivery truth

**Trigger:** Arjun enters the subway; later the server goes down for maintenance.

1. Banner: **Offline — messages will send when you reconnect**. Composer stays enabled.
2. Attachments and voice notes queue, but pause on metered networks if **Send media on
   Wi-Fi only** is on. The row says **Waiting for Wi-Fi**, not an endless spinner.
3. Server unreachable while online: **Can't reach Chen Home**. Foreground notification
   says **Reconnecting**, not **Connected**.
4. Reconnect drains the queue in order. Server-accepted messages are not duplicated. Failed
   items remain with **Retry**.
5. A 1-hour disappearing message that cannot be delivered before the server envelope TTL
   expires shows **Not delivered — expired**. A burn message whose recipient never returns
   the receipt falls back to the chat TTL if set (otherwise a bounded fallback [H]) and
   shows **Burn unconfirmed**.

**Breaks:** flapping connection; clock skew; app killed; queue full; one group member
unreachable while others receive; a TTL shorter than the outage; a burn that never confirms.

**Design:** distinguish device-offline from server-unreachable; never show `Sent` or `Seen`
for a local queue entry; one below-run status line, no ticks; backoff plus manual retry;
banner outside the message viewport; **Retry all** in the outbox summary; TTL expiry is a
delivery outcome, not a silent disappearance.

### J7 — Verify a safety number

**Trigger:** Arjun wants to be sure he is talking to Mei, not a server operator.

1. Chat header → three-dot → **Chat Info** → **Verify safety number**. Copy: "Comparing this
   number with Mei proves both sides see the same identity keys. It does not prove who they
   are in real life." The header name/avatar opens a lightweight profile sheet for a quick
   check.
2. Primary: **Scan Mei's code**. Secondary: compare 12 groups of five decimal digits (60
   digits), or copy. The two-sided QR flow verifies both devices in one scan.
3. After a match, **Mark as verified** enables. Header shows a 12dp circular check and
   "Verified 29 Nov 2026" — quiet, not a green shield. The safety-number screen keeps the key
   action; the check is only the relationship state in the header.
4. He opens **Chat Info → Server** to check the server fingerprint. Chen Home has no
   badge; Server profile labels that **Unverified** neutrally, and the legend says no badge is
   the ordinary self-hosted state, not a warning. On another server, tapping its slow-shimmer
   gold badge opens the badge sheet with the kind, issuer, subject `srv:` ID, fingerprint,
   issued date/scope, and the limits; the legend is one tap away. A gold badge is a
   developer-key attestation, not a safety number, and it does not make Mei's keys verified.
   Names and avatars on this page are server-visible metadata, not E2EE.
5. If Mei reinstalls, she gets a new Syna ID; her old contact becomes unreachable. Arjun
   adds Mei's new ID and verifies the new safety number. There is no same-ID "safety number
   changed" state in v1.

**Breaks:** remote friends cannot scan; manual comparison errors; users read "verified" as
"official"; fatigue; a reinstall looks like an attack; users expect old messages to follow
the new ID; users treat a server badge as proof that the server operator cannot read
messages.

**Design:** QR first, monospace grouping, large targets; copy states the limit; a new
identity is blocking but not accusatory; verification is a relationship state, never a
global badge; never imply the same ID survived reinstalling; server badge, server
fingerprint, and contact safety number are three separate concepts with three separate
labels; an invalid or removed badge is shown as **Unverified** in Server profile, not
silently erased.

### J8 — Server setup

**Trigger:** Mei downloads the Compose Desktop GUI for a VPS or home machine.

The journey has three phases, not three screens. The wizard has seven screens: welcome/
language, data folder, network, TLS, start + setup code, owner claim, first invite +
connection test.

1. **Phase 1 — Host basics (screens 1–3):** data directory and storage estimate, defaulting
   to a writable path; bind address/port; server name (1–10 characters, signed). Preflight
   flags port conflicts and unwritable paths. The server avatar can be added later in
   **Settings → Server profile**; the monogram is the fallback.
2. **Phase 2 — TLS (screen 4):** self-signed + pinning for private/LAN, or ACME /
   hostname-valid for public deployments.
3. **Phase 3 — Start, claim, and prove (screens 5–7):** **Start server**; the GUI displays
   a one-time 10-character `XXXXX-XXXXX` setup code with a QR and a 15-minute TTL: "Scan this
   from Syna on your phone. The first client to redeem it becomes the owner." The phone
   opens **ONB-04 Claim server** (SRV-00) from the QR or
   `syna://setup?v=1&h=<url>&fp=<fingerprint>&c=<code>`, checks the fingerprint, and redeems
   the code by scanning the QR or entering it manually. Then create the first invite and run
   a connection test.
After screen 7, the dashboard opens with a reachability check and a copyable invite.
Headless mode prints the code and writes a 0600 file; the code is still redeemed by the
client. A setup code is never accepted by **Join a server**.

**Breaks:** CGNAT; firewall; DNS; port 443 in use; running as root; notarization warning;
Docker volume permissions; code expires while reading docs; setup code pasted into the
normal join screen.

**Design:** detect interfaces and conflicts; **Copy diagnostics**; a phone-based
reachability check that works from outside the LAN without a cloud account; the claim is
explicit in the client; code stays visible until redeemed or expired, with regenerate;
headless path is documented in-product; setup code and invite are never interchangeable.

### J9 — Admin invite and ban

**Trigger:** Mei adds a friend, then removes a disruptive member.

1. Desktop → **Invites** → **Create invite**. Label "For Arjun", 10-character single-use
   code, 7-day expiry. Result: link, QR, and copyable message. Revocable.
2. List states: **Created**, **Redeemed by Arjun**, **Expired**. Never message content.
3. **Members (admin)** → select → **Ban**. Confirmation names display name, short ID,
   avatar/Syna Glyph, and consequence: "They lose access to this server. Their identity is not
   banned globally. They cannot rejoin with this identity." Optional reason goes to the audit
   log.
4. Audit shows who, what, when, and from where.
5. In **Settings → Server profile** she uploads a server avatar and keeps the name at 10
   characters or fewer; the signed profile and badge status are visible to members in Server
   profile.

**Breaks:** leaked invite; wrong-person ban from duplicate names; no message evidence (by
design); an admin who wants to delete content; a banned member with a new identity.

**Design:** ID and avatar/Syna Glyph in every confirmation; ban is server-scoped; invite labels and
expiry; audit log is append-only relative to the application, not root-tamper-evident; state
"Admins cannot read messages" at the moderation action.

### J10 — Switch server profiles

**Trigger:** Arjun is in both Chen Home and the book club.

1. The chat-list top bar is a fixed 180dp server chip: avatar, name (ellipsized), connection
   dot, badge, chevron. The chip does not resize when the server name changes. Tap the whole
   chip to open the **SRV-09 server switcher dropdown**, anchored directly below it (276dp,
   no dim scrim, outside tap closes, 160ms fade/translate); the chevron is decorative. Rows
   show avatar, name, badge, `srv:` short ID, connection state, and an active check. Profile
   has no Servers list. The dropdown has **Add server** and **Server Home** for the active
   profile; there is no ALL row or toggle in v1.
2. Choose **Book Club**. Progress: **Connecting to Book Club as Arjun (syna:7k2m…)**. The
   old connection closes; the new one fetches queued messages. The active check moves to Book
   Club; the dropdown closes; the chip/title crossfades in 200ms; reduced motion switches
   instantly.
3. Notification channels are per server. Composer placeholder names the active server:
   "Message in Book Club".
4. Opening a notification from the inactive server switches profiles visibly, then opens
   the chat.
5. Contacts changes with the server; groups stay in Chats. The server badge in the chip is
   informational and static; chat-row badges carry the slow shimmer. Tapping a badge opens
   the badge sheet; it never implies the two servers share an identity. Server management is
   reached from Chat Info → Server Profile or Server Home, not from Profile.

**Breaks:** sending to the wrong circle; assuming contacts are shared; slow reconnect; a
notification from an inactive server; identity confusion; a 10-character server name that
pushes the badge/chevron out of the chip; users assuming the chip opens a tab or only a
status page; an ALL row/toggle appearing before v1.1.

**Design:** fixed 180dp server chip; whole chip opens the 276dp anchored dropdown with active
check; name ellipsized, badge/chevron slots fixed; `srv:` short ID and connection state in
the dropdown; outside tap closes; 160ms fade/translate; active server named in the composer;
per-server channels; no silent cross-server send; switching is explicit and cancellable; full
server name in Server Home and Chat Info. No ALL row/toggle in v1.

### J11 — Voice note and a message that disappears

**Trigger:** Arjun is walking and wants to send a quick update to Mei, then send a gate code
that should not stay in the chat.

1. In the chat, he holds the mic and records 18 seconds. The bar shows a live level meter,
   `0:18 / 5:00`, and "Slide up to lock · slide away to cancel." He releases; the voice row
   uploads with progress and sends. Mei can play it without downloading a separate file.
2. While idle, Mei's voice bubble has a play icon and a static waveform. She taps play; the
   icon swaps to pause and the waveform animates only during playback. Pause swaps back to
   play and freezes the waveform at the current position; play resumes there. Only one voice
   plays at a time. Under reduced motion she sees a static progress bar with elapsed/total
   text, but the icon still reflects play/pause.
3. A friend using Switch Access taps the mic instead, then **Stop** and **Send**; the same
   recording works.
4. He opens **Chat header ⋯ → Chat Info → Disappearing messages**, chooses **1 day**. A
   system event appears for both sides; new messages show a small timer. The screen states:
   "New messages disappear for everyone after 1 day. Messages already sent keep their timer."
5. For the gate code, he opens the composer timer and chooses **Burn after reading: 30 s**.
   The sheet explains that burn needs a receipt and that screenshots or a modified client can
   still retain the code. He sends. The bubble is covered for Mei until she taps it; then a
   countdown starts. His copy shows "Burns after Mei opens it", then "Opened — deleting",
   then a "Burned" tombstone.
6. He tries the same in a group. Message info shows "Burned for 3 of 5"; the bubble remains
   for members who have not opened it. A member who was removed before opening is out of
   scope; the sender's copy waits for the chat TTL or bounded fallback.

**Breaks:** microphone permission denied; recorder stops when the screen locks; the 5:00 cap
arrives mid-sentence; receipts are off, so burn is disabled; the recipient opens but the
receipt never arrives; the sender is offline; a group member screenshots the code; the TTL
expires before an offline delivery.

**Design:** hold and tap paths; 4:30 warning and 5:00 auto-stop with a preview; idle waveform
is static, the control shows play and swaps to pause only while playing, animation only during
recording/playback, pause freezes and resume continues; reduced motion uses a static progress
bar while the icon still reflects state; voice is an attachment and queues offline; burn is
unavailable with a one-tap path to the receipts setting; countdown text with a "Burned"
tombstone; group burn per member with message info; the honest-limits paragraph is on the
setting screen, not hidden in docs; never claim screenshot-proof or remote deletion.

### J12 — Reset account and start over

**Trigger:** Arjun is selling his phone, or Lina is leaving a server for good and wants her
identity on that server deleted, not just the app cache cleared.

1. **Profile → Account & danger → Reset account** is visible without opening Security Center.
   The row subtitle says it deletes your identity on the server and all local Syna data.
2. The first screen checks preconditions online. If he is the server owner, it says to
   transfer ownership first; if he is in active groups, it names each group and says to leave
   or transfer it. There is no bypass.
3. The consequence review is a full screen, not a toast: "This deletes your identity on Chen
   Home, not just local data. Your identity record, mailbox, and queued ciphertext are
   deleted. Local keys, history, wallpapers, and settings are destroyed. Messages already
   delivered cannot be recalled. There is no recovery." This does not delete the server's
   `srv:` key or anyone else's data. Other local server profiles are named if they will be
   removed locally; their server-side identities are not deleted by this flow.
4. He types `RESET` and confirms with the device credential. Progress names the server
   identity being deleted, then the local wipe. On failure, the screen keeps local data and
   offers Retry; it never silently switches to "clear local data".
5. Success clears the back stack and returns to onboarding. The old Syna ID is unreachable;
   contacts see a new identity if he creates one later. Nothing promises recovery.

**Breaks:** owner/group preconditions; offline server; a mistaken tap; a user who thinks the
action only clears the cache; a partial local wipe after server-side identity deletion;
another server profile whose identity is lost locally.

**Design:** discoverable under Account & danger; explicit server-identity deletion; typed
`RESET` + device credential; preconditions with next actions; honest "delivered messages cannot
be recalled" and "no recovery"; no fake "account recovery"; do not call it "delete local data".
Server switching is not part of this flow; there is no Profile → Servers list.

## Cross-persona pain points

| Pain | Felt most by | Severity | Design implication |
|---|---|---|---|
| "What if I lose my phone?" | Arjun, Lina | High | Plain no-recovery copy at onboarding, settings, destructive actions |
| Setup vs invite code | Mei, Arjun | High | Never interchangeable; GUI shows the setup code, ONB-04 redeems it; Join rejects it |
| Identity per server invisible | All | High | Server chip, Server Home identity card, Profile identity, per-server notifications |
| Group history gap | Lina | Medium | State at add-member time; system event |
| Offline looks like failure | Arjun, Lina | High | Outbox states, distinct banners, retry |
| Admin cannot see reports | Mei | Medium | Say it at the moderation action; report metadata only |
| Verification jargon | Arjun | Medium | QR first; plain proof statement |
| Member cap | Lina | Medium | Capacity before creation (max 100, server-configurable lower); warn at 80% |
| No group link in v1 | Lina | Medium | Direct add by owner/admin; group links are v1.1 |
| No backup/export | All | High | No tease; "this device is the only copy" row |
| Reset account hidden or misread as cache clear | Arjun, Lina, Mei | High | Profile → Account & danger; explicit deletion of your server-side identity (not the `srv:` key); typed RESET + credential; preconditions; no recovery |
| Which server is this chat on? | All | High | Fixed 180dp server chip; server name (max 10) + badge on the row; Chat Info → Server; Server Home |
| Server switching has no stable home | All | High | Whole chip opens the 276dp anchored dropdown with active check; no scrim; `srv:` short ID; Profile has no Servers list; no ALL row/toggle in v1 |
| Chat Info is a sheet with too little room | All | Medium | Three-dot opens full-screen Chat Info; header name/avatar opens lightweight profile sheet; media/members/server/safety in one page |
| Timestamps and ticks are noisy or misleading | Arjun, Lina | High | Five-minute/day-boundary timestamps; one below-run Sent/Seen; per-member detail in Message info; server ACK is never Seen |
| Server badge read as "safe" or "official" | Arjun, Lina | High | Gold/blue share a centred check and fixed brand colours; tapping opens a badge sheet naming colour, issuer, subject, fingerprint, date/scope, and limits; separate from the fingerprint and safety number |
| Badge removed or invalidated silently | Arjun, Mei | High | Server profile/badge sheet shows Unverified and keeps the fingerprint; no silent downgrade; shimmer is never the only signal |
| Bright wallpaper or pattern hurts readability | Arjun, Lina | Medium | Body text AA at 200% scale; auto-dim + warn; wallpaper is Chat-only and never the only server identifier |
| Light theme leaks a dark surface/frame | Arjun, Lina | High | Light device frame + light tokens for every theme-resolved surface; missing light override is a defect; badge blue `#5AA9FF`/gold `#F0B429` keep fixed bg/fg and are never darkened |
| Avatar confusion / missing image | All | Medium | Generated glyph/monogram fallback; upload/fit preview; avatar is server-visible metadata |
| Voice note discovery and playback | Arjun, Lina | Medium | Hold and tap paths; play icon swaps to pause only while playing; static idle waveform; pause freezes; reduced motion keeps a static bar; 5:00 cap |
| Text too small or rows too loose | Arjun, Lina | Medium | Text size Small/Default/Large + density Comfortable/Compact; bounded, not free-form zoom; 48dp targets; 200% system font |
| Disappearing messages overpromise | Arjun, Lina | High | Two modes, honest limits, TTL vs burn copy, "Burned"/"Not delivered — expired" states |

## Qualitative success metrics

Study metrics only; no analytics or content telemetry.

- **Comprehension:** 5 of 6 explain no-recovery and what the server can see, in their own
  words.
- **Time to value:** join under 3 minutes; first message under 90 seconds after a QR scan.
- **Admin time:** install to setup code under 10 minutes; first invite under 15; later
  invites under 60 seconds.
- **Verification:** 4 of 6 complete in under 2 minutes and can state what it proves and
  does not.
- **Server identity:** 5 of 6 can say which server a chat belongs to and find the server
  fingerprint from Chat Info without help; they can also switch servers from the chip without
  looking in Profile.
- **Chat Info:** 5 of 6 find media/files/links, members, the Server section, mute, and
  disappearing settings from the three-dot action in under 60 seconds; they understand the
  header name/avatar is a quick profile sheet, not Chat Info.
- **Receipts/timestamps:** 5 of 6 can explain why timestamps are sometimes absent and what
  `Sent` vs `Seen` means; no one reads a server ACK as device delivery.
- **Reset account:** 5 of 6 can state that it deletes your identity on the server, not just
  local data (and not the server's `srv:` key), that delivered messages cannot be recalled,
  and that there is no recovery; they can find it in Profile.
- **Badge calibration:** 5 of 6 can explain that a gold/blue badge is a signed issuer
  attestation, not an encryption, audit, or safety guarantee, after opening the badge sheet
  or legend; they notice both use the same centred check and rely on colour + issuer text, not
  shape. The shimmer does not change that answer.
- **Appearance:** 5 of 6 can change among Graphite/Pure Black/Paper White/System and
  Coral/Teal/Indigo/Amber, use Small/Default/Large text and Comfortable/Compact density, set
  a pattern/wallpaper without breaking body-text contrast, and state that the wallpaper is
  only on Chat conversations, not the Chats list. On Paper White they can identify that every
  surface, including the device frame, is light and no component stays dark.
- **Voice:** 5 of 6 send and play a voice note on the first attempt, including one
  participant using the tap alternative; they can pause/resume, see the control change from
  play to pause and back, and understand the idle waveform is static; no one expects a call or
  a transcript.
- **Disappearing:** 5 of 6 can distinguish a 1-day chat timer from a 30-second burn and
  can state one thing disappearing messages cannot prevent (screenshot, modified client,
  notification, recipient retention).
- **Error recovery:** 5 of 6 recover from an expired invite, an offline send, and a denied
  microphone permission unaided.
- **Trust calibration:** users do not believe the admin can read messages, and do not
  believe the server sees nothing at all.
- **Usability:** SUS ≥ 80; task success ≥ 85% across these twelve journeys.
- **Support load:** under one "how do I…?" conversation per household per week in a
  four-week pilot.

## Research plan and open questions

Recruit 6–8 per persona, including three Chinese-first and two non-technical organizers.
Use task-based sessions, think-aloud, a comprehension quiz, and a two-week diary with
opt-in interviews. No recording without consent, no message content. Code support
conversations into the pain table weekly.

Open: first-server identity binding; group receipts/typing exposure (default off); group
history at join; Android admin scope; server badge criteria, issuer rotation, badge-sheet
copy, and shimmer intensity within the decided 6–8s constant; avatar moderation/removal; burn
fallback and group completion; voice codec/bitrate (5:00 cap fixed) and whether waveform
amplitude is real or a progress track; server switcher dropdown row density, edge behavior,
and Server Home placement (whole chip opens it; 276dp; no ALL); Reset account offline/
multi-server behavior and exact
owner/group preconditions; Chat Info stacked sections vs tabs; group `Seen` threshold (all
current members vs any); text size/density multipliers and compact row heights at 200% system
font; light-theme completeness and fixed badge blue `#5AA9FF`/gold `#F0B429` bg/fg on every
surface; wallpaper
contrast/backup and per-chat wallpapers (v1.1); optional Midnight/Sand/Forest contrast
validation; test all four accents against error/destructive states; ALL multi-server
aggregation (v1.1) and LAN Link (v2), which are not v1 flows. Custom accents remain deferred.
