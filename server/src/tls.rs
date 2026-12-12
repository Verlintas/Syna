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
use zeroize::Zeroizing;

/// Server key-exchange offer order, most preferred first.
///
/// `X25519MLKEM768` is first so a hybrid-capable client always negotiates it.
/// `X25519` and `P-256` remain for clients (including older Android OkHttp /
/// Conscrypt stacks) that do not offer the hybrid group. Excluding `P-384`
/// keeps the offer list small and predictable. The value lives in
/// `syna_core::transport` so the Rust client and the relay cannot drift.
pub const KX_GROUP_ORDER: [&str; 3] = syna_core::transport::KX_GROUP_ORDER;

/// Paths and fingerprint for the server TLS certificate.
#[derive(Clone, Debug)]
pub struct TlsMaterial {
    /// PEM certificate path.
    pub certificate: PathBuf,
    /// PEM (or sealed) private-key path.
    pub private_key: PathBuf,
    /// Whether `private_key` is a sealed blob rather than a PEM file.
    pub private_key_sealed: bool,
    /// SHA-256 of the certificate DER.
    pub fingerprint: [u8; 32],
}

/// Plaintext private-key file name.
const KEY_FILE: &str = "key.pem";
/// Sealed private-key file name (SRV-09).
const SEALED_KEY_FILE: &str = "key.pem.sealed";
/// Associated-data label for the sealed TLS key.
const SEALED_KEY_LABEL: &[u8] = b"tls-private-key";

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
    let private_key = read_private_key(&material.private_key, material.private_key_sealed)?;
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

/// Reads the first supported private key, from a PEM file or a sealed blob.
fn read_private_key(
    path: &Path,
    sealed: bool,
) -> Result<PrivateKeyDer<'static>, Box<dyn Error + Send + Sync>> {
    if !sealed {
        return PrivateKeyDer::from_pem_file(path).map_err(|error| {
            format!(
                "TLS private-key file {} is unreadable: {error}",
                path.display()
            )
            .into()
        });
    }
    let passphrase = crate::at_rest::operator_passphrase()
        .map_err(|error| format!("TLS private-key passphrase: {error}"))?
        .ok_or("sealed TLS key exists but no passphrase file is configured")?;
    let blob = fs::read(path)?;
    let pem = crate::at_rest::open(&blob, &passphrase, SEALED_KEY_LABEL)
        .map_err(|error| format!("TLS private key could not be opened: {error}"))?;
    PrivateKeyDer::from_pem_slice(&pem)
        .map_err(|error| format!("TLS private key is malformed: {error}").into())
}

/// Loads or creates `cert.pem` and `key.pem` under `directory`.
///
/// With `SYNA_SERVER_SEED_PASSPHRASE_FILE` set, the private key is written as
/// `key.pem.sealed` (Argon2id + AES-256-GCM) and any legacy `key.pem` is
/// migrated and removed. Without a passphrase, the key stays a 0600 PEM file;
/// a sealed key with no passphrase is an error, never a silent regeneration.
pub fn ensure(directory: &Path) -> Result<TlsMaterial, Box<dyn Error + Send + Sync>> {
    create_private_directory(directory)?;
    let certificate = directory.join("cert.pem");
    let plaintext_key = directory.join(KEY_FILE);
    let sealed_key = directory.join(SEALED_KEY_FILE);
    let passphrase = crate::at_rest::operator_passphrase()
        .map_err(|error| format!("TLS private-key passphrase: {error}"))?;

    let private_key = match &passphrase {
        Some(_) => {
            if !sealed_key.exists() {
                if plaintext_key.exists() {
                    // Migrate: seal the existing PEM, then drop the plaintext.
                    let pem = fs::read(&plaintext_key)?;
                    let passphrase = passphrase
                        .as_deref()
                        .ok_or("cannot seal a TLS key without a passphrase file")?;
                    let blob = crate::at_rest::seal(&pem, passphrase, SEALED_KEY_LABEL)
                        .map_err(|error| format!("TLS private key could not be sealed: {error}"))?;
                    fs::write(&sealed_key, &blob)?;
                    restrict_file_permissions(&sealed_key)?;
                    fs::remove_file(&plaintext_key)?;
                } else if !certificate.exists() {
                    generate(directory, &certificate, &sealed_key, true)?;
                } else {
                    return Err(
                        "TLS certificate exists without a private key; restore key.pem or key.pem.sealed"
                            .into(),
                    );
                }
            }
            sealed_key.clone()
        }
        None => {
            if sealed_key.exists() {
                return Err(
                    "TLS private key is sealed but SYNA_SERVER_SEED_PASSPHRASE_FILE is not set"
                        .into(),
                );
            }
            if !certificate.exists() || !plaintext_key.exists() {
                generate(directory, &certificate, &plaintext_key, false)?;
            }
            plaintext_key.clone()
        }
    };
    // Re-apply permissions on loaded material: an older build or an operator
    // copy may have left the TLS key group/world readable.
    restrict_file_permissions(&certificate)?;
    restrict_file_permissions(&private_key)?;
    let fingerprint = fingerprint_from_pem(&certificate)?;
    Ok(TlsMaterial {
        certificate,
        private_key,
        private_key_sealed: passphrase.is_some(),
        fingerprint,
    })
}

