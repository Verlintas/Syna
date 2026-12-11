//! Encrypted attachment blob reservations, resumable chunk uploads, grants, and
//! ranged downloads.
//!
//! The relay stores only opaque ciphertext. Upload tokens are bearer-style
//! secrets scoped to a single blob; only their SHA-256 hashes are persisted.
//! Chunk ciphertext is written under `<blob_id>.part/<index>` and assembled
//! into the final `<blob_id>` file only when the uploader completes it.

use super::{
    ApiError, AppState, BLOB_CHUNK_REQUEST_COST, authenticate_bearer, hex_encode, now_ms,
    parse_syna_id,
};
use crate::redact::log_id;
use crate::store::{
    self, BlobCancelAccess, BlobCancelOutcome, BlobReservation, BlobUpload, StoredBlobChunk,
};
use axum::Json;
use axum::body::{Body, Bytes};
use axum::extract::{Path, State};
use axum::http::header::{
    ACCEPT_RANGES, AUTHORIZATION, CONTENT_LENGTH, CONTENT_RANGE, CONTENT_TYPE, RANGE,
};
use axum::http::{HeaderMap, HeaderValue, StatusCode};
use axum::response::{IntoResponse, Response};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use futures_util::StreamExt;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::collections::HashSet;
use std::io::SeekFrom;
use std::path::{Path as FsPath, PathBuf};
use std::sync::Arc;
use syna_core::SynaId;
use syna_core::crypto;
use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt};
use tokio_util::io::ReaderStream;

/// Maximum accepted ciphertext size for one blob.
pub(super) const MAX_BLOB_BYTES: u64 = 100 * 1024 * 1024;
/// Legacy single-PUT uploads are streamed to a temporary file, but the size is
/// capped so a large attachment must use the resumable chunk path.
pub(super) const MAX_LEGACY_BLOB_BYTES: u64 = 16 * 1024 * 1024;

/// v1 chunks are 256 KiB of plaintext plus a 16-byte AEAD tag.
const CHUNK_PLAINTEXT_BYTES: u32 = 256 * 1024;
const CHUNK_TAG_BYTES: u64 = 16;
/// Maximum ciphertext body accepted by one chunk PUT.
pub(super) const MAX_CHUNK_CIPHERTEXT_BYTES: usize =
    CHUNK_PLAINTEXT_BYTES as usize + CHUNK_TAG_BYTES as usize;
/// Upper bound from the protocol; 400 * 256 KiB also fits the 100 MiB cap.
const MAX_CHUNKS: u32 = 400;

const MAX_GRANT_RECIPIENTS: usize = 256;
const BLOB_TTL_MS: u64 = 7 * 24 * 60 * 60 * 1_000;
/// Bound on directory entries examined while cleaning legacy stream temp files.
const MAX_BLOB_TEMP_SCAN_ENTRIES: usize = 10_000;
const UPLOAD_TOKEN_HEADER: &str = "x-syna-upload-token";
const CHUNK_SHA256_HEADER: &str = "x-syna-chunk-sha256";
const CIPHERTEXT_SHA256_HEADER: &str = "x-syna-ciphertext-sha256";

/// Per-blob write locks.
///
/// Keyed by the full blob id, not a hash shard: a shard collision would
/// serialize two unrelated uploads and, because a long upload holds its guard
/// until the body ends, could deadlock a test or a burst of uploads. Idle
/// entries are pruned when the map grows past [`BLOB_LOCK_PRUNE_THRESHOLD`].
const BLOB_LOCK_PRUNE_THRESHOLD: usize = 4_096;

/// A per-blob async lock.
type BlobWriteLock = Arc<tokio::sync::Mutex<()>>;
/// Registry of per-blob locks, keyed by the full blob id.
type BlobWriteLocks = std::sync::Mutex<HashMap<[u8; 16], BlobWriteLock>>;

fn blob_write_locks() -> &'static BlobWriteLocks {
    static LOCKS: std::sync::OnceLock<BlobWriteLocks> = std::sync::OnceLock::new();
    LOCKS.get_or_init(|| std::sync::Mutex::new(HashMap::new()))
}

fn blob_write_lock(id: &[u8; 16]) -> BlobWriteLock {
    let mut locks = blob_write_locks()
        .lock()
        .unwrap_or_else(|error| error.into_inner());
    if locks.len() >= BLOB_LOCK_PRUNE_THRESHOLD {
        // Keep only locks another task currently holds.
        locks.retain(|_, lock| Arc::strong_count(lock) > 1);
    }
    Arc::clone(
        locks
            .entry(*id)
            .or_insert_with(|| Arc::new(tokio::sync::Mutex::new(()))),
    )
}

/// Acquires the per-blob write guard, owning the lock for the guard's lifetime.
async fn acquire_blob_write_lock(id: &[u8; 16]) -> tokio::sync::OwnedMutexGuard<()> {
    blob_write_lock(id).lock_owned().await
}

#[derive(Deserialize)]
pub(super) struct ReserveRequest {
    ciphertext_size: u64,
    #[serde(default)]
    chunk_size: Option<u32>,
    #[serde(default)]
    chunk_count: Option<u32>,
    /// Optional lowercase-hex SHA-256 of the whole ciphertext. New clients may
    /// send it at reservation; completion verifies and persists it.
    #[serde(default)]
    ciphertext_hash: Option<String>,
}

#[derive(Serialize)]
pub(super) struct ReserveResponse {
    blob_id: String,
    upload_token: String,
    expires_at: u64,
}

#[derive(Serialize)]
pub(super) struct BlobStatusResponse {
    ciphertext_size: u64,
    chunk_size: u32,
    chunk_count: u32,
    received_chunks: Vec<u32>,
    complete: bool,
    state: String,
    expires_at: u64,
}

#[derive(Deserialize)]
pub(super) struct GrantRequest {
    recipients: Vec<String>,
}

/// Reserves space for one encrypted attachment and returns its upload token.
pub(super) async fn reserve_blob(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Json(body): Json<ReserveRequest>,
) -> Result<Json<ReserveResponse>, ApiError> {
    let owner = authenticate_bearer(&state, &headers)?;
    if body.ciphertext_size == 0 {
        return Err(ApiError::bad_request(
            "invalid_ciphertext_size",
            "ciphertext_size must be greater than zero",
        ));
    }
    if body.ciphertext_size > MAX_BLOB_BYTES {
        return Err(ApiError::new(
            StatusCode::PAYLOAD_TOO_LARGE,
            "blob_too_large",
            "ciphertext_size exceeds the 100 MiB per-blob limit",
        ));
    }
    let (chunk_size, chunk_count) =
        validate_chunk_metadata(body.ciphertext_size, body.chunk_size, body.chunk_count)?;
    if chunk_size.is_none() && body.ciphertext_size > MAX_LEGACY_BLOB_BYTES {
        return Err(ApiError::new(
            StatusCode::PAYLOAD_TOO_LARGE,
            "chunked_upload_required",
            "legacy single-PUT reservations are limited to 16 MiB; use chunked upload",
        ));
    }
    let ciphertext_hash = body
        .ciphertext_hash
        .as_deref()
        .map(parse_ciphertext_hash)
        .transpose()?;

    let now = now_ms();
    state.ensure_disk_space()?;
    state.check_blob_upload_rate(owner, now, 1.0)?;
    sweep_expired(&state, now).await?;
    {
        let db = state.db()?;
        state.check_identity_storage(
            &db,
            owner,
            body.ciphertext_size.max(store::BLOB_MIN_ACCOUNTING_BYTES),
        )?;
    }

    let blob_id =
        crypto::random_bytes::<16>().map_err(|_| ApiError::internal("random source failed"))?;
    let blob_id = hex_encode(&blob_id);
    let token =
        crypto::random_bytes::<32>().map_err(|_| ApiError::internal("random source failed"))?;
    let token_hash = crypto::sha256(&token);
    let upload_token = URL_SAFE_NO_PAD.encode(token);
    let expires_at = now.saturating_add(BLOB_TTL_MS);

    {
        let mut db = state.db()?;
        store::reserve_blob(
            &mut db,
            &BlobReservation {
                id: &blob_id,
                owner,
                ciphertext_size: body.ciphertext_size,
                upload_token_hash: &token_hash,
                chunk_size,
                chunk_count,
                ciphertext_hash: ciphertext_hash.as_ref(),
                created_at: now,
                expires_at,
            },
        )
        .map_err(ApiError::from_store)?;
    }

    tracing::debug!(
        blob = %log_id(&blob_id),
        ciphertext_size = body.ciphertext_size,
        chunk_size = chunk_size.unwrap_or(0),
        chunk_count = chunk_count.unwrap_or(0),
        state = "reserved",
        "reserved blob"
    );
    Ok(Json(ReserveResponse {
        blob_id,
        upload_token,
        expires_at,
    }))
}

