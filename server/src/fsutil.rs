//! Filesystem helpers: permissions, fsync, and owner probes.
//!
//! Backup and restore both write private material (the server seed, the TLS
//! key), so every created file and directory is restricted to its owner and
//! fsynced before it is reported as complete.

use std::fs;
use std::io;
use std::path::Path;

/// Restricts a directory to its owner (`0700`) on Unix. A no-op elsewhere.
pub(crate) fn restrict_directory(path: &Path) -> io::Result<()> {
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

/// Restricts a file to its owner (`0600`) on Unix. A no-op elsewhere.
pub(crate) fn restrict_file(path: &Path) -> io::Result<()> {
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

/// fsyncs a file. Opened for writing because Windows rejects `sync_all` on a
/// read-only handle.
pub(crate) fn sync_file(path: &Path) -> io::Result<()> {
    let file = fs::OpenOptions::new().write(true).open(path)?;
    file.sync_all()
}

/// fsyncs a directory (Unix only; a no-op elsewhere).
pub(crate) fn sync_directory(path: &Path) -> io::Result<()> {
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

/// Owner user ID of the current process, without `unsafe`.
///
/// The standard library does not expose `geteuid`, so this creates a probe
/// file in the temporary directory and reads its owner.
#[cfg(unix)]
pub(crate) fn current_uid() -> Option<u32> {
    use std::os::unix::fs::MetadataExt;
    let path = std::env::temp_dir().join(format!(
        ".syna-uid-probe-{}-{}",
        std::process::id(),
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map_or(0, |value| value.as_nanos())
    ));
    fs::write(&path, b"").ok()?;
    let uid = fs::symlink_metadata(&path)
        .ok()
        .map(|metadata| metadata.uid());
    let _ = fs::remove_file(&path);
    uid
}
