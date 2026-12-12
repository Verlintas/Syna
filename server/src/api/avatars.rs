//! Server-visible avatar upload and fetch.
//!
//! Avatars are not end-to-end encrypted metadata. The server stores one image
//! per identity, keyed by a random avatar ID. Uploads are sanitized in place
//! (container metadata is removed before hashing and storing; see
//! [`strip_image_metadata`]); clients verify the hash carried in the signed
//! identity document. Identity avatars are only served to the owner, a shared
//! group member, or an identity with a retained envelope on either side.

use super::{ApiError, AppState, authenticate_bearer, now_ms, parse_group_id, parse_syna_id};
use crate::redact::log_id;
use crate::store;
use axum::Json;
use axum::body::Bytes;
use axum::extract::{Path, State};
use axum::http::{HeaderMap, StatusCode, header::CONTENT_TYPE};
use axum::response::{IntoResponse, Response};
use serde::Serialize;
use std::path::{Path as FilePath, PathBuf};
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};
use syna_core::crypto;
use tokio::io::AsyncWriteExt;

pub(super) const MAX_AVATAR_BYTES: usize = 2 * 1024 * 1024;

#[derive(Serialize)]
pub(super) struct AvatarResponse {
    avatar_id: String,
    avatar_hash: String,
    mime: String,
}

pub(super) async fn upload_avatar(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    body: Bytes,
) -> Result<Json<AvatarResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    state.check_send_rate(caller, now_ms())?;
    if body.is_empty() || body.len() > MAX_AVATAR_BYTES {
        return Err(ApiError::new(
            StatusCode::PAYLOAD_TOO_LARGE,
            "avatar_too_large",
            "avatar must be between 1 byte and 2 MiB",
        ));
    }
    let mime = sniff_image_mime(&body).ok_or_else(|| {
        ApiError::bad_request("invalid_avatar", "avatar must be JPEG, PNG, or WebP")
    })?;
    let image = strip_image_metadata(mime, &body);
    let body = image.bytes;
    state.ensure_disk_space()?;
    {
        let db = state.db()?;
        state.check_identity_storage(&db, caller, body.len() as u64)?;
    }
    let avatar_id =
        crypto::random_bytes::<16>().map_err(|_| ApiError::internal("random source failed"))?;
    let avatar_id = super::hex_encode(&avatar_id);
    let hash = crypto::sha256(&body);
    write_avatar_file(&state.avatar_dir, &avatar_id, &body).await?;
    let pruned = {
        let db = state.db()?;
        store::insert_avatar_upload(
            &db,
            caller,
            &avatar_id,
            &hash,
            mime,
            body.len() as u64,
            now_ms(),
        )
        .map_err(ApiError::from_store)?
    };
    remove_avatar_files(&state.avatar_dir, &pruned).await;
    tracing::debug!(
        avatar = %log_id(&avatar_id),
        bytes = body.len(),
        metadata_stripped = image.stripped,
        "stored avatar upload"
    );
    Ok(Json(AvatarResponse {
        avatar_id,
        avatar_hash: super::hex_encode(&hash),
        mime: mime.to_owned(),
    }))
}