/// Uploads the exact reserved ciphertext with a blob upload token.
///
/// This legacy single-request path remains available to old clients. It is
/// refused once any chunk has been stored, so the two upload modes cannot
/// interleave.
pub(super) async fn upload_blob(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(blob_id): Path<String>,
    body: Body,
) -> Result<StatusCode, ApiError> {
    let blob_id = parse_blob_id(&blob_id)?;
    let token = parse_upload_token(&headers)?;
    let token_hash = crypto::sha256(&token);
    let now = now_ms();
    let blob_id_hex = hex_encode(&blob_id);

    // Admission control before any database or filesystem work: a burst that
    // exceeds the global upload cap is rejected without consuming a connection.
    let permit = state.try_acquire_blob_upload_permit()?;
    // Authenticate and validate before polling a single body frame.
    let preflight = load_upload(&state, &blob_id_hex)?;
    if preflight.upload_token_hash != token_hash {
        return Err(invalid_upload_token());
    }
    ensure_reserved(&preflight, now)?;
    ensure_legacy_upload_size(&preflight)?;
    let expected_size = preflight.ciphertext_size;
    if let Some(length) = parse_content_length(&headers)?
        && length != expected_size
    {
        return Err(size_mismatch_error());
    }
    let expected_hash = merge_ciphertext_hash(
        preflight.ciphertext_hash,
        parse_ciphertext_sha256_header(&headers)?,
    )?;

    state.ensure_disk_space()?;
    state.check_blob_upload_rate(preflight.owner, now, 1.0)?;
    let _slot = state.try_acquire_blob_upload_slot_with(preflight.owner, permit)?;
    let _guard = acquire_blob_write_lock(&blob_id).await;

    // Re-check under the per-blob lock; another request or process may have
    // completed or expired the reservation while this one waited.
    let upload = load_upload(&state, &blob_id_hex)?;
    if upload.upload_token_hash != token_hash {
        return Err(invalid_upload_token());
    }
    ensure_reserved(&upload, now)?;
    ensure_legacy_upload_size(&upload)?;
    if upload.ciphertext_size != expected_size
        || upload.ciphertext_hash != preflight.ciphertext_hash
    {
        return Err(ApiError::internal("blob metadata changed during upload"));
    }
    let has_chunks = {
        let db = state.db()?;
        !store::blob_chunks(&db, &blob_id_hex)
            .map_err(ApiError::from_store)?
            .is_empty()
    };
    if has_chunks {
        return Err(ApiError::new(
            StatusCode::CONFLICT,
            "chunked_upload_in_progress",
            "this blob already has uploaded chunks; finish it with POST /complete",
        ));
    }

    write_blob_stream(
        &state.blob_dir,
        &blob_id,
        body,
        expected_size,
        expected_hash,
    )
    .await?;
    let committed = {
        let db = state.db()?;
        store::commit_blob(&db, &blob_id_hex, now, expected_hash.as_ref())
            .map_err(ApiError::from_store)?
    };
    if !committed {
        let still_committed = {
            let db = state.db()?;
            store::blob_upload(&db, &blob_id_hex)
                .map_err(ApiError::from_store)?
                .is_some_and(|upload| upload.state == "committed")
        };
        if !still_committed {
            let _ = tokio::fs::remove_file(blob_path(&state.blob_dir, &blob_id)).await;
        }
        return Err(ApiError::new(
            StatusCode::CONFLICT,
            "blob_not_reserved",
            "blob is no longer reserved",
        ));
    }
    tracing::debug!(
        blob = %log_id(&blob_id_hex),
        ciphertext_size = expected_size,
        state = "committed",
        "stored blob"
    );
    Ok(StatusCode::NO_CONTENT)
}

/// Stores one ciphertext chunk for a resumable upload.
pub(super) async fn upload_blob_chunk(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path((blob_id, chunk_index)): Path<(String, String)>,
    body: Bytes,
) -> Result<StatusCode, ApiError> {
    let blob_id = parse_blob_id(&blob_id)?;
    let chunk_index = parse_chunk_index(&chunk_index)?;
    let token = parse_upload_token(&headers)?;
    let token_hash = crypto::sha256(&token);
    let expected_sha256 = parse_chunk_sha256_header(&headers)?;
    let now = now_ms();
    let blob_id_hex = hex_encode(&blob_id);

    // Authenticate and validate the small chunk body before spending a rate
    // token or a disk slot.
    let preflight = load_upload(&state, &blob_id_hex)?;
    if preflight.upload_token_hash != token_hash {
        return Err(invalid_upload_token());
    }
    ensure_reserved(&preflight, now)?;
    let expected_size = expected_chunk_size(&preflight, chunk_index)?;
    validate_chunk_body(&body, chunk_index, expected_size, &expected_sha256)?;

    state.ensure_disk_space()?;
    state.check_blob_upload_rate(preflight.owner, now, BLOB_CHUNK_REQUEST_COST)?;
    let _slot = state.try_acquire_blob_upload_slot(preflight.owner)?;
    let _guard = acquire_blob_write_lock(&blob_id).await;

    let upload = load_upload(&state, &blob_id_hex)?;
    if upload.upload_token_hash != token_hash {
        return Err(invalid_upload_token());
    }
    ensure_reserved(&upload, now)?;
    if expected_chunk_size(&upload, chunk_index)? != expected_size {
        return Err(ApiError::internal(
            "blob chunk metadata changed during upload",
        ));
    }

    let existing = {
        let db = state.db()?;
        store::blob_chunk(&db, &blob_id_hex, chunk_index).map_err(ApiError::from_store)?
    };
    if let Some(existing) = existing {
        if existing.sha256 != expected_sha256 || existing.size != body.len() as u64 {
            return Err(chunk_conflict(chunk_index));
        }
        // The metadata matches, but never trust the file without re-reading
        // it. A missing or mutated same-size file is repaired from the
        // already hash-verified request body.
        if !chunk_file_matches(&state.blob_dir, &blob_id, chunk_index, &existing).await {
            write_chunk_file(&state.blob_dir, &blob_id, chunk_index, &body).await?;
            tracing::warn!(
                blob = %log_id(&blob_id_hex),
                chunk_index,
                "repaired a corrupted stored blob chunk"
            );
        }
        return Ok(StatusCode::NO_CONTENT);
    }

    write_chunk_file(&state.blob_dir, &blob_id, chunk_index, &body).await?;
    let inserted = {
        let db = state.db()?;
        store::insert_blob_chunk(
            &db,
            &blob_id_hex,
            chunk_index,
            &expected_sha256,
            body.len() as u64,
            now,
        )
        .map_err(ApiError::from_store)?
    };
    if !inserted {
        // A concurrent writer in another process beat us. Keep the result
        // idempotent when the stored chunk is the same; otherwise report the
        // conflict without claiming success.
        let existing = {
            let db = state.db()?;
            store::blob_chunk(&db, &blob_id_hex, chunk_index).map_err(ApiError::from_store)?
        };
        if let Some(existing) = existing
            && existing.sha256 == expected_sha256
            && existing.size == body.len() as u64
        {
            if !chunk_file_matches(&state.blob_dir, &blob_id, chunk_index, &existing).await {
                write_chunk_file(&state.blob_dir, &blob_id, chunk_index, &body).await?;
            }
            return Ok(StatusCode::NO_CONTENT);
        }
        return Err(chunk_conflict(chunk_index));
    }
    tracing::debug!(
        blob = %log_id(&blob_id_hex),
        chunk_index,
        chunk_size = body.len(),
        "stored blob chunk"
    );
    Ok(StatusCode::NO_CONTENT)
}

