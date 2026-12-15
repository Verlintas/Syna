//! Open and verify a backup tree, sealed or plaintext.
//!
//! Restore is the security-critical half of a backup: it must refuse a tree
//! that does not match its manifest, a manifest that was altered after it was
//! written, a TLS key that does not belong to its certificate, a server
//! identity that changed, and a database written by a newer relay.
//!
//! Two tree shapes are accepted:
//!
//! - **Sealed** (`*.syna-backup` file): the tree is decrypted into a scratch
//!   directory with [`crate::seal`], the manifest MAC recorded at seal time is
//!   compared with the MAC of the extracted `backup.json`, and then the normal
//!   verification runs on the plaintext.
//! - **Plaintext** (a directory with `backup.json`): written by `syna-server`
//!   before sealed backups existed, or deliberately produced when an operator
//!   passes `SYNA_BACKUP_UNENCRYPTED=1`. It is only accepted when the operator
//!   also asks for an unencrypted restore; otherwise restore refuses it so a
//!   plaintext copy cannot be used silently.
//!
//! Verification compares the manifest with the files on disk and, when the
//! database is opened, with the persisted server identity seed, the owner
//! binding, and the TLS marker.

use crate::fsutil::{restrict_directory, restrict_file, sync_directory};
use crate::recipient::{self, RecipientPrivateKey};
use crate::seal::{self, ArchiveKind, SealError};
use rusqlite::OptionalExtension;
use std::fs;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use syna_core::server_identity::ServerIdentity;
use thiserror::Error;

/// Manifest file name inside a backup tree.
pub const MANIFEST_NAME: &str = "backup.json";
/// Database file name inside a backup tree.
pub const DATABASE_NAME: &str = "syna.db";
/// TLS directory name inside a backup tree.
pub const TLS_DIRECTORY: &str = "tls";
/// File name of a sealed archive inside a backup directory.
pub const SEALED_FILE_NAME: &str = "backup.syna-backup";
/// Extension of a sealed archive an operator moves off the host.
pub const SEALED_EXTENSION: &str = "syna-backup";

/// Beyond this the database or schema is not a backup (avoids unbounded reads).
const MAX_DATABASE_BYTES: u64 = 64 * 1024 * 1024 * 1024;

/// Restore-stage failures.
#[derive(Debug, Error)]
pub enum RestoreError {
    /// Filesystem failure while reading, extracting, or writing the tree.
    #[error("restore filesystem error: {0}")]
    Io(#[from] std::io::Error),
    /// Manifest encoding or decoding failed.
    #[error("backup manifest is not valid JSON: {0}")]
    Manifest(#[from] serde_json::Error),
    /// The sealed archive failed to open (wrong passphrase or damage).
    #[error("{0}")]
    Seal(#[from] SealError),
    /// The input is neither a sealed archive nor a plaintext backup directory.
    #[error("backup source is neither a sealed archive nor a backup directory")]
    NotABackup,
    /// A plaintext tree was given but unencrypted restore was not acknowledged.
    #[error(
        "backup is an unencrypted directory; restore it only with SYNA_RESTORE_UNENCRYPTED=1 \
         after confirming it was never stored off-host in the clear"
    )]
    PlaintextNotAcknowledged,
    /// The manifest is missing or structurally invalid.
    #[error("backup manifest is invalid: {0}")]
    InvalidManifest(String),
    /// Verification found one or more problems.
    #[error("backup verification failed:\n{}", .0.join("\n"))]
    Verification(Vec<String>),
    /// The archive contained a path outside the backup tree.
    #[error("backup archive contains an unsafe path: {0}")]
    UnsafePath(String),
    /// The database could not be inspected.
    #[error("backup database error: {0}")]
    Database(#[from] rusqlite::Error),
    /// SQLite opened the file but reported damage or a missing identity.
    #[error("backup database is damaged: {0}")]
    DatabaseDamaged(String),
    /// The destination cannot be restored into.
    #[error("restore destination must be a new or empty directory")]
    OccupiedDestination,
    /// The archive is not a canonical backup tar stream (for example a tar
    /// made by another tool).
    #[error("sealed archive is not in the Syna backup stream format: {0}")]
    NotCanonical(String),
    /// The archive names a database file other than `syna.db`.
    #[error("backup manifest names an unexpected database file: {0}")]
    UnexpectedDatabase(String),
    /// A file on disk changed while it was being verified.
    #[error("backup changed while it was being verified")]
    ChangedDuringVerification,
}

/// Identity and topology facts read from a backup database.
#[derive(Debug, Clone)]
pub struct BackupIdentity {
    /// Server identifier derived from the persisted seed.
    pub server_id: [u8; 16],
    /// Server identity fingerprint.
    pub fingerprint: [u8; 16],
    /// Persisted layout marker; only databases written after the ownership
    /// binding existed carry it.
    pub layout_gen: Option<u64>,
    /// Syna IDs recorded with the `owner` role.
    pub owners: Vec<String>,
    /// Number of `identities` rows.
    pub identities: u64,
    /// `PRAGMA user_version`, the SQLite schema generation.
    pub schema_generation: i64,
    /// `tls_enabled` marker recorded by the relay.
    pub tls_enabled: bool,
}

/// A verified backup tree ready to be copied into place.
#[derive(Debug)]
pub struct VerifiedBackup {
    /// Directory holding the plaintext tree after verification.
    pub tree: TempTree,
    /// The sealed archive the tree came from, if any (kept for the restore
    /// report). The caller still owns the file.
    pub archive: Option<PathBuf>,
    /// Whether the source was a sealed archive.
    pub sealed: bool,
    /// Manifest facts.
    pub manifest: ManifestSummary,
    /// Identity facts from the database.
    pub identity: BackupIdentity,
    /// TLS certificate fingerprint, when TLS material is included.
    pub tls_fingerprint: Option<[u8; 32]>,
    /// Non-blocking observations.
    pub warnings: Vec<String>,
}

/// The subset of `backup.json` restore relies on, after parsing.
#[derive(Debug, Clone)]
pub struct ManifestSummary {
    /// Backup schema version.
    pub schema: u32,
    /// Recorded server ID (hex).
    pub server_id: String,
    /// Recorded database SHA-256.
    pub database_sha256: String,
    /// Recorded blob file count.
    pub blobs: u64,
    /// Recorded avatar file count.
    pub avatars: u64,
    /// Whether TLS material is included.
    pub tls: bool,
    /// Number of file entries.
    pub files: usize,
    /// Creation time in milliseconds since the epoch.
    pub created_at_ms: u64,
    /// Recorded `layout_generation`, when the manifest has it.
    pub layout_generation: Option<u64>,
    /// Recorded `schema_generation`, when the manifest has it.
    pub schema_generation: Option<i64>,
}

/// Facts produced by [`verify_tree`].
type TreeVerification = (
    ManifestSummary,
    BackupIdentity,
    Option<[u8; 32]>,
    Vec<String>,
);

/// A scratch directory deleted when dropped.
#[derive(Debug)]
pub struct TempTree {
    path: PathBuf,
}

impl TempTree {
    /// Path to the directory.
    #[must_use]
    pub fn path(&self) -> &Path {
        &self.path
    }

    /// Removes the directory now instead of on drop.
    pub fn cleanup(self) -> std::io::Result<()> {
        let path = self.path.clone();
        std::mem::forget(self);
        fs::remove_dir_all(path)
    }

    /// Creates an empty, owner-only scratch directory.
    pub fn create(label: &str) -> std::io::Result<Self> {
        static COUNTER: AtomicU64 = AtomicU64::new(0);
        let nanos = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map_or(0, |value| value.as_nanos());
        let path = std::env::temp_dir().join(format!(
            "syna-restore-{label}-{}-{nanos}-{}",
            std::process::id(),
            COUNTER.fetch_add(1, Ordering::Relaxed)
        ));
        fs::create_dir_all(&path)?;
        restrict_directory(&path)?;
        Ok(Self { path })
    }
}

impl Drop for TempTree {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.path);
    }
}

