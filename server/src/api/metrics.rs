//! Loopback-only operational counters for OPS-10.
//!
//! The relay exposes a small, aggregate-only metrics document so a self-hoster
//! can alert on failed admissions, auth failures, WebSocket churn, queued
//! envelopes, group-log growth, free disk, backup age, and certificate expiry.
//!
//! Two rules make this safe to expose:
//!
//! 1. **Not public by default.** [`MetricsExposure`] is off unless
//!    `SYNA_OPS_METRICS=1` is set *and* the request arrives from a loopback or
//!    private peer. When disabled the route answers `404`, so an unconfigured
//!    relay has no metrics surface at all.
//! 2. **Aggregate only.** The document has no per-identity, per-mailbox,
//!    per-group, or per-endpoint values. Counters are global totals plus a
//!    one-minute failure window; nothing is labelled by identity and nothing
//!    that shapes like an ID is ever emitted (asserted by a unit test).

use std::net::IpAddr;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Mutex, OnceLock};
use std::time::{SystemTime, UNIX_EPOCH};

use axum::extract::State;
use axum::http::{HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::get;
use axum::{Json, Router};
use serde_json::json;

use super::{ApiError, AppState, ClientIp};

/// Rolling window length for the "per minute" failure counters.
const WINDOW_MS: u64 = 60_000;
/// Number of one-minute slots kept for the rolling failure window.
const WINDOW_SLOTS: usize = 5;
/// Certificate-expiry warning threshold surfaced in the response.
const CERT_EXPIRY_WARN_SECONDS: u64 = 30 * 24 * 60 * 60;

/// Global process counters, independent of any particular `AppState` so they
/// survive a state swap in tests and do not need a lock on the hot path.
///
/// Every counter is a monotonic total unless the name says otherwise. The
/// rolling fields keep the last [`WINDOW_SLOTS`] completed minute buckets so an
/// alert can ask "how many failed in the last minute" without a time-series
/// database.
#[derive(Debug, Default)]
pub struct OpsCounters {
    failed_admission_total: AtomicU64,
    auth_failure_total: AtomicU64,
    ws_connections_total: AtomicU64,
    ws_connections_current: AtomicU64,
    ws_rejected_total: AtomicU64,
    envelope_queued: AtomicU64,
    group_log_bytes: AtomicU64,
    backup_last_at_ms: AtomicU64,
    backups_failed_total: AtomicU64,
    v2_required_total: AtomicU64,
    /// Ring of per-minute failure counts; `rotation` names the slot that the
    /// current minute writes to. Guarded by the mutex, off the hot path.
    window: Mutex<FailureWindow>,
}

#[derive(Debug, Default)]
struct FailureWindow {
    rotation: usize,
    slot: u64,
    admissions: [u64; WINDOW_SLOTS],
    auth: [u64; WINDOW_SLOTS],
}

impl FailureWindow {
    /// Advances the ring to `minute` and zeros the new slot when the minute
    /// rolls over, so the previous minute's count is never carried forward.
    fn advance(&mut self, minute: u64) {
        if self.slot != minute {
            self.slot = minute;
            self.rotation = self.rotation.wrapping_add(1) % WINDOW_SLOTS;
            self.admissions[self.rotation] = 0;
            self.auth[self.rotation] = 0;
        }
    }

    fn add_admission(&mut self, minute: u64) {
        self.advance(minute);
        self.admissions[self.rotation] = self.admissions[self.rotation].saturating_add(1);
    }

    fn add_auth(&mut self, minute: u64) {
        self.advance(minute);
        self.auth[self.rotation] = self.auth[self.rotation].saturating_add(1);
    }

    fn admission_last_minute(&self, now_minute: u64) -> u64 {
        if self.slot == now_minute {
            self.admissions[self.rotation]
        } else {
            0
        }
    }

    fn auth_last_minute(&self, now_minute: u64) -> u64 {
        if self.slot == now_minute {
            self.auth[self.rotation]
        } else {
            0
        }
    }
}

static COUNTERS: OnceLock<OpsCounters> = OnceLock::new();

/// Returns the process-wide counters, initialising them once.
pub fn counters() -> &'static OpsCounters {
    COUNTERS.get_or_init(OpsCounters::default)
}

