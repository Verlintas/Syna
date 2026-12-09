# Syna Next UI/UX gap checklist — 2026-12-09

Scope: `android/app/src/main/java/com/syna/app/ui/next` only. The old `ui/` tree
and the debug-only `NextGallery` are not shipped UI and are not counted as
implementations.

Sources: six read-only audits (composer, unfinished UI, server identity, motion,
theme/detail, interaction feedback). This file merges them without dropping a
finding; overlapping findings are grouped under one root cause.

## Progress — 2026-12-09 (`fix/ui-detail-audit`)

Done in the first fix batch:

- Composer: CMP-01…07, including the real tray/input overlap, the fixed “+”
  slot, animated bands, adaptive 320/200 layout, back/semantics, and the
  voice/edit/pending contracts that are UI-owned.
- Interaction foundation: INT-01…10, plus screen-level press/haptic work in
  chat rows, message bubbles, pinned banner, group member rows, media viewer,
  app lock, contacts/search rows, settings/appearance/wallpaper pickers and
  create-group rows.
- Server identity: SRV-01…03 and most of SRV-04/05. The custom server image now
  reaches the switcher, profile, servers screen, settings, contacts/search
  headers, About, QR viewer, share/create/join sheets and server-admin headers.
- Overlays: MOT-01/MOT-02 retained sheet/dialog/popover exits, drag-to-dismiss
  and scrollable long menus.
- Unfinished UI: UNF-01…09 mostly hidden or wired; reset/delete failures now
  surface, the fake video/wallpaper/About/invite/pending-upload paths are gone
  or truthful, and the group overflow menu no longer opens Group Info.
- Motion policy: `PressMs` is 260ms; visible animations below 260ms are being
  removed, with reduced-motion snap preserved.

Done in the second fix batch:

- P1-01…P1-14: 320/200 header/gutter/list-row anatomy, one top-bar and
  list-row anatomy, settings/Profile IA, copy/plurals/locale, a11y semantics,
  media/QR/duplicate controls, notification/device/app-icon edge states, server
  identity secondary surfaces, light effects/clipping, reduced-motion gaps,
  server layout/stale avatar, group/server member correctness and the second
  unfinished-wiring batch.
- THM-01…THM-09: accent foreground contrast, bubble-aware tokens, `onScrim`
  media overlays, one shared `synaTopBarSurface`, progress/field/toast
  semantics, destructive `GlassDialogTone.DANGER`, the delete-conversation
  confirmation, system-follow appearance and field focus/error feedback.
- Home behind an open chat now drops its semantics (`clearAndSetSemantics`) so
  TalkBack cannot focus the hidden bottom bar or archive list.

Emulator verification (API 35 owner + API 30 member, local relay
`10.0.2.2:8443`):

- 412dp/100%, 412dp/200%, 320dp/100%, 320dp/200% with the composer, attach
  tray, burn chip, voice recorder, reply/edit bands and Send/mic swap.
- Burn after read options now match the repository (Off/8s/30s/2m); selection
  persists and the composer chip clears.
- Deep Grey theme, custom server photo (upload/remove), App Lock
  enable/unlock/disable, server invites, media viewer/gallery, message
  actions/info, contact profile and QR viewer were walked on device.
- The remaining uiautomator “overlaps” are hidden nav semantics behind the
  chat overlay; taps reach the overlay and the visible controls do not overlap.

Still open: P2-01…P2-30 polish backlog only.

## Global constraints

- [x] **G-01 Motion policy (updated).** Every visible animation is at least
  **260ms**. Normal small/state transitions are 260–320ms, panels/screens
  320–500ms, and only long/looping effects may exceed 500ms. There is no 90ms
  *visible* animation. Press feedback starts on the first frame (pressed state +
  haptic immediately) and settles over 260–320ms. Reduced motion snaps to the
  final frame. Update `SynaMotion.PressMs` (90 → 260), `TooltipMs` (220 → 260),
  the two 130ms unread-count stages, and every `tween(1)` fallback that is not a
  true reduced-motion snap.
- [x] **G-02 No v6 reuse.** All fixes stay in `ui/next`; do not copy the old
  `ui/` composer, cards or navigation.
- [x] **G-03 No worm rims.** Light effects are static rim highlights, accent
  glows, focus rings, selected tints, the approved badge sheen and the QR
  halo/scan. No travelling rim, no new decorative loop.
- [x] **G-04 Theme-only colours.** No colour literals outside `theme/`. Existing
  token audit must keep passing.
- [x] **G-05 Layout gates.** 320/412dp, 100%/200% font, IME open/closed,
  safe areas, RTL. No clipped, overlapping or unreachable controls.
- [x] **G-06 One interaction contract.** Every clickable surface has press
  feedback, the right haptic, focus/disabled semantics, and one action node.