/// Shape of a backup source, decided before any passphrase is needed.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SourceKind {
    /// One sealed archive file.
    Sealed,
    /// A directory holding a sealed archive.
    SealedInDirectory,
    /// A plaintext backup directory.
    Plaintext,
    /// Something that is not a backup.
    Unknown,
}

/// Classifies `source` without reading a passphrase.
#[must_use]
pub fn source_kind(source: &Path) -> SourceKind {
    if source.is_file() {
        return SourceKind::Sealed;
    }
    if source.is_dir() {
        if source.join(SEALED_FILE_NAME).is_file() {
            return SourceKind::SealedInDirectory;
        }
        if source.join(MANIFEST_NAME).is_file() {
            return SourceKind::Plaintext;
        }
    }
    SourceKind::Unknown
}

/// Opens `archive` with whichever key matches its recorded sealing mode,
/// extracts the plaintext tree into a scratch directory, and authenticates the
/// extracted manifest against the archive's manifest MAC.
///
/// The mode comes from the archive header, never from which key was supplied:
/// a passphrase archive with only a recipient key (or the reverse) is an error,
/// not a fallback.
pub fn unseal_to_tree(
    archive: &Path,
    passphrase: Option<&[u8]>,
    recipient_key: Option<&RecipientPrivateKey>,
) -> Result<TempTree, RestoreError> {
    let kind = {
        let mut prefix = fs::File::open(archive)?;
        seal::archive_kind(&mut prefix)?
    };
    let tar_path = TempTree::create("stream")?;
    let stream_path = tar_path.path().join("tree.stream");
    let mut input = fs::File::open(archive)?;
    let mut stream = fs::File::create(&stream_path)?;
    restrict_file(&stream_path)?;
    let (opened, verifier) = match kind {
        ArchiveKind::Passphrase => {
            let passphrase = match (passphrase, recipient_key) {
                (Some(passphrase), _) => passphrase,
                (None, Some(_)) => return Err(SealError::PassphraseArchive.into()),
                (None, None) => return Err(SealError::InvalidPassphrase.into()),
            };
            seal::open_reader(&mut input, &mut stream, passphrase)?
        }
        ArchiveKind::Recipient => {
            let recipient_key = match (recipient_key, passphrase) {
                (Some(key), _) => key,
                (None, Some(_)) => return Err(SealError::RecipientArchive.into()),
                (None, None) => {
                    return Err(SealError::InvalidRecipientKey(
                        "this archive needs a recipient private key".to_owned(),
                    )
                    .into());
                }
            };
            recipient::open_reader(&mut input, &mut stream, recipient_key)?
        }
    };
    stream.sync_all()?;
    drop(stream);

    let tree = TempTree::create("tree")?;
    extract_stream(&stream_path, tree.path())?;
    let manifest = fs::read(tree.path().join(MANIFEST_NAME)).map_err(|error| {
        if error.kind() == std::io::ErrorKind::NotFound {
            RestoreError::InvalidManifest(format!("{MANIFEST_NAME} is missing from the archive"))
        } else {
            RestoreError::Io(error)
        }
    })?;
    if verifier.mac(&manifest) != opened.manifest_mac {
        return Err(RestoreError::Verification(vec![
            "the manifest inside the archive does not match the authenticated manifest MAC; \
             the archive was altered"
                .to_owned(),
        ]));
    }
    Ok(tree)
}

/// Magic for the canonical stream header; also the maximum accepted length.
const STREAM_MAGIC: &[u8; 8] = b"SYNATREE";
const MAX_ENTRIES: u64 = 1_000_000;

