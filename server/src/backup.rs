//! Hot backup for a self-hosted Syna relay.
//!
//! A backup contains the SQLite database snapshot, the TLS identity, encrypted
//! blob files, and avatar files. It contains private key material and must be
//! stored with the same care as the live server directory.
//!
//! The backup fails closed: a database that says TLS was enabled without TLS
//! material, or that references blob/avatar rows whose trees are missing, is an
//! error rather than a silently incomplete backup. The manifest records the
//! schema version, server ID, layout generation, schema generation, and a
//! SHA-256 for every copied file.
//!
//! # Sealing
//!
//! [`create_backup`] copies the live data into a plaintext staging tree, then
//! seals that tree with [`crate::seal`] into `backup.syna-backup` inside the
//! destination directory and deletes the plaintext copies. Only
//! [`BackupMode::Unencrypted`] keeps a plaintext tree, and the CLI refuses that
//! without an explicit acknowledgement. See `docs/backup.md`.

use crate::fsutil::{restrict_directory, restrict_file, sync_directory, sync_file};
use crate::recipient::{self, RecipientPublicKey};
use crate::seal::{self, SealError};
use rusqlite::OptionalExtension;
use std::fs;
use std::io::Read;
use std::path::{Path, PathBuf};
use syna_core::server_identity::ServerIdentity;
use thiserror::Error;

/// Current backup manifest schema version.
///
/// Version 2 adds `layout_generation`, `schema_generation`, and the sealed
/// archive. Version 1 trees are still readable and restorable.
pub const BACKUP_SCHEMA: u32 = 2;
/// First 16 bytes of every SQLite database file.
pub const SQLITE_HEADER: &[u8; 16] = b"SQLite format 3\0";
/// File name of the sealed archive inside the destination directory.
pub const SEALED_FILE_NAME: &str = "backup.syna-backup";
/// Serialization format marker of the plaintext stream that gets sealed.
pub const STREAM_FORMAT: &str = "syna-tree-v1";

/// Whether a finished backup keeps plaintext copies.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BackupMode {
    /// Seal the staging tree and delete the plaintext copies (default).
    Sealed,
    /// Keep the plaintext tree and do not seal it (explicit operator choice).
    Unencrypted,
}

/// Where a backup passphrase came from.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PassphraseSource {
    /// Read from an owner-only passphrase file.
    File,
    /// Supplied in memory by a caller (tests and embedding applications).
    InMemory,
}

/// A backup passphrase held only for the duration of the seal. Debug output
/// never includes the secret.
#[derive(Clone)]
pub struct BackupPassphrase {
    secret: Vec<u8>,
    source: PassphraseSource,
}

impl std::fmt::Debug for BackupPassphrase {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter
            .debug_struct("BackupPassphrase")
            .field("secret", &"<hidden>")
            .field("source", &self.source)
            .finish()
    }
}

impl Drop for BackupPassphrase {
    fn drop(&mut self) {
        use zeroize::Zeroize;
        self.secret.zeroize();
    }
}

impl BackupPassphrase {
    /// Reads the passphrase from the first line of `path`.
    ///
    /// The file must be a regular file (not a symlink), owned by the current
    /// user, and not readable by group or others (mode `0600`). Trailing
    /// whitespace on the line is ignored, so `printf '%s\n' …` and an editor's
    /// newline both work.
    pub fn from_file(path: &Path) -> Result<Self, BackupError> {
        let metadata = fs::symlink_metadata(path)
            .map_err(|error| BackupError::PassphraseFile(format!("{}: {error}", path.display())))?;
        if metadata.file_type().is_symlink() || !metadata.is_file() {
            return Err(BackupError::PassphraseFile(format!(
                "{} is not a regular file",
                path.display()
            )));
        }
        if metadata.len() > seal::MAX_PASSPHRASE_FILE_BYTES {
            return Err(BackupError::PassphraseFile(format!(
                "{} is larger than {} bytes; a passphrase is one line",
                path.display(),
                seal::MAX_PASSPHRASE_FILE_BYTES
            )));
        }
        #[cfg(unix)]
        {
            use std::os::unix::fs::MetadataExt;
            if metadata.mode() & 0o077 != 0 {
                return Err(BackupError::PassphraseFile(format!(
                    "{} is readable by other accounts; run chmod 600",
                    path.display()
                )));
            }
            if Some(metadata.uid()) != crate::fsutil::current_uid() {
                return Err(BackupError::PassphraseFile(format!(
                    "{} is not owned by the current user",
                    path.display()
                )));
            }
        }
        let mut text = Vec::new();
        fs::File::open(path)
            .and_then(|file| {
                file.take(seal::MAX_PASSPHRASE_FILE_BYTES + 1)
                    .read_to_end(&mut text)
            })
            .map_err(|error| BackupError::PassphraseFile(format!("{}: {error}", path.display())))?;
        let line = text.split(|byte| *byte == b'\n').next().unwrap_or_default();
        let line = line.strip_suffix(b"\r").unwrap_or(line);
        let line = trim_ascii(line);
        use zeroize::Zeroize;
        if line.is_empty() || line.len() > seal::MAX_PASSPHRASE_BYTES {
            text.zeroize();
            return Err(BackupError::PassphraseFile(format!(
                "{} has an empty or too-long first line",
                path.display()
            )));
        }
        let secret = line.to_vec();
        text.zeroize();
        Ok(Self {
            secret,
            source: PassphraseSource::File,
        })
    }

    /// Builds a passphrase from an in-memory value, for tests and embedding
    /// applications that already hold the secret.
    #[must_use]
    pub fn from_secret(secret: &[u8]) -> Self {
        Self {
            secret: secret.to_vec(),
            source: PassphraseSource::InMemory,
        }
    }

    /// Where the passphrase came from.
    #[must_use]
    pub fn source(&self) -> PassphraseSource {
        self.source
    }

    /// The raw secret. Callers must not log or persist it.
    #[must_use]
    pub fn secret(&self) -> &[u8] {
        &self.secret
    }
}

fn trim_ascii(mut bytes: &[u8]) -> &[u8] {
    while let Some((first, rest)) = bytes.split_first() {
        if first.is_ascii_whitespace() {
            bytes = rest;
        } else {
            break;
        }
    }
    while let Some((last, rest)) = bytes.split_last() {
        if last.is_ascii_whitespace() {
            bytes = rest;
        } else {
            break;
        }
    }
    bytes
}