- [x] **G-07 One server identity contract.** `serverAvatarPath` flows from
  persisted state to every server identity surface; fallback monogram is only a
  fallback.
- [x] **G-08 Hide unfinished UI.** If a control has no working path, hide it
  rather than showing a dead end. If the action is kept, wire it and surface
  failures.

## P0 — fix in this pass

### Composer and chat input

- [x] **CMP-01 Attach tray and input row overlap.** `AnimatedContent` in
  `screens/chat/ChatComposer.kt:133-151` emits the attach tray, input row and
  counter as independent root children; all are placed at `TopStart`, so the
  input row draws over the tray. Wrap normal content in one `Column` in the
  correct order: pending/reply/burn → attach tray → input row → counter. Add a
  regression case with `attachOpen = true` and editing.
- [x] **CMP-02 “+” must stay reachable.** Delete `showAttach = !focused`
  (`ChatComposer.kt:189,206`) and the conditional `if (showAttach)` in
  `screens/composer/ComposerTray.kt:262-272`. Keep a fixed 48dp action slot.
  Tapping “+” clears field focus with `LocalFocusManager` before opening the
  tray. Group chat inherits the fix.
- [x] **CMP-03 Composer layout animation.** Animate the attach tray with
  `AnimatedVisibility` (fade + expand/shrink 260ms), animate the optional bands
  and counter (pending, reply/edit, burn chip, counter) with
  `AnimatedVisibility`/`animateContentSize` 260ms, and animate the field focus
  border/glass 260ms. Reduced motion snaps. No layout jump when focus changes.
- [x] **CMP-04 Composer 320/200/IME bounds.** Cap the attach tray with a
  scrollable `heightIn(max = …)`; make `maxLines` adaptive (3 at ≥145% font or
  IME open); make the voice bar compact at narrow widths/large text; ellipsize
  pending cards, reply previews, burn chip, placeholder and counter; use an
  ellipsized `TextOverflow` everywhere. Keep Send always visible.
- [x] **CMP-05 Composer semantics and state.** Add a real focus owner
  (`onFocusChanged`/hoisted focus, not `LaunchedEffect(focused)`), a field
  accessibility label, `BackHandler` to close the attach tray, close the tray
  on voice/send/focus, and expanded/selected state on “+”. Replace the
  send/mic `Crossfade` with one action node or disable the outgoing node.
- [x] **CMP-06 Composer width/safe area.** Cap the composer to
  `contentMaxWidth` on tablets; paint the tray background behind the bottom
  safe area and apply IME/nav insets once; keep the timeline pinned to the
  bottom when composer/IME height changes.
- [x] **CMP-07 Composer send/edit contracts.** Canceling edit must restore the
  pre-edit draft; locked voice “Stop” must stop-and-send (or be explicitly
  “Discard” with danger styling); removing a pending attachment must cancel its
  upload; attaching must not silently clear the draft/reply; failed pending
  cards need a real Retry or must not tell the user to tap Send.

### Interaction foundation

- [x] **INT-01 Bare clickables have no press visual.** There is no Material
  ripple in `SynaTheme`. Add one shared press contract and apply it to contact
  rows, search hits, archived rows, chat/header avatars, pinned banner, message
  bubbles, media tiles, group member rows, settings identity cards, picker
  tiles, retry/cancel links and menu rows. Pressed state starts immediately;
  visual press settles over 260ms.
- [x] **INT-02 Tabs, nav bar and segmented control have no press
  acknowledgement.** Add per-item press state, tint/scale, focus ring and
  haptic on press; selection haptic on change; re-tap acknowledgement on the
  already-selected item.
- [x] **INT-03 Haptic vocabulary is incomplete.** Add `reject()`, `warn()`,
  `toggle(on)`, `selectionTick()` and use `confirm()`. Wrong PIN, validation,
  TLS warning, destructive arm and failed actions must vibrate. Use
  `LONG_PRESS` for long-press, not `KEYBOARD_TAP`.
- [x] **INT-04 Double haptics and false haptics.** Default release haptic is
  on, so every button ticks twice; a cancelled press (scroll/leave) still ticks.
  Default `releaseHaptic = false`; distinguish `PressInteraction.Release` from
  `Cancel`; remove the duplicate chip tick in compact segmented control; one
  intentional action = one haptic.
- [x] **INT-05 Disabled states look enabled.** Add a 260ms disabled crossfade
  (≈0.42 alpha or `inkTertiary`) to switch, checkbox, radio, slider, dropdown,
  tabs, nav, segmented control and list rows; dim leading/subtitle/trailing
  content too.
- [x] **INT-06 Focus rings are missing.** Add a shared `synaFocusRing` (2dp
  accent, 260ms alpha/width) to chips, rows, tabs, nav, menus, dropdowns, fields,
  segmented control, search/contact rows, pickers and tiles.