pub(super) async fn fetch_avatar(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path((syna_id, avatar_id)): Path<(String, String)>,
) -> Result<Response, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let owner = parse_syna_id(&syna_id)?;
    let avatar = {
        let db = state.db()?;
        // Identity avatars are visible only to the owner, a current group
        // co-member, or an identity with a retained envelope exchange
        // (either direction) on this relay. A non-member gets the same 404 as
        // an unknown avatar so the endpoint is not an existence oracle.
        if !store::identity_avatar_visible(&db, caller, owner).map_err(ApiError::from_store)? {
            return Err(ApiError::new(
                StatusCode::NOT_FOUND,
                "not_found",
                "no avatar",
            ));
        }
        store::avatar_for(&db, owner)
            .map_err(ApiError::from_store)?
            .ok_or_else(|| ApiError::new(StatusCode::NOT_FOUND, "not_found", "no avatar"))?
    };
    if avatar.avatar_id != avatar_id {
        return Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "not_found",
            "no avatar",
        ));
    }
    let path = avatar_path(&state.avatar_dir, &avatar.avatar_id)?;
    let bytes = tokio::fs::read(path)
        .await
        .map_err(|_| ApiError::internal("avatar data is unavailable"))?;
    if crypto::sha256(&bytes) != avatar.hash.as_slice() {
        return Err(ApiError::internal("stored avatar hash does not match"));
    }
    let mut response = ([(CONTENT_TYPE, avatar.mime)], bytes).into_response();
    response.headers_mut().insert(
        "x-content-type-options",
        axum::http::HeaderValue::from_static("nosniff"),
    );
    Ok(response)
}

pub(super) async fn delete_avatar(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
) -> Result<StatusCode, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    state.check_send_rate(caller, now_ms())?;
    let avatars = {
        let db = state.db()?;
        store::remove_avatar(&db, caller).map_err(ApiError::from_store)?
    };
    remove_avatar_files(&state.avatar_dir, &avatars).await;
    Ok(StatusCode::NO_CONTENT)
}

pub(super) async fn upload_group_avatar(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(group_id): Path<String>,
    body: Bytes,
) -> Result<Json<AvatarResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    state.check_send_rate(caller, now_ms())?;
    let group_id = parse_group_id(&group_id)?;
    {
        let db = state.db()?;
        let role = store::group_member_role(&db, group_id, caller)
            .map_err(ApiError::from_store)?
            .ok_or_else(|| ApiError::new(StatusCode::NOT_FOUND, "not_found", "group not found"))?;
        if !role.can_manage() {
            return Err(ApiError::forbidden(
                "only the group owner or an admin can upload a group avatar",
            ));
        }
    }
    if body.is_empty() || body.len() > MAX_AVATAR_BYTES {
        return Err(ApiError::new(
            StatusCode::PAYLOAD_TOO_LARGE,
            "avatar_too_large",
            "avatar must be between 1 byte and 2 MiB",
        ));
    }
    let mime = sniff_image_mime(&body).ok_or_else(|| {
        ApiError::bad_request("invalid_avatar", "avatar must be JPEG, PNG, or WebP")
    })?;
    let image = strip_image_metadata(mime, &body);
    let body = image.bytes;
    state.ensure_disk_space()?;
    {
        let db = state.db()?;
        state.check_identity_storage(&db, caller, body.len() as u64)?;
    }
    let avatar_id =
        crypto::random_bytes::<16>().map_err(|_| ApiError::internal("random source failed"))?;
    let avatar_id = super::hex_encode(&avatar_id);
    let hash = crypto::sha256(&body);
    write_avatar_file(&group_avatar_dir(&state), &avatar_id, &body).await?;
    let pruned = {
        let mut db = state.db()?;
        store::insert_group_avatar(
            &mut db,
            &avatar_id,
            group_id,
            caller,
            &hash,
            mime,
            body.len() as u64,
            now_ms(),
        )
        .map_err(ApiError::from_store)?
    };
    remove_avatar_files(&group_avatar_dir(&state), &pruned).await;
    tracing::debug!(
        avatar = %log_id(&avatar_id),
        bytes = body.len(),
        metadata_stripped = image.stripped,
        group = %log_id(&group_id.to_hex()),
        "stored group avatar"
    );
    Ok(Json(AvatarResponse {
        avatar_id,
        avatar_hash: super::hex_encode(&hash),
        mime: mime.to_owned(),
    }))
}

