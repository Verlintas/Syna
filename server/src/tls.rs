//! TLS certificate generation, fingerprinting, and server configuration.
//!
//! Syna uses a self-signed TLS certificate generated on the server. Clients pin
//! the SHA-256 fingerprint out of band; the signed server hello binds that
//! fingerprint to the server's Ed25519 identity.
//!
//! The server is TLS 1.3 only and prefers the post-quantum hybrid key exchange
//! `X25519MLKEM768` (draft-ietf-tls-ecdhe-mlkem), falling back to `X25519` and
//! then `P-256`. Hybrid key exchange protects the TLS handshake from recorded-
//! now-decrypt-later attacks; it says nothing about the end-to-end encrypted
//! Syna payload, which keeps its own (currently classical) key schedule.

use rcgen::{CertificateParams, DistinguishedName, DnType, KeyPair};
use rustls::crypto::aws_lc_rs;
use rustls::pki_types::pem::PemObject;
use rustls::pki_types::{CertificateDer, PrivateKeyDer};
use std::error::Error;
use std::fs;
use std::path::{Path, PathBuf};
use syna_core::crypto::sha256;

/// Server key-exchange offer order, most preferred first.
///
/// `X25519MLKEM768` is first so a hybrid-capable client always negotiates it.
/// `X25519` and `P-256` remain for clients (including older Android OkHttp /
/// Conscrypt stacks) that do not offer the hybrid group. Excluding `P-384`
/// keeps the offer list small and predictable.
pub const KX_GROUP_ORDER: [&str; 3] = ["x25519mlkem768", "x25519", "secp256r1"];

/// Paths and fingerprint for the server TLS certificate.
#[derive(Clone, Debug)]
pub struct TlsMaterial {
    /// PEM certificate path.
    pub certificate: PathBuf,
    /// PEM private-key path.
    pub private_key: PathBuf,
    /// SHA-256 of the certificate DER.
    pub fingerprint: [u8; 32],
}

/// Builds the aws-lc-rs crypto provider with Syna's key-exchange order.
///
/// Everything else (cipher suites, signature algorithms, RNG) is the rustls
/// aws-lc-rs default; only `kx_groups` is overridden.
pub fn crypto_provider() -> rustls::crypto::CryptoProvider {
    let mut provider = aws_lc_rs::default_provider();
    provider.kx_groups = vec![
        aws_lc_rs::kx_group::X25519MLKEM768,
        aws_lc_rs::kx_group::X25519,
        aws_lc_rs::kx_group::SECP256R1,
    ];
    provider
}

/// Builds a TLS 1.3-only rustls server configuration from the persisted PEM files.
pub fn server_config(
    material: &TlsMaterial,
) -> Result<rustls::ServerConfig, Box<dyn Error + Send + Sync>> {
    let certificates = read_certificates(&material.certificate)?;
    if certificates.is_empty() {
        return Err("TLS certificate file contains no certificates".into());
    }
    let private_key = read_private_key(&material.private_key)?;
    let config =
        rustls::ServerConfig::builder_with_provider(std::sync::Arc::new(crypto_provider()))
            .with_protocol_versions(&[&rustls::version::TLS13])?
            .with_no_client_auth()
            .with_single_cert(certificates, private_key)?;
    Ok(config)
}

/// One-line description of the configured key-exchange offer, for startup logs.
pub fn kx_offer_summary() -> String {
    KX_GROUP_ORDER.join(" > ")
}

// PEM parsing lives here, and only here. `rustls-pki-types` replaced the
// unmaintained `rustls-pemfile` crate (RUSTSEC-2025-0134); keep every PEM read
// in this module so a future format change stays a single-file edit.

/// Reads every certificate in a PEM file, rejecting malformed sections.
fn read_certificates(
    path: &Path,
) -> Result<Vec<CertificateDer<'static>>, Box<dyn Error + Send + Sync>> {
    Ok(CertificateDer::pem_file_iter(path)?.collect::<Result<Vec<_>, _>>()?)
}

/// Reads the first supported private key in a PEM file.
fn read_private_key(path: &Path) -> Result<PrivateKeyDer<'static>, Box<dyn Error + Send + Sync>> {
    PrivateKeyDer::from_pem_file(path).map_err(|error| {
        format!(
            "TLS private-key file {} is unreadable: {error}",
            path.display()
        )
        .into()
    })
}