/// Extracts the canonical stream written by [`crate::backup`] into
/// `destination`, refusing absolute paths, `..`, duplicate entries, and
/// anything but regular files and directories.
pub fn extract_stream(stream_path: &Path, destination: &Path) -> Result<(), RestoreError> {
    let mut file = fs::File::open(stream_path)?;
    let mut count = 0_u64;
    loop {
        let mut header = [0_u8; 8];
        match file.read_exact(&mut header) {
            Ok(()) => {}
            Err(error) if error.kind() == std::io::ErrorKind::UnexpectedEof => {
                // A clean end at an entry boundary.
                return Ok(());
            }
            Err(error) => return Err(RestoreError::Io(error)),
        }
        if &header != STREAM_MAGIC {
            return Err(RestoreError::NotCanonical(
                "missing entry header (a tar stream from another tool is not accepted)".into(),
            ));
        }
        count += 1;
        if count > MAX_ENTRIES {
            return Err(RestoreError::NotCanonical("too many entries".into()));
        }
        let kind = read_u8(&mut file)?;
        let name_len = read_u32(&mut file)?;
        let body_len = read_u64(&mut file)?;
        if name_len == 0 || name_len > 4096 {
            return Err(RestoreError::NotCanonical(
                "invalid entry name length".into(),
            ));
        }
        let mut name = vec![0_u8; name_len as usize];
        file.read_exact(&mut name)?;
        let name = std::str::from_utf8(&name)
            .map_err(|_| RestoreError::UnsafePath("non-UTF-8 path".into()))?;
        let relative = safe_relative(name)?;
        let path = destination.join(relative);
        match kind {
            b'd' => {
                if body_len != 0 {
                    return Err(RestoreError::NotCanonical("directory with a body".into()));
                }
                fs::create_dir_all(&path)?;
                restrict_directory(&path)?;
            }
            b'f' => {
                if body_len > MAX_DATABASE_BYTES {
                    return Err(RestoreError::NotCanonical("entry is too large".into()));
                }
                if let Some(parent) = path.parent() {
                    fs::create_dir_all(parent)?;
                    restrict_directory(parent)?;
                }
                let mut output = fs::File::create(&path)?;
                restrict_file(&path)?;
                let mut remaining = body_len;
                let mut buffer = vec![0_u8; 64 * 1024];
                while remaining > 0 {
                    let want = remaining.min(buffer.len() as u64) as usize;
                    file.read_exact(&mut buffer[..want])?;
                    output.write_all(&buffer[..want])?;
                    remaining -= want as u64;
                }
                output.sync_all()?;
            }
            other => {
                return Err(RestoreError::UnsafePath(format!(
                    "{name} is not a regular file (entry type {})",
                    other as char
                )));
            }
        }
    }
}

fn read_u8(reader: &mut impl Read) -> Result<u8, RestoreError> {
    let mut byte = [0_u8; 1];
    reader
        .read_exact(&mut byte)
        .map_err(|_| RestoreError::NotCanonical("truncated entry".into()))?;
    Ok(byte[0])
}

fn read_u32(reader: &mut impl Read) -> Result<u32, RestoreError> {
    let mut bytes = [0_u8; 4];
    reader
        .read_exact(&mut bytes)
        .map_err(|_| RestoreError::NotCanonical("truncated entry".into()))?;
    Ok(u32::from_le_bytes(bytes))
}

fn read_u64(reader: &mut impl Read) -> Result<u64, RestoreError> {
    let mut bytes = [0_u8; 8];
    reader
        .read_exact(&mut bytes)
        .map_err(|_| RestoreError::NotCanonical("truncated entry".into()))?;
    Ok(u64::from_le_bytes(bytes))
}

fn safe_relative(relative: &str) -> Result<PathBuf, RestoreError> {
    let normalized = relative.replace('\\', "/");
    if normalized.is_empty()
        || normalized.starts_with('/')
        || normalized
            .split('/')
            .any(|segment| segment.is_empty() || segment == "." || segment == "..")
        || (cfg!(windows) && normalized.contains(':'))
    {
        return Err(RestoreError::UnsafePath(relative.to_owned()));
    }
    Ok(PathBuf::from(normalized))
}

/// Copies `source` into `destination`, which must be new or empty, and fsyncs
/// every file and directory.
pub fn copy_tree(source: &Path, destination: &Path) -> Result<(), RestoreError> {
    if destination.exists() {
        let mut entries = fs::read_dir(destination)?;
        if entries.next().is_some() {
            return Err(RestoreError::OccupiedDestination);
        }
    }
    fs::create_dir_all(destination)?;
    restrict_directory(destination)?;
    for entry in fs::read_dir(source)? {
        let entry = entry?;
        let file_type = entry.file_type()?;
        let target = destination.join(entry.file_name());
        if file_type.is_dir() {
            copy_tree(&entry.path(), &target)?;
        } else if file_type.is_file() {
            fs::copy(entry.path(), &target)?;
            restrict_file(&target)?;
            let file = fs::OpenOptions::new().write(true).open(&target)?;
            file.sync_all()?;
        } else {
            return Err(RestoreError::UnsafePath(format!(
                "backup tree contains a symlink or special file: {}",
                entry.path().display()
            )));
        }
    }
    sync_directory(destination)?;
    Ok(())
}

/// Lower-case hex.
#[must_use]
pub fn hex_bytes(bytes: &[u8]) -> String {
    const DIGITS: &[u8; 16] = b"0123456789abcdef";
    let mut output = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        output.push(char::from(DIGITS[usize::from(byte >> 4)]));
        output.push(char::from(DIGITS[usize::from(byte & 0x0f)]));
    }
    output
}

fn hash_file(path: &Path) -> Result<String, std::io::Error> {
    use sha2::Digest;
    let mut file = fs::File::open(path)?;
    let mut hasher = sha2::Sha256::new();
    let mut buffer = [0_u8; 64 * 1024];
    loop {
        let read = file.read(&mut buffer)?;
        if read == 0 {
            break;
        }
        hasher.update(&buffer[..read]);
    }
    Ok(hex_bytes(&hasher.finalize()))
}