/// Returns resumable upload state to the uploader.
pub(super) async fn blob_status(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(blob_id): Path<String>,
) -> Result<Json<BlobStatusResponse>, ApiError> {
    let blob_id = parse_blob_id(&blob_id)?;
    let auth = parse_status_auth(&state, &headers)?;
    let blob_id_hex = hex_encode(&blob_id);
    let now = now_ms();

    let upload = load_upload(&state, &blob_id_hex)?;
    check_status_auth(&upload, &auth)?;
    if upload.expires_at <= now {
        return Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "not_found",
            "blob reservation expired",
        ));
    }
    let chunks = {
        let db = state.db()?;
        store::blob_chunks(&db, &blob_id_hex).map_err(ApiError::from_store)?
    };
    Ok(Json(BlobStatusResponse {
        ciphertext_size: upload.ciphertext_size,
        chunk_size: upload.chunk_size.unwrap_or(0),
        chunk_count: upload.chunk_count.unwrap_or(0),
        received_chunks: chunks.into_iter().map(|chunk| chunk.index).collect(),
        complete: upload.completed || upload.state == "committed",
        state: upload.state,
        expires_at: upload.expires_at,
    }))
}

/// Verifies every chunk and atomically assembles the final blob.
pub(super) async fn complete_blob(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(blob_id): Path<String>,
) -> Result<StatusCode, ApiError> {
    let blob_id = parse_blob_id(&blob_id)?;
    let auth = parse_status_auth(&state, &headers)?;
    let request_hash = parse_ciphertext_sha256_header(&headers)?;
    let now = now_ms();
    let blob_id_hex = hex_encode(&blob_id);

    let preflight = load_upload(&state, &blob_id_hex)?;
    check_status_auth(&preflight, &auth)?;
    if preflight.state == "committed" || preflight.completed {
        return Ok(StatusCode::NO_CONTENT);
    }
    if preflight.expires_at <= now {
        return Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "not_found",
            "blob reservation expired",
        ));
    }
    let expected_hash = merge_ciphertext_hash(preflight.ciphertext_hash, request_hash)?;

    state.ensure_disk_space()?;
    state.check_blob_upload_rate(preflight.owner, now, 1.0)?;
    let _slot = state.try_acquire_blob_upload_slot(preflight.owner)?;
    let _guard = acquire_blob_write_lock(&blob_id).await;

    let upload = load_upload(&state, &blob_id_hex)?;
    check_status_auth(&upload, &auth)?;
    if upload.state == "committed" || upload.completed {
        return Ok(StatusCode::NO_CONTENT);
    }
    if upload.expires_at <= now {
        return Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "not_found",
            "blob reservation expired",
        ));
    }
    if upload.ciphertext_hash != preflight.ciphertext_hash {
        return Err(ApiError::internal(
            "blob metadata changed during completion",
        ));
    }
    let (chunk_count, _chunk_size) = chunk_metadata(&upload)?;

    let chunks = {
        let db = state.db()?;
        store::blob_chunks(&db, &blob_id_hex).map_err(ApiError::from_store)?
    };
    let missing = missing_chunks(&chunks, chunk_count);
    if !missing.is_empty() {
        return Err(missing_chunks_error(&missing));
    }
    for chunk in &chunks {
        let expected = expected_chunk_size(&upload, chunk.index)?;
        if chunk.size != expected {
            quarantine_chunk(&state, &blob_id, &blob_id_hex, chunk.index).await;
            return Err(chunk_data_mismatch_error(chunk.index));
        }
    }

    let temp_path =
        match write_assembled_blob(&state, &blob_id, &upload, &chunks, expected_hash).await {
            Ok(path) => path,
            Err(AssemblyError::ChunkMismatch(index)) => {
                quarantine_chunk(&state, &blob_id, &blob_id_hex, index).await;
                return Err(chunk_data_mismatch_error(index));
            }
            Err(AssemblyError::MissingChunk(index)) => {
                quarantine_chunk(&state, &blob_id, &blob_id_hex, index).await;
                return Err(missing_chunks_error(&[index]));
            }
            Err(AssemblyError::CiphertextHashMismatch) => {
                // A hash fixed at reservation identifies the bytes the uploader
                // promised. Drop the chunks so the upload can be retried from
                // scratch instead of becoming permanently unrepairable. A hash
                // supplied only at complete is advisory; keep the chunks so the
                // caller can retry with a corrected header.
                if upload.ciphertext_hash.is_some() {
                    discard_chunks(&state, &blob_id, &blob_id_hex).await;
                }
                return Err(ciphertext_hash_mismatch_error());
            }
            Err(AssemblyError::Api(error)) => return Err(error),
        };
    let final_path = blob_path(&state.blob_dir, &blob_id);
    if let Err(error) = tokio::fs::rename(&temp_path, &final_path).await {
        let _ = tokio::fs::remove_file(&temp_path).await;
        return Err(ApiError::internal(format!(
            "cannot finalize assembled blob: {error}"
        )));
    }
    restrict_private_file(&final_path);

    let commit_result = {
        let db = state.db()?;
        store::commit_blob(&db, &blob_id_hex, now, expected_hash.as_ref())
    };
    let committed = match commit_result {
        Ok(committed) => committed,
        Err(error) => {
            let _ = tokio::fs::remove_file(&final_path).await;
            return Err(ApiError::from_store(error));
        }
    };
    if !committed {
        let current = {
            let db = state.db()?;
            store::blob_upload(&db, &blob_id_hex).map_err(ApiError::from_store)?
        };
        if current.is_some_and(|upload| upload.state == "committed") {
            // Another request completed the same blob first; the assembled
            // bytes are identical, so the final file is still correct.
            remove_partial_dir(&state.blob_dir, &blob_id).await;
            return Ok(StatusCode::NO_CONTENT);
        }
        let _ = tokio::fs::remove_file(&final_path).await;
        return Err(ApiError::new(
            StatusCode::CONFLICT,
            "blob_not_reserved",
            "blob is no longer reserved",
        ));
    }
    remove_partial_dir(&state.blob_dir, &blob_id).await;
    tracing::debug!(
        blob = %log_id(&blob_id_hex),
        ciphertext_size = upload.ciphertext_size,
        chunks = chunk_count,
        state = "committed",
        "assembled chunked blob"
    );
    Ok(StatusCode::NO_CONTENT)
}

/// Adds recipient grants to a committed blob owned by the caller.
pub(super) async fn grant_blob(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(blob_id): Path<String>,
    Json(body): Json<GrantRequest>,
) -> Result<StatusCode, ApiError> {
    let owner = authenticate_bearer(&state, &headers)?;
    let blob_id = parse_blob_id(&blob_id)?;
    if body.recipients.len() > MAX_GRANT_RECIPIENTS {
        return Err(ApiError::bad_request(
            "too_many_recipients",
            "at most 256 recipients may be granted per request",
        ));
    }
    let mut seen = HashSet::with_capacity(body.recipients.len());
    let mut recipients = Vec::with_capacity(body.recipients.len());
    for recipient in &body.recipients {
        let recipient = parse_syna_id(recipient)?;
        if !seen.insert(recipient) {
            return Err(ApiError::bad_request(
                "duplicate_recipient",
                "recipient list must not contain duplicates",
            ));
        }
        // The owner always has access and needs no explicit grant.
        if recipient != owner {
            recipients.push(recipient);
        }
    }

    let blob_id_hex = hex_encode(&blob_id);
    {
        let mut db = state.db()?;
        store::grant_blob(&mut db, &blob_id_hex, owner, &recipients, now_ms())
            .map_err(ApiError::from_store)?;
    }
    tracing::debug!(
        blob = %log_id(&blob_id_hex),
        grants = recipients.len(),
        "granted blob access"
    );
    Ok(StatusCode::NO_CONTENT)
}

