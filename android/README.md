# Android client

**Status:** M1 vertical slice implemented. The client can create a device-local
identity, claim or join a Syna relay, add contacts by Syna ID, and exchange 1:1
end-to-end encrypted text. State and ratchet sessions survive process restarts.

This is pre-release, unaudited software. TLS 1.3 with certificate pinning and
signed server hello is supported; cleartext HTTP remains available for local
development and is visibly warned in the UI.

## What works

- Onboarding: generate an Ed25519/X25519 identity, then claim a fresh server
  with its setup code or join an existing server with a single-use invite.
- Chats, Contacts, and Profile tabs. There is no Server tab.
- Server chip with an anchored details menu, owner/member badge, fingerprint,
  and connection state.
- Add a contact by pasting either `syna:...` or the 32-character hex ID, or by
  scanning their QR code.
- Scan a `syna://setup` QR from the server GUI to fill the address, admission
  code, owner/invite mode, and TLS fingerprint; the fingerprint is pinned before
  the first request. See [deployment](../docs/deployment.md) for LAN, VPN, and
  L4-tunnel paths; there is no built-in NAT traversal.
- 1:1 text over the Syna v0.1 X3DH-like handshake and ratchet.
- Encrypted image and file attachments: client-side AES-256-GCM chunk
  encryption, server blob reservation/upload/grants, download and decrypt
  into app-private storage. The UI cap is 25 MiB; the server cap is 100 MiB and
  blob TTL is 7 days.
- v1 groups: create a group, add/remove contacts, signed membership mirror,
  pairwise fan-out text/image/file messages, sender names, group info,
  owner-managed rename/add/remove, and owner-managed group photos. The relay's
  bounded membership-event history is fetched after the highest retained event,
  every event is signature/actor verified by the Rust core, and verified
  add/remove/leave/rename/photo changes render as centered system rows in the
  chat timeline. Events are stored per server, capped at 500 per group, and
  retained as read-only history after leaving.
- Encrypted voice messages: AAC/MP4 recording (max 5 minutes, 10 MiB), AES-GCM
  blob upload, playback with play/pause and waveform, in 1:1 and groups.
- TLS 1.3 with a pinned self-signed certificate and signed server hello. A
  scanned setup QR can pin the fingerprint before the first request; otherwise
  the first HTTPS connection records it, and later connections reject a
  different certificate. Reconnects also reject a changed Syna server ID or
  identity fingerprint.
- Foreground delivery service: WebSocket events trigger immediate mailbox
  fetches while backgrounded, with REST polling as fallback, a persistent
  connection notification, sender-name alerts with the cached contact avatar,
  and conversation deep links. Message text is never placed in notifications.
- Read receipts (`Seen`), typing indicators, 12-group safety numbers with local
  verification, and signed display-name/avatar updates that refresh contacts'
  local address book and the server prekey bundle.
- Local contact deletion from Contacts or Chat Info. It removes the 1:1 history
  and media from this device and hides the contact, while retaining a private
  hidden profile and ratchet session so shared groups and later messages keep
  working. It is not a block and never changes server-side identity or group
  membership.
- Local **Mute/Unmute** for 1:1 chats and groups, with Off / 1 hour / 8 hours /
  1 week / Always choices. Timed mutes resume notifications automatically, and
  muted conversations still receive and decrypt messages; only background
  notifications are suppressed.
- Local **Archive/Unarchive** for 1:1 chats and groups. Archived conversations
  move to an Archived sheet, keep receiving messages, and can be opened normally.
- **Disappearing messages** per 1:1 chat or group: Off / 1 hour / 1 day / 7 days.
  The encrypted message body carries the lifetime, both sides delete locally,and
  attachment files are removed with the message.
- Local **Block/Unblock** in Chat Info. Direct messages from a blocked contact
  are decrypted to advance the ratchet, then discarded without storage,
  notification, or typing UI. Shared group messages still arrive. The block
  list is encrypted local state; no server-side block list or report endpoint
  exists yet.
- Profile photos: pick, preserve the complete frame, fit it into a 512 px square
  over a dimmed edge-to-edge background, JPEG re-encode without EXIF, server
  upload, signed avatar reference in the identity document, and
  verified SHA-256 downloads. Contact avatars refresh in chats, chat info, and
  group member lists after encrypted profile updates; the client keeps the
  highest signed `profile_version` and ignores rollback, while the server stores
  avatars as visible metadata. Group avatars are owner-managed in Group Info and
  render in group rows, headers, and Chat Info. Chat Info includes **Refresh
  profile** to refetch the signed bundle and avatar on demand. The app-private avatar cache is
  content-addressed, SHA-256 verified, repaired on a timer, and pruned to images
  still referenced by the local profile or contacts.
- Reconnect after a relay restart. The server identity seed is persisted, so the
  server ID and fingerprint stay stable.
- Restart persistence for identity, contacts, message history, and ratchet
  sessions. The whole state file is encrypted with a non-exportable Android
  Keystore key.
- Themes (Coral/Teal/Indigo/Amber), appearances (System/Graphite/Pure Black/Paper
  White), background patterns, chat wallpapers, and whole-interface scaling.
- QR display for the local Syna ID, copy actions, chat info sheet, clear chat,
  and reset-account flow.

## Not implemented yet

