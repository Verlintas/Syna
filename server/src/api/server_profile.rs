//! Signed server profile and server-scoped avatar API.
//!
//! The server operator sets a display name and optional avatar. The server
//! signs the canonical profile with its persistent identity key so clients can
//! verify it with the pinned server public key.

use super::{ApiError, AppState, authenticate_bearer, encode_b64, hex_decode, hex_encode, now_ms};
use crate::store;
use axum::Json;
use axum::extract::State;
use axum::http::HeaderMap;
use serde::{Deserialize, Serialize};
use std::sync::Arc;
use syna_core::identity::AvatarRef;
use syna_core::server_identity::ServerIdentity;
use syna_core::server_profile::{ServerProfile, ServerProfileError, validate_server_name};

/// Name used for the automatically created first profile.
pub(super) const DEFAULT_SERVER_NAME: &str = "Syna";

/// Public signed profile response.
#[derive(Serialize)]
pub(super) struct ServerProfileResponse {
    /// Base64url canonical signed `ServerProfile` bytes.
    profile: String,
    /// Server Ed25519 public key as lowercase hex.
    server_pub: String,
    /// Server identifier as lowercase hex.
    server_id: String,
}

#[derive(Deserialize)]
pub(super) struct UpdateServerProfileRequest {
    name: String,
    #[serde(default)]
    avatar_id: Option<String>,
    #[serde(default)]
    avatar_hash: Option<String>,
    /// Optimistic concurrency token. When present it must equal the currently
    /// stored profile version, so a stale client cannot overwrite a newer one.
    #[serde(default)]
    expected_version: Option<u64>,
}

/// Builds the default signed profile bytes stored on first startup.
pub(super) fn default_profile_bytes(
    identity: &ServerIdentity,
    now_ms: u64,
) -> Result<Vec<u8>, ServerProfileError> {
    let mut profile =
        ServerProfile::new(identity.server_id(), DEFAULT_SERVER_NAME, None, 1, now_ms)?;
    profile.sign(identity)?;
    profile.to_bytes()
}

/// Loads the stored profile, creating and persisting the default on first use.
pub(super) fn ensure_server_profile(state: &AppState) -> Result<Vec<u8>, ApiError> {
    let db = state.db()?;
    if let Some(bytes) = store::load_server_profile(&db).map_err(ApiError::from_store)? {
        let profile = ServerProfile::from_bytes(&bytes)
            .map_err(|_| ApiError::internal("stored server profile is invalid"))?;
        profile
            .verify(&state.server_public)
            .map_err(|_| ApiError::internal("stored server profile signature is invalid"))?;
        return Ok(bytes);
    }
    let bytes = default_profile_bytes(&state.identity, now_ms())
        .map_err(|_| ApiError::internal("server profile encoding failed"))?;
    store::save_server_profile(&db, &bytes).map_err(ApiError::from_store)?;
    Ok(bytes)
}

pub(super) async fn get_server_profile(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
) -> Result<Json<ServerProfileResponse>, ApiError> {
    let profile = ensure_server_profile(&state)?;
    let profile = maybe_v2_profile(&state, &profile, &headers)?;
    Ok(Json(profile_response(&state, &profile)))
}

/// Serves the v2 encoding only to a client that negotiated `pq-signatures`.
///
/// The v1 profile stays the canonical stored document; the v2 encoding is
/// derived from its fields, so both always name the same profile version,
/// name, and avatar. A client that did not negotiate the capability receives
/// the exact v1 bytes it received before PQ-04.
fn maybe_v2_profile(
    state: &AppState,
    v1_bytes: &[u8],
    headers: &HeaderMap,
) -> Result<Vec<u8>, ApiError> {
    if !super::client_negotiated_pq_signatures(headers) {
        return Ok(v1_bytes.to_vec());
    }
    let v1 = ServerProfile::from_bytes(v1_bytes)
        .map_err(|_| ApiError::internal("stored server profile is invalid"))?;
    ServerProfile::new_v2(
        &state.identity,
        v1.name,
        v1.avatar,
        v1.profile_version,
        v1.updated_at,
    )
    .and_then(|profile| profile.to_bytes())
    .map_err(|_| ApiError::internal("server profile encoding failed"))
}

