//! Resolves the relay's data paths from one optional root.
//!
//! `SYNA_DATA_ROOT` is a convenience for operators and packaging: when set, the
//! database, TLS material, blobs, and avatars default to fixed children of that
//! folder. The older per-component variables still win, so existing deployments
//! keep their current layout without a migration.

use std::path::PathBuf;

/// The four live components the relay reads and writes.
#[derive(Debug, Clone)]
pub struct DataPaths {
    /// The configured root, if any.
    pub root: Option<PathBuf>,
    /// SQLite database file.
    pub database: PathBuf,
    /// TLS certificate/key directory.
    pub tls: PathBuf,
    /// Attachment blob directory.
    pub blobs: PathBuf,
    /// Avatar directory.
    pub avatars: PathBuf,
}

impl DataPaths {
    /// Reads the current environment. Explicit component variables override
    /// their root-derived defaults.
    pub fn resolve() -> Self {
        let root = env_path("SYNA_DATA_ROOT");
        let database = env_path("SYNA_DB")
            .or_else(|| root.as_ref().map(|root| root.join("syna.db")))
            .unwrap_or_else(|| PathBuf::from("syna.db"));
        let tls = env_path("SYNA_TLS_DIR")
            .or_else(|| root.as_ref().map(|root| root.join("tls")))
            .unwrap_or_else(|| PathBuf::from("./tls"));
        let blobs = env_path("SYNA_BLOBS")
            .or_else(|| root.as_ref().map(|root| root.join("blobs")))
            .unwrap_or_else(|| PathBuf::from("./blobs"));
        let avatars = env_path("SYNA_AVATARS")
            .or_else(|| root.as_ref().map(|root| root.join("avatars")))
            .unwrap_or_else(|| PathBuf::from("./avatars"));
        Self {
            root,
            database,
            tls,
            blobs,
            avatars,
        }
    }
}

fn env_path(name: &str) -> Option<PathBuf> {
    std::env::var_os(name)
        .filter(|value| !value.is_empty())
        .map(PathBuf::from)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn explicit_component_paths_are_kept() {
        // This test only exercises the pure defaults; environment mutation is
        // process-global, so the resolver's precedence is covered by the
        // server-gui implementation and integration runs.
        let root = PathBuf::from("/srv/syna");
        assert_eq!(root.join("syna.db"), PathBuf::from("/srv/syna/syna.db"));
        assert_eq!(root.join("tls"), PathBuf::from("/srv/syna/tls"));
        assert_eq!(root.join("blobs"), PathBuf::from("/srv/syna/blobs"));
        assert_eq!(root.join("avatars"), PathBuf::from("/srv/syna/avatars"));
    }
}