- A per-connection RFC 9266 TLS exporter. Auth binds to the pinned certificate
  fingerprint instead; replace this before claiming full transport compliance.
- OS push. WebSocket events and the foreground data-sync service provide
  delivery; there is no vendor push service.
- Group invite links (v1.1) and admin-signed group changes.
- Server-side account deletion.
- Multi-device, recovery, backup, migration, and account deletion.
- Multi-server aggregation (v1.1) and LAN Link (v2).

## Architecture

```text
Compose UI (Kotlin)
    |
    v
SynaRepository + SynaApi (Kotlin)          Encrypted state file (Keystore AES-GCM)
    |                                              ^
    v                                              |
UniFFI-generated Kotlin bindings                    |
    |                                              |
    v                                              |
syna-core (Rust)  ------------------------------->+
```

- `com.syna.core` is generated from `ffi/` with UniFFI. Identity keys, prekeys,
  handshake/session state, signing, decryption, safety numbers, and receipt
  payloads live in Rust objects.
- `SynaApi` pins the SHA-256 of the server certificate DER and verifies the
  server hello signature before persisting a first-use fingerprint.
- `SynaDeliveryService` keeps the relay polled in the background and posts
  notifications that contain only the sender name.
- Blob ciphertext lives on the relay; the file key and nonce prefix travel only
  inside the end-to-end encrypted message body.
- Kotlin keeps the UI, Android lifecycle, REST transport, local persistence, and
  the Syna ID/QR presentation.
- `data/SecureStateStore.kt` encrypts the complete JSON state with AES-256-GCM.
  The 256-bit key is generated in Android Keystore and never leaves it. Backups
  and device transfer are disabled in the manifest.
- Attachment plaintext is stored only in the app-private `files/attachments`
  directory, after blob ciphertext is downloaded and verified. File previews use
  a scoped `FileProvider`; attachment files are removed on reset or chat clear.
- Ratchet snapshots are secret material; they are only written inside the
  encrypted state file. Session snapshots are serialized by `syna-core`.
- Outgoing messages are committed locally before the network call. A failed send
  is shown as `Not sent · Tap to retry`; successful relay queueing shows `Sent`.
  `Seen` is shown only after a decrypted delivery receipt from the peer.
- The server hands a one-time prekey to at most one bundle fetch. Later fetches
  receive a valid SPK-only bundle, so first messages still work after an OPK has
  already been claimed.

## Build

Prerequisites:

- JDK 17
- Android 9 (API 28) or newer on the device
- Android SDK with platform 36 and NDK `27.0.12077973` (or set
  `SYNA_NDK_PATH` to another installed NDK)
- Rust with the `aarch64-linux-android` and `x86_64-linux-android` targets

```sh
rustup target add aarch64-linux-android x86_64-linux-android

export ANDROID_HOME=/path/to/android-sdk
./android/scripts/build-rust.sh

cd android
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

The APK is at `android/app/build/outputs/apk/debug/app-debug.apk`. The Rust build
script copies `libsyna_ffi.so` into `app/src/main/jniLibs/` for arm64 devices and
x86_64 emulators.

Install and launch:

```sh
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.syna.app/.MainActivity
```

The repository does not commit generated native libraries. Run
`android/scripts/build-rust.sh` after cloning or whenever Rust changes.

### Regenerating UniFFI bindings

Any change to `ffi/src/lib.rs` requires regenerated bindings and rebuilt native
libraries:

```sh
./android/scripts/generate-bindings.sh
./android/scripts/build-rust.sh
```

`android/app/src/main/java/com/syna/core/SynaFfi.kt` is checked in so a normal
Gradle build does not need the binding generator.

## Run against the development relay

From the repository root:

```sh
SYNA_DB=./syna.db SYNA_TLS=1 SYNA_BIND=0.0.0.0:8443 cargo run -p syna-server
```

The server prints its ID, TLS certificate fingerprint, a setup code (first run
only), and an invite code. Use `https://10.0.2.2:8443` from an Android emulator,
or the host's LAN address from a physical device. Compare the TLS fingerprint
with the Android server details after connecting.

For a trusted local network only, omit `SYNA_TLS=1` and use `http://...`; the
app displays a plaintext transport warning.

Do not use this build for sensitive communication. See
[../SECURITY.md](../SECURITY.md) and [../docs/m1-status.md](../docs/m1-status.md).

## Layout

| Path | Purpose |
| --- | --- |
| `app/src/main/java/com/syna/app/data/` | Encrypted store, REST client, repository, models |
| `app/src/main/java/com/syna/app/ui/` | Compose theme, onboarding, shell, chat, sheets |
| `app/src/main/java/com/syna/core/` | Generated UniFFI Kotlin bindings |
| `app/src/main/jniLibs/` | Generated Android `.so` files (not committed) |
| `app/src/test/` | JVM unit tests for encoding, URL handling, state helpers, formatting |
| `third_party/manrope/` | Bundled Manrope font and its SIL OFL 1.1 license |
| `scripts/build-rust.sh` | Cross-compiles `syna-ffi` and copies the libraries |
| `scripts/generate-bindings.sh` | Rebuilds the host library and regenerates Kotlin |

## Test status

`./gradlew :app:testDebugUnitTest` covers encoding, URL normalization, state
helpers, and timestamp rules. Protocol, crypto, FFI, and server behavior are
covered by the Rust workspace tests (`cargo test --workspace`).
