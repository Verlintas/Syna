# Encrypted attachment blobs (v1 server)

The relay stores opaque client-side ciphertext for attachments. It never sees
plaintext or encryption keys. Blob files live in `SYNA_BLOBS` (default
`./blobs`) as `<blob_id>`; partially uploaded chunks live in
`<blob_id>.part/`; metadata lives in SQLite.

## Configuration

| Variable | Default | Meaning |
| --- | --- | --- |
| `SYNA_BLOBS` | `./blobs` | Directory for blob ciphertext files. Created at startup. |

Per blob: 1 byte to 100 MiB. Legacy single-PUT reservations and uploads are
limited to 16 MiB; larger attachments must use the resumable chunk path. Per
owner: 1 GiB counting reserved and committed blobs. Reservations expire after 7
days. v1 uses 256 KiB plaintext chunks (up to 262160 ciphertext bytes each
including the 16-byte AEAD tag) and at most 400 chunks.

Blob reservation and upload requests share a per-identity token bucket: a burst
of 512 tokens, refilling at 600 tokens per minute. A reservation, legacy PUT, or
complete costs one token; a chunk PUT costs one quarter token, so one maximum
400-chunk upload costs 100 tokens. An identity may also have at most two
chunk/legacy upload or assembly operations writing at once, and the relay
performs at most eight across all identities. Exceeding a rate or concurrency
limit returns `429 rate_limited` or `429 busy`. Status checks and downloads are
not part of the upload limit. The limits keep one member from occupying all
bounded upload slots with a flood of large bodies.

## Reservation: `POST /v1/blobs/reserve`

Bearer authentication.

A legacy single-PUT client sends only the size:

```json
{ "ciphertext_size": 1048576 }
```

A resumable client also sends the plaintext chunk size and count:

```json
{
  "ciphertext_size": 1048720,
  "chunk_size": 262144,
  "chunk_count": 4
}
```

Both forms may include the optional whole-ciphertext digest:

```json
{
  "ciphertext_size": 1048720,
  "chunk_size": 262144,
  "chunk_count": 4,
  "ciphertext_hash": "<64 lowercase hex SHA-256>"
}
```

`ciphertext_hash` is the SHA-256 of the exact concatenated ciphertext. It is
optional for compatibility; when supplied it is persisted and verified when the
blob is committed. A client that only learns the digest after streaming may
instead send it on `complete` (below).

`chunk_size` must be exactly `262144`. `chunk_count` must be `1..=400` and
consistent with `ciphertext_size`: for `n` chunks the ciphertext is between
`(n-1)*(chunk_size+16)+17` and `n*(chunk_size+16)` bytes. `chunk_size` and
`chunk_count` must be supplied together. A reservation without chunk metadata
(legacy single PUT) is limited to 16 MiB. The server stores both chunk fields,
the optional whole hash, the reservation time, the seven-day expiry, and a
`completed` flag; single-PUT rows leave the chunk fields `NULL` and remain
supported only below the legacy cap.

Response:

```json
{
  "blob_id": "<32 lowercase hex>",
  "upload_token": "<32 random bytes, base64url without padding>",
  "expires_at": 1760000000000
}
```

Only a SHA-256 hash of the upload token is stored. The token is scoped to this
blob and expires with the reservation. After completion it still authorizes
idempotent status/complete calls but cannot write chunks or cancel the blob.

Errors: `invalid_ciphertext_size` (400), `invalid_chunk_metadata` (400),
`invalid_chunk_size` (400), `invalid_chunk_count` (400),
`invalid_ciphertext_hash` (400), `blob_too_large` (413),
`chunked_upload_required` (413, legacy reservation over 16 MiB),
`quota_exceeded` (413), `rate_limited` (429).

## Upload-token authentication

Legacy uploads, chunk uploads, status, complete, and cancel accept the token in
either form (or both, if they match):

```http
Authorization: Blob <upload_token>
```

```http
X-Syna-Upload-Token: <upload_token>
```

If both the `Blob` authorization header and `X-Syna-Upload-Token` are present
and disagree, the request fails with `403 invalid_upload_token`. Status,
complete, and cancel additionally accept the owner's bearer token
(`Authorization: Bearer <token>`). The upload token never authorizes download
or grants.

## Chunk upload: `PUT /v1/blobs/{blob_id}/chunks/{i}`

