#![forbid(unsafe_code)]
//! Syna relay server executable.

use std::error::Error;
use std::net::SocketAddr;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;
use syna_server::api::{AppState, app};
use syna_server::backup;
use syna_server::data_root::DataPaths;
use syna_server::hardware;
use syna_server::setup_link::build_setup_link;
use syna_server::tls;
use tracing_subscriber::EnvFilter;

fn main() -> Result<(), Box<dyn Error + Send + Sync>> {
    init_tracing();
    if let Some(destination) = env_path("SYNA_BACKUP_DIR") {
        return run_backup(&destination);
    }

    // The runtime size is derived from the host, not fixed. SQLite is still a
    // single writer; the extra workers keep I/O moving while readers are busy.
    let profile = hardware::profile();
    let runtime = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(profile.worker_threads)
        .thread_name("syna-worker")
        .enable_all()
        .build()?;
    runtime.block_on(run_server())
}

fn init_tracing() {
    tracing_subscriber::fmt()
        .with_env_filter(
            EnvFilter::try_from_default_env().unwrap_or_else(|_| EnvFilter::new("info")),
        )
        // Field-level redaction in the code is the primary control. This
        // writer is the last line of defence: any 32-hex identifier a missed
        // field or `Display` impl emits is replaced by a per-boot label before
        // it reaches the journal or a log file.
        .with_writer(syna_server::redact::RedactingLogWriter::new())
        .init();
}

/// Backup mode used by the Server GUI and by operators. It does not start the
/// HTTP server or open SQLite.
fn run_backup(destination: &Path) -> Result<(), Box<dyn Error + Send + Sync>> {
    let paths = DataPaths::resolve();
    let tls_enabled = tls_enabled();
    let report = backup::create_backup(
        destination,
        &paths.database,
        if tls_enabled {
            Some(paths.tls.as_path())
        } else {
            None
        },
        &paths.blobs,
        &paths.avatars,
    )?;
    println!("Backup written to {}", report.destination.display());
    println!(
        "Copied {} blob files and {} avatar files; TLS included: {}.",
        report.blobs, report.avatars, report.included_tls
    );
    Ok(())
}

async fn run_server() -> Result<(), Box<dyn Error + Send + Sync>> {
    let profile = hardware::profile();
    tracing::info!(profile = %profile.summary(), "hardware profile");
    println!("Hardware: {}", profile.summary());

    let paths = DataPaths::resolve();
    if let Some(root) = paths.root.as_ref() {
        println!("Syna data root: {}", root.display());
    }
    let database_path = paths.database.to_string_lossy().into_owned();
    let tls_enabled = tls_enabled();

    // One relay process owns a data directory. The advisory lock is held for
    // the process lifetime so a second relay cannot share WAL/replay state.
    let _data_lock = acquire_data_directory_lock(&database_path)?;
    let material = if tls_enabled {
        Some(tls::ensure(&paths.tls)?)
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
    println!("Syna server blobs: {}", paths.blobs.display());
    println!("Syna server avatars: {}", paths.avatars.display());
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
        tracing::info!(
            %address,
            kx = %tls::kx_offer_summary(),
            "Syna server listening with TLS 1.3; key-exchange offer order (most preferred first)"
        );
        println!("TLS key exchange offer: {}", tls::kx_offer_summary());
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

fn tls_enabled() -> bool {
    matches!(
        std::env::var("SYNA_TLS").as_deref(),
        Ok("1") | Ok("true") | Ok("yes")
    )
}

fn env_path(name: &str) -> Option<PathBuf> {
    std::env::var_os(name)
        .filter(|value| !value.is_empty())
        .map(PathBuf::from)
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
