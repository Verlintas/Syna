//! Server-visible avatar upload and fetch.
//!
//! Avatars are not end-to-end encrypted metadata. The server stores one image
//! per identity, keyed by a random avatar ID. Authenticated users can fetch an
//! avatar; clients verify the hash carried in the signed identity document.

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
    let _caller = authenticate_bearer(&state, &headers)?;
    let owner = parse_syna_id(&syna_id)?;
    let avatar = {
        let db = state.db()?;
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
}
