//! Hot backup for a self-hosted Syna relay.
//!
//! A backup contains the SQLite database snapshot, the TLS identity, encrypted
//! blob files, and avatar files. It contains private key material and must be
//! stored with the same care as the live server directory.

use std::fs;
use std::path::{Path, PathBuf};
use syna_core::crypto::sha256;
use thiserror::Error;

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
}

/// Backup errors.
#[derive(Debug, Error)]
pub enum BackupError {
    /// Filesystem failure.
    #[error("backup filesystem error: {0}")]
    Io(#[from] std::io::Error),
    /// SQLite snapshot failed.
    #[error("backup database error: {0}")]
    Database(#[from] rusqlite::Error),
    /// The destination is not empty or cannot be used.
    #[error("backup destination must be a new or empty directory")]
    OccupiedDestination,
    /// The destination is inside a source tree (recursive copy risk).
    #[error("backup destination must not be inside the database, blob, avatar, or TLS tree")]
    RecursiveDestination,
    /// TLS was enabled but its key material is incomplete.
    #[error("TLS backup requires tls/key.pem and tls/cert.pem")]
    MissingTlsMaterial,
    /// The source tree contains a symlink or special file.
    #[error("backup source contains an unsupported symlink or special file")]
    UnsupportedSource,
}

/// Creates a complete hot backup at `destination`.
///
/// The destination must not already contain files. The server may keep running;
/// SQLite's `VACUUM INTO` produces a consistent database snapshot. TLS, blob,
/// and avatar directories are copied as-is.
pub fn create_backup(
    destination: &Path,
    database_path: &Path,
    tls_dir: Option<&Path>,
    blobs_dir: &Path,
    avatars_dir: &Path,
) -> Result<BackupReport, BackupError> {
    if destination.exists() {
        let mut entries = fs::read_dir(destination)?;
        if entries.next().is_some() {
            return Err(BackupError::OccupiedDestination);
        }
    } else {
        fs::create_dir_all(destination)?;
    }
    restrict_directory(destination)?;
    if !database_path.is_file() {
        return Err(BackupError::Io(std::io::Error::new(
            std::io::ErrorKind::NotFound,
            "database file does not exist",
        )));
    }
    let destination_abs = absolute_path(destination)?;
    for source in [blobs_dir, avatars_dir] {
        if source.is_dir() && destination_abs.starts_with(fs::canonicalize(source)?) {
            return Err(BackupError::RecursiveDestination);
        }
    }
    if let Some(tls_dir) = tls_dir
        && tls_dir.is_dir()
        && destination_abs.starts_with(fs::canonicalize(tls_dir)?)
    {
        return Err(BackupError::RecursiveDestination);
    }

    let database = destination.join("syna.db");
    let connection = rusqlite::Connection::open(database_path)?;
    let database_text = database.to_string_lossy().to_string();
    connection.execute("VACUUM INTO ?1", rusqlite::params![database_text])?;
    restrict_file(&database)?;

    let blobs = if blobs_dir.is_dir() {
        copy_tree(blobs_dir, &destination.join("blobs"))?
    } else {
        0
    };
    let avatars = if avatars_dir.is_dir() {
        copy_tree(avatars_dir, &destination.join("avatars"))?
    } else {
        0
    };
    let included_tls = if let Some(tls_dir) = tls_dir {
        if !tls_dir.is_dir()
            || !tls_dir.join("key.pem").is_file()
            || !tls_dir.join("cert.pem").is_file()
        {
            return Err(BackupError::MissingTlsMaterial);
        }
        copy_tree(tls_dir, &destination.join("tls"))?;
        true
    } else {
        false
    };
    sync_file(&database)?;
    sync_dir(destination)?;

    let database_bytes = fs::read(&database)?;
    let manifest = format!(
        "{{\n  \"database\": \"syna.db\",\n  \"database_sha256\": \"{}\",\n  \"blobs\": {blobs},\n  \"avatars\": {avatars},\n  \"tls\": {included_tls},\n  \"created_at_ms\": {}\n}}\n",
        hex_bytes(&sha256(&database_bytes)),
        now_ms()
    );
    let manifest_path = destination.join("backup.json");
    fs::write(&manifest_path, manifest)?;
    restrict_file(&manifest_path)?;

    Ok(BackupReport {
        destination: destination.to_path_buf(),
        database,
        blobs,
        avatars,
        included_tls,
    })
}

fn copy_tree(source: &Path, destination: &Path) -> Result<usize, std::io::Error> {
    fs::create_dir_all(destination)?;
    restrict_directory(destination)?;
    let mut copied = 0;
    for entry in fs::read_dir(source)? {
        let entry = entry?;
        let target = destination.join(entry.file_name());
        let file_type = entry.file_type()?;
        if file_type.is_dir() {
            copied += copy_tree(&entry.path(), &target)?;
        } else if file_type.is_file() {
            fs::copy(entry.path(), &target)?;
            restrict_file(&target)?;
            sync_file(&target)?;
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
    let file = fs::OpenOptions::new().read(true).open(path)?;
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn backup_copies_database_and_files() {
        let root = tempfile::tempdir().unwrap();
        let database = root.path().join("live.db");
        let connection = rusqlite::Connection::open(&database).unwrap();
        connection
            .execute_batch("CREATE TABLE t (v TEXT); INSERT INTO t VALUES ('one');")
            .unwrap();
        drop(connection);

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
        assert!(destination.join("backup.json").is_file());
    }

    #[test]
    fn occupied_destination_is_rejected() {
        let root = tempfile::tempdir().unwrap();
        let database = root.path().join("live.db");
        rusqlite::Connection::open(&database)
            .unwrap()
            .execute_batch("CREATE TABLE t (v TEXT);")
            .unwrap();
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
}

#[cfg(test)]
mod fail_closed_tests {
    use super::*;

    fn database(root: &Path) -> PathBuf {
        let database = root.join("live.db");
        rusqlite::Connection::open(&database)
            .unwrap()
            .execute_batch("CREATE TABLE t (v TEXT);")
            .unwrap();
        database
    }

    #[test]
    fn tls_enabled_without_key_material_is_rejected() {
        let root = tempfile::tempdir().unwrap();
        let database = database(root.path());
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
        let database = database(root.path());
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
}