- [x] **INT-07 Checkbox/radio press state is dead.** Apply the press state to
  the mark, add a press halo and a single toggle haptic; make the whole label
  row toggleable.
- [x] **INT-08 Slider, dropdown, menu and picker interactions are flat.**
  Slider needs per-step ticks, finish haptic and a smooth thumb swell; dropdown
  needs chevron rotation, expanded/selected semantics and a checkmark; menu rows
  need press tint/scale and destructive warning; pickers need press/selection
  animation and toggle haptics.
- [x] **INT-09 Buttons/FABs: one press transform and loading semantics.**
  Remove the double send-pulse + `synaPress` compression. Animate spinner
  presence at 260ms, reserve icon width, expose loading/disabled state, and
  remove the clipped `showDot` (dot is cut by `clip(CircleShape)`).
- [x] **INT-10 Press light is too weak.** Make rim intensity respond to press
  (1.0 → 1.20) with a full-surface sheen; accent glow should rise on press, not
  be constantly full. Add the same light to ACCENT icon buttons. No travelling
  edge.

### Server identity

- [x] **SRV-01 Server avatar data is dropped.** Add `avatarPath` to
  `ServerSummary`, `ServerUi`, `ProfileServerUi`, `ContactsScreenState`,
  `SearchScreenState`, `SettingsUiState`, `AboutUiState`, `PairingPreviewUi`;
  populate active and inactive paths in `Models.serverSummaries()`,
  `NextMappers.serverUiList()` and every screen mapper.
- [x] **SRV-02 Shared server mark.** Extend `ServerGlyph`/create `ServerAvatar`
  to accept `avatarPath`, render `GlassAvatar`-style image with crossfade,
  keep health dot/selected ring, use `fontScale = 1` monogram fallback, and
  clear the old image when the path changes. Use it in every server surface.
- [x] **SRV-03 Primary surfaces.** Chats header switcher chip and dropdown
  rows (with per-server avatars and selected check), Profile active/other
  servers, Servers list/header/active card, Settings server badge, Chat header
  and identity QR, Contacts/Search headers and empty states.
- [x] **SRV-04 Secondary surfaces.** About server row, share-target sheet,
  create/join group sheets, server-admin sheets and action rows, server
  members/ownership rows, appearance live proof, server invite rows. Replace
  fake “A/B/O” discs with semantic icons or real avatars.
- [x] **SRV-05 Server identity layout.** FlowRow the active-card badges/buttons,
  ellipsize active names, keep the health dot/ring out of caller clips, and
  keep the custom image visually identical to the fallback frame.

### Overlays and motion

- [x] **MOT-01 Sheets/dialogs have no exit.** `GlassSheet` and `GlassDialog`
  early-return on `visible = false`. Add a retained present state with a 260ms
  fade/slide/scale exit, animate panel content size 260ms, and update all
  callers to keep the host composed. Add drag-to-dismiss with threshold haptic
  to the sheet handle.
- [x] **MOT-02 Popovers/menus have no exit.** Keep the popup composed through
  a 260ms fade/scale exit; animate chevrons; clamp/scroll long menus; align
  right-edge anchors to their end.
- [x] **MOT-03 Screen/search/pinned/media transitions.** Animate top-level
  route changes, in-chat search header/body, pinned banner, media viewer
  open/close, onboarding conditional panels and search states at 260–320ms;
  reduced motion snaps. Keep the timeline alive under the search overlay.
- [x] **MOT-04 List/item motion and reduced motion.** Use `animateItem` with
  explicit 260ms fade/placement for chats, contacts, search, pinned and media
  rows; skip placement under reduced motion. Gate delivery marks, burn pulse,
  nav scale, pin/mute scale and unread exit scale. Freeze or explicitly approve
  typing dots, recording pulse and waveform loops.
- [x] **MOT-05 No sub-260ms visible token.** Fix `PressMs`, `TooltipMs`, the
  130ms unread pop and any `tween(1)` that is not a reduced-motion snap.
  `SynaMotionTest` must enforce the new floor.

### Unfinished UI — hide or wire

- [x] **UNF-01 Hide dead wallpaper controls.** Custom wallpaper and Pattern
  intensity do not persist/apply; either implement a picker + intensity field
  or remove both. `NextMappers.kt:163-173`, `WallpaperSettingsSheet.kt:149-179`.
- [x] **UNF-02 Hide fake video playback.** The media viewer play button only
  flips a boolean; either implement real video or remove the play affordance and
  route videos to the system viewer. `MediaViewerScreen.kt:282,387-434`.
- [x] **UNF-03 Hide unreachable/misleading About and onboarding facts.**
  Hardcoded “1 of 1 verified”, “Build time Unknown”, wrong security/license
  links, and the nonexistent “Diagnostics” destination must be corrected or
  removed. `NextMappers.kt:1083-1099`, `AboutScreen.kt:300,401,520-526`,
  `OnboardingScreen.kt:162-169`.