Upload-token authentication. Body is raw ciphertext.

```http
PUT /v1/blobs/{blob_id}/chunks/0
Authorization: Blob <upload_token>
X-Syna-Upload-Token: <upload_token>
X-Syna-Chunk-SHA256: <64 lowercase hex>
Content-Type: application/octet-stream

<ciphertext bytes>
```

`X-Syna-Chunk-SHA256` is required and must be the lowercase hex SHA-256 of the
exact request body.

Every chunk except the last is exactly `chunk_size + 16` ciphertext bytes
(`262160` for v1). The last chunk is
`ciphertext_size - (chunk_count-1)*(chunk_size+16)` bytes. A body of any other
length is `400 chunk_size_mismatch`; more than 262160 bytes is rejected by the
route body limit with `413` before buffering.

Behavior:

- A repeated index with the same length and SHA-256 is idempotent and returns
  `204 No Content`. Before answering, the server re-reads the stored file and
  compares its SHA-256. A missing or mutated same-size file is overwritten with
  the hash-verified request body, so a retry repairs local corruption.
- The same index with different metadata is `409 chunk_conflict`; a corrupted
  file is not allowed to change the accepted digest.
- An index at or above `chunk_count` is `400 invalid_chunk_index`.
- Chunk uploads for a reservation created without chunk metadata are
  `409 chunked_upload_not_reserved`.
- After the blob is complete, chunk uploads are `409 blob_already_committed`.

Errors: `invalid_blob_id` (400), `invalid_chunk_index` (400),
`invalid_request` (400, missing hash header), `invalid_chunk_sha256` (400,
malformed or non-lowercase hash), `chunk_sha256_mismatch` (400),
`chunk_size_mismatch` (400), `invalid_upload_token` (403), `not_found` (404),
`chunk_conflict` (409), `chunked_upload_not_reserved` (409),
`blob_already_committed` (409), `rate_limited` (429), `busy` (429).

## Upload status: `GET /v1/blobs/{blob_id}/status`

Upload-token authentication or the owner's bearer token. The response supports
resume without downloading chunks:

```json
{
  "ciphertext_size": 1048720,
  "chunk_size": 262144,
  "chunk_count": 4,
  "received_chunks": [0, 2],
  "complete": false,
  "state": "reserved",
  "expires_at": 1760000000000
}
```

`received_chunks` is sorted ascending. It remains populated after completion
(until the blob expires); `complete` and `state == "committed"` are the
authoritative completion signals. For a legacy single-PUT reservation,
`chunk_size` and `chunk_count` are `0`. Expired or unknown blobs return `404`;
a valid token for another blob, or a bearer caller who does not own the blob,
returns `403`.

## Complete: `POST /v1/blobs/{blob_id}/complete`

Upload-token authentication or the owner's bearer token. The request body is
empty. An optional header supplies the whole-ciphertext digest when the
reservation did not:

```http
X-Syna-Ciphertext-SHA256: <64 lowercase hex>
```

If both the reservation and the header supply a digest they must match,
otherwise the request is `409 ciphertext_hash_mismatch`. If neither supplies
one, integrity is still checked per chunk.

The server verifies that every index `0..chunk_count` is present and has the
expected size, then streams the chunks into a temporary file while re-hashing
each chunk file. Every digest must equal the SHA-256 recorded in
`blob_chunks.chunk_sha256`; a missing or same-size mutated file is removed
together with its row and the response is `409 chunk_data_mismatch` or
`409 missing_chunks`. Nothing is committed on failure. When a whole digest is
known it is computed over the assembled bytes and compared before the atomic
rename. A reservation-level whole-hash mismatch also clears all chunk state so
the upload can be retried from scratch; a digest supplied only on `complete`
leaves the verified chunks in place for a retry with the corrected header. The
temporary file is fsynced, renamed atomically to `<blob_id>`, and the blob is
marked committed and complete in SQLite; the digest is persisted. The full blob
is never held in memory.

Success is `204 No Content`. Completion is idempotent: repeating it after a
successful commit also returns `204` without reading chunk files. If chunks are
missing the response is `409 missing_chunks` (the message lists up to 16
indexes). A legacy single-PUT row is already complete, so `complete` is an
idempotent no-op for it. A blob whose reservation declared no chunk metadata
but has no stored chunks cannot be completed this way: `409
chunked_upload_not_reserved`.