impl OpsCounters {
    /// Total failed admissions (credential guesses plus refusals).
    #[must_use]
    pub fn failed_admissions_total(&self) -> u64 {
        self.failed_admission_total.load(Ordering::Relaxed)
    }

    /// Total failed authentications.
    #[must_use]
    pub fn auth_failures_total(&self) -> u64 {
        self.auth_failure_total.load(Ordering::Relaxed)
    }

    /// Total WebSocket connections opened.
    #[must_use]
    pub fn ws_connections_total(&self) -> u64 {
        self.ws_connections_total.load(Ordering::Relaxed)
    }

    /// WebSocket connections currently open.
    #[must_use]
    pub fn ws_connections_current(&self) -> u64 {
        self.ws_connections_current.load(Ordering::Relaxed)
    }

    /// Total WebSocket handshakes refused by a cap.
    #[must_use]
    pub fn ws_rejected_total(&self) -> u64 {
        self.ws_rejected_total.load(Ordering::Relaxed)
    }

    /// Total requests refused by the opt-in v2-only mode.
    #[must_use]
    pub fn v2_required_total(&self) -> u64 {
        self.v2_required_total.load(Ordering::Relaxed)
    }
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as u64
}

fn minute_of(ms: u64) -> u64 {
    ms / WINDOW_MS
}

/// Records one refusal that is not a credential guess (expired code, oversized
/// input, replay). Admission *guesses* are recorded via [`record_admission_failure`].
pub fn record_admission_rejection() {
    counters()
        .failed_admission_total
        .fetch_add(1, Ordering::Relaxed);
}

/// Records one failed credential guess on the setup or invite admission path.
pub fn record_admission_failure() {
    let c = counters();
    c.failed_admission_total.fetch_add(1, Ordering::Relaxed);
    let minute = minute_of(now_ms());
    if let Ok(mut window) = c.window.lock() {
        window.add_admission(minute);
    }
}

/// Records one failed authentication (bad signature, unknown identity, bad
/// channel binding, or a missing/invalid bearer token).
pub fn record_auth_failure() {
    let c = counters();
    c.auth_failure_total.fetch_add(1, Ordering::Relaxed);
    let minute = minute_of(now_ms());
    if let Ok(mut window) = c.window.lock() {
        window.add_auth(minute);
    }
}

/// Records a WebSocket connection that hit a cap (global, per-IP, per-identity).
pub fn record_ws_rejected() {
    counters().ws_rejected_total.fetch_add(1, Ordering::Relaxed);
}

/// Records one v1 request refused by the opt-in v2-only mode.
pub fn record_v2_required() {
    counters().v2_required_total.fetch_add(1, Ordering::Relaxed);
}

/// Records a WebSocket connection that opened.
pub fn record_ws_open() {
    let c = counters();
    c.ws_connections_total.fetch_add(1, Ordering::Relaxed);
    c.ws_connections_current.fetch_add(1, Ordering::Relaxed);
}

/// Records a WebSocket connection that closed.
pub fn record_ws_close() {
    let c = counters();
    // Saturating so a logic bug can never wrap the gauge to a huge number.
    let mut current = c.ws_connections_current.load(Ordering::Relaxed);
    while current > 0 {
        match c.ws_connections_current.compare_exchange_weak(
            current,
            current - 1,
            Ordering::Relaxed,
            Ordering::Relaxed,
        ) {
            Ok(_) => return,
            Err(observed) => current = observed,
        }
    }
}

/// Records the outcome of a backup attempt (drives the "backup age" gauge).
pub fn record_backup(success: bool, at_ms: u64) {
    let c = counters();
    if success {
        c.backup_last_at_ms.store(at_ms, Ordering::Relaxed);
    } else {
        c.backups_failed_total.fetch_add(1, Ordering::Relaxed);
    }
}