- [x] **UNF-04 Hide the dead pending-request UI.** Requests are always empty
  and accept/decline are no-ops. Remove the section/callbacks or wire a real
  source. `NextMappers.kt:349-356`, `SynaNextApp.kt:865-866`.
- [x] **UNF-05 Group overflow menu must not open Group Info.** Pass the real
  menu intent or remove the duplicate `onOpenMenu` action; ensure search/info
  are reachable. `GroupHeader.kt:60-70`, `ChatHeader.kt:241-248`.
- [x] **UNF-06 Wire visible failures and destructive actions.** Reset data must
  not report success on failure; contact delete/avatar removal must not swallow
  errors; server refresh/member/invite errors must not render as empty data;
  Add-server must stay open until the result. `SynaNextApp.kt:392-396,
  910-917,1148-1163,1405-1412,1639-1645`, `NextServerScreen.kt:552-560`.
- [x] **UNF-07 Search/file/direct-message/contact attachment promises.** “Open
  file” must open the file/attachment, “Direct message” must start a compose
  flow, and the Contact attachment must attach a contact card or be removed.
  `SynaNextApp.kt:967-976,781-783`, `NextChatRoute.kt:690-696`.
- [x] **UNF-08 Group admin/member/invite correctness.** Use `GroupUiState.canActOn`
  to hide owner-target actions, carry real invite code/link, open a member
  profile instead of copying an ID, and surface the actual invite failure.
  `GroupInfoSheet.kt:154-159`, `GroupHeader.kt:164-230`,
  `NextMappers.kt:993-1003`, `NextChatRoute.kt:744-752,832-841`.
- [x] **UNF-09 Pending attachment truthfulness.** Show real size/progress or
  indeterminate progress; implement retry/cancel; do not show “tap send to
  retry” when send cannot retry. `NextChatRoute.kt:190-226,566-607`,
  `ComposerTray.kt:476-497`.
- [x] **UNF-10 Fake presentation data.** Replace hash-generated waveforms and
  fixed 4:3 image ratios with real metadata or an explicit decorative
  placeholder; fix “Available” presence fallback and “Recent people” including
  groups. `NextMappers.kt:787,869-875`, `ChatsSheets.kt:105-125`.

### Theme, contrast and accessibility foundations

- [x] **THM-01 Accent foreground contrast.** Compute `onAccent` per palette and
  surface, not only from `dark`; add contrast tests for 4 accents × dark/light.
  `AccentTokens.kt:107-119`.
- [x] **THM-02 Outgoing bubble contrast.** Add bubble-aware accent/danger/
  warning/overlay tokens so Paper outgoing bubbles (near-black) stay readable.
  `MessageBubble.kt:361-365,586-598,659-669,1046-1051`.
- [x] **THM-03 Media overlay ink.** Use a dedicated `onScrim` for play/duration
  overlays; current `ink` disappears in Paper. `MessageBubble.kt:586-598`,
  `MediaViewerScreen.kt:410-422`, `MediaGallerySheet.kt:242-268`.
- [x] **THM-04 Header surface.** Replace opaque-ish `canvas.copy(alpha)` bands
  with one shared top-bar treatment (transparent over the field or real glass)
  across Chat, Settings, About, QR, Media, Servers. `ChatHeader.kt:84`,
  `SettingsScreen.kt:325`, `AboutScreen.kt:81`, `QrViewerScreen.kt:102`,
  `QrScannerScreen.kt:93`, `MediaViewerScreen.kt:128`, `NextServerScreen.kt:170`.
- [x] **THM-05 Progress/text-field/toast semantics.** Apply progress
  `contentDescription` + indeterminate range, field labels/error text and
  `stateDescription`, and toast live regions/tone. `GlassProgress.kt:51-87,
  162-197`, `GlassTextField.kt:89,119-192`, `GlassToast.kt:44-49,109-181`.
- [x] **THM-06 Destructive dialogs look positive.** Add dialog tone
  (DANGER/WARNING) and pass it from delete/clear/reset/sign-out/remove flows.
  `GlassSheet.kt:283-296`.
- [x] **THM-07 Dangerous immediate actions.** Add confirmation to “Delete
  conversation” and make destructive labels/arming consistent. `ChatsSheets.kt:
  217-230`, `ResetDialogs.kt:34-49`, `DevicesSettingsSheet.kt:150-155`,
  `GroupInfoSheet.kt:291-296`.
- [x] **THM-08 System-follow appearance.** Pass real `systemDark` into
  Settings/Profile/Appearance mapping and add an explicit “System” choice; do
  not display SYSTEM as Paper. `NextMappers.kt:116-123,180,419,1031`,
  `SynaNextApp.kt:193`.
