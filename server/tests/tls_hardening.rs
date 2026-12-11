//! TLS hardening checks for SRV-02.
//!
//! These assert the *negotiated* behaviour of the server configuration that
//! `tls::server_config` builds, without editing `tls.rs` (owned by the supply
//! chain workstream). They drive a real in-memory rustls handshake:
//!
//! * a client that offers only TLS 1.2 cannot complete a handshake — the
//!   server is TLS 1.3-only;
//! * a TLS 1.3 client completes and the negotiated key-exchange group is
//!   visible (so PQ-08 can report it later);
//! * early data (0-RTT) is disabled on the server config, so resumption can
//!   never carry authentication;
//! * the certificate pin the API publishes is the SHA-256 of the exact DER the
//!   server presents (pinning consistency between pin and transport).
//!
//! A full server-side pinning test (client rejects a wrong pin) is covered by
//! `api::tests::auth_rejects_wrong_tls_channel_binding`; the protocol-version
//! and 0-RTT properties have no router-visible surface, hence this module.

use rustls::pki_types::pem::PemObject;
use std::io::{Read, Write};
use std::sync::Arc;

use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::pki_types::{CertificateDer, ServerName, UnixTime};
use rustls::{ClientConfig, ClientConnection, DigitallySignedStruct, ServerConfig};
use rustls::{ServerConnection, SignatureScheme};
use syna_core::crypto::sha256;
use syna_server::tls;

/// Accepts any certificate. Used only to drive the handshake so the test can
/// observe the negotiated protocol version and key-exchange group; pinning is
/// verified separately against the DER bytes.
#[derive(Debug)]
struct AcceptAnyCert {
    schemes: Vec<SignatureScheme>,
}

impl ServerCertVerifier for AcceptAnyCert {
    fn verify_server_cert(
        &self,
        _end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _server_name: &ServerName<'_>,
        _ocsp_response: &[u8],
        _now: UnixTime,
    ) -> Result<ServerCertVerified, rustls::Error> {
        Ok(ServerCertVerified::assertion())
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls12_signature(
            message,
            cert,
            dss,
            &rustls::crypto::aws_lc_rs::default_provider().signature_verification_algorithms,
        )
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls13_signature(
            message,
            cert,
            dss,
            &rustls::crypto::aws_lc_rs::default_provider().signature_verification_algorithms,
        )
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.schemes.clone()
    }
}

fn server_config() -> (
    ServerConfig,
    [u8; 32],
    std::path::PathBuf,
    tempfile::TempDir,
) {
    let dir = tempfile::tempdir().expect("tls tempdir");
    let material = tls::ensure(dir.path()).expect("tls material");
    let config = tls::server_config(&material).expect("server config");
    (config, material.fingerprint, material.certificate, dir)
}