/// Returns the exact ciphertext bytes to the owner or a granted recipient.
///
/// A single `Range: bytes=start-` (or `start-end`/`-suffix`) is served from the
/// file without buffering the whole blob. Invalid or unsatisfiable ranges get
/// `416` with `Content-Range: bytes */<size>`.
pub(super) async fn download_blob(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(blob_id): Path<String>,
) -> Result<Response, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let blob_id = parse_blob_id(&blob_id)?;
    let now = now_ms();
    sweep_expired(&state, now).await?;
    let blob_id_hex = hex_encode(&blob_id);

    let download = {
        let db = state.db()?;
        store::blob_for_download(&db, &blob_id_hex, caller, now).map_err(ApiError::from_store)?
    }
    .ok_or_else(|| ApiError::new(StatusCode::NOT_FOUND, "not_found", "blob not found"))?;

    if download.owner != caller && !download.granted {
        return Err(ApiError::forbidden(
            "caller is not allowed to read this blob",
        ));
    }

    let path = blob_path(&state.blob_dir, &blob_id);
    let mut file = tokio::fs::File::open(&path)
        .await
        .map_err(|_| ApiError::internal("blob data is unavailable"))?;
    let total = file
        .metadata()
        .await
        .map_err(|_| ApiError::internal("blob data is unavailable"))?
        .len();
    if total != download.ciphertext_size {
        return Err(ApiError::internal(
            "stored blob size does not match metadata",
        ));
    }

    let requested = match parse_range(&headers, total) {
        Ok(range) => range,
        Err(()) => return Ok(range_not_satisfiable(total)),
    };
    let (status, start, length) = match requested {
        Some((start, end)) => (
            StatusCode::PARTIAL_CONTENT,
            start,
            end.saturating_sub(start).saturating_add(1),
        ),
        None => (StatusCode::OK, 0, total),
    };
    if start > 0 {
        file.seek(SeekFrom::Start(start))
            .await
            .map_err(|_| ApiError::internal("blob data is unavailable"))?;
    }

    let body = Body::from_stream(ReaderStream::new(file.take(length)));
    let mut response = Response::new(body);
    *response.status_mut() = status;
    let response_headers = response.headers_mut();
    response_headers.insert(
        CONTENT_TYPE,
        HeaderValue::from_static("application/octet-stream"),
    );
    response_headers.insert(ACCEPT_RANGES, HeaderValue::from_static("bytes"));
    response_headers.insert(CONTENT_LENGTH, header_value(&length.to_string()));
    if status == StatusCode::PARTIAL_CONTENT {
        let end = start.saturating_add(length).saturating_sub(1);
        response_headers.insert(
            CONTENT_RANGE,
            header_value(&format!("bytes {start}-{end}/{total}")),
        );
    }
    tracing::debug!(
        blob = %log_id(&blob_id_hex),
        ciphertext_size = total,
        range_start = start,
        range_length = length,
        state = "committed",
        "served blob"
    );
    Ok(response)
}

/// Removes a stored blob (final file, temporary files, and any partial chunk
/// directory) after an identity deletion. Invalid identifiers are ignored.
pub(super) async fn remove_stored_blob(directory: &FsPath, id_hex: &str) {
    let Ok(id) = parse_blob_id(id_hex) else {
        tracing::warn!(
            file = %log_id(id_hex),
            "refusing to remove invalid stored blob"
        );
        return;
    };
    let _guard = acquire_blob_write_lock(&id).await;
    remove_blob_files(directory, &id).await;
}

/// Cancels an unfinished upload or deletes an ungranted committed blob.
///
/// Upload-token authentication is accepted in either header form and only
/// authorizes cancellation before completion. The owner's bearer token may also
/// delete a committed blob while it has no recipient grants. A blob with any
/// grant is never deleted. Removing an already absent blob returns `204`, so a
/// repeated cancel or a cancel after expiry is idempotent.
pub(super) async fn cancel_blob(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(blob_id): Path<String>,
) -> Result<StatusCode, ApiError> {
    let blob_id = parse_blob_id(&blob_id)?;
    let auth = parse_status_auth(&state, &headers)?;
    let blob_id_hex = hex_encode(&blob_id);
    let token_hash = match &auth {
        UploadAuth::UploadToken(token) => Some(crypto::sha256(token)),
        UploadAuth::Owner(_) => None,
    };
    let (access, upload_token_caller) = match auth {
        UploadAuth::Owner(caller) => (BlobCancelAccess::Owner(caller), false),
        UploadAuth::UploadToken(_) => (
            BlobCancelAccess::UploadToken(
                token_hash
                    .as_ref()
                    .expect("upload token hash is present for token auth"),
            ),
            true,
        ),
    };
    // Serialize with chunk writes, legacy writes, completion, and expiry cleanup
    // for this blob. The database transaction then makes the authorization,
    // grant check, and row deletions one atomic step.
    let _guard = acquire_blob_write_lock(&blob_id).await;
    let outcome = {
        let mut db = state.db()?;
        store::cancel_blob(&mut db, &blob_id_hex, access).map_err(ApiError::from_store)?
    };
    match outcome {
        BlobCancelOutcome::Deleted => {
            remove_blob_files(&state.blob_dir, &blob_id).await;
            tracing::debug!(
                blob = %log_id(&blob_id_hex),
                upload_token = upload_token_caller,
                state = "cancelled",
                "cancelled blob"
            );
            Ok(StatusCode::NO_CONTENT)
        }
        // Idempotent: an absent blob has no reservation, quota, or files left.
        BlobCancelOutcome::NotFound => Ok(StatusCode::NO_CONTENT),
        BlobCancelOutcome::Forbidden if upload_token_caller => Err(invalid_upload_token()),
        BlobCancelOutcome::Forbidden => Err(ApiError::forbidden("caller does not own the blob")),
        BlobCancelOutcome::Committed => Err(ApiError::new(
            StatusCode::CONFLICT,
            "blob_already_committed",
            "blob is already committed; an upload token can only cancel before completion",
        )),
        BlobCancelOutcome::Granted => Err(ApiError::new(
            StatusCode::CONFLICT,
            "blob_granted",
            "blob has recipient grants and cannot be deleted",
        )),
    }
}

/// Removes bounded, old blob-directory entries that have no database row.
///
/// This catches files left by a crash between a filesystem write and the SQLite
/// commit, or by an interrupted cleanup. Only direct children with a recognized
/// name are considered, symlinks are skipped, and the age floor prevents an
/// in-progress upload from being deleted. Each candidate is rechecked under the
/// per-blob write lock before removal.
pub(super) async fn sweep_orphan_files(state: &AppState, now: u64) -> usize {
    let directory = &state.blob_dir;
    let mut entries = match tokio::fs::read_dir(directory).await {
        Ok(entries) => entries,
        Err(error) => {
            tracing::debug!(%error, "blob orphan sweep cannot read directory");
            return 0;
        }
    };
    let mut examined = 0_usize;
    let mut removed = 0_usize;
    while examined < store::ORPHAN_SWEEP_LIMIT {
        let entry = match entries.next_entry().await {
            Ok(Some(entry)) => entry,
            Ok(None) => break,
            Err(error) => {
                tracing::debug!(%error, "blob orphan sweep stopped while reading directory");
                break;
            }
        };
        examined = examined.saturating_add(1);
        let file_type = match entry.file_type().await {
            Ok(file_type) => file_type,
            Err(_) => continue,
        };
        if file_type.is_symlink() {
            continue;
        }
        let Some(name) = entry.file_name().to_str().map(str::to_owned) else {
            continue;
        };
        if file_type.is_dir() {
            let Some(prefix) = name.strip_suffix(".part") else {
                continue;
            };
            let Ok(id) = parse_blob_id(prefix) else {
                continue;
            };
            let metadata = match entry.metadata().await {
                Ok(metadata) => metadata,
                Err(_) => continue,
            };
            if !super::file_is_old_enough_for_orphan_sweep(&metadata, now)
                || blob_is_referenced(state, prefix)
            {
                continue;
            }
            let _guard = acquire_blob_write_lock(&id).await;
            if blob_is_referenced(state, prefix) {
                continue;
            }
            remove_partial_dir(directory, &id).await;
            removed = removed.saturating_add(1);
            continue;
        }
        if !file_type.is_file() {
            continue;
        }
        let metadata = match entry.metadata().await {
            Ok(metadata) => metadata,
            Err(_) => continue,
        };
        if !super::file_is_old_enough_for_orphan_sweep(&metadata, now) {
            continue;
        }
        if name.ends_with(".tmp") {
            // A legacy stream temp is named `.<blob_id>.<nonce>.tmp`. Keep it
            // when its reservation still exists; an actively retried upload may
            // legitimately have an old temp file.
            let stem = name.trim_start_matches('.').trim_end_matches(".tmp");
            if let Some((blob_id, _)) = stem.split_once('.')
                && blob_is_referenced(state, blob_id)
            {
                continue;
            }
            if tokio::fs::remove_file(entry.path()).await.is_ok() {
                removed = removed.saturating_add(1);
            }
            continue;
        }
        let Ok(id) = parse_blob_id(&name) else {
            continue;
        };
        if blob_is_referenced(state, &name) {
            continue;
        }
        let _guard = acquire_blob_write_lock(&id).await;
        if blob_is_referenced(state, &name) {
            continue;
        }
        remove_blob_files(directory, &id).await;
        removed = removed.saturating_add(1);
    }
    if removed > 0 {
        tracing::info!(
            removed,
            examined,
            "removed unreferenced blob-directory files"
        );
    }
    removed
}

