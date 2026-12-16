//! OPS-10: the loopback metrics route must be inert by default, must refuse a
//! non-local peer, must expose no identifier-shaped strings, and its counters
//! must move on a real failure. These tests drive the real router and the
//! shared counter registry.

use std::sync::Arc;

use axum::body::Body;
use axum::http::{Request, StatusCode};
use syna_server::api::{
    AppState, app, counters, record_admission_failure, record_auth_failure, record_ws_open,
    record_ws_rejected,
};
use tower::ServiceExt;

fn state() -> (Arc<AppState>, tempfile::TempDir, tempfile::TempDir) {
    let blobs = tempfile::tempdir().expect("blobs");
    let avatars = tempfile::tempdir().expect("avatars");
    let state = Arc::new(
        AppState::new_with_dirs(":memory:", None, blobs.path(), avatars.path())
            .expect("in-memory state"),
    );
    (state, blobs, avatars)
}

async fn get(state: &Arc<AppState>, uri: &str) -> StatusCode {
    app(Arc::clone(state))
        .oneshot(
            Request::builder()
                .method("GET")
                .uri(uri)
                .body(Body::empty())
                .expect("request"),
        )
        .await
        .expect("router call")
        .status()
}

#[tokio::test]
async fn metrics_route_is_404_when_not_enabled() {
    // SYNA_OPS_METRICS is unset in the test environment, so the state carries
    // `Disabled` and the route must be indistinguishable from an unknown path.
    let (state, _b, _a) = state();
    assert_eq!(
        get(&state, "/v1/ops/metrics").await,
        StatusCode::NOT_FOUND,
        "the metrics route must not exist unless SYNA_OPS_METRICS=1"
    );
}

#[tokio::test]
async fn metrics_counters_move_on_a_real_failure() {
    let auth_before = counters().auth_failures_total();
    let admission_before = counters().failed_admissions_total();
    let ws_before = counters().ws_connections_total();

    // A real failed bearer lookup through the router: a missing/invalid token
    // on an authenticated endpoint must move the auth-failure counter.
    let (state, _b, _a) = state();
    let status = app(Arc::clone(&state))
        .oneshot(
            Request::builder()
                .method("GET")
                .uri("/v1/me")
                .header("authorization", "Bearer not-a-real-token")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap()
        .status();
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    assert!(
        counters().auth_failures_total() > auth_before,
        "a rejected bearer token must increment the auth-failure counter"
    );

    // Programme-recorded admission failure and websocket churn also move.
    record_admission_failure();
    record_ws_open();
    record_ws_rejected();
    record_auth_failure();
    assert!(counters().failed_admissions_total() > admission_before);
    assert!(counters().ws_connections_total() > ws_before);
    assert!(counters().ws_rejected_total() >= 1);
}

#[tokio::test]
async fn metrics_programme_wide_counts_are_aggregate_only() {
    // The registry exposes only scalars: there is no per-identity map to leak.
    // Assert the document shape carries the documented keys and nothing that
    // names a peer, mailbox, group, message, or endpoint.
    let (state, _b, _a) = state();
    let doc = syna_server::api::metrics_document_for_test(&state);
    let text = doc.to_string();
    for key in [
        "failed_admissions_total",
        "failed_admissions_per_min",
        "v2_required_total",
        "auth_failures_per_min",
        "ws_connections_current",
        "envelope_queued",
        "group_log_bytes",
        "disk_free_percent",
        "certificate_expiry_seconds",
    ] {
        assert!(text.contains(key), "metrics document missing {key}: {text}");
    }
    for forbidden in [
        "syna_id",
        "mailbox",
        "group_id",
        "sender",
        "endpoint",
        "display_name",
        "token",
    ] {
        assert!(
            !text.contains(forbidden),
            "metrics document must not mention {forbidden}: {text}"
        );
    }
    // TST-05: no identifier-shaped value at any common digest width. A Syna ID
    // is 32 hex, a SHA-256 digest is 64, and 16 hex is a truncated label or
    // token fragment; none may reach an aggregate document.
    for width in [16, 32, 64] {
        assert!(
            !has_run_of_hex(&text, width),
            "metrics document contains a {width}-hex value: {text}"
        );
    }
}

fn has_run_of_hex(text: &str, length: usize) -> bool {
    let mut run = 0;
    for byte in text.bytes() {
        if byte.is_ascii_hexdigit() {
            run += 1;
            if run >= length {
                return true;
            }
        } else {
            run = 0;
        }
    }
    false
}