pub(super) async fn update_server_profile(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Json(body): Json<UpdateServerProfileRequest>,
) -> Result<Json<ServerProfileResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    if !owner_role(&state, caller)? {
        return Err(ApiError::forbidden(
            "only the server owner can update the server profile",
        ));
    }
    validate_server_name(&body.name).map_err(|_| {
        ApiError::bad_request(
            "invalid_name",
            "server name must be 1..10 characters without control or bidi characters",
        )
    })?;

    let (avatar, avatar_id_hex) =
        parse_avatar_reference(body.avatar_id.as_deref(), body.avatar_hash.as_deref())?;

    let db = state.db()?;
    let previous_bytes = ensure_profile_bytes(&state, &db)?;
    let previous = ServerProfile::from_bytes(&previous_bytes)
        .map_err(|_| ApiError::internal("stored server profile is invalid"))?;
    previous
        .verify(&state.server_public)
        .map_err(|_| ApiError::internal("stored server profile signature is invalid"))?;
    if let Some(expected) = body.expected_version
        && expected != previous.profile_version
    {
        return Err(ApiError::new(
            axum::http::StatusCode::CONFLICT,
            "profile_version_conflict",
            "server profile changed; refresh before retrying",
        ));
    }
    let next_version = previous
        .profile_version
        .checked_add(1)
        .ok_or_else(|| ApiError::conflict("server profile version overflowed"))?;

    if let Some(avatar) = avatar {
        let avatar_id = avatar_id_hex
            .as_deref()
            .ok_or_else(|| ApiError::internal("avatar reference encoding failed"))?;
        let row = store::server_avatar_for(&db, avatar_id)
            .map_err(ApiError::from_store)?
            .ok_or_else(|| {
                ApiError::bad_request(
                    "invalid_avatar_reference",
                    "server avatar was not uploaded by the owner",
                )
            })?;
        if row.uploader != caller.to_hex() || row.hash.as_slice() != avatar.hash.as_slice() {
            return Err(ApiError::bad_request(
                "invalid_avatar_reference",
                "server avatar does not match the uploaded image",
            ));
        }
    }

    let mut profile =
        ServerProfile::new(state.server_id, body.name, avatar, next_version, now_ms())
            .map_err(profile_update_error)?;
    profile
        .sign(&state.identity)
        .map_err(|_| ApiError::internal("server profile signing failed"))?;
    let bytes = profile
        .to_bytes()
        .map_err(|_| ApiError::internal("server profile encoding failed"))?;
    let previous_avatar_id = previous.avatar.map(|avatar| hex_encode(&avatar.id));
    let new_avatar_id = avatar.map(|avatar| hex_encode(&avatar.id));
    // The signed profile, the replaced-avatar cleanup record, and the audit row
    // commit together. The file itself is removed best-effort after the commit.
    let transaction = db
        .unchecked_transaction()
        .map_err(|error| ApiError::from_store(store::StoreError::Db(error)))?;
    store::save_server_profile(&transaction, &bytes).map_err(ApiError::from_store)?;
    if let Some(new_avatar_id) = new_avatar_id.as_deref() {
        store::commit_server_avatar(&transaction, new_avatar_id, now_ms())
            .map_err(ApiError::from_store)?;
    } else if let Some(previous) = previous_avatar_id.as_deref() {
        // Best effort: the signed profile already commits the change.
        let _ = store::delete_server_avatar(&transaction, previous);
    }
    let metadata = serde_json::json!({ "profile_version": profile.profile_version }).to_string();
    store::insert_audit(
        &transaction,
        caller,
        store::AUDIT_SERVER_PROFILE_UPDATE,
        None,
        Some(&metadata),
        now_ms(),
    )
    .map_err(ApiError::from_store)?;
    transaction
        .commit()
        .map_err(|error| ApiError::from_store(store::StoreError::Db(error)))?;
    drop(db);
    if let Some(previous) = previous_avatar_id
        && Some(previous.as_str()) != new_avatar_id.as_deref()
    {
        let path = state.avatar_dir.join("server").join(previous);
        tokio::spawn(async move {
            let _ = tokio::fs::remove_file(path).await;
        });
    }

    tracing::debug!(
        profile_version = profile.profile_version,
        name_chars = profile.name.chars().count(),
        "updated server profile"
    );
    let bytes = maybe_v2_profile(&state, &bytes, &headers)?;
    Ok(Json(profile_response(&state, &bytes)))
}

fn ensure_profile_bytes(state: &AppState, db: &rusqlite::Connection) -> Result<Vec<u8>, ApiError> {
    if let Some(bytes) = store::load_server_profile(db).map_err(ApiError::from_store)? {
        return Ok(bytes);
    }
    let bytes = default_profile_bytes(&state.identity, now_ms())
        .map_err(|_| ApiError::internal("server profile encoding failed"))?;
    store::save_server_profile(db, &bytes).map_err(ApiError::from_store)?;
    Ok(bytes)
}

fn owner_role(state: &AppState, caller: syna_core::SynaId) -> Result<bool, ApiError> {
    let db = state.db()?;
    store::identity_is_owner(&db, caller).map_err(ApiError::from_store)
}

fn parse_avatar_reference(
    avatar_id: Option<&str>,
    avatar_hash: Option<&str>,
) -> Result<(Option<AvatarRef>, Option<String>), ApiError> {
    match (avatar_id, avatar_hash) {
        (None, None) => Ok((None, None)),
        (Some(id), Some(hash)) => {
            let id_bytes = hex_decode(id)
                .map_err(|_| invalid_avatar("avatar ID must be 32 hex characters"))?;
            let id: [u8; 16] = id_bytes
                .try_into()
                .map_err(|_| invalid_avatar("avatar ID must be 32 hex characters"))?;
            let hash_bytes = hex_decode(hash)
                .map_err(|_| invalid_avatar("avatar hash must be 64 hex characters"))?;
            let hash: [u8; 32] = hash_bytes
                .try_into()
                .map_err(|_| invalid_avatar("avatar hash must be 64 hex characters"))?;
            if hash == [0_u8; 32] {
                return Err(invalid_avatar("avatar hash must not be all zeroes"));
            }
            Ok((Some(AvatarRef { id, hash }), Some(hex_encode(&id))))
        }
        _ => Err(invalid_avatar(
            "avatar ID and hash must both be present or both be null",
        )),
    }
}

fn invalid_avatar(message: &'static str) -> ApiError {
    ApiError::bad_request("invalid_avatar_reference", message)
}

fn profile_update_error(error: ServerProfileError) -> ApiError {
    match error {
        ServerProfileError::InvalidName => ApiError::bad_request(
            "invalid_name",
            "server name must be 1..10 characters without control or bidi characters",
        ),
        ServerProfileError::InvalidAvatar => invalid_avatar("invalid server avatar reference"),
        ServerProfileError::InvalidProfileVersion => {
            ApiError::conflict("invalid server profile version")
        }
        _ => ApiError::internal("server profile encoding failed"),
    }
}

fn profile_response(state: &AppState, profile: &[u8]) -> ServerProfileResponse {
    ServerProfileResponse {
        profile: encode_b64(profile),
        server_pub: hex_encode(&state.server_public),
        server_id: hex_encode(&state.server_id),
    }
}