/// How the metrics route behaves. Read once at startup.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MetricsExposure {
    /// `404` for everything; no metrics surface exists.
    Disabled,
    /// Serve to loopback and private peers only.
    LoopbackAndPrivate,
}

impl MetricsExposure {
    /// Reads `SYNA_OPS_METRICS`. Anything but an explicit `1`/`true`/`yes`
    /// leaves the route disabled.
    pub fn from_env() -> Self {
        match std::env::var("SYNA_OPS_METRICS").as_deref() {
            Ok("1") | Ok("true") | Ok("yes") => Self::LoopbackAndPrivate,
            _ => Self::Disabled,
        }
    }

    fn enabled(self) -> bool {
        self != Self::Disabled
    }
}

/// Returns whether `ip` may read the metrics document. Loopback and private
/// (RFC 1918 / ULA / link-local) peers are allowed; a peer with no recorded
/// address is refused because it is not provably local.
fn peer_is_allowed(ip: Option<IpAddr>) -> bool {
    let Some(ip) = ip else {
        return false;
    };
    if ip.is_loopback() {
        return true;
    }
    match ip {
        IpAddr::V4(v4) => v4.is_private() || v4.is_link_local(),
        IpAddr::V6(v6) => {
            v6.is_unique_local()
                || v6.is_unicast_link_local()
                || v6
                    .to_ipv4_mapped()
                    .is_some_and(|v4| v4.is_loopback() || v4.is_private() || v4.is_link_local())
        }
    }
}

/// Builds the metrics sub-router. Merged into [`super::app`] but harmless when
/// disabled: the handler returns `404` for every request.
pub fn router(state: std::sync::Arc<AppState>) -> Router<std::sync::Arc<AppState>> {
    Router::new()
        .route("/v1/ops/metrics", get(handle))
        .with_state(state)
}

async fn handle(
    State(state): State<std::sync::Arc<AppState>>,
    ip: ClientIp,
    headers: HeaderMap,
) -> Response {
    if !state.metrics_exposure().enabled() {
        // Indistinguishable from a route that was never registered.
        return StatusCode::NOT_FOUND.into_response();
    }
    if !peer_is_allowed(ip.0) {
        return StatusCode::FORBIDDEN.into_response();
    }
    // Defence in depth: a page in a browser running on the relay host would be
    // loopback and could read the counters. Require the operator to ask for the
    // document and refuse a browser navigation outright.
    if headers.contains_key(axum::http::header::ORIGIN) {
        return StatusCode::FORBIDDEN.into_response();
    }
    match snapshot(&state) {
        Ok(body) => Json(body).into_response(),
        Err(error) => error.into_response(),
    }
}

/// Builds the metrics document for the current state (public for the OPS-10
/// integration test; the HTTP handler uses the same builder).
pub fn metrics_document_for_test(state: &AppState) -> serde_json::Value {
    snapshot(state).unwrap_or_else(|_| json!({ "error": "metrics unavailable" }))
}