pub(super) async fn fetch_group_avatar(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path((group_id, avatar_id)): Path<(String, String)>,
) -> Result<Response, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let group_id = parse_group_id(&group_id)?;
    let stored = {
        let db = state.db()?;
        if store::group_member_role(&db, group_id, caller)
            .map_err(ApiError::from_store)?
            .is_none()
        {
            return Err(ApiError::new(
                StatusCode::NOT_FOUND,
                "not_found",
                "group not found",
            ));
        }
        store::group_avatar_for(&db, group_id, &avatar_id)
            .map_err(ApiError::from_store)?
            .ok_or_else(|| ApiError::new(StatusCode::NOT_FOUND, "not_found", "no avatar"))?
    };
    let path = avatar_path(&group_avatar_dir(&state), &stored.avatar_id)?;
    let bytes = tokio::fs::read(path)
        .await
        .map_err(|_| ApiError::internal("avatar data is unavailable"))?;
    if crypto::sha256(&bytes) != stored.hash.as_slice() {
        return Err(ApiError::internal("stored avatar hash does not match"));
    }
    let mut response = ([(CONTENT_TYPE, stored.mime)], bytes).into_response();
    response.headers_mut().insert(
        "x-content-type-options",
        axum::http::HeaderValue::from_static("nosniff"),
    );
    Ok(response)
}

fn group_avatar_dir(state: &AppState) -> PathBuf {
    state.avatar_dir.join("groups")
}

pub(super) async fn write_avatar_file(
    directory: &FilePath,
    avatar_id: &str,
    bytes: &[u8],
) -> Result<(), ApiError> {
    tokio::fs::create_dir_all(directory)
        .await
        .map_err(|_| ApiError::internal("avatar directory is unavailable"))?;
    restrict_directory(directory);
    let path = avatar_path(directory, avatar_id)?;
    let temporary = directory.join(format!("{avatar_id}.tmp"));
    let mut file = tokio::fs::File::create(&temporary)
        .await
        .map_err(|_| ApiError::internal("avatar storage is unavailable"))?;
    restrict_file(&temporary);
    file.write_all(bytes)
        .await
        .map_err(|_| ApiError::internal("avatar write failed"))?;
    file.flush()
        .await
        .map_err(|_| ApiError::internal("avatar flush failed"))?;
    file.sync_all()
        .await
        .map_err(|_| ApiError::internal("avatar sync failed"))?;
    drop(file);
    tokio::fs::rename(&temporary, &path)
        .await
        .map_err(|_| ApiError::internal("avatar commit failed"))?;
    restrict_file(&path);
    Ok(())
}

fn restrict_directory(directory: &FilePath) {
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(directory, std::fs::Permissions::from_mode(0o700));
    }
    #[cfg(not(unix))]
    {
        let _ = directory;
    }
}

fn restrict_file(path: &FilePath) {
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o600));
    }
    #[cfg(not(unix))]
    {
        let _ = path;
    }
}

pub(super) fn avatar_path(directory: &FilePath, avatar_id: &str) -> Result<PathBuf, ApiError> {
    if avatar_id.len() != 32 || !avatar_id.bytes().all(|byte| byte.is_ascii_hexdigit()) {
        return Err(ApiError::internal("invalid avatar identifier"));
    }
    Ok(directory.join(avatar_id))
}

pub(super) async fn remove_avatar_files(directory: &FilePath, avatar_ids: &[String]) {
    for avatar_id in avatar_ids {
        if let Ok(path) = avatar_path(directory, avatar_id) {
            let _ = tokio::fs::remove_file(path).await;
        }
    }
}