/// Fails closed: a missing or poisoned database lock is treated as a live
/// reference so the sweep never deletes while it cannot verify metadata.
fn blob_is_referenced(state: &AppState, blob_id: &str) -> bool {
    let Ok(db) = state.db() else {
        return true;
    };
    match crate::store::blob_reference_exists(&db, blob_id) {
        Ok(referenced) => referenced,
        Err(error) => {
            tracing::debug!(%error, "blob orphan sweep reference check failed");
            true
        }
    }
}

/// Deletes expired rows and best-effort removes files and partial chunks.
///
/// Each file cleanup takes only that blob's shard lock, so a sweep cannot
/// serialize unrelated uploads or downloads.
pub(super) async fn sweep_expired(state: &AppState, now: u64) -> Result<(), ApiError> {
    let removed = {
        let db = state.db()?;
        store::sweep_expired_blobs(&db, now).map_err(ApiError::from_store)?
    };
    for id in removed {
        if let Ok(id) = parse_blob_id(&id) {
            let _guard = acquire_blob_write_lock(&id).await;
            remove_blob_files(&state.blob_dir, &id).await;
        }
    }
    Ok(())
}

fn validate_chunk_metadata(
    ciphertext_size: u64,
    chunk_size: Option<u32>,
    chunk_count: Option<u32>,
) -> Result<(Option<u32>, Option<u32>), ApiError> {
    match (chunk_size, chunk_count) {
        (None, None) => Ok((None, None)),
        (Some(chunk_size), Some(chunk_count)) => {
            if chunk_size != CHUNK_PLAINTEXT_BYTES {
                return Err(ApiError::bad_request(
                    "invalid_chunk_size",
                    "v1 chunk_size must be 262144 bytes",
                ));
            }
            if chunk_count == 0 || chunk_count > MAX_CHUNKS {
                return Err(ApiError::bad_request(
                    "invalid_chunk_count",
                    "chunk_count must be between 1 and 400",
                ));
            }
            let full = u64::from(chunk_size) + CHUNK_TAG_BYTES;
            let minimum = u64::from(chunk_count - 1) * full + CHUNK_TAG_BYTES + 1;
            let maximum = u64::from(chunk_count) * full;
            if ciphertext_size < minimum || ciphertext_size > maximum {
                return Err(ApiError::bad_request(
                    "invalid_chunk_count",
                    "ciphertext_size is inconsistent with the requested chunk count",
                ));
            }
            Ok((Some(chunk_size), Some(chunk_count)))
        }
        _ => Err(ApiError::bad_request(
            "invalid_chunk_metadata",
            "chunk_size and chunk_count must be supplied together",
        )),
    }
}

fn parse_blob_id(value: &str) -> Result<[u8; 16], ApiError> {
    let bytes = value.as_bytes();
    if bytes.len() != 32
        || !bytes
            .iter()
            .all(|byte| matches!(byte, b'0'..=b'9' | b'a'..=b'f'))
    {
        return Err(ApiError::bad_request(
            "invalid_blob_id",
            "blob ID must be 32 lowercase hexadecimal characters",
        ));
    }
    let mut id = [0_u8; 16];
    for (index, pair) in bytes.as_chunks::<2>().0.iter().enumerate() {
        id[index] = (hex_value(pair[0]) << 4) | hex_value(pair[1]);
    }
    Ok(id)
}

fn parse_chunk_index(value: &str) -> Result<u32, ApiError> {
    if value.is_empty() || !value.bytes().all(|byte| byte.is_ascii_digit()) {
        return Err(ApiError::bad_request(
            "invalid_chunk_index",
            "chunk index must be an unsigned decimal integer",
        ));
    }
    value.parse::<u32>().map_err(|_| {
        ApiError::bad_request(
            "invalid_chunk_index",
            "chunk index must be an unsigned decimal integer",
        )
    })
}

fn hex_value(byte: u8) -> u8 {
    match byte {
        b'0'..=b'9' => byte - b'0',
        _ => byte - b'a' + 10,
    }
}

fn parse_sha256_hex(value: &str) -> Option<[u8; 32]> {
    let bytes = value.as_bytes();
    if bytes.len() != 64
        || !bytes
            .iter()
            .all(|byte| matches!(byte, b'0'..=b'9' | b'a'..=b'f'))
    {
        return None;
    }
    let mut digest = [0_u8; 32];
    for (index, pair) in bytes.as_chunks::<2>().0.iter().enumerate() {
        digest[index] = (hex_value(pair[0]) << 4) | hex_value(pair[1]);
    }
    Some(digest)
}

fn parse_ciphertext_hash(value: &str) -> Result<[u8; 32], ApiError> {
    parse_sha256_hex(value).ok_or_else(|| {
        ApiError::bad_request(
            "invalid_ciphertext_hash",
            "ciphertext hash must be 64 lowercase hexadecimal characters",
        )
    })
}

fn parse_ciphertext_sha256_header(headers: &HeaderMap) -> Result<Option<[u8; 32]>, ApiError> {
    let Some(value) = headers.get(CIPHERTEXT_SHA256_HEADER) else {
        return Ok(None);
    };
    value
        .to_str()
        .ok()
        .and_then(parse_sha256_hex)
        .map(Some)
        .ok_or_else(|| {
            ApiError::bad_request(
                "invalid_ciphertext_hash",
                "X-Syna-Ciphertext-SHA256 must be 64 lowercase hexadecimal characters",
            )
        })
}

fn merge_ciphertext_hash(
    reserved: Option<[u8; 32]>,
    supplied: Option<[u8; 32]>,
) -> Result<Option<[u8; 32]>, ApiError> {
    match (reserved, supplied) {
        (Some(reserved), Some(supplied)) if reserved != supplied => Err(ApiError::new(
            StatusCode::CONFLICT,
            "ciphertext_hash_mismatch",
            "request ciphertext hash does not match the reservation",
        )),
        (reserved, supplied) => Ok(reserved.or(supplied)),
    }
}

fn parse_content_length(headers: &HeaderMap) -> Result<Option<u64>, ApiError> {
    let Some(value) = headers.get(CONTENT_LENGTH) else {
        return Ok(None);
    };
    value
        .to_str()
        .ok()
        .and_then(|value| value.parse::<u64>().ok())
        .map(Some)
        .ok_or_else(|| ApiError::bad_request("invalid_content_length", "invalid Content-Length"))
}

fn parse_chunk_sha256_header(headers: &HeaderMap) -> Result<[u8; 32], ApiError> {
    let value = headers.get(CHUNK_SHA256_HEADER).ok_or_else(|| {
        ApiError::bad_request("invalid_request", "missing X-Syna-Chunk-SHA256 header")
    })?;
    value
        .to_str()
        .ok()
        .and_then(parse_sha256_hex)
        .ok_or_else(|| {
            ApiError::bad_request(
                "invalid_chunk_sha256",
                "X-Syna-Chunk-SHA256 must be 64 lowercase hexadecimal characters",
            )
        })
}

fn decode_upload_token(encoded: &str) -> Result<[u8; 32], ApiError> {
    let token = URL_SAFE_NO_PAD
        .decode(encoded)
        .map_err(|_| invalid_upload_token())?;
    token.try_into().map_err(|_| invalid_upload_token())
}