fn generate(
    directory: &Path,
    certificate: &Path,
    private_key: &Path,
    sealed: bool,
) -> Result<(), Box<dyn Error + Send + Sync>> {
    create_private_directory(directory)?;
    let key = KeyPair::generate()?;
    let mut params = CertificateParams::new(vec!["localhost".to_owned(), "127.0.0.1".to_owned()])?;
    let mut name = DistinguishedName::new();
    name.push(DnType::CommonName, "Syna Relay");
    params.distinguished_name = name;
    let generated = params.self_signed(&key)?;
    fs::write(certificate, generated.pem())?;
    let pem = Zeroizing::new(key.serialize_pem());
    if sealed {
        let passphrase = crate::at_rest::operator_passphrase()
            .map_err(|error| format!("TLS private-key passphrase: {error}"))?
            .ok_or("cannot seal a new TLS key without a passphrase file")?;
        let blob = crate::at_rest::seal(pem.as_bytes(), &passphrase, SEALED_KEY_LABEL)
            .map_err(|error| format!("TLS private key could not be sealed: {error}"))?;
        fs::write(private_key, blob)?;
    } else {
        fs::write(private_key, pem.as_bytes())?;
    }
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

/// Label for the RFC 9266 exporter, shared with the client.
pub const EXPORTER_LABEL: &[u8] = syna_core::transport::EXPORTER_LABEL;

/// Length in bytes of the exporter used as the auth channel binding.
pub const EXPORTER_LEN: usize = syna_core::transport::EXPORTER_LEN;

/// Handle to one accepted TLS session, injected into every request.
///
/// The relay terminates TLS itself, so the `authenticate` handler can
/// recompute `export_keying_material(EXPORTER_LABEL, server_nonce, 32)` for the
/// exact connection the request arrived on and compare it with the value the
/// client signed. The rustls session lives inside the connection's IO wrapper,
/// which hyper owns, so this handle and the wrapper share one mutex. The lock
/// is held only for short non-blocking polls and the synchronous exporter call,
/// never across an await.
#[derive(Clone)]
pub struct TlsExporter {
    stream:
        std::sync::Arc<std::sync::Mutex<tokio_rustls::server::TlsStream<tokio::net::TcpStream>>>,
}

impl std::fmt::Debug for TlsExporter {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.write_str("TlsExporter")
    }
}

impl TlsExporter {
    /// Recomputes the exporter for `context` from the live TLS session.
    ///
    /// `context` is the server nonce from `GET /v1/server`, exactly the bytes
    /// the client passed to `export_keying_material`. Returns `None` when the
    /// session is gone or rustls cannot derive the exporter (for example,
    /// before the handshake completed).
    #[must_use]
    pub fn exporter(&self, context: &[u8]) -> Option<[u8; EXPORTER_LEN]> {
        let mut stream = self.stream.lock().ok()?;
        stream
            .get_mut()
            .1
            .export_keying_material([0_u8; EXPORTER_LEN], EXPORTER_LABEL, Some(context))
            .ok()
    }
}