/// Removes bounded, old avatar files with no row in their scope table.
///
/// User, group, and server avatars live in separate directories and tables.
/// Only direct 32-hex children and `*.tmp` leftovers are considered, symlinks
/// are skipped, and the safety age prevents a live upload (which writes the
/// file before inserting its row) from being collected.
pub(super) async fn sweep_orphan_files(state: &AppState, now: u64) -> usize {
    let group_dir = state.avatar_dir.join("groups");
    let server_dir = state.avatar_dir.join("server");
    let scopes = [
        (state.avatar_dir.as_path(), store::AvatarScope::User),
        (group_dir.as_path(), store::AvatarScope::Group),
        (server_dir.as_path(), store::AvatarScope::Server),
    ];
    let mut examined = 0_usize;
    let mut removed = 0_usize;
    for (directory, scope) in scopes {
        let mut entries = match tokio::fs::read_dir(directory).await {
            Ok(entries) => entries,
            Err(error) => {
                tracing::debug!(%error, directory = %directory.display(), "avatar orphan sweep cannot read directory");
                continue;
            }
        };
        while examined < store::ORPHAN_SWEEP_LIMIT {
            let entry = match entries.next_entry().await {
                Ok(Some(entry)) => entry,
                Ok(None) => break,
                Err(error) => {
                    tracing::debug!(%error, "avatar orphan sweep stopped while reading directory");
                    break;
                }
            };
            examined = examined.saturating_add(1);
            let file_type = match entry.file_type().await {
                Ok(file_type) => file_type,
                Err(_) => continue,
            };
            if !file_type.is_file() {
                continue;
            }
            let Some(name) = entry.file_name().to_str().map(str::to_owned) else {
                continue;
            };
            let metadata = match entry.metadata().await {
                Ok(metadata) => metadata,
                Err(_) => continue,
            };
            if !super::file_is_old_enough_for_orphan_sweep(&metadata, now) {
                continue;
            }
            if name.ends_with(".tmp") {
                let avatar_id = name.trim_end_matches(".tmp");
                let referenced = avatar_path(directory, avatar_id).is_ok()
                    && match state.db() {
                        Ok(db) => {
                            store::avatar_reference_exists(&db, scope, avatar_id).unwrap_or(true)
                        }
                        Err(_) => true,
                    };
                if !referenced && tokio::fs::remove_file(entry.path()).await.is_ok() {
                    removed = removed.saturating_add(1);
                }
                continue;
            }
            if avatar_path(directory, &name).is_err() {
                continue;
            }
            let referenced = match state.db() {
                Ok(db) => store::avatar_reference_exists(&db, scope, &name).unwrap_or(true),
                Err(_) => true,
            };
            if referenced {
                continue;
            }
            if tokio::fs::remove_file(entry.path()).await.is_ok() {
                removed = removed.saturating_add(1);
            }
        }
        if examined >= store::ORPHAN_SWEEP_LIMIT {
            break;
        }
    }
    if removed > 0 {
        tracing::info!(
            removed,
            examined,
            "removed unreferenced avatar-directory files"
        );
    }
    removed
}

/// Maximum container segments/chunks inspected while stripping metadata.
///
/// A bounded walk keeps a hostile upload from turning the sanitizer into an
/// unbounded parse. If the bound or a structural check fails, the original
/// bytes are kept unchanged (the upload still has to pass the client decoder).
const MAX_METADATA_SEGMENTS: usize = 512;

/// An uploaded image after container-metadata removal.
pub(super) struct SanitizedImage {
    /// Bytes to hash, store, and serve.
    pub bytes: Vec<u8>,
    /// Whether removable metadata was found and dropped.
    pub stripped: bool,
}

/// Removes container metadata without re-encoding the image.
///
/// `image/jpeg` drops APP1 (EXIF/XMP), APP3–APP15, and COM segments, keeping
/// JFIF APP0 and the ICC profile APP2. `image/png` drops `eXIf`, `tEXt`,
/// `zTXt`, `iTXt`, and `tIME` chunks. `image/webp` drops `EXIF` and `XMP `
/// chunks and rewrites the RIFF length. Pixel data is copied verbatim.
///
/// The strip is deliberately bounded and best-effort: an unrecognized or
/// malformed container returns the original bytes with `stripped = false`.
/// The signed avatar hash is always the hash of the returned bytes, so clients
/// that verify it see the exact stored image. Uploads that already contain no
/// removable metadata are byte-identical to the request body, which keeps the
/// upload/hash contract unchanged for clients that strip locally (the shipped
/// Android client re-encodes and strips EXIF before upload).
pub(super) fn strip_image_metadata(mime: &str, bytes: &[u8]) -> SanitizedImage {
    let stripped = match mime {
        "image/jpeg" => strip_jpeg_metadata(bytes),
        "image/png" => strip_png_metadata(bytes),
        "image/webp" => strip_webp_metadata(bytes),
        _ => None,
    };
    match stripped {
        Some(output) if output != bytes => SanitizedImage {
            bytes: output,
            stripped: true,
        },
        _ => SanitizedImage {
            bytes: bytes.to_vec(),
            stripped: false,
        },
    }
}