fn client_connection(versions: &[&'static rustls::SupportedProtocolVersion]) -> ClientConnection {
    // Use the aws-lc-rs provider so both ends agree on algorithms.
    let provider = rustls::crypto::aws_lc_rs::default_provider();
    let verifier = Arc::new(AcceptAnyCert {
        schemes: provider
            .signature_verification_algorithms
            .supported_schemes(),
    });
    let client_config = ClientConfig::builder_with_provider(Arc::new(provider))
        .with_protocol_versions(versions)
        .expect("client versions")
        .dangerous()
        .with_custom_certificate_verifier(verifier)
        .with_no_client_auth();
    ClientConnection::new(
        Arc::new(client_config),
        ServerName::try_from("localhost").unwrap(),
    )
    .expect("client connection")
}

/// Drives a rustls handshake to completion over in-memory buffers.
///
/// Returns the negotiated group name when both ends finish handshaking, or the
/// first rustls error either side produced (a TLS 1.2-only client should fail
/// on the server with a protocol-version alert).
fn handshake(
    client: &mut ClientConnection,
    server: &mut ServerConnection,
) -> Result<Option<String>, rustls::Error> {
    for _ in 0..16 {
        let mut to_server = Vec::new();
        client.write_tls(&mut to_server).expect("client write");
        if !to_server.is_empty() {
            server
                .read_tls(&mut to_server.as_slice())
                .expect("server read");
            server.process_new_packets()?;
        }

        let mut to_client = Vec::new();
        server.write_tls(&mut to_client).expect("server write");
        if !to_client.is_empty() {
            client
                .read_tls(&mut to_client.as_slice())
                .expect("client read");
            client.process_new_packets()?;
        }

        if !client.is_handshaking() && !server.is_handshaking() {
            return Ok(client
                .negotiated_key_exchange_group()
                .map(|g| format!("{:?}", g.name())));
        }
    }
    panic!("handshake did not converge");
}

fn server_connection(config: ServerConfig) -> ServerConnection {
    ServerConnection::new(Arc::new(config)).expect("server connection")
}

#[test]
fn server_rejects_a_tls12_only_client() {
    let (config, _, _, _dir) = server_config();
    let mut server = server_connection(config);
    let mut client = client_connection(&[&rustls::version::TLS12]);
    let outcome = handshake(&mut client, &mut server);
    assert!(
        outcome.is_err(),
        "a TLS 1.2-only client must not complete a handshake against a TLS 1.3-only server"
    );
}

#[test]
fn server_accepts_tls13_and_exposes_the_negotiated_group() {
    let (config, _, _, _dir) = server_config();
    let mut server = server_connection(config);
    let mut client = client_connection(&[&rustls::version::TLS13]);
    let group = handshake(&mut client, &mut server).expect("TLS 1.3 handshake should succeed");
    assert!(
        group.is_some(),
        "the negotiated key-exchange group must stay visible for PQ-08"
    );
    assert_eq!(
        client.protocol_version(),
        Some(rustls::ProtocolVersion::TLSv1_3)
    );
}

/// TST-03 downgrade attempt: a client that offers TLS 1.2 *and* TLS 1.3 must
/// negotiate 1.3, never fall back to 1.2, even though the server would reject
/// a 1.2-only client outright.
#[test]
fn mixed_version_client_negotiates_tls13_instead_of_downgrading() {
    let (config, _, _, _dir) = server_config();
    let mut server = server_connection(config);
    let mut client = client_connection(&[&rustls::version::TLS12, &rustls::version::TLS13]);
    let group =
        handshake(&mut client, &mut server).expect("mixed-version handshake should succeed");
    assert!(group.is_some());
    assert_eq!(
        client.protocol_version(),
        Some(rustls::ProtocolVersion::TLSv1_3),
        "a mixed TLS 1.2/1.3 client must not be downgraded to TLS 1.2"
    );
}

#[test]
fn server_config_disables_zero_rtt_early_data() {
    let (config, _, _, _dir) = server_config();
    assert_eq!(
        config.max_early_data_size, 0,
        "0-RTT early data must be disabled so resumption cannot carry authentication"
    );
}

#[test]
fn published_fingerprint_matches_the_served_certificate() {
    let (_config, fingerprint, certificate_path, _dir) = server_config();
    let first = rustls::pki_types::CertificateDer::pem_file_iter(&certificate_path)
        .expect("open cert PEM")
        .next()
        .expect("one certificate")
        .expect("valid cert DER");
    // Independent recomputation: the pin the API publishes must be the SHA-256
    // of the exact certificate DER the TLS handshake presents.
    assert_eq!(
        sha256(first.as_ref()),
        fingerprint,
        "certificate pin must equal SHA-256 of the served certificate DER"
    );
}

/// Sanity: the client config itself must accept at least one read, proving the
/// in-memory driver above is exercising the real handshake rather than a stub.
#[test]
fn tls13_handshake_can_exchange_application_data() {
    let (config, _, _, _dir) = server_config();
    let mut server = server_connection(config);
    let mut client = client_connection(&[&rustls::version::TLS13]);
    handshake(&mut client, &mut server).expect("handshake");

    // Client writes application data; server reads it through rustls.
    let mut tls_out = Vec::new();
    client.writer().write_all(b"ping").expect("write plaintext");
    client.write_tls(&mut tls_out).expect("encrypt");
    server
        .read_tls(&mut tls_out.as_slice())
        .expect("server read");
    server.process_new_packets().expect("process");
    let mut plaintext = [0_u8; 4];
    server.reader().read_exact(&mut plaintext).expect("read");
    assert_eq!(&plaintext, b"ping");
}
