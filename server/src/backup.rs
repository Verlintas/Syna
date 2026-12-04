//! Hot backup for a self-hosted Syna relay.
//!
//! A backup contains the SQLite database snapshot, the TLS identity, encrypted
//! blob files, and avatar files. It contains private key material and must be
//! stored with the same care as the live server directory.
//!
//! The backup fails closed: a database that says TLS was enabled without TLS
//! material, or that references blob/avatar rows whose trees are missing, is an
//! error rather than a silently incomplete backup. The manifest records the
//! schema version, server ID, and a SHA-256 for every copied file.

use rusqlite::OptionalExtension;
use std::fs;
use std::io::Read;
use std::path::{Path, PathBuf};
use syna_core::server_identity::ServerIdentity;
use thiserror::Error;

/// Current backup manifest schema version.
pub const BACKUP_SCHEMA: u32 = 1;

/// A completed backup.
#[derive(Debug)]
pub struct BackupReport {
    /// Destination directory.
    pub destination: PathBuf,
    /// Database snapshot path.
    pub database: PathBuf,
    /// Number of copied blob files.
    pub blobs: usize,
    /// Number of copied avatar files.
    pub avatars: usize,
    /// Whether a TLS directory was included.
    pub included_tls: bool,
    /// Server identifier recorded in the manifest.
    pub server_id: [u8; 16],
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
    /// The database lacks the persisted server identity seed.
    #[error("database does not contain the server identity seed")]
    MissingServerIdentity,
    /// The source tree contains a symlink or special file.
    #[error("backup source contains an unsupported symlink or special file")]
    UnsupportedSource,
}

/// Creates a complete hot backup at `destination`.
///
/// The destination must not already contain files. The server may keep running;
/// SQLite's `VACUUM INTO` produces a consistent database snapshot. Blob and
/// avatar files are immutable once committed, so copying them while the relay
/// runs is safe; TLS material is immutable after startup.
pub fn create_backup(
    destination: &Path,
    database_path: &Path,
    tls_dir: Option<&Path>,
    blobs_dir: &Path,
    avatars_dir: &Path,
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
        }
        _ => {}
    }
    if inspection.blob_rows > 0 && !blobs_dir.is_dir() {
        return Err(BackupError::MissingBlobTree);
    }
    if inspection.avatar_rows > 0 && !avatars_dir.is_dir() {
        return Err(BackupError::MissingAvatarTree);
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
}

fn inspect_database(path: &Path) -> Result<DatabaseInspection, BackupError> {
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
    })
}

fn write_backup(
    destination: &Path,
    database_path: &Path,
    tls_dir: Option<&Path>,
    blobs_dir: &Path,
    avatars_dir: &Path,
    inspection: &DatabaseInspection,
) -> Result<BackupReport, BackupError> {
    let database = destination.join("syna.db");
    let connection = rusqlite::Connection::open(database_path)?;
    let database_text = database.to_string_lossy().to_string();
    connection.execute("VACUUM INTO ?1", rusqlite::params![database_text])?;
    restrict_file(&database)?;

    let mut files = Vec::new();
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
    sync_dir(destination)?;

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
        "files": files,
        "created_at_ms": now_ms(),
    });
    let manifest_path = destination.join("backup.json");
    fs::write(&manifest_path, serde_json::to_vec_pretty(&manifest)?)?;
    restrict_file(&manifest_path)?;
    sync_file(&manifest_path)?;
    sync_dir(destination)?;

    Ok(BackupReport {
        destination: destination.to_path_buf(),
        database,
        blobs,
        avatars,
        included_tls,
        server_id: inspection.server_id,
    })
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
    sync_dir(destination)?;
    Ok(copied)
}

fn absolute_path(path: &Path) -> Result<PathBuf, std::io::Error> {
    if path.exists() {
        return fs::canonicalize(path);
    }
    let parent = path.parent().unwrap_or_else(|| Path::new("."));
    Ok(fs::canonicalize(parent)?.join(path.file_name().unwrap_or_default()))
}

fn sync_file(path: &Path) -> Result<(), std::io::Error> {
    // Windows rejects `sync_all` on a handle opened read-only (FlushFileBuffers
    // needs write access) with `PermissionDenied`, so open for writing. The
    // backup destination is created by us and is always writable.
    let file = fs::OpenOptions::new().write(true).open(path)?;
    file.sync_all()
}

fn sync_dir(path: &Path) -> Result<(), std::io::Error> {
    #[cfg(unix)]
    {
        let directory = fs::File::open(path)?;
        directory.sync_all()?;
    }
    #[cfg(not(unix))]
    {
        let _ = path;
    }
    Ok(())
}