fn parse_upload_token(headers: &HeaderMap) -> Result<[u8; 32], ApiError> {
    let authorization = headers
        .get(AUTHORIZATION)
        .map(|value| {
            value
                .to_str()
                .map_err(|_| ApiError::unauthorized("invalid authorization header"))
        })
        .transpose()?;
    let header_token = headers
        .get(UPLOAD_TOKEN_HEADER)
        .map(|value| value.to_str().map_err(|_| invalid_upload_token()))
        .transpose()?;

    match (authorization, header_token) {
        (None, None) => Err(ApiError::unauthorized("missing blob upload token")),
        (Some(value), header_token) => {
            let encoded = value
                .strip_prefix("Blob ")
                .ok_or_else(|| ApiError::unauthorized("invalid authorization scheme"))?;
            let token = decode_upload_token(encoded)?;
            if let Some(header_token) = header_token
                && decode_upload_token(header_token)? != token
            {
                return Err(invalid_upload_token());
            }
            Ok(token)
        }
        (None, Some(header_token)) => decode_upload_token(header_token),
    }
}

enum UploadAuth {
    Owner(SynaId),
    UploadToken([u8; 32]),
}

fn parse_status_auth(state: &AppState, headers: &HeaderMap) -> Result<UploadAuth, ApiError> {
    if let Some(value) = headers.get(AUTHORIZATION) {
        let value = value
            .to_str()
            .map_err(|_| ApiError::unauthorized("invalid authorization header"))?;
        if let Some(encoded) = value.strip_prefix("Blob ") {
            let token = decode_upload_token(encoded)?;
            if let Some(header_token) = headers.get(UPLOAD_TOKEN_HEADER) {
                let header_token = header_token.to_str().map_err(|_| invalid_upload_token())?;
                if decode_upload_token(header_token)? != token {
                    return Err(invalid_upload_token());
                }
            }
            return Ok(UploadAuth::UploadToken(token));
        }
        return Ok(UploadAuth::Owner(authenticate_bearer(state, headers)?));
    }
    if let Some(value) = headers.get(UPLOAD_TOKEN_HEADER) {
        let encoded = value.to_str().map_err(|_| invalid_upload_token())?;
        return Ok(UploadAuth::UploadToken(decode_upload_token(encoded)?));
    }
    Err(ApiError::unauthorized("missing blob upload token"))
}

fn check_status_auth(upload: &BlobUpload, auth: &UploadAuth) -> Result<(), ApiError> {
    match auth {
        UploadAuth::Owner(caller) if *caller == upload.owner => Ok(()),
        UploadAuth::Owner(_) => Err(ApiError::forbidden("caller does not own the blob")),
        UploadAuth::UploadToken(token) if crypto::sha256(token) == upload.upload_token_hash => {
            Ok(())
        }
        UploadAuth::UploadToken(_) => Err(invalid_upload_token()),
    }
}

fn invalid_upload_token() -> ApiError {
    ApiError::new(
        StatusCode::FORBIDDEN,
        "invalid_upload_token",
        "invalid upload token",
    )
}

fn ensure_reserved(upload: &BlobUpload, now: u64) -> Result<(), ApiError> {
    if upload.state == "committed" {
        return Err(ApiError::new(
            StatusCode::CONFLICT,
            "blob_already_committed",
            "blob is already committed",
        ));
    }
    if upload.expires_at <= now {
        return Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "not_found",
            "blob reservation expired",
        ));
    }
    Ok(())
}

fn load_upload(state: &AppState, blob_id_hex: &str) -> Result<BlobUpload, ApiError> {
    let db = state.db()?;
    store::blob_upload(&db, blob_id_hex)
        .map_err(ApiError::from_store)?
        .ok_or_else(|| ApiError::new(StatusCode::NOT_FOUND, "not_found", "blob not found"))
}

fn chunk_metadata(upload: &BlobUpload) -> Result<(u32, u32), ApiError> {
    match (upload.chunk_size, upload.chunk_count) {
        (Some(chunk_size), Some(chunk_count)) => Ok((chunk_count, chunk_size)),
        _ => Err(ApiError::new(
            StatusCode::CONFLICT,
            "chunked_upload_not_reserved",
            "this reservation was not created for chunked upload",
        )),
    }
}

fn expected_chunk_size(upload: &BlobUpload, index: u32) -> Result<u64, ApiError> {
    let (chunk_count, chunk_size) = chunk_metadata(upload)?;
    if index >= chunk_count {
        return Err(ApiError::bad_request(
            "invalid_chunk_index",
            format!("chunk index must be less than {chunk_count}"),
        ));
    }
    let full = u64::from(chunk_size) + CHUNK_TAG_BYTES;
    if u64::from(index) + 1 < u64::from(chunk_count) {
        return Ok(full);
    }
    upload
        .ciphertext_size
        .checked_sub(u64::from(chunk_count - 1) * full)
        .filter(|size| *size > CHUNK_TAG_BYTES)
        .ok_or_else(|| ApiError::internal("blob chunk metadata is inconsistent"))
}

fn missing_chunks(chunks: &[StoredBlobChunk], chunk_count: u32) -> Vec<u32> {
    let mut present = vec![false; chunk_count as usize];
    for chunk in chunks {
        if let Some(slot) = present.get_mut(chunk.index as usize) {
            *slot = true;
        }
    }
    present
        .into_iter()
        .enumerate()
        .filter_map(|(index, present)| (!present).then_some(index as u32))
        .collect()
}

fn missing_chunks_error(missing: &[u32]) -> ApiError {
    let shown = missing
        .iter()
        .take(16)
        .map(u32::to_string)
        .collect::<Vec<_>>()
        .join(", ");
    let suffix = if missing.len() > 16 { ", ..." } else { "" };
    ApiError::new(
        StatusCode::CONFLICT,
        "missing_chunks",
        format!(
            "upload is missing {} chunk(s): {shown}{suffix}",
            missing.len()
        ),
    )
}

fn chunk_conflict(index: u32) -> ApiError {
    ApiError::new(
        StatusCode::CONFLICT,
        "chunk_conflict",
        format!("chunk {index} was already uploaded with different bytes"),
    )
}

fn chunk_data_mismatch_error(index: u32) -> ApiError {
    ApiError::new(
        StatusCode::CONFLICT,
        "chunk_data_mismatch",
        format!("stored chunk {index} does not match its recorded SHA-256"),
    )
}

fn ciphertext_hash_mismatch_error() -> ApiError {
    ApiError::new(
        StatusCode::CONFLICT,
        "ciphertext_hash_mismatch",
        "assembled ciphertext does not match the recorded SHA-256",
    )
}

fn size_mismatch_error() -> ApiError {
    ApiError::bad_request(
        "size_mismatch",
        "ciphertext length does not match the reservation",
    )
}

fn ensure_legacy_upload_size(upload: &BlobUpload) -> Result<(), ApiError> {
    if upload.ciphertext_size > MAX_LEGACY_BLOB_BYTES {
        return Err(ApiError::new(
            StatusCode::PAYLOAD_TOO_LARGE,
            "chunked_upload_required",
            "legacy single-PUT uploads are limited to 16 MiB; use chunked upload",
        ));
    }
    Ok(())
}

fn validate_chunk_body(
    body: &[u8],
    index: u32,
    expected_size: u64,
    expected_sha256: &[u8; 32],
) -> Result<(), ApiError> {
    if body.len() as u64 != expected_size {
        return Err(ApiError::bad_request(
            "chunk_size_mismatch",
            format!("chunk {index} must be exactly {expected_size} ciphertext bytes"),
        ));
    }
    if crypto::sha256(body) != *expected_sha256 {
        return Err(ApiError::bad_request(
            "chunk_sha256_mismatch",
            "X-Syna-Chunk-SHA256 does not match the chunk body",
        ));
    }
    Ok(())
}

fn restrict_private_directory(path: &FsPath) {
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o700));
    }
    #[cfg(not(unix))]
    {
        let _ = path;
    }
}