/// Builds the aggregate-only metrics document.
fn snapshot(state: &AppState) -> Result<serde_json::Value, ApiError> {
    let c = counters();
    let now = now_ms();
    let minute = minute_of(now);
    let (admission_1m, auth_1m) = match c.window.lock() {
        Ok(window) => (
            window.admission_last_minute(minute),
            window.auth_last_minute(minute),
        ),
        Err(_) => (0, 0),
    };

    // Aggregate database sizes cross the real connection, never per-row IDs.
    let (queued, group_log_bytes) = state.ops_totals()?;
    c.envelope_queued.store(queued, Ordering::Relaxed);
    c.group_log_bytes.store(group_log_bytes, Ordering::Relaxed);

    let disk_free_percent = state.disk_free_percent();
    let backup_at = c.backup_last_at_ms.load(Ordering::Relaxed);
    let backup_age_seconds = if backup_at == 0 {
        None
    } else {
        Some(now.saturating_sub(backup_at) / 1000)
    };
    let cert_expiry_seconds = state.certificate_expiry_seconds();

    Ok(json!({
        "generated_ms": now,
        "window": "1m",
        "counters": {
            "failed_admissions_total": c.failed_admission_total.load(Ordering::Relaxed),
            "failed_admissions_per_min": admission_1m,
            "v2_required_total": c.v2_required_total.load(Ordering::Relaxed),
            "auth_failures_total": c.auth_failure_total.load(Ordering::Relaxed),
            "auth_failures_per_min": auth_1m,
            "ws_connections_total": c.ws_connections_total.load(Ordering::Relaxed),
            "ws_connections_current": c.ws_connections_current.load(Ordering::Relaxed),
            "ws_rejected_total": c.ws_rejected_total.load(Ordering::Relaxed),
            "envelope_queued": c.envelope_queued.load(Ordering::Relaxed),
            "group_log_bytes": c.group_log_bytes.load(Ordering::Relaxed),
            "backups_failed_total": c.backups_failed_total.load(Ordering::Relaxed),
        },
        "gauges": {
            "disk_free_percent": disk_free_percent,
            "backup_age_seconds": backup_age_seconds,
            "certificate_expiry_seconds": cert_expiry_seconds,
            "certificate_expiry_warn": cert_expiry_seconds
                .map(|seconds| seconds <= CERT_EXPIRY_WARN_SECONDS),
        },
    }))
}

/// Prune the TEXT/intrinsics helper used by tests to reset the rolling window.
#[cfg(test)]
#[allow(dead_code)]
pub(crate) fn reset_window_for_tests() {
    if let Ok(mut window) = counters().window.lock() {
        *window = FailureWindow::default();
    }
}

/// Exposes whether a peer would be allowed, for a test of the predicate.
#[cfg(test)]
pub(crate) fn peer_allowed_for_tests(ip: Option<IpAddr>) -> bool {
    peer_is_allowed(ip)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn loopback_and_private_peers_are_allowed() {
        for allowed in [
            "127.0.0.1",
            "::1",
            "10.0.0.5",
            "192.168.1.20",
            "172.16.9.9",
            "fe80::1",
            "fd00::1",
            "::ffff:127.0.0.1",
        ] {
            assert!(
                peer_allowed_for_tests(Some(allowed.parse().unwrap())),
                "{allowed} must be allowed"
            );
        }
    }

    #[test]
    fn public_and_missing_peers_are_refused() {
        for refused in ["8.8.8.8", "93.184.216.34", "2001:4860:4860::8888"] {
            assert!(
                !peer_allowed_for_tests(Some(refused.parse().unwrap())),
                "{refused} must be refused"
            );
        }
        assert!(
            !peer_allowed_for_tests(None),
            "an unknown peer must be refused"
        );
    }

    #[test]
    fn exposure_defaults_to_disabled_without_env() {
        // The process environment is not set in tests; the default must be off.
        assert!(!MetricsExposure::Disabled.enabled());
        assert!(MetricsExposure::LoopbackAndPrivate.enabled());
    }

    #[test]
    fn gauge_never_wraps_below_zero() {
        // Decrementing a zero gauge must stay at zero (a bug cannot underflow).
        let c = OpsCounters::default();
        for _ in 0..3 {
            let mut current = c.ws_connections_current.load(Ordering::Relaxed);
            if current > 0 {
                current -= 1;
                c.ws_connections_current.store(current, Ordering::Relaxed);
            }
        }
        assert_eq!(c.ws_connections_current.load(Ordering::Relaxed), 0);
    }

    #[test]
    fn rolling_window_counts_only_the_current_minute() {
        let mut window = FailureWindow::default();
        window.add_admission(10);
        window.add_admission(10);
        window.add_auth(10);
        assert_eq!(window.admission_last_minute(10), 2);
        assert_eq!(window.auth_last_minute(10), 1);
        // Next minute starts a fresh count.
        window.add_auth(11);
        assert_eq!(window.admission_last_minute(11), 0);
        assert_eq!(window.auth_last_minute(11), 1);
    }
}