Errors: `invalid_blob_id` (400), `invalid_ciphertext_hash` (400),
`invalid_upload_token` (403), `forbidden` (403), `not_found` (404),
`missing_chunks` (409), `chunk_data_mismatch` (409),
`ciphertext_hash_mismatch` (409), `size_mismatch` (409),
`chunked_upload_not_reserved` (409), `rate_limited` (429), `busy` (429).

## Legacy single upload: `PUT /v1/blobs/{blob_id}`

Upload-token authentication. Body is the exact ciphertext,
`ciphertext_size` bytes, and the reservation must not exceed the 16 MiB legacy
cap. The server streams the request body into a temporary file one frame at a
time, stops as soon as the body exceeds the reservation, optionally verifies a
whole-ciphertext digest, fsyncs, renames atomically to `<blob_id>`, and marks
the blob committed and complete in one step. The full body is never buffered in
memory, and a failed or oversized stream deletes the temporary file. A body
larger than 16 MiB is `413 chunked_upload_required`; large attachments must use
chunked upload.

A whole-ciphertext digest can be supplied at reservation or with
`X-Syna-Ciphertext-SHA256` on this request; a mismatch is
`409 ciphertext_hash_mismatch` and nothing is committed.

This path stays compatible with legacy clients. A reservation that also
declared chunk metadata may still use it while no chunk has been stored; once
any chunk exists the legacy PUT is rejected with
`409 chunked_upload_in_progress`. A legacy PUT after completion is
`409 blob_already_committed`.

Errors: `invalid_blob_id` (400), `invalid_ciphertext_hash` (400),
`invalid_body` (400, unreadable request stream), `invalid_content_length`
(400), `invalid_upload_token` (403), `size_mismatch` (400),
`chunked_upload_required` (413), `blob_already_committed` (409),
`chunked_upload_in_progress` (409), `ciphertext_hash_mismatch` (409),
`blob_not_reserved` (409), `not_found` (404), `rate_limited` (429), `busy`
(429).

## Cancel: `DELETE /v1/blobs/{blob_id}`

Upload-token authentication in either accepted form, or the owner's bearer
token. This aborts an unfinished upload and releases its quota immediately
instead of waiting for the seven-day expiry.

```http
DELETE /v1/blobs/0123456789abcdef0123456789abcdef
Authorization: Blob <upload_token>
X-Syna-Upload-Token: <upload_token>
```

Policy:

- An upload token may cancel only a reservation that has not completed. After
  `complete` (or a legacy single-PUT upload) it receives `409
  blob_already_committed`.
- The owner's bearer token may also delete a committed blob, but only while the
  blob has no recipient grants. A blob with any grant is never deleted by this
  endpoint and returns `409 blob_granted`.
- A token belonging to another blob, or a bearer caller who is not the owner,
  is `403` exactly as on status/download. A malformed token is `401`/`403`.
- An absent blob returns `204 No Content` after syntactically valid
  authentication, so cancel is idempotent after expiry or a first successful
  cancel. Repeating the request never creates or retains state.

A successful cancel atomically deletes the `blobs` row together with its
`blob_chunks` and (ungranted) grant rows; because the reservation row is the
quota charge, the owner can immediately reserve the same number of bytes again.
After the transaction commits, the server best-effort removes the final
`<blob_id>` file, the entire `<blob_id>.part/` chunk directory, and any legacy
stream temporary files named `.<blob_id>.*.tmp`. All paths are rebuilt from the
validated 16-byte ID; the temporary scan only considers direct children of the
blob directory.

Success: `204 No Content`. Errors: `invalid_blob_id` (400),
`invalid_upload_token` (403), `forbidden` (403, non-owner bearer),
`blob_already_committed` (409), `blob_granted` (409). Cancel is not part of the
upload rate bucket; cleanup must remain available after a rate-limited upload.

## Grants: `POST /v1/blobs/{blob_id}/grants`

Bearer authentication; caller must own the blob, and the blob must be
committed.

```json
{ "recipients": ["<32 lowercase hex Syna ID>"] }
```

At most 256 unique recipients. The owner is ignored because owner access is
always allowed. Every recipient must have a registered mailbox. Success is
`204 No Content`.

Errors: `invalid_blob_id` (400), `too_many_recipients` (400),
`duplicate_recipient` (400), `forbidden` (403), `blob_not_committed` (409),
`unknown_recipient` (404), `not_found` (404).