fn restrict_private_file(path: &FsPath) {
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

fn blob_path(directory: &FsPath, id: &[u8; 16]) -> PathBuf {
    directory.join(hex_encode(id))
}

fn blob_part_dir(directory: &FsPath, id: &[u8; 16]) -> PathBuf {
    directory.join(format!("{}.part", hex_encode(id)))
}

/// Removes every file a blob can own: the final ciphertext, the chunk
/// directory, and legacy stream temporary files named `.<blob_id>.*.tmp`.
///
/// All paths are rebuilt from the parsed 16-byte ID, and the temporary scan
/// only considers direct children of the configured blob directory, so no
/// caller-controlled path segment reaches the filesystem.
async fn remove_blob_files(directory: &FsPath, id: &[u8; 16]) {
    let _ = tokio::fs::remove_file(blob_path(directory, id)).await;
    remove_partial_dir(directory, id).await;
    remove_blob_temp_files(directory, id).await;
}

async fn remove_blob_temp_files(directory: &FsPath, id: &[u8; 16]) {
    let prefix = format!(".{}.", hex_encode(id));
    let mut entries = match tokio::fs::read_dir(directory).await {
        Ok(entries) => entries,
        Err(_) => return,
    };
    let mut examined = 0_usize;
    while examined < MAX_BLOB_TEMP_SCAN_ENTRIES {
        let entry = match entries.next_entry().await {
            Ok(Some(entry)) => entry,
            _ => break,
        };
        examined = examined.saturating_add(1);
        let name = entry.file_name();
        let Some(name) = name.to_str() else {
            continue;
        };
        if !name.starts_with(&prefix) || !name.ends_with(".tmp") {
            continue;
        }
        let path = entry.path();
        if path.parent() != Some(directory) {
            continue;
        }
        if let Err(error) = tokio::fs::remove_file(&path).await
            && error.kind() != std::io::ErrorKind::NotFound
        {
            tracing::debug!(
                blob = %log_id(&hex_encode(id)),
                %error,
                "failed to remove blob temporary file"
            );
        }
    }
}

async fn remove_partial_dir(directory: &FsPath, id: &[u8; 16]) {
    let part_dir = blob_part_dir(directory, id);
    if let Err(error) = tokio::fs::remove_dir_all(&part_dir).await
        && error.kind() != std::io::ErrorKind::NotFound
    {
        tracing::debug!(
            blob = %log_id(&hex_encode(id)),
            %error,
            "failed to remove blob chunk directory"
        );
    }
}

/// Streams a legacy PUT body into a bounded temporary file.
///
/// Only one body frame is in memory at a time, and the stream stops as soon as
/// it exceeds the reserved size. On any failure the temporary file is removed.
async fn write_blob_stream(
    directory: &FsPath,
    id: &[u8; 16],
    body: Body,
    expected_size: u64,
    expected_hash: Option<[u8; 32]>,
) -> Result<(), ApiError> {
    let final_path = blob_path(directory, id);
    let nonce =
        crypto::random_bytes::<16>().map_err(|_| ApiError::internal("random source failed"))?;
    let temp_path = directory.join(format!(".{}.{}.tmp", hex_encode(id), hex_encode(&nonce)));
    let mut file = tokio::fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(&temp_path)
        .await
        .map_err(|_| ApiError::internal("cannot create blob temporary file"))?;
    restrict_private_file(&temp_path);
    let write_result = async {
        let mut stream = body.into_data_stream();
        let mut hasher = Sha256::new();
        let mut total = 0_u64;
        while let Some(frame) = stream.next().await {
            let frame = frame
                .map_err(|_| ApiError::bad_request("invalid_body", "cannot read request body"))?;
            if frame.is_empty() {
                continue;
            }
            total = total
                .checked_add(frame.len() as u64)
                .ok_or_else(size_mismatch_error)?;
            if total > expected_size {
                return Err(size_mismatch_error());
            }
            hasher.update(&frame);
            file.write_all(&frame)
                .await
                .map_err(|_| ApiError::internal("cannot store blob"))?;
        }
        if total != expected_size {
            return Err(size_mismatch_error());
        }
        if let Some(expected) = expected_hash {
            let digest: [u8; 32] = hasher.finalize().into();
            if digest != expected {
                return Err(ciphertext_hash_mismatch_error());
            }
        }
        file.sync_all()
            .await
            .map_err(|_| ApiError::internal("cannot sync blob"))
    }
    .await;
    drop(file);
    if let Err(error) = write_result {
        let _ = tokio::fs::remove_file(&temp_path).await;
        return Err(error);
    }
    if let Err(error) = tokio::fs::rename(&temp_path, &final_path).await {
        let _ = tokio::fs::remove_file(&temp_path).await;
        return Err(ApiError::internal(format!("cannot store blob: {error}")));
    }
    restrict_private_file(&final_path);
    Ok(())
}

async fn write_chunk_file(
    directory: &FsPath,
    id: &[u8; 16],
    index: u32,
    bytes: &[u8],
) -> Result<(), ApiError> {
    let part_dir = blob_part_dir(directory, id);
    tokio::fs::create_dir_all(&part_dir)
        .await
        .map_err(|_| ApiError::internal("cannot create blob chunk directory"))?;
    restrict_private_directory(&part_dir);
    let nonce =
        crypto::random_bytes::<16>().map_err(|_| ApiError::internal("random source failed"))?;
    let temp_path = part_dir.join(format!(".{index}.{}.tmp", hex_encode(&nonce)));
    let final_path = part_dir.join(index.to_string());
    let mut file = tokio::fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(&temp_path)
        .await
        .map_err(|_| ApiError::internal("cannot create blob chunk file"))?;
    restrict_private_file(&temp_path);
    let write_result = async {
        file.write_all(bytes).await?;
        file.sync_all().await
    }
    .await;
    drop(file);
    let result = match write_result {
        Ok(()) => tokio::fs::rename(&temp_path, &final_path).await,
        Err(error) => Err(error),
    };
    if let Err(error) = result {
        let _ = tokio::fs::remove_file(&temp_path).await;
        return Err(ApiError::internal(format!(
            "cannot store blob chunk: {error}"
        )));
    }
    restrict_private_file(&final_path);
    Ok(())
}

/// Reads an existing chunk file and checks both its exact size and SHA-256.
async fn chunk_file_matches(
    directory: &FsPath,
    id: &[u8; 16],
    index: u32,
    expected: &StoredBlobChunk,
) -> bool {
    let chunk_path = blob_part_dir(directory, id).join(index.to_string());
    let Ok(mut file) = tokio::fs::File::open(&chunk_path).await else {
        return false;
    };
    if file.metadata().await.map(|metadata| metadata.len()).ok() != Some(expected.size) {
        return false;
    }
    let mut hasher = Sha256::new();
    let mut buffer = vec![0_u8; 64 * 1024];
    loop {
        match file.read(&mut buffer).await {
            Ok(0) => break,
            Ok(read) => hasher.update(&buffer[..read]),
            Err(_) => return false,
        }
    }
    let digest: [u8; 32] = hasher.finalize().into();
    digest == expected.sha256
}

enum AssemblyError {
    Api(ApiError),
    MissingChunk(u32),
    ChunkMismatch(u32),
    CiphertextHashMismatch,
}

impl From<ApiError> for AssemblyError {
    fn from(error: ApiError) -> Self {
        Self::Api(error)
    }
}

async fn write_assembled_blob(
    state: &AppState,
    id: &[u8; 16],
    upload: &BlobUpload,
    chunks: &[StoredBlobChunk],
    expected_ciphertext_hash: Option<[u8; 32]>,
) -> Result<PathBuf, AssemblyError> {
    let part_dir = blob_part_dir(&state.blob_dir, id);
    tokio::fs::create_dir_all(&part_dir)
        .await
        .map_err(|_| ApiError::internal("cannot create blob chunk directory"))?;
    restrict_private_directory(&part_dir);
    let nonce =
        crypto::random_bytes::<16>().map_err(|_| ApiError::internal("random source failed"))?;
    let temp_path = part_dir.join(format!(".complete.{}.tmp", hex_encode(&nonce)));
    let mut output = tokio::fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(&temp_path)
        .await
        .map_err(|_| ApiError::internal("cannot create blob temporary file"))?;
    restrict_private_file(&temp_path);

    let result = async {
        let mut buffer = vec![0_u8; 64 * 1024];
        let mut total = 0_u64;
        let mut whole_hasher = expected_ciphertext_hash.map(|_| Sha256::new());
        for chunk in chunks {
            let chunk_path = part_dir.join(chunk.index.to_string());
            let mut input = match tokio::fs::File::open(&chunk_path).await {
                Ok(file) => file,
                Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                    return Err(AssemblyError::MissingChunk(chunk.index));
                }
                Err(_) => {
                    return Err(ApiError::internal("blob chunk data is unavailable").into());
                }
            };
            let mut chunk_total = 0_u64;
            let mut chunk_hasher = Sha256::new();
            loop {
                let read = input.read(&mut buffer).await.map_err(|_| {
                    AssemblyError::from(ApiError::internal("blob chunk data is unavailable"))
                })?;
                if read == 0 {
                    break;
                }
                chunk_total = chunk_total.saturating_add(read as u64);
                total = total.saturating_add(read as u64);
                if chunk_total > chunk.size {
                    return Err(AssemblyError::ChunkMismatch(chunk.index));
                }
                chunk_hasher.update(&buffer[..read]);
                if let Some(hasher) = whole_hasher.as_mut() {
                    hasher.update(&buffer[..read]);
                }
                output
                    .write_all(&buffer[..read])
                    .await
                    .map_err(|_| ApiError::internal("cannot write assembled blob"))?;
            }
            if chunk_total != chunk.size {
                return Err(AssemblyError::ChunkMismatch(chunk.index));
            }
            let chunk_digest: [u8; 32] = chunk_hasher.finalize().into();
            if chunk_digest != chunk.sha256 {
                return Err(AssemblyError::ChunkMismatch(chunk.index));
            }
        }
        if total != upload.ciphertext_size {
            return Err(ApiError::new(
                StatusCode::CONFLICT,
                "size_mismatch",
                "assembled ciphertext size does not match the reservation",
            )
            .into());
        }
        if let (Some(expected), Some(hasher)) = (expected_ciphertext_hash, whole_hasher) {
            let digest: [u8; 32] = hasher.finalize().into();
            if digest != expected {
                return Err(AssemblyError::CiphertextHashMismatch);
            }
        }
        output
            .sync_all()
            .await
            .map_err(|_| ApiError::internal("cannot sync assembled blob"))?;
        Ok::<(), AssemblyError>(())
    }
    .await;
    drop(output);
    if let Err(error) = result {
        let _ = tokio::fs::remove_file(&temp_path).await;
        return Err(error);
    }
    Ok(temp_path)
}

