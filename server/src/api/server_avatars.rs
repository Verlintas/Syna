//! Server-scoped avatar upload and public fetch.
//!
//! Uploads are owner-only and stay unreferenced until a signed server profile
//! commits the new avatar ID and hash. Fetch is public, but only serves the
//! avatar currently committed by the signed profile.

use super::avatars::{
    MAX_AVATAR_BYTES, avatar_path, remove_avatar_files, sniff_image_mime, strip_image_metadata,
    write_avatar_file,
};
use super::server_profile::ensure_server_profile;
use super::{ApiError, AppState, authenticate_bearer, hex_encode, now_ms};
use crate::redact::log_id;
use crate::store;
use axum::Json;
use axum::body::Bytes;
use axum::extract::{Path, State};
use axum::http::{HeaderMap, StatusCode, header::CONTENT_TYPE};
use axum::response::{IntoResponse, Response};
use serde::Serialize;
use std::path::PathBuf;
use std::sync::Arc;
use syna_core::crypto;
use syna_core::server_profile::ServerProfile;

#[derive(Serialize)]
pub(super) struct ServerAvatarResponse {
    avatar_id: String,
    avatar_hash: String,
    mime: String,
}

pub(super) async fn upload_server_avatar(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    body: Bytes,
) -> Result<Json<ServerAvatarResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    state.check_send_rate(caller, now_ms())?;
    {
        let db = state.db()?;
        if !store::identity_is_owner(&db, caller).map_err(ApiError::from_store)? {
            return Err(ApiError::forbidden(
                "only the server owner can upload a server avatar",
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
    let avatar_id = hex_encode(&avatar_id);
    let hash = crypto::sha256(&body);
    write_avatar_file(&server_avatar_dir(&state), &avatar_id, &body).await?;
    let pruned = {
        let db = state.db()?;
        store::insert_server_avatar(
            &db,
            &avatar_id,
            caller,
            &hash,
            mime,
            body.len() as u64,
            now_ms(),
        )
        .map_err(ApiError::from_store)?
    };
    remove_avatar_files(&server_avatar_dir(&state), &pruned).await;
    tracing::debug!(
        avatar = %log_id(&avatar_id),
        bytes = body.len(),
        metadata_stripped = image.stripped,
        "stored server avatar"
    );
    Ok(Json(ServerAvatarResponse {
        avatar_id,
        avatar_hash: hex_encode(&hash),
        mime: mime.to_owned(),
    }))
}

pub(super) async fn fetch_server_avatar(
    State(state): State<Arc<AppState>>,
    Path(avatar_id): Path<String>,
) -> Result<Response, ApiError> {
    if avatar_id.len() != 32 || !avatar_id.bytes().all(|byte| byte.is_ascii_hexdigit()) {
        return Err(not_found());
    }
    let profile_bytes = ensure_server_profile(&state)?;
    let profile = ServerProfile::from_bytes(&profile_bytes)
        .map_err(|_| ApiError::internal("stored server profile is invalid"))?;
    let Some(avatar) = profile.avatar else {
        return Err(not_found());
    };
    if hex_encode(&avatar.id) != avatar_id {
        return Err(not_found());
    }
    let stored = {
        let db = state.db()?;
        store::server_avatar_for(&db, &avatar_id)
            .map_err(ApiError::from_store)?
            .ok_or_else(not_found)?
    };
    if stored.hash.as_slice() != avatar.hash.as_slice() {
        return Err(ApiError::internal("stored server avatar is inconsistent"));
    }
    let path = avatar_path(&server_avatar_dir(&state), &stored.avatar_id)?;
    let bytes = tokio::fs::read(path)
        .await
        .map_err(|_| ApiError::internal("avatar data is unavailable"))?;
    if crypto::sha256(&bytes).as_slice() != stored.hash.as_slice() {
        return Err(ApiError::internal("stored avatar hash does not match"));
    }
    let mut response = ([(CONTENT_TYPE, stored.mime)], bytes).into_response();
    response.headers_mut().insert(
        "x-content-type-options",
        axum::http::HeaderValue::from_static("nosniff"),
    );
    Ok(response)
}

fn server_avatar_dir(state: &AppState) -> PathBuf {
    state.avatar_dir.join("server")
}

fn not_found() -> ApiError {
    ApiError::new(StatusCode::NOT_FOUND, "not_found", "no server avatar")
}