/// The TLS stream as hyper sees it, sharing the rustls session with
/// [`TlsExporter`].
struct SharedTlsStream {
    stream:
        std::sync::Arc<std::sync::Mutex<tokio_rustls::server::TlsStream<tokio::net::TcpStream>>>,
}

fn poisoned_stream() -> std::io::Error {
    std::io::Error::other("TLS connection lock poisoned")
}

impl tokio::io::AsyncRead for SharedTlsStream {
    fn poll_read(
        self: std::pin::Pin<&mut Self>,
        context: &mut std::task::Context<'_>,
        buffer: &mut tokio::io::ReadBuf<'_>,
    ) -> std::task::Poll<std::io::Result<()>> {
        let mut stream = match self.stream.lock() {
            Ok(stream) => stream,
            Err(_) => return std::task::Poll::Ready(Err(poisoned_stream())),
        };
        tokio::io::AsyncRead::poll_read(std::pin::Pin::new(&mut *stream), context, buffer)
    }
}

impl tokio::io::AsyncWrite for SharedTlsStream {
    fn poll_write(
        self: std::pin::Pin<&mut Self>,
        context: &mut std::task::Context<'_>,
        buffer: &[u8],
    ) -> std::task::Poll<std::io::Result<usize>> {
        let mut stream = match self.stream.lock() {
            Ok(stream) => stream,
            Err(_) => return std::task::Poll::Ready(Err(poisoned_stream())),
        };
        tokio::io::AsyncWrite::poll_write(std::pin::Pin::new(&mut *stream), context, buffer)
    }

    fn poll_flush(
        self: std::pin::Pin<&mut Self>,
        context: &mut std::task::Context<'_>,
    ) -> std::task::Poll<std::io::Result<()>> {
        let mut stream = match self.stream.lock() {
            Ok(stream) => stream,
            Err(_) => return std::task::Poll::Ready(Err(poisoned_stream())),
        };
        tokio::io::AsyncWrite::poll_flush(std::pin::Pin::new(&mut *stream), context)
    }

    fn poll_shutdown(
        self: std::pin::Pin<&mut Self>,
        context: &mut std::task::Context<'_>,
    ) -> std::task::Poll<std::io::Result<()>> {
        let mut stream = match self.stream.lock() {
            Ok(stream) => stream,
            Err(_) => return std::task::Poll::Ready(Err(poisoned_stream())),
        };
        tokio::io::AsyncWrite::poll_shutdown(std::pin::Pin::new(&mut *stream), context)
    }