fn strip_jpeg_metadata(bytes: &[u8]) -> Option<Vec<u8>> {
    if bytes.len() < 4 || bytes[0] != 0xFF || bytes[1] != 0xD8 {
        return None;
    }
    let mut output = Vec::with_capacity(bytes.len());
    output.extend_from_slice(&bytes[..2]);
    let mut index = 2;
    let mut segments = 0_usize;
    while index < bytes.len() {
        segments = segments.checked_add(1)?;
        if segments > MAX_METADATA_SEGMENTS || bytes[index] != 0xFF {
            return None;
        }
        let mut marker_at = index;
        while marker_at < bytes.len() && bytes[marker_at] == 0xFF {
            marker_at = marker_at.checked_add(1)?;
        }
        let marker = *bytes.get(marker_at)?;
        if marker == 0x00 {
            return None;
        }
        if marker == 0xD9 {
            // End of image: copy it and drop any trailing polyglot bytes.
            output.extend_from_slice(&bytes[index..=marker_at]);
            return Some(output);
        }
        if marker == 0x01 || (0xD0..=0xD7).contains(&marker) {
            // Standalone markers outside entropy-coded data.
            output.extend_from_slice(&bytes[index..=marker_at]);
            index = marker_at + 1;
            continue;
        }
        if marker == 0xDA {
            // Start of scan: every following byte is entropy-coded image data.
            // The two-byte length comes before that data and must be present.
            let length_at = marker_at.checked_add(1)?;
            let length_end = length_at.checked_add(2)?;
            if length_end > bytes.len() {
                return None;
            }
            let length = usize::from(u16::from_be_bytes([bytes[length_at], bytes[length_at + 1]]));
            if length < 2 || length_end.checked_add(length - 2)? > bytes.len() {
                return None;
            }
            output.extend_from_slice(&bytes[index..]);
            return Some(output);
        }
        let length_at = marker_at.checked_add(1)?;
        let length_end = length_at.checked_add(2)?;
        if length_end > bytes.len() {
            return None;
        }
        let length = usize::from(u16::from_be_bytes([bytes[length_at], bytes[length_at + 1]]));
        if length < 2 {
            return None;
        }
        let end = length_at.checked_add(length)?;
        if end > bytes.len() {
            return None;
        }
        // APP1 is EXIF/XMP, APP3-APP15 are vendor metadata, COM is a comment.
        // APP0 (JFIF) and APP2 (ICC colour profile) are kept because they are
        // structural rather than descriptive metadata.
        let drop = matches!(marker, 0xE1 | 0xE3..=0xEF | 0xFE);
        if !drop {
            output.extend_from_slice(&bytes[index..end]);
        }
        index = end;
    }
    None
}

