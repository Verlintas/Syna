# Encrypted attachments (v1)

The relay stores attachments as opaque ciphertext. File keys and metadata travel
only inside the end-to-end encrypted message body. The server learns blob IDs,
sizes, owners, grants, and access timing, but not file names, MIME types, or
plaintext.

## Message body

Ratchet plaintext is canonical CBOR:

```
MessageBody = {
  1: version: 1,
  2: kind: 0 text / 1 image / 2 file / 3 voice / 4 profile,
  3: text: tstr / null,
  4: attachment: AttachmentDescriptor / null,
  5: profile: bstr / null,
  6: expires_in_ms: uint / absent,
}

AttachmentDescriptor = {
  1: blob_id: bstr16,
  2: key: bstr32,
  3: nonce_prefix: bstr4,
  4: plaintext_size: uint,
  5: ciphertext_size: uint,
  6: plaintext_sha256: bstr32,
  7: mime: tstr,
  8: file_name: tstr / null,
  9: duration_ms: uint / null,
}
```

Text messages carry only `text`. Image/file/voice messages carry only an
attachment; voice requires `duration_ms` in 1..300000. Text is limited to 8,000
Unicode scalars and 16,000 UTF-8 bytes. Attachments are limited to 100 MiB
plaintext. Profile updates use `kind = profile` with only key 5 set to a canonical signed `IdentityDoc`;
the receiver verifies the signature, sender ID, and monotonic `profile_version`
before applying the new display name/avatar reference. Profile messages are not
shown as chat rows. Old clients that encrypted raw UTF-8 text remain readable as
a legacy fallback; new clients always emit `MessageBody`.

## Blob encryption

- A random 256-bit file key and random 4-byte nonce prefix are generated per
  attachment.
- Plaintext is split into 256 KiB chunks. Each chunk is sealed with
  AES-256-GCM. Nonce = `nonce_prefix || chunk_index_be64`.
- AAD = `DS("Syna/v0.1/blob-chunk", chunk_index_be64 || plaintext_size_be64)`.
- Ciphertext is the concatenation of `ciphertext || tag` chunks. Its exact size
  is `plaintext_size + ceil(plaintext_size / 262144) * 16`.
- The descriptor includes SHA-256 of the plaintext. Receivers verify it before
  persisting or displaying.
- There is no additional per-file identity signature: the descriptor is
  authenticated by the ratchet AEAD and bound to the sender's session.
- Voice messages use the same blob format with `kind = voice`, MIME `audio/mp4`,
  and `duration_ms` in 1..300000. The Android client records AAC in MP4, caps
  uploads at 10 MiB, and exposes play/pause with a derived waveform.

## Relay API

All JSON is UTF-8. Authentication is the session bearer token except for upload.

| Method | Path | Auth | Purpose |
| --- | --- | --- | --- |
| POST | `/v1/blobs/reserve` | Bearer | Reserve ciphertext space and receive an upload token |
| PUT | `/v1/blobs/{id}` | `Blob <upload_token>` | Upload exact ciphertext bytes |
| PUT | `/v1/blobs/{id}/chunks/{i}` | `Blob <upload_token>` | Upload one resumable ciphertext chunk |
| POST | `/v1/blobs/{id}/complete` | `Blob <upload_token>` or owner bearer | Verify chunks and commit the ciphertext |
| GET | `/v1/blobs/{id}/status` | `Blob <upload_token>` or owner bearer | Resume state and received chunk list |
| DELETE | `/v1/blobs/{id}` | `Blob <upload_token>` or owner bearer | Cancel an unfinished reservation / ungranted blob |
| POST | `/v1/blobs/{id}/grants` | Bearer owner | Grant recipient mailboxes |
| GET | `/v1/blobs/{id}` | Bearer owner/recipient | Download ciphertext bytes |

Reservation body: `{"ciphertext_size": <u64>}`. Response:
`{"blob_id": "<hex32>", "upload_token": "<base64url>", "expires_at": <ms>}`.
Limits: 1 byte..100 MiB per blob, 1 GiB per owner counting reserved and
committed blobs. TTL is 7 days. Upload tokens are stored only as SHA-256 hashes.
Grants are per recipient and expire with the blob. Upload bodies stream to disk
(one chunk at a time or through a temporary legacy file), never whole in memory.
`DELETE /v1/blobs/{id}` with the scoped upload token cancels an uncompleted
reservation, removes its chunk rows and files, and releases the owner quota
immediately. An upload token cannot cancel after completion, and a blob with
recipient grants is never deleted; the owner bearer token may delete only an
ungranted committed blob. Repeated or already-expired cancels are `204`.