/// Removes one corrupted chunk file and its row so status and retry both see
/// it as missing. The metadata row is dropped even if the file was already gone.
async fn quarantine_chunk(state: &AppState, id: &[u8; 16], id_hex: &str, index: u32) {
    let path = blob_part_dir(&state.blob_dir, id).join(index.to_string());
    if let Err(error) = tokio::fs::remove_file(&path).await
        && error.kind() != std::io::ErrorKind::NotFound
    {
        tracing::warn!(
            blob = %log_id(id_hex),
            chunk_index = index,
            %error,
            "cannot remove corrupt chunk"
        );
    }
    if let Ok(db) = state.db()
        && let Err(error) = store::delete_blob_chunk(&db, id_hex, index)
    {
        tracing::warn!(
            blob = %log_id(id_hex),
            chunk_index = index,
            %error,
            "cannot clear corrupt chunk row"
        );
    }
}

/// Drops every chunk row and file after a reservation-level whole-hash
/// mismatch, so the uploader can retry from scratch.
async fn discard_chunks(state: &AppState, id: &[u8; 16], id_hex: &str) {
    remove_partial_dir(&state.blob_dir, id).await;
    if let Ok(db) = state.db()
        && let Err(error) = store::delete_blob_chunks(&db, id_hex)
    {
        tracing::warn!(
            blob = %log_id(id_hex),
            %error,
            "cannot clear blob chunks"
        );
    }
}

fn parse_range(headers: &HeaderMap, total: u64) -> Result<Option<(u64, u64)>, ()> {
    let Some(value) = headers.get(RANGE) else {
        return Ok(None);
    };
    let value = value.to_str().map_err(|_| ())?;
    let spec = value.strip_prefix("bytes=").ok_or(())?;
    if spec.is_empty() || spec.contains(',') {
        return Err(());
    }
    let (start, end) = spec.split_once('-').ok_or(())?;
    if start.is_empty() {
        let suffix = end.parse::<u64>().map_err(|_| ())?;
        if suffix == 0 || total == 0 {
            return Err(());
        }
        let length = suffix.min(total);
        return Ok(Some((total - length, total - 1)));
    }
    let start = start.parse::<u64>().map_err(|_| ())?;
    if start >= total {
        return Err(());
    }
    let end = if end.is_empty() {
        total - 1
    } else {
        let end = end.parse::<u64>().map_err(|_| ())?;
        if end < start {
            return Err(());
        }
        end.min(total - 1)
    };
    Ok(Some((start, end)))
}

fn range_not_satisfiable(total: u64) -> Response {
    let mut response = ApiError::new(
        StatusCode::RANGE_NOT_SATISFIABLE,
        "invalid_range",
        "requested byte range is not satisfiable",
    )
    .into_response();
    let headers = response.headers_mut();
    headers.insert(ACCEPT_RANGES, HeaderValue::from_static("bytes"));
    headers.insert(CONTENT_RANGE, header_value(&format!("bytes */{total}")));
    response
}

fn header_value(value: &str) -> HeaderValue {
    HeaderValue::from_str(value).expect("numeric HTTP header value")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn blob_ids_are_strict_lowercase_hex() {
        assert_eq!(
            parse_blob_id("000102030405060708090a0b0c0d0e0f").unwrap(),
            [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15]
        );
        for invalid in [
            "",
            "000102030405060708090a0b0c0d0e0",
            "000102030405060708090a0b0c0d0e0f0",
            "000102030405060708090A0b0c0d0e0f",
            "../../../../../../../../../../etc/passwd",
        ] {
            assert!(
                parse_blob_id(invalid).is_err(),
                "{invalid} must be rejected"
            );
        }
    }

    #[test]
    fn chunk_metadata_must_fit_the_ciphertext_size() {
        let full = u64::from(CHUNK_PLAINTEXT_BYTES) + CHUNK_TAG_BYTES;
        let (size, count) =
            validate_chunk_metadata(full, Some(CHUNK_PLAINTEXT_BYTES), Some(1)).unwrap();
        assert_eq!(size, Some(CHUNK_PLAINTEXT_BYTES));
        assert_eq!(count, Some(1));
        assert!(
            validate_chunk_metadata(1, Some(CHUNK_PLAINTEXT_BYTES), Some(1)).is_err(),
            "one chunk needs at least a tag plus one plaintext byte"
        );
        assert!(
            validate_chunk_metadata(full * 2 + 1, Some(CHUNK_PLAINTEXT_BYTES), Some(2)).is_err(),
            "two chunks cannot exceed two full ciphertext chunks"
        );
        assert!(
            validate_chunk_metadata(full, Some(CHUNK_PLAINTEXT_BYTES), None).is_err(),
            "chunk size and count must be supplied together"
        );
    }

    #[test]
    fn range_parser_accepts_open_ended_and_bounded_forms() {
        assert_eq!(parse_range(&HeaderMap::new(), 10).unwrap(), None);
        let mut headers = HeaderMap::new();
        headers.insert(RANGE, HeaderValue::from_static("bytes=3-"));
        assert_eq!(parse_range(&headers, 10).unwrap(), Some((3, 9)));
        headers.insert(RANGE, HeaderValue::from_static("bytes=3-5"));
        assert_eq!(parse_range(&headers, 10).unwrap(), Some((3, 5)));
        headers.insert(RANGE, HeaderValue::from_static("bytes=-4"));
        assert_eq!(parse_range(&headers, 10).unwrap(), Some((6, 9)));
        headers.insert(RANGE, HeaderValue::from_static("bytes=10-"));
        assert!(parse_range(&headers, 10).is_err());
        headers.insert(RANGE, HeaderValue::from_static("bytes=5-3"));
        assert!(parse_range(&headers, 10).is_err());
        headers.insert(RANGE, HeaderValue::from_static("bytes=0-1,3-4"));
        assert!(parse_range(&headers, 10).is_err());
    }

    #[test]
    fn expected_chunk_sizes_include_the_last_partial_chunk() {
        let upload = BlobUpload {
            owner: SynaId::from_bytes([0; 16]),
            ciphertext_size: 262160 + 12345,
            upload_token_hash: [0; 32],
            state: "reserved".to_owned(),
            expires_at: u64::MAX,
            chunk_size: Some(CHUNK_PLAINTEXT_BYTES),
            chunk_count: Some(2),
            completed: false,
            ciphertext_hash: None,
        };
        assert_eq!(expected_chunk_size(&upload, 0).unwrap(), 262160);
        assert_eq!(expected_chunk_size(&upload, 1).unwrap(), 12345);
        assert!(expected_chunk_size(&upload, 2).is_err());
    }
}
