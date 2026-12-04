//! TLS certificate generation and fingerprinting.
//!
//! Syna uses a self-signed TLS certificate generated on the server. Clients pin
//! the SHA-256 fingerprint out of band; the signed server hello binds that
//! fingerprint to the server's Ed25519 identity.

use rcgen::{CertificateParams, DistinguishedName, DnType, KeyPair};
use std::error::Error;
use std::fs;
use std::io::BufReader;
use std::path::{Path, PathBuf};
use syna_core::crypto::sha256;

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

/// Builds a TLS 1.3-only rustls server configuration from the persisted PEM files.
pub fn server_config(
    material: &TlsMaterial,
) -> Result<rustls::ServerConfig, Box<dyn Error + Send + Sync>> {
    let mut certificate_reader = BufReader::new(fs::File::open(&material.certificate)?);
    let certificates =
        rustls_pemfile::certs(&mut certificate_reader).collect::<Result<Vec<_>, _>>()?;
    if certificates.is_empty() {
        return Err("TLS certificate file contains no certificates".into());
    }
    let mut key_reader = BufReader::new(fs::File::open(&material.private_key)?);
    let private_key = rustls_pemfile::private_key(&mut key_reader)?
        .ok_or("TLS private-key file contains no supported key")?;
    let provider = rustls::crypto::aws_lc_rs::default_provider();
    let config = rustls::ServerConfig::builder_with_provider(std::sync::Arc::new(provider))
        .with_protocol_versions(&[&rustls::version::TLS13])?
        .with_no_client_auth()
        .with_single_cert(certificates, private_key)?;
    Ok(config)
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
    let pem = fs::read(path)?;
    let certificate = rustls_pemfile::certs(&mut pem.as_slice())
        .next()
        .ok_or("TLS certificate PEM contains no certificate")??;
    Ok(sha256(certificate.as_ref()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn material_is_stable_across_loads() {
        let directory = std::env::temp_dir().join(format!("syna-tls-{}", std::process::id()));
        let _ = fs::remove_dir_all(&directory);
        let first = ensure(&directory).unwrap();
        let second = ensure(&directory).unwrap();
        assert_eq!(first.fingerprint, second.fingerprint);
        assert!(first.certificate.exists());
        assert!(first.private_key.exists());
        let _ = fs::remove_dir_all(&directory);
    }
}