The Android client caps picked files at 25 MiB to bound memory use, encrypts
before upload, grants the peer, and stores local copies as AES-256-GCM
`attachments/<blobId>.enc` files under a non-exportable Keystore key. New copies
use a version-2 chunked format (one Keystore IV per 256 KiB chunk, plaintext size
in the authenticated header); version-1 files remain readable through the
legacy whole-file path. The UI decrypts into `cache/syna-open/` only
while a preview or external viewer needs a plaintext file; that cache is pruned
after one hour and on wipe. File previews use a scoped `FileProvider`. Chat clear
and account reset remove local attachment files; the relay copy expires by TTL.

## Client streaming and resume

The Rust core exposes the existing chunk format to both platforms without
changing the wire bytes:

- `encrypt_chunk` / `decrypt_chunk` seal and open exactly one 256 KiB block;
  callers must pass the precise chunk length implied by the chunk index and
  plaintext size.
- `BlobEncryptor` / `BlobDecryptor` stream a whole file with at most one
  plaintext chunk buffered. The encryptor hashes plaintext incrementally and
  returns the key, nonce prefix, plaintext SHA-256, and final short chunk.
- UniFFI exposes `BlobEncryptSession.feed` / `finish`,
  `BlobDecryptSession.decrypt` / `finish`, and stateless
  `encryptBlobChunk` / `decryptBlobChunk` helpers. Length mismatches, wrong
  indices, and authentication failures are hard errors; keys and plaintext
  buffers are zeroized inside Rust.

Android upload writes the ciphertext to
`files/attachments/.upload-<upload_id>.ct` and the local at-rest copy in the
same pass, so memory stays around one 256 KiB chunk rather than the file size.
It reserves the blob with the computed ciphertext size and chunk count, then
uploads `PUT /v1/blobs/{id}/chunks/{i}` bodies with
`X-Syna-Chunk-SHA256` (lowercase hex), followed by
`POST /v1/blobs/{id}/complete`. `state.pendingAttachmentUploads` records the
blob id, upload token, next chunk, plaintext hash/size, key material, whether
the relay confirmed completion, and staging path per server. A chunk succeeds
before `nextChunk` is persisted, so a
crash only repeats an idempotent chunk; a retry with the same picked source and
conversation resumes from that chunk. When the relay does not expose the chunk
route (`404`/`405` on the first chunk), the client falls back to the legacy
single `PUT` body streamed from the staging file, so older relays keep working.

Android download streams the ciphertext into
`cache/syna-download/<blobId>.ct`, requesting `Range: bytes=<length>-`. A `206`
appends; a relay that ignores ranges answers `200` and the partial file is
truncated and restarted. Once the ciphertext size is verified, the client
decrypts one chunk at a time directly into a new local AES-GCM file, verifies
the descriptor SHA-256 and plaintext size, and only then atomically renames it.
A failed transfer leaves the encrypted partial for the next `Range` resume;
integrity failures delete it. No plaintext is written outside the existing
`cache/syna-open` materialization path, and the download partial is pruned after
24 hours independently of the plaintext open-cache wipe.

A pending upload that is explicitly discarded, fails permanently (expired or
invalid reservation/upload token), or is pruned after the seven-day TTL is
cancelled with `DELETE /v1/blobs/{id}` before its local state is removed. The
cancel is best-effort and bounded: `404`/`405`/`409` and network errors are
ignored, and the local encrypted copy, `.upload-<upload_id>.ct` staging file, and
`state.pendingAttachmentUploads` row are always deleted in a `finally`. A
confirmed commit is never cancelled; legacy single-PUT reservations are only
cancelled after `/status` confirms the reservation is still `reserved`, because
that one request may already have committed before its response was lost.

The checked-in relay implements chunk upload (`PUT /chunks/{i}`), upload
status, complete, cancellation, and Range GET, so the chunk/resume path is the
primary path; the Android client automatically falls back to the legacy single
PUT when a relay returns 404/405 for a chunk request. The relay accepts both
`Authorization: Blob <token>` and `X-Syna-Upload-Token`, optional chunk metadata
in reserve, and no body for complete or cancel.