fn strip_png_metadata(bytes: &[u8]) -> Option<Vec<u8>> {
    const SIGNATURE: [u8; 8] = [0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A];
    if !bytes.starts_with(&SIGNATURE) {
        return None;
    }
    let mut output = Vec::with_capacity(bytes.len());
    output.extend_from_slice(&SIGNATURE);
    let mut index = SIGNATURE.len();
    let mut chunks = 0_usize;
    while index < bytes.len() {
        chunks = chunks.checked_add(1)?;
        if chunks > MAX_METADATA_SEGMENTS {
            return None;
        }
        let header_end = index.checked_add(8)?;
        if header_end > bytes.len() {
            return None;
        }
        let length = u32::from_be_bytes([
            bytes[index],
            bytes[index + 1],
            bytes[index + 2],
            bytes[index + 3],
        ]) as usize;
        let kind = &bytes[index + 4..index + 8];
        let end = header_end.checked_add(length)?.checked_add(4)?;
        if end > bytes.len() {
            return None;
        }
        let drop = matches!(kind, b"eXIf" | b"tEXt" | b"zTXt" | b"iTXt" | b"tIME");
        if !drop {
            output.extend_from_slice(&bytes[index..end]);
        }
        index = end;
        if kind == b"IEND" {
            // Keep the image bytes only; trailing data after IEND is not part
            // of the PNG container.
            return Some(output);
        }
    }
    None
}

fn strip_webp_metadata(bytes: &[u8]) -> Option<Vec<u8>> {
    if bytes.len() < 12 || &bytes[0..4] != b"RIFF" || &bytes[8..12] != b"WEBP" {
        return None;
    }
    let riff_size = u32::from_le_bytes([bytes[4], bytes[5], bytes[6], bytes[7]]) as usize;
    if riff_size.checked_add(8)? != bytes.len() {
        return None;
    }
    let mut output = Vec::with_capacity(bytes.len());
    output.extend_from_slice(&bytes[..12]);
    let mut index = 12;
    let mut chunks = 0_usize;
    while index < bytes.len() {
        chunks = chunks.checked_add(1)?;
        if chunks > MAX_METADATA_SEGMENTS {
            return None;
        }
        let header_end = index.checked_add(8)?;
        if header_end > bytes.len() {
            return None;
        }
        let kind = &bytes[index..index + 4];
        let size = u32::from_le_bytes([
            bytes[index + 4],
            bytes[index + 5],
            bytes[index + 6],
            bytes[index + 7],
        ]) as usize;
        let padded = size.checked_add(size & 1)?;
        let end = header_end.checked_add(padded)?;
        if end > bytes.len() {
            return None;
        }
        let drop = matches!(kind, b"EXIF" | b"XMP ");
        if !drop {
            output.extend_from_slice(&bytes[index..end]);
        }
        index = end;
    }
    let new_size = u32::try_from(output.len().checked_sub(8)?).ok()?;
    output[4..8].copy_from_slice(&new_size.to_le_bytes());
    Some(output)
}

pub(super) fn sniff_image_mime(bytes: &[u8]) -> Option<&'static str> {
    if bytes.starts_with(&[0xFF, 0xD8, 0xFF]) {
        Some("image/jpeg")
    } else if bytes.starts_with(&[0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A]) {
        Some("image/png")
    } else if bytes.len() >= 12 && &bytes[0..4] == b"RIFF" && &bytes[8..12] == b"WEBP" {
        Some("image/webp")
    } else {
        None
    }
}

