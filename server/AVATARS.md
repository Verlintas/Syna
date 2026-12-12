# User avatar API (M1)

Avatars are **server-visible metadata, not end-to-end encrypted**. The relay
receives the image bytes, stores them under a random identifier, and serves the
exact bytes back to authenticated members. The signed identity document binds
the avatar ID and the SHA-256 of the image; clients must verify the hash before
displaying a downloaded image. Prekey-bundle updates also reject a lower
`profile_version` with `409 profile_rollback`, so a stale signed profile cannot
replace a newer one through the bundle endpoint.

The current v1 implementation supports one avatar per identity, one owner-managed
avatar per group, and one owner-managed server avatar referenced by the signed
server profile.

## Endpoints

All endpoints require `Authorization: Bearer <token>`.

```
POST   /v1/avatars                        upload or replace the caller's avatar
GET    /v1/avatars/{syna_id}/{avatar_id}  fetch the exact referenced avatar
DELETE /v1/avatars                        remove the caller's avatar
```

`POST /v1/avatars` takes the raw image body with `Content-Type: image/jpeg`,
`image/png`, or `image/webp`. The MIME type is sniffed from the file signature;
the declared header is not trusted. The body must be between 1 byte and 2 MiB.
The response is:

```json
{
  "avatar_id": "32 lowercase hex characters",
  "avatar_hash": "64 lowercase hex characters",
  "mime": "image/jpeg"
}
```

`GET` returns the image with its stored `Content-Type`, `X-Content-Type-Options:
nosniff`, and no public caching.
The handler checks that `avatar_id` is the identity's current avatar; a replaced
or removed avatar returns `404 not_found`. Clients should compare the downloaded
bytes with the `avatar_hash` from the verified identity document. The fetch path
is authenticated and limited to the owner, an identity that shares a live group,
or an identity with a retained envelope exchange on this relay. Every other
caller gets `404`, the same response as an unknown avatar, so the endpoint does
not confirm that a Syna ID exists or has a picture. A brand-new contact has no
relay-visible relation until the first message or shared group, so the client
shows the generated glyph until then.

Uploads are sanitized before hashing and storing. JPEG APP1 (EXIF/XMP),
APP3–APP15, and COM segments, PNG `eXIf`/`tEXt`/`zTXt`/`iTXt`/`tIME` chunks, and
WebP `EXIF`/`XMP` chunks are removed; JPEG APP0 (JFIF) and APP2 (ICC), and all
image/pixel data, are copied verbatim. There is no re-encode. A file without
removable metadata is stored byte-for-byte, so a client that already strips
locally sees the same `avatar_hash` it computed.

`DELETE` returns `204 No Content` and is idempotent. Replacement deletes the
previous file.

## Group avatars

Group avatars are scoped to a group and its owner. They use the same 2 MiB
JPEG/PNG/WebP limits and file format as user avatars:

```
POST /v1/groups/{group_id}/avatars
GET  /v1/groups/{group_id}/avatars/{avatar_id}
```

The upload endpoint requires the caller to be the group owner or an admin.
Fetch requires the caller to be a current member and returns `404` to
non-members and to members of another group. There is no DELETE endpoint: the
owner clears the avatar with a signed `update-avatar` group state, and the server
removes the previous file after committing that state. Group files live under
`SYNA_AVATARS/groups/` so identity and group namespaces cannot collide. The
signed membership state carries the avatar ID and SHA-256; clients verify the
hash before display. The same container sanitizer runs on group uploads.

## Server profile and avatar

The server publishes a signed `ServerProfile` containing its name, optional
avatar reference, and monotonic profile version. The profile is signed by the
server's persistent Ed25519 identity key.

```
GET  /v1/server/profile
PUT  /v1/server/profile        owner bearer token
POST /v1/server/avatar         owner bearer token, raw image
GET  /v1/server/avatar/{id}    public, current committed avatar only
```

`PUT /v1/server/profile` accepts `{"name": "...", "avatar_id": "...", "avatar_hash": "..."}`
and increments `profile_version` by one. An uploaded avatar becomes current only
when the signed profile references it; replacement/clear removes the previous
server avatar after commit. Server avatar files live under
`SYNA_AVATARS/server/`. The server name is 1–10 Unicode scalars and is visible
metadata, not E2EE. Server avatar uploads use the same container sanitizer;
fetch remains public because the server avatar is branding.

## Storage

`SYNA_AVATARS` selects the avatar directory (default `./avatars`; the desktop
GUI passes its configured directory). Files are opaque blobs named by the
avatar ID and written through a temporary file plus rename; stale `.tmp` files
are removed at startup. Uploading a new avatar deletes the previous file after
the database row is replaced.

The server strips container metadata as described above but does not transcode
or re-encode images. The Android client keeps the complete frame, fits it into a
512 px square over a dimmed edge-to-edge copy, re-encodes as JPEG, and strips
EXIF before upload. Server-side stripping is a second layer for other clients,
not a claim that every byte of pixel-adjacent metadata is analysed. Stored
avatars are untrusted content to every client; render them only after the signed
hash verifies.