    fn poll_write_vectored(
        self: std::pin::Pin<&mut Self>,
        context: &mut std::task::Context<'_>,
        buffers: &[std::io::IoSlice<'_>],
    ) -> std::task::Poll<std::io::Result<usize>> {
        let mut stream = match self.stream.lock() {
            Ok(stream) => stream,
            Err(_) => return std::task::Poll::Ready(Err(poisoned_stream())),
        };
        tokio::io::AsyncWrite::poll_write_vectored(
            std::pin::Pin::new(&mut *stream),
            context,
            buffers,
        )
    }

    fn is_write_vectored(&self) -> bool {
        self.stream
            .lock()
            .map(|stream| tokio::io::AsyncWrite::is_write_vectored(&*stream))
            .unwrap_or(false)
    }
}

/// Serves `router` over TLS 1.3 on an already-bound listener.
///
/// This replaces `axum-server`'s accept loop so every request carries a
/// [`TlsExporter`] for its own connection plus `ConnectInfo` for the peer
/// address. It keeps the relay's `server_config` (TLS 1.3 only, Syna's
/// key-exchange order, pinned certificate) and drains live connections for up
/// to ten seconds after Ctrl-C.
pub async fn serve(
    listener: tokio::net::TcpListener,
    config: std::sync::Arc<rustls::ServerConfig>,
    router: axum::Router,
) -> std::io::Result<()> {
    let acceptor = tokio_rustls::TlsAcceptor::from(config);
    let mut connections = tokio::task::JoinSet::new();
    let mut shutdown = Box::pin(tokio::signal::ctrl_c());
    loop {
        tokio::select! {
            _ = &mut shutdown => {
                tracing::info!("TLS listener stopping; no new connections accepted");
                break;
            }
            accepted = listener.accept() => {
                let (tcp, peer) = accepted?;
                let acceptor = acceptor.clone();
                let router = router.clone();
                connections.spawn(async move {
                    if let Err(error) = serve_connection(acceptor, tcp, peer, router).await {
                        tracing::debug!(%peer, error = %error, "TLS connection ended");
                    }
                });
            }
            _ = connections.join_next(), if !connections.is_empty() => {}
        }
    }
    let drain = async { while connections.join_next().await.is_some() {} };
    if tokio::time::timeout(std::time::Duration::from_secs(10), drain)
        .await
        .is_err()
    {
        tracing::warn!("TLS connections did not drain within 10s; aborting them");
        connections.abort_all();
    }
    Ok(())
}

async fn serve_connection(
    acceptor: tokio_rustls::TlsAcceptor,
    tcp: tokio::net::TcpStream,
    peer: std::net::SocketAddr,
    router: axum::Router,
) -> Result<(), Box<dyn Error + Send + Sync>> {
    let _ = tcp.set_nodelay(true);
    let stream = acceptor.accept(tcp).await?;
    let stream = std::sync::Arc::new(std::sync::Mutex::new(stream));
    let exporter = TlsExporter {
        stream: std::sync::Arc::clone(&stream),
    };
    let io = hyper_util::rt::TokioIo::new(SharedTlsStream { stream });
    let service =
        hyper::service::service_fn(move |request: axum::http::Request<hyper::body::Incoming>| {
            let router = router.clone();
            let exporter = exporter.clone();
            async move {
                let mut request = request.map(axum::body::Body::new);
                request.extensions_mut().insert(exporter);
                request
                    .extensions_mut()
                    .insert(axum::extract::ConnectInfo(peer));
                tower::ServiceExt::oneshot(router, request).await
            }
        });
    hyper_util::server::conn::auto::Builder::new(hyper_util::rt::TokioExecutor::new())
        .serve_connection_with_upgrades(io, service)
        .await?;
    Ok(())
}

#[cfg(test)]
mod tests {
    // `std::env::set_var` is unsafe in edition 2024; the scenarios are
    // serialized by the shared passphrase test lock.
    #![allow(unsafe_code)]

    use super::*;
    use std::net::{TcpListener, TcpStream};
    use std::sync::Arc;

    fn temp_directory(label: &str) -> PathBuf {
        std::env::temp_dir().join(format!("syna-tls-{}-{label}", std::process::id()))
    }

    #[test]
    fn material_is_stable_across_loads() {
        // Serialized with the passphrase tests: `ensure` reads the shared
        // environment, which those tests set.
        let _env = clear_passphrase();
        let directory = temp_directory("stable");
        let _ = fs::remove_dir_all(&directory);
        let first = ensure(&directory).unwrap();
        let second = ensure(&directory).unwrap();
        assert_eq!(first.fingerprint, second.fingerprint);
        assert!(first.certificate.exists());
        assert!(first.private_key.exists());
        let _ = fs::remove_dir_all(&directory);
    }

    struct PassphraseEnv {
        _guard: std::sync::MutexGuard<'static, ()>,
        previous: Option<std::ffi::OsString>,
    }

    impl Drop for PassphraseEnv {
        fn drop(&mut self) {
            // SAFETY: `std::env::set_var` is unsafe in edition 2024; the
            // scenario is serialized by the shared test lock.
            unsafe {
                match self.previous.take() {
                    Some(value) => {
                        std::env::set_var(crate::at_rest::PASSPHRASE_ENV, value);
                    }
                    None => std::env::remove_var(crate::at_rest::PASSPHRASE_ENV),
                }
            }
        }
    }