/// Reads a database without repairing, migrating, or modifying it.
fn open_read_only(path: &Path) -> Result<rusqlite::Connection, RestoreError> {
    use rusqlite::OpenFlags;
    Ok(rusqlite::Connection::open_with_flags(
        path,
        OpenFlags::SQLITE_OPEN_READ_ONLY | OpenFlags::SQLITE_OPEN_NO_MUTEX,
    )?)
}

fn table_exists(connection: &rusqlite::Connection, name: &str) -> Result<bool, RestoreError> {
    Ok(connection
        .query_row(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?1",
            [name],
            |_| Ok(()),
        )
        .optional()?
        .is_some())
}

/// Reads identity facts from an encoded database. The file is never modified.
pub fn inspect_identity(database: &Path) -> Result<BackupIdentity, RestoreError> {
    if fs::metadata(database)?.len() > MAX_DATABASE_BYTES {
        return Err(RestoreError::DatabaseDamaged(
            "database is implausibly large".into(),
        ));
    }
    let connection = open_read_only(database)?;
    let integrity: String = connection
        .query_row("PRAGMA integrity_check", [], |row| row.get(0))
        .unwrap_or_else(|error| format!("integrity check failed: {error}"));
    if integrity != "ok" {
        return Err(RestoreError::DatabaseDamaged(integrity));
    }
    if !table_exists(&connection, "server_meta")? {
        return Err(RestoreError::DatabaseDamaged(
            "the database has no server_meta table".into(),
        ));
    }
    let seed: Option<Vec<u8>> = connection
        .query_row(
            "SELECT value FROM server_meta WHERE key = 'server_seed'",
            [],
            |row| row.get(0),
        )
        .optional()?;
    let seed = seed.ok_or_else(|| {
        RestoreError::DatabaseDamaged("the database has no persisted server identity".into())
    })?;
    let seed: [u8; 32] = seed.try_into().map_err(|_| {
        RestoreError::DatabaseDamaged("the persisted server identity is not 32 bytes".into())
    })?;
    let identity = ServerIdentity::from_seed(&seed);
    let layout_gen: Option<Vec<u8>> = connection
        .query_row(
            "SELECT value FROM server_meta WHERE key = 'layout_generation'",
            [],
            |row| row.get(0),
        )
        .optional()?;
    let layout_gen = layout_gen.and_then(|bytes| {
        std::str::from_utf8(&bytes)
            .ok()
            .and_then(|text| text.trim().parse::<u64>().ok())
    });
    let tls_marker: Option<Vec<u8>> = connection
        .query_row(
            "SELECT value FROM server_meta WHERE key = 'tls_enabled'",
            [],
            |row| row.get(0),
        )
        .optional()?;
    let schema_generation: i64 =
        connection.query_row("PRAGMA user_version", [], |row| row.get(0))?;

    let mut owners = Vec::new();
    let mut identities = 0_u64;
    if table_exists(&connection, "identities")? {
        identities = connection.query_row("SELECT COUNT(*) FROM identities", [], |row| {
            row.get::<_, i64>(0)
        })? as u64;
        let mut statement =
            connection.prepare("SELECT syna_id FROM identities WHERE role = 'owner'")?;
        let rows = statement.query_map([], |row| row.get::<_, String>(0))?;
        for row in rows {
            owners.push(row?);
        }
    }
    Ok(BackupIdentity {
        server_id: identity.server_id(),
        fingerprint: identity.fingerprint(),
        layout_gen,
        owners,
        identities,
        schema_generation,
        tls_enabled: tls_marker.as_deref() == Some(b"1"),
    })
}

/// Extracts the first DER certificate from a PEM file.
fn pem_certificate_der(text: &str) -> Option<Vec<u8>> {
    let begin = text.find("-----BEGIN CERTIFICATE-----")?;
    let body_start = begin + "-----BEGIN CERTIFICATE-----".len();
    let end = text[body_start..].find("-----END CERTIFICATE-----")?;
    let body: String = text[body_start..body_start + end]
        .chars()
        .filter(|c| !c.is_whitespace())
        .collect();
    use base64::Engine;
    base64::engine::general_purpose::STANDARD.decode(body).ok()
}

/// TLS certificate fingerprint (SHA-256 of the certificate DER) for a backup
/// tree that includes TLS material.
#[must_use]
pub fn tls_fingerprint(tree: &Path) -> Option<[u8; 32]> {
    let text = fs::read_to_string(tree.join(TLS_DIRECTORY).join("cert.pem")).ok()?;
    let der = pem_certificate_der(&text)?;
    Some(syna_core::crypto::sha256(&der))
}

/// Verifies a TLS directory: `key.pem` must be a supported private key whose
/// public key is the one in `cert.pem`, and the pair must load as a TLS server
/// configuration. Returns the certificate fingerprint.
pub fn verify_tls_material(tls: &Path) -> Result<[u8; 32], String> {
    use rcgen::PublicKeyData;
    let key_path = tls.join("key.pem");
    let cert_path = tls.join("cert.pem");
    let key_text = fs::read_to_string(&key_path)
        .map_err(|error| format!("tls/key.pem cannot be read: {error}"))?;
    let cert_text = fs::read_to_string(&cert_path)
        .map_err(|error| format!("tls/cert.pem cannot be read: {error}"))?;
    let key = rcgen::KeyPair::from_pem(&key_text)
        .map_err(|error| format!("tls/key.pem is not a supported private key: {error}"))?;
    let certificate_der = pem_certificate_der(&cert_text)
        .ok_or_else(|| "tls/cert.pem contains no PEM certificate".to_owned())?;
    let (_, certificate) = x509_parser::parse_x509_certificate(&certificate_der)
        .map_err(|error| format!("tls/cert.pem is not a supported certificate: {error}"))?;
    let certificate_spki = certificate.tbs_certificate.subject_pki.raw;
    if key.subject_public_key_info() != certificate_spki {
        return Err("tls/key.pem does not match the public key in tls/cert.pem".to_owned());
    }
    // The TLS stack is the final authority: it must accept this pair.
    // Restore verifies a plaintext backup tree; a sealed key is not a valid
    // backup key file, so the flag is false here.
    let material = crate::tls::TlsMaterial {
        certificate: cert_path,
        private_key: key_path,
        private_key_sealed: false,
        fingerprint: syna_core::crypto::sha256(&certificate_der),
    };
    crate::tls::server_config(&material)
        .map_err(|error| format!("TLS material is unusable: {error}"))?;
    Ok(material.fingerprint)
}