/// A backup recipient: the X25519 public key an archive is sealed to.
///
/// A public key is not a secret, so this value is not zeroized. The matching
/// private key stays offline and is only read by restore.
#[derive(Debug, Clone, Copy)]
pub struct BackupRecipient {
    key: RecipientPublicKey,
}

impl BackupRecipient {
    /// Reads a recipient public key (one line of hex) from an owner-only file.
    ///
    /// The file rules are the same as the passphrase file: a regular file (not
    /// a symlink), mode `0600`, owned by the current user, at most 64 KiB.
    pub fn from_file(path: &Path) -> Result<Self, SealError> {
        Ok(Self {
            key: RecipientPublicKey::from_file(path)?,
        })
    }

    /// Parses a recipient public key from 64 hex characters.
    pub fn from_hex(text: &str) -> Result<Self, SealError> {
        Ok(Self {
            key: RecipientPublicKey::from_hex(text)?,
        })
    }

    /// The public key as lower-case hex.
    #[must_use]
    pub fn public_hex(&self) -> String {
        self.key.to_hex()
    }

    /// The key used by the sealer.
    #[must_use]
    pub fn key(&self) -> &RecipientPublicKey {
        &self.key
    }
}

/// How a sealed backup is encrypted.
#[derive(Clone, Copy)]
pub enum BackupSecret<'a> {
    /// Passphrase mode (archive version 1, the default).
    Passphrase(&'a BackupPassphrase),
    /// Public-key recipient mode (archive version 2, BKP-07).
    Recipient(&'a BackupRecipient),
}

/// A completed backup.
#[derive(Debug)]
pub struct BackupReport {
    /// Destination directory.
    pub destination: PathBuf,
    /// Database snapshot path (inside the staging tree, removed after sealing).
    pub database: PathBuf,
    /// Number of copied blob files.
    pub blobs: usize,
    /// Number of copied avatar files.
    pub avatars: usize,
    /// Whether a TLS directory was included.
    pub included_tls: bool,
    /// Server identifier recorded in the manifest.
    pub server_id: [u8; 16],
    /// Where the sealed archive was written, when sealing was used.
    pub sealed_archive: Option<PathBuf>,
    /// Archive bytes written.
    pub sealed_bytes: u64,
    /// Whether the destination still holds a plaintext tree.
    pub plaintext_retained: bool,
}

/// One file recorded in `backup.json`.
#[derive(Debug, serde::Serialize)]
struct ManifestFile {
    path: String,
    sha256: String,
    bytes: u64,
}

/// Backup errors.
#[derive(Debug, Error)]
pub enum BackupError {
    /// Filesystem failure.
    #[error("backup filesystem error: {0}")]
    Io(#[from] std::io::Error),
    /// SQLite snapshot or inspection failed.
    #[error("backup database error: {0}")]
    Database(#[from] rusqlite::Error),
    /// Manifest serialization failed.
    #[error("backup manifest encoding failed: {0}")]
    Manifest(#[from] serde_json::Error),
    /// The destination is not empty or cannot be used.
    #[error("backup destination must be a new or empty directory")]
    OccupiedDestination,
    /// The destination is inside a source tree (recursive copy risk).
    #[error("backup destination must not be inside the database, blob, avatar, or TLS tree")]
    RecursiveDestination,
    /// TLS was enabled in the database but no TLS directory was supplied.
    #[error("database indicates TLS is enabled but the backup has no TLS directory")]
    TlsRequired,
    /// TLS was supplied but its key material is incomplete.
    #[error("TLS backup requires tls/key.pem and tls/cert.pem")]
    MissingTlsMaterial,
    /// The TLS key does not belong to the certificate, or the pair is invalid.
    #[error("TLS backup material is inconsistent: {0}")]
    InvalidTlsMaterial(String),
    /// The database has blob rows but the blob tree is missing.
    #[error("database references blobs but the blob directory is missing")]
    MissingBlobTree,
    /// The database has avatar rows but the avatar tree is missing.
    #[error("database references avatars but the avatar directory is missing")]
    MissingAvatarTree,
    /// Some referenced files were not present while copying the tree.
    #[error("backup {kind} tree has fewer files than the database references")]
    ReferencedFilesMissing {
        /// Which tree was short: blob, avatar, or TLS.
        kind: &'static str,
    },
    /// The sender-tag key file beside the database is missing.
    #[error("database has no sender-tag key file; start the relay once to migrate it")]
    MissingSenderTagKey,
    /// The database lacks the persisted server identity seed.
    #[error("database does not contain the server identity seed")]
    MissingServerIdentity,
    /// The database does not start with the SQLite header.
    #[error("live database is not a SQLite file")]
    NotSqlite,
    /// The source tree contains a symlink or special file.
    #[error("backup source contains an unsupported symlink or special file")]
    UnsupportedSource,
    /// The passphrase file is unusable.
    #[error("backup passphrase file is unusable: {0}")]
    PassphraseFile(String),
    /// Sealing or the sealed-archive format failed.
    #[error("backup sealing failed: {0}")]
    Seal(#[from] SealError),
    /// The staging tree changed between hashing and sealing.
    #[error("backup staging tree changed while it was sealed")]
    StagingChanged,
}

/// Creates a complete hot backup at `destination`.
///
/// The destination must not already contain files. The server may keep running;
/// SQLite's `VACUUM INTO` produces a consistent database snapshot. Blob and
/// avatar files are immutable once committed, so copying them while the relay
/// runs is safe; TLS material is immutable after startup.
///
/// `secret` is required for [`BackupMode::Sealed`]; plaintext mode ignores it.
/// On success and in sealed mode the destination contains
/// `backup.syna-backup` and nothing else.
pub fn create_backup(
    destination: &Path,
    database_path: &Path,
    tls_dir: Option<&Path>,
    blobs_dir: &Path,
    avatars_dir: &Path,
    mode: BackupMode,
    secret: Option<BackupSecret<'_>>,
) -> Result<BackupReport, BackupError> {
    let destination_preexisting = destination.exists();
    if destination_preexisting {
        let mut entries = fs::read_dir(destination)?;
        if entries.next().is_some() {
            return Err(BackupError::OccupiedDestination);
        }
    }
    if !database_path.is_file() {
        return Err(BackupError::Io(std::io::Error::new(
            std::io::ErrorKind::NotFound,
            "database file does not exist",
        )));
    }

    // Inspect the live database before creating the destination so a missing
    // component cannot leave a plausible-looking partial backup behind.
    let inspection = inspect_database(database_path)?;
    let tls_required = inspection.tls_enabled;
    match (tls_required, tls_dir) {
        (true, None) => return Err(BackupError::TlsRequired),
        (_, Some(tls_dir)) => {
            if !tls_dir.is_dir()
                || !tls_dir.join("key.pem").is_file()
                || !tls_dir.join("cert.pem").is_file()
            {
                return Err(BackupError::MissingTlsMaterial);
            }
            // Refuse a key/cert pair that cannot serve TLS. This catches a
            // half-restored directory before it is snapshotted.
            crate::restore::verify_tls_material(tls_dir)
                .map_err(BackupError::InvalidTlsMaterial)?;
        }
        _ => {}
    }
    if inspection.blob_rows > 0 && !blobs_dir.is_dir() {
        return Err(BackupError::MissingBlobTree);
    }
    if inspection.avatar_rows > 0 && !avatars_dir.is_dir() {
        return Err(BackupError::MissingAvatarTree);
    }
    if mode == BackupMode::Sealed && secret.is_none() {
        return Err(BackupError::Seal(SealError::InvalidPassphrase));
    }

    let destination_abs = absolute_path(destination)?;
    for source in [blobs_dir, avatars_dir] {
        if source.is_dir() && destination_abs.starts_with(fs::canonicalize(source)?) {
            return Err(BackupError::RecursiveDestination);
        }
    }
    if let Some(tls_dir) = tls_dir
        && destination_abs.starts_with(fs::canonicalize(tls_dir)?)
    {
        return Err(BackupError::RecursiveDestination);
    }

    if !destination.exists() {
        fs::create_dir_all(destination)?;
    }
    restrict_directory(destination)?;

    let result = write_backup(
        destination,
        database_path,
        tls_dir,
        blobs_dir,
        avatars_dir,
        &inspection,
        mode,
        secret,
    );
    if result.is_err() {
        // Never leave a directory that looks like a successful backup. If the
        // caller supplied an empty directory, restore it to empty.
        let _ = fs::remove_dir_all(destination);
        if destination_preexisting {
            let _ = fs::create_dir_all(destination);
            let _ = restrict_directory(destination);
        }
    }
    result
}

struct DatabaseInspection {
    tls_enabled: bool,
    blob_rows: i64,
    avatar_rows: i64,
    server_id: [u8; 16],
    layout_generation: Option<u64>,
    schema_generation: i64,
}

fn inspect_database(path: &Path) -> Result<DatabaseInspection, BackupError> {
    let mut header = [0_u8; 16];
    let mut file = fs::File::open(path)?;
    let header_read = file.read_exact(&mut header).is_ok();
    if !header_read || &header != SQLITE_HEADER {
        return Err(BackupError::NotSqlite);
    }
    drop(file);
    let connection = rusqlite::Connection::open(path)?;
    let tls_marker: Option<Vec<u8>> = connection
        .query_row(
            "SELECT value FROM server_meta WHERE key = 'tls_enabled'",
            [],
            |row| row.get(0),
        )
        .optional()?;
    let seed: Option<Vec<u8>> = connection
        .query_row(
            "SELECT value FROM server_meta WHERE key = 'server_seed'",
            [],
            |row| row.get(0),
        )
        .optional()?;
    let seed: [u8; 32] = seed
        .ok_or(BackupError::MissingServerIdentity)?
        .try_into()
        .map_err(|_| BackupError::MissingServerIdentity)?;
    let server_id = ServerIdentity::from_seed(&seed).server_id();
    let layout_generation: Option<Vec<u8>> = connection
        .query_row(
            "SELECT value FROM server_meta WHERE key = 'layout_generation'",
            [],
            |row| row.get(0),
        )
        .optional()?;
    let layout_generation = layout_generation.and_then(|bytes| {
        std::str::from_utf8(&bytes)
            .ok()
            .and_then(|text| text.trim().parse::<u64>().ok())
    });
    let schema_generation: i64 =
        connection.query_row("PRAGMA user_version", [], |row| row.get(0))?;
    let blob_rows: i64 =
        connection.query_row("SELECT COUNT(*) FROM blobs", [], |row| row.get(0))?;
    let avatar_rows: i64 = connection.query_row(
        "SELECT (SELECT COUNT(*) FROM avatars)
              + (SELECT COUNT(*) FROM group_avatars)
              + (SELECT COUNT(*) FROM server_avatars)",
        [],
        |row| row.get(0),
    )?;
    Ok(DatabaseInspection {
        tls_enabled: tls_marker.as_deref() == Some(b"1"),
        blob_rows,
        avatar_rows,
        server_id,
        layout_generation,
        schema_generation,
    })
}

#[allow(clippy::too_many_arguments)]
fn write_backup(
    destination: &Path,
    database_path: &Path,
    tls_dir: Option<&Path>,
    blobs_dir: &Path,
    avatars_dir: &Path,
    inspection: &DatabaseInspection,
    mode: BackupMode,
    secret: Option<BackupSecret<'_>>,
) -> Result<BackupReport, BackupError> {
    let database = destination.join(crate::restore::DATABASE_NAME);
    let connection = rusqlite::Connection::open(database_path)?;
    let database_text = database.to_string_lossy().to_string();
    connection.execute("VACUUM INTO ?1", rusqlite::params![database_text])?;
    restrict_file(&database)?;

    let mut files = Vec::new();
    // The sender-tag key and the group-sender sealing key must travel with the
    // database; without this file the restored relay fails closed and cannot
    // serve group senders. It stays outside the database so a DB-only dump
    // cannot recompute tags.
    let sender_key_source = crate::store::sender_tag_key_path(database_path);
    if !sender_key_source.is_file() {
        return Err(BackupError::MissingSenderTagKey);
    }
    let sender_key_name = format!("{}.sender-tag.key", crate::restore::DATABASE_NAME);
    let sender_key_destination = destination.join(&sender_key_name);
    fs::copy(&sender_key_source, &sender_key_destination)?;
    restrict_file(&sender_key_destination)?;
    sync_file(&sender_key_destination)?;
    files.push(ManifestFile {
        path: sender_key_name,
        sha256: hash_file(&sender_key_destination)?,
        bytes: fs::metadata(&sender_key_destination)?.len(),
    });
    let blobs = if blobs_dir.is_dir() {
        copy_tree(
            blobs_dir,
            &destination.join("blobs"),
            "blobs",
            Path::new(""),
            &mut files,
        )?
    } else {
        0
    };
    if (blobs as i64) < inspection.blob_rows {
        return Err(BackupError::ReferencedFilesMissing { kind: "blob" });
    }
    let avatars = if avatars_dir.is_dir() {
        copy_tree(
            avatars_dir,
            &destination.join("avatars"),
            "avatars",
            Path::new(""),
            &mut files,
        )?
    } else {
        0
    };
    if (avatars as i64) < inspection.avatar_rows {
        return Err(BackupError::ReferencedFilesMissing { kind: "avatar" });
    }
    let included_tls = if let Some(tls_dir) = tls_dir {
        copy_tree(
            tls_dir,
            &destination.join("tls"),
            "tls",
            Path::new(""),
            &mut files,
        )?;
        true
    } else {
        false
    };
    sync_file(&database)?;
    sync_directory(destination)?;

    let database_sha256 = hash_file(&database)?;
    let manifest = serde_json::json!({
        "schema": BACKUP_SCHEMA,
        "complete": true,
        "server_id": hex_bytes(&inspection.server_id),
        "database": "syna.db",
        "database_sha256": database_sha256,
        "blobs": blobs,
        "avatars": avatars,
        "tls": included_tls,
        "layout_generation": inspection.layout_generation,
        "schema_generation": inspection.schema_generation,
        "files": files,
        "created_at_ms": now_ms(),
        "sealed": mode == BackupMode::Sealed,
        "archive": if mode == BackupMode::Sealed {
            serde_json::Value::String(SEALED_FILE_NAME.to_owned())
        } else {
            serde_json::Value::Null
        },
        "stream_format": STREAM_FORMAT,
    });
    // Record the recipient mode in the public manifest (it holds no secret) so
    // an operator knows which key to fetch. Passphrase archives keep their
    // existing manifest bytes exactly.
    let mut manifest = manifest;
    if matches!(secret, Some(BackupSecret::Recipient(_))) {
        manifest["seal_mode"] = serde_json::Value::String("recipient".to_owned());
    }
    let manifest_path = destination.join("backup.json");
    let manifest_bytes = serde_json::to_vec_pretty(&manifest)?;
    fs::write(&manifest_path, &manifest_bytes)?;
    restrict_file(&manifest_path)?;
    sync_file(&manifest_path)?;
    sync_directory(destination)?;

    let mut sealed_archive = None;
    let mut sealed_bytes = 0;
    let mut plaintext_retained = mode == BackupMode::Unencrypted;
    if mode == BackupMode::Sealed {
        let secret = secret.ok_or(BackupError::Seal(SealError::InvalidPassphrase))?;
        sealed_bytes = seal_tree(destination, &manifest_bytes, secret)?;
        sealed_archive = Some(destination.join(SEALED_FILE_NAME));
        // Remove every plaintext copy: the archive is the backup.
        remove_staging(destination)?;
        plaintext_retained = false;
        sync_directory(destination)?;
    }

    // OPS-10: record a successful backup so the metrics document can report
    // backup age. This is a process-wide gauge with no path or identity data.
    let finished_at = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|elapsed| u64::try_from(elapsed.as_millis()).unwrap_or(u64::MAX))
        .unwrap_or(0);
    crate::api::record_backup(true, finished_at);

    Ok(BackupReport {
        destination: destination.to_path_buf(),
        database,
        blobs,
        avatars,
        included_tls,
        server_id: inspection.server_id,
        sealed_archive,
        sealed_bytes,
        plaintext_retained,
    })
}

/// Writes `backup.syna-backup` from the plaintext staging tree.
///
/// The plaintext is streamed through a canonical entry framing
/// (`"SYNATREE"`, kind, name length, body length, name, body) so restore does
/// not need a tar implementation, and the sealed bytes are written to a
/// temporary file that is fsynced and renamed into place.
fn seal_tree(
    destination: &Path,
    manifest_bytes: &[u8],
    secret: BackupSecret<'_>,
) -> Result<u64, BackupError> {
    let archive = destination.join(SEALED_FILE_NAME);
    let result = (|| -> Result<u64, BackupError> {
        let mut paths = Vec::new();
        collect_tree(destination, Path::new(""), &mut paths)?;
        paths.sort();
        let mut stream = Vec::new();
        write_stream_entry(&mut stream, b'f', "backup.json", manifest_bytes)?;
        for relative in &paths {
            if relative == Path::new("backup.json") {
                continue;
            }
            let path = destination.join(relative);
            let name = relative.to_string_lossy().replace('\\', "/");
            let body = fs::read(&path)?;
            write_stream_entry(&mut stream, b'f', &name, &body)?;
        }
        let mut archive_file = fs::File::create(&archive)?;
        restrict_file(&archive)?;
        let report = match secret {
            BackupSecret::Passphrase(passphrase) => {
                // Draw the salt first so the manifest MAC can be bound to it.
                let salt = seal::random_salt()?;
                let mac = seal::manifest_mac(passphrase.secret(), &salt, manifest_bytes);
                seal::seal_reader_with_salt(
                    &mut stream.as_slice(),
                    &mut archive_file,
                    passphrase.secret(),
                    mac,
                    salt,
                    seal::DEFAULT_CHUNK_BYTES,
                )?
            }
            BackupSecret::Recipient(recipient) => recipient::seal_reader_with_manifest(
                &mut stream.as_slice(),
                &mut archive_file,
                recipient.key(),
                manifest_bytes,
                seal::DEFAULT_CHUNK_BYTES,
            )?,
        };
        archive_file.sync_all()?;
        drop(archive_file);
        Ok(report.archive_bytes)
    })();
    if result.is_err() {
        let _ = fs::remove_file(&archive);
    }
    result
}

fn write_stream_entry(
    stream: &mut Vec<u8>,
    kind: u8,
    name: &str,
    body: &[u8],
) -> Result<(), BackupError> {
    let name_len = u32::try_from(name.len()).map_err(|_| BackupError::StagingChanged)?;
    let body_len = body.len() as u64;
    stream.extend_from_slice(b"SYNATREE");
    stream.push(kind);
    stream.extend_from_slice(&name_len.to_le_bytes());
    stream.extend_from_slice(&body_len.to_le_bytes());
    stream.extend_from_slice(name.as_bytes());
    stream.extend_from_slice(body);
    Ok(())
}

fn collect_tree(root: &Path, relative: &Path, paths: &mut Vec<PathBuf>) -> Result<(), BackupError> {
    let directory = root.join(relative);
    for entry in fs::read_dir(&directory)? {
        let entry = entry?;
        let file_type = entry.file_type()?;
        let child = relative.join(entry.file_name());
        if file_type.is_dir() {
            collect_tree(root, &child, paths)?;
        } else if file_type.is_file() {
            paths.push(child);
        } else {
            return Err(BackupError::UnsupportedSource);
        }
    }
    Ok(())
}

fn remove_staging(destination: &Path) -> Result<(), BackupError> {
    for entry in fs::read_dir(destination)? {
        let entry = entry?;
        let name = entry.file_name();
        // The archive is the backup. `backup.json` stays beside it: it holds
        // no secrets (only hashes, counts, and the server ID) and the GUI uses
        // it for retention and pre-restore checks. Restore authenticates the
        // copy inside the archive, not this one.
        if name == SEALED_FILE_NAME || name == "backup.json" {
            continue;
        }
        let file_type = entry.file_type()?;
        if file_type.is_dir() {
            fs::remove_dir_all(entry.path())?;
        } else {
            fs::remove_file(entry.path())?;
        }
    }
    Ok(())
}

fn copy_tree(
    source: &Path,
    destination: &Path,
    prefix: &str,
    relative: &Path,
    files: &mut Vec<ManifestFile>,
) -> Result<usize, std::io::Error> {
    fs::create_dir_all(destination)?;
    restrict_directory(destination)?;
    let mut copied = 0;
    for entry in fs::read_dir(source)? {
        let entry = entry?;
        let target = destination.join(entry.file_name());
        let file_type = entry.file_type()?;
        if file_type.is_dir() {
            copied += copy_tree(
                &entry.path(),
                &target,
                prefix,
                &relative.join(entry.file_name()),
                files,
            )?;
        } else if file_type.is_file() {
            fs::copy(entry.path(), &target)?;
            restrict_file(&target)?;
            sync_file(&target)?;
            let manifest_path = Path::new(prefix)
                .join(relative)
                .join(entry.file_name())
                .to_string_lossy()
                .replace('\\', "/");
            files.push(ManifestFile {
                path: manifest_path,
                sha256: hash_file(&target)?,
                bytes: fs::metadata(&target)?.len(),
            });
            copied += 1;
        } else {
            return Err(std::io::Error::other(
                "backup source contains a symlink or special file",
            ));
        }
    }
    sync_directory(destination)?;
    Ok(copied)
}

fn absolute_path(path: &Path) -> Result<PathBuf, std::io::Error> {
    if path.exists() {
        return fs::canonicalize(path);
    }
    let parent = path.parent().unwrap_or_else(|| Path::new("."));
    Ok(fs::canonicalize(parent)?.join(path.file_name().unwrap_or_default()))
}

fn hash_file(path: &Path) -> Result<String, std::io::Error> {
    let mut file = fs::File::open(path)?;
    let mut hasher = sha2::Sha256::new();
    let mut buffer = [0_u8; 64 * 1024];
    loop {
        use sha2::Digest;
        let read = file.read(&mut buffer)?;
        if read == 0 {
            break;
        }
        hasher.update(&buffer[..read]);
    }
    use sha2::Digest;
    Ok(hex_bytes(&hasher.finalize()))
}

fn hex_bytes(bytes: &[u8]) -> String {
    const DIGITS: &[u8; 16] = b"0123456789abcdef";
    let mut output = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        output.push(char::from(DIGITS[usize::from(byte >> 4)]));
        output.push(char::from(DIGITS[usize::from(byte & 0x0f)]));
    }
    output
}

fn now_ms() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map_or(0, |duration| duration.as_millis() as u64)
}

/// Records whether the relay is serving TLS in the SQLite metadata. Backup
/// uses this marker to fail closed when TLS material is omitted.
pub fn record_tls_enabled(
    connection: &rusqlite::Connection,
    enabled: bool,
) -> Result<(), rusqlite::Error> {
    connection.execute(
        "INSERT INTO server_meta (key, value) VALUES ('tls_enabled', ?1)
         ON CONFLICT(key) DO UPDATE SET value = excluded.value",
        rusqlite::params![if enabled {
            b"1".as_slice()
        } else {
            b"0".as_slice()
        }],
    )?;
    Ok(())
}

/// On-disk layout generation this build understands, recorded in
/// `server_meta` the first time a database is opened.
///
/// Restore records the generation in the manifest and refuses a snapshot whose
/// database generation does not match, so a snapshot from a different layout
/// cannot be restored silently. Bump it when a live directory layout changes in
/// a way that a backup must know about.
pub const LAYOUT_GENERATION: u64 = 1;

/// Stores `generation` if the database has no layout generation yet. An existing
/// (possibly newer) value is never lowered.
pub fn record_layout_generation(
    connection: &rusqlite::Connection,
    generation: u64,
) -> Result<(), rusqlite::Error> {
    connection.execute(
        "INSERT OR IGNORE INTO server_meta (key, value) VALUES ('layout_generation', ?1)",
        rusqlite::params![generation.to_string().into_bytes()],
    )?;
    Ok(())
}

/// Re-exported so restore can fsync directories with the same helper.
#[cfg(test)]
mod tests {
    use super::*;

    fn database(root: &Path, tls_enabled: bool) -> PathBuf {
        let database = root.join("live.db");
        let connection = rusqlite::Connection::open(&database).unwrap();
        connection
            .execute_batch("CREATE TABLE t (v TEXT); INSERT INTO t VALUES ('one');")
            .unwrap();
        connection
            .execute_batch(
                "CREATE TABLE IF NOT EXISTS server_meta (
                     key TEXT PRIMARY KEY,
                     value BLOB NOT NULL
                 ) STRICT;
                 CREATE TABLE IF NOT EXISTS blobs (id TEXT PRIMARY KEY);
                 CREATE TABLE IF NOT EXISTS avatars (avatar_id TEXT PRIMARY KEY);
                 CREATE TABLE IF NOT EXISTS group_avatars (avatar_id TEXT PRIMARY KEY);
                 CREATE TABLE IF NOT EXISTS server_avatars (avatar_id TEXT PRIMARY KEY);
                 CREATE TABLE IF NOT EXISTS identities (
                     syna_id TEXT PRIMARY KEY,
                     bundle BLOB NOT NULL,
                     role TEXT NOT NULL,
                     created_at INTEGER NOT NULL
                 );
                 PRAGMA user_version = 4;",
            )
            .unwrap();
        let seed = vec![7_u8; 32];
        connection
            .execute(
                "INSERT INTO server_meta (key, value) VALUES ('server_seed', ?1)",
                rusqlite::params![seed],
            )
            .unwrap();
        record_tls_enabled(&connection, tls_enabled).unwrap();
        let key = crate::store::sender_tag_key_path(&database);
        fs::write(&key, [0x5A_u8; 32]).unwrap();
        database
    }

    fn plaintext(root: &Path, tls: bool) -> (PathBuf, PathBuf, PathBuf, PathBuf) {
        let database = database(root, tls);
        let blobs = root.join("blobs");
        fs::create_dir_all(&blobs).unwrap();
        fs::write(blobs.join("b1"), b"blob").unwrap();
        let avatars = root.join("avatars");
        fs::create_dir_all(&avatars).unwrap();
        fs::write(avatars.join("a1"), b"avatar").unwrap();
        (database, blobs, avatars, root.join("tls"))
    }

    #[test]
    fn encrypted_backup_contains_only_the_sealed_archive() {
        let root = tempfile::tempdir().unwrap();
        let (database, blobs, avatars, _tls) = plaintext(root.path(), false);
        let destination = root.path().join("backup");
        let passphrase = BackupPassphrase::from_secret(b"correct horse battery staple");
        let report = create_backup(
            &destination,
            &database,
            None,
            &blobs,
            &avatars,
            BackupMode::Sealed,
            Some(BackupSecret::Passphrase(&passphrase)),
        )
        .unwrap();
        assert_eq!(report.blobs, 1);
        assert_eq!(report.avatars, 1);
        assert!(!report.included_tls);
        assert!(!report.plaintext_retained);
        assert!(report.sealed_bytes > 0);
        let mut entries: Vec<_> = fs::read_dir(&destination)
            .unwrap()
            .map(|entry| entry.unwrap().file_name())
            .collect();
        entries.sort();
        assert_eq!(
            entries,
            vec![
                std::ffi::OsString::from("backup.json"),
                std::ffi::OsString::from(SEALED_FILE_NAME)
            ]
        );
        // The public manifest stays readable but holds no key material.
        let public_manifest = fs::read_to_string(destination.join("backup.json")).unwrap();
        assert!(public_manifest.contains("\"sealed\": true"));
        assert!(!public_manifest.contains("server_seed"));
        assert!(!public_manifest.contains("PRIVATE KEY"));
        let bytes = fs::read(destination.join(SEALED_FILE_NAME)).unwrap();
        assert!(bytes.starts_with(b"SYNABKP\0"));
        // The server seed must not appear anywhere in the archive.
        assert!(
            !bytes.windows(32).any(|window| window == [7_u8; 32]),
            "sealed backup leaked the server seed"
        );
    }

    #[test]
    fn encrypted_backup_round_trips_through_restore() {
        let root = tempfile::tempdir().unwrap();
        let (database, blobs, avatars, _tls) = plaintext(root.path(), false);
        let destination = root.path().join("backup");
        let passphrase = BackupPassphrase::from_secret(b"restore me");
        create_backup(
            &destination,
            &database,
            None,
            &blobs,
            &avatars,
            BackupMode::Sealed,
            Some(BackupSecret::Passphrase(&passphrase)),
        )
        .unwrap();
        let verified =
            crate::restore::open_and_verify(&destination, Some(passphrase.secret()), None, false)
                .unwrap();
        assert!(verified.sealed);
        assert_eq!(verified.manifest.server_id.len(), 32);
        let restored_db = verified.tree.path().join("syna.db");
        let connection = rusqlite::Connection::open(&restored_db).unwrap();
        let value: String = connection
            .query_row("SELECT v FROM t", [], |row| row.get(0))
            .unwrap();
        assert_eq!(value, "one");
        assert!(verified.tree.path().join("blobs/b1").is_file());
        // The sender-tag key travels with the backup but not inside the DB.
        assert!(
            verified
                .tree
                .path()
                .join("syna.db.sender-tag.key")
                .is_file()
        );
        let raw_key: Option<Vec<u8>> = connection
            .query_row(
                "SELECT value FROM server_meta WHERE key = 'sender_tag_key'",
                [],
                |row| row.get(0),
            )
            .optional()
            .unwrap();
        assert!(raw_key.is_none());
    }

    #[test]
    fn wrong_passphrase_cannot_restore() {
        let root = tempfile::tempdir().unwrap();
        let (database, blobs, avatars, _tls) = plaintext(root.path(), false);
        let destination = root.path().join("backup");
        let passphrase = BackupPassphrase::from_secret(b"right");
        create_backup(
            &destination,
            &database,
            None,
            &blobs,
            &avatars,
            BackupMode::Sealed,
            Some(BackupSecret::Passphrase(&passphrase)),
        )
        .unwrap();
        let error =
            crate::restore::open_and_verify(&destination, Some(b"wrong"), None, false).unwrap_err();
        assert!(matches!(
            error,
            crate::restore::RestoreError::Seal(SealError::WrongPassphraseOrHeader)
        ));
    }

    #[test]
    fn sealed_backup_requires_a_passphrase() {
        let root = tempfile::tempdir().unwrap();
        let (database, blobs, avatars, _tls) = plaintext(root.path(), false);
        let error = create_backup(
            &root.path().join("backup"),
            &database,
            None,
            &blobs,
            &avatars,
            BackupMode::Sealed,
            None,
        )
        .unwrap_err();
        assert!(matches!(
            error,
            BackupError::Seal(SealError::InvalidPassphrase)
        ));
        assert!(!root.path().join("backup").exists());
    }

    #[test]
    fn unencrypted_mode_keeps_a_plaintext_tree() {
        let root = tempfile::tempdir().unwrap();
        let (database, blobs, avatars, _tls) = plaintext(root.path(), false);
        let destination = root.path().join("backup");
        let report = create_backup(
            &destination,
            &database,
            None,
            &blobs,
            &avatars,
            BackupMode::Unencrypted,
            None,
        )
        .unwrap();
        assert!(report.plaintext_retained);
        assert!(report.sealed_archive.is_none());
        let manifest: serde_json::Value =
            serde_json::from_slice(&fs::read(destination.join("backup.json")).unwrap()).unwrap();
        assert_eq!(manifest["schema"], BACKUP_SCHEMA);
        assert_eq!(manifest["complete"], true);
        assert_eq!(manifest["sealed"], false);
        assert_eq!(manifest["layout_generation"], serde_json::Value::Null);
        assert_eq!(manifest["schema_generation"], 4);
        assert_eq!(manifest["server_id"].as_str().unwrap().len(), 32);
        assert!(
            manifest["files"]
                .as_array()
                .unwrap()
                .iter()
                .any(|file| file["path"] == "blobs/b1"
                    && file["sha256"].as_str().unwrap().len() == 64)
        );
    }

    #[test]
    fn occupied_destination_is_rejected() {
        let root = tempfile::tempdir().unwrap();
        let (database, blobs, avatars, _tls) = plaintext(root.path(), false);
        let destination = root.path().join("backup");
        fs::create_dir_all(&destination).unwrap();
        fs::write(destination.join("existing"), b"x").unwrap();
        let error = create_backup(
            &destination,
            &database,
            None,
            &blobs,
            &avatars,
            BackupMode::Unencrypted,
            None,
        )
        .unwrap_err();
        assert!(matches!(error, BackupError::OccupiedDestination));
    }

    #[test]
    fn tls_enabled_without_key_material_is_rejected() {
        let root = tempfile::tempdir().unwrap();
        let (database, blobs, avatars, _tls) = plaintext(root.path(), true);
        let error = create_backup(
            &root.path().join("backup"),
            &database,
            None,
            &blobs,
            &avatars,
            BackupMode::Unencrypted,
            None,
        )
        .unwrap_err();
        assert!(matches!(error, BackupError::TlsRequired));
    }

    #[test]
    fn tls_required_by_database_even_with_empty_tls_dir() {
        let root = tempfile::tempdir().unwrap();
        let (database, blobs, avatars, tls) = plaintext(root.path(), true);
        fs::create_dir_all(&tls).unwrap();
        let error = create_backup(
            &root.path().join("backup"),
            &database,
            Some(&tls),
            &blobs,
            &avatars,
            BackupMode::Unencrypted,
            None,
        )
        .unwrap_err();
        assert!(matches!(error, BackupError::MissingTlsMaterial));
    }

    #[test]
    fn mismatched_tls_key_and_certificate_are_rejected() {
        let root = tempfile::tempdir().unwrap();
        let (database, blobs, avatars, tls) = plaintext(root.path(), true);
        fs::create_dir_all(&tls).unwrap();
        let first = crate::tls::ensure(&tls).unwrap();
        assert!(first.certificate.exists());
        // Replace the key with a fresh one: the pair no longer matches.
        let other = rcgen::KeyPair::generate().unwrap();
        fs::write(tls.join("key.pem"), other.serialize_pem()).unwrap();
        let error = create_backup(
            &root.path().join("backup"),
            &database,
            Some(&tls),
            &blobs,
            &avatars,
            BackupMode::Unencrypted,
            None,
        )
        .unwrap_err();
        assert!(matches!(error, BackupError::InvalidTlsMaterial(_)));
    }

    #[test]
    fn destination_inside_blob_tree_is_rejected() {
        let root = tempfile::tempdir().unwrap();
        let (database, blobs, avatars, _tls) = plaintext(root.path(), false);
        let error = create_backup(
            &blobs.join("backup"),
            &database,
            None,
            &blobs,
            &avatars,
            BackupMode::Unencrypted,
            None,
        )
        .unwrap_err();
        assert!(matches!(error, BackupError::RecursiveDestination));
    }

    #[test]
    fn referenced_blob_tree_missing_fails_closed() {
        let root = tempfile::tempdir().unwrap();
        let database = database(root.path(), false);
        let connection = rusqlite::Connection::open(&database).unwrap();
        connection
            .execute("INSERT INTO blobs (id) VALUES ('abc')", [])
            .unwrap();
        drop(connection);
        let error = create_backup(
            &root.path().join("backup"),
            &database,
            None,
            &root.path().join("blobs"),
            &root.path().join("avatars"),
            BackupMode::Unencrypted,
            None,
        )
        .unwrap_err();
        assert!(matches!(error, BackupError::MissingBlobTree));
        assert!(!root.path().join("backup").exists());
    }

    #[test]
    fn partial_destination_is_removed_on_failure() {
        let root = tempfile::tempdir().unwrap();
        let (database, blobs, avatars, _tls) = plaintext(root.path(), true);
        let destination = root.path().join("backup");
        let error = create_backup(
            &destination,
            &database,
            None,
            &blobs,
            &avatars,
            BackupMode::Unencrypted,
            None,
        )
        .unwrap_err();
        assert!(matches!(error, BackupError::TlsRequired));
        assert!(!destination.exists());
    }

    #[test]
    fn non_sqlite_database_is_rejected() {
        let root = tempfile::tempdir().unwrap();
        let database = root.path().join("live.db");
        fs::write(&database, b"not a database").unwrap();
        let error = create_backup(
            &root.path().join("backup"),
            &database,
            None,
            &root.path().join("blobs"),
            &root.path().join("avatars"),
            BackupMode::Unencrypted,
            None,
        )
        .unwrap_err();
        assert!(matches!(error, BackupError::NotSqlite));
    }

    #[cfg(unix)]
    #[test]
    fn passphrase_file_must_be_private() {
        use std::os::unix::fs::PermissionsExt;
        let root = tempfile::tempdir().unwrap();
        let path = root.path().join("passphrase");
        fs::write(&path, b"secret\n").unwrap();
        fs::set_permissions(&path, fs::Permissions::from_mode(0o644)).unwrap();
        let error = BackupPassphrase::from_file(&path).unwrap_err();
        assert!(matches!(error, BackupError::PassphraseFile(_)));
        fs::set_permissions(&path, fs::Permissions::from_mode(0o600)).unwrap();
        let passphrase = BackupPassphrase::from_file(&path).unwrap();
        assert_eq!(passphrase.secret(), b"secret");
        assert_eq!(passphrase.source(), PassphraseSource::File);
    }

    #[cfg(unix)]
    #[test]
    fn empty_passphrase_file_is_rejected() {
        use std::os::unix::fs::PermissionsExt;
        let root = tempfile::tempdir().unwrap();
        let path = root.path().join("passphrase");
        fs::write(&path, b"\n").unwrap();
        fs::set_permissions(&path, fs::Permissions::from_mode(0o600)).unwrap();
        assert!(BackupPassphrase::from_file(&path).is_err());
    }

    #[test]
    fn debug_output_hides_the_passphrase() {
        let passphrase = BackupPassphrase::from_secret(b"hunter2");
        let text = format!("{passphrase:?}");
        assert!(!text.contains("hunter2"));
        assert!(text.contains("<hidden>"));
    }

    fn recipient_pair() -> (BackupRecipient, crate::recipient::RecipientPrivateKey) {
        let (private, public) = crate::recipient::generate_keypair().unwrap();
        (
            BackupRecipient::from_hex(&public.to_hex()).unwrap(),
            private,
        )
    }

    fn recipient_backup(root: &Path, recipient: &BackupRecipient) -> PathBuf {
        let (database, blobs, avatars, _tls) = plaintext(root, false);
        let destination = root.join("backup");
        create_backup(
            &destination,
            &database,
            None,
            &blobs,
            &avatars,
            BackupMode::Sealed,
            Some(BackupSecret::Recipient(recipient)),
        )
        .unwrap();
        destination
    }

    #[test]
    fn recipient_backup_round_trips_through_restore() {
        let root = tempfile::tempdir().unwrap();
        let (recipient, private) = recipient_pair();
        let destination = recipient_backup(root.path(), &recipient);
        let verified =
            crate::restore::open_and_verify(&destination, None, Some(&private), false).unwrap();
        assert!(verified.sealed);
        let restored_db = verified.tree.path().join("syna.db");
        let connection = rusqlite::Connection::open(&restored_db).unwrap();
        let value: String = connection
            .query_row("SELECT v FROM t", [], |row| row.get(0))
            .unwrap();
        assert_eq!(value, "one");
        assert!(verified.tree.path().join("blobs/b1").is_file());
        assert!(
            verified
                .tree
                .path()
                .join("syna.db.sender-tag.key")
                .is_file()
        );
        // The public manifest names the mode but holds no key material.
        let public_manifest = fs::read_to_string(destination.join("backup.json")).unwrap();
        assert!(public_manifest.contains("\"seal_mode\": \"recipient\""));
        assert!(!public_manifest.contains(&private.public_key().unwrap().to_hex()));
    }

    #[test]
    fn recipient_archive_is_version_two_with_suite_one() {
        let root = tempfile::tempdir().unwrap();
        let (recipient, _private) = recipient_pair();
        let destination = recipient_backup(root.path(), &recipient);
        let bytes = fs::read(destination.join(SEALED_FILE_NAME)).unwrap();
        assert_eq!(&bytes[..8], b"SYNABKP\0");
        assert_eq!(&bytes[8..10], &2_u16.to_be_bytes());
        assert_eq!(&bytes[10..12], &1_u16.to_be_bytes());
    }

    #[test]
    fn passphrase_archive_keeps_version_one_and_refuses_a_recipient_key() {
        let root = tempfile::tempdir().unwrap();
        let (database, blobs, avatars, _tls) = plaintext(root.path(), false);
        let destination = root.path().join("backup");
        let passphrase = BackupPassphrase::from_secret(b"keep version one");
        create_backup(
            &destination,
            &database,
            None,
            &blobs,
            &avatars,
            BackupMode::Sealed,
            Some(BackupSecret::Passphrase(&passphrase)),
        )
        .unwrap();
        let bytes = fs::read(destination.join(SEALED_FILE_NAME)).unwrap();
        assert_eq!(&bytes[8..10], &1_u16.to_be_bytes());
        // And the archive still restores with the passphrase.
        crate::restore::open_and_verify(&destination, Some(passphrase.secret()), None, false)
            .unwrap();
        // A recipient key is the wrong key type for a version-1 archive.
        let (_recipient, private) = recipient_pair();
        let error =
            crate::restore::open_and_verify(&destination, None, Some(&private), false).unwrap_err();
        assert!(
            matches!(
                error,
                crate::restore::RestoreError::Seal(SealError::PassphraseArchive)
            ),
            "{error}"
        );
    }

    #[test]
    fn wrong_recipient_key_cannot_restore() {
        let root = tempfile::tempdir().unwrap();
        let (recipient, _private) = recipient_pair();
        let destination = recipient_backup(root.path(), &recipient);
        let (_, wrong) = recipient_pair();
        let error =
            crate::restore::open_and_verify(&destination, None, Some(&wrong), false).unwrap_err();
        assert!(
            matches!(
                error,
                crate::restore::RestoreError::Seal(SealError::WrongRecipientKey)
            ),
            "{error}"
        );
    }

    #[test]
    fn recipient_archive_is_refused_with_a_passphrase() {
        let root = tempfile::tempdir().unwrap();
        let (recipient, _private) = recipient_pair();
        let destination = recipient_backup(root.path(), &recipient);
        let error =
            crate::restore::open_and_verify(&destination, Some(b"a passphrase"), None, false)
                .unwrap_err();
        assert!(
            matches!(
                error,
                crate::restore::RestoreError::Seal(SealError::RecipientArchive)
            ),
            "{error}"
        );
    }

    #[test]
    fn recipient_archive_without_any_key_is_refused() {
        let root = tempfile::tempdir().unwrap();
        let (recipient, _private) = recipient_pair();
        let destination = recipient_backup(root.path(), &recipient);
        let error = crate::restore::open_and_verify(&destination, None, None, false).unwrap_err();
        assert!(
            matches!(
                error,
                crate::restore::RestoreError::Seal(SealError::InvalidRecipientKey(_))
            ),
            "{error}"
        );
    }

    #[test]
    fn tampered_recipient_archive_fails_closed() {
        let root = tempfile::tempdir().unwrap();
        let (recipient, private) = recipient_pair();
        let destination = recipient_backup(root.path(), &recipient);
        let archive = destination.join(SEALED_FILE_NAME);
        let mut bytes = fs::read(&archive).unwrap();
        let last = bytes.len() - 1;
        bytes[last] ^= 1;
        fs::write(&archive, &bytes).unwrap();
        let error =
            crate::restore::open_and_verify(&archive, None, Some(&private), false).unwrap_err();
        assert!(
            matches!(
                error,
                crate::restore::RestoreError::Seal(SealError::Damaged | SealError::Integrity)
            ),
            "{error}"
        );
    }

    #[cfg(unix)]
    #[test]
    fn recipient_public_key_file_must_be_private() {
        use std::os::unix::fs::PermissionsExt;
        let root = tempfile::tempdir().unwrap();
        let (_, public) = crate::recipient::generate_keypair().unwrap();
        let path = root.path().join("recipient.pub");
        fs::write(&path, format!("{}\n", public.to_hex())).unwrap();
        fs::set_permissions(&path, fs::Permissions::from_mode(0o644)).unwrap();
        assert!(BackupRecipient::from_file(&path).is_err());
        fs::set_permissions(&path, fs::Permissions::from_mode(0o600)).unwrap();
        let recipient = BackupRecipient::from_file(&path).unwrap();
        assert_eq!(recipient.public_hex(), public.to_hex());
    }
}