/// Loads or creates `cert.pem` and `key.pem` under `directory`.
pub fn ensure(directory: &Path) -> Result<TlsMaterial, Box<dyn Error + Send + Sync>> {
    create_private_directory(directory)?;
    let certificate = directory.join("cert.pem");
    let private_key = directory.join("key.pem");
    if !certificate.exists() || !private_key.exists() {
        generate(directory, &certificate, &private_key)?;
    }
    // Re-apply permissions on loaded material: an older build or an operator
    // copy may have left the TLS key group/world readable.
    restrict_file_permissions(&certificate)?;
    restrict_file_permissions(&private_key)?;
    let fingerprint = fingerprint_from_pem(&certificate)?;
    Ok(TlsMaterial {
        certificate,
        private_key,
        fingerprint,
    })
}

fn generate(
    directory: &Path,
    certificate: &Path,
    private_key: &Path,
) -> Result<(), Box<dyn Error + Send + Sync>> {
    create_private_directory(directory)?;
    let key = KeyPair::generate()?;
    let mut params = CertificateParams::new(vec!["localhost".to_owned(), "127.0.0.1".to_owned()])?;
    let mut name = DistinguishedName::new();
    name.push(DnType::CommonName, "Syna Relay");
    params.distinguished_name = name;
    let generated = params.self_signed(&key)?;
    fs::write(certificate, generated.pem())?;
    fs::write(private_key, key.serialize_pem())?;
    restrict_file_permissions(certificate)?;
    restrict_file_permissions(private_key)?;
    Ok(())
}

#[cfg(unix)]
fn create_private_directory(directory: &Path) -> Result<(), Box<dyn Error + Send + Sync>> {
    use std::os::unix::fs::{DirBuilderExt, PermissionsExt};
    let mut builder = fs::DirBuilder::new();
    builder.recursive(true).mode(0o700);
    builder.create(directory)?;
    fs::set_permissions(directory, fs::Permissions::from_mode(0o700))?;
    Ok(())
}

#[cfg(not(unix))]
fn create_private_directory(directory: &Path) -> Result<(), Box<dyn Error + Send + Sync>> {
    fs::create_dir_all(directory)?;
    Ok(())
}

#[cfg(unix)]
fn restrict_file_permissions(path: &Path) -> Result<(), Box<dyn Error + Send + Sync>> {
    use std::os::unix::fs::PermissionsExt;
    let mut permissions = fs::metadata(path)?.permissions();
    permissions.set_mode(0o600);
    fs::set_permissions(path, permissions)?;
    Ok(())
}

#[cfg(not(unix))]
fn restrict_file_permissions(_path: &Path) -> Result<(), Box<dyn Error + Send + Sync>> {
    Ok(())
}

