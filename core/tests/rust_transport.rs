//! Differential tests for the Rust TLS transport (ADR 0005 stage 2, SRV-01).
//!
//! These run only with `--features rust-transport`. They prove, over real
//! loopback sockets and a real rustls server configured with the relay's
//! key-exchange order:
//!
//! * the client negotiates `X25519MLKEM768` and TLS 1.3;
//! * the exporter the client reads equals the exporter the server derives from
//!   the same connection;
//! * a wrong pin is rejected before any HTTP request reaches the server;
//! * a MITM server presenting a different certificate is rejected;
//! * `GET` and `POST` keep one connection (and therefore one exporter) open.

#![cfg(feature = "rust-transport")]

use std::sync::Arc;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::Duration;

use rustls::ServerConfig;
use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer};
use syna_core::crypto::sha256;
use syna_core::transport::{
    EXPORTER_LABEL, HttpResponse, TlsTransport, TransportError, crypto_provider,
};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio_rustls::TlsAcceptor;
use tokio_rustls::server::TlsStream;

const CONTEXT: [u8; 32] = [0x5a; 32];

struct Material {
    certificate: CertificateDer<'static>,
    key: PrivateKeyDer<'static>,
    pin: [u8; 32],
}

fn material() -> Material {
    let key = rcgen::KeyPair::generate().expect("generate TLS key");
    let params =
        rcgen::CertificateParams::new(vec!["localhost".to_owned()]).expect("certificate params");
    let certificate = params.self_signed(&key).expect("self-signed certificate");
    let der = certificate.der().clone();
    let pin = sha256(der.as_ref());
    Material {
        certificate: der,
        key: PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(key.serialize_der())),
        pin,
    }
}

fn server_config(material: &Material) -> Arc<ServerConfig> {
    Arc::new(
        ServerConfig::builder_with_provider(Arc::new(crypto_provider()))
            .with_protocol_versions(&[&rustls::version::TLS13])
            .expect("TLS 1.3 only")
            .with_no_client_auth()
            .with_single_cert(vec![material.certificate.clone()], material.key.clone_key())
            .expect("server certificate"),
    )
}

async fn accept(listener: TcpListener, config: Arc<ServerConfig>) -> TlsStream<TcpStream> {
    let (tcp, _) = listener.accept().await.expect("accept TCP");
    TlsAcceptor::from(config)
        .accept(tcp)
        .await
        .expect("TLS handshake")
}

async fn read_request(stream: &mut TlsStream<TcpStream>) -> (String, Vec<u8>) {
    let mut buffer = Vec::new();
    loop {
        if let Some(position) = buffer.windows(4).position(|window| window == b"\r\n\r\n") {
            let head = String::from_utf8(buffer[..position].to_vec()).expect("UTF-8 request head");
            let mut body = buffer[position + 4..].to_vec();
            let length = head
                .lines()
                .find_map(|line| line.strip_prefix("Content-Length: "))
                .map_or(0, |value| value.parse::<usize>().expect("content length"));
            while body.len() < length {
                let mut chunk = [0_u8; 1024];
                let read = stream.read(&mut chunk).await.expect("request body");
                assert!(read > 0, "connection closed in request body");
                body.extend_from_slice(&chunk[..read]);
            }
            body.truncate(length);
            return (head, body);
        }
        let mut chunk = [0_u8; 1024];
        let read = stream.read(&mut chunk).await.expect("request head");
        assert!(read > 0, "connection closed before request head");
        buffer.extend_from_slice(&chunk[..read]);
    }
}

async fn write_json(stream: &mut TlsStream<TcpStream>, body: &str) {
    let response = format!(
        "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: keep-alive\r\n\r\n{body}",
        body.len()
    );
    stream
        .write_all(response.as_bytes())
        .await
        .expect("write response");
    stream.flush().await.expect("flush response");
}

#[tokio::test]
async fn client_and_server_derive_the_same_exporter_and_negotiate_mlkem() {
    let material = material();
    let pin = material.pin;
    let config = server_config(&material);
    let listener = TcpListener::bind("127.0.0.1:0").await.expect("bind");
    let address = listener.local_addr().expect("local address");
    let (sender, receiver) = tokio::sync::oneshot::channel();

    let server = tokio::spawn(async move {
        let stream = accept(listener, config).await;
        let exporter: [u8; 32] = stream
            .get_ref()
            .1
            .export_keying_material([0_u8; 32], EXPORTER_LABEL, Some(&CONTEXT))
            .expect("server exporter");
        sender.send(exporter).expect("send server exporter");
        tokio::time::sleep(Duration::from_millis(200)).await;
        let _ = stream;
    });

    let client = TlsTransport::connect("localhost", address.port(), pin)
        .await
        .expect("client connects");
    assert_eq!(
        client.protocol_version().as_deref(),
        Some("TLSv1_3"),
        "the Rust client must be TLS 1.3 only"
    );
    assert_eq!(
        client.negotiated_group().as_deref(),
        Some("X25519MLKEM768"),
        "the Rust client must prefer the hybrid group"
    );

    let client_exporter = client.exporter(&CONTEXT).expect("client exporter");
    let server_exporter = receiver.await.expect("server exporter result");
    assert_eq!(
        client_exporter, server_exporter,
        "the exporter must be identical on both ends of the TLS channel"
    );
    assert_ne!(
        client_exporter, pin,
        "the auth binding must be the per-connection exporter, not the certificate pin"
    );
    assert_ne!(client_exporter, [0_u8; 32]);

    server.await.expect("server task");
}