    fn install_passphrase(path: &Path) -> PassphraseEnv {
        let guard = crate::at_rest::TEST_ENV_LOCK
            .lock()
            .unwrap_or_else(|error| error.into_inner());
        let previous = std::env::var_os(crate::at_rest::PASSPHRASE_ENV);
        // SAFETY: see `PassphraseEnv`.
        unsafe {
            std::env::set_var(crate::at_rest::PASSPHRASE_ENV, path);
        }
        PassphraseEnv {
            _guard: guard,
            previous,
        }
    }

    fn clear_passphrase() -> PassphraseEnv {
        let guard = crate::at_rest::TEST_ENV_LOCK
            .lock()
            .unwrap_or_else(|error| error.into_inner());
        let previous = std::env::var_os(crate::at_rest::PASSPHRASE_ENV);
        // SAFETY: see `PassphraseEnv`.
        unsafe {
            std::env::remove_var(crate::at_rest::PASSPHRASE_ENV);
        }
        PassphraseEnv {
            _guard: guard,
            previous,
        }
    }

    fn write_passphrase(directory: &Path, value: &str) -> PathBuf {
        std::fs::create_dir_all(directory).expect("passphrase directory");
        let path = directory.join("key.pass");
        std::fs::write(&path, format!("{value}\n")).expect("passphrase file");
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            std::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o600))
                .expect("passphrase mode");
        }
        path
    }

    #[test]
    fn a_passphrase_seals_the_key_and_leaves_no_plaintext() {
        let directory = temp_directory("sealed");
        let _ = fs::remove_dir_all(&directory);
        let passphrase = write_passphrase(&temp_directory("sealed-pass"), "correct horse");
        let _env = install_passphrase(&passphrase);

        let material = ensure(&directory).unwrap();
        assert!(material.private_key_sealed);
        assert!(directory.join("key.pem.sealed").exists());
        assert!(!directory.join("key.pem").exists(), "no plaintext key");
        let sealed = fs::read(&material.private_key).unwrap();
        assert!(
            !sealed.windows(11).any(|window| window == b"BEGIN EC KEY"),
            "the sealed blob must not contain PEM"
        );
        let config = server_config(&material).expect("sealed key loads");
        assert_eq!(config.max_early_data_size, 0);

        // Restart with the same passphrase: same identity.
        let again = ensure(&directory).unwrap();
        assert_eq!(again.fingerprint, material.fingerprint);
        let _ = fs::remove_dir_all(&directory);
        let _ = fs::remove_dir_all(passphrase.parent().unwrap());
    }

    #[test]
    fn a_legacy_plaintext_key_is_migrated_and_removed() {
        let directory = temp_directory("migrate");
        let _ = fs::remove_dir_all(&directory);
        let original_fingerprint = {
            let _env = clear_passphrase();
            let plaintext = ensure(&directory).unwrap();
            assert!(!plaintext.private_key_sealed);
            plaintext.fingerprint
        };

        let passphrase = write_passphrase(&temp_directory("migrate-pass"), "correct horse");
        let _env = install_passphrase(&passphrase);
        let migrated = ensure(&directory).unwrap();
        assert!(migrated.private_key_sealed);
        assert!(!directory.join("key.pem").exists());
        assert_eq!(migrated.fingerprint, original_fingerprint);
        let _ = fs::remove_dir_all(&directory);
        let _ = fs::remove_dir_all(passphrase.parent().unwrap());
    }

    #[test]
    fn a_sealed_key_without_a_passphrase_fails_closed() {
        let directory = temp_directory("sealed-nopass");
        let _ = fs::remove_dir_all(&directory);
        let passphrase = write_passphrase(&temp_directory("sealed-nopass-pass"), "correct horse");
        {
            let _env = install_passphrase(&passphrase);
            ensure(&directory).unwrap();
        }
        let _env = clear_passphrase();
        assert!(ensure(&directory).is_err());
        let _ = fs::remove_dir_all(&directory);
        let _ = fs::remove_dir_all(passphrase.parent().unwrap());
    }

    #[test]
    fn pem_material_loads_into_a_server_config() {
        let _env = clear_passphrase();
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
        let _env = clear_passphrase();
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
        let _env = clear_passphrase();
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