- [x] **THM-09 Text-field and composer focus/error feedback.** Animate focus
  border/ring 260ms; add reject haptic and optional reduced-motion-safe shake;
  replace the generic “Text field action” label. `GlassTextField.kt:84-116,
  175-192`, `ComposerTray.kt:166-181`.

## P1 — next pass

- [x] **P1-01 320/200 layout audit fixes.** Headers use the viewport gutter;
  contact rows start at the gutter; media grid 3×100dp overflows; appearance
  swatches 3×104dp overflow; server active card badges/buttons don't wrap;
  group/about badge rows don't wrap; empty-state ornaments push actions below
  the fold. `Dimensions.kt:31-32`, `ChatsHeader.kt:89`, `ContactsComponents.
  kt:96,165-181`, `MediaGallerySheet.kt:143-152`, `AppearanceSettingsSheet.kt:
  84,163-168`, `NextServerScreen.kt:277-369`, `GroupInfoSheet.kt:128-151`,
  `AboutScreen.kt:203-216,246-260`, `ContactsComponents.kt:405`,
  `SearchComponents.kt:507`.
- [x] **P1-02 One top bar and one list-row anatomy.** Unify back icon sizes,
  title scales, gutters, hairline presence, section labels, leading width,
  divider inset and last-row divider. `ChatHeader.kt:96-103`,
  `SearchComponents.kt:99-105`, `SettingsScreen.kt:347-352`,
  `ChatsHeader.kt:114-119`, `ProfileScreen.kt:255-260`,
  `GlassListRow.kt:57,133-135,154-176`.
- [x] **P1-03 Search/contacts/group/profile media interaction polish.** Search
  hits share one anatomy and use real avatars; contacts/search rows get press
  feedback; group member rows are tappable; archived row dims animatedly;
  media tiles/pager/zoom/play get press and haptics.
- [x] **P1-04 Settings/Profile IA and controls.** One canonical settings hub,
  one QR presentation, one verified-device treatment, one invite status
  formatter, one storage badge/bar, one About card/row style.
- [x] **P1-05 Copy, plurals and locale.** Replace “1 members/admins/attachments”
  with plurals, unify delivery/destructive labels, use locale-aware dates and
  file-size/MIME labels, and localize Today/Yesterday. `ChatSheets.kt:307,462,
  720-727`, `GroupInfoSheet.kt:111,135,140`, `ChatsSheets.kt:109,155`,
  `SettingsScreen.kt:203`, `StorageSettingsSheet.kt:91`, `ChatsRow.kt:343`,
  `HomeModels.kt:133`, `ChatModels.kt:327-332,470-481`, `NextMappers.kt:335-343`.
- [x] **P1-06 Accessibility semantics.** Add headings, selected state,
  expanded state, presence descriptions, count context, photo labels, real
  toggle rows, correct chip/tab roles and remove duplicate onClick labels.
  `GlassSheet.kt:159-172`, `GlassHeader`, `GlassChip.kt:97-101`,
  `GlassTabs.kt:89-97`, `GlassNavBar.kt:162-178`, `GlassMenu.kt:106-116`,
  `GlassSegmentedControl.kt:94-105,154-191`, `GlassAvatar.kt:68-92`,
  `MessageBubble.kt:241-253,510-527`.
- [x] **P1-07 Media/QR/duplicate controls.** Remove duplicate favourite/pager
  controls, fix error icon, one QR surface and one identity vocabulary, scanner
  payload-kind copy. `MediaViewerScreen.kt:169-185,286-294,611-627`,
  `ProfileScreen.kt:228-234`, `ProfileComponents.kt:762-833`,
  `SettingsScreen.kt:366-373`, `QrViewerScreen.kt:203-263`,
  `QrScannerScreen.kt:120,357,417`.
- [x] **P1-08 Notifications/device/app-icon edge states.** One system-settings
  action, disable previews when notifications are blocked, non-clickable
  verified badge or explicit re-verify, app-icon busy spinner/disabled rows,
  Add-contact sheets dismiss before QR/share. `NotificationSettingsSheet.kt:
  77-97`, `DevicesSettingsSheet.kt:248-257`, `AppIconSettingsSheet.kt:69-123`,
  `ContactsComponents.kt:510-523`.
- [x] **P1-09 Server identity secondary surfaces.** All SRV-04/05 surfaces,
  server member avatars, server invite status/counts, admin semantic icons,
  empty-state server mark, appearance sample server. `NextServerScreen.kt:
  185-193,222-258,450-523,700-717`, `NextSheets.kt:592-678`,
  `ServerAdminSheets.kt:120-125,273-278,386-415`, `SearchComponents.kt:458`,
  `ChatsScreen.kt:415-426`, `ContactsComponents.kt:399-405`,
  `AppearanceComponents.kt:319-324`.
