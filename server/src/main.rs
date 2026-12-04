#![forbid(unsafe_code)]
//! Syna relay server executable.

use std::error::Error;
use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;
use syna_server::api::{AppState, app};
use syna_server::backup;
use syna_server::setup_link::build_setup_link;
use syna_server::tls;
use tracing_subscriber::EnvFilter;

#[tokio::main]
async fn main() -> Result<(), Box<dyn Error + Send + Sync>> {
    tracing_subscriber::fmt()
        .with_env_filter(
            EnvFilter::try_from_default_env().unwrap_or_else(|_| EnvFilter::new("info")),
        )
        .init();

    let database_path = std::env::var("SYNA_DB").unwrap_or_else(|_| "syna.db".to_owned());
    let tls_enabled = matches!(
        std::env::var("SYNA_TLS").as_deref(),
        Ok("1") | Ok("true") | Ok("yes")
    );
    if let Ok(destination) = std::env::var("SYNA_BACKUP_DIR") {
        let tls_dir =
            PathBuf::from(std::env::var("SYNA_TLS_DIR").unwrap_or_else(|_| "./tls".to_owned()));
        let blobs =
            PathBuf::from(std::env::var("SYNA_BLOBS").unwrap_or_else(|_| "./blobs".to_owned()));
        let avatars =
            PathBuf::from(std::env::var("SYNA_AVATARS").unwrap_or_else(|_| "./avatars".to_owned()));
        let report = backup::create_backup(
            PathBuf::from(destination).as_path(),
            PathBuf::from(&database_path).as_path(),
            if tls_enabled {
                Some(tls_dir.as_path())
            } else {
                None
            },
            blobs.as_path(),
            avatars.as_path(),
        )?;
        println!("Backup written to {}", report.destination.display());
        println!(
            "Copied {} blob files and {} avatar files; TLS included: {}.",
            report.blobs, report.avatars, report.included_tls
        );
        return Ok(());
    }
    // One relay process owns a data directory. The advisory lock is held for
    // the process lifetime so a second relay cannot share WAL/replay state.
    let _data_lock = acquire_data_directory_lock(&database_path)?;
    let material = if tls_enabled {
        let directory =
            PathBuf::from(std::env::var("SYNA_TLS_DIR").unwrap_or_else(|_| "./tls".to_owned()));
        Some(tls::ensure(&directory)?)
    } else {
        None
    };
    let state = Arc::new(AppState::new_with_tls(
        &database_path,
        material.as_ref().map(|value| value.fingerprint),
    )?);
    // The startup pass already ran. Keep draining old group log rows in
    // bounded batches while the server is up, even when nobody appends.
    let maintenance = Arc::clone(&state);
    tokio::spawn(async move {
        // Run one bounded pass immediately so crash-orphan and expired rows do
        // not wait for the first five-minute tick.
        maintenance.maintenance().await;
        let mut ticker = tokio::time::interval(Duration::from_secs(5 * 60));
        ticker.tick().await;
        loop {
            ticker.tick().await;
            maintenance.maintenance().await;
        }
    });
    let server_id = state.server_id();
    let advertise_url = std::env::var("SYNA_ADVERTISE_URL")
        .ok()
        .map(|value| value.trim().trim_end_matches('/').to_owned())
        .filter(|value| !value.is_empty());
    if let Some(value) = advertise_url.as_deref() {
        let scheme_matches = if tls_enabled {
            value.starts_with("https://")
        } else {
            value.starts_with("http://")
        };
        if !scheme_matches {
            eprintln!(
                "SYNA_ADVERTISE_URL scheme does not match SYNA_TLS; no setup link will be printed."
            );
        }
    }
    let advertise_url = advertise_url.filter(|value| {
        if tls_enabled {
            value.starts_with("https://")
        } else {
            value.starts_with("http://")
        }
    });
    let advertised_fingerprint = material.as_ref().map(|value| value.fingerprint);
    let setup_link = advertise_url.as_deref().and_then(|base| {
        if state.claimed() {
            None
        } else {
            build_setup_link(base, state.setup_code(), true, advertised_fingerprint)
        }
    });
    println!("Syna server database: {database_path}");
    println!("Server ID: {}", hex(&server_id));
    if let Some(material) = material.as_ref() {
        println!("TLS certificate: {}", material.certificate.display());
        println!("TLS fingerprint: {}", hex(&material.fingerprint));
    }
    if state.claimed() {
        println!("Server is claimed by its owner.");
        println!("Create member invites from the owner client.");
    } else {
        println!("Setup code: {}", state.setup_code());
    }
    if let Some(link) = setup_link {
        println!("Setup link: {link}");
    }

    let bind = std::env::var("SYNA_BIND").unwrap_or_else(|_| "127.0.0.1:8443".to_owned());
    let address: SocketAddr = bind.parse()?;
    let allow_insecure_bind = matches!(
        std::env::var("SYNA_ALLOW_INSECURE_BIND").as_deref(),
        Ok("1") | Ok("true") | Ok("yes")
    );
    if !tls_enabled && !address.ip().is_loopback() {
        if !allow_insecure_bind {
            return Err(
                "Refusing to listen beyond loopback without TLS. Enable SYNA_TLS=1, \
                 or set SYNA_ALLOW_INSECURE_BIND=1 for a deliberately plaintext development bind."
                    .into(),
            );
        }
        tracing::warn!(
            %address,
            "Syna is listening beyond loopback without TLS because SYNA_ALLOW_INSECURE_BIND is set. \
             Development only; admission signatures and bearer tokens are sent in clear."
        );
    }
    if let Some(material) = material {
        let config = axum_server::tls_rustls::RustlsConfig::from_config(std::sync::Arc::new(
            tls::server_config(&material)?,
        ));
        tracing::info!(%address, "Syna server listening with TLS 1.3");
        axum_server::bind_rustls(address, config)
            .serve(app(state).into_make_service_with_connect_info::<SocketAddr>())
            .await?;
    } else {
        let listener = tokio::net::TcpListener::bind(address).await?;
        tracing::info!(%address, "Syna server listening (HTTP development mode)");
        axum::serve(
            listener,
            app(state).into_make_service_with_connect_info::<SocketAddr>(),
        )
        .await?;
    }
    Ok(())
}

/// Holds an exclusive advisory lock on `<database>.lock` for the process
/// lifetime. `:memory:` databases are single-process by construction.
fn acquire_data_directory_lock(
    database_path: &str,
) -> Result<Option<std::fs::File>, Box<dyn Error + Send + Sync>> {
    if database_path == ":memory:" {
        return Ok(None);
    }
    let path = PathBuf::from(format!("{database_path}.lock"));
    let file = std::fs::OpenOptions::new()
        .create(true)
        .read(true)
        .write(true)
        .truncate(false)
        .open(&path)?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o600));
    }
    file.try_lock().map_err(|_| {
        std::io::Error::other(format!(
            "another Syna relay already owns this data directory: {}",
            path.display()
        ))
    })?;
    Ok(Some(file))
}

fn hex(value: &[u8]) -> String {
    let mut output = String::with_capacity(value.len() * 2);
    for byte in value {
        output.push_str(&format!("{byte:02x}"));
    }
    output
}