## Download: `GET /v1/blobs/{blob_id}`

Bearer authentication. Allowed for the owner or a granted recipient. Missing,
reserved, or expired blobs return `404`; an authenticated caller without access
receives `403`. Grant and authorization behavior is unchanged by chunked
uploads.

The body is streamed from the committed file, never buffered whole. Responses
carry `Content-Type: application/octet-stream` and
`Accept-Ranges: bytes`.

- No `Range`: `200 OK` with the full ciphertext and `Content-Length`.
- `Range: bytes=N-`: `206 Partial Content` from offset `N` to the end.
- `Range: bytes=N-M`: `206` for the inclusive single range `N..=M`.
- `Range: bytes=-N`: `206` for the final `N` bytes.
- Any unsatisfiable range (`N` at or past the size, `N > M`, or an empty
  blob), suffix zero, malformed syntax, or multiple ranges: `416 Range Not
  Satisfiable` with `Content-Range: bytes */<ciphertext_size>` and JSON
  `{"code":"invalid_range","message":"..."}`.

A successful partial response carries
`Content-Range: bytes <start>-<end>/<ciphertext_size>` and a `Content-Length`
equal to the selected span. Clients resume by appending from the offset in
`Content-Range`; a `200` response means the relay ignored `Range` and the
client must restart from zero.

## Expiry and cleanup

Reservations and committed blobs expire after 7 days. Reserve and download
requests lazily delete expired rows and grants, and best-effort remove the final
file and the whole `<blob_id>.part/` directory, including chunks left by an
interrupted upload. Chunk, status, and complete requests reject an expired
reservation with `404` but do not perform the sweep themselves. An explicit
`DELETE /v1/blobs/{blob_id}` removes a reservation or ungranted committed blob
immediately and makes the quota available at once. Chunk rows are deleted with
their blob, and the foreign key cascades them. No background task is required.
Deleting an identity removes its final blob files and partial chunk directories.

## Storage layout and tradeoffs

- SQLite tables: `blobs`, `blob_chunks`, and `blob_grants`, all `STRICT`.
  `blobs` stores `ciphertext_size`, nullable `chunk_size`/`chunk_count`, the
  optional `ciphertext_sha256` whole-ciphertext digest, the reservation and
  expiry times, `state` (`reserved`/`committed`), and
  `completed`/`completed_at`. Existing single-PUT rows migrate with
  `chunk_size`/`chunk_count`/`ciphertext_sha256` `NULL`; already committed rows
  get `completed = 1`.
- `blob_chunks(blob_id, chunk_index, chunk_sha256, size, received_at,
  PRIMARY KEY(blob_id, chunk_index))` records the digest and length of each
  received chunk. It stores no plaintext. Completion re-reads the file and
  compares this digest. The foreign key cascades on blob deletion.
- Blob IDs are validated as 32 lowercase hex characters; the filesystem path is
  rebuilt from those bytes, never from the raw path segment. Chunk paths append
  a decimal `u32` index, so neither the ID nor the index can traverse
  directories.
- Each chunk is written to a unique temporary file inside `<blob_id>.part/`,
  fsynced, and renamed to `<blob_id>.part/<index>`. Completion assembles and
  fsyncs a temporary file in the same directory, then renames it atomically to
  `<blob_id>` before marking the row committed. A crash can leave orphan chunk
  files or an uncommitted final file; files are only downloadable through
  committed metadata, and the expiry sweep removes both artifact kinds.
- Chunk writes, legacy uploads, completion, and the expiry sweep take a sharded
  per-blob lock, so a duplicate index check cannot race a conflicting write to
  the same blob without serializing unrelated blobs. Upload and assembly disk
  work is additionally bounded per identity and relay-wide, and the legacy PUT
  streams to disk rather than buffering the body. The relay is a single process
  per database.
- Expired rows count toward the owner quota only until the next sweep. An
  explicit cancel deletes the row and quota charge in one transaction before
  removing files, so a crash can leave an untracked ciphertext file but can
  never leave a quota-charging reservation without its metadata.
- Cancel, expiry, and identity deletion all remove the final file, the chunk
  directory, and legacy `.<blob_id>.*.tmp` stream temporaries. Temporary-file
  cleanup only scans direct children of `SYNA_BLOBS` and matches the parsed
  blob ID prefix.
