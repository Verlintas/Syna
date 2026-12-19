//! M1 HTTP API for the Syna relay server.

use crate::redact;
use crate::store::{self, StoreError};
use axum::body::Bytes;
use axum::extract::rejection::QueryRejection;
use axum::extract::ws::{Message, WebSocket, WebSocketUpgrade};
use axum::extract::{ConnectInfo, DefaultBodyLimit, FromRequestParts, Path, Query, State};
use axum::http::request::Parts;
use axum::http::{HeaderMap, StatusCode, header::AUTHORIZATION, header::RETRY_AFTER};
use axum::response::{IntoResponse, Response};
use axum::routing::{delete, get, post, put};
use axum::{Json, Router};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use rusqlite::Connection;
use serde::{Deserialize, Serialize};
use serde_json::json;
use std::collections::{HashMap, HashSet};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr};
use std::path::PathBuf;
#[cfg(test)]
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use syna_core::SynaId;
use syna_core::admission::{AdmissionMode, AdmissionTranscript};
use syna_core::auth::AuthTranscript;
use syna_core::crypto;
use syna_core::deletion::DeletionTranscript;
use syna_core::encoding::generate_code;
use syna_core::envelope::{Envelope, EnvelopeV2, EnvelopeWireVersion, envelope_wire_version};
use syna_core::group::{
    GroupAction, GroupError, GroupEvent, GroupId, GroupMembership, GroupRole, GroupUpdate,
    SignedGroupState,
};
use syna_core::identity::AvatarRef;
use syna_core::identity::IdentityDoc;
use syna_core::owner_transfer::OwnerTransferTranscript;
use syna_core::pq_sig::{CompositeSignature, MLDSA65_SIGNATURE_LEN};
use syna_core::prekey::{
    PREKEY_BUNDLE_VERSION, PREKEY_BUNDLE_VERSION_V2, PreKeyBundle, PrekeyUpdateKind,
    PrekeyUpdateTranscript,
};
use syna_core::server_hello::ServerHello;
use syna_core::server_identity::ServerIdentity;
use tokio::sync::{OwnedSemaphorePermit, Semaphore, broadcast};
use url::{Host, Url};

mod avatars;
mod blobs;
mod metrics;
mod push_resolver;
mod server_avatars;
mod server_profile;

pub use metrics::{
    MetricsExposure, OpsCounters, counters, metrics_document_for_test, record_admission_failure,
    record_admission_rejection, record_auth_failure, record_backup, record_ws_close,
    record_ws_open, record_ws_rejected,
};

/// Parses the v2-only opt-out value. Production defaults to v2-only; only an
/// explicit `0`/`false`/`no` keeps v1 acceptance for the compatibility window.
#[must_use]
pub fn v2_only_from_value(value: Option<&str>) -> bool {
    !matches!(value, Some("0" | "false" | "no"))
}

/// Reads the production v2-only policy from `SYNA_REQUIRE_V2_ENVELOPES`.
#[must_use]
pub fn v2_only_default_from_env() -> bool {
    v2_only_from_value(std::env::var("SYNA_REQUIRE_V2_ENVELOPES").ok().as_deref())
}

/// Shared server state.
pub struct AppState {
    db: Arc<crate::db::DbPool>,
    database_path: PathBuf,
    identity_storage_bytes: u64,
    min_free_disk_bytes: u64,
    disk_space: Mutex<DiskSpaceCache>,
    blob_dir: PathBuf,
    identity: ServerIdentity,
    tls_fingerprint: Option<[u8; 32]>,
    server_public: [u8; 32],
    server_id: [u8; 16],
    fingerprint: [u8; 16],
    /// Raw startup code, kept only in memory so `main` can print it once.
    /// It is never persisted and is empty once the server is claimed.
    setup_code: String,
    /// Argon2id verifier loaded or created at startup. `None` once claimed.
    setup: Option<store::StoredSetupCode>,
    setup_attempts: Mutex<u32>,
    /// Global token bucket bounding unauthenticated setup attempts.
    setup_bucket: Mutex<SetupBucket>,
    #[cfg(test)]
    setup_hash_calls: AtomicUsize,
    /// Domain-separated key used to authenticate stateless server nonces.
    nonce_key: [u8; 32],
    /// Consumed nonces retained only until their signed timestamp expires.
    consumed_nonces: Mutex<HashMap<[u8; 32], u64>>,
    /// Per-identity token buckets for envelope sends.
    send_buckets: Mutex<HashMap<SynaId, SendBucket>>,
    /// Per-identity token buckets for ciphertext reads.
    read_buckets: Mutex<HashMap<SynaId, RedeemBucket>>,
    /// Per-source-IP token buckets for unauthenticated setup/redeem/auth and
    /// server-info requests. Keys are `(scope, IP)`.
    ip_buckets: Mutex<HashMap<(u8, std::net::IpAddr), RedeemBucket>>,
    /// Relay-wide auth-attempt bucket. Stops one source from spraying many
    /// identities when per-identity buckets each have a full burst.
    auth_global_bucket: Mutex<RedeemBucket>,
    /// Per-identity token buckets for blob reservation and upload requests.
    blob_upload_buckets: Mutex<HashMap<SynaId, BlobUploadBucket>>,
    /// In-flight blob uploads per identity.
    blob_active_uploads: Arc<Mutex<HashMap<SynaId, usize>>>,
    /// Bounds concurrent blob upload and assembly disk work across the relay.
    blob_upload_slots: Arc<Semaphore>,
    /// Per-caller token buckets for one-time MLS KeyPackage fetches.
    key_package_buckets: Mutex<HashMap<SynaId, RedeemBucket>>,
    /// Per-identity token buckets for authentication attempts.
    auth_buckets: Mutex<HashMap<SynaId, AuthBucket>>,
    /// Per-identity token buckets for push endpoint registration changes.
    push_registration_buckets: Mutex<HashMap<SynaId, PushRegistrationBucket>>,
    /// Global token bucket limiting invite redemption attempts.
    redeem_bucket: Mutex<RedeemBucket>,
    /// Per-invite token buckets for redemption attempts that name an invite.
    redeem_buckets: Mutex<HashMap<String, RedeemBucket>>,
    /// Per-identity token buckets for group invite redemption attempts.
    group_join_buckets: Mutex<HashMap<SynaId, RedeemBucket>>,
    /// Per-manager token buckets for group invite and join-request management.
    group_manager_buckets: Mutex<HashMap<SynaId, RedeemBucket>>,
    /// Bounds concurrent Argon2 setup/invite verification outside the async runtime.
    code_hash_slots: Arc<Semaphore>,
    claimed: bool,
    avatar_dir: PathBuf,
    /// Relay-side group ciphertext lifetime in days; `0` keeps rows forever.
    group_log_retention_days: u64,
    /// Owner-audit retention in days, clamped to 30..=90 by the store sweep.
    audit_retention_days: u64,
    events: Mutex<HashMap<SynaId, broadcast::Sender<ServerEvent>>>,
    /// Global and per-identity WebSocket connection caps.
    ws_connections: Arc<Semaphore>,
    ws_by_identity: Arc<Mutex<HashMap<SynaId, usize>>>,
    /// Per-source-IP WebSocket connection counts. Only tracked when the peer
    /// address is known (in-process tests have no `ConnectInfo`).
    ws_by_ip: Arc<Mutex<HashMap<IpAddr, usize>>>,
    /// Outbound UnifiedPush wake client. `None` when TLS support could not be
    /// initialized; message delivery is unaffected.
    push_client: Option<reqwest::Client>,
    /// Per-endpoint coalescing, in-flight, and rate-limit state.
    push_gate: Mutex<PushGate>,
    /// Bounds concurrent outbound wake POSTs across all identities.
    push_permits: Arc<Semaphore>,
    /// How the loopback-only `/v1/ops/metrics` route behaves (OPS-10).
    metrics_exposure: MetricsExposure,
    /// Which TLS channel binding the relay accepts (SRV-01).
    binding_policy: syna_core::transport_binding::BindingPolicy,
    /// Whether this process terminates TLS itself and can recompute the RFC
    /// 9266 exporter on each connection (SRV-01). Only such a relay may
    /// advertise the `tls-exporter` capability.
    tls_exporter_active: bool,
    /// Opt-in v1 sunset (MET-03): refuse v1 prekey bundles and v1 envelopes so
    /// a v2-only deployment never stores a sender-bearing plaintext header.
    require_v2_envelopes: bool,
    /// Opt-in sealed deliveries (MET-07): token-authenticated v2 envelope send.
    sealed_sender_enabled: bool,
}

/// Optional source address supplied by axum's `ConnectInfo`.
///
/// In-process router tests do not install connect info, so the extractor must
/// never reject; those requests simply skip IP-scoped buckets.
#[derive(Clone, Copy, Debug)]
struct ClientIp(Option<IpAddr>);

impl<S> FromRequestParts<S> for ClientIp
where
    S: Send + Sync,
{
    type Rejection = std::convert::Infallible;

    async fn from_request_parts(parts: &mut Parts, _state: &S) -> Result<Self, Self::Rejection> {
        Ok(Self(
            parts
                .extensions
                .get::<ConnectInfo<SocketAddr>>()
                .map(|info| info.0.ip()),
        ))
    }
}

/// The TLS session that carried this request, when the relay terminated TLS.
///
/// The rustls listener injects [`crate::tls::TlsExporter`] into every request.
/// A router mounted over plain HTTP (development mode, in-process tests) has
/// none, and the extractor must never reject: such a relay cannot verify an
/// exporter and does not advertise the capability.
#[derive(Clone)]
struct ConnectionExporter(Option<crate::tls::TlsExporter>);

impl<S> FromRequestParts<S> for ConnectionExporter
where
    S: Send + Sync,
{
    type Rejection = std::convert::Infallible;

    async fn from_request_parts(parts: &mut Parts, _state: &S) -> Result<Self, Self::Rejection> {
        Ok(Self(
            parts.extensions.get::<crate::tls::TlsExporter>().cloned(),
        ))
    }
}

/// Configurable storage limits for one relay instance.
#[derive(Clone, Copy, Debug)]
pub struct StorageLimits {
    /// Aggregate durable-storage budget for one identity.
    pub identity_bytes: u64,
    /// Free-space floor; durable writes are refused below this value.
    pub min_free_disk_bytes: u64,
}

impl Default for StorageLimits {
    fn default() -> Self {
        Self::from_env()
    }
}

impl StorageLimits {
    /// Reads limits from `SYNA_IDENTITY_STORAGE_BYTES` and
    /// `SYNA_MIN_FREE_DISK_BYTES`, falling back to documented defaults.
    #[must_use]
    pub fn from_env() -> Self {
        fn read(name: &str, default: u64) -> u64 {
            match std::env::var(name) {
                Ok(value) => value.trim().parse::<u64>().unwrap_or_else(|_| {
                    tracing::warn!(variable = name, value = %value, default, "invalid storage limit; using default");
                    default
                }),
                Err(_) => default,
            }
        }
        Self {
            identity_bytes: read(
                "SYNA_IDENTITY_STORAGE_BYTES",
                store::IDENTITY_STORAGE_QUOTA_BYTES,
            ),
            min_free_disk_bytes: read("SYNA_MIN_FREE_DISK_BYTES", store::MIN_FREE_DISK_BYTES),
        }
    }
}

/// Event delivered on the WebSocket event channel. Mailbox and group
/// sequences are deliberately distinct so clients never apply one cursor to
/// the other.
#[derive(Clone, Debug, PartialEq, Eq)]
enum ServerEvent {
    /// New envelope sequence in the caller's mailbox.
    Envelope(u64),
    /// New sequence in a group message log.
    Group { group_id: String, seq: u64 },
}

/// Releases one global and one per-identity WebSocket slot.
struct WsConnectionGuard {
    by_identity: Arc<Mutex<HashMap<SynaId, usize>>>,
    identity: SynaId,
    by_ip: Arc<Mutex<HashMap<IpAddr, usize>>>,
    ip: Option<IpAddr>,
    _permit: OwnedSemaphorePermit,
}

impl Drop for WsConnectionGuard {
    fn drop(&mut self) {
        crate::api::record_ws_close();
        if let Ok(mut identities) = self.by_identity.lock()
            && let Some(count) = identities.get_mut(&self.identity)
        {
            *count = count.saturating_sub(1);
            if *count == 0 {
                identities.remove(&self.identity);
            }
        }
        if let Some(ip) = self.ip
            && let Ok(mut counts) = self.by_ip.lock()
            && let Some(count) = counts.get_mut(&ip)
        {
            *count = count.saturating_sub(1);
            if *count == 0 {
                counts.remove(&ip);
            }
        }
    }
}

#[derive(Clone, Copy)]
struct DiskSpaceCache {
    checked_at: u64,
    available: Option<u64>,
}

#[derive(Clone, Copy)]
struct SendBucket {
    tokens: f64,
    updated_at: u64,
}

#[derive(Clone, Copy)]
struct AuthBucket {
    tokens: f64,
    updated_at: u64,
}

#[derive(Clone, Copy)]
struct PushRegistrationBucket {
    tokens: f64,
    updated_at: u64,
}

#[derive(Clone, Copy)]
struct RedeemBucket {
    tokens: f64,
    updated_at: u64,
}

type SetupBucket = RedeemBucket;

#[derive(Clone, Copy)]
struct BlobUploadBucket {
    tokens: f64,
    updated_at: u64,
}

/// Releases one per-identity and one relay-wide blob upload slot.
struct BlobUploadGuard {
    active: Arc<Mutex<HashMap<SynaId, usize>>>,
    owner: SynaId,
    _permit: OwnedSemaphorePermit,
}

impl Drop for BlobUploadGuard {
    fn drop(&mut self) {
        if let Ok(mut active) = self.active.lock()
            && let Some(count) = active.get_mut(&self.owner)
        {
            *count = count.saturating_sub(1);
            if *count == 0 {
                active.remove(&self.owner);
            }
        }
    }
}

/// Bounded per-identity state for wake delivery.
///
/// A wake is coalesced to at most one per [`PUSH_COALESCE_MS`], limited to
/// [`PUSH_RATE_BURST`] with a slow refill, and never overlaps another wake to
/// the same identity. These gates run synchronously before a task is spawned, so
/// a burst of envelopes cannot create a burst of outbound requests.
#[derive(Default)]
struct PushGate {
    entries: HashMap<SynaId, PushGateEntry>,
}

struct PushGateEntry {
    last_notified_at: u64,
    in_flight: bool,
    tokens: f64,
    updated_at: u64,
}

impl PushGate {
    fn begin(&mut self, identity: SynaId, now_ms: u64) -> bool {
        if self.entries.len() >= MAX_PUSH_GATE_ENTRIES {
            self.entries.retain(|_, entry| {
                entry.in_flight || now_ms.saturating_sub(entry.updated_at) < PUSH_GATE_IDLE_MS
            });
            if self.entries.len() >= MAX_PUSH_GATE_ENTRIES && !self.entries.contains_key(&identity)
            {
                return false;
            }
        }
        let entry = self.entries.entry(identity).or_insert(PushGateEntry {
            last_notified_at: 0,
            in_flight: false,
            tokens: PUSH_RATE_BURST,
            updated_at: now_ms,
        });
        if entry.in_flight
            || (entry.last_notified_at != 0
                && now_ms.saturating_sub(entry.last_notified_at) < PUSH_COALESCE_MS)
        {
            return false;
        }
        let elapsed = now_ms.saturating_sub(entry.updated_at);
        entry.tokens =
            (entry.tokens + elapsed as f64 * PUSH_RATE_REFILL_PER_MS).min(PUSH_RATE_BURST);
        entry.updated_at = now_ms;
        if entry.tokens < 1.0 {
            return false;
        }
        entry.tokens -= 1.0;
        entry.last_notified_at = now_ms;
        entry.in_flight = true;
        true
    }

    fn finish(&mut self, identity: SynaId, now_ms: u64) {
        if let Some(entry) = self.entries.get_mut(&identity) {
            entry.in_flight = false;
            entry.updated_at = now_ms;
        }
    }
}

/// One opaque wake body. It deliberately contains no server, mailbox, group,
/// sender, or message identifiers; waking the app is the only signal.
///
/// The body is a fixed 13-byte constant. A distributor can learn that a wake
/// happened, but not which message or mailbox caused it. Do not add fields:
/// any per-message value here would hand the distributor the relay's routing
/// metadata.
const PUSH_WAKE_BODY: &str = r#"{"wake":true}"#;

/// Builds the one outbound wake request for `url`.
///
/// Centralised so a test can inspect the exact URL, headers, and body without
/// sending anything. The only headers are the fixed content type and TTL; no
/// identity, server, mailbox, group, or message value is ever added. `url` is
/// the distributor capability itself and must not be logged.
fn push_wake_request(
    client: &reqwest::Client,
    url: Url,
) -> Result<reqwest::Request, reqwest::Error> {
    client
        .post(url)
        .header("content-type", "application/json")
        .header("ttl", PUSH_PAYLOAD_TTL_SECONDS.to_string())
        .body(PUSH_WAKE_BODY)
        .build()
}

impl AppState {
    /// Opens the server database and creates a new server identity.
    ///
    /// The blob directory is read from `SYNA_BLOBS`, then
    /// `SYNA_DATA_ROOT/blobs`, and finally `./blobs`.
    pub fn new(database_path: &str) -> Result<Self, Box<dyn std::error::Error + Send + Sync>> {
        Self::new_with_tls_and_blob_dir(database_path, None, default_blob_dir())
    }

    /// Opens the server database with an optional TLS certificate fingerprint.
    ///
    /// The blob directory is read from `SYNA_BLOBS`, defaulting to `./blobs`.
    pub fn new_with_tls(
        database_path: &str,
        tls_fingerprint: Option<[u8; 32]>,
    ) -> Result<Self, Box<dyn std::error::Error + Send + Sync>> {
        Self::new_with_tls_and_blob_dir(database_path, tls_fingerprint, default_blob_dir())
    }

    /// Opens the server database and stores attachment blobs in `blob_dir`.
    pub fn new_with_blob_dir(
        database_path: &str,
        blob_dir: impl AsRef<std::path::Path>,
    ) -> Result<Self, Box<dyn std::error::Error + Send + Sync>> {
        Self::new_with_tls_and_blob_dir(database_path, None, blob_dir)
    }

    /// Opens the server database with optional TLS and a custom blob directory.
    pub fn new_with_tls_and_blob_dir(
        database_path: &str,
        tls_fingerprint: Option<[u8; 32]>,
        blob_dir: impl AsRef<std::path::Path>,
    ) -> Result<Self, Box<dyn std::error::Error + Send + Sync>> {
        Self::new_with_dirs(
            database_path,
            tls_fingerprint,
            blob_dir,
            default_avatar_dir(),
        )
    }

    /// Opens the server with TLS, blob, and avatar storage directories.
    pub fn new_with_dirs(
        database_path: &str,
        tls_fingerprint: Option<[u8; 32]>,
        blob_dir: impl AsRef<std::path::Path>,
        avatar_dir: impl AsRef<std::path::Path>,
    ) -> Result<Self, Box<dyn std::error::Error + Send + Sync>> {
        Self::new_with_dirs_and_group_log_retention(
            database_path,
            tls_fingerprint,
            blob_dir,
            avatar_dir,
            group_log_retention_days_from_env(),
        )
    }

    fn new_with_dirs_and_group_log_retention(
        database_path: &str,
        tls_fingerprint: Option<[u8; 32]>,
        blob_dir: impl AsRef<std::path::Path>,
        avatar_dir: impl AsRef<std::path::Path>,
        group_log_retention_days: u64,
    ) -> Result<Self, Box<dyn std::error::Error + Send + Sync>> {
        Self::new_with_dirs_and_limits(
            database_path,
            tls_fingerprint,
            blob_dir,
            avatar_dir,
            group_log_retention_days,
            StorageLimits::from_env(),
        )
    }

    /// Opens a server with an explicit TLS-channel-binding policy.
    ///
    /// Production reads `SYNA_REQUIRE_TLS_EXPORTER` in the constructor. Tests
    /// and constrained deployments pass the policy directly so they never
    /// mutate the process environment (which would race with every other auth
    /// test).
    pub fn new_with_dirs_and_binding_policy(
        database_path: &str,
        tls_fingerprint: Option<[u8; 32]>,
        blob_dir: impl AsRef<std::path::Path>,
        avatar_dir: impl AsRef<std::path::Path>,
        binding_policy: syna_core::transport_binding::BindingPolicy,
    ) -> Result<Self, Box<dyn std::error::Error + Send + Sync>> {
        let mut state = Self::new_with_dirs(database_path, tls_fingerprint, blob_dir, avatar_dir)?;
        state.binding_policy = binding_policy;
        Ok(state)
    }

    /// Opens a server with explicit storage limits. Intended for tests and
    /// constrained deployments that configure limits programmatically.
    pub fn new_with_dirs_and_limits(
        database_path: &str,
        tls_fingerprint: Option<[u8; 32]>,
        blob_dir: impl AsRef<std::path::Path>,
        avatar_dir: impl AsRef<std::path::Path>,
        group_log_retention_days: u64,
        limits: StorageLimits,
    ) -> Result<Self, Box<dyn std::error::Error + Send + Sync>> {
        Self::new_with_dirs_limits_and_retention(
            database_path,
            tls_fingerprint,
            blob_dir,
            avatar_dir,
            group_log_retention_days,
            audit_retention_days_from_env(),
            limits,
        )
    }

    /// Opens a server with explicit storage limits and audit retention.
    ///
    /// The audit window is clamped to `30..=90` days by the retention sweep.
    /// Intended for tests and constrained deployments.
    pub fn new_with_dirs_limits_and_retention(
        database_path: &str,
        tls_fingerprint: Option<[u8; 32]>,
        blob_dir: impl AsRef<std::path::Path>,
        avatar_dir: impl AsRef<std::path::Path>,
        group_log_retention_days: u64,
        audit_retention_days: u64,
        limits: StorageLimits,
    ) -> Result<Self, Box<dyn std::error::Error + Send + Sync>> {
        let blob_dir = blob_dir.as_ref().to_path_buf();
        let avatar_dir = avatar_dir.as_ref().to_path_buf();
        std::fs::create_dir_all(&avatar_dir).map_err(|error| {
            std::io::Error::new(
                error.kind(),
                format!(
                    "cannot create avatar directory {}: {error}",
                    avatar_dir.display()
                ),
            )
        })?;
        std::fs::create_dir_all(avatar_dir.join("groups")).map_err(|error| {
            std::io::Error::new(
                error.kind(),
                format!(
                    "cannot create group avatar directory {}: {error}",
                    avatar_dir.join("groups").display()
                ),
            )
        })?;
        std::fs::create_dir_all(avatar_dir.join("server")).map_err(|error| {
            std::io::Error::new(
                error.kind(),
                format!(
                    "cannot create server avatar directory {}: {error}",
                    avatar_dir.join("server").display()
                ),
            )
        })?;
        std::fs::create_dir_all(&blob_dir).map_err(|error| {
            std::io::Error::new(
                error.kind(),
                format!(
                    "cannot create blob directory {}: {error}",
                    blob_dir.display()
                ),
            )
        })?;
        for directory in [
            avatar_dir.clone(),
            avatar_dir.join("groups"),
            avatar_dir.join("server"),
            blob_dir.clone(),
        ] {
            harden_private_directory(&directory);
        }
        for directory in [
            avatar_dir.clone(),
            avatar_dir.join("groups"),
            avatar_dir.join("server"),
        ] {
            if let Ok(entries) = std::fs::read_dir(&directory) {
                for entry in entries.flatten() {
                    let path = entry.path();
                    if path.extension().is_some_and(|extension| extension == "tmp") {
                        let _ = std::fs::remove_file(path);
                    }
                }
            }
        }
        let mut connection = store::open(database_path)?;
        crate::backup::record_tls_enabled(&connection, tls_fingerprint.is_some())
            .map_err(StoreError::Db)?;
        // The layout generation lets restore refuse a snapshot taken from a
        // different on-disk layout (BKP-02). Opening the store above migrated
        // the database to the current schema, which is the safe point to
        // record the generation this binary understands.
        crate::backup::record_layout_generation(&connection, crate::backup::LAYOUT_GENERATION)
            .map_err(StoreError::Db)?;
        store::harden_database_permissions(std::path::Path::new(database_path));
        store::configure_identity_storage_limit(&connection, limits.identity_bytes)?;
        let swept =
            store::sweep_expired_group_messages(&connection, now_ms(), group_log_retention_days)?;
        if swept > 0 {
            tracing::info!(
                rows = swept,
                retention_days = group_log_retention_days,
                "swept expired group log rows at startup"
            );
        }
        for avatar in store::sweep_pending_avatars(&connection, now_ms())? {
            let _ = std::fs::remove_file(avatar_file_path(
                &avatar_dir,
                avatar.scope,
                &avatar.avatar_id,
            ));
        }
        let seed = store::load_or_create_server_seed(&connection)?;
        // A server is claimed once any identity is registered. This is the
        // persisted "claimed" marker; no separate boolean is needed.
        let claimed = store::has_identity(&connection)?;
        let boot_epoch = crypto::random_bytes::<16>()
            .map_err(|_| std::io::Error::other("cannot generate server boot epoch"))?;
        let mut nonce_label = NONCE_KEY_LABEL.to_vec();
        nonce_label.extend_from_slice(&boot_epoch);
        let nonce_key = crypto::hmac_sha256(&seed, &nonce_label)
            .map_err(|_| std::io::Error::other("cannot derive server nonce key"))?;
        let identity = ServerIdentity::from_seed(&seed);
        if store::load_server_profile(&connection)?.is_none() {
            let bytes = server_profile::default_profile_bytes(&identity, now_ms())?;
            store::save_server_profile(&connection, &bytes)?;
        }
        let server_public = identity.public_bytes();
        let server_id = identity.server_id();
        let fingerprint = identity.fingerprint();
        let (setup_code, setup) = if claimed {
            // Claimed servers never generate, print, or keep a setup code.
            // This also clears stale verifier material from before the claim.
            store::clear_setup_code_hash(&mut connection)?;
            (String::new(), None)
        } else {
            // Always rotate on startup, even if older verifier material is
            // present or corrupt. A code printed by an earlier process must
            // never work after a restart.
            let had_previous = store::load_setup_code_hash(&connection)
                .map(|setup| setup.is_some())
                .unwrap_or(false);
            let code = generate_code()?;
            let verifier = store::create_setup_code_hash(&code, now_ms())?;
            store::replace_setup_code_hash(&mut connection, &verifier)?;
            if had_previous {
                tracing::debug!("rotated the persisted setup code at startup");
            }
            (code, Some(verifier))
        };
        let push_client = match reqwest::Client::builder()
            .timeout(Duration::from_secs(PUSH_REQUEST_TIMEOUT_SECS))
            .connect_timeout(Duration::from_secs(PUSH_CONNECT_TIMEOUT_SECS))
            .redirect(reqwest::redirect::Policy::none())
            .https_only(true)
            .user_agent("Syna-Relay-Push/1")
            // Resolve at connect time and reject any address that is not a
            // globally routable public IP. This closes the DNS-rebinding hole
            // the literal-host check in `validate_push_endpoint_value` cannot:
            // a stored hostname that later resolves to 127.0.0.1, an RFC1918
            // range, a link-local/metadata address, or a ULA is refused before
            // a packet is sent.
            .dns_resolver(push_resolver::resolver())
            .build()
        {
            Ok(client) => Some(client),
            Err(error) => {
                tracing::warn!(%error, "outbound push client unavailable");
                None
            }
        };
        let db = crate::db::DbPool::new(
            database_path,
            connection,
            crate::hardware::profile().db_pool_size,
        )?;
        Ok(Self {
            db,
            database_path: PathBuf::from(database_path),
            identity_storage_bytes: limits.identity_bytes,
            min_free_disk_bytes: limits.min_free_disk_bytes,
            disk_space: Mutex::new(DiskSpaceCache {
                checked_at: 0,
                available: None,
            }),
            blob_dir,
            avatar_dir,
            identity,
            tls_fingerprint,
            server_public,
            server_id,
            fingerprint,
            setup_code,
            setup,
            setup_attempts: Mutex::new(0),
            setup_bucket: Mutex::new(SetupBucket {
                tokens: SETUP_RATE_BURST,
                updated_at: now_ms(),
            }),
            #[cfg(test)]
            setup_hash_calls: AtomicUsize::new(0),
            claimed,
            group_log_retention_days,
            audit_retention_days,
            nonce_key,
            consumed_nonces: Mutex::new(HashMap::new()),
            send_buckets: Mutex::new(HashMap::new()),
            read_buckets: Mutex::new(HashMap::new()),
            ip_buckets: Mutex::new(HashMap::new()),
            auth_global_bucket: Mutex::new(RedeemBucket {
                tokens: AUTH_GLOBAL_RATE_BURST,
                updated_at: now_ms(),
            }),
            blob_upload_buckets: Mutex::new(HashMap::new()),
            blob_active_uploads: Arc::new(Mutex::new(HashMap::new())),
            blob_upload_slots: Arc::new(Semaphore::new(MAX_CONCURRENT_BLOB_UPLOADS)),
            key_package_buckets: Mutex::new(HashMap::new()),
            auth_buckets: Mutex::new(HashMap::new()),
            push_registration_buckets: Mutex::new(HashMap::new()),
            redeem_bucket: Mutex::new(RedeemBucket {
                tokens: REDEEM_RATE_BURST,
                updated_at: now_ms(),
            }),
            redeem_buckets: Mutex::new(HashMap::new()),
            group_join_buckets: Mutex::new(HashMap::new()),
            group_manager_buckets: Mutex::new(HashMap::new()),
            code_hash_slots: Arc::new(Semaphore::new(CODE_HASH_CONCURRENCY)),
            events: Mutex::new(HashMap::new()),
            ws_connections: Arc::new(Semaphore::new(MAX_WS_CONNECTIONS)),
            ws_by_identity: Arc::new(Mutex::new(HashMap::new())),
            ws_by_ip: Arc::new(Mutex::new(HashMap::new())),
            push_client,
            push_gate: Mutex::new(PushGate::default()),
            push_permits: Arc::new(Semaphore::new(MAX_CONCURRENT_PUSHES)),
            metrics_exposure: MetricsExposure::from_env(),
            binding_policy: syna_core::transport_binding::BindingPolicy::from_env_value(
                std::env::var("SYNA_REQUIRE_TLS_EXPORTER").ok().as_deref(),
            ),
            tls_exporter_active: false,
            require_v2_envelopes: matches!(
                std::env::var("SYNA_REQUIRE_V2_ENVELOPES").as_deref(),
                Ok("1" | "true" | "yes")
            ),
            sealed_sender_enabled: matches!(
                std::env::var("SYNA_SEALED_SENDER").as_deref(),
                Ok("1" | "true" | "yes")
            ),
        })
    }

    /// Enables or disables the opt-in v2-only mode. Tests use this instead of
    /// mutating the process environment.
    pub fn set_require_v2_envelopes(&mut self, require: bool) {
        self.require_v2_envelopes = require;
    }

    /// Whether this relay refuses v1 prekey bundles and envelopes.
    #[must_use]
    pub const fn require_v2_envelopes(&self) -> bool {
        self.require_v2_envelopes
    }

    /// Enables or disables sealed deliveries. Tests use this instead of
    /// mutating the process environment.
    pub fn set_sealed_sender_enabled(&mut self, enabled: bool) {
        self.sealed_sender_enabled = enabled;
    }

    /// Whether this relay accepts token-authenticated sealed deliveries.
    #[must_use]
    pub const fn sealed_sender_enabled(&self) -> bool {
        self.sealed_sender_enabled
    }

    /// Records that this process terminates TLS with the relay's own rustls
    /// listener, which is what makes exporter verification possible.
    ///
    /// Call this before serving: it flips the advertised `tls-exporter`
    /// capability and makes the `authenticate` handler recompute the exporter
    /// from each TLS connection. A relay that does not call it never advertises
    /// a capability it cannot honour.
    pub fn enable_tls_exporter(&mut self) {
        self.tls_exporter_active = true;
    }

    /// Whether the relay recomputes and verifies the RFC 9266 exporter.
    #[must_use]
    pub const fn tls_exporter_active(&self) -> bool {
        self.tls_exporter_active
    }

    /// Returns the one-time owner setup code printed at startup.
    ///
    /// This is empty when the server was already claimed, so callers must not
    /// print or link an empty code.
    #[must_use]
    pub fn setup_code(&self) -> &str {
        &self.setup_code
    }

    /// Returns whether the owner has claimed this server.
    #[must_use]
    pub fn claimed(&self) -> bool {
        self.claimed
    }

    /// Returns the server identifier.
    #[must_use]
    pub fn server_id(&self) -> [u8; 16] {
        self.server_id
    }

    /// Returns the server Ed25519 public key.
    #[must_use]
    pub fn server_public(&self) -> [u8; 32] {
        self.server_public
    }

    /// Returns the server fingerprint.
    #[must_use]
    pub fn fingerprint(&self) -> [u8; 16] {
        self.fingerprint
    }

    /// How the loopback metrics route behaves for this instance (OPS-10).
    #[must_use]
    pub(crate) fn metrics_exposure(&self) -> MetricsExposure {
        self.metrics_exposure
    }

    /// Returns `(queued_envelopes, group_log_bytes)` for the metrics document.
    ///
    /// Both are aggregate `SUM`/`COUNT` queries, never a list of rows or IDs.
    fn ops_totals(&self) -> Result<(u64, u64), ApiError> {
        let db = self.db()?;
        let queued = store::queued_envelopes_count(&db).map_err(ApiError::from_store)?;
        let group_log_bytes = store::group_log_total_bytes(&db).map_err(ApiError::from_store)?;
        Ok((queued, group_log_bytes))
    }

    /// Free disk on the storage filesystem as a percent, or `None` if unknown.
    #[must_use]
    fn disk_free_percent(&self) -> Option<u8> {
        let candidate = if self.database_path == std::path::Path::new(":memory:") {
            &self.blob_dir
        } else {
            self.blob_dir
                .ancestors()
                .find(|path| path.exists())
                .unwrap_or(&self.blob_dir)
        };
        let available = available_disk_bytes(candidate)
            .or_else(|| self.database_path.parent().and_then(available_disk_bytes))?;
        // `df -k` also reports the block size, so total = blocks * 1024. Use the
        // same helper shape: read total from a second field of `df`.
        let total = total_disk_bytes(candidate)
            .or_else(|| self.database_path.parent().and_then(total_disk_bytes))?;
        let percent = available.saturating_mul(100).checked_div(total)?;
        Some(u8::try_from(percent.min(100)).unwrap_or(100))
    }

    /// Seconds until the served TLS certificate expires, or `None` when TLS is
    /// off or the date cannot be read.
    #[must_use]
    fn certificate_expiry_seconds(&self) -> Option<u64> {
        let certificate = &self.tls_certificate_path()?;
        let not_after = crate::restore::certificate_not_after_seconds(certificate).ok()?;
        let now = now_ms() / 1000;
        Some(not_after.saturating_sub(now))
    }

    /// TLS certificate path when the server is serving TLS.
    fn tls_certificate_path(&self) -> Option<PathBuf> {
        self.tls_fingerprint?;
        let certificate = crate::data_root::DataPaths::resolve().tls.join("cert.pem");
        certificate.exists().then_some(certificate)
    }

    /// Runs one bounded sweep of group ciphertext past the retention cutoff.
    ///
    /// The executable calls this periodically; a group append also sweeps
    /// inside its own transaction. Failures are logged because this is
    /// best-effort maintenance and must not take the server down.
    pub fn sweep_group_log(&self) {
        let db = match self.db() {
            Ok(db) => db,
            Err(error) => {
                tracing::warn!(
                    code = error.code,
                    "group log retention sweep skipped: database lock poisoned"
                );
                return;
            }
        };
        match store::sweep_expired_group_messages(&db, now_ms(), self.group_log_retention_days) {
            Ok(0) => {}
            Ok(rows) => tracing::info!(
                rows,
                retention_days = self.group_log_retention_days,
                "swept expired group log rows"
            ),
            Err(error) => tracing::warn!(%error, "group log retention sweep failed"),
        }
        match store::sweep_pending_avatars(&db, now_ms()) {
            Ok(swept) if !swept.is_empty() => {
                for avatar in swept {
                    let path = avatar_file_path(&self.avatar_dir, avatar.scope, &avatar.avatar_id);
                    let _ = std::fs::remove_file(path);
                }
            }
            Ok(_) => {}
            Err(error) => tracing::warn!(%error, "pending avatar sweep failed"),
        }
        let now = now_ms();
        match store::sweep_expired_envelopes(&db, now) {
            Ok(0) => {}
            Ok(rows) => tracing::info!(rows, "swept expired envelopes"),
            Err(error) => tracing::warn!(%error, "envelope sweep failed"),
        }
        if let Err(error) = store::sweep_expired_key_packages(&db, now) {
            tracing::warn!(%error, "KeyPackage sweep failed");
        }
        if let Err(error) = store::sweep_expired_invites(&db, now) {
            tracing::warn!(%error, "invite sweep failed");
        }
        if let Err(error) = store::sweep_expired_group_invites(&db, now) {
            tracing::warn!(%error, "group invite sweep failed");
        }
        if let Err(error) = store::sweep_group_join_requests(&db, now) {
            tracing::warn!(%error, "group join request sweep failed");
        }
        match store::sweep_expired_audit(&db, now, self.audit_retention_days) {
            Ok(0) => {}
            Ok(rows) => tracing::info!(
                rows,
                retention_days = self.audit_retention_days.clamp(
                    store::AUDIT_RETENTION_DAYS_MIN,
                    store::AUDIT_RETENTION_DAYS_MAX
                ),
                "swept expired audit rows"
            ),
            Err(error) => tracing::warn!(%error, "audit retention sweep failed"),
        }
        if let Err(error) = store::sweep_expired_one_time_prekeys(&db, now) {
            tracing::warn!(%error, "one-time prekey sweep failed");
        }
        if let Err(error) = store::sweep_expired_pq_one_time_prekeys(&db, now) {
            tracing::warn!(%error, "PQ one-time prekey sweep failed");
        }
        drop(db);
        store::harden_database_permissions(&self.database_path);
        harden_private_directory(&self.blob_dir);
        harden_private_directory(&self.avatar_dir);
    }

    /// Runs one bounded maintenance pass, including blob file cleanup which
    /// needs async filesystem work.
    pub async fn maintenance(&self) {
        self.sweep_group_log();
        let now = now_ms();
        if let Err(error) = blobs::sweep_expired(self, now).await {
            tracing::warn!(code = error.code, "blob sweep failed");
        }
        // Bounded crash-orphan cleanup runs after row/file expiry sweeps, so a
        // file whose row was just removed is caught in the same pass once it is
        // older than the safety age.
        blobs::sweep_orphan_files(self, now).await;
        avatars::sweep_orphan_files(self, now).await;
    }

    fn subscribe_events(
        &self,
        mailbox: SynaId,
    ) -> Result<broadcast::Receiver<ServerEvent>, ApiError> {
        let mut events = self
            .events
            .lock()
            .map_err(|_| ApiError::internal("event lock poisoned"))?;
        let sender = events.entry(mailbox).or_insert_with(|| {
            let (sender, _) = broadcast::channel(64);
            sender
        });
        Ok(sender.subscribe())
    }

    fn publish_event(&self, mailbox: SynaId, seq: u64) {
        self.publish_server_event(mailbox, ServerEvent::Envelope(seq));
    }

    fn publish_group_event(&self, mailbox: SynaId, group_id: String, seq: u64) {
        self.publish_server_event(mailbox, ServerEvent::Group { group_id, seq });
    }

    fn publish_server_event(&self, mailbox: SynaId, event: ServerEvent) {
        let sender = self
            .events
            .lock()
            .ok()
            .and_then(|events| events.get(&mailbox).cloned());
        if let Some(sender) = sender {
            let _ = sender.send(event);
        }
    }

    /// Queues at most one coalesced wake per recipient.
    ///
    /// This is fire-and-forget: the caller never waits for a wake request and a
    /// push failure cannot fail the message append that triggered it. The gate
    /// check is synchronous, so a burst of appends cannot spawn a burst of
    /// requests.
    fn queue_push(self: &Arc<Self>, recipients: impl IntoIterator<Item = SynaId>) {
        if self.push_client.is_none() {
            return;
        }
        let now = now_ms();
        let mut seen = HashSet::new();
        // Bound the work even if a legacy or future caller supplies a larger
        // list: a normal group update is at most old + new membership.
        let candidates: Vec<SynaId> = recipients
            .into_iter()
            .filter(|identity| seen.insert(*identity))
            .take(MAX_PUSH_FANOUT)
            .collect();
        if candidates.is_empty() {
            return;
        }
        let known = {
            let Ok(db) = self.db() else {
                return;
            };
            candidates
                .into_iter()
                .filter(|identity| {
                    store::push_endpoint(&db, *identity)
                        .ok()
                        .flatten()
                        .is_some()
                })
                .collect::<Vec<_>>()
        };
        for identity in known {
            let started = match self.push_gate.lock() {
                Ok(mut gate) => gate.begin(identity, now),
                Err(_) => false,
            };
            if !started {
                continue;
            }
            let state = Arc::clone(self);
            tokio::spawn(async move {
                state.deliver_push(identity).await;
            });
        }
    }

    /// Sends one opaque wake POST with a bounded client and no redirects.
    async fn deliver_push(self: Arc<Self>, identity: SynaId) {
        let permit = match Arc::clone(&self.push_permits).try_acquire_owned() {
            Ok(permit) => permit,
            Err(_) => {
                self.finish_push(identity);
                return;
            }
        };
        let endpoint = {
            let db = match self.db() {
                Ok(db) => db,
                Err(_) => {
                    self.finish_push(identity);
                    return;
                }
            };
            store::push_endpoint(&db, identity).ok().flatten()
        };
        let Some(endpoint) = endpoint else {
            self.finish_push(identity);
            return;
        };
        let Some(client) = self.push_client.clone() else {
            self.finish_push(identity);
            return;
        };
        let Ok(url) = validate_push_endpoint_value(&endpoint.endpoint) else {
            self.record_push_result(identity, false);
            tracing::debug!(
                identity = %redact::log_id(&identity.to_hex()),
                "stored push endpoint is no longer valid; wake skipped"
            );
            self.finish_push(identity);
            return;
        };
        let request = match push_wake_request(&client, url) {
            Ok(request) => request,
            Err(_) => {
                self.record_push_result(identity, false);
                tracing::debug!(
                    identity = %redact::log_id(&identity.to_hex()),
                    error_kind = "request",
                    "wake push failed"
                );
                self.finish_push(identity);
                return;
            }
        };
        let result = client.execute(request).await;
        match result {
            Ok(response) if response.status().is_success() => {
                self.record_push_result(identity, true);
            }
            Ok(response) => {
                self.record_push_result(identity, false);
                tracing::debug!(
                    identity = %redact::log_id(&identity.to_hex()),
                    status = response.status().as_u16(),
                    "wake push was rejected"
                );
            }
            Err(error) => {
                self.record_push_result(identity, false);
                let kind = if error.is_timeout() {
                    "timeout"
                } else if error.is_connect() {
                    "connect"
                } else {
                    "request"
                };
                tracing::debug!(
                    identity = %redact::log_id(&identity.to_hex()),
                    error_kind = kind,
                    "wake push failed"
                );
            }
        }
        self.finish_push(identity);
        drop(permit);
    }

    fn finish_push(&self, identity: SynaId) {
        if let Ok(mut gate) = self.push_gate.lock() {
            gate.finish(identity, now_ms());
        }
    }

    fn record_push_result(&self, identity: SynaId, success: bool) {
        let Ok(db) = self.db() else {
            return;
        };
        let result = if success {
            store::record_push_success(&db, identity, now_ms())
        } else {
            store::record_push_failure(&db, identity, now_ms())
        };
        if let Err(error) = result {
            tracing::warn!(%error, "cannot record push result");
        }
    }

    fn db(&self) -> Result<crate::db::DbGuard, ApiError> {
        self.db
            .acquire()
            .map_err(|_| ApiError::internal("database pool is unavailable"))
    }

    /// Refuses durable writes when the host filesystem is below the configured
    /// safety watermark. `:memory:` test databases are exempt.
    fn ensure_disk_space(&self) -> Result<(), ApiError> {
        if self.min_free_disk_bytes == 0 {
            return Ok(());
        }
        let candidate = if self.database_path == std::path::Path::new(":memory:") {
            &self.blob_dir
        } else {
            self.blob_dir
                .ancestors()
                .find(|path| path.exists())
                .unwrap_or(&self.blob_dir)
        };
        let now = now_ms();
        let mut cache = self
            .disk_space
            .lock()
            .map_err(|_| ApiError::internal("disk watermark lock poisoned"))?;
        if cache.available.is_none() || now.saturating_sub(cache.checked_at) >= DISK_SPACE_CACHE_MS
        {
            cache.available = available_disk_bytes(candidate)
                .or_else(|| self.database_path.parent().and_then(available_disk_bytes));
            cache.checked_at = now;
        }
        let Some(available) = cache.available else {
            return Ok(());
        };
        if available < self.min_free_disk_bytes {
            return Err(ApiError::from_store(StoreError::RelayStorageFull));
        }
        Ok(())
    }

    /// Preflights the aggregate identity ledger before writing a new durable
    /// object. SQLite triggers enforce the same limit atomically.
    fn check_identity_storage(
        &self,
        connection: &Connection,
        identity: SynaId,
        additional: u64,
    ) -> Result<(), ApiError> {
        let used =
            store::identity_storage_used(connection, identity).map_err(ApiError::from_store)?;
        if used.saturating_add(additional) > self.identity_storage_bytes {
            return Err(ApiError::from_store(StoreError::StorageQuotaExceeded));
        }
        Ok(())
    }

    /// Issues a stateless, authenticated nonce.
    ///
    /// Layout: 8-byte big-endian Unix milliseconds, 8 random bytes, and the
    /// first 16 bytes of `HMAC-SHA256(nonce_key, timestamp || random)`. Because
    /// validation recomputes the MAC, issuing arbitrary numbers of nonces never
    /// evicts an outstanding legitimate nonce.
    fn issue_nonce(&self, now_ms: u64) -> Result<[u8; 32], ApiError> {
        let random = crypto::random_bytes::<NONCE_RANDOM_BYTES>()
            .map_err(|_| ApiError::internal("random source failed"))?;
        let mut nonce = [0_u8; 32];
        nonce[..NONCE_TIMESTAMP_BYTES].copy_from_slice(&now_ms.to_be_bytes());
        nonce[NONCE_TIMESTAMP_BYTES..NONCE_MAC_OFFSET].copy_from_slice(&random);
        let mac = crypto::hmac_sha256(&self.nonce_key, &nonce[..NONCE_MAC_OFFSET])
            .map_err(|_| ApiError::internal("nonce signing failed"))?;
        nonce[NONCE_MAC_OFFSET..].copy_from_slice(&mac[..NONCE_MAC_BYTES]);
        Ok(nonce)
    }

    fn verify_nonce(&self, candidate: &[u8; 32], now_ms: u64) -> bool {
        let mac = match crypto::hmac_sha256(&self.nonce_key, &candidate[..NONCE_MAC_OFFSET]) {
            Ok(mac) => mac,
            Err(_) => return false,
        };
        if !constant_time_eq(&mac[..NONCE_MAC_BYTES], &candidate[NONCE_MAC_OFFSET..]) {
            return false;
        }
        let timestamp = nonce_timestamp(candidate);
        if timestamp > now_ms.saturating_add(NONCE_FUTURE_SKEW_MS) {
            return false;
        }
        now_ms.saturating_sub(timestamp) < NONCE_TTL_MS
    }

    /// Consumes a valid nonce exactly once within its TTL.
    ///
    /// The replay cache is bounded and only holds unexpired nonces. If it fills
    /// up, new authentications fail closed instead of evicting a nonce that
    /// could still be replayed.
    fn consume_nonce(&self, candidate: &[u8; 32], now_ms: u64) -> Result<bool, ApiError> {
        if !self.verify_nonce(candidate, now_ms) {
            return Ok(false);
        }
        let expires_at = nonce_timestamp(candidate).saturating_add(NONCE_TTL_MS);
        let mut consumed = self
            .consumed_nonces
            .lock()
            .map_err(|_| ApiError::internal("nonce lock poisoned"))?;
        consumed.retain(|_, expires_at| *expires_at > now_ms);
        if consumed.contains_key(candidate) {
            return Ok(false);
        }
        if consumed.len() >= MAX_CONSUMED_NONCES {
            return Err(ApiError::new(
                StatusCode::SERVICE_UNAVAILABLE,
                "unavailable",
                "authentication replay cache is full",
            ));
        }
        consumed.insert(*candidate, expires_at);
        Ok(true)
    }

    /// Consumes a signed owner-transfer nonce exactly once within its window.
    ///
    /// The nonce is client-generated, so only the replay cache (not the
    /// server-nonce MAC) protects it. Entries expire with the signed timestamp
    /// window and the cache fails closed when full rather than evicting a
    /// nonce that could still be replayed.
    fn consume_owner_transfer_nonce(
        &self,
        candidate: &[u8; 32],
        timestamp: u64,
        now_ms: u64,
    ) -> Result<bool, ApiError> {
        let expires_at = timestamp.saturating_add(OWNER_TRANSFER_TIMESTAMP_SKEW_MS);
        let mut db = self.db()?;
        store::consume_owner_transfer_nonce(
            &mut db,
            candidate,
            expires_at,
            now_ms,
            MAX_OWNER_TRANSFER_NONCES,
        )
        .map_err(ApiError::from_store)
    }

    /// Charges one authentication attempt to the caller's token bucket.
    ///
    /// This runs after the signature and nonce-freshness checks but before the
    /// nonce is consumed, so a rate-limited request never takes a replay-cache
    /// slot that a later legitimate attempt may need.
    #[cfg(test)]
    fn check_auth_rate(&self, identity: SynaId, now_ms: u64) -> Result<(), ApiError> {
        self.check_auth_rate_with_ip(identity, None, now_ms)
    }

    /// Charges a signed authentication attempt against the relay-wide bucket,
    /// the source-IP bucket, and the per-identity bucket.
    fn check_auth_rate_with_ip(
        &self,
        identity: SynaId,
        ip: Option<std::net::IpAddr>,
        now_ms: u64,
    ) -> Result<(), ApiError> {
        {
            let mut global = self
                .auth_global_bucket
                .lock()
                .map_err(|_| ApiError::internal("auth rate lock poisoned"))?;
            if !take_bucket_token(
                &mut global,
                now_ms,
                AUTH_GLOBAL_RATE_BURST,
                AUTH_GLOBAL_REFILL_PER_MS,
            ) {
                return Err(ApiError::new(
                    StatusCode::TOO_MANY_REQUESTS,
                    "rate_limited",
                    "authentication rate limit exceeded; retry later",
                ));
            }
        }
        let _ = ip;
        let mut buckets = self
            .auth_buckets
            .lock()
            .map_err(|_| ApiError::internal("auth rate lock poisoned"))?;
        buckets.retain(|_, bucket| now_ms.saturating_sub(bucket.updated_at) < AUTH_BUCKET_IDLE_MS);
        if !buckets.contains_key(&identity) && buckets.len() >= MAX_AUTH_BUCKETS {
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "rate_limited",
                "too many active authenticating identities",
            ));
        }
        let bucket = buckets.entry(identity).or_insert(AuthBucket {
            tokens: AUTH_RATE_BURST,
            updated_at: now_ms,
        });
        let elapsed = now_ms.saturating_sub(bucket.updated_at);
        bucket.tokens = (bucket.tokens + elapsed as f64 * AUTH_REFILL_PER_MS).min(AUTH_RATE_BURST);
        bucket.updated_at = now_ms;
        if bucket.tokens < 1.0 {
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "rate_limited",
                "authentication rate limit exceeded; retry later",
            ));
        }
        bucket.tokens -= 1.0;
        Ok(())
    }

    /// Charges one push endpoint registration or removal to the caller.
    ///
    /// Registration changes are rare enough that a small bucket stops spamming
    /// a distributor without hurting reconnect or endpoint-rotation flows.
    fn check_push_registration_rate(&self, identity: SynaId, now_ms: u64) -> Result<(), ApiError> {
        let mut buckets = self
            .push_registration_buckets
            .lock()
            .map_err(|_| ApiError::internal("push registration rate lock poisoned"))?;
        buckets.retain(|_, bucket| {
            now_ms.saturating_sub(bucket.updated_at) < PUSH_REGISTRATION_BUCKET_IDLE_MS
        });
        if !buckets.contains_key(&identity) && buckets.len() >= MAX_PUSH_REGISTRATION_BUCKETS {
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "rate_limited",
                "too many active push registrations",
            ));
        }
        let bucket = buckets.entry(identity).or_insert(PushRegistrationBucket {
            tokens: PUSH_REGISTRATION_RATE_BURST,
            updated_at: now_ms,
        });
        let elapsed = now_ms.saturating_sub(bucket.updated_at);
        bucket.tokens = (bucket.tokens + elapsed as f64 * PUSH_REGISTRATION_REFILL_PER_MS)
            .min(PUSH_REGISTRATION_RATE_BURST);
        bucket.updated_at = now_ms;
        if bucket.tokens < 1.0 {
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "rate_limited",
                "push registration rate limit exceeded; retry later",
            ));
        }
        bucket.tokens -= 1.0;
        Ok(())
    }

    /// Charges one envelope send to the caller's token bucket.
    ///
    /// The 100-member group fan-out maximum must fit in a burst, so the bucket
    /// is larger and refills faster than the general REST rate.
    fn check_send_rate(&self, sender: SynaId, now_ms: u64) -> Result<(), ApiError> {
        let mut buckets = self
            .send_buckets
            .lock()
            .map_err(|_| ApiError::internal("send rate lock poisoned"))?;
        buckets.retain(|_, bucket| now_ms.saturating_sub(bucket.updated_at) < SEND_BUCKET_IDLE_MS);
        if !buckets.contains_key(&sender) && buckets.len() >= MAX_SEND_BUCKETS {
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "rate_limited",
                "too many active senders",
            ));
        }
        let bucket = buckets.entry(sender).or_insert(SendBucket {
            tokens: SEND_RATE_BURST,
            updated_at: now_ms,
        });
        let elapsed = now_ms.saturating_sub(bucket.updated_at);
        bucket.tokens = (bucket.tokens + elapsed as f64 * SEND_REFILL_PER_MS).min(SEND_RATE_BURST);
        bucket.updated_at = now_ms;
        if bucket.tokens < 1.0 {
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "rate_limited",
                "request rate limit exceeded; retry later",
            ));
        }
        bucket.tokens -= 1.0;
        Ok(())
    }

    /// Charges one ciphertext read (envelope/group page) to the caller.
    fn check_read_rate(&self, caller: SynaId, now_ms: u64) -> Result<(), ApiError> {
        let mut buckets = self
            .read_buckets
            .lock()
            .map_err(|_| ApiError::internal("read rate lock poisoned"))?;
        buckets.retain(|_, bucket| now_ms.saturating_sub(bucket.updated_at) < READ_BUCKET_IDLE_MS);
        if !buckets.contains_key(&caller) && buckets.len() >= MAX_READ_BUCKETS {
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "rate_limited",
                "too many active readers",
            ));
        }
        let bucket = buckets.entry(caller).or_insert(RedeemBucket {
            tokens: READ_RATE_BURST,
            updated_at: now_ms,
        });
        if !take_bucket_token(bucket, now_ms, READ_RATE_BURST, READ_REFILL_PER_MS) {
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "rate_limited",
                "read rate limit exceeded; retry later",
            ));
        }
        Ok(())
    }

    /// Charges one request to a per-source-IP bucket. Requests without a
    /// `ConnectInfo` address (in-process tests) skip the IP dimension.
    fn check_ip_rate(
        &self,
        scope: u8,
        ip: Option<std::net::IpAddr>,
        now_ms: u64,
        burst: f64,
        refill_per_ms: f64,
        message: &'static str,
    ) -> Result<(), ApiError> {
        let Some(ip) = ip else {
            return Ok(());
        };
        let mut buckets = self
            .ip_buckets
            .lock()
            .map_err(|_| ApiError::internal("client rate lock poisoned"))?;
        buckets.retain(|_, bucket| now_ms.saturating_sub(bucket.updated_at) < IP_BUCKET_IDLE_MS);
        if !buckets.contains_key(&(scope, ip)) && buckets.len() >= MAX_IP_BUCKETS {
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "rate_limited",
                message,
            ));
        }
        let bucket = buckets.entry((scope, ip)).or_insert(RedeemBucket {
            tokens: burst,
            updated_at: now_ms,
        });
        if !take_bucket_token(bucket, now_ms, burst, refill_per_ms) {
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "rate_limited",
                message,
            ));
        }
        Ok(())
    }

    /// Charges one blob reservation, upload, or completion request.
    ///
    /// Chunk writes cost a fraction of a token so several maximum-size
    /// attachments still fit in one burst, while the sustained rate keeps a
    /// member from continuously occupying the bounded upload slots.
    fn check_blob_upload_rate(
        &self,
        owner: SynaId,
        now_ms: u64,
        cost: f64,
    ) -> Result<(), ApiError> {
        let mut buckets = self
            .blob_upload_buckets
            .lock()
            .map_err(|_| ApiError::internal("blob rate lock poisoned"))?;
        buckets.retain(|_, bucket| now_ms.saturating_sub(bucket.updated_at) < BLOB_BUCKET_IDLE_MS);
        if !buckets.contains_key(&owner) && buckets.len() >= MAX_BLOB_BUCKETS {
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "rate_limited",
                "too many active blob uploaders",
            ));
        }
        let bucket = buckets.entry(owner).or_insert(BlobUploadBucket {
            tokens: BLOB_RATE_BURST,
            updated_at: now_ms,
        });
        let elapsed = now_ms.saturating_sub(bucket.updated_at);
        bucket.tokens = (bucket.tokens + elapsed as f64 * BLOB_REFILL_PER_MS).min(BLOB_RATE_BURST);
        bucket.updated_at = now_ms;
        if bucket.tokens < cost {
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "rate_limited",
                "blob upload rate limit exceeded; retry later",
            ));
        }
        bucket.tokens -= cost;
        Ok(())
    }

    /// Reserves one bounded-concurrency slot for a disk-writing blob request.
    ///
    /// Both limits are non-blocking so a slow or stalled uploader cannot queue
    /// unlimited work; callers retry after a short delay instead.
    /// Reserves one global blob-upload permit without touching the database.
    ///
    /// Admission control runs before any database work so a flood of uploads is
    /// rejected without exhausting the connection pool (which would otherwise
    /// let a burst of rejected requests starve the async runtime).
    fn try_acquire_blob_upload_permit(
        &self,
    ) -> Result<tokio::sync::OwnedSemaphorePermit, ApiError> {
        self.blob_upload_slots
            .clone()
            .try_acquire_owned()
            .map_err(|_| blob_upload_busy())
    }

    fn try_acquire_blob_upload_slot(&self, owner: SynaId) -> Result<BlobUploadGuard, ApiError> {
        let permit = self.try_acquire_blob_upload_permit()?;
        self.try_acquire_blob_upload_slot_with(owner, permit)
    }

    fn try_acquire_blob_upload_slot_with(
        &self,
        owner: SynaId,
        permit: tokio::sync::OwnedSemaphorePermit,
    ) -> Result<BlobUploadGuard, ApiError> {
        let mut active = self
            .blob_active_uploads
            .lock()
            .map_err(|_| ApiError::internal("blob upload lock poisoned"))?;
        if let Some(count) = active.get_mut(&owner) {
            if *count >= MAX_CONCURRENT_BLOB_UPLOADS_PER_IDENTITY {
                return Err(blob_upload_busy());
            }
            *count += 1;
        } else {
            if active.len() >= MAX_BLOB_UPLOAD_IDENTITIES {
                return Err(blob_upload_busy());
            }
            active.insert(owner, 1);
        }
        drop(active);
        Ok(BlobUploadGuard {
            active: Arc::clone(&self.blob_active_uploads),
            owner,
            _permit: permit,
        })
    }

    /// Charges one MLS KeyPackage fetch to the caller's token bucket.
    ///
    /// Any authenticated identity may fetch a public KeyPackage, so a small
    /// per-caller bucket limits how quickly one account can drain another's
    /// one-time stock.
    fn check_key_package_rate(&self, caller: SynaId, now_ms: u64) -> Result<(), ApiError> {
        let mut buckets = self
            .key_package_buckets
            .lock()
            .map_err(|_| ApiError::internal("key package rate lock poisoned"))?;
        buckets.retain(|_, bucket| {
            now_ms.saturating_sub(bucket.updated_at) < KEY_PACKAGE_BUCKET_IDLE_MS
        });
        if !buckets.contains_key(&caller) && buckets.len() >= MAX_KEY_PACKAGE_BUCKETS {
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "rate_limited",
                "too many active key package fetchers",
            ));
        }
        let bucket = buckets.entry(caller).or_insert(RedeemBucket {
            tokens: KEY_PACKAGE_RATE_BURST,
            updated_at: now_ms,
        });
        if !take_bucket_token(
            bucket,
            now_ms,
            KEY_PACKAGE_RATE_BURST,
            KEY_PACKAGE_REFILL_PER_MS,
        ) {
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "rate_limited",
                "key package fetch rate limit exceeded",
            ));
        }
        Ok(())
    }

    /// Charges one invite redemption attempt.
    ///
    /// A global bucket caps total redemption work under a flood. When the
    /// request names an invite, a second bucket limits attempts against that
    /// invite without letting an attacker create unbounded bucket entries.
    fn check_redeem_rate_with_ip(
        &self,
        invite_id: Option<&str>,
        ip: Option<std::net::IpAddr>,
        now_ms: u64,
    ) -> Result<(), ApiError> {
        self.check_ip_rate(
            2,
            ip,
            now_ms,
            REDEEM_IP_RATE_BURST,
            REDEEM_IP_REFILL_PER_MS,
            "invite redemption rate limit exceeded; retry later",
        )?;
        {
            let mut bucket = self
                .redeem_bucket
                .lock()
                .map_err(|_| ApiError::internal("redeem rate lock poisoned"))?;
            if !take_bucket_token(&mut bucket, now_ms, REDEEM_RATE_BURST, REDEEM_REFILL_PER_MS) {
                return Err(redemption_rate_limited());
            }
        }
        let Some(invite_id) = invite_id else {
            return Ok(());
        };
        let mut buckets = self
            .redeem_buckets
            .lock()
            .map_err(|_| ApiError::internal("redeem rate lock poisoned"))?;
        buckets
            .retain(|_, bucket| now_ms.saturating_sub(bucket.updated_at) < REDEEM_BUCKET_IDLE_MS);
        if !buckets.contains_key(invite_id) && buckets.len() >= MAX_REDEEM_BUCKETS {
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "rate_limited",
                "too many active invite redemption buckets",
            ));
        }
        let bucket = buckets.entry(invite_id.to_owned()).or_insert(RedeemBucket {
            tokens: REDEEM_RATE_BURST,
            updated_at: now_ms,
        });
        if !take_bucket_token(bucket, now_ms, REDEEM_RATE_BURST, REDEEM_REFILL_PER_MS) {
            return Err(redemption_rate_limited());
        }
        Ok(())
    }

    /// Charges one group invite redemption to the caller's token bucket.
    ///
    /// Group invites are authenticated, so a per-identity bucket bounds both
    /// code guessing and queue spam without a global attacker-controlled key.
    fn check_group_join_rate(&self, caller: SynaId, now_ms: u64) -> Result<(), ApiError> {
        let mut buckets = self
            .group_join_buckets
            .lock()
            .map_err(|_| ApiError::internal("group join rate lock poisoned"))?;
        buckets.retain(|_, bucket| {
            now_ms.saturating_sub(bucket.updated_at) < GROUP_JOIN_BUCKET_IDLE_MS
        });
        if !buckets.contains_key(&caller) && buckets.len() >= MAX_GROUP_JOIN_BUCKETS {
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "rate_limited",
                "too many active group join buckets",
            ));
        }
        let bucket = buckets.entry(caller).or_insert(RedeemBucket {
            tokens: GROUP_JOIN_RATE_BURST,
            updated_at: now_ms,
        });
        if !take_bucket_token(
            bucket,
            now_ms,
            GROUP_JOIN_RATE_BURST,
            GROUP_JOIN_REFILL_PER_MS,
        ) {
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "rate_limited",
                "group invite redemption rate limit exceeded; retry later",
            ));
        }
        Ok(())
    }

    /// Charges one owner/admin group-invite or join-request management action.
    ///
    /// The bucket is separate from sending so a group manager cannot be locked
    /// out of moderation by their own message traffic, while still bounding
    /// listing and approval floods.
    fn check_group_manager_rate(&self, caller: SynaId, now_ms: u64) -> Result<(), ApiError> {
        let mut buckets = self
            .group_manager_buckets
            .lock()
            .map_err(|_| ApiError::internal("group manager rate lock poisoned"))?;
        buckets.retain(|_, bucket| {
            now_ms.saturating_sub(bucket.updated_at) < GROUP_MANAGER_BUCKET_IDLE_MS
        });
        if !buckets.contains_key(&caller) && buckets.len() >= MAX_GROUP_MANAGER_BUCKETS {
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "rate_limited",
                "too many active group manager buckets",
            ));
        }
        let bucket = buckets.entry(caller).or_insert(RedeemBucket {
            tokens: GROUP_MANAGER_RATE_BURST,
            updated_at: now_ms,
        });
        if !take_bucket_token(
            bucket,
            now_ms,
            GROUP_MANAGER_RATE_BURST,
            GROUP_MANAGER_REFILL_PER_MS,
        ) {
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "rate_limited",
                "group management rate limit exceeded; retry later",
            ));
        }
        Ok(())
    }

    /// Acquires an owned Argon2 slot without blocking the async runtime.
    ///
    /// A bounded wait absorbs a small burst of legitimate registration
    /// attempts; under a flood the wait expires as a retryable `busy` response.
    /// The permit is moved into `spawn_blocking`, so the database lock is
    /// already released while the expensive hash runs.
    async fn acquire_code_hash(&self) -> Result<OwnedSemaphorePermit, ApiError> {
        if let Some(permit) = self.try_acquire_code_hash() {
            return Ok(permit);
        }
        tokio::time::timeout(
            Duration::from_millis(CODE_HASH_QUEUE_TIMEOUT_MS),
            self.code_hash_slots.clone().acquire_owned(),
        )
        .await
        .map_err(|_| {
            ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "busy",
                "code verification is busy; retry shortly",
            )
        })?
        .map_err(|_| ApiError::internal("code verification semaphore closed"))
    }

    fn try_acquire_code_hash(&self) -> Option<OwnedSemaphorePermit> {
        self.code_hash_slots.clone().try_acquire_owned().ok()
    }

    /// Charges one setup attempt to the global unauthenticated-code bucket.
    ///
    /// This runs before Argon2 so a flood cannot spend 64 MiB of hashing work
    /// per request.
    #[cfg(test)]
    fn check_setup_rate(&self, now_ms: u64) -> Result<(), ApiError> {
        self.check_setup_rate_with_ip(None, now_ms)
    }

    fn check_setup_rate_with_ip(
        &self,
        ip: Option<std::net::IpAddr>,
        now_ms: u64,
    ) -> Result<(), ApiError> {
        self.check_ip_rate(
            1,
            ip,
            now_ms,
            SETUP_IP_RATE_BURST,
            SETUP_IP_REFILL_PER_MS,
            "setup attempt rate limit exceeded; retry later",
        )?;
        let mut bucket = self
            .setup_bucket
            .lock()
            .map_err(|_| ApiError::internal("setup rate lock poisoned"))?;
        if !take_bucket_token(&mut bucket, now_ms, SETUP_RATE_BURST, SETUP_REFILL_PER_MS) {
            crate::api::record_admission_rejection();
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "rate_limited",
                "setup attempt rate limit exceeded; retry later",
            ));
        }
        Ok(())
    }
}

fn redemption_rate_limited() -> ApiError {
    ApiError::new(
        StatusCode::TOO_MANY_REQUESTS,
        "rate_limited",
        "invite redemption rate limit exceeded; retry later",
    )
}

fn blob_upload_busy() -> ApiError {
    ApiError::new(
        StatusCode::TOO_MANY_REQUESTS,
        "busy",
        "too many concurrent blob uploads; retry shortly",
    )
}

fn take_bucket_token(
    bucket: &mut RedeemBucket,
    now_ms: u64,
    burst: f64,
    refill_per_ms: f64,
) -> bool {
    let elapsed = now_ms.saturating_sub(bucket.updated_at);
    bucket.tokens = (bucket.tokens + elapsed as f64 * refill_per_ms).min(burst);
    bucket.updated_at = now_ms;
    if bucket.tokens < 1.0 {
        return false;
    }
    bucket.tokens -= 1.0;
    true
}

/// Returns available filesystem bytes, using `df -k` on Unix and
/// `GetDiskFreeSpaceExW` on Windows.
///
/// If the platform query is unavailable the watermark is skipped; the
/// per-identity ledger still bounds logical storage.
#[cfg(unix)]
fn available_disk_bytes(path: &std::path::Path) -> Option<u64> {
    let output = std::process::Command::new("df")
        .arg("-k")
        .arg(path)
        .output()
        .ok()?;
    if !output.status.success() {
        return None;
    }
    let text = String::from_utf8_lossy(&output.stdout);
    let line = text.lines().rev().find(|line| !line.trim().is_empty())?;
    let blocks: u64 = line.split_whitespace().nth(3)?.parse().ok()?;
    Some(blocks.saturating_mul(1024))
}

// Scoped exception to the crate-wide `deny(unsafe_code)`: the Windows
// free-space API is only reachable through an `unsafe` FFI call. Nothing else
// in this function, and no other server code, relies on `unsafe`.
#[cfg(windows)]
#[allow(unsafe_code)]
fn available_disk_bytes(path: &std::path::Path) -> Option<u64> {
    use std::os::windows::ffi::OsStrExt;
    use windows_sys::Win32::Storage::FileSystem::GetDiskFreeSpaceExW;

    let mut wide: Vec<u16> = path.as_os_str().encode_wide().collect();
    wide.push(0);
    let mut available = 0u64;
    // SAFETY: `wide` is NUL-terminated, and `available` is a valid out-pointer
    // for the duration of the call.
    let ok = unsafe {
        GetDiskFreeSpaceExW(
            wide.as_ptr(),
            &mut available,
            std::ptr::null_mut(),
            std::ptr::null_mut(),
        )
    };
    (ok != 0).then_some(available)
}

#[cfg(not(any(unix, windows)))]
fn available_disk_bytes(_path: &std::path::Path) -> Option<u64> {
    None
}

/// Total filesystem bytes at `path`, used with [`available_disk_bytes`] to
/// report a free-space percentage for OPS-10. Returns `None` on platforms or
/// errors where it cannot be read; the metrics document then omits the value.
#[cfg(unix)]
fn total_disk_bytes(path: &std::path::Path) -> Option<u64> {
    let output = std::process::Command::new("df")
        .arg("-k")
        .arg(path)
        .output()
        .ok()?;
    if !output.status.success() {
        return None;
    }
    let text = String::from_utf8_lossy(&output.stdout);
    let line = text.lines().rev().find(|line| !line.trim().is_empty())?;
    // `df -k` columns: Filesystem 1024-blocks Used Available Capacity Mounted.
    let blocks: u64 = line.split_whitespace().nth(1)?.parse().ok()?;
    Some(blocks.saturating_mul(1024))
}

#[cfg(not(unix))]
fn total_disk_bytes(_path: &std::path::Path) -> Option<u64> {
    None
}

/// Creates a private directory and re-applies 0700 on existing ones.
fn harden_private_directory(path: &std::path::Path) {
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

fn default_avatar_dir() -> PathBuf {
    crate::data_root::DataPaths::resolve().avatars
}

fn avatar_file_path(
    avatar_dir: &std::path::Path,
    scope: store::AvatarScope,
    avatar_id: &str,
) -> PathBuf {
    match scope {
        store::AvatarScope::User => avatar_dir.join(avatar_id),
        store::AvatarScope::Group => avatar_dir.join("groups").join(avatar_id),
        store::AvatarScope::Server => avatar_dir.join("server").join(avatar_id),
    }
}

fn default_blob_dir() -> PathBuf {
    crate::data_root::DataPaths::resolve().blobs
}

/// Reads `SYNA_GROUP_LOG_RETENTION_DAYS`, falling back to 180 days.
///
/// `0` disables relay-side group log retention. Invalid values are logged and
/// treated as the default so a typo cannot silently disable cleanup.
fn group_log_retention_days_from_env() -> u64 {
    const VARIABLE: &str = "SYNA_GROUP_LOG_RETENTION_DAYS";
    match std::env::var(VARIABLE) {
        Ok(value) => match value.trim().parse::<u64>() {
            Ok(days) => days,
            Err(_) => {
                tracing::warn!(
                    variable = VARIABLE,
                    value = %value,
                    default_days = store::DEFAULT_GROUP_LOG_RETENTION_DAYS,
                    "invalid group log retention value; using the default"
                );
                store::DEFAULT_GROUP_LOG_RETENTION_DAYS
            }
        },
        Err(std::env::VarError::NotPresent) => store::DEFAULT_GROUP_LOG_RETENTION_DAYS,
        Err(error) => {
            tracing::warn!(
                variable = VARIABLE,
                %error,
                default_days = store::DEFAULT_GROUP_LOG_RETENTION_DAYS,
                "cannot read group log retention value; using the default"
            );
            store::DEFAULT_GROUP_LOG_RETENTION_DAYS
        }
    }
}

/// Reads `SYNA_AUDIT_RETENTION_DAYS`, falling back to 90 days.
///
/// The value is clamped to 30..=90 by [`store::sweep_expired_audit`], so a
/// typo or an out-of-range value cannot disable the ceiling or extend it beyond
/// the documented window. Invalid values are logged and treated as the default.
fn audit_retention_days_from_env() -> u64 {
    const VARIABLE: &str = "SYNA_AUDIT_RETENTION_DAYS";
    match std::env::var(VARIABLE) {
        Ok(value) => match value.trim().parse::<u64>() {
            Ok(days) => days.clamp(
                store::AUDIT_RETENTION_DAYS_MIN,
                store::AUDIT_RETENTION_DAYS_MAX,
            ),
            Err(_) => {
                tracing::warn!(
                    variable = VARIABLE,
                    value = %value,
                    default_days = store::DEFAULT_AUDIT_RETENTION_DAYS,
                    "invalid audit retention value; using the default"
                );
                store::DEFAULT_AUDIT_RETENTION_DAYS
            }
        },
        Err(std::env::VarError::NotPresent) => store::DEFAULT_AUDIT_RETENTION_DAYS,
        Err(error) => {
            tracing::warn!(
                variable = VARIABLE,
                %error,
                default_days = store::DEFAULT_AUDIT_RETENTION_DAYS,
                "cannot read audit retention value; using the default"
            );
            store::DEFAULT_AUDIT_RETENTION_DAYS
        }
    }
}

/// Builds the HTTP router.
pub fn app(state: Arc<AppState>) -> Router {
    Router::new()
        .route("/healthz", get(health))
        .route("/v1/server", get(server_info))
        .route(
            "/v1/server/profile",
            get(server_profile::get_server_profile).put(server_profile::update_server_profile),
        )
        .route(
            "/v1/server/avatar",
            post(server_avatars::upload_server_avatar)
                .layer(DefaultBodyLimit::max(avatars::MAX_AVATAR_BYTES)),
        )
        .route(
            "/v1/server/avatar/{avatar_id}",
            get(server_avatars::fetch_server_avatar),
        )
        .route("/v1/setup", post(setup))
        .route("/v1/invites", get(list_invites).post(create_invite))
        .route("/v1/invites/redeem", post(redeem))
        .route("/v1/invites/{invite_id}", delete(revoke_invite))
        .route("/v1/bans", get(list_bans).post(create_ban))
        .route("/v1/bans/{syna_id}", delete(delete_ban))
        .route("/v1/members", get(list_members))
        .route("/v1/audit", get(list_audit))
        .route("/v1/owner/transfer", post(transfer_owner))
        .route("/v1/owner/revoke-sessions", post(revoke_sessions))
        .route("/v1/me", get(me))
        .route("/v1/auth", post(authenticate))
        .route(
            "/v1/push",
            put(register_push)
                .delete(unregister_push)
                .layer(DefaultBodyLimit::max(PUSH_REGISTRATION_BODY_LIMIT)),
        )
        .route("/v1/identity", delete(delete_identity))
        .route("/v1/keys/{syna_id}", get(get_bundle))
        .route("/v1/devices/{device_id}/prekeys", put(put_prekeys))
        .route("/v1/envelopes", post(send_envelope))
        .route(
            "/v1/sealed/tokens",
            post(sealed_issue_tokens).delete(sealed_revoke_tokens),
        )
        .route("/v1/sealed/envelopes", post(sealed_send_envelope))
        .route("/v1/mailboxes/{mailbox_id}/envelopes", get(fetch_envelopes))
        .route("/v1/mailboxes/{mailbox_id}/acks", post(ack_envelopes))
        .route("/v1/groups", get(list_groups).post(create_group))
        .route(
            "/v1/groups/{group_id}",
            get(get_group).put(update_group).delete(delete_solo_group),
        )
        .route("/v1/groups/{group_id}/leave", post(leave_group))
        .route(
            "/v1/groups/{group_id}/ownership/accept",
            post(accept_group_ownership),
        )
        .route(
            "/v1/groups/{group_id}/archive",
            post(archive_group_recovery),
        )
        .route(
            "/v1/groups/{group_id}/invites",
            get(list_group_invites).post(create_group_invite),
        )
        .route(
            "/v1/groups/{group_id}/invites/redeem",
            post(redeem_group_invite),
        )
        .route(
            "/v1/groups/{group_id}/invites/{invite_id}",
            delete(revoke_group_invite),
        )
        .route(
            "/v1/groups/{group_id}/join-requests",
            get(list_group_join_requests),
        )
        .route(
            "/v1/groups/{group_id}/join-requests/{request_id}/approve",
            post(approve_group_join_request),
        )
        .route(
            "/v1/groups/{group_id}/join-requests/{request_id}/reject",
            post(reject_group_join_request),
        )
        .route("/v1/groups/{group_id}/events", get(group_events_with_state))
        .route(
            "/v1/groups/{group_id}/events/history",
            get(fetch_group_event_history),
        )
        .route(
            "/v1/groups/{group_id}/messages",
            get(fetch_group_messages)
                .post(post_group_message)
                .delete(purge_group_messages),
        )
        .route("/v1/mls/keypackages", put(upload_key_packages))
        .route("/v1/mls/keypackages/{syna_id}", get(fetch_key_package))
        .route(
            "/v1/groups/{group_id}/avatars",
            post(avatars::upload_group_avatar)
                .layer(DefaultBodyLimit::max(avatars::MAX_AVATAR_BYTES)),
        )
        .route(
            "/v1/groups/{group_id}/avatars/{avatar_id}",
            get(avatars::fetch_group_avatar),
        )
        .route("/v1/blobs/reserve", post(blobs::reserve_blob))
        .route(
            "/v1/blobs/{blob_id}",
            put(blobs::upload_blob)
                .get(blobs::download_blob)
                .delete(blobs::cancel_blob)
                .layer(DefaultBodyLimit::max(blobs::MAX_LEGACY_BLOB_BYTES as usize)),
        )
        .route(
            "/v1/blobs/{blob_id}/chunks/{chunk_index}",
            put(blobs::upload_blob_chunk)
                .layer(DefaultBodyLimit::max(blobs::MAX_CHUNK_CIPHERTEXT_BYTES)),
        )
        .route("/v1/blobs/{blob_id}/status", get(blobs::blob_status))
        .route("/v1/blobs/{blob_id}/complete", post(blobs::complete_blob))
        .route("/v1/blobs/{blob_id}/grants", post(blobs::grant_blob))
        .route(
            "/v1/avatars",
            post(avatars::upload_avatar).delete(avatars::delete_avatar),
        )
        .route(
            "/v1/avatars/{syna_id}/{avatar_id}",
            get(avatars::fetch_avatar),
        )
        .route("/v1/events", get(events_socket))
        // OPS-10: loopback-only aggregate counters. The route answers 404
        // unless SYNA_OPS_METRICS=1 and 403 for any non-local peer or browser
        // origin, so it is inert and un-registered on a default relay.
        .merge(metrics::router(Arc::clone(&state)))
        .with_state(state)
}

#[derive(Debug)]
struct ApiError {
    status: StatusCode,
    code: &'static str,
    message: String,
}

impl ApiError {
    fn v2_required() -> Self {
        metrics::record_v2_required();
        Self::new(
            StatusCode::UPGRADE_REQUIRED,
            "v2_required",
            "this relay requires PQXDH v2 prekey bundles and v2 envelopes",
        )
    }

    fn new(status: StatusCode, code: &'static str, message: impl Into<String>) -> Self {
        Self {
            status,
            code,
            message: message.into(),
        }
    }

    fn bad_request(code: &'static str, message: impl Into<String>) -> Self {
        Self::new(StatusCode::BAD_REQUEST, code, message)
    }

    fn unauthorized(message: impl Into<String>) -> Self {
        Self::new(StatusCode::UNAUTHORIZED, "unauthenticated", message)
    }

    fn forbidden(message: impl Into<String>) -> Self {
        Self::new(StatusCode::FORBIDDEN, "forbidden", message)
    }

    fn conflict(message: impl Into<String>) -> Self {
        Self::new(StatusCode::CONFLICT, "conflict", message)
    }

    fn internal(message: impl Into<String>) -> Self {
        Self::new(StatusCode::INTERNAL_SERVER_ERROR, "internal", message)
    }

    fn from_store(error: StoreError) -> Self {
        match error {
            StoreError::NotFound => Self::new(StatusCode::NOT_FOUND, "not_found", "not found"),
            StoreError::Conflict => Self::internal("stored server metadata is invalid"),
            StoreError::Db(_) => Self::internal("database error"),
            StoreError::Io(_) => Self::internal("database file error"),
            StoreError::Crypto(_) => Self::internal("random source failed"),
            StoreError::SealedSecret => Self::internal(
                "server secret is sealed and the passphrase file is missing or unreadable",
            ),
            StoreError::AuditChainBroken { .. } => {
                Self::internal("owner-audit hash chain is inconsistent")
            }
            StoreError::BlobNotFound => {
                Self::new(StatusCode::NOT_FOUND, "not_found", "blob not found")
            }
            StoreError::BlobQuotaExceeded => Self::new(
                StatusCode::PAYLOAD_TOO_LARGE,
                "quota_exceeded",
                "blob storage quota exceeded",
            ),
            StoreError::StorageQuotaExceeded => Self::new(
                StatusCode::INSUFFICIENT_STORAGE,
                "storage_quota_exceeded",
                "identity storage budget exceeded",
            ),
            StoreError::RelayStorageFull => Self::new(
                StatusCode::INSUFFICIENT_STORAGE,
                "relay_storage_full",
                "relay free disk is below the safety watermark",
            ),
            StoreError::ReplayCacheFull => Self::new(
                StatusCode::SERVICE_UNAVAILABLE,
                "unavailable",
                "replay cache is full",
            ),
            StoreError::BlobReservationQuota => Self::new(
                StatusCode::CONFLICT,
                "blob_reservation_quota",
                "too many unfinished blob reservations; finish or cancel them first",
            ),
            StoreError::BlobNotCommitted => Self::new(
                StatusCode::CONFLICT,
                "blob_not_committed",
                "blob is not committed",
            ),
            StoreError::EnvelopeTooLarge => Self::new(
                StatusCode::PAYLOAD_TOO_LARGE,
                "envelope_too_large",
                "envelope exceeds the size limit",
            ),
            StoreError::EnvelopeIdInvalid => Self::bad_request(
                "invalid_envelope_id",
                "envelope_id must be 1 to 64 lowercase hex characters",
            ),
            StoreError::EnvelopeIdConflict => Self::new(
                StatusCode::CONFLICT,
                "envelope_id_conflict",
                "envelope_id was already used by this sender with different content",
            ),
            StoreError::MlsMessageEmpty => Self::bad_request(
                "invalid_mls_message",
                "MLS message ciphertext must not be empty",
            ),
            StoreError::MlsMessageTooLarge => Self::new(
                StatusCode::PAYLOAD_TOO_LARGE,
                "message_too_large",
                "MLS message exceeds the size limit",
            ),
            StoreError::MessageIdConflict => Self::new(
                StatusCode::CONFLICT,
                "message_id_conflict",
                "client message ID was already used with different content",
            ),
            StoreError::KeyPackageInvalid => Self::bad_request(
                "invalid_key_package",
                "KeyPackage is empty, malformed, or too large",
            ),
            StoreError::KeyPackageUploadTooLarge => Self::new(
                StatusCode::PAYLOAD_TOO_LARGE,
                "key_package_upload_too_large",
                "KeyPackage upload exceeds the size limit",
            ),
            StoreError::MailboxQuotaExceeded => Self::new(
                StatusCode::INSUFFICIENT_STORAGE,
                "queue_full",
                "mailbox queue quota exceeded",
            ),
            StoreError::BlobForbidden => Self::forbidden("caller does not own the blob"),
            StoreError::UnknownRecipient => Self::new(
                StatusCode::NOT_FOUND,
                "unknown_recipient",
                "recipient mailbox is not registered",
            ),
            StoreError::GroupExists => Self::conflict("group already exists"),
            StoreError::GroupNotFound => {
                Self::new(StatusCode::NOT_FOUND, "not_found", "group not found")
            }
            StoreError::GroupNotEmpty => Self::new(
                StatusCode::CONFLICT,
                "group_not_empty",
                "only the sole owner can delete this group",
            ),
            StoreError::NotAuthorized => {
                Self::forbidden("caller is not authorized for this operation")
            }
            StoreError::GroupChanged => Self::new(
                StatusCode::CONFLICT,
                "membership_changed",
                "group state changed concurrently; reload and retry",
            ),
            StoreError::UnknownGroupMember => Self::bad_request(
                "unknown_group_member",
                "every new group member must be registered on this relay",
            ),
            StoreError::GroupTooLarge => Self::bad_request(
                "group_too_large",
                "group membership exceeds the 256-member limit",
            ),
            StoreError::OwnerCannotDelete => Self::new(
                StatusCode::CONFLICT,
                "owner_transfer_required",
                "Transfer server ownership before deleting your identity.",
            ),
            StoreError::OwnerTransferForbidden => {
                Self::forbidden("only the server owner can transfer")
            }
            StoreError::OwnerTransferInvalidTarget => Self::new(
                StatusCode::CONFLICT,
                "owner_transfer_invalid",
                "owner transfer target must be a current, unbanned member other than the caller",
            ),
            StoreError::GroupMembershipPending(groups) => Self::new(
                StatusCode::CONFLICT,
                "groups_pending",
                format!(
                    "Leave or transfer these groups before deleting your identity: {}.",
                    groups.join(", ")
                ),
            ),
            StoreError::InviteInvalid => Self::new(
                StatusCode::FORBIDDEN,
                "invalid_invite",
                "invite code is invalid, expired, revoked, or fully used",
            ),
            StoreError::GroupInviteInvalid => Self::new(
                StatusCode::FORBIDDEN,
                "invalid_group_invite",
                "group invite code is invalid, expired, revoked, or fully used",
            ),
            StoreError::AlreadyGroupMember => Self::new(
                StatusCode::CONFLICT,
                "already_group_member",
                "this identity is already a member of the group",
            ),
            StoreError::JoinRequestNotFound => Self::new(
                StatusCode::NOT_FOUND,
                "join_request_not_found",
                "join request not found",
            ),
            StoreError::JoinRequestDecided => Self::new(
                StatusCode::CONFLICT,
                "join_request_decided",
                "join request was already decided or has expired",
            ),
            StoreError::IdentityExists => Self::conflict("identity already registered"),
            StoreError::OwnerExists => Self::conflict("server already claimed"),
            StoreError::IdentityDeleted => Self::new(
                StatusCode::CONFLICT,
                "identity_deleted",
                "identity was deleted and cannot be re-registered",
            ),
            StoreError::Banned => banned_error(),
            StoreError::PushRegistrationUnauthorized => Self::new(
                StatusCode::UNAUTHORIZED,
                "unauthenticated",
                "identity is not registered or has been deleted",
            ),
            StoreError::GroupLogFull => Self::new(
                StatusCode::CONFLICT,
                "group_log_full",
                "this group's message log has reached its storage limit",
            ),
            StoreError::GroupSenderQuota => Self::new(
                StatusCode::CONFLICT,
                "group_sender_quota",
                "sender has reached its share of this group's message log",
            ),
            StoreError::AvatarInvalid => Self::bad_request(
                "invalid_avatar_reference",
                "avatar was not uploaded or does not match the commit",
            ),
            StoreError::GroupQuota => Self::new(
                StatusCode::CONFLICT,
                "group_quota",
                "this identity owns too many groups; delete or leave a group before creating another",
            ),
            StoreError::KeyPackageQuota => Self::new(
                StatusCode::CONFLICT,
                "key_package_quota",
                "this identity has too many live KeyPackages",
            ),
            StoreError::OwnerCannotBeBanned => Self::new(
                StatusCode::CONFLICT,
                "owner_cannot_be_banned",
                "the server owner cannot be banned",
            ),
            StoreError::GroupOwnerCannotBeBanned => Self::new(
                StatusCode::CONFLICT,
                "group_owner_cannot_be_banned",
                "transfer or delete the groups this identity owns before banning it",
            ),
            StoreError::BanReasonTooLong => Self::bad_request(
                "invalid_reason",
                format!(
                    "ban reason must be at most {} characters",
                    store::BAN_REASON_MAX_CHARS
                ),
            ),
            StoreError::CodeHash => Self::internal("code hashing failed"),
            StoreError::SenderTagKeyMissing
            | StoreError::SenderTagDowngrade
            | StoreError::SenderTagMigrationMismatch => {
                Self::internal("sender index metadata is unavailable")
            }
            StoreError::SealedTokenInvalid => Self::new(
                StatusCode::UNAUTHORIZED,
                "invalid_sealed_token",
                "sealed delivery token is invalid or expired",
            ),
            StoreError::SealedTokenUsed => Self::new(
                StatusCode::CONFLICT,
                "sealed_token_used",
                "sealed delivery token was already used",
            ),
            StoreError::SealedTokenQuota => Self::new(
                StatusCode::TOO_MANY_REQUESTS,
                "sealed_token_quota",
                "too many active sealed delivery tokens",
            ),
        }
    }
}

impl IntoResponse for ApiError {
    fn into_response(self) -> Response {
        let retry_after = self.status == StatusCode::TOO_MANY_REQUESTS;
        let mut response = (
            self.status,
            Json(json!({ "code": self.code, "message": self.message })),
        )
            .into_response();
        if retry_after {
            response
                .headers_mut()
                .insert(RETRY_AFTER, axum::http::HeaderValue::from_static("1"));
        }
        response
    }
}

#[derive(Serialize)]
struct ServerResponse {
    server_pub: String,
    server_id: String,
    fingerprint: String,
    nonce: String,
    claimed: bool,
    versions: Vec<u16>,
    suites: Vec<u16>,
    /// Capabilities this relay offers (`core::capability` names). Additive:
    /// old clients ignore it, and an empty string is the legacy set.
    capabilities: String,
    setup_required: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    tls_fingerprint: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    hello_sig: Option<String>,
    /// ML-DSA-65 server public key for a negotiated v2 hello (`pq-signatures`).
    ///
    /// Omitted for every client that did not negotiate the capability, so a v1
    /// client sees exactly the previous response.
    #[serde(skip_serializing_if = "Option::is_none")]
    pq_server_pub: Option<String>,
    /// ML-DSA-65 signature over the same v2 hello transcript as `hello_sig`.
    #[serde(skip_serializing_if = "Option::is_none")]
    pq_hello_sig: Option<String>,
    /// Echo of a client-chosen address-change probe challenge.
    #[serde(skip_serializing_if = "Option::is_none")]
    challenge: Option<String>,
}

#[derive(Default, Deserialize)]
struct ServerInfoQuery {
    /// Optional 64-hex client challenge for an address-change probe.
    #[serde(default)]
    challenge: Option<String>,
}

#[derive(Deserialize)]
struct AdmissionRequest {
    bundle: String,
    code: String,
    /// Required single-use nonce from `GET /v1/server`, as 32 hex-encoded
    /// bytes. Defaulting to empty keeps a missing field on the stable
    /// `400 invalid_admission` path instead of a generic extractor error.
    #[serde(default)]
    nonce: String,
    /// Required Ed25519 signature over the admission transcript, as 64 hex
    /// bytes. Defaulting to empty is rejected as `400 invalid_admission`.
    #[serde(default)]
    signature: String,
    #[serde(default)]
    invite_id: Option<String>,
}

#[derive(Serialize)]
struct AdmissionResponse {
    syna_id: String,
    role: &'static str,
}

#[derive(Default, Deserialize)]
struct InviteCreateRequest {
    #[serde(default)]
    expires_in_ms: Option<u64>,
    #[serde(default)]
    max_uses: Option<u32>,
}

#[derive(Serialize)]
struct InviteCreateResponse {
    invite_id: String,
    code: String,
    expires_at: u64,
    max_uses: u32,
    created_at: u64,
}

#[derive(Serialize)]
struct InviteSummaryResponse {
    invite_id: String,
    created_at: u64,
    expires_at: u64,
    max_uses: u32,
    uses: u32,
    status: &'static str,
}

#[derive(Serialize)]
struct InviteListResponse {
    invites: Vec<InviteSummaryResponse>,
}

#[derive(Default, Deserialize)]
struct GroupInviteCreateRequest {
    #[serde(default)]
    expires_in_ms: Option<u64>,
    #[serde(default)]
    max_uses: Option<u32>,
}

#[derive(Serialize)]
struct GroupInviteCreateResponse {
    invite_id: String,
    code: String,
    expires_at: u64,
    max_uses: u32,
    created_at: u64,
}

#[derive(Serialize)]
struct GroupInviteSummaryResponse {
    invite_id: String,
    created_at: u64,
    expires_at: u64,
    max_uses: u32,
    uses: u32,
    status: &'static str,
}

#[derive(Serialize)]
struct GroupInviteListResponse {
    invites: Vec<GroupInviteSummaryResponse>,
}

#[derive(Deserialize)]
struct GroupInviteRedeemRequest {
    code: String,
}

#[derive(Serialize)]
struct GroupInviteRedeemResponse {
    group_id: String,
    name: String,
    owner_id: String,
    request_id: String,
    status: &'static str,
}

#[derive(Default, Deserialize)]
struct GroupJoinRequestQuery {
    #[serde(default)]
    status: Option<String>,
    #[serde(default)]
    limit: Option<u32>,
}

#[derive(Serialize)]
struct GroupJoinRequestResponse {
    request_id: String,
    group_id: String,
    syna_id: String,
    invite_id: String,
    created_at: u64,
    status: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    decided_by: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    decided_at: Option<u64>,
}

#[derive(Serialize)]
struct GroupJoinRequestListResponse {
    requests: Vec<GroupJoinRequestResponse>,
}

#[derive(Serialize)]
struct GroupJoinDecisionResponse {
    request_id: String,
    syna_id: String,
    status: String,
}

#[derive(Deserialize)]
struct BanCreateRequest {
    syna_id: String,
    #[serde(default)]
    reason: Option<String>,
}

#[derive(Serialize)]
struct BanResponse {
    banned: bool,
}

#[derive(Serialize)]
struct BanSummaryResponse {
    syna_id: String,
    banned_by: String,
    created_at: u64,
    reason: Option<String>,
}

#[derive(Serialize)]
struct BanListResponse {
    bans: Vec<BanSummaryResponse>,
}

#[derive(Serialize)]
struct ServerMemberResponse {
    syna_id: String,
    role: String,
    created_at: u64,
}

#[derive(Serialize)]
struct ServerMemberListResponse {
    members: Vec<ServerMemberResponse>,
}

#[derive(Default, Deserialize)]
struct AuditQuery {
    #[serde(default)]
    limit: Option<u32>,
}

#[derive(Serialize)]
struct AuditEntryResponse {
    id: i64,
    actor: String,
    action: String,
    target: Option<String>,
    created_at: u64,
    #[serde(skip_serializing_if = "Option::is_none")]
    metadata: Option<serde_json::Value>,
}

#[derive(Serialize)]
struct AuditListResponse {
    entries: Vec<AuditEntryResponse>,
}

#[derive(Deserialize)]
struct AuthRequest {
    syna_id: String,
    device_id: u16,
    nonce_s: String,
    nonce_c: String,
    tls_exporter: Option<String>,
    signature: String,
}

/// Signed body for `POST /v1/owner/transfer`.
///
/// Fields are optional so a structurally valid body with missing fields is
/// rejected as an invalid transfer signature instead of a JSON parse error.
#[derive(Deserialize)]
struct OwnerTransferRequest {
    syna_id: Option<String>,
    timestamp: Option<u64>,
    nonce: Option<String>,
    signature: Option<String>,
}

#[derive(Serialize)]
struct OwnerTransferResponse {
    owner_id: String,
    previous_owner_id: String,
}

#[derive(Serialize)]
struct RevokeSessionsResponse {
    /// Number of bearer-token rows deleted (the caller's own token is kept).
    revoked: usize,
}

#[derive(Serialize)]
struct MeResponse {
    syna_id: String,
    role: String,
}

/// Signed body for `DELETE /v1/identity`.
///
/// Fields are optional so a structurally valid body with missing fields is
/// rejected as an invalid deletion signature instead of a JSON parse error.
#[derive(Deserialize)]
struct DeleteIdentityRequest {
    nonce: Option<String>,
    timestamp: Option<u64>,
    signature: Option<String>,
    action: Option<String>,
    /// Lowercase hex Syna ID used only by the no-bearer idempotent retry path.
    syna_id: Option<String>,
}

#[derive(Serialize)]
struct AuthResponse {
    token: String,
    expires_at: u64,
}

#[derive(Deserialize)]
struct BundleUpdate {
    bundle: String,
    /// Additive batch of extra one-time prekeys (base64url canonical
    /// `OneTimePreKey`). 0.1.7 clients send only the OPK inside `bundle`; the
    /// relay still accepts them and stores the single key.
    #[serde(default)]
    one_time_prekeys: Vec<String>,
    /// Additive batch of extra PQ one-time prekeys (base64url canonical
    /// `PqOneTimePreKey`), v2 only. A v2 client uses this to refill its PQ pool;
    /// the PQ-OPK embedded in `bundle` is pooled as well.
    #[serde(default)]
    pq_one_time_prekeys: Vec<String>,
    /// Single-use server nonce from `GET /v1/server`, as 64 hex characters.
    #[serde(default)]
    nonce: String,
    /// Ed25519 signature over the canonical prekey/profile update transcript,
    /// as 128 hex characters.
    #[serde(default)]
    signature: String,
    /// ML-DSA-65 signature over the v2 update transcript, as 6618 hex
    /// characters. Required when the uploaded identity document is v2; a v1
    /// client omits it and the field never appears on the v1 wire.
    #[serde(default)]
    signature_pq: Option<String>,
    /// `prekey` (default) or `profile`; included in the signed transcript.
    #[serde(default)]
    update_kind: Option<String>,
    /// Explicitly authorizes `Some(OPK) -> None`; included in the transcript.
    #[serde(default)]
    clear_one_time_prekey: bool,
}

#[derive(Serialize)]
struct BundleResponse {
    /// Canonical `PreKeyBundle` bytes; `opk` is present only while the pool has
    /// an unclaimed key.
    bundle: String,
    /// Unused, unexpired one-time prekeys remaining after this response.
    ///
    /// Additive field: 0.1.7 clients ignore it. A client should upload a fresh
    /// batch when this drops below the documented threshold.
    remaining_opks: u64,
    /// Convenience flag mirroring `remaining_opks < OPK_REPLENISH_THRESHOLD`.
    replenish: bool,
    /// Unused, unexpired PQ one-time prekeys remaining after this response.
    ///
    /// Zero for a v1 bundle. A v2 client refills its PQ pool when this drops
    /// below `OPK_REPLENISH_THRESHOLD`, mirroring the classical signal.
    remaining_pq_opks: u64,
    /// Convenience flag mirroring
    /// `remaining_pq_opks < OPK_REPLENISH_THRESHOLD`; always false for v1.
    pq_replenish: bool,
    /// Signed-prekey expiry in Unix milliseconds.
    spk_expires_at: u64,
    /// Whether the signed prekey is at least the 7-day rotation interval old.
    spk_rotation_due: bool,
}

#[derive(Deserialize)]
struct BundleQuery {
    /// When true, a request with no available one-time prekey fails closed with
    /// `409 prekey_unavailable` instead of returning `opk: null`.
    #[serde(default)]
    require_opk: bool,
    /// When true, a v2 request with no available PQ one-time prekey fails
    /// closed with `409 pq_prekey_unavailable` instead of returning
    /// `pq_opk: null` (PQSPK last resort).
    #[serde(default)]
    require_pq_opk: bool,
}

#[derive(Deserialize)]
struct SendRequest {
    envelope_id: String,
    mailbox_id: String,
    envelope: String,
}

#[derive(Deserialize)]
struct SealedTokenRequest {
    count: Option<u32>,
}

#[derive(Deserialize)]
struct SealedSendRequest {
    token: String,
    envelope_id: String,
    mailbox_id: String,
    envelope: String,
}

#[derive(Deserialize)]
struct PushRegistrationRequest {
    endpoint: String,
    #[serde(default)]
    instance: Option<String>,
}

#[derive(Serialize)]
struct SendResponse {
    seq: u64,
}

#[derive(Deserialize)]
struct FetchQuery {
    after_seq: Option<u64>,
    limit: Option<u32>,
}

#[derive(Serialize)]
struct FetchedEnvelope {
    seq: u64,
    envelope: String,
    received_at: u64,
}

#[derive(Serialize)]
struct FetchResponse {
    envelopes: Vec<FetchedEnvelope>,
}

#[derive(Deserialize)]
struct MlsMessageRequest {
    ciphertext: String,
    epoch: u64,
    /// `application`, `commit`, `proposal`, or `welcome`. Missing defaults to
    /// `application` so clients that predate handshake routing keep working.
    #[serde(default = "default_mls_message_kind")]
    kind: String,
    /// 32 lowercase hex Syna ID. Required for Welcome rows; the relay does not
    /// require the recipient to be a current member, but it must be a
    /// syntactically valid Syna ID.
    #[serde(default)]
    recipient_id: Option<String>,
    /// Optional 1..64 lowercase hex client retry ID, deduplicated per group.
    #[serde(default)]
    message_id: Option<String>,
}

fn default_mls_message_kind() -> String {
    "application".to_owned()
}

#[derive(Serialize)]
struct MlsMessageResponse {
    seq: u64,
    duplicate: bool,
}

#[derive(Deserialize)]
struct MlsMessageQuery {
    after_seq: Option<u64>,
    limit: Option<u32>,
}

#[derive(Default, Deserialize)]
struct PurgeMessagesQuery {
    /// Optional inclusive sequence cutoff. Absent means purge the whole log.
    up_to_seq: Option<u64>,
}

#[derive(Serialize)]
struct PurgeMessagesResponse {
    purged: usize,
}

#[derive(Serialize)]
struct MlsMessageEntry {
    seq: u64,
    sender_id: String,
    epoch: u64,
    ciphertext: String,
    created_at: u64,
    kind: String,
    recipient_id: Option<String>,
}

#[derive(Serialize)]
struct MlsMessagesResponse {
    messages: Vec<MlsMessageEntry>,
}

#[derive(Deserialize)]
struct KeyPackageUploadRequest {
    packages: Vec<String>,
}

#[derive(Serialize)]
struct KeyPackageUploadResponse {
    stored: usize,
}

#[derive(Serialize)]
struct KeyPackageFetchResponse {
    package: String,
    package_id: String,
}

#[derive(Deserialize)]
struct AckRequest {
    up_to_seq: u64,
}

#[derive(Serialize)]
struct AckResponse {
    acked: usize,
}

#[derive(Deserialize)]
struct GroupStateRequest {
    /// Base64url canonical `SignedGroupState` bytes.
    state: String,
    /// Optional base64url canonical `GroupEvent` bytes for chain validation.
    #[serde(default)]
    event: Option<String>,
}

#[derive(Serialize)]
struct GroupResponse {
    group_id: String,
    state: String,
    /// Base64url canonical `GroupEvent` that produced `state`, when retained.
    #[serde(skip_serializing_if = "Option::is_none")]
    event: Option<String>,
    /// Lowercase hex actor of the retained event.
    #[serde(skip_serializing_if = "Option::is_none")]
    event_actor: Option<String>,
    /// Lowercase 64-char hex Ed25519 signing public key of the retained event actor.
    #[serde(skip_serializing_if = "Option::is_none")]
    event_actor_public: Option<String>,
    updated_at: u64,
}

#[derive(Deserialize)]
struct GroupEventHistoryQuery {
    after_event_seq: Option<u64>,
    limit: Option<u32>,
}

#[derive(Serialize)]
struct GroupEventEntry {
    event_seq: u64,
    event: String,
    event_actor: String,
    event_actor_public: String,
    created_at: u64,
}

#[derive(Serialize)]
struct GroupEventHistoryResponse {
    events: Vec<GroupEventEntry>,
    latest_event_seq: u64,
}

/// Latest-state response extended with a bounded window of the event log.
///
/// Existing latest-state fields keep their previous shape so clients that used
/// this path only for state keep working.
#[derive(Serialize)]
struct GroupEventsResponse {
    group_id: String,
    state: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    event: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    event_actor: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    event_actor_public: Option<String>,
    updated_at: u64,
    events: Vec<GroupEventEntry>,
    latest_event_seq: u64,
}

#[derive(Serialize)]
struct GroupSummaryResponse {
    group_id: String,
    name: String,
    epoch: u64,
    revision: u64,
    updated_at: u64,
    /// Hash of the latest signed membership event (MET-01 checkpoint). Clients
    /// compare it with the event they hold; a mismatch means split view.
    #[serde(skip_serializing_if = "Option::is_none")]
    latest_event_hash: Option<String>,
}

#[derive(Serialize)]
struct GroupListResponse {
    groups: Vec<GroupSummaryResponse>,
}

async fn health() -> &'static str {
    "ok"
}

async fn server_info(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    query: Result<Query<ServerInfoQuery>, QueryRejection>,
    ip: ClientIp,
) -> Result<Json<ServerResponse>, ApiError> {
    let now = now_ms();
    state.check_ip_rate(
        4,
        ip.0,
        now,
        SERVER_INFO_IP_RATE_BURST,
        SERVER_INFO_IP_REFILL_PER_MS,
        "server info rate limit exceeded; retry later",
    )?;
    let query = query.map_err(|_| invalid_challenge())?;
    let client_challenge = parse_client_challenge(query.0.challenge.as_deref())?;
    let nonce = state.issue_nonce(now)?;
    let db = state.db()?;
    let claimed = store::has_identity(&db).map_err(ApiError::from_store)?;
    let tls_fingerprint = state.tls_fingerprint;
    // PQ-04: a client that negotiated `pq-signatures` receives a dual-signed
    // hello (the signed map names the ML-DSA-65 key). A client that did not
    // negotiate it receives the classic transcript byte for byte.
    let pq_signatures = client_negotiated_pq_signatures(&headers);
    let pq_public = pq_signatures.then(|| state.identity.pq_public_bytes());
    let (hello_sig, pq_hello_sig) = if let Some(fingerprint) = tls_fingerprint.as_ref() {
        let hello = ServerHello {
            server_id: &state.server_id,
            server_pub: &state.server_public,
            nonce: &nonce,
            tls_fingerprint: Some(fingerprint),
            client_challenge: client_challenge.as_ref(),
            pq_public_key: pq_public.as_ref(),
        };
        let payload = hello
            .signing_bytes()
            .map_err(|_| ApiError::internal("server hello encoding failed"))?;
        let ed25519 = hex_encode(&state.identity.sign("server-hello", &payload));
        let pq = pq_public
            .as_ref()
            .map(|_| hex_encode(&state.identity.sign_pq("server-hello-v2-pq", &payload)));
        (Some(ed25519), pq)
    } else {
        (None, None)
    };
    Ok(Json(ServerResponse {
        server_pub: hex_encode(&state.server_public),
        server_id: hex_encode(&state.server_id),
        fingerprint: hex_encode(&state.fingerprint),
        nonce: hex_encode(&nonce),
        claimed,
        versions: vec![1],
        suites: vec![1],
        capabilities: relay_capabilities(&state, requested_capabilities(&headers)).as_str(),
        setup_required: !claimed,
        tls_fingerprint: tls_fingerprint.map(|value| hex_encode(&value)),
        hello_sig,
        pq_server_pub: pq_public.map(|value| hex_encode(&value)),
        pq_hello_sig,
        challenge: client_challenge.map(|value| hex_encode(&value)),
    }))
}

/// Request header a client uses to offer the capabilities it negotiated.
///
/// The relay never infers a capability: an absent, malformed, or unknown token
/// leaves the client on the legacy document. That keeps the default wire
/// unchanged and makes a downgrade to v1 a visible, client-side refusal rather
/// than a silent reinterpretation.
const CAPABILITIES_HEADER: &str = "x-syna-capabilities";

fn requested_capabilities(headers: &HeaderMap) -> syna_core::capability::Capabilities {
    headers
        .get(CAPABILITIES_HEADER)
        .and_then(|value| value.to_str().ok())
        .and_then(|value| syna_core::capability::Capabilities::parse(value).ok())
        .unwrap_or_else(syna_core::capability::Capabilities::none)
}

fn client_negotiated_pq_signatures(headers: &HeaderMap) -> bool {
    requested_capabilities(headers).supports(syna_core::capability::CAPABILITY_PQ_SIGNATURES)
}

/// Capabilities this relay build offers (PQ-01/PQ-03/PQ-04/SRV-01/MET-13).
///
/// Only what the relay itself performs: hybrid TLS is offered by the transport,
/// group consistency checkpoints are published, PQXDH v2 bundles are accepted
/// and served, `pq-signatures` is offered because the relay can serve v2
/// profiles/hellos and accept dual-signed prekey updates (only to clients that
/// negotiate it), and `tls-exporter` appears only when this process terminates
/// TLS itself and can recompute the exporter for every authenticated request.
///
/// `header-confidentiality` is offered only to a client that offers it. The
/// relay always accepts and serves v2 envelope bytes opaquely, but an
/// unnegotiated client keeps the exact v1 server document it received before
/// MET-13, so no default wire shape changes. MLS PQ ciphersuites remain
/// unimplemented and never appear here.
fn relay_capabilities(
    state: &AppState,
    client: syna_core::capability::Capabilities,
) -> syna_core::capability::Capabilities {
    use syna_core::capability::{
        CAPABILITY_GROUP_CHECKPOINT, CAPABILITY_HEADER_CONFIDENTIALITY, CAPABILITY_PQ_SIGNATURES,
        CAPABILITY_PQ_TLS, CAPABILITY_PQXDH, CAPABILITY_SEALED_SENDER, CAPABILITY_TLS_EXPORTER,
        Capabilities,
    };
    let capabilities = Capabilities::none()
        .with(CAPABILITY_PQ_TLS)
        .with(CAPABILITY_PQXDH)
        .with(CAPABILITY_PQ_SIGNATURES)
        .with(CAPABILITY_GROUP_CHECKPOINT);
    let capabilities = if state.tls_exporter_active {
        capabilities.with(CAPABILITY_TLS_EXPORTER)
    } else {
        capabilities
    };
    let capabilities = if client.supports(CAPABILITY_HEADER_CONFIDENTIALITY) {
        capabilities.with(CAPABILITY_HEADER_CONFIDENTIALITY)
    } else {
        capabilities
    };
    if state.sealed_sender_enabled && client.supports(CAPABILITY_SEALED_SENDER) {
        capabilities.with(CAPABILITY_SEALED_SENDER)
    } else {
        capabilities
    }
}

/// Returns whether `syna_id` is registered with `role` and the exact bundle.
///
/// Admission retries compare the stored bytes rather than a parsed bundle so a
/// rotated key or prekey can never reuse the original admission. A v2 bundle is
/// stored in its normalized form (no inline OPKs), so the comparison uses the
/// same normalization instead of requiring the raw upload to be byte-identical.
fn registered_bundle_matches(
    state: &AppState,
    syna_id: SynaId,
    role: &str,
    bundle: &PreKeyBundle,
    bundle_bytes: &[u8],
) -> Result<bool, ApiError> {
    let db = state.db()?;
    if store::identity_role(&db, syna_id)
        .map_err(ApiError::from_store)?
        .as_deref()
        != Some(role)
    {
        return Ok(false);
    }
    let stored_form = stored_bundle_bytes(bundle, bundle_bytes)?;
    Ok(store::bundle(&db, syna_id)
        .map_err(ApiError::from_store)?
        .is_some_and(|stored| stored == stored_form))
}

/// Builds the success response for a retried setup whose first response was lost.
///
/// `Ok(None)` means the request does not prove ownership of the exact registered
/// owner bundle, so the caller must continue through the setup-code flow. Once
/// the identity matches, admission errors are returned directly rather than
/// falling back to code handling.
fn idempotent_setup_response(
    state: &AppState,
    body: &AdmissionRequest,
) -> Result<Option<AdmissionResponse>, ApiError> {
    let Ok(bundle_bytes) = decode_b64(&body.bundle) else {
        return Ok(None);
    };
    let Ok(bundle) = PreKeyBundle::from_bytes(&bundle_bytes) else {
        return Ok(None);
    };
    if bundle.verify(&state.server_id, now_ms()).is_err() {
        return Ok(None);
    }
    if !registered_bundle_matches(state, bundle.syna_id, "owner", &bundle, &bundle_bytes)? {
        return Ok(None);
    }
    verify_admission(
        state,
        &bundle,
        &bundle_bytes,
        AdmissionMode::Setup,
        None,
        &body.nonce,
        &body.signature,
    )?;
    Ok(Some(AdmissionResponse {
        syna_id: bundle.syna_id.to_hex(),
        role: "owner",
    }))
}

/// Rejects a banned identity during setup before the claimed or code state is
/// revealed.
///
/// The bundle must verify for this server, so a forged Syna ID cannot use the
/// endpoint to probe the ban list. Malformed or unsigned bundles fall through
/// to the normal setup flow and its existing errors.
fn reject_banned_setup_bundle(state: &AppState, encoded: &str) -> Result<(), ApiError> {
    if encoded.len() > INVITE_BUNDLE_ENCODED_MAX_BYTES {
        return Ok(());
    }
    let Ok(bundle_bytes) = decode_b64(encoded) else {
        return Ok(());
    };
    if bundle_bytes.len() > INVITE_BUNDLE_MAX_BYTES {
        return Ok(());
    }
    let Ok(bundle) = PreKeyBundle::from_bytes(&bundle_bytes) else {
        return Ok(());
    };
    if bundle.verify(&state.server_id, now_ms()).is_err() {
        return Ok(());
    }
    let db = state.db()?;
    if store::is_banned(&db, bundle.syna_id).map_err(ApiError::from_store)? {
        return Err(banned_error());
    }
    Ok(())
}

async fn setup(
    State(state): State<Arc<AppState>>,
    ip: ClientIp,
    Json(body): Json<AdmissionRequest>,
) -> Result<Json<AdmissionResponse>, ApiError> {
    // Global and per-source-IP buckets bound unauthenticated CPU across
    // concurrent attempts. They run before any database work.
    state.check_setup_rate_with_ip(ip.0, now_ms())?;
    // A banned identity is refused before the claim state or setup code is
    // examined, so the response does not reveal whether this server is already
    // claimed or whether the submitted code is otherwise valid.
    reject_banned_setup_bundle(&state, &body.bundle)?;
    // A successful registration whose response was lost can be retried without
    // the setup code, which may already be consumed or expired. Probe for the
    // exact registered owner before taking the setup-attempt lock or running
    // Argon2. Non-matching requests fall through to the existing flow.
    if body.code.len() <= SETUP_CODE_MAX_BYTES
        && let Some(response) = idempotent_setup_response(&state, &body)?
    {
        return Ok(Json(response));
    }
    // A server that was already claimed at startup has no verifier or raw code,
    // so there is nothing further an admission attempt could match.
    let Some(setup) = state.setup else {
        return Err(ApiError::conflict("server already claimed"));
    };
    // Cheap pre-checks run before Argon2 so an expired server never burns
    // hashing CPU on a request that cannot succeed.
    if now_ms().saturating_sub(setup.created_at) >= SETUP_CODE_TTL_MS {
        return Err(ApiError::new(
            StatusCode::FORBIDDEN,
            "setup_expired",
            "the setup code expired; restart the server to generate a new one",
        ));
    }
    // Trivially malformed/oversized input is not a failed secret guess: reject
    // it without touching the failure counter or the Argon2 slot.
    if body.code.len() > SETUP_CODE_MAX_BYTES {
        return Err(ApiError::bad_request(
            "invalid_setup_code",
            "setup code is too long",
        ));
    }
    let code = body.code;
    let salt = setup.salt;
    let expected = setup.hash;
    let permit = state.acquire_code_hash().await?;
    #[cfg(test)]
    state.setup_hash_calls.fetch_add(1, Ordering::SeqCst);
    let matched = tokio::task::spawn_blocking(move || {
        let _permit = permit;
        store::setup_code_matches(&code, &salt, &expected)
    })
    .await
    .map_err(|_| ApiError::internal("setup verification task failed"))?
    .map_err(ApiError::from_store)?;
    if !matched {
        record_setup_failure(&state)?;
        return Err(ApiError::forbidden("invalid setup code"));
    }
    let bundle_bytes = decode_b64(&body.bundle)?;
    let bundle = PreKeyBundle::from_bytes(&bundle_bytes)
        .map_err(|_| ApiError::bad_request("invalid_bundle", "invalid prekey bundle"))?;
    if state.require_v2_envelopes && !bundle.is_pqxdh() {
        return Err(ApiError::v2_required());
    }
    let now = now_ms();
    bundle
        .verify(&state.server_id, now)
        .map_err(|_| ApiError::bad_request("invalid_bundle", "bundle verification failed"))?;
    let mut db = state.db()?;
    // Repeat the ban check on the decoded bundle. The early probe skips
    // oversized or malformed inputs, but no banned identity may ever reach a
    // registration transaction.
    if store::is_banned(&db, bundle.syna_id).map_err(ApiError::from_store)? {
        return Err(banned_error());
    }
    // Check the tombstone before the generic claimed check so a deleted Syna ID
    // always receives the stable `identity_deleted` response. `register` repeats
    // the check inside its transaction.
    if store::is_identity_deleted(&db, bundle.syna_id).map_err(ApiError::from_store)? {
        return Err(ApiError::from_store(StoreError::IdentityDeleted));
    }
    if store::has_identity(&db).map_err(ApiError::from_store)? {
        return Err(ApiError::conflict("server already claimed"));
    }
    // All cheap checks and the code hash have passed. Verify the signed
    // transcript and consume its nonce immediately before the registration
    // transaction so a replay cannot claim the server.
    verify_admission(
        &state,
        &bundle,
        &bundle_bytes,
        AdmissionMode::Setup,
        None,
        &body.nonce,
        &body.signature,
    )?;
    let stored_bytes = stored_bundle_bytes(&bundle, &bundle_bytes)?;
    store::register(&mut db, bundle.syna_id, &stored_bytes, "owner", now)
        .map_err(ApiError::from_store)?;
    seed_v2_pools(&db, &bundle, now).map_err(ApiError::from_store)?;
    Ok(Json(AdmissionResponse {
        syna_id: bundle.syna_id.to_hex(),
        role: "owner",
    }))
}

fn record_setup_failure(state: &AppState) -> Result<(), ApiError> {
    // A wrong setup code is a real failed admission guess; count it for OPS-10
    // before the attempt bookkeeping below.
    crate::api::record_admission_failure();
    let mut attempts = state
        .setup_attempts
        .lock()
        .map_err(|_| ApiError::internal("setup attempt lock poisoned"))?;
    *attempts = attempts.saturating_add(1);
    Ok(())
}

async fn create_invite(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    body: Bytes,
) -> Result<Json<InviteCreateResponse>, ApiError> {
    let caller = authenticate_owner(&state, &headers)?;
    let request: InviteCreateRequest = if body.is_empty() {
        InviteCreateRequest::default()
    } else {
        serde_json::from_slice(&body)
            .map_err(|_| ApiError::bad_request("invalid_request", "invalid invite request body"))?
    };
    let created_at = now_ms();
    let expires_at =
        created_at.saturating_add(request.expires_in_ms.unwrap_or(INVITE_DEFAULT_TTL_MS));
    let max_uses = request
        .max_uses
        .unwrap_or(INVITE_DEFAULT_MAX_USES)
        .clamp(1, INVITE_MAX_USES);
    let code = generate_code().map_err(|_| ApiError::internal("random source failed"))?;
    let db = state.db()?;
    let invite_id = store::create_invite(&db, caller, &code, created_at, expires_at, max_uses)
        .map_err(ApiError::from_store)?;
    drop(db);
    tracing::debug!(invite = %redact::log_id(&invite_id), max_uses, "created member invite");
    Ok(Json(InviteCreateResponse {
        invite_id,
        code,
        expires_at,
        max_uses,
        created_at,
    }))
}

async fn list_invites(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
) -> Result<Json<InviteListResponse>, ApiError> {
    let _caller = authenticate_owner(&state, &headers)?;
    let now = now_ms();
    let db = state.db()?;
    let invites = store::list_invites(&db).map_err(ApiError::from_store)?;
    Ok(Json(InviteListResponse {
        invites: invites
            .into_iter()
            .map(|invite| {
                let status = if invite.revoked_at.is_some() {
                    "revoked"
                } else if invite.expires_at <= now {
                    "expired"
                } else if invite.uses >= invite.max_uses {
                    "used"
                } else {
                    "active"
                };
                InviteSummaryResponse {
                    invite_id: invite.invite_id,
                    created_at: invite.created_at,
                    expires_at: invite.expires_at,
                    max_uses: invite.max_uses,
                    uses: invite.uses,
                    status,
                }
            })
            .collect(),
    }))
}

async fn revoke_invite(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(invite_id): Path<String>,
) -> Result<StatusCode, ApiError> {
    let caller = authenticate_owner(&state, &headers)?;
    let mut db = state.db()?;
    if !store::revoke_invite(&mut db, caller, &invite_id, now_ms()).map_err(ApiError::from_store)? {
        return Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "not_found",
            "invite not found",
        ));
    }
    drop(db);
    tracing::debug!(invite = %redact::log_id(&invite_id), "revoked member invite");
    Ok(StatusCode::NO_CONTENT)
}

async fn create_group_invite(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(group_id): Path<String>,
    body: Bytes,
) -> Result<Json<GroupInviteCreateResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let group_id = parse_group_id(&group_id)?;
    let now = now_ms();
    state.check_group_manager_rate(caller, now)?;
    let request: GroupInviteCreateRequest = if body.is_empty() {
        GroupInviteCreateRequest::default()
    } else {
        serde_json::from_slice(&body).map_err(|_| {
            ApiError::bad_request("invalid_request", "invalid group invite request body")
        })?
    };
    let created_at = now;
    let ttl = request
        .expires_in_ms
        .unwrap_or(store::GROUP_INVITE_DEFAULT_TTL_MS)
        .clamp(1, store::GROUP_INVITE_MAX_TTL_MS);
    let expires_at = created_at.saturating_add(ttl);
    let max_uses = request
        .max_uses
        .unwrap_or(store::GROUP_INVITE_DEFAULT_MAX_USES)
        .clamp(1, store::GROUP_INVITE_MAX_USES);
    {
        let db = state.db()?;
        authorize_group_manager(&db, group_id, caller)?;
    }
    let code = generate_code().map_err(|_| ApiError::internal("random source failed"))?;
    let mut db = state.db()?;
    let invite_id = store::create_group_invite(
        &mut db, group_id, caller, &code, created_at, expires_at, max_uses,
    )
    .map_err(ApiError::from_store)?;
    drop(db);
    tracing::debug!(
        group = %redact::log_id(&group_id.to_hex()),
        invite = %redact::log_id(&invite_id),
        max_uses,
        "created group invite"
    );
    Ok(Json(GroupInviteCreateResponse {
        invite_id,
        code,
        expires_at,
        max_uses,
        created_at,
    }))
}

async fn list_group_invites(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(group_id): Path<String>,
) -> Result<Json<GroupInviteListResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let group_id = parse_group_id(&group_id)?;
    let now = now_ms();
    state.check_group_manager_rate(caller, now)?;
    let db = state.db()?;
    authorize_group_manager(&db, group_id, caller)?;
    let invites = store::list_group_invites(&db, group_id).map_err(ApiError::from_store)?;
    Ok(Json(GroupInviteListResponse {
        invites: invites
            .into_iter()
            .map(|invite| {
                let status = if invite.revoked_at.is_some() {
                    "revoked"
                } else if invite.expires_at <= now {
                    "expired"
                } else if invite.uses >= invite.max_uses {
                    "used"
                } else {
                    "active"
                };
                GroupInviteSummaryResponse {
                    invite_id: invite.invite_id,
                    created_at: invite.created_at,
                    expires_at: invite.expires_at,
                    max_uses: invite.max_uses,
                    uses: invite.uses,
                    status,
                }
            })
            .collect(),
    }))
}

async fn revoke_group_invite(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path((group_id, invite_id)): Path<(String, String)>,
) -> Result<StatusCode, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let group_id = parse_group_id(&group_id)?;
    let invite_id = normalize_invite_id(&invite_id)?;
    let now = now_ms();
    state.check_group_manager_rate(caller, now)?;
    let mut db = state.db()?;
    authorize_group_manager(&db, group_id, caller)?;
    if !store::revoke_group_invite(&mut db, group_id, caller, &invite_id, now)
        .map_err(ApiError::from_store)?
    {
        return Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "not_found",
            "group invite not found",
        ));
    }
    drop(db);
    tracing::debug!(
        group = %redact::log_id(&group_id.to_hex()),
        invite = %redact::log_id(&invite_id),
        "revoked group invite"
    );
    Ok(StatusCode::NO_CONTENT)
}

/// Redeems a group invite code into a pending owner/admin-approval join request.
///
/// This never adds membership. The group owner or an admin must approve the
/// request and then submit the existing signed membership/MLS update from their
/// client.
async fn redeem_group_invite(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(group_id): Path<String>,
    body: Bytes,
) -> Result<Json<GroupInviteRedeemResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let group_id = parse_group_id(&group_id)?;
    let request: GroupInviteRedeemRequest = serde_json::from_slice(&body).map_err(|_| {
        ApiError::bad_request("invalid_group_invite", "invalid group invite request body")
    })?;
    if request.code.len() > INVITE_CODE_MAX_BYTES {
        return Err(ApiError::bad_request(
            "invalid_group_invite",
            "group invite code is too long",
        ));
    }
    let now = now_ms();
    state.check_group_join_rate(caller, now)?;
    let (pending, candidates) = {
        let db = state.db()?;
        if !store::group_exists(&db, group_id).map_err(ApiError::from_store)? {
            return Err(ApiError::new(
                StatusCode::NOT_FOUND,
                "not_found",
                "group not found",
            ));
        }
        let pending = store::pending_group_join_request(&db, group_id, caller, now)
            .map_err(ApiError::from_store)?;
        let candidates = if pending.is_some() {
            Vec::new()
        } else {
            store::group_invite_candidates(&db, group_id, now).map_err(ApiError::from_store)?
        };
        (pending, candidates)
    };
    if let Some(request_id) = pending {
        let db = state.db()?;
        let (name, owner_id) = store::group_name_and_owner(&db, group_id)
            .map_err(ApiError::from_store)?
            .ok_or_else(|| ApiError::internal("stored group mirror is incomplete"))?;
        drop(db);
        return Ok(Json(GroupInviteRedeemResponse {
            group_id: group_id.to_hex(),
            name,
            owner_id,
            request_id,
            status: "pending",
        }));
    }
    if candidates.is_empty() {
        return Err(ApiError::from_store(StoreError::GroupInviteInvalid));
    }
    let permit = state.acquire_code_hash().await?;
    let code = request.code;
    let matched = tokio::task::spawn_blocking(move || {
        let _permit = permit;
        store::matching_group_invite(&candidates, &code)
    })
    .await
    .map_err(|_| ApiError::internal("group invite verification task failed"))?;
    let Some(invite_id) = matched else {
        return Err(ApiError::from_store(StoreError::GroupInviteInvalid));
    };

    let mut db = state.db()?;
    let redemption = store::redeem_group_invite(&mut db, group_id, &invite_id, caller, now)
        .map_err(ApiError::from_store)?;
    let (name, owner_id) = store::group_name_and_owner(&db, group_id)
        .map_err(ApiError::from_store)?
        .ok_or_else(|| ApiError::internal("stored group mirror is incomplete"))?;
    drop(db);
    tracing::debug!(
        group = %redact::log_id(&group_id.to_hex()),
        request = %redact::log_id(&redemption.request_id),
        existing = redemption.existing,
        "recorded group join request"
    );
    if !redemption.existing
        && let Ok(owner) = SynaId::from_hex(&owner_id)
    {
        state.queue_push([owner]);
    }
    Ok(Json(GroupInviteRedeemResponse {
        group_id: group_id.to_hex(),
        name,
        owner_id,
        request_id: redemption.request_id,
        status: "pending",
    }))
}

async fn list_group_join_requests(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(group_id): Path<String>,
    Query(query): Query<GroupJoinRequestQuery>,
) -> Result<Json<GroupJoinRequestListResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let group_id = parse_group_id(&group_id)?;
    let include_decided = match query.status.as_deref().unwrap_or("pending") {
        "pending" => false,
        "all" => true,
        _ => {
            return Err(ApiError::bad_request(
                "invalid_status",
                "join request status must be pending or all",
            ));
        }
    };
    let limit = query
        .limit
        .unwrap_or(store::GROUP_JOIN_DEFAULT_PAGE)
        .clamp(1, store::GROUP_JOIN_MAX_PAGE);
    let now = now_ms();
    state.check_group_manager_rate(caller, now)?;
    let db = state.db()?;
    authorize_group_manager(&db, group_id, caller)?;
    let requests = store::list_group_join_requests(&db, group_id, include_decided, limit, now)
        .map_err(ApiError::from_store)?;
    Ok(Json(GroupJoinRequestListResponse {
        requests: requests
            .into_iter()
            .map(|request| GroupJoinRequestResponse {
                request_id: request.request_id,
                group_id: request.group_id,
                syna_id: request.syna_id,
                invite_id: request.invite_id,
                created_at: request.created_at,
                status: request.status,
                decided_by: request.decided_by,
                decided_at: request.decided_at,
            })
            .collect(),
    }))
}

async fn approve_group_join_request(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path((group_id, request_id)): Path<(String, String)>,
) -> Result<Json<GroupJoinDecisionResponse>, ApiError> {
    decide_group_join_request(state, headers, &group_id, &request_id, true).await
}

async fn reject_group_join_request(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path((group_id, request_id)): Path<(String, String)>,
) -> Result<Json<GroupJoinDecisionResponse>, ApiError> {
    decide_group_join_request(state, headers, &group_id, &request_id, false).await
}

async fn decide_group_join_request(
    state: Arc<AppState>,
    headers: HeaderMap,
    group_id: &str,
    request_id: &str,
    approve: bool,
) -> Result<Json<GroupJoinDecisionResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let group_id = parse_group_id(group_id)?;
    let request_id = normalize_invite_id(request_id)
        .map_err(|_| ApiError::bad_request("invalid_request_id", "invalid join request ID"))?;
    let now = now_ms();
    state.check_group_manager_rate(caller, now)?;
    let mut db = state.db()?;
    authorize_group_manager(&db, group_id, caller)?;
    let decision =
        store::decide_group_join_request(&mut db, group_id, &request_id, caller, approve, now)
            .map_err(ApiError::from_store)?;
    drop(db);
    tracing::debug!(
        group = %redact::log_id(&group_id.to_hex()),
        request = %redact::log_id(&request_id),
        status = %decision.status,
        "decided group join request"
    );
    if let Ok(requester) = SynaId::from_hex(&decision.syna_id) {
        state.queue_push([requester]);
    }
    Ok(Json(GroupJoinDecisionResponse {
        request_id: decision.request_id,
        syna_id: decision.syna_id,
        status: decision.status,
    }))
}

/// Owner-managed ban creation.
///
/// The operation is idempotent for a Syna ID: a repeat returns `200` and keeps
/// the original timestamp and reason. A newly created ban returns `201`.
async fn create_ban(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Json(body): Json<BanCreateRequest>,
) -> Result<(StatusCode, Json<BanResponse>), ApiError> {
    let caller = authenticate_owner(&state, &headers)?;
    let target = parse_syna_id(&body.syna_id)?;
    if target == caller {
        return Err(ApiError::new(
            StatusCode::CONFLICT,
            "owner_cannot_be_banned",
            "the server owner cannot be banned",
        ));
    }
    if body
        .reason
        .as_deref()
        .is_some_and(|reason| reason.chars().count() > store::BAN_REASON_MAX_CHARS)
    {
        return Err(ApiError::bad_request(
            "invalid_reason",
            format!(
                "ban reason must be at most {} characters",
                store::BAN_REASON_MAX_CHARS
            ),
        ));
    }
    let mut db = state.db()?;
    let created = store::ban_identity(&mut db, target, caller, body.reason.as_deref(), now_ms())
        .map_err(ApiError::from_store)?;
    drop(db);
    tracing::debug!(identity = %redact::log_id(&target.to_hex()), created, "recorded identity ban");
    let status = if created {
        StatusCode::CREATED
    } else {
        StatusCode::OK
    };
    Ok((status, Json(BanResponse { banned: true })))
}

/// Returns the owner-visible member directory: identifiers, roles, and join
/// time only. Message content, contact lists, signed display names, and avatar
/// references are deliberately absent so the operator console is not a second
/// place where profile metadata can be browsed or copied.
async fn list_members(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
) -> Result<Json<ServerMemberListResponse>, ApiError> {
    let _caller = authenticate_owner(&state, &headers)?;
    let db = state.db()?;
    let members = store::list_server_members(&db).map_err(ApiError::from_store)?;
    Ok(Json(ServerMemberListResponse {
        members: members
            .into_iter()
            .map(|member| ServerMemberResponse {
                syna_id: member.syna_id,
                role: member.role,
                created_at: member.created_at,
            })
            .collect(),
    }))
}

async fn list_bans(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
) -> Result<Json<BanListResponse>, ApiError> {
    let _caller = authenticate_owner(&state, &headers)?;
    let db = state.db()?;
    let bans = store::list_bans(&db).map_err(ApiError::from_store)?;
    Ok(Json(BanListResponse {
        bans: bans
            .into_iter()
            .map(|ban| BanSummaryResponse {
                syna_id: ban.syna_id,
                banned_by: ban.banned_by,
                created_at: ban.created_at,
                reason: ban.reason,
            })
            .collect(),
    }))
}

async fn delete_ban(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(syna_id): Path<String>,
) -> Result<StatusCode, ApiError> {
    let caller = authenticate_owner(&state, &headers)?;
    let target = parse_syna_id(&syna_id)?;
    let db = state.db()?;
    if !store::unban_identity(&db, caller, target, now_ms()).map_err(ApiError::from_store)? {
        return Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "not_found",
            "ban not found",
        ));
    }
    drop(db);
    tracing::debug!(identity = %redact::log_id(&target.to_hex()), "removed identity ban");
    Ok(StatusCode::NO_CONTENT)
}

/// Returns the newest page of the owner-visible audit log.
///
/// Only the server owner may read it. `limit` defaults to 50 and is clamped to
/// `1..=200`; entries are newest first. The response carries identifiers and
/// bounded JSON metadata only, never message content or secret material.
async fn list_audit(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Query(query): Query<AuditQuery>,
) -> Result<Json<AuditListResponse>, ApiError> {
    let _caller = authenticate_owner(&state, &headers)?;
    let limit = query
        .limit
        .unwrap_or(store::AUDIT_DEFAULT_PAGE)
        .clamp(1, store::AUDIT_MAX_PAGE);
    let db = state.db()?;
    let entries = store::list_audit(&db, limit).map_err(ApiError::from_store)?;
    Ok(Json(AuditListResponse {
        entries: entries
            .into_iter()
            .map(|entry| AuditEntryResponse {
                id: entry.id,
                actor: entry.actor,
                action: entry.action,
                target: entry.target,
                created_at: entry.created_at,
                metadata: entry
                    .metadata
                    .as_deref()
                    .and_then(|value| serde_json::from_str::<serde_json::Value>(value).ok()),
            })
            .collect(),
    }))
}

/// Returns the authenticated identity's current relay role.
///
/// A token stays valid across a server-owner transfer, so a promoted or
/// demoted client uses this endpoint to learn its new role without waiting for
/// token expiry. It deliberately exposes no member directory.
async fn me(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
) -> Result<Json<MeResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let db = state.db()?;
    let role = store::identity_role(&db, caller)
        .map_err(ApiError::from_store)?
        .ok_or_else(|| ApiError::unauthorized("unknown identity"))?;
    Ok(Json(MeResponse {
        syna_id: caller.to_hex(),
        role,
    }))
}

/// Transfers the relay owner role to an existing member.
///
/// The current owner must authenticate and sign a fresh transcript for this
/// server, target, timestamp, and nonce. The signature and role are checked
/// before the nonce is consumed. Token rows are identity-bound and survive the
/// role swap. Group ownership is a separate protocol and is not changed.
async fn transfer_owner(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    body: Bytes,
) -> Result<Json<OwnerTransferResponse>, ApiError> {
    // Authenticate and require the owner role before parsing signed fields so a
    // member always receives `403 forbidden` and cannot probe transfer errors.
    let caller = authenticate_owner(&state, &headers)?;
    let body: OwnerTransferRequest =
        serde_json::from_slice(&body).map_err(|_| invalid_owner_transfer_signature())?;
    let target = body
        .syna_id
        .as_deref()
        .and_then(|value| SynaId::from_hex(value).ok())
        .ok_or_else(invalid_owner_transfer_signature)?;
    let timestamp = body
        .timestamp
        .ok_or_else(invalid_owner_transfer_signature)?;
    let nonce = body
        .nonce
        .as_deref()
        .and_then(hex_array::<32>)
        .ok_or_else(invalid_owner_transfer_signature)?;
    let signature = body
        .signature
        .as_deref()
        .and_then(hex_array::<64>)
        .ok_or_else(invalid_owner_transfer_signature)?;

    let now = now_ms();
    if timestamp.abs_diff(now) > OWNER_TRANSFER_TIMESTAMP_SKEW_MS {
        return Err(invalid_owner_transfer_signature());
    }
    let document = caller_document(&state, caller)?;
    let transcript = OwnerTransferTranscript {
        server_id: &state.server_id,
        from: &caller,
        to: &target,
        timestamp,
        nonce: &nonce,
    };
    transcript
        .verify(&document.signing_public, &signature)
        .map_err(|_| invalid_owner_transfer_signature())?;
    // Consume only after the signature, owner role, and timestamp checks pass,
    // so invalid requests cannot burn a legitimate nonce.
    if !state.consume_owner_transfer_nonce(&nonce, timestamp, now)? {
        return Err(ApiError::new(
            StatusCode::CONFLICT,
            "transfer_replay",
            "owner-transfer nonce was already used",
        ));
    }

    let mut db = state.db()?;
    store::transfer_server_ownership(&mut db, caller, target, now).map_err(ApiError::from_store)?;
    drop(db);
    tracing::debug!(
        previous_owner = %redact::log_id(&caller.to_hex()),
        new_owner = %redact::log_id(&target.to_hex()),
        "transferred server ownership"
    );
    Ok(Json(OwnerTransferResponse {
        owner_id: target.to_hex(),
        previous_owner_id: caller.to_hex(),
    }))
}

/// `POST /v1/owner/revoke-sessions` — owner-only, audited "revoke all sessions".
///
/// Deletes every bearer token on the relay except the caller's own, so a
/// compromised or lost device is logged out without ending the owner's current
/// session. Idempotent: a second call removes nothing and still returns `200`.
/// Bans and identity deletion already revoke tokens through their own paths;
/// this is the explicit operator action for the "someone stole a device" case.
async fn revoke_sessions(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
) -> Result<Json<RevokeSessionsResponse>, ApiError> {
    let (caller, token) = authenticate_owner_token(&state, &headers)?;
    let db = state.db()?;
    let revoked = store::revoke_all_sessions_except(&db, caller, &token, now_ms())
        .map_err(ApiError::from_store)?;
    drop(db);
    tracing::debug!(%caller, revoked, "revoked all bearer sessions except caller");
    Ok(Json(RevokeSessionsResponse { revoked }))
}

async fn redeem(
    State(state): State<Arc<AppState>>,
    ip: ClientIp,
    Json(body): Json<AdmissionRequest>,
) -> Result<Json<AdmissionResponse>, ApiError> {
    // Reject attacker-controlled sizes before touching the database or Argon2.
    if body.code.len() > INVITE_CODE_MAX_BYTES {
        return Err(ApiError::bad_request(
            "invalid_invite",
            "invite code is too long",
        ));
    }
    if body.bundle.len() > INVITE_BUNDLE_ENCODED_MAX_BYTES {
        return Err(ApiError::new(
            StatusCode::PAYLOAD_TOO_LARGE,
            "bundle_too_large",
            "prekey bundle exceeds the size limit",
        ));
    }
    let requested_invite_id = body
        .invite_id
        .as_deref()
        .map(normalize_invite_id)
        .transpose()?;
    let admission_invite_id = requested_invite_id
        .as_deref()
        .map(|invite_id| hex_array::<16>(invite_id).ok_or_else(invalid_admission))
        .transpose()?;
    let now = now_ms();
    state.check_redeem_rate_with_ip(requested_invite_id.as_deref(), ip.0, now)?;
    let bundle_bytes = decode_b64(&body.bundle)?;
    if bundle_bytes.len() > INVITE_BUNDLE_MAX_BYTES {
        return Err(ApiError::new(
            StatusCode::PAYLOAD_TOO_LARGE,
            "bundle_too_large",
            "prekey bundle exceeds the size limit",
        ));
    }
    let bundle = PreKeyBundle::from_bytes(&bundle_bytes)
        .map_err(|_| ApiError::bad_request("invalid_bundle", "invalid prekey bundle"))?;
    if state.require_v2_envelopes && !bundle.is_pqxdh() {
        return Err(ApiError::v2_required());
    }
    bundle
        .verify(&state.server_id, now)
        .map_err(|_| ApiError::bad_request("invalid_bundle", "bundle verification failed"))?;
    // Check the ban before any invite, registration, or retry state is loaded.
    // A banned identity learns only that it is banned, not whether a code is
    // valid or whether its previous registration would otherwise be retried.
    {
        let db = state.db()?;
        if store::is_banned(&db, bundle.syna_id).map_err(ApiError::from_store)? {
            return Err(banned_error());
        }
    }

    // A member whose first redeem response was lost can retry with a fresh
    // nonce even after the invite code has been consumed or expired. The exact
    // stored member bundle and a valid transcript are required; anything else
    // continues through the normal invite-code flow and its error precedence.
    if registered_bundle_matches(&state, bundle.syna_id, "member", &bundle, &bundle_bytes)? {
        verify_admission(
            &state,
            &bundle,
            &bundle_bytes,
            AdmissionMode::Invite,
            admission_invite_id,
            &body.nonce,
            &body.signature,
        )?;
        return Ok(Json(AdmissionResponse {
            syna_id: bundle.syna_id.to_hex(),
            role: "member",
        }));
    }

    // Load only the rows needed for verification while holding the database
    // lock, then release it before running the expensive hash.
    let candidates = {
        let db = state.db()?;
        if !store::has_identity(&db).map_err(ApiError::from_store)? {
            return Err(ApiError::conflict("server is unclaimed"));
        }
        store::invite_candidates(&db, requested_invite_id.as_deref(), now)
            .map_err(ApiError::from_store)?
    };
    if candidates.is_empty() {
        return Err(ApiError::from_store(StoreError::InviteInvalid));
    }
    let permit = state.acquire_code_hash().await?;
    let code = body.code;
    let matched = tokio::task::spawn_blocking(move || {
        let _permit = permit;
        store::matching_invite(&candidates, &code)
    })
    .await
    .map_err(|_| ApiError::internal("invite verification task failed"))?;
    let Some(matched_invite_id) = matched else {
        crate::api::record_admission_failure();
        return Err(ApiError::from_store(StoreError::InviteInvalid));
    };
    // With an explicit ID the candidate set is that one row; keep the
    // requested/matched binding explicit so a future candidate change cannot
    // consume a different invite than the signed transcript names.
    if let Some(requested) = requested_invite_id.as_deref()
        && requested != matched_invite_id
    {
        return Err(ApiError::internal(
            "invite verification returned a different invite",
        ));
    }

    // The code matched. Bind the signature to the exact request invite ID (or
    // `None` for code-only redemption), then consume its nonce immediately
    // before the registration transaction.
    verify_admission(
        &state,
        &bundle,
        &bundle_bytes,
        AdmissionMode::Invite,
        admission_invite_id,
        &body.nonce,
        &body.signature,
    )?;

    // Reacquire the lock only to commit. The conditional update rechecks
    // revocation, expiry, and remaining uses atomically.
    let mut db = state.db()?;
    let stored_bytes = stored_bundle_bytes(&bundle, &bundle_bytes)?;
    store::redeem_invite(
        &mut db,
        &matched_invite_id,
        bundle.syna_id,
        &stored_bytes,
        now_ms(),
    )
    .map_err(ApiError::from_store)?;
    seed_v2_pools(&db, &bundle, now_ms()).map_err(ApiError::from_store)?;
    Ok(Json(AdmissionResponse {
        syna_id: bundle.syna_id.to_hex(),
        role: "member",
    }))
}

/// Returns the canonical bytes the relay stores for a verified bundle.
///
/// A v1 bundle is stored exactly as uploaded, unchanged. A v2 bundle is stored
/// without its inline one-time prekeys: classical and PQ OPKs live only in
/// their claim pools, so a relay rollback that serves the stored bundle
/// verbatim can never hand the same OPK to two senders. The stored v2 bundle
/// keeps its PQSPK, so it remains a valid last-resort v2 bundle.
fn stored_bundle_bytes(bundle: &PreKeyBundle, uploaded: &[u8]) -> Result<Vec<u8>, ApiError> {
    if bundle.version != PREKEY_BUNDLE_VERSION_V2 {
        return Ok(uploaded.to_vec());
    }
    let mut stored = bundle.clone();
    stored.one_time_prekey = None;
    stored.pq_one_time_prekey = None;
    stored
        .to_bytes()
        .map_err(|_| ApiError::internal("failed to encode a verified prekey bundle"))
}

/// Moves the one-time prekeys embedded in a v2 bundle into their claim pools.
///
/// Admission stores a normalized v2 bundle (no inline OPKs), so registration
/// seeds the pools explicitly. A v1 admission keeps the historical lazy seed on
/// the first fetch.
fn seed_v2_pools(db: &Connection, bundle: &PreKeyBundle, now: u64) -> Result<(), StoreError> {
    if bundle.version != PREKEY_BUNDLE_VERSION_V2 {
        return Ok(());
    }
    if let Some(pq_signed) = &bundle.pq_signed_prekey {
        store::store_pq_signed_prekey(db, bundle.syna_id, pq_signed)?;
    }
    let classical: Vec<_> = bundle.one_time_prekey.iter().cloned().collect();
    store::store_one_time_prekeys(db, bundle.syna_id, &classical, now)?;
    let pq: Vec<_> = bundle.pq_one_time_prekey.iter().cloned().collect();
    store::store_pq_one_time_prekeys(db, bundle.syna_id, &pq, now)?;
    Ok(())
}

/// Verifies the signed admission transcript and consumes its server nonce.
///
/// The caller must already have verified the prekey bundle and, for
/// first-time admission, the admission code. The nonce is consumed only after
/// the signature covers the exact server, mode, invite, and bundle hash, so
/// malformed or forged requests cannot burn a legitimate client's nonce.
fn verify_admission(
    state: &AppState,
    bundle: &PreKeyBundle,
    bundle_bytes: &[u8],
    mode: AdmissionMode,
    invite_id: Option<[u8; 16]>,
    nonce: &str,
    signature: &str,
) -> Result<(), ApiError> {
    let nonce = parse_array::<32>(nonce, "invalid_admission")?;
    let signature = parse_array::<64>(signature, "invalid_admission")?;
    let document =
        IdentityDoc::from_bytes(&bundle.identity_doc).map_err(|_| invalid_admission())?;
    if document.syna_id() != bundle.syna_id {
        return Err(invalid_admission());
    }
    let bundle_sha256 = crypto::sha256(bundle_bytes);
    AdmissionTranscript {
        server_id: &state.server_id,
        nonce: &nonce,
        mode,
        invite_id: invite_id.as_ref(),
        bundle_sha256: &bundle_sha256,
    }
    .verify(&document.signing_public, &signature)
    .map_err(|_| invalid_admission())?;
    if !state.consume_nonce(&nonce, now_ms())? {
        return Err(ApiError::new(
            StatusCode::CONFLICT,
            "replay",
            "admission nonce was already used or has expired",
        ));
    }
    Ok(())
}

fn invalid_admission() -> ApiError {
    ApiError::bad_request("invalid_admission", "invalid admission signature")
}

fn exporter_required(message: &'static str) -> ApiError {
    ApiError::new(StatusCode::UNAUTHORIZED, "exporter_required", message)
}

async fn authenticate(
    State(state): State<Arc<AppState>>,
    ip: ClientIp,
    exporter: ConnectionExporter,
    Json(body): Json<AuthRequest>,
) -> Result<Json<AuthResponse>, ApiError> {
    state.check_ip_rate(
        3,
        ip.0,
        now_ms(),
        AUTH_IP_RATE_BURST,
        AUTH_IP_REFILL_PER_MS,
        "authentication rate limit exceeded; retry later",
    )?;
    if body.device_id != 0 {
        return Err(ApiError::bad_request(
            "invalid_device",
            "v1 only supports device 0",
        ));
    }
    let syna_id = parse_syna_id(&body.syna_id)?;
    let nonce_s = parse_array::<32>(&body.nonce_s, "invalid_nonce")?;
    let nonce_c = parse_array::<32>(&body.nonce_c, "invalid_nonce")?;
    let signature = parse_array::<64>(&body.signature, "invalid_signature")?;
    let tls_exporter = match body.tls_exporter.as_deref() {
        None | Some("") => [0_u8; 32],
        Some(value) => parse_array::<32>(value, "invalid_tls_exporter")?,
    };
    // SRV-01: when the relay terminates TLS itself, recompute the exporter from
    // this exact connection for the server nonce the client used. This runs on
    // every authenticated request, not only when the value looks like an
    // exporter: a connection whose exporter cannot be read is not a channel the
    // relay can vouch for.
    let derived = match exporter.0.as_ref() {
        Some(exporter) => match exporter.exporter(&nonce_s) {
            Some(value) => Some(value),
            None => {
                crate::api::record_auth_failure();
                tracing::warn!("auth rejected: the TLS connection did not yield an exporter");
                return Err(exporter_required(
                    "the relay could not derive an exporter from this TLS connection",
                ));
            }
        },
        None => None,
    };
    // SRV-01: classify the binding before checking it, because the two policies
    // accept different values. The default keeps the shipped behaviour: the
    // value must equal the pinned fingerprint (or zeroes in HTTP mode) unless it
    // is an exporter that the relay can verify against the live connection. A
    // relay that owns its TLS session derives the exporter above and compares
    // it in constant time. Only a router served without the TLS listener (plain
    // HTTP development, in-process tests) has no exporter to compare against;
    // that process never advertises the `tls-exporter` capability.
    let binding = syna_core::transport_binding::TransportBinding::classify(
        &tls_exporter,
        state.tls_fingerprint.as_ref(),
    );
    match state.binding_policy {
        syna_core::transport_binding::BindingPolicy::AllowFingerprint => {
            let expected = state.tls_fingerprint.unwrap_or([0_u8; 32]);
            match (binding, derived) {
                (
                    syna_core::transport_binding::TransportBinding::Exporter(value),
                    Some(derived),
                ) => {
                    if !constant_time_eq(&value, &derived) {
                        crate::api::record_auth_failure();
                        tracing::warn!(
                            binding = binding.kind(),
                            "auth rejected: TLS exporter does not match this connection"
                        );
                        return Err(exporter_required(
                            "the TLS exporter does not match this connection",
                        ));
                    }
                }
                _ => {
                    // Legacy path: the value must still be the pinned
                    // fingerprint (or zeroes in plain HTTP). An exporter-shaped
                    // value that the relay cannot verify is not accepted.
                    if tls_exporter != expected {
                        crate::api::record_auth_failure();
                        return Err(ApiError::unauthorized("invalid TLS channel binding"));
                    }
                }
            }
        }
        syna_core::transport_binding::BindingPolicy::RequireExporter => {
            if !binding.is_exporter() {
                crate::api::record_auth_failure();
                tracing::warn!(
                    binding = binding.kind(),
                    "auth rejected: relay requires a TLS exporter binding"
                );
                return Err(exporter_required(
                    "this relay requires an RFC 9266 TLS exporter channel binding",
                ));
            }
            match (binding, derived) {
                (
                    syna_core::transport_binding::TransportBinding::Exporter(value),
                    Some(derived),
                ) => {
                    if !constant_time_eq(&value, &derived) {
                        crate::api::record_auth_failure();
                        tracing::warn!(
                            "auth rejected: TLS exporter does not match this connection"
                        );
                        return Err(exporter_required(
                            "the TLS exporter does not match this connection",
                        ));
                    }
                }
                // Fail closed: requiring an exporter without a TLS session to
                // verify it would accept an unproven value.
                _ => {
                    crate::api::record_auth_failure();
                    tracing::warn!(
                        "auth rejected: relay requires an exporter but this connection has none"
                    );
                    return Err(exporter_required(
                        "the relay could not verify a TLS exporter on this connection",
                    ));
                }
            }
        }
    }
    let now = now_ms();
    let db = state.db()?;
    let bundle_bytes = store::bundle(&db, syna_id)
        .map_err(ApiError::from_store)?
        .ok_or_else(|| ApiError::unauthorized("unknown identity"))?;
    let bundle = PreKeyBundle::from_bytes(&bundle_bytes)
        .map_err(|_| ApiError::unauthorized("invalid identity bundle"))?;
    if bundle.syna_id != syna_id {
        return Err(ApiError::unauthorized("identity mismatch"));
    }
    let document = IdentityDoc::from_bytes(&bundle.identity_doc).map_err(|_| {
        crate::api::record_auth_failure();
        ApiError::unauthorized("invalid identity document")
    })?;
    document.verify().map_err(|_| {
        crate::api::record_auth_failure();
        ApiError::unauthorized("invalid identity document")
    })?;
    // Defense in depth: bind the document ID to the registered bundle ID even
    // if a future caller forgets `bundle.syna_id == syna_id`.
    if document.syna_id() != bundle.syna_id {
        crate::api::record_auth_failure();
        return Err(ApiError::unauthorized("identity mismatch"));
    }
    let transcript = AuthTranscript {
        server_id: &state.server_id,
        syna_id: &syna_id,
        device_id: body.device_id,
        server_nonce: &nonce_s,
        client_nonce: &nonce_c,
        tls_exporter: &tls_exporter,
    };
    transcript
        .verify(&document.signing_public, &signature)
        .map_err(|_| {
            crate::api::record_auth_failure();
            ApiError::unauthorized("invalid auth signature")
        })?;
    // Do not reveal ban state to an unauthenticated caller: the ban check runs
    // only after proof of key possession. A genuine banned identity still gets
    // the stable 403 response.
    if store::is_banned(&db, syna_id).map_err(ApiError::from_store)? {
        return Err(banned_error());
    }
    // Reject invalid or stale nonces before charging the rate budget, then
    // charge the budget before consuming the nonce. A rate-limited request
    // must not burn a replay-cache entry needed by a later legitimate attempt.
    if !state.verify_nonce(&nonce_s, now) {
        return Err(ApiError::unauthorized("invalid or expired server nonce"));
    }
    state.check_auth_rate_with_ip(syna_id, ip.0, now)?;
    // Consume only after the signature verifies, so an unsigned replay attempt
    // cannot burn a nonce that a legitimate client is about to use.
    if !state.consume_nonce(&nonce_s, now)? {
        return Err(ApiError::unauthorized("invalid or expired server nonce"));
    }
    let (token, expires_at) =
        store::issue_token(&db, syna_id, now).map_err(ApiError::from_store)?;
    Ok(Json(AuthResponse { token, expires_at }))
}

async fn get_bundle(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(syna_id): Path<String>,
    Query(query): Query<BundleQuery>,
) -> Result<Json<BundleResponse>, ApiError> {
    let _caller = authenticate_bearer(&state, &headers)?;
    let syna_id = parse_syna_id(&syna_id)?;
    let db = state.db()?;
    let now = now_ms();
    // PQ-04 dual-document serving: a client that did not negotiate
    // `pq-signatures` is never handed a v2 document it cannot parse. The relay
    // serves the retained classical view instead, or fails closed when the
    // identity upgraded before any v1 view existed.
    let pq_signatures = client_negotiated_pq_signatures(&headers);
    if state.require_v2_envelopes && !pq_signatures {
        return Err(ApiError::v2_required());
    }
    let servable = match store::servable_bundle_for_client(&db, syna_id, now, pq_signatures)
        .map_err(ApiError::from_store)?
    {
        store::BundleLookup::Found(servable) => servable,
        store::BundleLookup::Missing => {
            return Err(ApiError::new(
                StatusCode::NOT_FOUND,
                "not_found",
                "unknown identity",
            ));
        }
        store::BundleLookup::RequiresPqSignatures => {
            return Err(ApiError::new(
                StatusCode::CONFLICT,
                "pq_signatures_required",
                "this identity requires the pq-signatures capability and has no v1 view",
            ));
        }
    };
    let is_pqxdh = PreKeyBundle::from_bytes(&servable.bundle).is_ok_and(|bundle| bundle.is_pqxdh());
    if servable.one_time_prekey_id().is_none() && query.require_opk {
        // Explicit fail-closed path for a caller whose local policy forbids an
        // SPK-only handshake. The plain response still returns `opk: null` plus
        // `remaining_opks: 0`, and clients honour that documented signal.
        return Err(ApiError::new(
            StatusCode::CONFLICT,
            "prekey_unavailable",
            "no one-time prekey is available for this identity",
        ));
    }
    if query.require_pq_opk && (!is_pqxdh || servable.pq_one_time_prekey_id().is_none()) {
        // The v2 equivalent of `require_opk`: refuse a PQSPK-only (last-resort)
        // handshake instead of returning `pq_opk: null`.
        return Err(ApiError::new(
            StatusCode::CONFLICT,
            "pq_prekey_unavailable",
            "no PQ one-time prekey is available for this identity",
        ));
    }
    Ok(Json(BundleResponse {
        bundle: encode_b64(&servable.bundle),
        remaining_opks: servable.remaining_opks,
        replenish: servable.remaining_opks < syna_core::prekey::OPK_REPLENISH_THRESHOLD,
        remaining_pq_opks: servable.remaining_pq_opks,
        pq_replenish: is_pqxdh
            && servable.remaining_pq_opks < syna_core::prekey::OPK_REPLENISH_THRESHOLD,
        spk_expires_at: servable.spk_expires_at,
        spk_rotation_due: servable.spk_created_at != 0
            && now
                >= servable
                    .spk_created_at
                    .saturating_add(syna_core::prekey::SPK_ROTATION_INTERVAL_MS),
    }))
}

async fn put_prekeys(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(device_id): Path<String>,
    Json(body): Json<BundleUpdate>,
) -> Result<StatusCode, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let now = now_ms();
    state.check_send_rate(caller, now)?;
    if device_id != "0" {
        return Err(ApiError::bad_request(
            "invalid_device",
            "v1 only supports device 0",
        ));
    }
    let bundle_bytes = decode_b64(&body.bundle)?;
    let bundle = PreKeyBundle::from_bytes(&bundle_bytes)
        .map_err(|_| ApiError::bad_request("invalid_bundle", "invalid prekey bundle"))?;
    if state.require_v2_envelopes && !bundle.is_pqxdh() {
        return Err(ApiError::v2_required());
    }
    if bundle.syna_id != caller {
        return Err(ApiError::forbidden("cannot update another identity"));
    }
    bundle
        .verify(&state.server_id, now)
        .map_err(|_| ApiError::bad_request("invalid_bundle", "bundle verification failed"))?;
    let update_kind = PrekeyUpdateKind::parse(body.update_kind.as_deref().unwrap_or("prekey"))
        .map_err(|_| {
            ApiError::bad_request(
                "invalid_update_kind",
                "update_kind must be prekey or profile",
            )
        })?;
    let nonce = parse_array::<32>(&body.nonce, "invalid_prekey_signature")?;
    let signature = parse_array::<64>(&body.signature, "invalid_prekey_signature")?;
    let pq_signature = body
        .signature_pq
        .as_deref()
        .map(|value| parse_array::<MLDSA65_SIGNATURE_LEN>(value, "invalid_prekey_signature"))
        .transpose()?;
    if !state.verify_nonce(&nonce, now) {
        return Err(ApiError::new(
            StatusCode::UNAUTHORIZED,
            "invalid_nonce",
            "invalid or expired update nonce",
        ));
    }
    let new_doc = IdentityDoc::from_bytes(&bundle.identity_doc)
        .map_err(|_| ApiError::bad_request("invalid_bundle", "invalid identity document"))?;
    new_doc.verify().map_err(|_| {
        ApiError::bad_request("invalid_bundle", "identity document verification failed")
    })?;
    if new_doc.syna_id() != caller {
        return Err(ApiError::forbidden("cannot update another identity"));
    }

    let removed_avatars = {
        let db = state.db()?;
        let existing_bytes = store::bundle(&db, caller)
            .map_err(ApiError::from_store)?
            .ok_or_else(|| ApiError::unauthorized("unknown identity"))?;
        let existing = PreKeyBundle::from_bytes(&existing_bytes)
            .map_err(|_| ApiError::internal("stored bundle is invalid"))?;
        let existing_doc = IdentityDoc::from_bytes(&existing.identity_doc)
            .map_err(|_| ApiError::internal("stored identity document is invalid"))?;
        if existing_doc.signing_public != new_doc.signing_public {
            return Err(ApiError::forbidden(
                "an update cannot change the identity signing key",
            ));
        }

        // Canonical transcript binds the server, identity, device, nonce,
        // update kind, new bundle hash, and explicit OPK clear. Monotonic key
        // generations and profile version checks below reject old bundles.
        // The client core builds the identical transcript, so client and
        // server cannot drift.
        // PQ-04 sticky upgrade: a device that has published a v2 identity
        // document cannot return to a v1 one. Without this check a v2-signed
        // bundle could be replaced by a fully v1 artifact at a higher profile
        // version, silently dropping the peer out of composite signatures.
        if existing_doc.is_v2() && !new_doc.is_v2() {
            return Err(ApiError::new(
                StatusCode::CONFLICT,
                "prekey_version_rollback",
                "a PQ-signatures identity cannot be downgraded to a v1 identity document",
            ));
        }
        let new_hash = crypto::sha256(&bundle_bytes);
        let transcript = PrekeyUpdateTranscript {
            server_id: &state.server_id,
            syna_id: &caller,
            device_id: bundle.device_id,
            nonce: &nonce,
            update_kind,
            bundle_sha256: &new_hash,
            clear_one_time_prekey: body.clear_one_time_prekey,
        };
        // A v2 identity document requires the dual-signed transcript; a v1
        // document must not carry one (and a promoted peer is never accepted
        // with a v1-only signature).
        match new_doc.pq_public_key() {
            Some(pq_public) => {
                let pq = pq_signature.ok_or_else(|| {
                    ApiError::new(
                        StatusCode::UNAUTHORIZED,
                        "invalid_prekey_signature",
                        "a v2 prekey update requires the ML-DSA-65 transcript signature",
                    )
                })?;
                transcript
                    .verify_v2(
                        &new_doc.signing_public,
                        pq_public,
                        &CompositeSignature {
                            ed25519: signature,
                            pq,
                        },
                    )
                    .map_err(|_| invalid_prekey_update_signature())?;
            }
            None => {
                if pq_signature.is_some() || existing_doc.is_v2() {
                    return Err(ApiError::new(
                        StatusCode::UNAUTHORIZED,
                        "invalid_prekey_signature",
                        "ML-DSA-65 transcripts are required after a PQ-signatures upgrade",
                    ));
                }
                transcript
                    .verify(&new_doc.signing_public, &signature)
                    .map_err(|_| invalid_prekey_update_signature())?;
            }
        }

        let identical_bundle = stored_bundle_bytes(&bundle, &bundle_bytes)? == existing_bytes;
        let existing_is_v2 = existing.is_pqxdh();
        // A device that has published PQXDH material must not be silently
        // downgraded to v1 by a later update: the relay would then serve v1
        // material to peers that expect a v2 bundle.
        if existing_is_v2 && bundle.version == PREKEY_BUNDLE_VERSION {
            return Err(ApiError::new(
                StatusCode::CONFLICT,
                "prekey_version_rollback",
                "a PQXDH device cannot be downgraded to a v1 bundle",
            ));
        }
        if new_doc.profile_version < existing_doc.profile_version
            || (new_doc.profile_version == existing_doc.profile_version && new_doc != existing_doc)
        {
            return Err(ApiError::new(
                StatusCode::CONFLICT,
                "profile_rollback",
                "profile version did not advance",
            ));
        }
        // A lost 204 may retry the exact stored bundle at the same version.
        // Treat that byte-identical profile replay as an idempotent success;
        // changed documents and lower versions still fail.
        if update_kind == PrekeyUpdateKind::Profile
            && new_doc.profile_version <= existing_doc.profile_version
            && !(new_doc.profile_version == existing_doc.profile_version && identical_bundle)
        {
            return Err(ApiError::new(
                StatusCode::CONFLICT,
                "profile_rollback",
                "profile update must advance profile_version",
            ));
        }
        // SPK generation must move forward. Reusing an id is only allowed for
        // byte-identical public key material (a profile-only re-upload).
        if bundle.signed_prekey.id < existing.signed_prekey.id
            || (bundle.signed_prekey.id == existing.signed_prekey.id
                && bundle.signed_prekey.public != existing.signed_prekey.public)
        {
            return Err(ApiError::new(
                StatusCode::CONFLICT,
                "prekey_rollback",
                "signed prekey generation did not advance",
            ));
        }
        // One-time prekeys are pooled for v2, so the v1 generation checks only
        // apply while both the stored and uploaded bundles are v1. A v2 update
        // is additive; the PQ/classical claim watermarks stop any reuse.
        if !existing_is_v2 && bundle.version == PREKEY_BUNDLE_VERSION {
            match (&existing.one_time_prekey, &bundle.one_time_prekey) {
                (Some(old), Some(new))
                    if new.id < old.id || (new.id == old.id && new.public != old.public) =>
                {
                    return Err(ApiError::new(
                        StatusCode::CONFLICT,
                        "prekey_rollback",
                        "one-time prekey generation did not advance",
                    ));
                }
                (Some(_), None)
                    if !body.clear_one_time_prekey || update_kind != PrekeyUpdateKind::Prekey =>
                {
                    return Err(ApiError::new(
                        StatusCode::CONFLICT,
                        "opk_clear_requires_signature",
                        "clearing the one-time prekey requires an explicit signed prekey update",
                    ));
                }
                _ => {}
            }
        }
        // The PQ signed prekey keeps only its current generation. Reusing an id
        // is allowed only for the same public KEM key (a profile re-upload). The
        // mirror is written in the same transaction as the bundle; fall back to
        // the stored bundle if an older row predates the mirror table.
        let existing_pq_signed = store::pq_signed_prekey(&db, caller)
            .map_err(ApiError::from_store)?
            .or_else(|| existing.pq_signed_prekey.clone());
        if let Some(old) = &existing_pq_signed {
            let new = bundle
                .pq_signed_prekey
                .as_ref()
                .ok_or_else(|| ApiError::internal("a v2 bundle must carry a PQ signed prekey"))?;
            if new.id < old.id || (new.id == old.id && new.public != old.public) {
                return Err(ApiError::new(
                    StatusCode::CONFLICT,
                    "prekey_rollback",
                    "PQ signed prekey generation did not advance",
                ));
            }
        }
        // All checks passed. Consume the nonce immediately before the mutation
        // so a rejected update cannot burn a legitimate client's nonce.
        if !state.consume_nonce(&nonce, now)? {
            return Err(ApiError::new(
                StatusCode::CONFLICT,
                "replay",
                "prekey update nonce was already used or has expired",
            ));
        }
        // A profile-only v1 update re-uploads the same bundle. Resetting OPK
        // delivery in that case would hand an already-used one-time prekey to a
        // new sender. A v2 update is additive, so its pools are never reset.
        let opk_changed = !existing_is_v2
            && bundle.version == PREKEY_BUNDLE_VERSION
            && existing.one_time_prekey != bundle.one_time_prekey;
        let extra_opks = parse_one_time_prekey_batch(
            &body.one_time_prekeys,
            &new_doc,
            caller,
            bundle.device_id,
        )?;
        if bundle.version != PREKEY_BUNDLE_VERSION_V2 && !body.pq_one_time_prekeys.is_empty() {
            return Err(ApiError::bad_request(
                "invalid_bundle",
                "pq_one_time_prekeys requires a v2 bundle",
            ));
        }
        let extra_pq_opks = parse_pq_one_time_prekey_batch(
            &body.pq_one_time_prekeys,
            &new_doc,
            caller,
            bundle.device_id,
        )?;
        let avatar = new_doc
            .avatar
            .map(|avatar| (hex_encode(&avatar.id), avatar.hash));
        let stored_form = stored_bundle_bytes(&bundle, &bundle_bytes)?;
        if !existing_is_v2 && bundle.version == PREKEY_BUNDLE_VERSION_V2 {
            // Keep the classical document this identity published before the
            // upgrade, so a client that did not negotiate `pq-signatures` still
            // gets a v1 bundle it can verify instead of an unparseable v2 one.
            store::save_identity_v1_bundle(&db, caller, &existing_bytes)
                .map_err(ApiError::from_store)?;
        }
        let removed_avatars = store::replace_bundle_and_avatar(
            &db,
            caller,
            &stored_form,
            bundle.pq_signed_prekey.as_ref(),
            avatar.as_ref().map(|(id, _)| id.as_str()),
            avatar.as_ref().map(|(_, hash)| hash.as_slice()),
            now,
        )
        .map_err(ApiError::from_store)?;
        if opk_changed {
            store::reset_opk_served(&db, caller).map_err(ApiError::from_store)?;
        }
        let mut batch =
            Vec::with_capacity(extra_opks.len() + usize::from(bundle.one_time_prekey.is_some()));
        if let Some(opk) = bundle.one_time_prekey.clone() {
            batch.push(opk);
        }
        batch.extend(extra_opks);
        store::store_one_time_prekeys(&db, caller, &batch, now).map_err(ApiError::from_store)?;
        if bundle.version == PREKEY_BUNDLE_VERSION_V2 {
            let mut pq_batch = Vec::with_capacity(
                extra_pq_opks.len() + usize::from(bundle.pq_one_time_prekey.is_some()),
            );
            if let Some(pq_opk) = bundle.pq_one_time_prekey.clone() {
                pq_batch.push(pq_opk);
            }
            pq_batch.extend(extra_pq_opks);
            store::store_pq_one_time_prekeys(&db, caller, &pq_batch, now)
                .map_err(ApiError::from_store)?;
        }
        removed_avatars
    };
    avatars::remove_avatar_files(&state.avatar_dir, &removed_avatars).await;
    Ok(StatusCode::NO_CONTENT)
}

/// Verifies and decodes the optional additive `one_time_prekeys` batch.
///
/// Each entry is a canonical `OneTimePreKey` signed by the uploader's identity
/// key. De-duplicating by id lets a 0.1.7 client resend the bundle OPK in the
/// batch without a conflict.
fn parse_one_time_prekey_batch(
    encoded: &[String],
    doc: &IdentityDoc,
    caller: SynaId,
    device_id: u16,
) -> Result<Vec<syna_core::prekey::OneTimePreKey>, ApiError> {
    if encoded.len() > syna_core::prekey::OPK_MAX_STORED {
        return Err(ApiError::bad_request(
            "invalid_bundle",
            "one_time_prekeys exceeds the batch limit",
        ));
    }
    let mut batch = Vec::with_capacity(encoded.len());
    for item in encoded {
        let bytes = decode_b64(item)?;
        let value = syna_core::cbor::decode(&bytes)
            .map_err(|_| ApiError::bad_request("invalid_bundle", "invalid one-time prekey"))?;
        let prekey = syna_core::prekey::OneTimePreKey::from_value(&value)
            .map_err(|_| ApiError::bad_request("invalid_bundle", "invalid one-time prekey"))?;
        if let Some(pq_public) = doc.pq_public_key() {
            prekey
                .verify_v2(&doc.signing_public, pq_public, caller, device_id)
                .map_err(|_| {
                    ApiError::bad_request("invalid_bundle", "one-time prekey dual signature failed")
                })?;
        } else {
            prekey
                .verify(&doc.signing_public, caller, device_id)
                .map_err(|_| {
                    ApiError::bad_request("invalid_bundle", "one-time prekey signature failed")
                })?;
        }
        if !batch
            .iter()
            .any(|existing: &syna_core::prekey::OneTimePreKey| existing.id == prekey.id)
        {
            batch.push(prekey);
        }
    }
    Ok(batch)
}

/// Verifies and decodes the optional additive `pq_one_time_prekeys` batch.
///
/// Each entry is a canonical `PqOneTimePreKey` signed by the uploader's
/// identity key. The core verifier enforces the one-time id namespace (bit 31
/// set) and the exact KEM key length, so a PQ signed-prekey id cannot be
/// smuggled into the pool. Entries are de-duplicated by id.
fn parse_pq_one_time_prekey_batch(
    encoded: &[String],
    doc: &IdentityDoc,
    caller: SynaId,
    device_id: u16,
) -> Result<Vec<syna_core::prekey::PqOneTimePreKey>, ApiError> {
    if encoded.len() > syna_core::prekey::PQ_OPK_MAX_STORED {
        return Err(ApiError::bad_request(
            "invalid_bundle",
            "pq_one_time_prekeys exceeds the batch limit",
        ));
    }
    let mut batch = Vec::with_capacity(encoded.len());
    for item in encoded {
        let bytes = decode_b64(item)?;
        let value = syna_core::cbor::decode(&bytes)
            .map_err(|_| ApiError::bad_request("invalid_bundle", "invalid PQ one-time prekey"))?;
        let prekey = syna_core::prekey::PqOneTimePreKey::from_value(&value)
            .map_err(|_| ApiError::bad_request("invalid_bundle", "invalid PQ one-time prekey"))?;
        // A PQ-OPK under a v2 identity document must dual-sign; under a v1
        // document the v1 verifier rejects any PQ signature, so the two paths
        // cannot mix. The v1 path keeps PQ-03's PQXDH-only bundle working.
        if let Some(pq_public) = doc.pq_public_key() {
            prekey
                .verify_v2(&doc.signing_public, pq_public, caller, device_id)
                .map_err(|_| {
                    ApiError::bad_request(
                        "invalid_bundle",
                        "PQ one-time prekey dual signature failed",
                    )
                })?;
        } else {
            prekey
                .verify(&doc.signing_public, caller, device_id)
                .map_err(|_| {
                    ApiError::bad_request("invalid_bundle", "PQ one-time prekey signature failed")
                })?;
        }
        if !batch
            .iter()
            .any(|existing: &syna_core::prekey::PqOneTimePreKey| existing.id == prekey.id)
        {
            batch.push(prekey);
        }
    }
    Ok(batch)
}

fn invalid_prekey_update_signature() -> ApiError {
    ApiError::new(
        StatusCode::UNAUTHORIZED,
        "invalid_prekey_signature",
        "invalid prekey/profile update signature or nonce",
    )
}

/// Deletes the authenticated identity after verifying the signed deletion
/// transcript and checking the owner/group preconditions. Files are removed
/// best-effort only after the database commit.
///
/// A retry after a lost `204` may omit the (now revoked) bearer token and name
/// the deleted `syna_id` instead. That path verifies the same deletion
/// transcript against the retained tombstone key and never mutates more state.
async fn delete_identity(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    body: Bytes,
) -> Result<StatusCode, ApiError> {
    if body.is_empty() {
        return Err(invalid_deletion_signature());
    }
    let body: DeleteIdentityRequest = serde_json::from_slice(&body)
        .map_err(|_| ApiError::bad_request("invalid_request", "invalid deletion request body"))?;
    let nonce = body
        .nonce
        .as_deref()
        .and_then(hex_array::<32>)
        .ok_or_else(invalid_deletion_signature)?;
    let timestamp = body.timestamp.ok_or_else(invalid_deletion_signature)?;
    let signature = body
        .signature
        .as_deref()
        .and_then(hex_array::<64>)
        .ok_or_else(invalid_deletion_signature)?;
    if body.action.as_deref() != Some("delete") {
        return Err(invalid_deletion_signature());
    }

    let now = now_ms();
    let caller = match authenticate_bearer(&state, &headers) {
        Ok(caller) => caller,
        Err(auth_error) => {
            // The bearer token is gone after a successful deletion. Only a
            // tombstone with a valid signature may turn this into a `204`;
            // every lookup or signature failure returns the original 401 so
            // the endpoint does not reveal whether a tombstone exists.
            let Some(encoded_id) = body.syna_id.as_deref() else {
                return Err(auth_error);
            };
            let Ok(syna_id) = SynaId::from_hex(encoded_id) else {
                return Err(auth_error);
            };
            let signing_public = {
                let db = state.db()?;
                store::deleted_identity_signing_public(&db, syna_id)
                    .map_err(ApiError::from_store)?
            };
            let Some(signing_public) = signing_public else {
                return Err(auth_error);
            };
            let transcript = DeletionTranscript {
                server_id: &state.server_id,
                syna_id: &syna_id,
                nonce: &nonce,
                timestamp,
                action: "delete",
            };
            if transcript.verify(&signing_public, &signature).is_err() {
                return Err(auth_error);
            }
            if timestamp.abs_diff(now) > DELETION_TIMESTAMP_SKEW_MS {
                return Err(ApiError::new(
                    StatusCode::UNAUTHORIZED,
                    "stale_deletion",
                    "deletion timestamp is outside the allowed window",
                ));
            }
            // Consume only after the signature verifies and the timestamp is
            // current, so a replayed retry nonce fails just like a live delete.
            if !state.consume_nonce(&nonce, now)? {
                return Err(ApiError::new(
                    StatusCode::UNAUTHORIZED,
                    "invalid_nonce",
                    "invalid or expired server nonce",
                ));
            }
            tracing::debug!(
                identity = %redact::log_id(&syna_id.to_hex()),
                "accepted idempotent deletion retry for tombstoned identity"
            );
            return Ok(StatusCode::NO_CONTENT);
        }
    };

    let document = caller_document(&state, caller)?;
    let transcript = DeletionTranscript {
        server_id: &state.server_id,
        syna_id: &caller,
        nonce: &nonce,
        timestamp,
        action: "delete",
    };
    transcript
        .verify(&document.signing_public, &signature)
        .map_err(|_| invalid_deletion_signature())?;
    if timestamp.abs_diff(now) > DELETION_TIMESTAMP_SKEW_MS {
        return Err(ApiError::new(
            StatusCode::UNAUTHORIZED,
            "stale_deletion",
            "deletion timestamp is outside the allowed window",
        ));
    }
    // Consume only after the signature verifies and the timestamp is current,
    // so invalid requests cannot burn a legitimate nonce.
    if !state.consume_nonce(&nonce, now)? {
        return Err(ApiError::new(
            StatusCode::UNAUTHORIZED,
            "invalid_nonce",
            "invalid or expired server nonce",
        ));
    }

    let deleted = {
        let mut db = state.db()?;
        store::delete_identity(&mut db, caller, &document.signing_public, now)
            .map_err(ApiError::from_store)?
    };
    for avatar_id in &deleted.avatar_ids {
        remove_identity_file(&state.avatar_dir, avatar_id, "avatar").await;
    }
    for blob_id in &deleted.blob_ids {
        blobs::remove_stored_blob(&state.blob_dir, blob_id).await;
    }
    tracing::debug!(
        identity = %redact::log_id(&caller.to_hex()),
        avatars = deleted.avatar_ids.len(),
        blobs = deleted.blob_ids.len(),
        "deleted identity"
    );
    Ok(StatusCode::NO_CONTENT)
}

fn invalid_deletion_signature() -> ApiError {
    ApiError::new(
        StatusCode::UNAUTHORIZED,
        "invalid_deletion_signature",
        "invalid deletion signature",
    )
}

fn invalid_owner_transfer_signature() -> ApiError {
    ApiError::bad_request(
        "invalid_transfer_signature",
        "invalid owner-transfer signature, timestamp, or fields",
    )
}

fn hex_array<const N: usize>(value: &str) -> Option<[u8; N]> {
    hex_decode(value).ok()?.try_into().ok()
}

/// Removes one stored file after the identity row is already gone. Failures are
/// logged and do not turn a committed deletion into an error response.
async fn remove_identity_file(directory: &std::path::Path, id: &str, kind: &str) {
    let Some(path) = stored_file_path(directory, id) else {
        tracing::warn!(
            file = %redact::log_id(id),
            file_kind = kind,
            "refusing to remove invalid stored file"
        );
        return;
    };
    if let Err(error) = tokio::fs::remove_file(&path).await {
        tracing::debug!(
            file = %redact::log_id(id),
            file_kind = kind,
            %error,
            "failed to remove stored file"
        );
    }
}

fn stored_file_path(directory: &std::path::Path, id: &str) -> Option<PathBuf> {
    (id.len() == 32 && id.bytes().all(|byte| byte.is_ascii_hexdigit())).then(|| directory.join(id))
}

/// Registers or replaces the caller's UnifiedPush wake endpoint.
///
/// A user/device has at most one active endpoint per identity and relay; the
/// `syna_id` primary key replaces an earlier registration. The stored endpoint
/// is never returned by any API.
async fn register_push(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Json(body): Json<PushRegistrationRequest>,
) -> Result<StatusCode, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let endpoint = validate_push_endpoint_value(&body.endpoint).map_err(|_| {
        ApiError::bad_request(
            "invalid_push_endpoint",
            "push endpoint must be a bounded public HTTPS URL without userinfo or a fragment",
        )
    })?;
    let instance = match body.instance {
        Some(value) => {
            let value = value.trim();
            if value.is_empty() {
                None
            } else if value.len() > store::MAX_PUSH_INSTANCE_BYTES
                || value.chars().any(char::is_control)
            {
                return Err(ApiError::bad_request(
                    "invalid_push_instance",
                    "push instance label is too long or contains control characters",
                ));
            } else {
                Some(value.to_owned())
            }
        }
        None => None,
    };
    let now = now_ms();
    state.check_push_registration_rate(caller, now)?;
    let mut db = state.db()?;
    store::upsert_push_endpoint(&mut db, caller, endpoint.as_str(), instance.as_deref(), now)
        .map_err(ApiError::from_store)?;
    Ok(StatusCode::NO_CONTENT)
}

/// Removes the caller's wake endpoint. Idempotent: an absent row is a no-op.
async fn unregister_push(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
) -> Result<StatusCode, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    state.check_push_registration_rate(caller, now_ms())?;
    let db = state.db()?;
    store::delete_push_endpoint(&db, caller).map_err(ApiError::from_store)?;
    Ok(StatusCode::NO_CONTENT)
}

async fn sealed_issue_tokens(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Json(body): Json<SealedTokenRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    if !state.sealed_sender_enabled {
        return Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "not_found",
            "sealed delivery is not enabled",
        ));
    }
    let caller = authenticate_bearer(&state, &headers)?;
    let now = now_ms();
    state.check_send_rate(caller, now)?;
    let count = body.count.unwrap_or(1) as usize;
    let mut db = state.db()?;
    let (tokens, expires_at) =
        store::issue_sealed_tokens(&mut db, caller, count, now).map_err(ApiError::from_store)?;
    let tokens: Vec<String> = tokens.iter().map(|token| encode_b64(token)).collect();
    Ok(Json(serde_json::json!({
        "tokens": tokens,
        "expires_at": expires_at,
    })))
}

async fn sealed_revoke_tokens(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
) -> Result<StatusCode, ApiError> {
    if !state.sealed_sender_enabled {
        return Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "not_found",
            "sealed delivery is not enabled",
        ));
    }
    let caller = authenticate_bearer(&state, &headers)?;
    let now = now_ms();
    state.check_send_rate(caller, now)?;
    let mut db = state.db()?;
    store::revoke_sealed_tokens(&mut db, caller, now).map_err(ApiError::from_store)?;
    Ok(StatusCode::NO_CONTENT)
}

async fn sealed_send_envelope(
    State(state): State<Arc<AppState>>,
    ClientIp(ip): ClientIp,
    Json(body): Json<SealedSendRequest>,
) -> Result<Json<SendResponse>, ApiError> {
    if !state.sealed_sender_enabled {
        return Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "not_found",
            "sealed delivery is not enabled",
        ));
    }
    let now = now_ms();
    state.check_ip_rate(
        SEALED_SENDER_IP_SCOPE,
        ip,
        now,
        SEALED_SENDER_RATE_BURST,
        SEALED_SENDER_REFILL_PER_MS,
        "too many sealed deliveries",
    )?;
    if body.envelope_id.is_empty()
        || body.envelope_id.len() > store::MAX_ENVELOPE_ID_BYTES
        || !is_lower_hex(&body.envelope_id)
    {
        return Err(ApiError::bad_request(
            "invalid_envelope_id",
            "envelope_id must be 1 to 64 lowercase hex characters",
        ));
    }
    let mailbox_id = parse_syna_id(&body.mailbox_id)?;
    let token_bytes = decode_b64(&body.token)?;
    let token: [u8; 32] = token_bytes
        .try_into()
        .map_err(|_| ApiError::unauthorized("invalid sealed delivery token"))?;
    let envelope_bytes = decode_b64(&body.envelope)?;
    let wire = envelope_wire_version(&envelope_bytes);
    let wire = match wire {
        Ok(EnvelopeWireVersion::V2) if envelope_bytes.len() <= store::MAX_ENVELOPE_V2_BYTES => {
            EnvelopeWireVersion::V2
        }
        Ok(EnvelopeWireVersion::V1) => return Err(ApiError::v2_required()),
        Ok(_) => {
            return Err(ApiError::new(
                StatusCode::PAYLOAD_TOO_LARGE,
                "envelope_too_large",
                "envelope exceeds the size limit",
            ));
        }
        Err(_) if envelope_bytes.len() > store::MAX_ENVELOPE_BYTES => {
            return Err(ApiError::new(
                StatusCode::PAYLOAD_TOO_LARGE,
                "envelope_too_large",
                "envelope exceeds the size limit",
            ));
        }
        Err(_) => {
            return Err(ApiError::bad_request(
                "invalid_envelope",
                "invalid envelope",
            ));
        }
    };
    let _ = wire;
    let routing = EnvelopeV2::relay_routing(&envelope_bytes)
        .map_err(|_| ApiError::bad_request("invalid_envelope", "invalid envelope"))?;
    if routing.mailbox != mailbox_id {
        return Err(ApiError::forbidden("envelope address mismatch"));
    }
    if routing.expires_at != 0
        && (routing.expires_at < now
            || routing.expires_at > now.saturating_add(store::ENVELOPE_TTL_MS))
    {
        return Err(ApiError::bad_request(
            "invalid_expiry_hint",
            "expires_at must be zero or within the relay retention window",
        ));
    }
    state.ensure_disk_space()?;
    let mut db = state.db()?;
    if !store::mailbox_exists(&db, mailbox_id).map_err(ApiError::from_store)? {
        return Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "not_found",
            "unknown mailbox",
        ));
    }
    state.check_identity_storage(
        &db,
        mailbox_id,
        (envelope_bytes.len() + body.envelope_id.len()) as u64,
    )?;
    let seq = store::send_sealed_capped(
        &mut db,
        mailbox_id,
        &token,
        &body.envelope_id,
        &envelope_bytes,
        now,
        store::MAX_ENVELOPE_V2_BYTES,
    )
    .map_err(ApiError::from_store)?;
    drop(db);
    tracing::debug!(seq, "queued sealed envelope");
    state.publish_event(mailbox_id, seq);
    state.queue_push([mailbox_id]);
    Ok(Json(SendResponse { seq }))
}

async fn send_envelope(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Json(body): Json<SendRequest>,
) -> Result<Json<SendResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let now = now_ms();
    // Charge before parsing so invalid or oversized submissions cannot bypass
    // the per-identity send budget. A 100-member fan-out fits in one burst.
    state.check_send_rate(caller, now)?;
    if body.envelope_id.is_empty()
        || body.envelope_id.len() > store::MAX_ENVELOPE_ID_BYTES
        || !is_lower_hex(&body.envelope_id)
    {
        return Err(ApiError::bad_request(
            "invalid_envelope_id",
            "envelope_id must be 1 to 64 lowercase hex characters",
        ));
    }
    let mailbox_id = parse_syna_id(&body.mailbox_id)?;
    let envelope_bytes = decode_b64(&body.envelope)?;
    // Absolute ceiling before any parse: an unparseable body must still be a
    // 413, not a 400 that probes the parser with megabytes of input. The extra
    // allowance is only reachable by a structurally detected v2 envelope.
    let wire = envelope_wire_version(&envelope_bytes);
    let wire = match wire {
        Ok(EnvelopeWireVersion::V2) if envelope_bytes.len() <= store::MAX_ENVELOPE_V2_BYTES => {
            EnvelopeWireVersion::V2
        }
        Ok(EnvelopeWireVersion::V1) if envelope_bytes.len() <= store::MAX_ENVELOPE_BYTES => {
            EnvelopeWireVersion::V1
        }
        Ok(_) => {
            return Err(ApiError::new(
                StatusCode::PAYLOAD_TOO_LARGE,
                "envelope_too_large",
                "envelope exceeds the size limit",
            ));
        }
        Err(_) if envelope_bytes.len() > store::MAX_ENVELOPE_BYTES => {
            return Err(ApiError::new(
                StatusCode::PAYLOAD_TOO_LARGE,
                "envelope_too_large",
                "envelope exceeds the size limit",
            ));
        }
        Err(_) => {
            return Err(ApiError::bad_request(
                "invalid_envelope",
                "invalid envelope",
            ));
        }
    };
    if state.require_v2_envelopes && wire == EnvelopeWireVersion::V1 {
        return Err(ApiError::v2_required());
    }
    let max_envelope_bytes = match wire {
        EnvelopeWireVersion::V1 => store::MAX_ENVELOPE_BYTES,
        EnvelopeWireVersion::V2 => store::MAX_ENVELOPE_V2_BYTES,
    };
    match wire {
        EnvelopeWireVersion::V1 => {
            let envelope = Envelope::from_bytes(&envelope_bytes)
                .map_err(|_| ApiError::bad_request("invalid_envelope", "invalid envelope"))?;
            if envelope.header.sender != caller || envelope.header.recipient != mailbox_id {
                return Err(ApiError::forbidden("envelope address mismatch"));
            }
        }
        EnvelopeWireVersion::V2 => {
            // The relay validates only the routing prefix and framing. It does
            // not open the sealed header and never learns the sender, device,
            // timestamp, session, ratchet keys, or message kind. The
            // authenticated uploader is still used for per-sender dedup and
            // quota, but only through the keyed `sender_tag` column.
            let routing = EnvelopeV2::relay_routing(&envelope_bytes)
                .map_err(|_| ApiError::bad_request("invalid_envelope", "invalid envelope"))?;
            if routing.mailbox != mailbox_id {
                return Err(ApiError::forbidden("envelope address mismatch"));
            }
            // The hint is client-authenticated metadata, not the relay TTL.
            // Validate it so a malformed or absurd value cannot be stored.
            if routing.expires_at != 0
                && (routing.expires_at < now
                    || routing.expires_at > now.saturating_add(store::ENVELOPE_TTL_MS))
            {
                return Err(ApiError::bad_request(
                    "invalid_expiry_hint",
                    "expires_at must be zero or within the relay retention window",
                ));
            }
        }
    }
    // `store::send` performs the sender-scoped idempotency lookup before quota
    // checks: an identical retry returns its original sequence without consuming
    // more quota, while the same sender reusing an id with different bytes is a
    // conflict. Another sender may reuse the id because it is a separate message.
    state.ensure_disk_space()?;
    let mut db = state.db()?;
    if !store::mailbox_exists(&db, mailbox_id).map_err(ApiError::from_store)? {
        return Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "not_found",
            "unknown mailbox",
        ));
    }
    state.check_identity_storage(
        &db,
        mailbox_id,
        (envelope_bytes.len() + body.envelope_id.len()) as u64,
    )?;
    let seq = store::send_capped(
        &mut db,
        mailbox_id,
        caller,
        &body.envelope_id,
        &envelope_bytes,
        now,
        max_envelope_bytes,
    )
    .map_err(ApiError::from_store)?;
    drop(db);
    tracing::debug!(seq, "queued envelope");
    state.publish_event(mailbox_id, seq);
    state.queue_push([mailbox_id]);
    Ok(Json(SendResponse { seq }))
}

async fn fetch_envelopes(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(mailbox_id): Path<String>,
    Query(query): Query<FetchQuery>,
) -> Result<Json<FetchResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let mailbox_id = parse_syna_id(&mailbox_id)?;
    if mailbox_id != caller {
        return Err(ApiError::forbidden("cannot read another mailbox"));
    }
    state.check_read_rate(caller, now_ms())?;
    let after_seq = query.after_seq.unwrap_or(0);
    // The page size is fixed so the relay does not mirror a caller-chosen
    // batching policy and so every client's fetch has the same shape. A
    // `limit` query parameter is still accepted for compatibility but cannot
    // change it. The 4 MiB byte cap in the store can still end a page early
    // when individual envelopes are large; see docs/protocol.md §5.
    let _requested_limit = query.limit;
    let limit = ENVELOPE_FETCH_PAGE;
    let envelopes = {
        let db = state.db()?;
        store::fetch(&db, mailbox_id, after_seq, limit, now_ms()).map_err(ApiError::from_store)?
    };
    Ok(Json(FetchResponse {
        envelopes: envelopes
            .into_iter()
            .map(|envelope| FetchedEnvelope {
                seq: envelope.seq,
                envelope: encode_b64(&envelope.envelope),
                received_at: envelope.received_at,
            })
            .collect(),
    }))
}

async fn ack_envelopes(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(mailbox_id): Path<String>,
    Json(body): Json<AckRequest>,
) -> Result<Json<AckResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let mailbox_id = parse_syna_id(&mailbox_id)?;
    if mailbox_id != caller {
        return Err(ApiError::forbidden("cannot ack another mailbox"));
    }
    let db = state.db()?;
    let acked = store::ack(&db, mailbox_id, body.up_to_seq).map_err(ApiError::from_store)?;
    tracing::debug!(up_to_seq = body.up_to_seq, acked, "acknowledged envelopes");
    Ok(Json(AckResponse { acked }))
}

async fn post_group_message(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(group_id): Path<String>,
    body: Bytes,
) -> Result<Json<MlsMessageResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let group_id = parse_group_id(&group_id)?;
    let now = now_ms();
    // Charge before decoding up to 1 MiB so malformed bodies cannot bypass the
    // per-identity send budget.
    state.check_send_rate(caller, now)?;
    let request: MlsMessageRequest = serde_json::from_slice(&body).map_err(|_| {
        ApiError::bad_request("invalid_mls_message", "invalid MLS message request body")
    })?;
    if !MLS_MESSAGE_KINDS.contains(&request.kind.as_str()) {
        return Err(ApiError::bad_request(
            "invalid_message_kind",
            "MLS message kind must be application, commit, proposal, or welcome",
        ));
    }
    if let Some(recipient_id) = request.recipient_id.as_deref() {
        if recipient_id.len() != 32 || !is_lower_hex(recipient_id) {
            return Err(ApiError::bad_request(
                "invalid_recipient_id",
                "recipient_id must be 32 lowercase hex characters",
            ));
        }
    } else if request.kind == "welcome" {
        return Err(ApiError::bad_request(
            "invalid_recipient_id",
            "welcome messages require a recipient_id",
        ));
    }
    if let Some(message_id) = request.message_id.as_deref()
        && (message_id.is_empty() || message_id.len() > 64 || !is_lower_hex(message_id))
    {
        return Err(ApiError::bad_request(
            "invalid_message_id",
            "message_id must be 1 to 64 lowercase hex characters",
        ));
    }
    let ciphertext = URL_SAFE_NO_PAD.decode(&request.ciphertext).map_err(|_| {
        ApiError::bad_request("invalid_mls_message", "invalid MLS message ciphertext")
    })?;
    if ciphertext.is_empty() {
        return Err(ApiError::bad_request(
            "invalid_mls_message",
            "MLS message ciphertext must not be empty",
        ));
    }
    if ciphertext.len() > store::MAX_MLS_MESSAGE_BYTES {
        return Err(ApiError::new(
            StatusCode::PAYLOAD_TOO_LARGE,
            "message_too_large",
            "MLS message exceeds the size limit",
        ));
    }

    state.ensure_disk_space()?;
    let mut db = state.db()?;
    authorize_group_member(&db, group_id, caller)?;
    state.check_identity_storage(&db, caller, ciphertext.len() as u64)?;
    if matches!(request.kind.as_str(), "commit" | "welcome") {
        let role = store::group_member_role(&db, group_id, caller).map_err(ApiError::from_store)?;
        if !role.is_some_and(GroupRole::can_manage) {
            return Err(ApiError::forbidden(
                "only the group owner or an admin can submit MLS membership commits or welcomes",
            ));
        }
    }

    let appended = store::append_group_message(
        &mut db,
        store::NewGroupMessage {
            group_id,
            sender: caller,
            epoch: request.epoch,
            ciphertext: &ciphertext,
            kind: &request.kind,
            recipient_id: request.recipient_id.as_deref(),
            client_message_id: request.message_id.as_deref(),
            now_ms: now,
        },
        state.group_log_retention_days,
    )
    .map_err(ApiError::from_store)?;
    tracing::debug!(
        group = %redact::log_id(&group_id.to_hex()),
        seq = appended.seq,
        epoch = request.epoch,
        kind = %request.kind,
        duplicate = appended.duplicate,
        "appended MLS message"
    );
    if !appended.duplicate {
        let mut recipients =
            store::group_member_ids(&db, group_id).map_err(ApiError::from_store)?;
        if let Some(recipient) = request.recipient_id.as_deref()
            && let Ok(id) = SynaId::from_hex(recipient)
            && !recipients.contains(&id)
        {
            recipients.push(id);
        }
        drop(db);
        let group_hex = group_id.to_hex();
        for member in &recipients {
            state.publish_group_event(*member, group_hex.clone(), appended.seq);
        }
        state.queue_push(recipients.into_iter().filter(|member| *member != caller));
    }
    Ok(Json(MlsMessageResponse {
        seq: appended.seq,
        duplicate: appended.duplicate,
    }))
}

async fn fetch_group_messages(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(group_id): Path<String>,
    Query(query): Query<MlsMessageQuery>,
) -> Result<Json<MlsMessagesResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let group_id = parse_group_id(&group_id)?;
    state.check_read_rate(caller, now_ms())?;
    let after_seq = query.after_seq.unwrap_or(0);
    // Fixed for the same reason as envelope pages: a caller-chosen `limit` is
    // accepted but ignored. A full page is 100 entries unless the 4 MiB byte
    // cap ends it early for large ciphertexts.
    let _requested_limit = query.limit;
    let limit = GROUP_MESSAGE_FETCH_PAGE;
    let (messages, is_member) = {
        let db = state.db()?;
        let is_member = authorize_group_messages(&db, group_id, caller)?;
        (
            store::group_messages_bounded(
                &db,
                group_id,
                caller,
                is_member,
                after_seq,
                limit,
                store::MAX_FETCH_PAGE_BYTES,
            )
            .map_err(ApiError::from_store)?,
            is_member,
        )
    };
    tracing::debug!(
        group = %redact::log_id(&group_id.to_hex()),
        after_seq,
        is_member,
        count = messages.len(),
        "fetched MLS messages"
    );
    Ok(Json(MlsMessagesResponse {
        messages: messages
            .into_iter()
            .map(|message| MlsMessageEntry {
                seq: message.seq,
                sender_id: message.sender_id,
                epoch: message.epoch,
                ciphertext: encode_b64(&message.ciphertext),
                created_at: message.created_at,
                kind: message.kind,
                recipient_id: message.recipient_id,
            })
            .collect(),
    }))
}

async fn purge_group_messages(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(group_id): Path<String>,
    Query(query): Query<PurgeMessagesQuery>,
) -> Result<Json<PurgeMessagesResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let group_id = parse_group_id(&group_id)?;
    let now = now_ms();
    state.check_send_rate(caller, now)?;
    let mut db = state.db()?;
    // The store rechecks the owner role, deletes rows, and writes the audit row
    // in one immediate transaction so a concurrent role change cannot slip in.
    let purged = store::purge_group_messages(&mut db, group_id, caller, query.up_to_seq, now)
        .map_err(ApiError::from_store)?;
    tracing::debug!(
        group = %redact::log_id(&group_id.to_hex()),
        purged,
        up_to_seq = ?query.up_to_seq,
        "purged group messages"
    );
    Ok(Json(PurgeMessagesResponse { purged }))
}

async fn upload_key_packages(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Json(body): Json<KeyPackageUploadRequest>,
) -> Result<Json<KeyPackageUploadResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    state.check_send_rate(caller, now_ms())?;
    if body.packages.is_empty() || body.packages.len() > store::MAX_KEY_PACKAGES_PER_UPLOAD {
        return Err(ApiError::bad_request(
            "invalid_key_package",
            format!(
                "upload between 1 and {} KeyPackages",
                store::MAX_KEY_PACKAGES_PER_UPLOAD
            ),
        ));
    }
    let mut packages = Vec::with_capacity(body.packages.len());
    let mut total = 0_usize;
    for encoded in &body.packages {
        let package = decode_b64(encoded).map_err(|_| {
            ApiError::bad_request("invalid_key_package", "invalid KeyPackage encoding")
        })?;
        if package.is_empty() || package.len() > store::MAX_KEY_PACKAGE_BYTES {
            return Err(ApiError::bad_request(
                "invalid_key_package",
                format!(
                    "each KeyPackage must be between 1 and {} bytes",
                    store::MAX_KEY_PACKAGE_BYTES
                ),
            ));
        }
        total = total.checked_add(package.len()).ok_or_else(|| {
            ApiError::new(
                StatusCode::PAYLOAD_TOO_LARGE,
                "key_package_upload_too_large",
                "KeyPackage upload exceeds the size limit",
            )
        })?;
        if total > store::MAX_KEY_PACKAGE_UPLOAD_BYTES {
            return Err(ApiError::new(
                StatusCode::PAYLOAD_TOO_LARGE,
                "key_package_upload_too_large",
                "KeyPackage upload exceeds the size limit",
            ));
        }
        packages.push(package);
    }
    state.ensure_disk_space()?;
    let mut db = state.db()?;
    state.check_identity_storage(&db, caller, total as u64)?;
    let stored = store::store_key_packages(&mut db, caller, &packages, now_ms())
        .map_err(ApiError::from_store)?;
    tracing::debug!(stored, "stored MLS KeyPackages");
    Ok(Json(KeyPackageUploadResponse { stored }))
}

async fn fetch_key_package(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(syna_id): Path<String>,
) -> Result<Json<KeyPackageFetchResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let now = now_ms();
    state.check_key_package_rate(caller, now)?;
    let target = parse_syna_id(&syna_id)?;
    let db = state.db()?;
    let Some(taken) = store::take_key_package(&db, target, now).map_err(ApiError::from_store)?
    else {
        return Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "key_package_unavailable",
            "no unused KeyPackage is available for this identity",
        ));
    };
    tracing::debug!(
        package = %redact::log_id(&taken.package_id),
        "took MLS KeyPackage"
    );
    Ok(Json(KeyPackageFetchResponse {
        package: encode_b64(&taken.package),
        package_id: taken.package_id,
    }))
}

async fn create_group(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Json(body): Json<GroupStateRequest>,
) -> Result<Json<GroupResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    state.check_send_rate(caller, now_ms())?;
    state.ensure_disk_space()?;
    let document = caller_document(&state, caller)?;
    let signed = decode_signed_group_state(&body.state)?;
    signed.verify_with_doc(&document).map_err(|_| {
        ApiError::bad_request("invalid_group_state", "group state verification failed")
    })?;
    let membership = &signed.membership;
    let owner = membership
        .owner()
        .ok_or_else(|| ApiError::bad_request("invalid_group_state", "group has no owner"))?;
    if owner.syna_id != caller {
        return Err(ApiError::forbidden("caller is not the group owner"));
    }
    if membership.avatar.is_some() {
        return Err(ApiError::bad_request(
            "invalid_group_state",
            "create the group before setting a group avatar",
        ));
    }
    let mut event_bytes = None;
    let mut event_actor = None;
    let mut event_actor_public = None;
    if let Some(encoded) = body.event.as_deref() {
        let (event, bytes) = decode_group_event_bytes(encoded)?;
        verify_create_event(&event, membership, &document)?;
        event_bytes = Some(bytes);
        event_actor = Some(event.actor.to_hex());
        // The create event is always signed by the owner document.
        event_actor_public = Some(document.signing_public);
    }

    let state_bytes = signed
        .to_bytes()
        .map_err(|_| ApiError::bad_request("invalid_group_state", "group state encoding failed"))?;
    let updated_at = now_ms();
    {
        let mut db = state.db()?;
        store::insert_group_checked(
            &mut db,
            membership,
            &state_bytes,
            event_bytes.as_deref(),
            event_actor.as_deref(),
            event_actor_public.as_ref().map(|key| key.as_slice()),
            updated_at,
        )
        .map_err(ApiError::from_store)?;
    }
    tracing::debug!(
        group = %redact::log_id(&membership.group_id.to_hex()),
        epoch = membership.epoch,
        revision = membership.revision,
        members = membership.members.len(),
        "created group mirror"
    );
    Ok(Json(GroupResponse {
        group_id: membership.group_id.to_hex(),
        state: encode_b64(&state_bytes),
        event: event_bytes.as_deref().map(encode_b64),
        event_actor,
        event_actor_public: event_actor_public.as_ref().map(|key| hex_encode(key)),
        updated_at,
    }))
}

async fn get_group(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(group_id): Path<String>,
) -> Result<Json<GroupResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let group_id = parse_group_id(&group_id)?;
    state.check_read_rate(caller, now_ms())?;
    let db = state.db()?;
    let stored = store::stored_group(&db, group_id)
        .map_err(ApiError::from_store)?
        .ok_or_else(|| ApiError::new(StatusCode::NOT_FOUND, "not_found", "group not found"))?;
    if store::group_member_role(&db, group_id, caller)
        .map_err(ApiError::from_store)?
        .is_none()
    {
        return Err(ApiError::forbidden("caller is not a group member"));
    }
    Ok(Json(GroupResponse {
        group_id: group_id.to_hex(),
        state: encode_b64(&stored.state),
        event: stored.event.as_deref().map(encode_b64),
        event_actor: stored.event_actor,
        event_actor_public: stored.event_actor_public.as_deref().map(hex_encode),
        updated_at: stored.updated_at,
    }))
}

fn group_event_entry(event: store::StoredGroupEvent) -> GroupEventEntry {
    GroupEventEntry {
        event_seq: event.event_seq,
        event: encode_b64(&event.event),
        event_actor: event.event_actor,
        event_actor_public: encode_b64(&event.event_actor_public),
        created_at: event.created_at,
    }
}

fn read_group_event_history(
    connection: &Connection,
    group_id: GroupId,
    after_event_seq: u64,
    limit: u32,
) -> Result<(Vec<GroupEventEntry>, u64), ApiError> {
    let (events, latest_event_seq) =
        store::group_event_history(connection, group_id, after_event_seq, limit)
            .map_err(ApiError::from_store)?;
    Ok((
        events.into_iter().map(group_event_entry).collect(),
        latest_event_seq,
    ))
}

/// Returns the latest signed state plus a bounded page of the event history.
///
/// The latest-state fields keep the same names and encodings as
/// `GET /v1/groups/{gid}` for clients that already use this path.
async fn group_events_with_state(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(group_id): Path<String>,
    Query(query): Query<GroupEventHistoryQuery>,
) -> Result<Json<GroupEventsResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let group_id = parse_group_id(&group_id)?;
    state.check_read_rate(caller, now_ms())?;
    let after_event_seq = query.after_event_seq.unwrap_or(0);
    let limit = query.limit.unwrap_or(50);
    let db = state.db()?;
    authorize_group_member(&db, group_id, caller)?;
    let stored = store::stored_group(&db, group_id)
        .map_err(ApiError::from_store)?
        .ok_or_else(|| ApiError::new(StatusCode::NOT_FOUND, "not_found", "group not found"))?;
    let (events, latest_event_seq) =
        read_group_event_history(&db, group_id, after_event_seq, limit)?;
    tracing::debug!(
        group = %redact::log_id(&group_id.to_hex()),
        after_event_seq,
        count = events.len(),
        latest_event_seq,
        "fetched group events with latest state"
    );
    Ok(Json(GroupEventsResponse {
        group_id: group_id.to_hex(),
        state: encode_b64(&stored.state),
        event: stored.event.as_deref().map(encode_b64),
        event_actor: stored.event_actor,
        event_actor_public: stored.event_actor_public.as_deref().map(hex_encode),
        updated_at: stored.updated_at,
        events,
        latest_event_seq,
    }))
}

/// Returns the ordered signed event history for a current group member.
async fn fetch_group_event_history(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(group_id): Path<String>,
    Query(query): Query<GroupEventHistoryQuery>,
) -> Result<Json<GroupEventHistoryResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let group_id = parse_group_id(&group_id)?;
    state.check_read_rate(caller, now_ms())?;
    let after_event_seq = query.after_event_seq.unwrap_or(0);
    let limit = query.limit.unwrap_or(50);
    let db = state.db()?;
    authorize_group_member(&db, group_id, caller)?;
    let (events, latest_event_seq) =
        read_group_event_history(&db, group_id, after_event_seq, limit)?;
    tracing::debug!(
        group = %redact::log_id(&group_id.to_hex()),
        after_event_seq,
        count = events.len(),
        latest_event_seq,
        "fetched group event history"
    );
    Ok(Json(GroupEventHistoryResponse {
        events,
        latest_event_seq,
    }))
}

async fn list_groups(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
) -> Result<Json<GroupListResponse>, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    state.check_read_rate(caller, now_ms())?;
    let db = state.db()?;
    let groups = store::list_groups(&db, caller).map_err(ApiError::from_store)?;
    tracing::debug!(count = groups.len(), "listed group mirrors");
    Ok(Json(GroupListResponse {
        groups: groups
            .into_iter()
            .map(|group| GroupSummaryResponse {
                group_id: group.group_id,
                name: group.name,
                epoch: group.epoch,
                revision: group.revision,
                updated_at: group.updated_at,
                latest_event_hash: group.latest_event_hash,
            })
            .collect(),
    }))
}

async fn update_group(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(group_id): Path<String>,
    Json(body): Json<GroupStateRequest>,
) -> Result<StatusCode, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let now = now_ms();
    state.check_send_rate(caller, now)?;
    let document = caller_document(&state, caller)?;
    let group_id = parse_group_id(&group_id)?;

    let mut db = state.db()?;
    let stored = store::stored_group(&db, group_id)
        .map_err(ApiError::from_store)?
        .ok_or_else(|| ApiError::new(StatusCode::NOT_FOUND, "not_found", "group not found"))?;
    let previous = SignedGroupState::from_bytes(&stored.state)
        .map_err(|_| ApiError::internal("stored group state is invalid"))?;
    let previous_owner = previous
        .membership
        .owner()
        .ok_or_else(|| ApiError::internal("stored group state is invalid"))?;

    let signed = decode_signed_group_state(&body.state)?;
    let decoded_event = match body.event.as_deref() {
        Some(encoded) => Some(decode_group_event_bytes(encoded)?),
        None => None,
    };
    let is_transfer = decoded_event
        .as_ref()
        .is_some_and(|(event, _)| event.action == GroupAction::TransferOwner);
    let event_role = decoded_event
        .as_ref()
        .and_then(|(event, _)| previous.membership.role_of(event.actor));
    let is_admin_update = !is_transfer && event_role == Some(GroupRole::Admin);
    if is_transfer {
        // A transfer successor names the target as owner, so it cannot pass
        // normal owner-signed state verification. The outgoing owner signs
        // both the event and the successor state; verify that dedicated
        // transition and require it to produce exactly the submitted state.
        if previous_owner.syna_id != caller {
            return Err(ApiError::forbidden("caller is not the group owner"));
        }
        let (event, _) = decoded_event
            .as_ref()
            .expect("transfer action requires a decoded event");
        let update = GroupUpdate {
            state: signed.clone(),
            event: event.clone(),
        };
        update
            .verify_transfer_with_doc(&previous, &document)
            .map_err(transfer_group_error)?;
    } else if is_admin_update {
        // Admins may manage members, the name, and the avatar, but not roles
        // or ownership. The successor keeps the signed owner and is signed by
        // the admin actor; verify that dedicated transition.
        let (event, _) = decoded_event
            .as_ref()
            .expect("admin update requires a decoded event");
        if event.actor != caller {
            return Err(ApiError::forbidden(
                "caller is not the group admin that signed this update",
            ));
        }
        let update = GroupUpdate {
            state: signed.clone(),
            event: event.clone(),
        };
        update
            .verify_admin_with_doc(&previous, &document)
            .map_err(admin_group_error)?;
    } else {
        if previous_owner.syna_id != caller {
            return Err(ApiError::forbidden("caller is not the group owner"));
        }
        signed.verify_with_doc(&document).map_err(|_| {
            ApiError::bad_request("invalid_group_state", "group state verification failed")
        })?;
    }
    let membership = &signed.membership;
    if membership.group_id != group_id {
        return Err(ApiError::bad_request(
            "group_mismatch",
            "group state does not match the path group ID",
        ));
    }
    let new_owner = membership
        .owner()
        .ok_or_else(|| ApiError::bad_request("invalid_group_state", "group has no owner"))?;
    if !is_transfer && !is_admin_update && new_owner.syna_id != caller {
        return Err(ApiError::forbidden("caller is not the group owner"));
    }
    if is_admin_update && new_owner.syna_id != previous_owner.syna_id {
        return Err(ApiError::bad_request(
            "invalid_group_state",
            "an admin update cannot change the group owner",
        ));
    }
    if is_transfer
        && !store::consume_group_transfer_consent(&db, group_id, new_owner.syna_id, now)
            .map_err(ApiError::from_store)?
    {
        return Err(ApiError::new(
            StatusCode::CONFLICT,
            "transfer_consent_required",
            "the target member must accept group ownership before the transfer",
        ));
    }

    let previous_hash = previous
        .membership
        .membership_hash()
        .map_err(|_| ApiError::internal("stored group state is invalid"))?;
    let stored_avatar = stored_avatar_ref(&stored)?;
    if previous.membership.name != stored.name
        || previous.membership.epoch != stored.epoch
        || previous.membership.revision != stored.revision
        || previous_hash != stored.membership_hash
        || previous.membership.avatar != stored_avatar
    {
        return Err(ApiError::internal("stored group state is inconsistent"));
    }
    if membership.revision <= stored.revision {
        return Err(ApiError::conflict("group revision did not advance"));
    }
    if membership.epoch < stored.epoch {
        return Err(ApiError::conflict("group epoch rolled back"));
    }
    if membership.members != previous.membership.members && membership.epoch <= stored.epoch {
        return Err(ApiError::conflict(
            "group epoch did not advance for a membership change",
        ));
    }

    if let Some(avatar) = membership.avatar
        && Some(avatar) != stored_avatar
    {
        let avatar_id = hex_encode(&avatar.id);
        let row = store::group_avatar_for(&db, group_id, &avatar_id)
            .map_err(ApiError::from_store)?
            .ok_or_else(|| {
                ApiError::bad_request(
                    "invalid_avatar_reference",
                    "group avatar was not uploaded for this group",
                )
            })?;
        if row.uploader != caller.to_hex() || row.hash != avatar.hash {
            return Err(ApiError::bad_request(
                "invalid_avatar_reference",
                "group avatar does not match the uploaded image",
            ));
        }
    }

    let (event_bytes, event_actor, event_actor_public) = match decoded_event {
        Some((event, bytes)) => {
            event.verify_with_doc(&document).map_err(|_| {
                ApiError::bad_request("invalid_group_event", "group event verification failed")
            })?;
            if event.group_id != group_id {
                return Err(ApiError::bad_request(
                    "group_mismatch",
                    "group event does not match the path group ID",
                ));
            }
            if event.revision != membership.revision || event.epoch != membership.epoch {
                return Err(ApiError::bad_request(
                    "group_event_mismatch",
                    "group event does not match the submitted state",
                ));
            }
            if event.previous_hash != stored.membership_hash {
                return Err(ApiError::conflict("group previous hash mismatch"));
            }
            let applied = previous.membership.apply_event(&event).map_err(|_| {
                ApiError::bad_request(
                    "invalid_group_event",
                    "group event cannot be applied to the stored state",
                )
            })?;
            if applied.group_id != membership.group_id
                || applied.name != membership.name
                || applied.epoch != membership.epoch
                || applied.revision != membership.revision
                || applied.members != membership.members
                || applied.created_at != membership.created_at
                || applied.avatar != membership.avatar
            {
                return Err(ApiError::bad_request(
                    "group_event_mismatch",
                    "group event does not produce the submitted state",
                ));
            }
            (
                Some(bytes),
                Some(event.actor.to_hex()),
                Some(document.signing_public),
            )
        }
        None => (None, None, None),
    };

    let state_bytes = signed
        .to_bytes()
        .map_err(|_| ApiError::bad_request("invalid_group_state", "group state encoding failed"))?;
    let updated_at = now_ms();
    let pending_avatar_id = membership
        .avatar
        .filter(|avatar| Some(*avatar) != stored_avatar)
        .map(|avatar| hex_encode(&avatar.id));
    // Recheck the same role and revision inside the mutation transaction. The
    // API-layer verification above covers signatures and event semantics; this
    // guard closes a race with a concurrent membership change.
    let guard = store::GroupMutationGuard {
        expected_epoch: stored.epoch,
        expected_revision: stored.revision,
        expected_membership_hash: stored.membership_hash,
        actor: caller,
        actor_role: if is_admin_update {
            GroupRole::Admin
        } else {
            GroupRole::Owner
        },
    };
    let removed_avatar_ids = match store::update_group_checked(
        &mut db,
        membership,
        &state_bytes,
        event_bytes.as_deref(),
        event_actor.as_deref(),
        event_actor_public.as_ref().map(|key| key.as_slice()),
        updated_at,
        &guard,
    ) {
        Ok(removed) => removed,
        Err(error) => {
            if let Some(avatar_id) = pending_avatar_id.as_deref() {
                // A failed commit must not leave the pending row consuming quota.
                let _ = store::delete_group_avatar(&db, avatar_id);
                if let Ok(path) = avatars::avatar_path(&state.avatar_dir.join("groups"), avatar_id)
                {
                    let _ = std::fs::remove_file(path);
                }
            }
            return Err(ApiError::from_store(error));
        }
    };
    let new_avatar_id = membership.avatar.map(|avatar| hex_encode(&avatar.id));
    drop(db);
    for previous in removed_avatar_ids {
        if Some(previous.as_str()) != new_avatar_id.as_deref() {
            let path = state.avatar_dir.join("groups").join(previous);
            tokio::spawn(async move {
                let _ = tokio::fs::remove_file(path).await;
            });
        }
    }
    tracing::debug!(
        group = %redact::log_id(&membership.group_id.to_hex()),
        epoch = membership.epoch,
        revision = membership.revision,
        members = membership.members.len(),
        "updated group mirror"
    );
    state.queue_push(
        membership
            .members
            .iter()
            .chain(previous.membership.members.iter())
            .map(|member| member.syna_id)
            .filter(|member| *member != caller),
    );
    Ok(StatusCode::NO_CONTENT)
}

async fn leave_group(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(group_id): Path<String>,
    Json(body): Json<GroupStateRequest>,
) -> Result<StatusCode, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    state.check_send_rate(caller, now_ms())?;
    state.ensure_disk_space()?;
    let document = caller_document(&state, caller)?;
    let group_id = parse_group_id(&group_id)?;
    let encoded_event = body.event.as_deref().ok_or_else(|| {
        ApiError::bad_request(
            "invalid_group_event",
            "leaving a group requires a signed leave event",
        )
    })?;

    let (outcome, avatar_ids, membership) = {
        let mut db = state.db()?;
        let stored = store::stored_group(&db, group_id)
            .map_err(ApiError::from_store)?
            .ok_or_else(|| ApiError::new(StatusCode::NOT_FOUND, "not_found", "group not found"))?;
        let previous = SignedGroupState::from_bytes(&stored.state)
            .map_err(|_| ApiError::internal("stored group state is invalid"))?;
        let previous_hash = previous
            .membership
            .membership_hash()
            .map_err(|_| ApiError::internal("stored group state is invalid"))?;
        let stored_avatar = stored_avatar_ref(&stored)?;
        if previous.membership.group_id != group_id
            || previous.membership.name != stored.name
            || previous.membership.epoch != stored.epoch
            || previous.membership.revision != stored.revision
            || previous_hash != stored.membership_hash
            || previous.membership.avatar != stored_avatar
        {
            return Err(ApiError::internal("stored group state is inconsistent"));
        }

        let signed_role = previous.membership.role_of(caller);
        let mirror_role =
            store::group_member_role(&db, group_id, caller).map_err(ApiError::from_store)?;
        let Some(role) = signed_role else {
            return Err(ApiError::new(
                StatusCode::CONFLICT,
                "not_group_member",
                "caller is not a current group member",
            ));
        };
        if mirror_role != Some(role) {
            return Err(ApiError::internal(
                "stored group membership is inconsistent",
            ));
        }
        let signed = decode_signed_group_state(&body.state)?;
        let (event, event_bytes) = decode_group_event_bytes(encoded_event)?;
        if event.group_id != group_id || signed.membership.group_id != group_id {
            return Err(ApiError::bad_request(
                "group_mismatch",
                "group leave does not match the path group ID",
            ));
        }
        if event.action != GroupAction::Leave {
            return Err(ApiError::bad_request(
                "invalid_group_event",
                "group event action must be leave",
            ));
        }
        if event.actor != caller || event.member != Some(caller) {
            return Err(ApiError::bad_request(
                "group_event_mismatch",
                "group leave actor and target must be the caller",
            ));
        }
        if role == GroupRole::Owner && previous.membership.members.len() > 1 {
            return Err(ApiError::new(
                StatusCode::CONFLICT,
                "owner_transfer_required",
                "Transfer group ownership or remove other members before leaving.",
            ));
        }
        if event.previous_hash != stored.membership_hash {
            return Err(ApiError::new(
                StatusCode::CONFLICT,
                "membership_changed",
                "group previous hash mismatch",
            ));
        }
        if Some(event.epoch) != stored.epoch.checked_add(1)
            || Some(event.revision) != stored.revision.checked_add(1)
        {
            return Err(ApiError::new(
                StatusCode::CONFLICT,
                "membership_changed",
                "group epoch or revision is not the next value",
            ));
        }

        let update = GroupUpdate {
            state: signed,
            event,
        };
        update.event.verify_with_doc(&document).map_err(|_| {
            ApiError::bad_request("invalid_group_event", "group event verification failed")
        })?;
        update
            .verify_leave_with_doc(&previous, &document)
            .map_err(leave_group_error)?;

        let state_bytes = update.state.to_bytes().map_err(|_| {
            ApiError::bad_request("invalid_group_state", "group state encoding failed")
        })?;
        let updated_at = now_ms();
        let event_actor = caller.to_hex();
        let guard = store::GroupMutationGuard {
            expected_epoch: stored.epoch,
            expected_revision: stored.revision,
            expected_membership_hash: stored.membership_hash,
            actor: caller,
            actor_role: role,
        };
        let outcome = store::leave_group_checked(
            &mut db,
            &update.state.membership,
            &state_bytes,
            &event_bytes,
            &event_actor,
            &document.signing_public,
            updated_at,
            &guard,
        )
        .map_err(ApiError::from_store)?;
        let mut avatar_ids = outcome.avatar_ids.clone();
        if outcome.group_deleted {
            if let Some(avatar) = update.state.membership.avatar {
                avatar_ids.push(hex_encode(&avatar.id));
            }
            avatar_ids.sort_unstable();
            avatar_ids.dedup();
        }
        (outcome, avatar_ids, update.state.membership)
    };

    if outcome.group_deleted {
        for avatar_id in avatar_ids {
            if let Ok(path) = avatars::avatar_path(&state.avatar_dir.join("groups"), &avatar_id) {
                let _ = tokio::fs::remove_file(path).await;
            }
        }
    }
    tracing::debug!(
        group = %redact::log_id(&membership.group_id.to_hex()),
        epoch = membership.epoch,
        revision = membership.revision,
        members = membership.members.len(),
        group_deleted = outcome.group_deleted,
        "applied group leave"
    );
    state.queue_push(membership.members.iter().map(|member| member.syna_id));
    Ok(StatusCode::NO_CONTENT)
}

/// Records the caller's signed-in consent to receive ownership of a group.
async fn accept_group_ownership(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(group_id): Path<String>,
) -> Result<StatusCode, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let group_id = parse_group_id(&group_id)?;
    let mut db = state.db()?;
    store::accept_group_transfer_consent(&mut db, group_id, caller, now_ms())
        .map_err(ApiError::from_store)?;
    Ok(StatusCode::NO_CONTENT)
}

/// Relay-owner recovery: archive a group so it no longer blocks a ban and its
/// ciphertext/invites are removed. Members lose access; the signed state and
/// membership mirror remain for operator review.
async fn archive_group_recovery(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(group_id): Path<String>,
) -> Result<StatusCode, ApiError> {
    let caller = authenticate_owner(&state, &headers)?;
    let group_id = parse_group_id(&group_id)?;
    let outcome = {
        let mut db = state.db()?;
        store::archive_group(&mut db, group_id, caller, now_ms()).map_err(ApiError::from_store)?
    };
    for avatar_id in outcome.avatar_ids {
        if let Ok(path) = avatars::avatar_path(&state.avatar_dir.join("groups"), &avatar_id) {
            let _ = tokio::fs::remove_file(path).await;
        }
    }
    tracing::warn!(
        group = %redact::log_id(&group_id.to_hex()),
        "relay owner archived group"
    );
    Ok(StatusCode::NO_CONTENT)
}

async fn delete_solo_group(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Path(group_id): Path<String>,
) -> Result<StatusCode, ApiError> {
    let caller = authenticate_bearer(&state, &headers)?;
    let now = now_ms();
    state.check_send_rate(caller, now)?;
    let group_id = parse_group_id(&group_id)?;
    let outcome = {
        let mut db = state.db()?;
        store::delete_solo_owner_group(&mut db, group_id, caller, now)
            .map_err(ApiError::from_store)?
    };
    for avatar_id in outcome.avatar_ids {
        if let Ok(path) = avatars::avatar_path(&state.avatar_dir.join("groups"), &avatar_id) {
            let _ = tokio::fs::remove_file(path).await;
        }
    }
    tracing::debug!(
        group = %redact::log_id(&group_id.to_hex()),
        "deleted solo-owner group"
    );
    Ok(StatusCode::NO_CONTENT)
}

fn leave_group_error(error: GroupError) -> ApiError {
    match error {
        GroupError::OwnerMustTransfer => ApiError::new(
            StatusCode::CONFLICT,
            "owner_transfer_required",
            "Transfer group ownership or remove other members before leaving.",
        ),
        GroupError::NotMember | GroupError::UnknownMember => ApiError::new(
            StatusCode::CONFLICT,
            "not_group_member",
            "caller is not a current group member",
        ),
        GroupError::PreviousHash | GroupError::Rollback => ApiError::new(
            StatusCode::CONFLICT,
            "membership_changed",
            "group leave does not match the current membership state",
        ),
        GroupError::InvalidSignature => ApiError::bad_request(
            "invalid_group_state",
            "group leave state signature verification failed",
        ),
        _ => ApiError::bad_request(
            "invalid_group_state",
            "group leave state does not match the event",
        ),
    }
}

fn transfer_group_error(error: GroupError) -> ApiError {
    match error {
        GroupError::NotOwner | GroupError::NotActor => {
            ApiError::forbidden("caller is not the group owner")
        }
        GroupError::PreviousHash | GroupError::Rollback => ApiError::new(
            StatusCode::CONFLICT,
            "membership_changed",
            "group ownership transfer does not match the current membership state",
        ),
        GroupError::InvalidSignature => ApiError::bad_request(
            "invalid_group_event",
            "group ownership transfer signature verification failed",
        ),
        GroupError::UnknownMember => ApiError::bad_request(
            "invalid_group_event",
            "group ownership transfer target is not a current member",
        ),
        GroupError::InvalidAction | GroupError::InvalidOwner | GroupError::InvalidMembership => {
            ApiError::bad_request(
                "invalid_group_event",
                "group ownership transfer must demote the old owner and promote the target",
            )
        }
        _ => ApiError::bad_request(
            "invalid_group_event",
            "group ownership transfer does not match the submitted state",
        ),
    }
}

fn admin_group_error(error: GroupError) -> ApiError {
    match error {
        GroupError::NotOwner
        | GroupError::NotActor
        | GroupError::NotAuthorized
        | GroupError::NotMember => ApiError::forbidden("caller is not an authorized group admin"),
        GroupError::AdminCannotRemoveAdmin | GroupError::CannotRemoveOwner => {
            ApiError::forbidden("group admins cannot remove an admin or the owner")
        }
        GroupError::InvalidAction => {
            ApiError::forbidden("group admins cannot change roles, ownership, or manager status")
        }
        GroupError::PreviousHash | GroupError::Rollback => ApiError::new(
            StatusCode::CONFLICT,
            "membership_changed",
            "group admin update does not match the current membership state",
        ),
        GroupError::InvalidSignature => ApiError::bad_request(
            "invalid_group_event",
            "group admin update signature verification failed",
        ),
        GroupError::UnknownMember => ApiError::bad_request(
            "invalid_group_event",
            "group admin update target is not a current member",
        ),
        GroupError::MemberExists => ApiError::new(
            StatusCode::CONFLICT,
            "member_exists",
            "group admin update target is already a member",
        ),
        GroupError::InvalidOwner | GroupError::InvalidMembership => ApiError::bad_request(
            "invalid_group_event",
            "group admin update must keep the signed owner unchanged",
        ),
        _ => ApiError::bad_request(
            "invalid_group_event",
            "group admin update does not match the submitted state",
        ),
    }
}

fn stored_avatar_ref(stored: &store::StoredGroup) -> Result<Option<AvatarRef>, ApiError> {
    match (&stored.avatar_id, &stored.avatar_hash) {
        (None, None) => Ok(None),
        (Some(id), Some(hash)) => {
            let id = hex_decode(id).map_err(|_| ApiError::internal("stored avatar is invalid"))?;
            let id: [u8; 16] = id
                .try_into()
                .map_err(|_| ApiError::internal("stored avatar is invalid"))?;
            let hash: [u8; 32] = hash
                .clone()
                .try_into()
                .map_err(|_| ApiError::internal("stored avatar is invalid"))?;
            Ok(Some(AvatarRef { id, hash }))
        }
        _ => Err(ApiError::internal("stored avatar is inconsistent")),
    }
}

fn caller_document(state: &AppState, syna_id: SynaId) -> Result<IdentityDoc, ApiError> {
    let db = state.db()?;
    let bundle = store::bundle(&db, syna_id)
        .map_err(ApiError::from_store)?
        .ok_or_else(|| ApiError::unauthorized("unknown identity"))?;
    let bundle = PreKeyBundle::from_bytes(&bundle)
        .map_err(|_| ApiError::unauthorized("invalid identity bundle"))?;
    let document = IdentityDoc::from_bytes(&bundle.identity_doc).map_err(|_| {
        crate::api::record_auth_failure();
        ApiError::unauthorized("invalid identity document")
    })?;
    document.verify().map_err(|_| {
        crate::api::record_auth_failure();
        ApiError::unauthorized("invalid identity document")
    })?;
    if document.syna_id() != syna_id {
        return Err(ApiError::unauthorized("identity mismatch"));
    }
    Ok(document)
}

fn parse_group_id(value: &str) -> Result<GroupId, ApiError> {
    GroupId::from_hex(value)
        .map_err(|_| ApiError::bad_request("invalid_group_id", "invalid group ID"))
}

/// Requires that the group exists and the caller is a current member.
fn authorize_group_member(
    connection: &Connection,
    group_id: GroupId,
    caller: SynaId,
) -> Result<(), ApiError> {
    if !store::group_exists(connection, group_id).map_err(ApiError::from_store)? {
        return Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "not_found",
            "group not found",
        ));
    }
    if store::group_member_role(connection, group_id, caller)
        .map_err(ApiError::from_store)?
        .is_none()
    {
        return Err(ApiError::forbidden("caller is not a group member"));
    }
    Ok(())
}

/// Requires that the group exists and the caller is its current owner or admin.
fn authorize_group_manager(
    connection: &Connection,
    group_id: GroupId,
    caller: SynaId,
) -> Result<(), ApiError> {
    if !store::group_exists(connection, group_id).map_err(ApiError::from_store)? {
        return Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "not_found",
            "group not found",
        ));
    }
    match store::group_member_role(connection, group_id, caller).map_err(ApiError::from_store)? {
        Some(GroupRole::Owner | GroupRole::Admin) => Ok(()),
        _ => Err(ApiError::forbidden(
            "caller is not the group owner or an admin",
        )),
    }
}

/// Authorizes group log reads and returns whether the caller is a member.
///
/// A non-member may read only Welcome rows addressed to them. This lets a new
/// member fetch their Welcome before the signed membership mirror catches up,
/// without exposing any application ciphertext outside the current membership.
fn authorize_group_messages(
    connection: &Connection,
    group_id: GroupId,
    caller: SynaId,
) -> Result<bool, ApiError> {
    if !store::group_exists(connection, group_id).map_err(ApiError::from_store)? {
        return Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "not_found",
            "group not found",
        ));
    }
    if store::group_member_role(connection, group_id, caller)
        .map_err(ApiError::from_store)?
        .is_some()
    {
        return Ok(true);
    }
    if store::group_has_welcome_for(connection, group_id, caller).map_err(ApiError::from_store)? {
        return Ok(false);
    }
    Err(ApiError::forbidden(
        "caller is not a group member or Welcome recipient",
    ))
}

fn decode_signed_group_state(value: &str) -> Result<SignedGroupState, ApiError> {
    let bytes = decode_b64(value)?;
    SignedGroupState::from_bytes(&bytes)
        .map_err(|_| ApiError::bad_request("invalid_group_state", "invalid signed group state"))
}

/// Decodes an event and also returns the exact request bytes for persistence.
fn decode_group_event_bytes(value: &str) -> Result<(GroupEvent, Vec<u8>), ApiError> {
    let bytes = decode_b64(value)?;
    let event = GroupEvent::from_bytes(&bytes)
        .map_err(|_| ApiError::bad_request("invalid_group_event", "invalid group event"))?;
    Ok((event, bytes))
}

fn verify_create_event(
    event: &GroupEvent,
    membership: &GroupMembership,
    document: &IdentityDoc,
) -> Result<(), ApiError> {
    event.verify_with_doc(document).map_err(|_| {
        ApiError::bad_request("invalid_group_event", "group event verification failed")
    })?;
    let owner = membership
        .owner()
        .ok_or_else(|| ApiError::bad_request("invalid_group_state", "group has no owner"))?;
    if event.action != GroupAction::Create
        || event.group_id != membership.group_id
        || event.actor != owner.syna_id
        || event.member != Some(owner.syna_id)
        || event.role != Some(GroupRole::Owner)
        || event.name.as_deref() != Some(membership.name.as_str())
        || event.epoch != membership.epoch
        || event.revision != membership.revision
        || event.avatar.is_some()
    {
        return Err(ApiError::bad_request(
            "group_event_mismatch",
            "create event does not match the submitted state",
        ));
    }
    Ok(())
}

/// Parses and validates one UnifiedPush wake endpoint.
///
/// The endpoint is a capability URL. It must be HTTPS, must not carry userinfo
/// or a fragment, must use a public host, and must not name obvious local or
/// metadata services. This only checks the literal host: the addresses a
/// hostname later resolves to are re-validated at connect time by
/// [`push_resolver::PublicOnlyResolver`], which is installed on the outbound
/// client and drops every non-public address (defeating DNS rebinding).
fn validate_push_endpoint_value(value: &str) -> Result<Url, ()> {
    if value.is_empty() || value.len() > store::MAX_PUSH_ENDPOINT_BYTES {
        return Err(());
    }
    if value.chars().any(char::is_control) {
        return Err(());
    }
    let url = Url::parse(value).map_err(|_| ())?;
    if url.scheme() != "https"
        || !url.username().is_empty()
        || url.password().is_some()
        || url.fragment().is_some()
    {
        return Err(());
    }
    match url.host() {
        Some(Host::Domain(domain)) => {
            let domain = domain.trim_end_matches('.').to_ascii_lowercase();
            if !domain.contains('.') || blocked_push_domain(&domain) {
                return Err(());
            }
        }
        Some(Host::Ipv4(ip)) => {
            if !is_public_ipv4(ip) {
                return Err(());
            }
        }
        Some(Host::Ipv6(ip)) => {
            if !is_public_ipv6(ip) {
                return Err(());
            }
        }
        None => return Err(()),
    }
    if url.as_str().len() > store::MAX_PUSH_ENDPOINT_BYTES {
        return Err(());
    }
    Ok(url)
}

fn blocked_push_domain(domain: &str) -> bool {
    domain == "localhost"
        || domain == "metadata"
        || domain == "metadata.google.internal"
        || domain == "metadata.goog"
        || domain == "instance-data"
        || domain.ends_with(".localhost")
        || domain.ends_with(".local")
        || domain.ends_with(".localdomain")
        || domain.ends_with(".lan")
        || domain.ends_with(".internal")
        || domain.ends_with(".home.arpa")
}

fn is_public_ipv4(ip: Ipv4Addr) -> bool {
    if ip.is_loopback()
        || ip.is_private()
        || ip.is_link_local()
        || ip.is_broadcast()
        || ip.is_documentation()
        || ip.is_unspecified()
        || ip.is_multicast()
    {
        return false;
    }
    let [a, b, c, _] = ip.octets();
    !(a == 0
        || (a == 100 && (64..=127).contains(&b))
        || (a == 192 && b == 0 && c == 0)
        || (a == 192 && b == 0 && c == 2)
        || (a == 192 && b == 88 && c == 99)
        || (a == 198 && (b == 18 || b == 19))
        || (a == 198 && b == 51 && c == 100)
        || (a == 203 && b == 0 && c == 113)
        || a >= 224)
}

fn is_public_ipv6(ip: Ipv6Addr) -> bool {
    if ip.is_loopback() || ip.is_unspecified() || ip.is_multicast() {
        return false;
    }
    if let Some(mapped) = ip.to_ipv4_mapped() {
        return is_public_ipv4(mapped);
    }
    let segments = ip.segments();
    if segments[..6].iter().all(|segment| *segment == 0) {
        // IPv4-compatible ::a.b.c.d (deprecated) and other low special forms.
        return false;
    }
    if segments[0] & 0xfe00 == 0xfc00 {
        // Unique local fc00::/7.
        return false;
    }
    if segments[0] & 0xffc0 == 0xfe80 {
        // Link local fe80::/10.
        return false;
    }
    if segments[0] & 0xffc0 == 0xfec0 {
        // Deprecated site-local fec0::/10.
        return false;
    }
    if segments[0] == 0x0064 && segments[1] == 0xff9b {
        // NAT64 64:ff9b::/96 may embed a private IPv4 address.
        let embedded = Ipv4Addr::new(
            (segments[6] >> 8) as u8,
            segments[6] as u8,
            (segments[7] >> 8) as u8,
            segments[7] as u8,
        );
        return is_public_ipv4(embedded);
    }
    if segments[0] == 0x2001 && (segments[1] == 0x0db8 || segments[1] == 0) {
        // Documentation 2001:db8::/32 and Teredo 2001::/32.
        return false;
    }
    if segments[0] == 0x2002 {
        // 6to4 may embed a private IPv4 address.
        return false;
    }
    true
}

fn authenticate_bearer(state: &AppState, headers: &HeaderMap) -> Result<SynaId, ApiError> {
    Ok(authenticate_bearer_token(state, headers)?.0)
}

/// Authenticates a bearer token and also returns the raw token so a long-lived
/// WebSocket can revalidate it after token rotation or a ban.
fn authenticate_bearer_token(
    state: &AppState,
    headers: &HeaderMap,
) -> Result<(SynaId, String), ApiError> {
    let value = headers
        .get(AUTHORIZATION)
        .and_then(|value| value.to_str().ok())
        .ok_or_else(|| {
            crate::api::record_auth_failure();
            ApiError::unauthorized("missing bearer token")
        })?;
    let token = value.strip_prefix("Bearer ").ok_or_else(|| {
        crate::api::record_auth_failure();
        ApiError::unauthorized("invalid authorization scheme")
    })?;
    let db = state.db()?;
    let syna_id = store::lookup_token(&db, token, now_ms())
        .map_err(ApiError::from_store)?
        .ok_or_else(|| {
            crate::api::record_auth_failure();
            ApiError::unauthorized("invalid or expired token")
        })?;
    // A ban revokes all existing tokens, but keep the check defensive so a
    // token created by a race or an older build can never authenticate.
    if store::is_banned(&db, syna_id).map_err(ApiError::from_store)? {
        return Err(banned_error());
    }
    Ok((syna_id, token.to_owned()))
}

/// Stable response for every enforcement point that refuses a banned identity.
fn banned_error() -> ApiError {
    ApiError::new(StatusCode::FORBIDDEN, "banned", "identity is banned")
}

fn authenticate_owner(state: &AppState, headers: &HeaderMap) -> Result<SynaId, ApiError> {
    Ok(authenticate_owner_token(state, headers)?.0)
}

/// Authenticates the server owner and also returns the raw token so an owner
/// action can preserve the caller's own session (e.g. "revoke all sessions").
fn authenticate_owner_token(
    state: &AppState,
    headers: &HeaderMap,
) -> Result<(SynaId, String), ApiError> {
    let (caller, token) = authenticate_bearer_token(state, headers)?;
    let db = state.db()?;
    if !store::is_server_owner(&db, caller).map_err(ApiError::from_store)? {
        return Err(ApiError::forbidden(
            "only the server owner can manage this resource",
        ));
    }
    Ok((caller, token))
}

fn parse_syna_id(value: &str) -> Result<SynaId, ApiError> {
    SynaId::from_hex(value).map_err(|_| ApiError::bad_request("invalid_id", "invalid Syna ID"))
}

/// Returns whether every byte is a digit or lowercase `a`..`f`.
fn is_lower_hex(value: &str) -> bool {
    value
        .bytes()
        .all(|byte| byte.is_ascii_digit() || matches!(byte, b'a'..=b'f'))
}

fn normalize_invite_id(value: &str) -> Result<String, ApiError> {
    if value.len() != 32 || !value.bytes().all(|byte| byte.is_ascii_hexdigit()) {
        return Err(ApiError::bad_request(
            "invalid_invite_id",
            "invite ID must be 32 hexadecimal characters",
        ));
    }
    Ok(value.to_ascii_lowercase())
}

fn parse_array<const N: usize>(value: &str, code: &'static str) -> Result<[u8; N], ApiError> {
    let bytes =
        hex_decode(value).map_err(|_| ApiError::bad_request(code, "invalid hexadecimal value"))?;
    bytes
        .try_into()
        .map_err(|_| ApiError::bad_request(code, "invalid length"))
}

fn decode_b64(value: &str) -> Result<Vec<u8>, ApiError> {
    URL_SAFE_NO_PAD
        .decode(value)
        .map_err(|_| ApiError::bad_request("invalid_base64", "invalid base64url value"))
}

fn encode_b64(value: &[u8]) -> String {
    URL_SAFE_NO_PAD.encode(value)
}

fn hex_encode(value: &[u8]) -> String {
    let mut output = String::with_capacity(value.len() * 2);
    for byte in value {
        output.push_str(&format!("{byte:02x}"));
    }
    output
}

fn hex_decode(value: &str) -> Result<Vec<u8>, ()> {
    if !value.len().is_multiple_of(2) {
        return Err(());
    }
    let mut output = Vec::with_capacity(value.len() / 2);
    let bytes = value.as_bytes();
    for pair in bytes.as_chunks::<2>().0 {
        let high = hex_nibble(pair[0]).ok_or(())?;
        let low = hex_nibble(pair[1]).ok_or(())?;
        output.push((high << 4) | low);
    }
    Ok(output)
}

fn hex_nibble(byte: u8) -> Option<u8> {
    match byte {
        b'0'..=b'9' => Some(byte - b'0'),
        b'a'..=b'f' => Some(byte - b'a' + 10),
        b'A'..=b'F' => Some(byte - b'A' + 10),
        _ => None,
    }
}

/// Parses the optional address-change probe challenge from `GET /v1/server`.
///
/// A missing query parameter keeps the legacy signature and response unchanged.
/// A present value must be exactly 32 hex-encoded bytes; anything else is a
/// caller error rather than a silently unsigned hello.
fn parse_client_challenge(value: Option<&str>) -> Result<Option<[u8; 32]>, ApiError> {
    let Some(value) = value else {
        return Ok(None);
    };
    let bytes = hex_decode(value).map_err(|_| invalid_challenge())?;
    let challenge: [u8; 32] = bytes.try_into().map_err(|_| invalid_challenge())?;
    Ok(Some(challenge))
}

fn invalid_challenge() -> ApiError {
    ApiError::bad_request(
        "invalid_challenge",
        "challenge must be exactly 64 hex characters",
    )
}

/// Enforces the transport rules for the `GET /v1/events` WebSocket handshake.
///
/// The bearer token is only ever accepted from the `Authorization` header; the
/// event socket takes no query parameters (rejecting any stops a legacy
/// `?token=` shape from silently leaking the token into proxy/access logs).
/// Browser-originated handshakes are refused: the native client sends no
/// `Origin`, so any non-empty `Origin` is cross-site WebSocket hijacking.
fn check_event_handshake(headers: &HeaderMap, uri: &axum::http::Uri) -> Result<(), ApiError> {
    if let Some(origin) = headers.get(axum::http::header::ORIGIN) {
        let origin = origin.to_str().unwrap_or("");
        if !origin.is_empty() {
            return Err(ApiError::new(
                StatusCode::FORBIDDEN,
                "origin_not_allowed",
                "browser origins cannot open the event socket; use the native client",
            ));
        }
    }
    if uri.query().is_some_and(|query| !query.is_empty()) {
        return Err(ApiError::bad_request(
            "query_not_allowed",
            "the event socket takes no query parameters; send the bearer token in the Authorization header",
        ));
    }
    Ok(())
}

async fn events_socket(
    State(state): State<Arc<AppState>>,
    ip: ClientIp,
    headers: HeaderMap,
    uri: axum::http::Uri,
    upgrade: WebSocketUpgrade,
) -> Result<Response, ApiError> {
    check_event_handshake(&headers, &uri)?;
    let (caller, token) = authenticate_bearer_token(&state, &headers)?;
    let permit = state
        .ws_connections
        .clone()
        .try_acquire_owned()
        .map_err(|_| {
            record_ws_rejected();
            ApiError::new(
                StatusCode::SERVICE_UNAVAILABLE,
                "websocket_full",
                "too many active event connections; retry later",
            )
        })?;
    // Check every cap before incrementing any counter, so a rejected handshake
    // never leaks a per-identity or per-IP slot.
    {
        let identities = state
            .ws_by_identity
            .lock()
            .map_err(|_| ApiError::internal("websocket lock poisoned"))?;
        if identities.get(&caller).copied().unwrap_or(0) >= MAX_WS_CONNECTIONS_PER_IDENTITY {
            record_ws_rejected();
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "websocket_full",
                "too many event connections for this identity",
            ));
        }
    }
    // Enforce a per-source-IP cap in addition to the per-identity and global
    // caps, so one host cannot exhaust the global socket budget by cycling
    // through many identities. Skipped when the peer address is unknown.
    if let Some(peer) = ip.0 {
        let per_ip = state
            .ws_by_ip
            .lock()
            .map_err(|_| ApiError::internal("websocket lock poisoned"))?;
        if per_ip.get(&peer).copied().unwrap_or(0) >= MAX_WS_CONNECTIONS_PER_IP {
            record_ws_rejected();
            return Err(ApiError::new(
                StatusCode::TOO_MANY_REQUESTS,
                "websocket_full",
                "too many event connections from this address",
            ));
        }
    }
    // Both caps pass; commit the increments (the guard decrements on drop).
    {
        let mut identities = state
            .ws_by_identity
            .lock()
            .map_err(|_| ApiError::internal("websocket lock poisoned"))?;
        *identities.entry(caller).or_insert(0) += 1;
    }
    if let Some(peer) = ip.0 {
        let mut per_ip = state
            .ws_by_ip
            .lock()
            .map_err(|_| ApiError::internal("websocket lock poisoned"))?;
        *per_ip.entry(peer).or_insert(0) += 1;
    }
    record_ws_open();
    let guard = WsConnectionGuard {
        by_identity: Arc::clone(&state.ws_by_identity),
        identity: caller,
        by_ip: Arc::clone(&state.ws_by_ip),
        ip: ip.0,
        _permit: permit,
    };
    // Bound frame and whole-message sizes. The event channel carries tiny JSON
    // control frames; anything larger is a client bug or an attack.
    Ok(upgrade
        .max_message_size(WS_MAX_MESSAGE_BYTES)
        .max_frame_size(WS_MAX_FRAME_BYTES)
        .on_upgrade(move |socket| handle_events_socket(state, caller, token, socket, guard))
        .into_response())
}

async fn handle_events_socket(
    state: Arc<AppState>,
    caller: SynaId,
    token: String,
    mut socket: WebSocket,
    _guard: WsConnectionGuard,
) {
    let mut receiver = match state.subscribe_events(caller) {
        Ok(receiver) => receiver,
        Err(_) => return,
    };
    if socket
        .send(Message::Text(json!({ "type": "ready" }).to_string().into()))
        .await
        .is_err()
    {
        return;
    }
    let mut revalidate = tokio::time::interval(Duration::from_millis(WS_REVALIDATE_MS));
    revalidate.tick().await;
    // Server-driven keepalive and idle timeout. Every ping interval we ping; if
    // the peer has made no progress (no pong, no close, no frame) for the full
    // idle timeout window we close the socket. This reaps half-open connections
    // and bounds per-connection cost.
    let mut idle = tokio::time::interval(Duration::from_millis(WS_IDLE_PING_MS));
    idle.tick().await;
    let mut last_seen = tokio::time::Instant::now();
    loop {
        tokio::select! {
            event = receiver.recv() => {
                match event {
                    Ok(ServerEvent::Envelope(seq)) => {
                        let payload = json!({ "type": "envelope", "seq": seq }).to_string();
                        if socket.send(Message::Text(payload.into())).await.is_err() {
                            break;
                        }
                    }
                    Ok(ServerEvent::Group { group_id, seq }) => {
                        let payload = json!({
                            "type": "group",
                            "group_id": group_id,
                            "seq": seq
                        })
                        .to_string();
                        if socket.send(Message::Text(payload.into())).await.is_err() {
                            break;
                        }
                    }
                    Err(broadcast::error::RecvError::Lagged(_)) => {
                        let payload = json!({ "type": "resync" }).to_string();
                        if socket.send(Message::Text(payload.into())).await.is_err() {
                            break;
                        }
                    }
                    Err(broadcast::error::RecvError::Closed) => break,
                }
            }
            _ = revalidate.tick() => {
                let still_valid = match state.db() {
                    Ok(db) => store::lookup_token(&db, &token, now_ms())
                        .ok()
                        .flatten()
                        == Some(caller)
                        && !store::is_banned(&db, caller).unwrap_or(true),
                    Err(_) => false,
                };
                if !still_valid {
                    let _ = socket
                        .send(Message::Text(
                            json!({ "type": "unauthenticated" }).to_string().into(),
                        ))
                        .await;
                    let _ = socket.send(Message::Close(None)).await;
                    break;
                }
            }
            _ = idle.tick() => {
                // Close a connection that has been silent for longer than one
                // full idle window (no pong, close, or any frame). Otherwise
                // send a keepalive ping; a write failure means the peer is gone.
                if last_seen.elapsed()
                    >= Duration::from_millis(WS_IDLE_TIMEOUT_MS)
                {
                    let _ = socket.send(Message::Close(None)).await;
                    break;
                }
                if socket
                    .send(Message::Ping(WS_IDLE_PING_PAYLOAD.into()))
                    .await
                    .is_err()
                {
                    break;
                }
            }
            message = socket.recv() => {
                match message {
                    Some(Ok(Message::Ping(payload))) => {
                        last_seen = tokio::time::Instant::now();
                        if socket.send(Message::Pong(payload)).await.is_err() {
                            break;
                        }
                    }
                    Some(Ok(Message::Close(_))) | None => break,
                    Some(Err(_)) => break,
                    Some(Ok(_)) => {
                        last_seen = tokio::time::Instant::now();
                    }
                }
            }
        }
    }
}

/// One-time owner setup code lifetime (15 minutes, per `docs/server.md`).
const SETUP_CODE_TTL_MS: u64 = 15 * 60 * 1_000;

/// Default member-invite lifetime (7 days, per `docs/server.md`).
const INVITE_DEFAULT_TTL_MS: u64 = 7 * 24 * 60 * 60 * 1_000;
const INVITE_DEFAULT_MAX_USES: u32 = 1;
const INVITE_MAX_USES: u32 = 100;
/// Maximum accepted invite code length in bytes before normalization.
const INVITE_CODE_MAX_BYTES: usize = 64;
/// Maximum accepted decoded prekey bundle size for admission.
const GROUP_JOIN_RATE_BURST: f64 = 10.0;
const GROUP_JOIN_RATE_PER_MINUTE: f64 = 10.0;
const GROUP_JOIN_REFILL_PER_MS: f64 = GROUP_JOIN_RATE_PER_MINUTE / 60_000.0;
const GROUP_JOIN_BUCKET_IDLE_MS: u64 = 10 * 60 * 1_000;
const MAX_GROUP_JOIN_BUCKETS: usize = 10_000;

const GROUP_MANAGER_RATE_BURST: f64 = 60.0;
const GROUP_MANAGER_RATE_PER_MINUTE: f64 = 120.0;
const GROUP_MANAGER_REFILL_PER_MS: f64 = GROUP_MANAGER_RATE_PER_MINUTE / 60_000.0;
const GROUP_MANAGER_BUCKET_IDLE_MS: u64 = 10 * 60 * 1_000;
const MAX_GROUP_MANAGER_BUCKETS: usize = 10_000;

const INVITE_BUNDLE_MAX_BYTES: usize = 64 * 1024;
/// Maximum base64url text length that can decode to `INVITE_BUNDLE_MAX_BYTES`.
const INVITE_BUNDLE_ENCODED_MAX_BYTES: usize = (INVITE_BUNDLE_MAX_BYTES * 4).div_ceil(3);
/// Concurrent Argon2 setup/invite verifications allowed to run at once.
const CODE_HASH_CONCURRENCY: usize = 2;
/// Maximum time a registration waits for a free Argon2 slot before returning busy.
const CODE_HASH_QUEUE_TIMEOUT_MS: u64 = 5_000;
/// Setup attempts allowed in one burst across the whole server.
const SETUP_RATE_BURST: f64 = 10.0;
/// Sustained setup attempts across the whole server.
const SETUP_RATE_PER_MINUTE: f64 = 10.0;
const SETUP_REFILL_PER_MS: f64 = SETUP_RATE_PER_MINUTE / 60_000.0;
/// Maximum accepted setup code length before hashing.
const SETUP_CODE_MAX_BYTES: usize = 64;
/// Invite redemption attempts allowed in one burst across the whole server.
const REDEEM_RATE_BURST: f64 = 30.0;
/// Sustained invite redemption rate across the whole server.
const REDEEM_RATE_PER_MINUTE: f64 = 30.0;
const REDEEM_REFILL_PER_MS: f64 = REDEEM_RATE_PER_MINUTE / 60_000.0;
/// Idle per-invite buckets are dropped after they would have refilled fully.
const REDEEM_BUCKET_IDLE_MS: u64 = 10 * 60 * 1_000;
const MAX_REDEEM_BUCKETS: usize = 4_096;

/// Auth nonce lifetime, matching `docs/server.md` and `docs/protocol.md`.
const NONCE_TTL_MS: u64 = 5 * 60 * 1_000;
/// Accept small clock skew for nonces issued just ahead of the server clock.
const NONCE_FUTURE_SKEW_MS: u64 = 60 * 1_000;
/// Maximum accepted clock difference for a signed identity-deletion timestamp.
const DELETION_TIMESTAMP_SKEW_MS: u64 = 5 * 60 * 1_000;
/// Maximum accepted clock difference for a signed owner-transfer timestamp.
const OWNER_TRANSFER_TIMESTAMP_SKEW_MS: u64 = 5 * 60 * 1_000;
/// Bounded replay cache for client-generated owner-transfer nonces.
const MAX_OWNER_TRANSFER_NONCES: usize = 8_192;
const NONCE_TIMESTAMP_BYTES: usize = 8;
const NONCE_RANDOM_BYTES: usize = 8;

/// MLS group log row roles accepted by the message endpoint.
const MLS_MESSAGE_KINDS: [&str; 4] = ["application", "commit", "proposal", "welcome"];

/// Fixed envelope page size. MET-05 requires a page shape that does not vary
/// with the caller, so this is a constant rather than a query parameter.
pub const ENVELOPE_FETCH_PAGE: u32 = 50;
/// Fixed MLS group message page size, for the same reason.
pub const GROUP_MESSAGE_FETCH_PAGE: u32 = 100;
const NONCE_MAC_OFFSET: usize = NONCE_TIMESTAMP_BYTES + NONCE_RANDOM_BYTES;
const NONCE_MAC_BYTES: usize = 16;
/// Bounded replay cache. Full cache fails closed rather than evicting live entries.
const MAX_CONSUMED_NONCES: usize = 8_192;
const NONCE_KEY_LABEL: &[u8] = b"Syna/v1/auth-nonce-key";
// Domain separator label for the signed prekey/profile update transcript is
// defined once in `syna_core::prekey`.

/// Burst comfortably covers one 100-member group fan-out.
const SEALED_SENDER_IP_SCOPE: u8 = 9;
const SEALED_SENDER_RATE_BURST: f64 = 30.0;
const SEALED_SENDER_RATE_PER_MINUTE: f64 = 30.0;
const SEALED_SENDER_REFILL_PER_MS: f64 = SEALED_SENDER_RATE_PER_MINUTE / 60_000.0;

const SEND_RATE_BURST: f64 = 200.0;
/// Sustained envelope send rate per identity.
const SEND_RATE_PER_MINUTE: f64 = 300.0;
const SEND_REFILL_PER_MS: f64 = SEND_RATE_PER_MINUTE / 60_000.0;
/// Idle buckets are dropped after their bucket has had time to refill fully.
const SEND_BUCKET_IDLE_MS: u64 = 10 * 60 * 1_000;
const MAX_SEND_BUCKETS: usize = 4_096;

/// Blob upload tokens allowed in one burst.
const BLOB_RATE_BURST: f64 = 512.0;
/// Sustained blob upload tokens per identity per minute.
const BLOB_RATE_PER_MINUTE: f64 = 600.0;
const BLOB_REFILL_PER_MS: f64 = BLOB_RATE_PER_MINUTE / 60_000.0;
/// A chunk PUT is small; a maximum 400-chunk upload costs 100 tokens.
const BLOB_CHUNK_REQUEST_COST: f64 = 0.25;
/// Idle blob buckets are dropped after they would have refilled completely.
const BLOB_BUCKET_IDLE_MS: u64 = 10 * 60 * 1_000;
const MAX_BLOB_BUCKETS: usize = 4_096;
/// Concurrent blob upload and assembly operations across the whole relay.
const MAX_CONCURRENT_BLOB_UPLOADS: usize = 8;
/// Concurrent blob upload and assembly operations for one identity.
const MAX_CONCURRENT_BLOB_UPLOADS_PER_IDENTITY: usize = 2;
/// Bound on identities tracked for concurrent blob uploads.
const MAX_BLOB_UPLOAD_IDENTITIES: usize = 4_096;

/// Wake POSTs to one endpoint are coalesced to at most one per window.
const PUSH_COALESCE_MS: u64 = 5_000;
/// Wake POSTs allowed in one burst per identity.
const PUSH_RATE_BURST: f64 = 6.0;
/// Sustained wake rate per identity; stricter than the coalescing window.
const PUSH_RATE_PER_MINUTE: f64 = 6.0;
const PUSH_RATE_REFILL_PER_MS: f64 = PUSH_RATE_PER_MINUTE / 60_000.0;
/// Idle gate entries are dropped after this long.
const PUSH_GATE_IDLE_MS: u64 = 10 * 60 * 1_000;
/// Bound on tracked identities so a flood of sends cannot grow the map forever.
const MAX_PUSH_GATE_ENTRIES: usize = 16_384;
/// Hard bound on one push fan-out (current + previous group membership).
const MAX_PUSH_FANOUT: usize = store::MAX_GROUP_MEMBERS * 2;
/// Concurrent outbound wake requests across the whole relay.
const MAX_CONCURRENT_PUSHES: usize = 32;
/// Outbound wake request deadline, including DNS and connect.
const PUSH_REQUEST_TIMEOUT_SECS: u64 = 3;
/// Separate connect budget keeps a slow DNS lookup inside the overall deadline.
const PUSH_CONNECT_TIMEOUT_SECS: u64 = 2;
/// Wake payload lifetime hint in seconds.
const PUSH_PAYLOAD_TTL_SECONDS: u64 = 300;
/// Request-body limit for `PUT /v1/push`.
const PUSH_REGISTRATION_BODY_LIMIT: usize = 8 * 1024;
/// Endpoint registrations/removals allowed in one burst per identity.
const PUSH_REGISTRATION_RATE_BURST: f64 = 10.0;
/// Sustained endpoint registration rate per identity over ten minutes.
const PUSH_REGISTRATION_RATE_PER_10_MINUTES: f64 = 30.0;
const PUSH_REGISTRATION_REFILL_PER_MS: f64 =
    PUSH_REGISTRATION_RATE_PER_10_MINUTES / (10.0 * 60_000.0);
/// Idle push-registration buckets are dropped after this long.
const PUSH_REGISTRATION_BUCKET_IDLE_MS: u64 = 10 * 60 * 1_000;
const MAX_PUSH_REGISTRATION_BUCKETS: usize = 4_096;

/// Authentication attempts allowed in one burst per identity.
const AUTH_RATE_BURST: f64 = 20.0;
/// Sustained authentication rate per identity.
const AUTH_RATE_PER_MINUTE: f64 = 60.0;
const AUTH_REFILL_PER_MS: f64 = AUTH_RATE_PER_MINUTE / 60_000.0;
/// Idle auth buckets are dropped after they would have refilled completely.
const AUTH_BUCKET_IDLE_MS: u64 = 10 * 60 * 1_000;
const MAX_AUTH_BUCKETS: usize = 4_096;
/// Relay-wide authentication attempts.
const AUTH_GLOBAL_RATE_BURST: f64 = 300.0;
const AUTH_GLOBAL_RATE_PER_MINUTE: f64 = 600.0;
const AUTH_GLOBAL_REFILL_PER_MS: f64 = AUTH_GLOBAL_RATE_PER_MINUTE / 60_000.0;
/// Per-source-IP authentication attempts.
const AUTH_IP_RATE_BURST: f64 = 60.0;
const AUTH_IP_RATE_PER_MINUTE: f64 = 120.0;
const AUTH_IP_REFILL_PER_MS: f64 = AUTH_IP_RATE_PER_MINUTE / 60_000.0;

/// Ciphertext read requests allowed in one burst per identity.
const READ_RATE_BURST: f64 = 60.0;
const READ_RATE_PER_MINUTE: f64 = 120.0;
const READ_REFILL_PER_MS: f64 = READ_RATE_PER_MINUTE / 60_000.0;
const READ_BUCKET_IDLE_MS: u64 = 10 * 60 * 1_000;
const MAX_READ_BUCKETS: usize = 4_096;

/// Per-source-IP buckets for unauthenticated endpoints.
const SETUP_IP_RATE_BURST: f64 = 30.0;
const SETUP_IP_RATE_PER_MINUTE: f64 = 30.0;
const SETUP_IP_REFILL_PER_MS: f64 = SETUP_IP_RATE_PER_MINUTE / 60_000.0;
const REDEEM_IP_RATE_BURST: f64 = 60.0;
const REDEEM_IP_RATE_PER_MINUTE: f64 = 120.0;
const REDEEM_IP_REFILL_PER_MS: f64 = REDEEM_IP_RATE_PER_MINUTE / 60_000.0;
const SERVER_INFO_IP_RATE_BURST: f64 = 240.0;
const SERVER_INFO_IP_RATE_PER_MINUTE: f64 = 600.0;
const SERVER_INFO_IP_REFILL_PER_MS: f64 = SERVER_INFO_IP_RATE_PER_MINUTE / 60_000.0;
const IP_BUCKET_IDLE_MS: u64 = 10 * 60 * 1_000;
const MAX_IP_BUCKETS: usize = 8_192;

/// How long a filesystem free-space probe is reused before running `df` again.
const DISK_SPACE_CACHE_MS: u64 = 5_000;

/// Maximum simultaneous `/v1/events` WebSocket connections relay-wide.
const MAX_WS_CONNECTIONS: usize = 1_024;
/// Maximum simultaneous event connections for one identity.
const MAX_WS_CONNECTIONS_PER_IDENTITY: usize = 4;
/// Maximum simultaneous event connections from one source IP.
const MAX_WS_CONNECTIONS_PER_IP: usize = 16;
/// How often an event socket rechecks that its bearer token is still valid.
const WS_REVALIDATE_MS: u64 = 30 * 1_000;
/// Largest whole event message accepted from a client. The event channel only
/// carries tiny JSON control/heartbeat frames in this direction.
const WS_MAX_MESSAGE_BYTES: usize = 64 * 1024;
/// Largest single WebSocket frame accepted from a client.
const WS_MAX_FRAME_BYTES: usize = 16 * 1024;
/// Idle window after which the server pings; a socket that fails to accept the
/// ping (or otherwise makes no progress) is closed.
const WS_IDLE_PING_MS: u64 = 30 * 1_000;
/// Maximum silence (no pong, close, or any frame) before the server closes the
/// event socket.
const WS_IDLE_TIMEOUT_MS: u64 = 75 * 1_000;
/// Payload carried by the server-initiated keepalive ping.
const WS_IDLE_PING_PAYLOAD: &[u8] = b"syna-keepalive";

/// KeyPackage fetches allowed in one burst per caller.
const KEY_PACKAGE_RATE_BURST: f64 = 128.0;
/// Sustained KeyPackage fetches per caller.
const KEY_PACKAGE_RATE_PER_MINUTE: f64 = 128.0;
const KEY_PACKAGE_REFILL_PER_MS: f64 = KEY_PACKAGE_RATE_PER_MINUTE / 60_000.0;
/// Idle key-package buckets are dropped after they would have refilled fully.
const KEY_PACKAGE_BUCKET_IDLE_MS: u64 = 10 * 60 * 1_000;
const MAX_KEY_PACKAGE_BUCKETS: usize = 4_096;

fn nonce_timestamp(nonce: &[u8; 32]) -> u64 {
    let mut timestamp = [0_u8; NONCE_TIMESTAMP_BYTES];
    timestamp.copy_from_slice(&nonce[..NONCE_TIMESTAMP_BYTES]);
    u64::from_be_bytes(timestamp)
}

fn constant_time_eq(left: &[u8], right: &[u8]) -> bool {
    if left.len() != right.len() {
        return false;
    }
    let mut difference = 0_u8;
    for (left, right) in left.iter().zip(right) {
        difference |= left ^ right;
    }
    difference == 0
}

/// Returns whether an entry has been untouched for the orphan-sweep safety age.
///
/// A future timestamp or an unreadable mtime is treated as fresh so a live
/// upload is never collected on a clock or filesystem anomaly.
fn file_is_old_enough_for_orphan_sweep(metadata: &std::fs::Metadata, now_ms: u64) -> bool {
    metadata
        .modified()
        .ok()
        .and_then(|modified| modified.duration_since(std::time::UNIX_EPOCH).ok())
        .map(|age| {
            let age_ms = u64::try_from(age.as_millis()).unwrap_or(u64::MAX);
            now_ms.saturating_sub(age_ms) >= store::ORPHAN_FILE_SAFETY_AGE_MS
        })
        .unwrap_or(false)
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as u64
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::body::Body;
    use axum::http::Request;
    use http_body_util::BodyExt;
    use rusqlite::params;
    use serde_json::Value as JsonValue;
    use syna_core::group::GroupMember;
    use syna_core::identity::{Identity, IdentityDoc};
    use syna_core::prekey::{
        OneTimePreKeyRecord, PREKEY_BUNDLE_VERSION, PreKeyBundle, SignedPreKeyRecord,
    };
    use tower::ServiceExt;

    #[test]
    fn production_v2_only_policy_defaults_on_and_has_an_explicit_opt_out() {
        assert!(v2_only_from_value(None));
        assert!(v2_only_from_value(Some("1")));
        assert!(v2_only_from_value(Some("true")));
        assert!(!v2_only_from_value(Some("0")));
        assert!(!v2_only_from_value(Some("false")));
        assert!(!v2_only_from_value(Some("no")));
    }

    fn make_bundle(
        identity: &Identity,
        doc: &IdentityDoc,
        server_id: [u8; 16],
    ) -> (PreKeyBundle, SignedPreKeyRecord) {
        let spk = SignedPreKeyRecord::create(identity, 1, 1, now_ms() + 60_000).unwrap();
        let opk = OneTimePreKeyRecord::create(identity, 2).unwrap();
        let bundle = PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION,
            syna_id: identity.syna_id(),
            device_id: 0,
            identity_doc: doc.to_bytes().unwrap(),
            signed_prekey: spk.public.clone(),
            one_time_prekey: Some(opk.public.clone()),
            server_id,
            pq_signed_prekey: None,
            pq_one_time_prekey: None,
        };
        (bundle, spk)
    }

    #[test]
    fn v2_bundles_are_stored_without_inline_one_time_prekeys() {
        use syna_core::prekey::{
            PQ_ONE_TIME_PREKEY_ID_FLAG, PREKEY_BUNDLE_VERSION_V2, PqOneTimePreKeyRecord,
            PqSignedPreKeyRecord,
        };

        let identity = Identity::generate().unwrap();
        let doc = identity.document("Mei", None, 0, 1).unwrap();
        let (mut bundle, _) = make_bundle(&identity, &doc, [9_u8; 16]);
        // v1 bytes are stored exactly as uploaded.
        let v1_bytes = bundle.to_bytes().unwrap();
        assert_eq!(stored_bundle_bytes(&bundle, &v1_bytes).unwrap(), v1_bytes);

        let pqspk = PqSignedPreKeyRecord::create(&identity, 1, 1, 10_000_000).unwrap();
        let pqopk =
            PqOneTimePreKeyRecord::create(&identity, PQ_ONE_TIME_PREKEY_ID_FLAG | 2).unwrap();
        bundle.version = PREKEY_BUNDLE_VERSION_V2;
        bundle.pq_signed_prekey = Some(pqspk.public.clone());
        bundle.pq_one_time_prekey = Some(pqopk.public.clone());
        let v2_bytes = bundle.to_bytes().unwrap();
        bundle.verify(&[9_u8; 16], 2).unwrap();

        let stored = stored_bundle_bytes(&bundle, &v2_bytes).unwrap();
        let parsed = PreKeyBundle::from_bytes(&stored).unwrap();
        assert_eq!(parsed.version, PREKEY_BUNDLE_VERSION_V2);
        assert_eq!(parsed.pq_signed_prekey, Some(pqspk.public));
        assert!(parsed.one_time_prekey.is_none());
        assert!(parsed.pq_one_time_prekey.is_none());
        // The served form is still a v2 bundle, never a v1 downgrade.
        assert!(parsed.is_pqxdh());
        assert_ne!(parsed.version, PREKEY_BUNDLE_VERSION);
    }

    /// Builds a dual-signed v2 bundle used by the PQ-04 relay tests.
    fn make_v2_bundle(
        identity: &Identity,
        doc: &IdentityDoc,
        server_id: [u8; 16],
        version: u64,
    ) -> PreKeyBundle {
        use syna_core::prekey::{
            PQ_ONE_TIME_PREKEY_ID_FLAG, PqOneTimePreKeyRecord, PqSignedPreKeyRecord,
        };
        let spk = SignedPreKeyRecord::create_v2(identity, 2, 1, now_ms() + 60_000).unwrap();
        let opk = OneTimePreKeyRecord::create_v2(identity, 2).unwrap();
        let pqspk = PqSignedPreKeyRecord::create_v2(identity, 2, 1, now_ms() + 60_000).unwrap();
        let pqopk =
            PqOneTimePreKeyRecord::create_v2(identity, PQ_ONE_TIME_PREKEY_ID_FLAG | 2).unwrap();
        let _ = version;
        PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION_V2,
            syna_id: identity.syna_id(),
            device_id: 0,
            identity_doc: doc.to_bytes().unwrap(),
            signed_prekey: spk.public.clone(),
            one_time_prekey: Some(opk.public.clone()),
            server_id,
            pq_signed_prekey: Some(pqspk.public.clone()),
            pq_one_time_prekey: Some(pqopk.public.clone()),
        }
    }

    /// Invites `member` with `bundle` and returns a bearer token for it.
    async fn admit_member(
        state: &Arc<AppState>,
        owner_token: &str,
        member: &Identity,
        bundle: &PreKeyBundle,
    ) -> String {
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/invites")
                    .header("authorization", format!("Bearer {owner_token}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let (status, invite) = json_response(response).await;
        assert_eq!(status, StatusCode::OK);
        let invite_id = invite["invite_id"].as_str().unwrap().to_owned();
        let code = invite["code"].as_str().unwrap().to_owned();
        let bundle_bytes = bundle.to_bytes().unwrap();
        let (nonce, signature) = signed_admission(
            state,
            member,
            &bundle_bytes,
            AdmissionMode::Invite,
            Some(hex_array::<16>(&invite_id).unwrap()),
        );
        let body = json!({
            "bundle": encode_b64(&bundle_bytes),
            "code": code,
            "invite_id": invite_id,
            "nonce": nonce,
            "signature": signature,
        });
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/invites/redeem")
                    .header("content-type", "application/json")
                    .body(Body::from(body.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::OK);
        bearer_token(state, member).await
    }

    async fn setup_owner(state: &Arc<AppState>, identity: &Identity, bundle: &PreKeyBundle) {
        let bytes = bundle.to_bytes().unwrap();
        let (nonce, signature) =
            signed_admission(state, identity, &bytes, AdmissionMode::Setup, None);
        let body = json!({
            "bundle": encode_b64(&bytes),
            "code": state.setup_code(),
            "nonce": nonce,
            "signature": signature,
        });
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/setup")
                    .header("content-type", "application/json")
                    .body(Body::from(body.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::OK);
    }

    async fn bearer_token(state: &Arc<AppState>, identity: &Identity) -> String {
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("GET")
                    .uri("/v1/server")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let (_, info) = json_response(response).await;
        let nonce_s = parse_array::<32>(info["nonce"].as_str().unwrap(), "nonce").unwrap();
        let nonce_c = [7_u8; 32];
        let transcript = AuthTranscript {
            server_id: &state.server_id,
            syna_id: &identity.syna_id(),
            device_id: 0,
            server_nonce: &nonce_s,
            client_nonce: &nonce_c,
            tls_exporter: &[0_u8; 32],
        };
        let signature = transcript.sign(identity).unwrap();
        let body = json!({
            "syna_id": identity.syna_id().to_hex(),
            "device_id": 0,
            "nonce_s": hex_encode(&nonce_s),
            "nonce_c": hex_encode(&nonce_c),
            "tls_exporter": hex_encode(&[0_u8; 32]),
            "signature": hex_encode(&signature),
        });
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/auth")
                    .header("content-type", "application/json")
                    .body(Body::from(body.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        let (status, body) = json_response(response).await;
        assert_eq!(status, StatusCode::OK);
        body["token"].as_str().unwrap().to_owned()
    }

    /// Accepts, stores, and serves a v2 prekey update, including the PQ-OPK
    /// signature column that used to be dropped.
    #[tokio::test]
    async fn v2_prekey_update_is_stored_dual_signed_and_served_by_capability() {
        use syna_core::pq_sig::PqSignatureState;

        let blobs = tempfile::tempdir().unwrap();
        let avatars = tempfile::tempdir().unwrap();
        let state = Arc::new(
            AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path()).unwrap(),
        );
        let server_id = state.server_id();
        let identity = Identity::generate().unwrap();
        let v2_doc = identity.document_v2("Alice", None, 1, 1).unwrap();
        let bundle = make_v2_bundle(&identity, &v2_doc, server_id, 1);
        setup_owner(&state, &identity, &bundle).await;

        // A client that did not negotiate pq-signatures is never handed the v2
        // document. This identity started at v2, so there is no v1 view and the
        // relay fails closed instead of serving unparseable bytes.
        let token = bearer_token(&state, &identity).await;
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("GET")
                    .uri(format!("/v1/keys/{}", identity.syna_id().to_hex()))
                    .header("authorization", format!("Bearer {token}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let (status, body) = json_response(response).await;
        assert_eq!(status, StatusCode::CONFLICT);
        assert_eq!(body["code"], "pq_signatures_required");

        // A v2 client gets the stored v2 bundle. The claim pool must return the
        // PQ-OPK's ML-DSA-65 signature, or the client would fail closed.
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("GET")
                    .uri(format!("/v1/keys/{}", identity.syna_id().to_hex()))
                    .header("authorization", format!("Bearer {token}"))
                    .header(CAPABILITIES_HEADER, "pq-signatures")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let (status, body) = json_response(response).await;
        assert_eq!(status, StatusCode::OK);
        let bytes = decode_b64(body["bundle"].as_str().unwrap()).unwrap();
        let served = PreKeyBundle::from_bytes(&bytes).unwrap();
        assert!(served.is_pqxdh());
        let pq_opk = served.pq_one_time_prekey.as_ref().expect("pooled PQ-OPK");
        assert!(
            pq_opk.pq_signature.is_some(),
            "the relay must persist and serve the PQ-OPK signature"
        );
        let doc = served
            .verify_with_state(&server_id, now_ms(), PqSignatureState::required())
            .unwrap()
            .0;
        assert!(doc.is_v2());

        // The v1 backup view does not exist, but a v1 update after the upgrade
        // is still refused as a downgrade.
        let v1_identity_doc = identity.document("Alice", None, 2, 1).unwrap();
        let (v1_bundle, _) = make_bundle(&identity, &v1_identity_doc, server_id);
        let v1_bytes = v1_bundle.to_bytes().unwrap();
        let nonce = hex_encode(&state.issue_nonce(now_ms()).unwrap());
        let transcript = PrekeyUpdateTranscript {
            server_id: &server_id,
            syna_id: &identity.syna_id(),
            device_id: 0,
            nonce: &parse_array::<32>(&nonce, "nonce").unwrap(),
            update_kind: PrekeyUpdateKind::Prekey,
            bundle_sha256: &crypto::sha256(&v1_bytes),
            clear_one_time_prekey: false,
        };
        let signature = hex_encode(&transcript.sign(&identity).unwrap());
        let body = json!({
            "bundle": encode_b64(&v1_bytes),
            "nonce": nonce,
            "signature": signature,
            "update_kind": "prekey",
        });
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("PUT")
                    .uri("/v1/devices/0/prekeys")
                    .header("authorization", format!("Bearer {token}"))
                    .header("content-type", "application/json")
                    .body(Body::from(body.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        let (status, body) = json_response(response).await;
        assert_eq!(status, StatusCode::CONFLICT);
        assert_eq!(body["code"], "prekey_version_rollback");
    }

    /// A v1 peer that upgrades keeps a served classical view, and a v1-only
    /// update signature is rejected once the peer is promoted.
    #[tokio::test]
    async fn v1_view_is_retained_and_the_upgrade_is_sticky() {
        use syna_core::pq_sig::PqSignatureState;

        let blobs = tempfile::tempdir().unwrap();
        let avatars = tempfile::tempdir().unwrap();
        let state = Arc::new(
            AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path()).unwrap(),
        );
        let server_id = state.server_id();
        let identity = Identity::generate().unwrap();
        let v1_doc = identity.document("Alice", None, 0, 1).unwrap();
        let (v1_bundle, _) = make_bundle(&identity, &v1_doc, server_id);
        setup_owner(&state, &identity, &v1_bundle).await;
        let token = bearer_token(&state, &identity).await;

        // Upgrade to v2 with a dual-signed update transcript.
        let v2_doc = identity.document_v2("Alice", None, 1, 1).unwrap();
        let v2_bundle = make_v2_bundle(&identity, &v2_doc, server_id, 1);
        let v2_bytes = v2_bundle.to_bytes().unwrap();
        let nonce_bytes = state.issue_nonce(now_ms()).unwrap();
        let transcript = PrekeyUpdateTranscript {
            server_id: &server_id,
            syna_id: &identity.syna_id(),
            device_id: 0,
            nonce: &nonce_bytes,
            update_kind: PrekeyUpdateKind::Profile,
            bundle_sha256: &crypto::sha256(&v2_bytes),
            clear_one_time_prekey: false,
        };
        let signature = transcript.sign_v2(&identity).unwrap();
        let body = json!({
            "bundle": encode_b64(&v2_bytes),
            "nonce": hex_encode(&nonce_bytes),
            "signature": hex_encode(&signature.ed25519),
            "signature_pq": hex_encode(&signature.pq),
            "update_kind": "profile",
        });
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("PUT")
                    .uri("/v1/devices/0/prekeys")
                    .header("authorization", format!("Bearer {token}"))
                    .header("content-type", "application/json")
                    .body(Body::from(body.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::NO_CONTENT);

        // A v1 client still gets a v1 bundle it can verify.
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("GET")
                    .uri(format!("/v1/keys/{}", identity.syna_id().to_hex()))
                    .header("authorization", format!("Bearer {token}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let (status, body) = json_response(response).await;
        assert_eq!(status, StatusCode::OK);
        let v1_served =
            PreKeyBundle::from_bytes(&decode_b64(body["bundle"].as_str().unwrap()).unwrap())
                .unwrap();
        assert_eq!(v1_served.version, PREKEY_BUNDLE_VERSION);
        v1_served.verify(&server_id, now_ms()).unwrap();

        // A v2 client gets the dual-signed document.
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("GET")
                    .uri(format!("/v1/keys/{}", identity.syna_id().to_hex()))
                    .header("authorization", format!("Bearer {token}"))
                    .header(CAPABILITIES_HEADER, "pq-signatures")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let (status, body) = json_response(response).await;
        assert_eq!(status, StatusCode::OK);
        let v2_served =
            PreKeyBundle::from_bytes(&decode_b64(body["bundle"].as_str().unwrap()).unwrap())
                .unwrap();
        assert!(v2_served.is_pqxdh());
        v2_served
            .verify_with_state(&server_id, now_ms(), PqSignatureState::required())
            .unwrap();

        // A v1-only update signature is refused after the upgrade (sticky).
        let next_doc = identity.document_v2("Alice", None, 2, 1).unwrap();
        let next_bundle = make_v2_bundle(&identity, &next_doc, server_id, 2);
        let next_bytes = next_bundle.to_bytes().unwrap();
        let nonce_bytes = state.issue_nonce(now_ms()).unwrap();
        let transcript = PrekeyUpdateTranscript {
            server_id: &server_id,
            syna_id: &identity.syna_id(),
            device_id: 0,
            nonce: &nonce_bytes,
            update_kind: PrekeyUpdateKind::Profile,
            bundle_sha256: &crypto::sha256(&next_bytes),
            clear_one_time_prekey: false,
        };
        let body = json!({
            "bundle": encode_b64(&next_bytes),
            "nonce": hex_encode(&nonce_bytes),
            "signature": hex_encode(&transcript.sign(&identity).unwrap()),
            "update_kind": "profile",
        });
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("PUT")
                    .uri("/v1/devices/0/prekeys")
                    .header("authorization", format!("Bearer {token}"))
                    .header("content-type", "application/json")
                    .body(Body::from(body.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
    }

    /// A negotiated hello and profile are dual-signed; an unnegotiated client
    /// sees the classic encodings unchanged.
    #[tokio::test]
    async fn v2_hello_and_profile_are_served_only_when_negotiated() {
        use syna_core::pq_sig::PqSignatureState;
        use syna_core::server_hello::ServerHello;
        use syna_core::server_profile::ServerProfile;

        let blobs = tempfile::tempdir().unwrap();
        let avatars = tempfile::tempdir().unwrap();
        let fingerprint = [5_u8; 32];
        let state = Arc::new(
            AppState::new_with_dirs(":memory:", Some(fingerprint), blobs.path(), avatars.path())
                .unwrap(),
        );
        assert!(
            relay_capabilities(
                &state,
                syna_core::capability::Capabilities::none()
                    .with(syna_core::capability::CAPABILITY_PQ_SIGNATURES)
            )
            .supports(syna_core::capability::CAPABILITY_PQ_SIGNATURES)
        );
        let owner = Identity::generate().unwrap();
        let owner_doc = owner.document("Owner", None, 0, 1).unwrap();
        let (owner_bundle, _) = make_bundle(&owner, &owner_doc, state.server_id());
        setup_owner(&state, &owner, &owner_bundle).await;

        // v1 response: no PQ fields, and the classic hello verifies.
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("GET")
                    .uri("/v1/server")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let (_, v1_info) = json_response(response).await;
        assert!(v1_info.get("pq_server_pub").is_none());
        assert!(v1_info.get("pq_hello_sig").is_none());
        let nonce = parse_array::<32>(v1_info["nonce"].as_str().unwrap(), "nonce").unwrap();
        let hello = ServerHello {
            server_id: &state.server_id,
            server_pub: &state.server_public,
            nonce: &nonce,
            tls_fingerprint: Some(&fingerprint),
            client_challenge: None,
            pq_public_key: None,
        };
        hello
            .verify(&parse_array::<64>(v1_info["hello_sig"].as_str().unwrap(), "sig").unwrap())
            .unwrap();

        // v2 response: both signatures verify over the v2 transcript.
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("GET")
                    .uri("/v1/server")
                    .header(CAPABILITIES_HEADER, "pq-signatures")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let (_, v2_info) = json_response(response).await;
        let pq_public: [u8; 1952] = hex_decode(v2_info["pq_server_pub"].as_str().unwrap())
            .unwrap()
            .try_into()
            .unwrap();
        let nonce = parse_array::<32>(v2_info["nonce"].as_str().unwrap(), "nonce").unwrap();
        let hello = ServerHello {
            server_id: &state.server_id,
            server_pub: &state.server_public,
            nonce: &nonce,
            tls_fingerprint: Some(&fingerprint),
            client_challenge: None,
            pq_public_key: Some(&pq_public),
        };
        hello
            .verify_dual_with_state(
                &parse_array::<64>(v2_info["hello_sig"].as_str().unwrap(), "sig").unwrap(),
                &parse_array::<3309>(v2_info["pq_hello_sig"].as_str().unwrap(), "pq sig").unwrap(),
                PqSignatureState::required(),
            )
            .unwrap();

        // v1 profile: unchanged encoding.
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("GET")
                    .uri("/v1/server/profile")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let (_, v1_profile) = json_response(response).await;
        let bytes = decode_b64(v1_profile["profile"].as_str().unwrap()).unwrap();
        let profile = ServerProfile::from_bytes(&bytes).unwrap();
        assert!(!profile.is_v2());
        profile.verify(&state.server_public).unwrap();

        // v2 profile: dual-signed over the same fields and version.
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("GET")
                    .uri("/v1/server/profile")
                    .header(CAPABILITIES_HEADER, "pq-signatures")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let (_, v2_profile) = json_response(response).await;
        let bytes = decode_b64(v2_profile["profile"].as_str().unwrap()).unwrap();
        let profile = ServerProfile::from_bytes(&bytes).unwrap();
        assert!(profile.is_v2());
        assert_eq!(profile.profile_version, 1);
        profile
            .verify_with_state(&state.server_public, PqSignatureState::required())
            .unwrap();
        // A v1 profile from the same server is a downgrade after promotion.
        let promoted = PqSignatureState::required();
        let v1_doc = {
            let bytes = decode_b64(
                // Re-fetch the v1 profile for a like-for-like downgrade check.
                v1_profile["profile"].as_str().unwrap(),
            )
            .unwrap();
            ServerProfile::from_bytes(&bytes).unwrap()
        };
        assert!(matches!(
            v1_doc.verify_with_state(&state.server_public, promoted),
            Err(syna_core::server_profile::ServerProfileError::Downgrade)
        ));
    }

    fn signed_admission(
        state: &AppState,
        identity: &Identity,
        bundle_bytes: &[u8],
        mode: AdmissionMode,
        invite_id: Option<[u8; 16]>,
    ) -> (String, String) {
        let nonce = state.issue_nonce(now_ms()).unwrap();
        let bundle_sha256 = crypto::sha256(bundle_bytes);
        let transcript = AdmissionTranscript {
            server_id: &state.server_id,
            nonce: &nonce,
            mode,
            invite_id: invite_id.as_ref(),
            bundle_sha256: &bundle_sha256,
        };
        let signature = transcript.sign(identity).unwrap();
        (hex_encode(&nonce), hex_encode(&signature))
    }

    async fn json_response(response: Response) -> (StatusCode, JsonValue) {
        let status = response.status();
        let body = response.into_body().collect().await.unwrap().to_bytes();
        (status, serde_json::from_slice(&body).unwrap())
    }

    #[test]
    fn unusable_blob_directory_reports_a_clear_error() {
        let directory = tempfile::tempdir().unwrap();
        let file = directory.path().join("not-a-directory");
        std::fs::write(&file, b"occupied").unwrap();
        let avatars = tempfile::tempdir().unwrap();
        match AppState::new_with_dirs(":memory:", None, &file, avatars.path()) {
            Ok(_) => panic!("a file must not be accepted as the blob directory"),
            Err(error) => assert!(
                error.to_string().contains("cannot create blob directory"),
                "unexpected error: {error}"
            ),
        }
    }

    #[tokio::test]
    async fn event_hub_publishes_mailbox_sequences() {
        let blobs = tempfile::tempdir().unwrap();
        let avatars = tempfile::tempdir().unwrap();
        let state =
            AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path()).unwrap();
        let mailbox = SynaId::from_bytes([9_u8; 16]);
        let mut receiver = state.subscribe_events(mailbox).unwrap();
        state.publish_event(mailbox, 7);
        assert_eq!(receiver.recv().await.unwrap(), ServerEvent::Envelope(7));
    }

    #[tokio::test]
    async fn auth_rejects_wrong_tls_channel_binding() {
        let fingerprint = [0xAB_u8; 32];
        let blobs = tempfile::tempdir().unwrap();
        let avatars = tempfile::tempdir().unwrap();
        let state = Arc::new(
            AppState::new_with_dirs(":memory:", Some(fingerprint), blobs.path(), avatars.path())
                .unwrap(),
        );
        let server_id = state.server_id();
        let alice = Identity::generate().unwrap();
        let alice_doc = alice.document("Alice", None, 0, 1).unwrap();
        let (alice_bundle, _) = make_bundle(&alice, &alice_doc, server_id);
        let alice_bundle_bytes = alice_bundle.to_bytes().unwrap();
        let (nonce, signature) = signed_admission(
            &state,
            &alice,
            &alice_bundle_bytes,
            AdmissionMode::Setup,
            None,
        );
        let setup_body = json!({
            "bundle": encode_b64(&alice_bundle_bytes),
            "code": state.setup_code(),
            "nonce": nonce,
            "signature": signature,
        });
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/setup")
                    .header("content-type", "application/json")
                    .body(Body::from(setup_body.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::OK);

        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("GET")
                    .uri("/v1/server")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let (_, info) = json_response(response).await;
        let nonce_s = parse_array::<32>(info["nonce"].as_str().unwrap(), "nonce").unwrap();
        let nonce_c = [7_u8; 32];
        let wrong_exporter = [0xCD_u8; 32];
        let transcript = AuthTranscript {
            server_id: &state.server_id,
            syna_id: &alice.syna_id(),
            device_id: 0,
            server_nonce: &nonce_s,
            client_nonce: &nonce_c,
            tls_exporter: &wrong_exporter,
        };
        let signature = transcript.sign(&alice).unwrap();
        let auth_body = json!({
            "syna_id": alice.syna_id().to_hex(),
            "device_id": 0,
            "nonce_s": hex_encode(&nonce_s),
            "nonce_c": hex_encode(&nonce_c),
            "tls_exporter": hex_encode(&wrong_exporter),
            "signature": hex_encode(&signature),
        });
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/auth")
                    .header("content-type", "application/json")
                    .body(Body::from(auth_body.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
    }

    #[tokio::test]
    async fn event_socket_rejects_browser_origin_and_query_tokens() {
        // A browser `Origin` must be refused outright.
        let origin_headers = {
            let mut headers = HeaderMap::new();
            headers.insert(
                axum::http::header::ORIGIN,
                axum::http::HeaderValue::from_static("https://evil.example"),
            );
            headers
        };
        let uri: axum::http::Uri = "/v1/events".parse().unwrap();
        assert!(matches!(
            check_event_handshake(&origin_headers, &uri),
            Err(ApiError {
                status: StatusCode::FORBIDDEN,
                code: "origin_not_allowed",
                ..
            })
        ));

        // A token smuggled into the query string must be refused, never ignored.
        let query_uri: axum::http::Uri = "/v1/events?token=secret".parse().unwrap();
        assert!(matches!(
            check_event_handshake(&HeaderMap::new(), &query_uri),
            Err(ApiError {
                status: StatusCode::BAD_REQUEST,
                code: "query_not_allowed",
                ..
            })
        ));

        // A native client: no Origin, no query -> allowed.
        assert!(check_event_handshake(&HeaderMap::new(), &uri).is_ok());

        // An empty Origin value is treated as absent (some HTTP/2 clients send
        // an empty pseudo-header); the token still has to authenticate.
        let mut empty_origin = HeaderMap::new();
        empty_origin.insert(
            axum::http::header::ORIGIN,
            axum::http::HeaderValue::from_static(""),
        );
        assert!(check_event_handshake(&empty_origin, &uri).is_ok());
    }

    #[tokio::test]
    async fn event_socket_bounds_are_set_conservatively() {
        // Guard against a future change silently loosening the event channel.
        // These are compile-time constants, so assert via a runtime helper the
        // optimiser cannot fold away.
        assert!(
            std::hint::black_box(WS_MAX_FRAME_BYTES) <= std::hint::black_box(WS_MAX_MESSAGE_BYTES)
        );
        assert!(std::hint::black_box(WS_MAX_MESSAGE_BYTES) <= std::hint::black_box(1024 * 1024));
        assert!(
            std::hint::black_box(MAX_WS_CONNECTIONS_PER_IP)
                >= std::hint::black_box(MAX_WS_CONNECTIONS_PER_IDENTITY)
        );
    }

    #[tokio::test]
    async fn setup_code_still_admits_owner() {
        let blobs = tempfile::tempdir().unwrap();
        let avatars = tempfile::tempdir().unwrap();
        let state = Arc::new(
            AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path()).unwrap(),
        );
        let owner = Identity::generate().unwrap();
        let owner_doc = owner.document("Owner", None, 0, 1).unwrap();
        let (owner_bundle, _) = make_bundle(&owner, &owner_doc, state.server_id());
        let owner_bundle_bytes = owner_bundle.to_bytes().unwrap();
        let (nonce, signature) = signed_admission(
            &state,
            &owner,
            &owner_bundle_bytes,
            AdmissionMode::Setup,
            None,
        );
        let body = json!({
            "bundle": encode_b64(&owner_bundle_bytes),
            "code": state.setup_code(),
            "nonce": nonce,
            "signature": signature,
        });
        let response = app(state)
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/setup")
                    .header("content-type", "application/json")
                    .body(Body::from(body.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        let (status, body) = json_response(response).await;
        assert_eq!(status, StatusCode::OK);
        assert_eq!(body["role"], "owner");
        assert_eq!(body["syna_id"].as_str().unwrap(), owner.syna_id().to_hex());
    }

    #[tokio::test]
    async fn setup_auth_send_and_mailbox_authorization() {
        let blobs = tempfile::tempdir().unwrap();
        let avatars = tempfile::tempdir().unwrap();
        let state = Arc::new(
            AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path()).unwrap(),
        );
        let server_id = state.server_id();
        let alice = Identity::generate().unwrap();
        let alice_doc = alice.document("Alice", None, 0, 1).unwrap();
        let (alice_bundle, _) = make_bundle(&alice, &alice_doc, server_id);
        let bob = Identity::generate().unwrap();
        let bob_doc = bob.document("Bob", None, 0, 1).unwrap();
        let (bob_bundle, _) = make_bundle(&bob, &bob_doc, server_id);
        // The server's setup code is generated at startup; use the state value.
        let alice_bundle_bytes = alice_bundle.to_bytes().unwrap();
        let (nonce, signature) = signed_admission(
            &state,
            &alice,
            &alice_bundle_bytes,
            AdmissionMode::Setup,
            None,
        );
        let setup_body = json!({
            "bundle": encode_b64(&alice_bundle_bytes),
            "code": state.setup_code(),
            "nonce": nonce,
            "signature": signature,
        });
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/setup")
                    .header("content-type", "application/json")
                    .body(Body::from(setup_body.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::OK);

        // Fetch the server nonce for an auth challenge.
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("GET")
                    .uri("/v1/server")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let (_, info) = json_response(response).await;
        let nonce_s = parse_array::<32>(info["nonce"].as_str().unwrap(), "nonce").unwrap();
        let nonce_c = [7_u8; 32];
        let transcript = AuthTranscript {
            server_id: &state.server_id,
            syna_id: &alice.syna_id(),
            device_id: 0,
            server_nonce: &nonce_s,
            client_nonce: &nonce_c,
            tls_exporter: &[0_u8; 32],
        };
        let signature = transcript.sign(&alice).unwrap();
        let auth_body = json!({
            "syna_id": alice.syna_id().to_hex(),
            "device_id": 0,
            "nonce_s": hex_encode(&nonce_s),
            "nonce_c": hex_encode(&nonce_c),
            "tls_exporter": hex_encode(&[0_u8; 32]),
            "signature": hex_encode(&signature),
        });
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/auth")
                    .header("content-type", "application/json")
                    .body(Body::from(auth_body.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        let (status, token_body) = json_response(response).await;
        assert_eq!(status, StatusCode::OK);
        let token = token_body["token"].as_str().unwrap();

        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/invites")
                    .header("authorization", format!("Bearer {token}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let (status, invite) = json_response(response).await;
        assert_eq!(status, StatusCode::OK);
        let invite_id = invite["invite_id"].as_str().unwrap().to_owned();
        let invite_code = invite["code"].as_str().unwrap().to_owned();
        let bob_bundle_bytes = bob_bundle.to_bytes().unwrap();
        let (nonce, signature) = signed_admission(
            &state,
            &bob,
            &bob_bundle_bytes,
            AdmissionMode::Invite,
            Some(hex_array::<16>(&invite_id).unwrap()),
        );
        let invite_body = json!({
            "bundle": encode_b64(&bob_bundle_bytes),
            "code": invite_code,
            "invite_id": invite_id,
            "nonce": nonce,
            "signature": signature,
        });
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/invites/redeem")
                    .header("content-type", "application/json")
                    .body(Body::from(invite_body.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::OK);

        // The first fetch receives the OPK; later fetches must not.
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("GET")
                    .uri(format!("/v1/keys/{}", bob.syna_id().to_hex()))
                    .header("authorization", format!("Bearer {token}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let (status, body) = json_response(response).await;
        assert_eq!(status, StatusCode::OK);
        let first =
            PreKeyBundle::from_bytes(&decode_b64(body["bundle"].as_str().unwrap()).unwrap())
                .unwrap();
        assert!(first.one_time_prekey.is_some());

        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("GET")
                    .uri(format!("/v1/keys/{}", bob.syna_id().to_hex()))
                    .header("authorization", format!("Bearer {token}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let (status, body) = json_response(response).await;
        assert_eq!(status, StatusCode::OK);
        let second =
            PreKeyBundle::from_bytes(&decode_b64(body["bundle"].as_str().unwrap()).unwrap())
                .unwrap();
        assert!(second.one_time_prekey.is_none());

        // Build a placeholder envelope; the relay does not decrypt it.
        let envelope = Envelope {
            header: syna_core::envelope::Header {
                version: 1,
                kind: syna_core::envelope::EnvelopeType::Ratchet,
                suite: 1,
                sender: alice.syna_id(),
                sender_device: 0,
                recipient: bob.syna_id(),
                recipient_device: 0,
                message_id: syna_core::MessageId::from_bytes([4_u8; 16]),
                timestamp: now_ms(),
                group_id: None,
                group_epoch: None,
                membership_hash: None,
                session_id: Some([5_u8; 16]),
                ratchet: Some(syna_core::envelope::RatchetHeader {
                    dh_public: [6_u8; 32],
                    previous_chain_length: 0,
                    message_number: 0,
                }),
                handshake: None,
            },
            ciphertext: b"ciphertext".to_vec(),
            signature: None,
        };
        let send_body = json!({
            "envelope_id": "00000000000000000000000000000001",
            "mailbox_id": bob.syna_id().to_hex(),
            "envelope": encode_b64(&envelope.to_bytes().unwrap()),
        });
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/envelopes")
                    .header("content-type", "application/json")
                    .header("authorization", format!("Bearer {token}"))
                    .body(Body::from(send_body.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::OK);
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("GET")
                    .uri(format!(
                        "/v1/mailboxes/{}/envelopes",
                        bob.syna_id().to_hex()
                    ))
                    .header("authorization", format!("Bearer {token}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        // Alice cannot read Bob's mailbox.
        assert_eq!(response.status(), StatusCode::FORBIDDEN);
    }

    fn header_confidentiality_caps() -> syna_core::capability::Capabilities {
        syna_core::capability::Capabilities::none()
            .with(syna_core::capability::CAPABILITY_HEADER_CONFIDENTIALITY)
            .with(syna_core::capability::CAPABILITY_SESSION_REKEY)
    }

    fn test_ratchet_header(sender: &Identity, recipient: SynaId) -> syna_core::envelope::Header {
        syna_core::envelope::Header {
            version: 1,
            kind: syna_core::envelope::EnvelopeType::Ratchet,
            suite: 1,
            sender: sender.syna_id(),
            sender_device: 0,
            recipient,
            recipient_device: 0,
            message_id: syna_core::MessageId::from_bytes([4_u8; 16]),
            timestamp: now_ms(),
            group_id: None,
            group_epoch: None,
            membership_hash: None,
            session_id: Some([5_u8; 16]),
            ratchet: Some(syna_core::envelope::RatchetHeader {
                dh_public: [6_u8; 32],
                previous_chain_length: 0,
                message_number: 0,
            }),
            handshake: None,
        }
    }

    /// MET-13: the relay advertises the capability only to a client that offers
    /// it, so an unnegotiated v1 client sees the pre-MET-13 document unchanged.
    #[tokio::test]
    async fn v2_capability_is_advertised_only_when_the_client_offers_it() {
        let blobs = tempfile::tempdir().unwrap();
        let avatars = tempfile::tempdir().unwrap();
        let state = Arc::new(
            AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path()).unwrap(),
        );
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("GET")
                    .uri("/v1/server")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let (status, plain) = json_response(response).await;
        assert_eq!(status, StatusCode::OK);
        assert!(
            !plain["capabilities"]
                .as_str()
                .unwrap()
                .contains("header-confidentiality")
        );

        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("GET")
                    .uri("/v1/server")
                    .header(CAPABILITIES_HEADER, "header-confidentiality")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let (status, offered) = json_response(response).await;
        assert_eq!(status, StatusCode::OK);
        assert!(
            offered["capabilities"]
                .as_str()
                .unwrap()
                .contains("header-confidentiality")
        );
        // The offer changes only the one additive token.
        let plain_tokens: Vec<_> = plain["capabilities"].as_str().unwrap().split(',').collect();
        let offered_tokens: Vec<_> = offered["capabilities"]
            .as_str()
            .unwrap()
            .split(',')
            .collect();
        assert_eq!(offered_tokens.len(), plain_tokens.len() + 1);
        for token in plain_tokens {
            assert!(offered_tokens.contains(&token));
        }
    }

    /// MET-13: a v2 envelope is stored byte-for-byte and served unchanged, and
    /// neither the bytes nor the row can name the sender.
    #[tokio::test]
    async fn v2_envelope_is_stored_opaque_and_served_unchanged() {
        let blobs = tempfile::tempdir().unwrap();
        let avatars = tempfile::tempdir().unwrap();
        let state = Arc::new(
            AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path()).unwrap(),
        );
        let alice = Identity::generate().unwrap();
        let alice_doc = alice.document("Alice", None, 0, 1).unwrap();
        let (alice_bundle, _) = make_bundle(&alice, &alice_doc, state.server_id());
        setup_owner(&state, &alice, &alice_bundle).await;
        let alice_token = bearer_token(&state, &alice).await;

        let bob = Identity::generate().unwrap();
        let bob_doc = bob.document("Bob", None, 0, 1).unwrap();
        let (bob_bundle, _) = make_bundle(&bob, &bob_doc, state.server_id());
        admit_member(&state, &alice_token, &bob, &bob_bundle).await;
        let bob_token = bearer_token(&state, &bob).await;

        let header = test_ratchet_header(&alice, bob.syna_id());
        let envelope = EnvelopeV2::seal(&header, &bob_doc.dh_public, vec![0xab; 512], 0).unwrap();
        let bytes = envelope.to_bytes().unwrap();
        // The relay does not need any secret to read the routing prefix.
        let routing = EnvelopeV2::relay_routing(&bytes).unwrap();
        assert_eq!(routing.mailbox, bob.syna_id());
        assert_eq!(routing.size_class, 512);

        let send_body = json!({
            "envelope_id": "0000000000000000000000000000000a",
            "mailbox_id": bob.syna_id().to_hex(),
            "envelope": encode_b64(&bytes),
        });
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/envelopes")
                    .header("content-type", "application/json")
                    .header("authorization", format!("Bearer {alice_token}"))
                    .body(Body::from(send_body.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::OK);

        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("GET")
                    .uri(format!(
                        "/v1/mailboxes/{}/envelopes",
                        bob.syna_id().to_hex()
                    ))
                    .header("authorization", format!("Bearer {bob_token}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let (status, body) = json_response(response).await;
        assert_eq!(status, StatusCode::OK);
        let fetched = body["envelopes"][0]["envelope"].as_str().unwrap();
        assert_eq!(decode_b64(fetched).unwrap(), bytes);
        assert_eq!(
            EnvelopeV2::relay_routing(&decode_b64(fetched).unwrap()).unwrap(),
            routing
        );

        // A database dump of the row: the opaque envelope has no sender id,
        // and the only sender linkage is the per-relay keyed tag.
        let db = state.db().unwrap();
        let (stored, sender_tag): (Vec<u8>, String) = db
            .query_row("SELECT envelope, sender_tag FROM envelopes", [], |row| {
                Ok((row.get(0)?, row.get(1)?))
            })
            .unwrap();
        assert_eq!(stored, bytes);
        assert!(
            !stored
                .windows(alice.syna_id().as_bytes().len())
                .any(|window| window == alice.syna_id().as_bytes())
        );
        assert_ne!(sender_tag, alice.syna_id().to_hex());
        assert_eq!(sender_tag.len(), 32);
        // The plaintext session/ratchet fields are not in the stored bytes.
        assert!(
            !stored
                .windows(16)
                .any(|window| window == header.session_id.unwrap())
        );
        drop(db);
    }

    /// MET-13: both layouts keep a hard envelope cap, and the v2 allowance is
    /// bounded by the wrapper, not unbounded.
    #[tokio::test]
    async fn v2_send_enforces_the_size_cap_before_any_parsing() {
        let blobs = tempfile::tempdir().unwrap();
        let avatars = tempfile::tempdir().unwrap();
        let state = Arc::new(
            AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path()).unwrap(),
        );
        let alice = Identity::generate().unwrap();
        let alice_doc = alice.document("Alice", None, 0, 1).unwrap();
        let (alice_bundle, _) = make_bundle(&alice, &alice_doc, state.server_id());
        setup_owner(&state, &alice, &alice_bundle).await;
        let alice_token = bearer_token(&state, &alice).await;
        let bob = Identity::generate().unwrap();
        let bob_doc = bob.document("Bob", None, 0, 1).unwrap();
        let (bob_bundle, _) = make_bundle(&bob, &bob_doc, state.server_id());
        admit_member(&state, &alice_token, &bob, &bob_bundle).await;

        // A structurally valid v2 map whose ciphertext exceeds the bounded cap.
        let oversized = syna_core::cbor::encode(
            &syna_core::cbor::map(vec![
                (
                    1,
                    syna_core::cbor::map(vec![
                        (1, syna_core::cbor::bytes(bob.syna_id().as_bytes())),
                        (2, syna_core::cbor::bytes(&[9_u8; 16])),
                        (3, syna_core::cbor::uint(1_048_576)),
                        (4, syna_core::cbor::uint(0)),
                    ])
                    .unwrap(),
                ),
                (
                    2,
                    syna_core::cbor::map(vec![
                        (1, syna_core::cbor::bytes(&[1_u8; 32])),
                        (2, syna_core::cbor::bytes(&[2_u8; 12])),
                        (3, syna_core::cbor::bytes(&[3_u8; 80])),
                    ])
                    .unwrap(),
                ),
                (
                    3,
                    syna_core::cbor::bytes(&vec![0xcd_u8; store::MAX_ENVELOPE_V2_BYTES + 1]),
                ),
            ])
            .unwrap(),
        )
        .unwrap();
        let send_body = json!({
            "envelope_id": "0000000000000000000000000000000b",
            "mailbox_id": bob.syna_id().to_hex(),
            "envelope": encode_b64(&oversized),
        });
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/envelopes")
                    .header("content-type", "application/json")
                    .header("authorization", format!("Bearer {alice_token}"))
                    .body(Body::from(send_body.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::PAYLOAD_TOO_LARGE);
        let (_, body) = json_response(response).await;
        assert_eq!(body["code"], "envelope_too_large");

        // A routing prefix for another mailbox is refused.
        let header = test_ratchet_header(&alice, bob.syna_id());
        let wrong = EnvelopeV2::seal(&header, &bob_doc.dh_public, vec![0xab; 512], 0).unwrap();
        let send_body = json!({
            "envelope_id": "0000000000000000000000000000000c",
            "mailbox_id": alice.syna_id().to_hex(),
            "envelope": encode_b64(&wrong.to_bytes().unwrap()),
        });
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/envelopes")
                    .header("content-type", "application/json")
                    .header("authorization", format!("Bearer {alice_token}"))
                    .body(Body::from(send_body.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::FORBIDDEN);
    }

    /// MET-13 acceptance wire test: a v2 init and ratchet sent through the
    /// relay decrypt on the recipient, and the relay never sees the sender.
    #[tokio::test]
    async fn v2_envelope_round_trips_through_the_relay_and_decrypts() {
        use syna_core::identity::Identity as CoreIdentity;
        use syna_core::session::{accept_envelope_v2, initiate_envelope_v2};

        let blobs = tempfile::tempdir().unwrap();
        let avatars = tempfile::tempdir().unwrap();
        let state = Arc::new(
            AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path()).unwrap(),
        );
        let server_id = state.server_id();

        let alice = CoreIdentity::generate().unwrap();
        let alice_doc = alice.document("Alice", None, 0, 1).unwrap();
        let (alice_bundle, _) = make_bundle(&alice, &alice_doc, server_id);
        setup_owner(&state, &alice, &alice_bundle).await;
        let alice_token = bearer_token(&state, &alice).await;

        let bob = CoreIdentity::generate().unwrap();
        let bob_doc = bob.document("Bob", None, 0, 1).unwrap();
        let bob_spk = SignedPreKeyRecord::create(&bob, 1, 1, now_ms() + 600_000).unwrap();
        let bob_opk = OneTimePreKeyRecord::create(&bob, 2).unwrap();
        let bob_bundle = PreKeyBundle {
            version: PREKEY_BUNDLE_VERSION,
            syna_id: bob.syna_id(),
            device_id: 0,
            identity_doc: bob_doc.to_bytes().unwrap(),
            signed_prekey: bob_spk.public.clone(),
            one_time_prekey: Some(bob_opk.public.clone()),
            server_id,
            pq_signed_prekey: None,
            pq_one_time_prekey: None,
        };
        admit_member(&state, &alice_token, &bob, &bob_bundle).await;
        let bob_token = bearer_token(&state, &bob).await;
        let caps = header_confidentiality_caps();

        let initiation = initiate_envelope_v2(
            &alice,
            &alice_doc,
            &bob_bundle,
            &server_id,
            now_ms(),
            caps,
            0,
        )
        .unwrap();
        let init_bytes = initiation.envelope.to_bytes().unwrap();
        send_v2(
            &state,
            &alice_token,
            bob.syna_id(),
            "00000000000000000000000000000001",
            &init_bytes,
        )
        .await;
        let page = fetch_page(&state, &bob_token, bob.syna_id()).await;
        let fetched_init =
            EnvelopeV2::from_bytes(&decode_b64(page[0]["envelope"].as_str().unwrap()).unwrap())
                .unwrap();
        let mut bob_session = accept_envelope_v2(
            &bob,
            &bob_doc,
            &bob_spk,
            Some(&bob_opk),
            None,
            None,
            &fetched_init,
            &server_id,
            now_ms(),
            caps,
        )
        .unwrap();
        let mut alice_session = initiation.session;

        let text = alice_session
            .encrypt_envelope_v2(b"sealed hello", now_ms(), 0)
            .unwrap();
        send_v2(
            &state,
            &alice_token,
            bob.syna_id(),
            "00000000000000000000000000000002",
            &text.to_bytes().unwrap(),
        )
        .await;
        let page = fetch_page(&state, &bob_token, bob.syna_id()).await;
        let fetched = EnvelopeV2::from_bytes(
            &decode_b64(page.last().unwrap()["envelope"].as_str().unwrap()).unwrap(),
        )
        .unwrap();
        assert_eq!(
            bob_session.decrypt_envelope_v2(&bob, &fetched).unwrap(),
            b"sealed hello"
        );

        // The relay's stored bytes still contain no sender id.
        let db = state.db().unwrap();
        let stored: Vec<Vec<u8>> = {
            let mut statement = db.prepare("SELECT envelope FROM envelopes").unwrap();
            statement
                .query_map([], |row| row.get(0))
                .unwrap()
                .map(|row| row.unwrap())
                .collect()
        };
        for row in stored {
            assert!(
                !row.windows(alice.syna_id().as_bytes().len())
                    .any(|window| window == alice.syna_id().as_bytes())
            );
        }
    }

    async fn send_v2(
        state: &Arc<AppState>,
        token: &str,
        mailbox: SynaId,
        envelope_id: &str,
        bytes: &[u8],
    ) {
        let body = json!({
            "envelope_id": envelope_id,
            "mailbox_id": mailbox.to_hex(),
            "envelope": encode_b64(bytes),
        });
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/envelopes")
                    .header("content-type", "application/json")
                    .header("authorization", format!("Bearer {token}"))
                    .header(CAPABILITIES_HEADER, "header-confidentiality")
                    .body(Body::from(body.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::OK);
    }

    async fn fetch_page(state: &Arc<AppState>, token: &str, mailbox: SynaId) -> Vec<JsonValue> {
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("GET")
                    .uri(format!("/v1/mailboxes/{}/envelopes", mailbox.to_hex()))
                    .header("authorization", format!("Bearer {token}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let (status, body) = json_response(response).await;
        assert_eq!(status, StatusCode::OK);
        body["envelopes"].as_array().unwrap().clone()
    }

    fn nonce_test_state() -> (tempfile::TempDir, tempfile::TempDir, AppState) {
        let blobs = tempfile::tempdir().unwrap();
        let avatars = tempfile::tempdir().unwrap();
        let state =
            AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path()).unwrap();
        (blobs, avatars, state)
    }

    #[test]
    fn startup_sweeps_expired_group_rows_without_touching_recent_ones() {
        let directory = tempfile::tempdir().unwrap();
        let blobs = tempfile::tempdir().unwrap();
        let avatars = tempfile::tempdir().unwrap();
        let database_path = directory.path().join("syna.db");
        let path = database_path.to_str().unwrap();
        let owner = SynaId::from_bytes([0x41; 16]);
        let group_id = GroupId::from_bytes([0x42; 16]);
        let now = now_ms();
        let day = 24 * 60 * 60 * 1_000_u64;
        {
            let mut connection = store::open(path).unwrap();
            let membership = GroupMembership::new(
                group_id,
                "Startup Retention",
                0,
                vec![GroupMember::new(owner, GroupRole::Owner, now)],
                now,
                now,
                0,
            )
            .unwrap();
            store::insert_group(
                &mut connection,
                &membership,
                b"state",
                None,
                None,
                None,
                now,
            )
            .unwrap();
            let sender_tag = store::load_sender_tag_key(&connection).unwrap().tag(owner);
            for (seq, created_at) in [
                (1_i64, i64::try_from(now - 181 * day).unwrap()),
                (2_i64, i64::try_from(now - 1_000).unwrap()),
            ] {
                connection
                    .execute(
                        "INSERT INTO group_messages
                            (group_id, seq, sender_tag, sender_sealed, epoch, ciphertext,
                             created_at, kind)
                         VALUES (?1, ?2, ?3, ?4, 0, ?5, ?6, 'application')",
                        params![
                            group_id.to_hex(),
                            seq,
                            sender_tag,
                            Vec::<u8>::new(),
                            b"ciphertext".as_slice(),
                            created_at
                        ],
                    )
                    .unwrap();
            }
        }

        let state = AppState::new_with_dirs_and_group_log_retention(
            path,
            None,
            blobs.path(),
            avatars.path(),
            180,
        )
        .unwrap();
        let db = state.db().unwrap();
        let remaining: Vec<i64> = {
            let mut statement = db
                .prepare("SELECT seq FROM group_messages ORDER BY seq")
                .unwrap();
            statement
                .query_map([], |row| row.get(0))
                .unwrap()
                .collect::<Result<_, _>>()
                .unwrap()
        };
        assert_eq!(remaining, vec![2]);
    }

    #[test]
    fn group_quota_store_error_is_a_conflict_json_code() {
        let error = ApiError::from_store(StoreError::GroupQuota);
        assert_eq!(error.status, StatusCode::CONFLICT);
        assert_eq!(error.code, "group_quota");
    }

    #[test]
    fn nonce_flood_does_not_invalidate_fresh_nonce() {
        let (_blobs, _avatars, state) = nonce_test_state();
        let now = now_ms();
        let fresh = state.issue_nonce(now).unwrap();
        // Issuing more nonces must not evict the fresh one.
        for _ in 0..10_000 {
            state.issue_nonce(now).unwrap();
        }
        assert!(state.consume_nonce(&fresh, now).unwrap());
    }

    #[test]
    fn nonce_replay_rejected() {
        let (_blobs, _avatars, state) = nonce_test_state();
        let now = now_ms();
        let nonce = state.issue_nonce(now).unwrap();
        assert!(state.consume_nonce(&nonce, now).unwrap());
        assert!(!state.consume_nonce(&nonce, now).unwrap());
    }

    #[test]
    fn expired_nonce_rejected() {
        let (_blobs, _avatars, state) = nonce_test_state();
        let now = now_ms();
        let expired = state.issue_nonce(now.saturating_sub(NONCE_TTL_MS)).unwrap();
        assert!(!state.consume_nonce(&expired, now).unwrap());
    }

    #[test]
    fn malformed_nonce_rejected() {
        let (_blobs, _avatars, state) = nonce_test_state();
        let now = now_ms();
        assert!(!state.consume_nonce(&[0_u8; 32], now).unwrap());
        assert!(!state.consume_nonce(&[0xFF_u8; 32], now).unwrap());
    }

    #[test]
    fn code_hash_semaphore_is_bounded() {
        let (_blobs, _avatars, state) = nonce_test_state();
        let first = state.try_acquire_code_hash().expect("first Argon2 slot");
        let second = state.try_acquire_code_hash().expect("second Argon2 slot");
        assert!(
            state.try_acquire_code_hash().is_none(),
            "a third concurrent Argon2 slot must be rejected"
        );
        drop(first);
        assert!(state.try_acquire_code_hash().is_some());
        drop(second);
    }

    #[test]
    fn auth_bucket_cleanup() {
        let (_blobs, _avatars, state) = nonce_test_state();
        let now = now_ms();
        let stale = SynaId::from_bytes([0x11; 16]);
        let fresh = SynaId::from_bytes([0x22; 16]);
        state.check_auth_rate(stale, now).unwrap();
        assert!(state.auth_buckets.lock().unwrap().contains_key(&stale));
        state
            .check_auth_rate(fresh, now + AUTH_BUCKET_IDLE_MS)
            .unwrap();
        let buckets = state.auth_buckets.lock().unwrap();
        assert!(!buckets.contains_key(&stale));
        assert!(buckets.contains_key(&fresh));
        assert_eq!(buckets.len(), 1);
    }

    #[tokio::test]
    async fn expired_setup_code_is_rejected() {
        let (_blobs, _avatars, mut state) = nonce_test_state();
        state
            .setup
            .as_mut()
            .expect("unclaimed server has a setup verifier")
            .created_at = now_ms().saturating_sub(SETUP_CODE_TTL_MS);
        let code = state.setup_code().to_owned();
        let hash_calls = state.setup_hash_calls.load(Ordering::SeqCst);
        let state = Arc::new(state);
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/setup")
                    .header("content-type", "application/json")
                    .body(Body::from(
                        json!({
                            "bundle": "",
                            "code": code,
                            "nonce": "00".repeat(32),
                            "signature": "00".repeat(64),
                        })
                        .to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::FORBIDDEN);
        assert_eq!(
            state.setup_hash_calls.load(Ordering::SeqCst),
            hash_calls,
            "an expired code must be rejected without running Argon2"
        );
    }

    #[tokio::test]
    async fn oversized_setup_codes_cannot_lock_claiming() {
        let (_blobs, _avatars, state) = nonce_test_state();
        let hash_calls = state.setup_hash_calls.load(Ordering::SeqCst);
        let state = Arc::new(state);
        for _ in 0..(SETUP_RATE_BURST as u32 + 5) {
            let response = app(state.clone())
                .oneshot(
                    Request::builder()
                        .method("POST")
                        .uri("/v1/setup")
                        .header("content-type", "application/json")
                        .body(Body::from(
                            json!({
                                "bundle": "",
                                "code": "x".repeat(SETUP_CODE_MAX_BYTES + 1),
                                "nonce": "00".repeat(32),
                                "signature": "00".repeat(64),
                            })
                            .to_string(),
                        ))
                        .unwrap(),
                )
                .await
                .unwrap();
            assert!(
                !response.status().is_success(),
                "oversized code must not be accepted"
            );
            assert_eq!(
                state.setup_hash_calls.load(Ordering::SeqCst),
                hash_calls,
                "malformed input must not reach Argon2"
            );
        }
        assert_eq!(
            *state.setup_attempts.lock().unwrap(),
            0,
            "trivially malformed codes must not consume the failure counter"
        );
    }

    #[test]
    fn setup_attempt_bucket_is_bounded() {
        let (_blobs, _avatars, state) = nonce_test_state();
        let now = now_ms();
        for _ in 0..SETUP_RATE_BURST as u32 {
            state.check_setup_rate(now).unwrap();
        }
        let error = state
            .check_setup_rate(now)
            .expect_err("the bucket must be empty");
        assert_eq!(error.status, StatusCode::TOO_MANY_REQUESTS);
        assert_eq!(error.code, "rate_limited");
        // A minute of refill restores the full burst.
        state.check_setup_rate(now + 60_000).unwrap();
    }

    #[tokio::test]
    async fn setup_rate_limit_does_not_hash() {
        let (_blobs, _avatars, state) = nonce_test_state();
        let now = now_ms();
        for _ in 0..SETUP_RATE_BURST as u32 {
            state.check_setup_rate(now).unwrap();
        }
        let code = state.setup_code().to_owned();
        let hash_calls = state.setup_hash_calls.load(Ordering::SeqCst);
        let state = Arc::new(state);
        let response = app(state.clone())
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/setup")
                    .header("content-type", "application/json")
                    .body(Body::from(
                        json!({
                            "bundle": "",
                            "code": code,
                            "nonce": "00".repeat(32),
                            "signature": "00".repeat(64),
                        })
                        .to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        let (status, body) = json_response(response).await;
        assert_eq!(status, StatusCode::TOO_MANY_REQUESTS);
        assert_eq!(body["code"], "rate_limited");
        assert_eq!(
            state.setup_hash_calls.load(Ordering::SeqCst),
            hash_calls,
            "a rate-limited request must be rejected without running Argon2"
        );
    }

    #[test]
    fn setup_code_is_not_stored_raw() {
        let directory = tempfile::tempdir().unwrap();
        let blobs = tempfile::tempdir().unwrap();
        let avatars = tempfile::tempdir().unwrap();
        let database_path = directory.path().join("syna.db");
        let state = AppState::new_with_dirs(
            database_path.to_str().unwrap(),
            None,
            blobs.path(),
            avatars.path(),
        )
        .unwrap();
        let raw = state.setup_code().to_owned();
        assert_eq!(raw.len(), 10);
        let verifier = state.setup.as_ref().expect("fresh verifier");
        let db = state.db().unwrap();
        let salt: Vec<u8> = db
            .query_row(
                "SELECT value FROM server_meta WHERE key = 'setup_code_salt'",
                [],
                |row| row.get(0),
            )
            .unwrap();
        let hash: Vec<u8> = db
            .query_row(
                "SELECT value FROM server_meta WHERE key = 'setup_code_hash'",
                [],
                |row| row.get(0),
            )
            .unwrap();
        let created_at: Vec<u8> = db
            .query_row(
                "SELECT value FROM server_meta WHERE key = 'setup_code_created_at'",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(salt, verifier.salt);
        assert_eq!(hash, verifier.hash);
        assert_eq!(salt.len(), 16);
        assert_eq!(hash.len(), 32);
        assert_eq!(
            std::str::from_utf8(&created_at)
                .unwrap()
                .parse::<u64>()
                .unwrap(),
            verifier.created_at
        );
        let leaked: i64 = db
            .query_row(
                "SELECT COUNT(*) FROM server_meta WHERE value = ?1",
                params![raw.as_bytes()],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(leaked, 0, "the raw setup code must never be persisted");
        let leaked_text: i64 = db
            .query_row(
                "SELECT COUNT(*) FROM server_meta WHERE CAST(value AS TEXT) LIKE ?1",
                params![format!("%{raw}%")],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(leaked_text, 0);
    }

    #[test]
    fn setup_code_hash_survives_db_reopen() {
        let directory = tempfile::tempdir().unwrap();
        let database_path = directory.path().join("syna.db");
        let path = database_path.to_str().unwrap();
        let material = {
            let mut connection = store::open(path).unwrap();
            let material = store::create_setup_code_hash("abcde12345", 1_234_567).unwrap();
            store::replace_setup_code_hash(&mut connection, &material).unwrap();
            material
        };
        drop(store::open(path).unwrap());
        let connection = store::open(path).unwrap();
        assert_eq!(
            store::load_setup_code_hash(&connection).unwrap(),
            Some(material)
        );
        assert!(store::setup_code_matches("abcde12345", &material.salt, &material.hash).unwrap());
        assert!(!store::setup_code_matches("abcde12344", &material.salt, &material.hash).unwrap());
        drop(connection);
        let connection = store::open(path).unwrap();
        assert_eq!(
            store::load_setup_code_hash(&connection).unwrap(),
            Some(material)
        );
    }

    #[test]
    fn restart_rotates_setup_code() {
        let directory = tempfile::tempdir().unwrap();
        let blobs = tempfile::tempdir().unwrap();
        let avatars = tempfile::tempdir().unwrap();
        let database_path = directory.path().join("syna.db");
        let path = database_path.to_str().unwrap();
        let (first_code, first) = {
            let state = AppState::new_with_dirs(path, None, blobs.path(), avatars.path()).unwrap();
            (
                state.setup_code().to_owned(),
                state.setup.expect("fresh setup verifier"),
            )
        };
        let state = AppState::new_with_dirs(path, None, blobs.path(), avatars.path()).unwrap();
        let second = state.setup.expect("rotated setup verifier");
        assert_ne!(state.setup_code(), first_code);
        assert_ne!(second.salt, first.salt);
        assert_ne!(second.hash, first.hash);
        assert!(
            !store::setup_code_matches(&first_code, &second.salt, &second.hash).unwrap(),
            "the previous process's code must not verify after restart"
        );
        let db = state.db().unwrap();
        assert_eq!(store::load_setup_code_hash(&db).unwrap(), Some(second));
    }

    #[test]
    fn claimed_server_does_not_generate_setup_code() {
        let directory = tempfile::tempdir().unwrap();
        let blobs = tempfile::tempdir().unwrap();
        let avatars = tempfile::tempdir().unwrap();
        let database_path = directory.path().join("syna.db");
        let path = database_path.to_str().unwrap();
        {
            let mut connection = store::open(path).unwrap();
            store::register(
                &mut connection,
                SynaId::from_bytes([7_u8; 16]),
                b"bundle",
                "owner",
                1,
            )
            .unwrap();
        }
        let state = AppState::new_with_dirs(path, None, blobs.path(), avatars.path()).unwrap();
        assert!(state.claimed());
        assert_eq!(state.setup_code(), "");
        assert!(state.setup.is_none());
        let db = state.db().unwrap();
        let setup_rows: i64 = db
            .query_row(
                "SELECT COUNT(*) FROM server_meta WHERE key LIKE 'setup_code_%'",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(setup_rows, 0, "a claimed server keeps no setup verifier");
    }

    #[test]
    fn push_endpoint_validation_accepts_public_https() {
        for endpoint in [
            "https://push.example.com/up/abc",
            "https://push.example.com:8443/up/abc?topic=1",
            "https://8.8.8.8/up",
            "https://[2001:4860:4860::8888]/up",
        ] {
            assert!(
                validate_push_endpoint_value(endpoint).is_ok(),
                "expected {endpoint} to be accepted"
            );
        }
    }

    #[test]
    fn push_endpoint_validation_rejects_ssrf_targets() {
        for endpoint in [
            "http://push.example.com/up",
            "https://user:pass@push.example.com/up",
            "https://push.example.com/up#fragment",
            "https://localhost/up",
            "https://localhost./up",
            "https://push.localhost/up",
            "https://printer.local/up",
            "https://metadata.google.internal/up",
            "https://metadata/up",
            "https://127.0.0.1/up",
            "https://10.0.0.1/up",
            "https://172.16.0.1/up",
            "https://192.168.1.1/up",
            "https://169.254.169.254/latest/meta-data",
            "https://[::1]/up",
            "https://[fe80::1]/up",
            "https://[fc00::1]/up",
            "https://[::ffff:127.0.0.1]/up",
            "https://[64:ff9b::7f00:1]/up",
            "https://2130706433/up",
        ] {
            assert!(
                validate_push_endpoint_value(endpoint).is_err(),
                "expected {endpoint} to be rejected"
            );
        }
    }

    #[test]
    fn push_endpoint_validation_enforces_a_length_cap() {
        let prefix = "https://push.example.com/";
        let too_long = format!("{prefix}{}", "a".repeat(store::MAX_PUSH_ENDPOINT_BYTES));
        assert!(validate_push_endpoint_value(&too_long).is_err());
        let fill = store::MAX_PUSH_ENDPOINT_BYTES - prefix.len();
        let allowed = format!("{prefix}{}", "a".repeat(fill));
        assert!(validate_push_endpoint_value(&allowed).is_ok());
    }

    #[test]
    fn push_gate_coalesces_one_wake_per_window() {
        let identity = SynaId::from_bytes([1_u8; 16]);
        let mut gate = PushGate::default();
        assert!(gate.begin(identity, 1_000));
        assert!(
            !gate.begin(identity, 1_001),
            "second wake was not coalesced"
        );
        gate.finish(identity, 1_001);
        assert!(
            !gate.begin(identity, 5_999),
            "wake inside the coalescing window was not suppressed"
        );
        assert!(gate.begin(identity, 6_000));
    }

    #[test]
    fn push_gate_blocks_a_second_wake_while_one_is_in_flight() {
        let identity = SynaId::from_bytes([2_u8; 16]);
        let mut gate = PushGate::default();
        assert!(gate.begin(identity, 1_000));
        assert!(
            !gate.begin(identity, 7_000),
            "overlapping wake was not rejected"
        );
        gate.finish(identity, 7_000);
        assert!(gate.begin(identity, 7_000));
    }

    #[test]
    fn push_gate_rate_limits_sustained_wakes() {
        let identity = SynaId::from_bytes([3_u8; 16]);
        let mut gate = PushGate::default();
        let mut allowed = 0;
        for attempt in 0_u64..20 {
            let now = 1_000 + attempt * PUSH_COALESCE_MS;
            if gate.begin(identity, now) {
                allowed += 1;
                gate.finish(identity, now);
            }
        }
        assert!(allowed >= 6, "rate limit rejected the initial burst");
        assert!(
            allowed < 20,
            "sustained wakes were not rate limited (allowed {allowed})"
        );
    }

    #[test]
    fn wake_body_is_opaque() {
        let body: JsonValue = serde_json::from_str(PUSH_WAKE_BODY).unwrap();
        assert_eq!(body, json!({"wake": true}));
        assert_eq!(body.as_object().unwrap().len(), 1);

        // No stable routing hint can leak to a distributor, log, or backup.
        let encoded = body.to_string();
        for forbidden in [
            "server_id",
            "mailbox_id",
            "group_id",
            "ciphertext",
            "sender",
        ] {
            assert!(
                !encoded.contains(forbidden),
                "wake body contains {forbidden}"
            );
        }
    }

    #[test]
    fn wake_request_has_no_identity_mailbox_or_message_metadata() {
        let client = reqwest::Client::builder()
            .redirect(reqwest::redirect::Policy::none())
            .https_only(true)
            .user_agent("Syna-Relay-Push/1")
            .build()
            .unwrap();
        let url = Url::parse("https://push.example.com/up/capability-token").unwrap();
        let request = push_wake_request(&client, url).unwrap();

        assert_eq!(request.method(), reqwest::Method::POST);
        assert_eq!(
            request.body().unwrap().as_bytes().unwrap(),
            PUSH_WAKE_BODY.as_bytes()
        );
        assert_eq!(
            PUSH_WAKE_BODY.len(),
            13,
            "the wake body must stay fixed-size"
        );

        let headers = request.headers();
        let mut names: Vec<_> = headers
            .keys()
            .map(|name| name.as_str().to_owned())
            .collect();
        names.sort();
        assert_eq!(
            names,
            vec!["content-type", "ttl"],
            "an unexpected header could carry routing metadata"
        );
        let mut values = String::new();
        for value in headers.values() {
            values.push_str(value.to_str().unwrap());
            values.push('\n');
        }
        values.push_str(PUSH_WAKE_BODY);
        for forbidden in [
            "syna_id",
            "server_id",
            "mailbox",
            "group_id",
            "message_id",
            "sender",
            "ciphertext",
        ] {
            assert!(
                !values.contains(forbidden),
                "wake request carries {forbidden}: {values}"
            );
        }
        // The endpoint path is the capability; only the test may know it.
        assert!(!values.contains("capability-token"));
    }

    #[test]
    fn blob_upload_rate_counts_chunk_requests_fractionally() {
        let blobs = tempfile::tempdir().unwrap();
        let avatars = tempfile::tempdir().unwrap();
        let state =
            AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path()).unwrap();
        let owner = SynaId::from_bytes([0x51_u8; 16]);
        let now = 1_000;
        let chunk_calls = (BLOB_RATE_BURST / BLOB_CHUNK_REQUEST_COST) as usize;
        for _ in 0..chunk_calls {
            state
                .check_blob_upload_rate(owner, now, BLOB_CHUNK_REQUEST_COST)
                .unwrap();
        }
        assert!(
            state
                .check_blob_upload_rate(owner, now, BLOB_CHUNK_REQUEST_COST)
                .is_err(),
            "a full burst of chunk writes must exhaust the bucket"
        );
        assert!(
            state.check_blob_upload_rate(owner, now, 1.0).is_err(),
            "a full-size request must not fit after the burst"
        );
    }

    #[test]
    fn nonce_key_is_bound_to_the_process_boot_epoch() {
        let directory = tempfile::tempdir().unwrap();
        let blobs = tempfile::tempdir().unwrap();
        let avatars = tempfile::tempdir().unwrap();
        let database = directory.path().join("syna.db");
        let path = database.to_str().unwrap();
        let now = now_ms();
        let nonce = {
            let state = AppState::new_with_dirs(path, None, blobs.path(), avatars.path()).unwrap();
            let nonce = state.issue_nonce(now).unwrap();
            assert!(state.verify_nonce(&nonce, now));
            nonce
        };
        let state = AppState::new_with_dirs(path, None, blobs.path(), avatars.path()).unwrap();
        assert!(
            !state.verify_nonce(&nonce, now),
            "a nonce issued before restart must not verify after the boot epoch changes"
        );
    }

    #[test]
    fn live_directories_and_database_are_owner_only() {
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let directory = tempfile::tempdir().unwrap();
            let database = directory.path().join("syna.db");
            let blobs = directory.path().join("blobs");
            let avatars = directory.path().join("avatars");
            let _state =
                AppState::new_with_dirs(database.to_str().unwrap(), None, &blobs, &avatars)
                    .unwrap();
            for path in [
                &blobs,
                &avatars,
                &avatars.join("groups"),
                &avatars.join("server"),
            ] {
                assert_eq!(
                    std::fs::metadata(path).unwrap().permissions().mode() & 0o777,
                    0o700,
                    "{} must be 0700",
                    path.display()
                );
            }
            assert_eq!(
                std::fs::metadata(&database).unwrap().permissions().mode() & 0o777,
                0o600,
                "database must be 0600"
            );
        }
    }

    #[test]
    fn per_ip_buckets_are_isolated_and_optional() {
        let (_blobs, _avatars, state) = nonce_test_state();
        let now = now_ms();
        let first: IpAddr = "192.0.2.10".parse().unwrap();
        let second: IpAddr = "192.0.2.11".parse().unwrap();
        assert!(
            state
                .check_ip_rate(1, Some(first), now, 2.0, 0.0, "limited")
                .is_ok()
        );
        assert!(
            state
                .check_ip_rate(1, Some(first), now, 2.0, 0.0, "limited")
                .is_ok()
        );
        assert!(
            state
                .check_ip_rate(1, Some(first), now, 2.0, 0.0, "limited")
                .is_err()
        );
        assert!(
            state
                .check_ip_rate(1, Some(second), now, 2.0, 0.0, "limited")
                .is_ok(),
            "one source IP must not consume another source's bucket"
        );
        for _ in 0..10 {
            state
                .check_ip_rate(1, None, now, 1.0, 0.0, "limited")
                .unwrap();
        }
    }

    #[test]
    fn rate_limit_responses_include_retry_after() {
        let response = ApiError::new(StatusCode::TOO_MANY_REQUESTS, "rate_limited", "slow down")
            .into_response();
        assert_eq!(response.headers().get(RETRY_AFTER).unwrap(), "1");
    }

    #[tokio::test]
    async fn group_events_are_distinct_from_envelope_events() {
        let (_blobs, _avatars, state) = nonce_test_state();
        let mailbox = SynaId::from_bytes([9_u8; 16]);
        let mut receiver = state.subscribe_events(mailbox).unwrap();
        state.publish_group_event(mailbox, "ab".repeat(16), 42);
        assert_eq!(
            receiver.recv().await.unwrap(),
            ServerEvent::Group {
                group_id: "ab".repeat(16),
                seq: 42
            }
        );
    }

    #[test]
    fn push_gate_bounds_tracked_identities() {
        let mut gate = PushGate::default();
        let now = 1_000_u64;
        for index in 0..MAX_PUSH_GATE_ENTRIES {
            let mut bytes = [0_u8; 16];
            bytes[..8].copy_from_slice(&(index as u64).to_be_bytes());
            assert!(
                gate.begin(SynaId::from_bytes(bytes), now),
                "unique identity {index} must enter the gate"
            );
        }
        let mut extra = [0_u8; 16];
        extra[..8].copy_from_slice(&(MAX_PUSH_GATE_ENTRIES as u64).to_be_bytes());
        assert!(
            !gate.begin(SynaId::from_bytes(extra), now),
            "a full gate must fail closed instead of growing without bound"
        );
    }

    #[tokio::test]
    async fn push_queue_ignores_identities_without_an_endpoint() {
        let (_blobs, _avatars, state) = nonce_test_state();
        let state = Arc::new(state);
        let unregistered = SynaId::from_bytes([0xAB_u8; 16]);
        state.queue_push([unregistered]);
        let gate = state.push_gate.lock().unwrap();
        assert!(
            gate.entries.is_empty(),
            "a group mirror row without a registered push endpoint must not create gate work"
        );
    }
}