fn fingerprint_from_pem(path: &Path) -> Result<[u8; 32], Box<dyn Error + Send + Sync>> {
    let certificate = read_certificates(path)?
        .into_iter()
        .next()
        .ok_or("TLS certificate PEM contains no certificate")?;
    Ok(sha256(certificate.as_ref()))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::{TcpListener, TcpStream};
    use std::sync::Arc;

    fn temp_directory(label: &str) -> PathBuf {
        std::env::temp_dir().join(format!("syna-tls-{}-{label}", std::process::id()))
    }

    #[test]
    fn material_is_stable_across_loads() {
        let directory = temp_directory("stable");
        let _ = fs::remove_dir_all(&directory);
        let first = ensure(&directory).unwrap();
        let second = ensure(&directory).unwrap();
        assert_eq!(first.fingerprint, second.fingerprint);
        assert!(first.certificate.exists());
        assert!(first.private_key.exists());
        let _ = fs::remove_dir_all(&directory);
    }

    #[test]
    fn pem_material_loads_into_a_server_config() {
        let directory = temp_directory("server-config");
        let _ = fs::remove_dir_all(&directory);
        let material = ensure(&directory).unwrap();
        let config = server_config(&material).unwrap();
        assert_eq!(
            config.crypto_provider().kx_groups.len(),
            KX_GROUP_ORDER.len()
        );
        assert_eq!(kx_offer_summary(), "x25519mlkem768 > x25519 > secp256r1");
        let _ = fs::remove_dir_all(&directory);
    }

    #[test]
    fn kx_offer_prefers_hybrid_mlkem768_then_x25519_then_p256() {
        let provider = crypto_provider();
        let names: Vec<_> = provider
            .kx_groups
            .iter()
            .map(|group| format!("{:?}", group.name()))
            .collect();
        assert_eq!(
            names,
            vec!["X25519MLKEM768", "X25519", "secp256r1"],
            "configured key-exchange offer order changed; update docs/transport.md"
        );
    }

    #[test]
    fn server_negotiates_tls13_and_hybrid_with_a_hybrid_client() {
        let directory = temp_directory("tls13-hybrid");
        let _ = fs::remove_dir_all(&directory);
        let material = ensure(&directory).unwrap();
        let config = server_config(&material).unwrap();
        let mut client_provider = aws_lc_rs::default_provider();
        client_provider.kx_groups = vec![aws_lc_rs::kx_group::X25519MLKEM768];
        let (group, version) = handshake(&config, client_provider);
        assert_eq!(version, Some(rustls::ProtocolVersion::TLSv1_3));
        assert_eq!(format!("{group:?}"), "X25519MLKEM768");
        let _ = fs::remove_dir_all(&directory);
    }

    #[test]
    fn classical_client_falls_back_without_breaking_tls13() {
        let directory = temp_directory("classical-fallback");
        let _ = fs::remove_dir_all(&directory);
        let material = ensure(&directory).unwrap();
        let config = server_config(&material).unwrap();
        let mut client_provider = aws_lc_rs::default_provider();
        client_provider.kx_groups = vec![aws_lc_rs::kx_group::X25519];
        let (group, version) = handshake(&config, client_provider);
        assert_eq!(version, Some(rustls::ProtocolVersion::TLSv1_3));
        assert_eq!(format!("{group:?}"), "X25519");
        let _ = fs::remove_dir_all(&directory);
    }

    /// Accepts the self-signed certificate and verifies signatures with the
    /// provider's real algorithm table. Test-only: Syna clients pin the
    /// certificate fingerprint out of band instead of trusting a CA.
    #[derive(Debug)]
    struct AcceptSelfSigned(Arc<rustls::crypto::CryptoProvider>);

    impl rustls::client::danger::ServerCertVerifier for AcceptSelfSigned {
        fn verify_server_cert(
            &self,
            _end_entity: &CertificateDer<'_>,
            _intermediates: &[CertificateDer<'_>],
            _server_name: &rustls::pki_types::ServerName<'_>,
            _ocsp_response: &[u8],
            _now: rustls::pki_types::UnixTime,
        ) -> Result<rustls::client::danger::ServerCertVerified, rustls::Error> {
            Ok(rustls::client::danger::ServerCertVerified::assertion())
        }

        fn verify_tls12_signature(
            &self,
            message: &[u8],
            cert: &CertificateDer<'_>,
            dss: &rustls::DigitallySignedStruct,
        ) -> Result<rustls::client::danger::HandshakeSignatureValid, rustls::Error> {
            rustls::crypto::verify_tls12_signature(
                message,
                cert,
                dss,
                &self.0.signature_verification_algorithms,
            )
        }

        fn verify_tls13_signature(
            &self,
            message: &[u8],
            cert: &CertificateDer<'_>,
            dss: &rustls::DigitallySignedStruct,
        ) -> Result<rustls::client::danger::HandshakeSignatureValid, rustls::Error> {
            rustls::crypto::verify_tls13_signature(
                message,
                cert,
                dss,
                &self.0.signature_verification_algorithms,
            )
        }

        fn supported_verify_schemes(&self) -> Vec<rustls::SignatureScheme> {
            self.0.signature_verification_algorithms.supported_schemes()
        }
    }

    fn handshake(
        server: &rustls::ServerConfig,
        client_provider: rustls::crypto::CryptoProvider,
    ) -> (rustls::NamedGroup, Option<rustls::ProtocolVersion>) {
        let provider = Arc::new(client_provider);
        let client_config = rustls::ClientConfig::builder_with_provider(Arc::clone(&provider))
            .with_protocol_versions(&[&rustls::version::TLS13])
            .unwrap()
            .dangerous()
            .with_custom_certificate_verifier(Arc::new(AcceptSelfSigned(provider)))
            .with_no_client_auth();

        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        let server_config = server.clone();
        let server_thread = std::thread::spawn(move || -> Option<rustls::NamedGroup> {
            let (stream, _) = listener.accept().unwrap();
            let mut connection = rustls::ServerConnection::new(Arc::new(server_config)).unwrap();
            let mut stream = stream;
            while connection.is_handshaking() {
                connection.complete_io(&mut stream).unwrap();
            }
            connection
                .negotiated_key_exchange_group()
                .map(|group| group.name())
        });

        let mut stream = TcpStream::connect(address).unwrap();
        let mut client =
            rustls::ClientConnection::new(Arc::new(client_config), "localhost".try_into().unwrap())
                .unwrap();
        while client.is_handshaking() {
            client.complete_io(&mut stream).unwrap();
        }
        let server_group = server_thread.join().unwrap();
        let client_group = client
            .negotiated_key_exchange_group()
            .expect("client negotiated no group")
            .name();
        assert_eq!(server_group, Some(client_group));
        (client_group, client.protocol_version())
    }
}