#[allow(dead_code)]
fn now_ms_seconds() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn avatar_path_rejects_traversal_and_wrong_lengths() {
        let directory = FilePath::new("/tmp/syna-avatars");
        assert!(avatar_path(directory, "ab").is_err());
        assert!(avatar_path(directory, &"a".repeat(33)).is_err());
        assert!(avatar_path(directory, &("../".repeat(10))).is_err());
        assert!(avatar_path(directory, &"zz".repeat(16)).is_err());
        assert_eq!(
            avatar_path(directory, &"ab".repeat(16)).unwrap(),
            directory.join("ab".repeat(16))
        );
    }

    #[test]
    fn image_signature_sniffing_accepts_only_supported_formats() {
        assert_eq!(
            sniff_image_mime(&[0xFF, 0xD8, 0xFF, 0x00]),
            Some("image/jpeg")
        );
        assert_eq!(
            sniff_image_mime(&[0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A]),
            Some("image/png")
        );
        assert_eq!(
            sniff_image_mime(b"RIFF\x0c\x00\x00\x00WEBPVP8 "),
            Some("image/webp")
        );
        assert_eq!(sniff_image_mime(b"<svg></svg>"), None);
        assert_eq!(sniff_image_mime(b""), None);
    }

    fn jpeg_segment(marker: u8, payload: &[u8]) -> Vec<u8> {
        let mut segment = vec![0xFF, marker];
        let length = u16::try_from(payload.len() + 2).unwrap();
        segment.extend_from_slice(&length.to_be_bytes());
        segment.extend_from_slice(payload);
        segment
    }

    fn jpeg_with_metadata() -> Vec<u8> {
        let mut jpeg = vec![0xFF, 0xD8];
        jpeg.extend(jpeg_segment(0xE1, b"Exif\0\0GPSLatitude=51.5N"));
        jpeg.extend(jpeg_segment(0xFE, b"private camera comment"));
        jpeg.extend(jpeg_segment(0xE2, b"ICC_PROFILE\0colour"));
        jpeg.extend(jpeg_segment(0xE0, b"JFIF\0\x01\x02"));
        jpeg.extend(jpeg_segment(0xDB, b"quantization"));
        jpeg.extend(jpeg_segment(0xDA, b"\x03\x01\x00\x02\x11\x03\x11\x00"));
        jpeg.extend_from_slice(b"entropy\xFF\x00data");
        jpeg.extend_from_slice(&[0xFF, 0xD9]);
        jpeg
    }

    #[test]
    fn jpeg_strip_removes_exif_gps_and_comments_but_keeps_pixels() {
        let original = jpeg_with_metadata();
        let stripped = strip_image_metadata("image/jpeg", &original);
        assert!(stripped.stripped);
        assert_eq!(&stripped.bytes[..2], &[0xFF, 0xD8]);
        assert_eq!(&stripped.bytes[stripped.bytes.len() - 2..], &[0xFF, 0xD9]);
        for needle in [
            b"Exif".as_slice(),
            b"GPSLatitude".as_slice(),
            b"private camera comment".as_slice(),
        ] {
            assert!(
                !stripped
                    .bytes
                    .windows(needle.len())
                    .any(|window| window == needle),
                "removable JPEG metadata survived: {}",
                String::from_utf8_lossy(needle)
            );
        }
        // JFIF APP0, the ICC APP2 segment, and the entropy-coded scan remain.
        assert!(
            stripped
                .bytes
                .windows(b"JFIF".len())
                .any(|window| window == b"JFIF")
        );
        assert!(
            stripped
                .bytes
                .windows(b"ICC_PROFILE".len())
                .any(|window| window == b"ICC_PROFILE")
        );
        assert!(
            stripped
                .bytes
                .windows(b"entropy".len())
                .any(|window| window == b"entropy")
        );
    }

    #[test]
    fn clean_images_are_byte_identical_and_not_flagged() {
        let clean_jpeg = {
            let mut jpeg = vec![0xFF, 0xD8];
            jpeg.extend(jpeg_segment(0xE0, b"JFIF\0\x01\x02"));
            jpeg.extend(jpeg_segment(0xDA, b"\x03\x01\x00\x02\x11\x03\x11\x00"));
            jpeg.extend_from_slice(b"pixels");
            jpeg.extend_from_slice(&[0xFF, 0xD9]);
            jpeg
        };
        let result = strip_image_metadata("image/jpeg", &clean_jpeg);
        assert!(!result.stripped);
        assert_eq!(result.bytes, clean_jpeg);

        let png = {
            let mut png = vec![0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A];
            png.extend(png_chunk(b"IHDR", b"header"));
            png.extend(png_chunk(b"IDAT", b"pixels"));
            png.extend(png_chunk(b"IEND", b""));
            png
        };
        let result = strip_image_metadata("image/png", &png);
        assert!(!result.stripped, "a clean PNG must hash byte-for-byte");
        assert_eq!(result.bytes, png);
    }

    fn png_chunk(kind: &[u8; 4], payload: &[u8]) -> Vec<u8> {
        let mut chunk = Vec::new();
        chunk.extend_from_slice(&u32::try_from(payload.len()).unwrap().to_be_bytes());
        chunk.extend_from_slice(kind);
        chunk.extend_from_slice(payload);
        chunk.extend_from_slice(&[0_u8; 4]);
        chunk
    }

    #[test]
    fn png_strip_removes_exif_and_text_chunks_only() {
        let mut png = vec![0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A];
        png.extend(png_chunk(b"IHDR", b"header"));
        png.extend(png_chunk(b"eXIf", b"GPSLatitude=51.5N"));
        png.extend(png_chunk(b"tEXt", b"Author\0Alice"));
        png.extend(png_chunk(b"IDAT", b"pixels"));
        png.extend(png_chunk(b"IEND", b""));
        let stripped = strip_image_metadata("image/png", &png);
        assert!(stripped.stripped);
        for needle in [b"GPSLatitude".as_slice(), b"Author".as_slice()] {
            assert!(
                !stripped
                    .bytes
                    .windows(needle.len())
                    .any(|window| window == needle)
            );
        }
        for kind in [b"IHDR".as_slice(), b"IDAT".as_slice(), b"IEND".as_slice()] {
            assert!(stripped.bytes.windows(4).any(|window| window == kind));
        }
    }

    #[test]
    fn webp_strip_removes_exif_and_rewrites_the_riff_length() {
        let mut webp = Vec::new();
        webp.extend_from_slice(b"RIFF");
        webp.extend_from_slice(&0_u32.to_le_bytes());
        webp.extend_from_slice(b"WEBP");
        webp.extend_from_slice(b"VP8X");
        webp.extend_from_slice(&4_u32.to_le_bytes());
        webp.extend_from_slice(b"vp8x");
        webp.extend_from_slice(b"EXIF");
        webp.extend_from_slice(&15_u32.to_le_bytes());
        webp.extend_from_slice(b"GPSLatitude=51N");
        webp.push(0); // RIFF chunks are padded to an even length.
        webp.extend_from_slice(b"XMP ");
        webp.extend_from_slice(&12_u32.to_le_bytes());
        webp.extend_from_slice(b"xmpmetadata!");
        let riff_size = u32::try_from(webp.len() - 8).unwrap();
        webp[4..8].copy_from_slice(&riff_size.to_le_bytes());

        let stripped = strip_image_metadata("image/webp", &webp);
        assert!(stripped.stripped);
        assert!(!stripped.bytes.windows(4).any(|window| window == b"EXIF"));
        assert!(!stripped.bytes.windows(3).any(|window| window == b"XMP"));
        assert!(stripped.bytes.windows(4).any(|window| window == b"VP8X"));
        let new_size = u32::from_le_bytes([
            stripped.bytes[4],
            stripped.bytes[5],
            stripped.bytes[6],
            stripped.bytes[7],
        ]) as usize;
        assert_eq!(new_size + 8, stripped.bytes.len());
    }

    #[test]
    fn malformed_containers_are_left_untouched() {
        for bytes in [
            b"\xFF\xD8\xFF\xE1".as_slice(),
            b"\xFF\xD8not-a-marker".as_slice(),
            b"\x89PNG\r\n\x1a\n\x00\x00\x00\x40eXIf".as_slice(),
            b"RIFF\xff\xff\xff\x7fWEBPEXIF".as_slice(),
        ] {
            let mime = sniff_image_mime(bytes).unwrap_or("image/jpeg");
            let result = strip_image_metadata(mime, bytes);
            assert!(!result.stripped);
            assert_eq!(result.bytes, bytes);
        }
    }
}