/// Returns the certificate's `notAfter` as a Unix timestamp in seconds.
///
/// Used by the OPS-10 metrics document to report certificate-expiry seconds.
/// Returns an error string rather than panicking so a malformed or missing
/// certificate simply omits the gauge.
pub fn certificate_not_after_seconds(cert_path: &Path) -> Result<u64, String> {
    let cert_text = fs::read_to_string(cert_path)
        .map_err(|error| format!("cert.pem cannot be read: {error}"))?;
    let certificate_der = pem_certificate_der(&cert_text)
        .ok_or_else(|| "cert.pem contains no PEM certificate".to_owned())?;
    let (_, certificate) = x509_parser::parse_x509_certificate(&certificate_der)
        .map_err(|error| format!("cert.pem is not a supported certificate: {error}"))?;
    let not_after = certificate.validity().not_after.timestamp();
    u64::try_from(not_after).map_err(|_| "cert.pem notAfter predates the Unix epoch".to_owned())
}

fn read_manifest(tree: &Path) -> Result<(serde_json::Value, ManifestSummary), RestoreError> {
    let bytes = fs::read(tree.join(MANIFEST_NAME))?;
    let value: serde_json::Value = serde_json::from_slice(&bytes)?;
    let schema = value
        .get("schema")
        .and_then(serde_json::Value::as_u64)
        .ok_or_else(|| RestoreError::InvalidManifest("missing schema".into()))?;
    let schema = u32::try_from(schema)
        .map_err(|_| RestoreError::InvalidManifest("schema out of range".into()))?;
    if schema > crate::backup::BACKUP_SCHEMA {
        return Err(RestoreError::Verification(vec![format!(
            "backup schema {schema} is newer than this relay understands ({}); upgrade the relay",
            crate::backup::BACKUP_SCHEMA
        )]));
    }
    let database = value
        .get("database")
        .and_then(serde_json::Value::as_str)
        .ok_or_else(|| RestoreError::InvalidManifest("missing database".into()))?;
    if database != DATABASE_NAME {
        return Err(RestoreError::UnexpectedDatabase(database.to_owned()));
    }
    let server_id = value
        .get("server_id")
        .and_then(serde_json::Value::as_str)
        .ok_or_else(|| RestoreError::InvalidManifest("missing server_id".into()))?
        .to_ascii_lowercase();
    if server_id.len() != 32 || !server_id.bytes().all(|byte| byte.is_ascii_hexdigit()) {
        return Err(RestoreError::InvalidManifest("invalid server_id".into()));
    }
    let database_sha256 = value
        .get("database_sha256")
        .and_then(serde_json::Value::as_str)
        .ok_or_else(|| RestoreError::InvalidManifest("missing database_sha256".into()))?
        .to_ascii_lowercase();
    if database_sha256.len() != 64 || !database_sha256.bytes().all(|byte| byte.is_ascii_hexdigit())
    {
        return Err(RestoreError::InvalidManifest(
            "invalid database_sha256".into(),
        ));
    }
    let files = value
        .get("files")
        .and_then(serde_json::Value::as_array)
        .ok_or_else(|| RestoreError::InvalidManifest("missing files list".into()))?;
    let summary = ManifestSummary {
        schema,
        server_id,
        database_sha256,
        blobs: value
            .get("blobs")
            .and_then(serde_json::Value::as_u64)
            .unwrap_or(0),
        avatars: value
            .get("avatars")
            .and_then(serde_json::Value::as_u64)
            .unwrap_or(0),
        tls: value
            .get("tls")
            .and_then(serde_json::Value::as_bool)
            .unwrap_or(false),
        files: files.len(),
        created_at_ms: value
            .get("created_at_ms")
            .and_then(serde_json::Value::as_u64)
            .unwrap_or(0),
        layout_generation: value
            .get("layout_generation")
            .and_then(serde_json::Value::as_u64),
        schema_generation: value
            .get("schema_generation")
            .and_then(serde_json::Value::as_i64),
    };
    if value.get("complete").and_then(serde_json::Value::as_bool) != Some(true) {
        return Err(RestoreError::InvalidManifest(
            "the backup is not marked complete".into(),
        ));
    }
    Ok((value, summary))
}