#[tokio::test]
async fn get_and_post_share_one_connection_and_one_exporter() {
    let material = material();
    let pin = material.pin;
    let config = server_config(&material);
    let listener = TcpListener::bind("127.0.0.1:0").await.expect("bind");
    let address = listener.local_addr().expect("local address");
    let requests = Arc::new(AtomicUsize::new(0));
    let seen = Arc::clone(&requests);

    let server = tokio::spawn(async move {
        let mut stream = accept(listener, config).await;
        let exporter_before: [u8; 32] = stream
            .get_ref()
            .1
            .export_keying_material([0_u8; 32], EXPORTER_LABEL, Some(&CONTEXT))
            .expect("server exporter");

        let (head, _) = read_request(&mut stream).await;
        assert!(head.starts_with("GET /v1/server HTTP/1.1"), "{head}");
        seen.fetch_add(1, Ordering::SeqCst);
        write_json(&mut stream, "{\"nonce\":\"00\"}").await;

        let (head, body) = read_request(&mut stream).await;
        assert!(head.starts_with("POST /v1/auth HTTP/1.1"), "{head}");
        assert_eq!(body, br#"{"client_nonce":"42"}"#);
        seen.fetch_add(1, Ordering::SeqCst);
        write_json(&mut stream, "{\"token\":\"t\"}").await;

        let exporter_after: [u8; 32] = stream
            .get_ref()
            .1
            .export_keying_material([0_u8; 32], EXPORTER_LABEL, Some(&CONTEXT))
            .expect("server exporter");
        assert_eq!(exporter_before, exporter_after);
    });

    let mut client = TlsTransport::connect("localhost", address.port(), pin)
        .await
        .expect("client connects");

    let before = client.exporter(&CONTEXT).expect("client exporter");
    let response = client.get("/v1/server").await.expect("GET /v1/server");
    assert_eq!(
        response,
        HttpResponse {
            status: 200,
            body: br#"{"nonce":"00"}"#.to_vec(),
        }
    );

    let response = client
        .post_json("/v1/auth", br#"{"client_nonce":"42"}"#)
        .await
        .expect("POST /v1/auth");
    assert_eq!(response.status, 200);
    assert_eq!(response.body, br#"{"token":"t"}"#);
    assert_eq!(
        before,
        client.exporter(&CONTEXT).expect("client exporter"),
        "the exporter must stay stable across requests on one connection"
    );
    assert_eq!(requests.load(Ordering::SeqCst), 2);

    server.await.expect("server task");
}

/// A server that reports whether it completed a handshake and whether it saw
/// any HTTP request. A rejected pin must produce neither.
async fn counting_server(
    listener: TcpListener,
    config: Arc<ServerConfig>,
) -> (Arc<AtomicUsize>, Arc<AtomicUsize>) {
    let handshakes = Arc::new(AtomicUsize::new(0));
    let requests = Arc::new(AtomicUsize::new(0));
    let handshakes_task = Arc::clone(&handshakes);
    let requests_task = Arc::clone(&requests);
    tokio::spawn(async move {
        let (tcp, _) = listener.accept().await.expect("accept TCP");
        let Ok(mut stream) = TlsAcceptor::from(config).accept(tcp).await else {
            return;
        };
        handshakes_task.fetch_add(1, Ordering::SeqCst);
        let mut probe = [0_u8; 1];
        if stream.read(&mut probe).await.unwrap_or(0) > 0 {
            requests_task.fetch_add(1, Ordering::SeqCst);
        }
    });
    (handshakes, requests)
}

#[tokio::test]
async fn a_wrong_pin_fails_before_any_http_request() {
    let material = material();
    let listener = TcpListener::bind("127.0.0.1:0").await.expect("bind");
    let address = listener.local_addr().expect("local address");
    let (handshakes, requests) = counting_server(listener, server_config(&material)).await;

    let error = TlsTransport::connect("localhost", address.port(), [0xee_u8; 32])
        .await
        .expect_err("a wrong pin must fail");
    assert!(
        matches!(error, TransportError::PinMismatch),
        "expected a pin mismatch, got {error:?}"
    );

    // Give the server task time to observe the aborted handshake if it can.
    tokio::time::sleep(Duration::from_millis(100)).await;
    assert_eq!(
        handshakes.load(Ordering::SeqCst),
        0,
        "a failed pin check must not complete a TLS handshake"
    );
    assert_eq!(
        requests.load(Ordering::SeqCst),
        0,
        "a failed pin check must not reach the HTTP layer"
    );
}

#[tokio::test]
async fn a_mitm_server_with_a_different_certificate_is_rejected() {
    // The client pins the relay certificate, but connects to a MITM that
    // terminates TLS with its own certificate.
    let relay = material();
    let mitm = material();
    let listener = TcpListener::bind("127.0.0.1:0").await.expect("bind");
    let address = listener.local_addr().expect("local address");
    let (handshakes, requests) = counting_server(listener, server_config(&mitm)).await;

    let error = TlsTransport::connect("localhost", address.port(), relay.pin)
        .await
        .expect_err("a MITM certificate must fail");
    assert!(
        matches!(error, TransportError::PinMismatch),
        "expected a pin mismatch, got {error:?}"
    );

    tokio::time::sleep(Duration::from_millis(100)).await;
    assert_eq!(handshakes.load(Ordering::SeqCst), 0);
    assert_eq!(requests.load(Ordering::SeqCst), 0);
}
