# Local pinned messages

Pinned messages are a device-local convenience for 1:1 and MLS group chats.
They are never written to the wire, never included in a relay request, and
never visible to another member.

## Storage

The pin map is per server so switching servers cannot mix conversations:

```text
PersistedState.pinnedMessageIdsByConversation: Map<String, List<String>>
PersistedServerState.pinnedMessageIdsByConversation: Map<String, List<String>>
```

The key is the conversation id (`peerIdHex` for 1:1 chats, `groupIdHex` for
groups). The value is an ordered list of local `ChatMessage.id` values.
`toServerState` and `withServerState` copy the map into and out of per-server
snapshots. Persisted state remains version 2; older JSON without the field
decodes to an empty map.

## Cap and order

- At most 20 pins per conversation (`MAX_PINNED_MESSAGES_PER_CONVERSATION`).
- New pins are inserted at the front, so the list is newest-pinned first.
- Toggling an existing pin removes it.
- Pinning beyond the cap drops the oldest pin.
- Only unexpired text, image, file, and voice chat rows can be pinned. Control
  bodies (reactions, edits, profiles, receipts, typing) are never pinnable.

## Pruning

A pin is removed when its message is deleted for this device, cleared with the
chat, expired, removed by the 5,000-message history cap, hidden with a deleted
contact, or wiped by a reset. `prunePinnedMessages` performs the cleanup before
each persist; `resolvePinnedMessages` also ignores any stale id at read time so
the UI cannot show a dead pin between writes.

## UI

- Long-pressing an eligible bubble offers **Pin message** or **Unpin message**
  with the existing reply, copy, forward, edit, delete, and reaction actions.
- A pin button with a count appears in the chat header when the conversation has
  pins.
- A compact banner below the header shows the newest pinned sender and snippet.
- Tapping either opens a sheet listing sender, snippet, timestamp, jump, and
  unpin actions. The sheet shows an empty state after the last unpin.
- Jump uses the existing message list state and briefly highlights the bubble.
  If the target disappears between opening the sheet and jumping, a warning
  offers to clear the stale pin instead of failing silently.
- Pins are announced with explicit content descriptions, the sheet heading has
  heading semantics, count changes use a polite live region, and icon actions
  keep 48dp targets.

## Limitations

- Pins do not sync across devices or with other members.
- There is no server-wide or group-wide pin.
- Pin metadata is not covered by any protocol signature.