/// Verifies the extracted tree against its manifest, TLS pairing, and
/// database, and returns the manifest facts, identity facts, TLS fingerprint,
/// and non-blocking warnings. The tree is not modified.
pub fn verify_tree(tree: &Path, source_sealed: bool) -> Result<TreeVerification, RestoreError> {
    let (manifest, summary) = read_manifest(tree)?;
    let mut problems = Vec::new();
    let mut warnings = Vec::new();

    let database = tree.join(DATABASE_NAME);
    if !database.is_file() {
        return Err(RestoreError::Verification(vec![format!(
            "{DATABASE_NAME} is missing from the backup"
        )]));
    }
    let actual_db_hash = hash_file(&database)?;
    if actual_db_hash != summary.database_sha256 {
        problems.push(format!(
            "database SHA-256 does not match the manifest (expected {}, computed {actual_db_hash})",
            summary.database_sha256
        ));
    }

    let files = manifest
        .get("files")
        .and_then(serde_json::Value::as_array)
        .expect("files checked when reading the manifest");
    let mut blob_count = 0_usize;
    let mut avatar_count = 0_usize;
    let mut listed = 0_usize;
    for entry in files {
        let path = entry
            .get("path")
            .and_then(serde_json::Value::as_str)
            .ok_or_else(|| RestoreError::InvalidManifest("file entry has no path".into()))?;
        let expected = entry
            .get("sha256")
            .and_then(serde_json::Value::as_str)
            .ok_or_else(|| RestoreError::InvalidManifest(format!("file {path} has no sha256")))?
            .to_ascii_lowercase();
        let expected_bytes = entry.get("bytes").and_then(serde_json::Value::as_u64);
        let file = match safe_relative(path) {
            Ok(relative) if !relative.as_os_str().is_empty() => tree.join(relative),
            Ok(_) => {
                problems.push(format!("manifest path {path} is empty"));
                continue;
            }
            Err(error) => {
                problems.push(format!("manifest path is unsafe: {error}"));
                continue;
            }
        };
        if !file.is_file() {
            problems.push(format!("manifest file {path} is missing"));
            continue;
        }
        listed += 1;
        if let Some(expected_bytes) = expected_bytes {
            let actual_bytes = fs::metadata(&file)?.len();
            if actual_bytes != expected_bytes {
                problems.push(format!(
                    "manifest file {path} has {actual_bytes} bytes, expected {expected_bytes}"
                ));
            }
        }
        if hash_file(&file)? != expected {
            problems.push(format!("manifest file {path} SHA-256 does not match"));
        }
        if path.starts_with("blobs/") {
            blob_count += 1;
        } else if path.starts_with("avatars/") {
            avatar_count += 1;
        }
    }
    if blob_count as u64 != summary.blobs {
        problems.push(format!(
            "manifest records {} blob files but lists {blob_count}",
            summary.blobs
        ));
    }
    if avatar_count as u64 != summary.avatars {
        problems.push(format!(
            "manifest records {} avatar files but lists {avatar_count}",
            summary.avatars
        ));
    }
    // `syna.db` is recorded by hash and `backup.json` is the manifest itself;
    // every other file must appear in the file list.
    match count_files(tree, 0) {
        Ok(on_disk) if on_disk == listed + 2 => {}
        Ok(on_disk) => problems.push(format!(
            "backup tree has {on_disk} files but the manifest lists {listed} plus syna.db and \
             backup.json"
        )),
        Err(error) => problems.push(error.to_string()),
    }

    let mut fingerprint = None;
    if summary.tls {
        match verify_tls_material(&tree.join(TLS_DIRECTORY)) {
            Ok(value) => fingerprint = Some(value),
            Err(error) => problems.push(error),
        }
    } else if tree.join(TLS_DIRECTORY).exists() {
        warnings.push(
            "the backup contains tls/ but the manifest says TLS was not included; it is ignored"
                .to_owned(),
        );
    }

    let identity = match inspect_identity(&database) {
        Ok(identity) => Some(identity),
        Err(error) => {
            problems.push(error.to_string());
            None
        }
    };
    if let Some(identity) = identity.as_ref() {
        if hex_bytes(&identity.server_id) != summary.server_id {
            problems.push(format!(
                "database server ID {} does not match the manifest {}",
                hex_bytes(&identity.server_id),
                summary.server_id
            ));
        }
        if summary.layout_generation.is_some() && summary.layout_generation != identity.layout_gen {
            problems.push(format!(
                "database layout generation {:?} does not match the manifest {:?}",
                identity.layout_gen, summary.layout_generation
            ));
        }
        if let Some(recorded) = summary.schema_generation {
            if recorded > identity.schema_generation {
                problems.push(format!(
                    "the database schema generation is {} but the manifest recorded {recorded}; \
                     the database was replaced by an older file",
                    identity.schema_generation
                ));
            }
            if recorded != identity.schema_generation {
                warnings.push(format!(
                    "database schema generation {} differs from the manifest {recorded}",
                    identity.schema_generation
                ));
            }
        }
        if identity.tls_enabled != summary.tls {
            problems.push(format!(
                "the database says TLS {}, but the backup {} TLS material",
                if identity.tls_enabled {
                    "is enabled"
                } else {
                    "is disabled"
                },
                if summary.tls { "includes" } else { "omits" }
            ));
        }
        if identity.identities > 0 && identity.owners.is_empty() {
            warnings.push(
                "the backup has members but no owner binding; the relay will start unclaimed"
                    .to_owned(),
            );
        }
        if !identity.owners.is_empty() {
            warnings.push(format!(
                "restoring rolls relay ownership back to {}",
                identity.owners.join(", ")
            ));
        }
    }
    if !summary.tls {
        warnings.push(
            "the backup does not include TLS material; the TLS identity is not restored".to_owned(),
        );
    }
    if !source_sealed {
        warnings
            .push("the backup tree was not encrypted; confirm it never left the host".to_owned());
    }

    if !problems.is_empty() {
        return Err(RestoreError::Verification(problems));
    }
    let identity = identity.ok_or_else(|| {
        RestoreError::Verification(vec!["the backup database has no server identity".into()])
    })?;
    Ok((summary, identity, fingerprint, warnings))
}

fn count_files(directory: &Path, depth: usize) -> Result<usize, RestoreError> {
    if depth > 32 {
        return Err(RestoreError::UnsafePath("backup tree is too deep".into()));
    }
    let mut count = 0;
    for entry in fs::read_dir(directory)? {
        let entry = entry?;
        let file_type = entry.file_type()?;
        if file_type.is_dir() {
            count += count_files(&entry.path(), depth + 1)?;
        } else if file_type.is_file() {
            count += 1;
        } else {
            return Err(RestoreError::UnsafePath(format!(
                "backup tree contains a symlink or special file: {}",
                entry.path().display()
            )));
        }
    }
    Ok(count)
}