- [x] **P1-10 Light effects and clipping.** Press sheen/rim/glow response,
  ACCENT icon-button glow, badge dot outside clip, avatar rings without caller
  clips, glow elevation trimmed at 320dp, one overlay opacity/hairline token
  set. `GlassRim.kt:67-75`, `GlassMotion.kt:61-76`, `GlassButton.kt:166-170`,
  `GlassIconButton.kt:100-105,151-159`, `GroupHeader.kt:107-109`,
  `SettingsScreen.kt:377`, `QrViewerScreen.kt:342-346`, `GlassMenu.kt:88`,
  `GlassToast.kt:135`, `GlassTooltip.kt:75`, `GlassBadge.kt:123,218`,
  `HomeChrome.kt:369`.
- [x] **P1-11 Remaining reduced-motion gaps.** Delivery marks, burn pulse, nav
  icon scale, pin/mute scale, unread exit scale, list placement and
  `animateScrollToItem` must snap; `SizeTransform` must not spring. Approved
  loops list must explicitly include typing/recording/waveform or freeze them.
  `MessageBubble.kt:370-380,762-778`, `GlassNavBar.kt:188-192`,
  `ChatsRow.kt:176-202`, `GlassBadge.kt:202-207`, `ChatTimeline.kt:370-384`,
  `ComposerTray.kt:600-614,709-747`.
- [x] **P1-12 Server identity layout and stale avatar.** FlowRow server active
  card, 200% monogram sizing via `fontScale = 1`, reset avatar image on path
  change. `NextServerScreen.kt:277-369,711-715`, `HomeChrome.kt:251-257`,
  `LocalMedia.kt:29-45`.
- [x] **P1-13 Group/server member and action correctness.** Hide owner-target
  actions, real invite code/link, member profile sheet, server member avatars,
  semantic admin icons, not-found/invite status formatting.
  `GroupInfoSheet.kt:154-159`, `GroupHeader.kt:164-230`,
  `NextMappers.kt:993-1003`, `NextChatRoute.kt:744-752,832-841`,
  `NextServerScreen.kt:450-523`.
- [x] **P1-14 Unfinished wiring batch 2.** Group invite data, search-file open,
  direct-message picker, contact attachment card, upload progress/retry,
  server admin error surfaces, Add-server sheet lifecycle, swallowed failures.
  `NextChatRoute.kt:190-226,566-607,690-696,744-752`,
  `SynaNextApp.kt:392-396,781-783,967-976,1148-1163,1405-1412,1639-1645`,
  `NextServerScreen.kt:552-560`, `NextMappers.kt:993-1003`.

## P2 — polish backlog

- [ ] **P2-01 List rows and dividers.** Last row divider, leading-aware divider
  inset, disabled leading/subtitle, selected semantics only on selectable rows,
  menu interaction keys by id/index. `GlassListRow.kt:57,99,133-135,154-176`,
  `GlassMenu.kt:96`, `SettingsScreen.kt:140-181`,
  `ProfileComponents.kt:738-758`, `ChatSheets.kt:334-360`,
  `AboutScreen.kt:461-474`.
- [ ] **P2-02 Selected checkmarks and menu alignment.** Reserve icon gutter,
  add check/selected tint, remove trailing “Selected” strings, animate check
  260ms. `GlassMenu.kt:121-158`, `GlassDropdown.kt:136`,
  `ChatsHeader.kt:164-170`.
- [ ] **P2-03 Unread/verified/presence/mute/health consistency.** One unread
  badge/cap, verified mark in chat rows, real presence mapping or remove
  affordances, neutral mute, consistent server health color + description.
  `GlassBadge.kt:188-264`, `ChatTimeline.kt:447-457`,
  `HomeFormat.kt:22-39`, `ChatsRow.kt:154-202`, `ChatHeader.kt:130-138`,
  `ContactsComponents.kt:207-214`, `NextMappers.kt:310,365,695,957`,
  `HomeChrome.kt:227-233`, `ProfileComponents.kt:362-369`,
  `GroupInfoSheet.kt:144-150`.
- [ ] **P2-04 Search result anatomy.** Shared person/message/file row, real
  avatars for message hits, group divider policy. `SearchComponents.kt:
  157-206,243-287,356-394`.
- [ ] **P2-05 Empty states and ornaments.** Consistent large-text ornament
  rule; server mark instead of brand mark for server-scoped empties.
  `ChatsScreen.kt:421-426`, `ContactsComponents.kt:405`,
  `SearchComponents.kt:507`.
- [ ] **P2-06 Popover clamping/scroll.** Long menus scroll; right-edge anchors
  align to end; max height from window. `GlassPopover.kt:56-92,112-123`,
  `GlassMenu.kt:83-94`.