fn hash_file(path: &Path) -> Result<String, std::io::Error> {
    let mut file = fs::File::open(path)?;
    let mut hasher = sha2::Sha256::new();
    let mut buffer = [0_u8; 64 * 1024];
    loop {
        let read = file.read(&mut buffer)?;
        if read == 0 {
            break;
        }
        use sha2::Digest;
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

fn restrict_directory(path: &Path) -> Result<(), std::io::Error> {
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(path, fs::Permissions::from_mode(0o700))?;
    }
    #[cfg(not(unix))]
    {
        let _ = path;
    }
    Ok(())
}

fn restrict_file(path: &Path) -> Result<(), std::io::Error> {
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(path, fs::Permissions::from_mode(0o600))?;
    }
    #[cfg(not(unix))]
    {
        let _ = path;
    }
    Ok(())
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
                 CREATE TABLE IF NOT EXISTS server_avatars (avatar_id TEXT PRIMARY KEY);",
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
        database
    }

    #[test]
    fn backup_copies_database_and_files() {
        let root = tempfile::tempdir().unwrap();
        let database = database(root.path(), false);
        let blobs = root.path().join("blobs");
        fs::create_dir_all(&blobs).unwrap();
        fs::write(blobs.join("b1"), b"blob").unwrap();
        let avatars = root.path().join("avatars");
        fs::create_dir_all(&avatars).unwrap();
        fs::write(avatars.join("a1"), b"avatar").unwrap();

        let destination = root.path().join("backup");
        let report = create_backup(&destination, &database, None, &blobs, &avatars).unwrap();
        assert_eq!(report.blobs, 1);
        assert_eq!(report.avatars, 1);
        assert!(!report.included_tls);
        let backup = rusqlite::Connection::open(report.database).unwrap();
        let value: String = backup
            .query_row("SELECT v FROM t", [], |row| row.get(0))
            .unwrap();
        assert_eq!(value, "one");
        let manifest: serde_json::Value =
            serde_json::from_slice(&fs::read(destination.join("backup.json")).unwrap()).unwrap();
        assert_eq!(manifest["schema"], BACKUP_SCHEMA);
        assert_eq!(manifest["complete"], true);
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
        let database = database(root.path(), false);
        let destination = root.path().join("backup");
        fs::create_dir_all(&destination).unwrap();
        fs::write(destination.join("existing"), b"x").unwrap();
        let error = create_backup(
            &destination,
            &database,
            None,
            &root.path().join("blobs"),
            &root.path().join("avatars"),
        )
        .unwrap_err();
        assert!(matches!(error, BackupError::OccupiedDestination));
    }

    #[test]
    fn tls_enabled_without_key_material_is_rejected() {
        let root = tempfile::tempdir().unwrap();
        let database = database(root.path(), true);
        let error = create_backup(
            &root.path().join("backup"),
            &database,
            None,
            &root.path().join("blobs"),
            &root.path().join("avatars"),
        )
        .unwrap_err();
        assert!(matches!(error, BackupError::TlsRequired));
    }

    #[test]
    fn tls_required_by_database_even_with_empty_tls_dir() {
        let root = tempfile::tempdir().unwrap();
        let database = database(root.path(), true);
        let tls = root.path().join("tls");
        fs::create_dir_all(&tls).unwrap();
        let error = create_backup(
            &root.path().join("backup"),
            &database,
            Some(&tls),
            &root.path().join("blobs"),
            &root.path().join("avatars"),
        )
        .unwrap_err();
        assert!(matches!(error, BackupError::MissingTlsMaterial));
    }

    #[test]
    fn destination_inside_blob_tree_is_rejected() {
        let root = tempfile::tempdir().unwrap();
        let database = database(root.path(), false);
        let blobs = root.path().join("blobs");
        fs::create_dir_all(&blobs).unwrap();
        let error = create_backup(
            &blobs.join("backup"),
            &database,
            None,
            &blobs,
            &root.path().join("avatars"),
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
        )
        .unwrap_err();
        assert!(matches!(error, BackupError::MissingBlobTree));
        assert!(!root.path().join("backup").exists());
    }

    #[test]
    fn partial_destination_is_removed_on_failure() {
        let root = tempfile::tempdir().unwrap();
        let database = database(root.path(), true);
        let destination = root.path().join("backup");
        let error = create_backup(
            &destination,
            &database,
            None,
            &root.path().join("blobs"),
            &root.path().join("avatars"),
        )
        .unwrap_err();
        assert!(matches!(error, BackupError::TlsRequired));
        assert!(!destination.exists());
    }
}
