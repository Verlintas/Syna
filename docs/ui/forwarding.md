# Message forwarding

Forwarding sends a fresh copy of one local message to one or more other
conversations. The original message stays in its chat; no extra copy is added
to the source conversation.

## Picker

Long-pressing a text, image, file, or voice message offers **Forward**. The
picker is a searchable bottom sheet containing visible contacts and joined
groups:

- The source conversation is excluded.
- Up to 10 conversations may be selected (`MAX_FORWARD_TARGETS`).
- Each row is a checkbox with a 48dp minimum touch target; the whole row
  toggles it.
- The selected count and the limit warning use a polite live region.
- **Clear** removes the selection, **Cancel** closes the sheet, and
  **Forward to N** is disabled while N is 0.

Selection is stored as conversation ids, deduplicated on every toggle, and
capped before the request reaches the repository.

## Execution

`SynaRepository.forwardMessageToTargets` forwards sequentially through the
existing `forwardMessage` path. Text is sent as a normal text message.
Attachments follow the existing ownership rules:

- An attachment this device uploaded reuses its encrypted blob and adds grants
  for the target.
- An attachment received from someone else is decrypted locally and uploaded
  again, because only the blob owner can grant access.
- Replies, edit markers, and the source conversation's burn/TTL settings are
  never copied; the target conversation's own disappearing and burn settings
  apply.

A failure for one target does not stop later targets. Duplicate ids and blank
ids are ignored, and the repository enforces the same 10-target cap as a
defence in depth.

## Result

After the batch:

- Every target succeeded: **Forwarded to N.**
- Some failed: **Forwarded to X of N. Failed: Name, Name.** (at most two names,
  then "and N more")
- None succeeded: the first concrete error is shown so recovery guidance is
  preserved; otherwise **Forwarding failed for all N conversations.**

The summary contains only counts and conversation names. Message text,
attachment file names, and other content are never included.

## Limitations

- Forwarding is best effort. Partial success is not rolled back.
- There is no retry button for failed targets; reselect them and forward again.
- The batch runs on the repository's application scope, so leaving the source
  chat does not cancel it. If the process dies mid-batch, already-sent targets
  stay sent and later targets are not queued.