- [ ] **P2-07 Copy/plurals/dates/delivery/destructive labels/MIME.** One
  pluralize path, one delivery vocabulary, one destructive cancel label,
  locale-aware dates/times, friendly MIME labels, remove reviewer-facing copy.
  `ChatSheets.kt:307,462,662-670,720-727`, `GroupInfoSheet.kt:111,135,140,
  291-296`, `ChatsSheets.kt:109,155`, `SettingsScreen.kt:203`,
  `StorageSettingsSheet.kt:91`, `ChatsRow.kt:343`, `HomeModels.kt:133`,
  `ChatModels.kt:327-332,470-481`, `NextMappers.kt:335-343`,
  `MessageBubble.kt:1083-1092`, `ChatSheets.kt:243-248`,
  `ProfileComponents.kt:682`.
- [ ] **P2-08 Error surfaces and destructive row styling.** Show actual errors
  in Chats/Contacts, use one error panel, tint destructive settings row leading
  icon/title. `ChatsScreen.kt:412-414`, `ContactsComponents.kt:395-397`,
  `SettingsScreen.kt:606-628`.
- [ ] **P2-09 QR/identity vocabulary.** One QR surface, one identity string,
  scanner payload-kind copy. `ProfileScreen.kt:272-278`,
  `SettingsScreen.kt:366-373`, `ProfileComponents.kt:212-218,762-833`,
  `QrViewerScreen.kt:96-155`, `QrScannerScreen.kt:120,357,417`.
- [ ] **P2-10 Role/server terminology.** Centralize role labels, choose
  “server” vs “relay”, fix `owner`/`admin` raw badges. `NextMappers.kt:224`,
  `ChatsHeader.kt:233`, `ProfileComponents.kt:358-360`,
  `NextServerScreen.kt:320`.
- [ ] **P2-11 Notification/device/app-icon details.** One system-settings
  row, disable previews when blocked, verified badge not a button, app-icon
  busy state, Add-contact dismissal. `NotificationSettingsSheet.kt:77-97`,
  `DevicesSettingsSheet.kt:248-257`, `AppIconSettingsSheet.kt:69-123`,
  `ContactsComponents.kt:510-523`.
- [ ] **P2-12 Server invites/storage/About cards.** Share invite status/count
  formatter, `GlassBadge` for Local, rounded storage bar, `SynaPanel`/icon-disc
  consistency. `NextServerScreen.kt:450-465`,
  `StorageSettingsSheet.kt:205-269`, `AboutScreen.kt:271-278,391-397,
  460-474`.
- [ ] **P2-13 Settings state/app-icon/edit-name edge cases.** Key
  `initialSection`; app-icon busy visual; edit-name `enabled = valid` and real
  error text. `SettingsScreen.kt:91-98`, `AppIconSettingsSheet.kt:69-123`,
  `ProfileComponents.kt:619-645`.
- [ ] **P2-14 Header counts/avatar presence/labels.** Count context, presence
  state description, remove duplicate onClick labels, correct chip/tab roles.
  `GlassBadge.kt:239-264`, `HomeChrome.kt:318-347`, `GlassAvatar.kt:68-92`,
  `GlassChip.kt:97-101`, `GlassTabs.kt:89-97`, `GlassNavBar.kt:162-178`,
  `GlassSegmentedControl.kt:94-105,154-191`.
- [ ] **P2-15 Switch/checkbox row labels.** Whole row toggleable, label
  semantics, control visual child. `GlassSwitch.kt:167-247`,
  `GlassCheckbox.kt:176-206`, `GlassRadio.kt:125-154`,
  `NextSheets.kt:113-135`.
- [ ] **P2-16 Headings/selected semantics.** Sheet/dialog/screen headings,
  selected icon buttons. `GlassSheet.kt:159-172`, `ChatHeader.kt:122-129`,
  `AppLockScreen.kt:128-137`, `GlassIconButton.kt:115`.
- [ ] **P2-17 FAB/nav reduced motion.** Disabled FAB glow, nav icon scale snap.
  `GlassFab.kt:70-83`, `GlassNavBar.kt:183-192`.
- [ ] **P2-18 Dimension/token audit.** Move control sizes/gaps into
  `SynaSizes`; add raw-dp audit with an allowlist for decorative art.
  `GlassButton.kt:73-84`, `Dimensions.kt:7-13`.
- [ ] **P2-19 Overlay glass/hairline tokens.** One opacity/rim/hairline set.
  `GlassMenu.kt:88`, `GlassToast.kt:135`, `GlassTooltip.kt:75`,
  `GlassBadge.kt:123,218`, `HomeChrome.kt:369`.
- [ ] **P2-20 Avatar/badge truncation.** Grapheme-aware initials, ellipsis/
  wrap long badges. `GlassAvatar.kt:104-113`, `GlassBadge.kt:159-165`.