/// Opens any backup source and verifies it, returning a scratch tree that the
/// caller restores from.
///
/// A sealed archive needs the key for its recorded mode (passphrase or
/// recipient); a plaintext tree is only accepted when `allow_plaintext` is set.
pub fn open_and_verify(
    source: &Path,
    passphrase: Option<&[u8]>,
    recipient_key: Option<&RecipientPrivateKey>,
    allow_plaintext: bool,
) -> Result<VerifiedBackup, RestoreError> {
    match source_kind(source) {
        SourceKind::Sealed | SourceKind::SealedInDirectory => {
            let archive = if source.is_dir() {
                source.join(SEALED_FILE_NAME)
            } else {
                source.to_path_buf()
            };
            let tree = unseal_to_tree(&archive, passphrase, recipient_key)?;
            let (manifest, identity, tls_fingerprint, warnings) = verify_tree(tree.path(), true)?;
            Ok(VerifiedBackup {
                tree,
                archive: Some(archive),
                sealed: true,
                manifest,
                identity,
                tls_fingerprint,
                warnings,
            })
        }
        SourceKind::Plaintext => {
            if !allow_plaintext {
                return Err(RestoreError::PlaintextNotAcknowledged);
            }
            let (manifest, identity, tls_fingerprint, warnings) = verify_tree(source, false)?;
            let tree = TempTree::create("plaintext")?;
            copy_tree(source, tree.path())?;
            Ok(VerifiedBackup {
                tree,
                archive: None,
                sealed: false,
                manifest,
                identity,
                tls_fingerprint,
                warnings,
            })
        }
        SourceKind::Unknown => Err(RestoreError::NotABackup),
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    use crate::backup::{self, BackupMode, BackupPassphrase};

    fn live_tree(root: &Path, tls: bool) -> (PathBuf, PathBuf, PathBuf, PathBuf) {
        let database_path = root.join("syna.db");
        let connection = rusqlite::Connection::open(&database_path).unwrap();
        connection
            .execute_batch(
                "CREATE TABLE server_meta (key TEXT PRIMARY KEY, value BLOB NOT NULL) STRICT;
                 CREATE TABLE identities (
                     syna_id TEXT PRIMARY KEY,
                     bundle BLOB NOT NULL,
                     role TEXT NOT NULL,
                     created_at INTEGER NOT NULL
                 ) STRICT;
                 CREATE TABLE deleted_identities (syna_id TEXT PRIMARY KEY);
                 CREATE TABLE mailboxes (syna_id TEXT PRIMARY KEY);
                 CREATE TABLE envelopes (id INTEGER PRIMARY KEY);
                 CREATE TABLE blobs (id TEXT PRIMARY KEY);
                 CREATE TABLE avatars (avatar_id TEXT PRIMARY KEY);
                 CREATE TABLE group_avatars (avatar_id TEXT PRIMARY KEY);
                 CREATE TABLE server_avatars (avatar_id TEXT PRIMARY KEY);
                 PRAGMA user_version = 9;",
            )
            .unwrap();
        connection
            .execute(
                "INSERT INTO server_meta (key, value) VALUES ('server_seed', ?1)",
                rusqlite::params![vec![5_u8; 32]],
            )
            .unwrap();
        connection
            .execute(
                "INSERT INTO server_meta (key, value) VALUES ('layout_generation', ?1)",
                rusqlite::params![b"1".to_vec()],
            )
            .unwrap();
        backup::record_tls_enabled(&connection, tls).unwrap();
        connection
            .execute(
                "INSERT INTO identities (syna_id, bundle, role, created_at)
                 VALUES ('owner-id', x'00', 'owner', 1)",
                [],
            )
            .unwrap();
        drop(connection);
        fs::write(
            crate::store::sender_tag_key_path(&database_path),
            [0x6B_u8; 32],
        )
        .unwrap();
        let blobs = root.join("blobs");
        fs::create_dir_all(&blobs).unwrap();
        fs::write(blobs.join("b1"), b"blob one").unwrap();
        let avatars = root.join("avatars");
        fs::create_dir_all(&avatars).unwrap();
        fs::write(avatars.join("a1"), b"avatar one").unwrap();
        let tls_dir = root.join("tls");
        if tls {
            crate::tls::ensure(&tls_dir).unwrap();
        }
        (database_path, blobs, avatars, tls_dir)
    }

    fn sealed_backup(root: &Path, tls: bool, passphrase: &BackupPassphrase) -> PathBuf {
        let (database_path, blobs, avatars, tls_dir) = live_tree(root, tls);
        let destination = root.join("backup");
        backup::create_backup(
            &destination,
            &database_path,
            if tls { Some(&tls_dir) } else { None },
            &blobs,
            &avatars,
            BackupMode::Sealed,
            Some(backup::BackupSecret::Passphrase(passphrase)),
        )
        .unwrap();
        destination.join(backup::SEALED_FILE_NAME)
    }

    #[test]
    fn sealed_backup_verifies_identity_and_tls() {
        let root = tempfile::tempdir().unwrap();
        let passphrase = BackupPassphrase::from_secret(b"drill passphrase");
        let archive = sealed_backup(root.path(), true, &passphrase);
        let verified = open_and_verify(&archive, Some(passphrase.secret()), None, false).unwrap();
        assert!(verified.sealed);
        assert_eq!(
            hex_bytes(&verified.identity.server_id),
            verified.manifest.server_id
        );
        assert_eq!(verified.identity.owners, vec!["owner-id".to_owned()]);
        assert_eq!(verified.identity.schema_generation, 9);
        assert!(verified.tls_fingerprint.is_some());
        assert!(verified.warnings.iter().any(|line| line.contains("owner")));
    }

    #[test]
    fn plaintext_backup_is_refused_without_acknowledgement() {
        let root = tempfile::tempdir().unwrap();
        let (database_path, blobs, avatars, _tls) = live_tree(root.path(), false);
        let destination = root.path().join("backup");
        backup::create_backup(
            &destination,
            &database_path,
            None,
            &blobs,
            &avatars,
            BackupMode::Unencrypted,
            None,
        )
        .unwrap();
        let error = open_and_verify(&destination, None, None, false).unwrap_err();
        assert!(matches!(error, RestoreError::PlaintextNotAcknowledged));
        let verified = open_and_verify(&destination, None, None, true).unwrap();
        assert!(!verified.sealed);
    }

    #[test]
    fn tampered_sealed_archive_fails() {
        let root = tempfile::tempdir().unwrap();
        let passphrase = BackupPassphrase::from_secret(b"drill passphrase");
        let archive = sealed_backup(root.path(), false, &passphrase);
        let mut bytes = fs::read(&archive).unwrap();
        let last = bytes.len() - 1;
        bytes[last] ^= 1;
        fs::write(&archive, &bytes).unwrap();
        let error = open_and_verify(&archive, Some(passphrase.secret()), None, false).unwrap_err();
        assert!(matches!(error, RestoreError::Seal(SealError::Damaged)));
    }

    #[test]
    fn a_swapped_manifest_inside_a_plaintext_tree_fails_verification() {
        let root = tempfile::tempdir().unwrap();
        let (database_path, blobs, avatars, _tls) = live_tree(root.path(), false);
        let destination = root.path().join("backup");
        backup::create_backup(
            &destination,
            &database_path,
            None,
            &blobs,
            &avatars,
            BackupMode::Unencrypted,
            None,
        )
        .unwrap();
        let manifest_path = destination.join(MANIFEST_NAME);
        let mut manifest: serde_json::Value =
            serde_json::from_slice(&fs::read(&manifest_path).unwrap()).unwrap();
        manifest["server_id"] = serde_json::Value::String("00".repeat(16));
        fs::write(
            &manifest_path,
            serde_json::to_vec_pretty(&manifest).unwrap(),
        )
        .unwrap();
        let error = open_and_verify(&destination, None, None, true).unwrap_err();
        let RestoreError::Verification(problems) = error else {
            panic!("expected verification failure, got {error}");
        };
        assert!(
            problems.iter().any(|line| line.contains("server ID")),
            "{problems:?}"
        );
    }

    #[test]
    fn a_newer_manifest_schema_is_rejected() {
        let root = tempfile::tempdir().unwrap();
        let (database_path, blobs, avatars, _tls) = live_tree(root.path(), false);
        let destination = root.path().join("backup");
        backup::create_backup(
            &destination,
            &database_path,
            None,
            &blobs,
            &avatars,
            BackupMode::Unencrypted,
            None,
        )
        .unwrap();
        let manifest_path = destination.join(MANIFEST_NAME);
        let mut manifest: serde_json::Value =
            serde_json::from_slice(&fs::read(&manifest_path).unwrap()).unwrap();
        manifest["schema"] = serde_json::Value::from(999_u64);
        fs::write(
            &manifest_path,
            serde_json::to_vec_pretty(&manifest).unwrap(),
        )
        .unwrap();
        let error = open_and_verify(&destination, None, None, true).unwrap_err();
        assert!(
            matches!(&error, RestoreError::Verification(problems)
                if problems.iter().any(|line| line.contains("newer than this relay"))),
            "{error}"
        );
    }

    #[test]
    fn a_tls_key_that_does_not_match_its_certificate_is_rejected() {
        let root = tempfile::tempdir().unwrap();
        let tls = root.path().join("tls");
        crate::tls::ensure(&tls).unwrap();
        assert!(verify_tls_material(&tls).is_ok());

        let broken = root.path().join("broken-tls");
        fs::create_dir_all(&broken).unwrap();
        let key = rcgen::KeyPair::generate().unwrap();
        fs::write(broken.join("key.pem"), key.serialize_pem()).unwrap();
        let other = rcgen::KeyPair::generate().unwrap();
        fs::write(
            broken.join("cert.pem"),
            rcgen::CertificateParams::new(vec!["localhost".to_owned()])
                .unwrap()
                .self_signed(&other)
                .unwrap()
                .pem(),
        )
        .unwrap();
        let error = verify_tls_material(&broken).unwrap_err();
        assert!(error.contains("does not match"), "{error}");
    }

    #[test]
    fn an_extra_file_in_the_tree_fails_verification() {
        let root = tempfile::tempdir().unwrap();
        let (database_path, blobs, avatars, _tls) = live_tree(root.path(), false);
        let destination = root.path().join("backup");
        backup::create_backup(
            &destination,
            &database_path,
            None,
            &blobs,
            &avatars,
            BackupMode::Unencrypted,
            None,
        )
        .unwrap();
        fs::write(destination.join("blobs").join("injected"), b"x").unwrap();
        let error = open_and_verify(&destination, None, None, true).unwrap_err();
        let RestoreError::Verification(problems) = error else {
            panic!("expected verification failure, got {error}");
        };
        assert!(
            problems.iter().any(|line| line.contains("backup tree has")),
            "{problems:?}"
        );
    }

    #[test]
    fn extraction_refuses_path_traversal() {
        let root = tempfile::tempdir().unwrap();
        let stream = root.path().join("stream");
        let mut bytes = Vec::new();
        bytes.extend_from_slice(b"SYNATREE");
        bytes.push(b'f');
        bytes.extend_from_slice(&7_u32.to_le_bytes());
        bytes.extend_from_slice(&2_u64.to_le_bytes());
        bytes.extend_from_slice(b"../evil");
        bytes.extend_from_slice(b"hi");
        fs::write(&stream, &bytes).unwrap();
        let target = root.path().join("out");
        fs::create_dir_all(&target).unwrap();
        let error = extract_stream(&stream, &target).unwrap_err();
        assert!(matches!(error, RestoreError::UnsafePath(_)));
        assert!(!root.path().join("evil").exists());
    }

    #[test]
    fn a_tar_stream_is_not_accepted() {
        let root = tempfile::tempdir().unwrap();
        let stream = root.path().join("stream");
        // A minimal ustar header starts with the file name, not our magic.
        let mut header = [0_u8; 512];
        header[..8].copy_from_slice(b"backup.j");
        fs::write(&stream, header).unwrap();
        let target = root.path().join("out");
        fs::create_dir_all(&target).unwrap();
        let error = extract_stream(&stream, &target).unwrap_err();
        assert!(matches!(error, RestoreError::NotCanonical(_)));
    }
}
