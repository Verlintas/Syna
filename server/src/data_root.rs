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
        Self::from_values(
            env_path("SYNA_DATA_ROOT"),
            env_path("SYNA_DB"),
            env_path("SYNA_TLS_DIR"),
            env_path("SYNA_BLOBS"),
            env_path("SYNA_AVATARS"),
        )
    }

    fn from_values(
        root: Option<PathBuf>,
        database: Option<PathBuf>,
        tls: Option<PathBuf>,
        blobs: Option<PathBuf>,
        avatars: Option<PathBuf>,
    ) -> Self {
        let database = database
            .or_else(|| root.as_ref().map(|root| root.join("syna.db")))
            .unwrap_or_else(|| PathBuf::from("syna.db"));
        let tls = tls
            .or_else(|| root.as_ref().map(|root| root.join("tls")))
            .unwrap_or_else(|| PathBuf::from("./tls"));
        let blobs = blobs
            .or_else(|| root.as_ref().map(|root| root.join("blobs")))
            .unwrap_or_else(|| PathBuf::from("./blobs"));
        let avatars = avatars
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
    fn root_derives_all_four_paths() {
        let root = PathBuf::from("/srv/syna");
        let paths = DataPaths::from_values(Some(root.clone()), None, None, None, None);
        assert_eq!(paths.database, root.join("syna.db"));
        assert_eq!(paths.tls, root.join("tls"));
        assert_eq!(paths.blobs, root.join("blobs"));
        assert_eq!(paths.avatars, root.join("avatars"));
    }

    #[test]
    fn explicit_component_paths_override_the_root() {
        let root = PathBuf::from("/srv/syna");
        let paths = DataPaths::from_values(
            Some(root),
            Some(PathBuf::from("/fast/disk/syna.db")),
            Some(PathBuf::from("/secure/tls")),
            Some(PathBuf::from("/fast/disk/blobs")),
            Some(PathBuf::from("/fast/disk/avatars")),
        );
        assert_eq!(paths.database, PathBuf::from("/fast/disk/syna.db"));
        assert_eq!(paths.tls, PathBuf::from("/secure/tls"));
        assert_eq!(paths.blobs, PathBuf::from("/fast/disk/blobs"));
        assert_eq!(paths.avatars, PathBuf::from("/fast/disk/avatars"));
    }

    #[test]
    fn no_root_keeps_legacy_defaults() {
        let paths = DataPaths::from_values(None, None, None, None, None);
        assert_eq!(paths.database, PathBuf::from("syna.db"));
        assert_eq!(paths.tls, PathBuf::from("./tls"));
        assert_eq!(paths.blobs, PathBuf::from("./blobs"));
        assert_eq!(paths.avatars, PathBuf::from("./avatars"));
    }
}