- [ ] **P2-21 Dropdown semantics/empty state.** Expanded state, selected
  check, disabled-looking empty. `GlassDropdown.kt:50,93,128-186`.
- [ ] **P2-22 Message bubble role/photo labels.** Non-actionable bubbles not
  buttons; photo labels; media press/long-press. `MessageBubble.kt:241-253,
  510-527`.
- [ ] **P2-23 Identity avatar rings.** One accent ring for own identity, no
  presence ring. `ProfileComponents.kt:231-236`, `SettingsScreen.kt:382-386`,
  `QrViewerScreen.kt:174-179`.
- [ ] **P2-24 System appearance and localization root fixes.** See THM-08/
  P2-07; extract copy to resources and use localized formatters. `ui/next`
  has 0 `stringResource` calls.
- [ ] **P2-25 Recent people/header status.** Rename to Recent conversations,
  filter groups or label them; one presence label. `ChatsSheets.kt:96-125`,
  `NextMappers.kt:689-695`, `ChatHeader.kt:151-162`.
- [ ] **P2-26 Icon button size/dot/long-press.** Visual size vs 48dp target,
  dot outside clip, long-press haptic, re-tap selected acknowledgement.
  `GlassIconButton.kt:69-104,105,151-159`, `GlassButton.kt:109,195`,
  `GlassInteraction.kt:73,121`.
- [ ] **P2-27 Loading states/busy semantics.** Spinner fade/scale, reserve icon
  slot, stateDescription, app-icon rows disabled. `GlassButton.kt:211-221`,
  `GlassIconButton.kt:118-123`, `GlassFab.kt:103-115`,
  `AppIconSettingsSheet.kt:69-97`.
- [ ] **P2-28 Media/picker/QR/app-lock haptics.** Gallery tile, pager settle,
  zoom, video play, scanner found/error, torch toggle, PIN digits, wrong PIN,
  unlock, copy/share. `MediaGallerySheet.kt:216-221`,
  `MediaViewerScreen.kt:274-345,410-424`, `QrScannerScreen.kt:126-135,
  225-238,376-490`, `QrViewerScreen.kt:272-298`, `PinPad.kt:139-181,336-344`,
  `AppLockScreen.kt:78-140,409-418`.
- [ ] **P2-29 Destructive haptics/light.** Warn on arm, confirm after success,
  danger rim/tint 260ms, no pulse. `ResetDialogs.kt:40-49`,
  `SynaNextApp.kt:2046-2054`, `NextSheets.kt:507-520`,
  `ChatsSheets.kt:217-230`, `GroupInfoSheet.kt:247-280`,
  `ServerAdminSheets.kt:303-317`, `DevicesSettingsSheet.kt:156-164`.
- [ ] **P2-30 Continuous loop vocabulary.** Typing/recording/waveform loops
  need explicit approval or static mid-frame. `ChatTimeline.kt:370-384`,
  `ComposerTray.kt:600-614,709-747`.

## Batch plan

1. **Batch A — motion policy + composer** (CMP-01…07, MOT-05, INT-09/10 where
   they touch the composer). Files: `screens/chat/ChatComposer.kt`,
   `screens/composer/ComposerTray.kt`, `screens/chat/ChatScreen.kt`,
   `screens/group/GroupChatScreen.kt`, `theme/Motion.kt`.
2. **Batch B — interaction foundation** (INT-01…10, MOT-04/05, THM-05/09,
   P2-15/16/22/26/27 where shared). Files: `controls/*`, `glass/*`,
   `theme/Motion.kt`.
3. **Batch C — server identity core** (SRV-01/02, THM-01/02/03, P1-12).
   Files: `data/Models.kt`, `state/home/HomeModels.kt`,
   `state/chat/SettingsState.kt`, `state/home/OnboardingState.kt`,
   `app/NextMappers.kt`, `screens/home/HomeChrome.kt`, `media/LocalMedia.kt`.
4. **Batch D — overlays** (MOT-01/02/03, THM-06/07, INT-09 sheet parts). Files:
   `controls/GlassSheet.kt`, `controls/GlassPopover.kt`, all sheet/dialog
   callers.
5. **Batch E — server identity surfaces** (SRV-03/04/05, P1-09/P1-13). Files:
   chats/profile/settings/contacts/search/about/qr/share/group/server screens.
6. **Batch F — unfinished UI hide/wire** (UNF-01…10, P1-03/08/14). Files as
   listed in each item.
7. **Batch G — layout/copy/a11y polish** (P1-01/02/04/05/06/07/10/11, P2-*).

Each batch must run `scripts/check-version-consistency.sh`,
`android/scripts/audit-next-tokens.sh`, and the Android compile/test/lint gates.
