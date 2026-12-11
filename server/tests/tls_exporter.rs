//! Differential tests: the Rust TLS client against the real relay (SRV-01).
//!
//! `tls_hardening.rs` drives rustls in memory. This file goes one step further
//! and connects the `syna_core::transport::TlsTransport` client to:
//!
//! * a real `tls::server_config` built from generated relay material, proving
//!   the exporter is equal on both ends of an actual loopback connection;
//! * the real relay router served by `axum_server` over that same TLS config,
//!   proving the hand-written HTTP/1.1 client speaks to the shipping API;
//! * a mismatched pin, proving the relay's certificate cannot be replaced by
//!   another self-signed certificate.
//!
//! It does not prove relay-side exporter verification: the router never sees
//! the TLS session, so SRV-01 stays `implemented`, not `verified`.

use std::sync::Arc;

use axum_server::tls_rustls::RustlsConfig;
use serde_json::Value;
use syna_core::transport::{EXPORTER_LABEL, TlsTransport, TransportError};
use syna_server::api::{AppState, app};
use syna_server::tls;
use tempfile::TempDir;
use tokio::net::TcpListener;
use tokio_rustls::TlsAcceptor;

const CONTEXT: [u8; 32] = [0x91; 32];

struct Relay {
    _directory: TempDir,
    material: tls::TlsMaterial,
}

fn relay() -> Relay {
    let directory = tempfile::tempdir().expect("temporary relay directory");
    let material = tls::ensure(&directory.path().join("tls")).expect("relay TLS material");
    Relay {
        _directory: directory,
        material,
    }
}

/// Derives the exporter from the server side of a real handshake using the
/// relay's own `server_config`.
async fn server_exporter(material: &tls::TlsMaterial) -> [u8; 32] {
    let listener = TcpListener::bind("127.0.0.1:0").await.expect("bind");
    let address = listener.local_addr().expect("local address");
    let config = Arc::new(tls::server_config(material).expect("relay server config"));
    let (sender, receiver) = tokio::sync::oneshot::channel();

    tokio::spawn(async move {
        let (tcp, _) = listener.accept().await.expect("accept TCP");
        let stream = TlsAcceptor::from(config)
            .accept(tcp)
            .await
            .expect("TLS handshake");
        let exporter: [u8; 32] = stream
            .get_ref()
            .1
            .export_keying_material([0_u8; 32], EXPORTER_LABEL, Some(&CONTEXT))
            .expect("server exporter");
        sender.send(exporter).expect("send exporter");
        tokio::time::sleep(std::time::Duration::from_millis(200)).await;
    });

    let client = TlsTransport::connect("localhost", address.port(), material.fingerprint)
        .await
        .expect("Rust client connects to the relay config");
    assert_eq!(
        client.negotiated_group().as_deref(),
        Some("X25519MLKEM768"),
        "the relay must keep offering the hybrid group first"
    );
    let client_exporter = client.exporter(&CONTEXT).expect("client exporter");
    let server_exporter = receiver.await.expect("server exporter result");
    assert_eq!(
        client_exporter, server_exporter,
        "the exporter must match across the relay's real TLS configuration"
    );
    client_exporter
}

#[tokio::test]
async fn relay_tls_config_exports_the_same_keying_material_on_both_ends() {
    let relay = relay();
    let exporter = server_exporter(&relay.material).await;
    assert_ne!(exporter, [0_u8; 32]);
    assert_ne!(exporter, relay.material.fingerprint);
}

#[tokio::test]
async fn a_mitm_certificate_is_rejected_before_http() {
    let pinned = relay();
    let other = relay();
    assert_ne!(pinned.material.fingerprint, other.material.fingerprint);

    // Serve `other`'s certificate but pin `pinned`'s: this is the MITM shape at
    // the relay's own TLS configuration level.
    let listener = TcpListener::bind("127.0.0.1:0").await.expect("bind");
    let address = listener.local_addr().expect("local address");
    let config = Arc::new(tls::server_config(&other.material).expect("other config"));
    tokio::spawn(async move {
        let (tcp, _) = listener.accept().await.expect("accept TCP");
        let _ = TlsAcceptor::from(config).accept(tcp).await;
    });

    let error = TlsTransport::connect("localhost", address.port(), pinned.material.fingerprint)
        .await
        .expect_err("a different certificate must be rejected");
    assert!(
        matches!(error, TransportError::PinMismatch),
        "expected a pin mismatch, got {error:?}"
    );
}

#[tokio::test]
async fn rust_http_client_reaches_the_real_relay_router_over_tls() {
    let relay = relay();
    let directory = tempfile::tempdir().expect("temporary database directory");
    let database = directory.path().join("syna.db");
    let state = Arc::new(
        AppState::new_with_dirs(
            database.to_str().expect("database path"),
            Some(relay.material.fingerprint),
            directory.path().join("blobs"),
            directory.path().join("avatars"),
        )
        .expect("relay state"),
    );

    let listener = std::net::TcpListener::bind("127.0.0.1:0").expect("bind");
    let address = listener.local_addr().expect("local address");
    let config = Arc::new(tls::server_config(&relay.material).expect("relay server config"));
    let server = axum_server::from_tcp_rustls(listener, RustlsConfig::from_config(config))
        .expect("TLS server")
        .serve(app(state).into_make_service());
    let server = tokio::spawn(server);

    let mut client = TlsTransport::connect("localhost", address.port(), relay.material.fingerprint)
        .await
        .expect("Rust client connects");
    assert_eq!(client.protocol_version().as_deref(), Some("TLSv1_3"));
    assert_eq!(client.negotiated_group().as_deref(), Some("X25519MLKEM768"));

    let response = client.get("/v1/server").await.expect("GET /v1/server");
    assert_eq!(response.status, 200);
    let body: Value = serde_json::from_slice(&response.body).expect("JSON challenge");
    let nonce = body["nonce"].as_str().expect("server nonce");
    assert_eq!(nonce.len(), 64, "the nonce is 32 bytes of hex");

    // The exporter is bound to the challenge, and the same connection can be
    // reused for the authenticated request that carries it.
    let exporter = client.exporter(&CONTEXT).expect("exporter");
    assert_ne!(exporter, [0_u8; 32]);

    server.abort();
}

#[tokio::test]
async fn the_relay_still_exposes_the_shared_kx_order() {
    assert_eq!(
        tls::KX_GROUP_ORDER,
        ["x25519mlkem768", "x25519", "secp256r1"]
    );
}
