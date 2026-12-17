#![forbid(unsafe_code)]
//! Syna relay server executable.

use std::error::Error;
use std::net::SocketAddr;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;
use syna_server::api::{AppState, app};
use syna_server::audit;
use syna_server::backup;
use syna_server::data_root::DataPaths;
use syna_server::hardware;
use syna_server::recipient;
use syna_server::restore;
use syna_server::setup_link::build_setup_link;
use syna_server::tls;
use tracing_subscriber::EnvFilter;

fn main() -> Result<(), Box<dyn Error + Send + Sync>> {
    init_tracing();
    match Command::from_args()? {
        Command::Backup {
            destination,
            recipient,
        } => return run_backup(&destination, recipient.as_deref()),
        Command::Restore {
            source,
            destination,
            recipient_key,
        } => return run_restore(&source, destination.as_deref(), recipient_key.as_deref()),
        Command::Verify {
            source,
            recipient_key,
        } => return run_verify(&source, recipient_key.as_deref()),
        Command::BackupKeygen { key_file } => return run_backup_keygen(&key_file),
        Command::VerifyAudit => return run_audit_verify(),
        Command::Serve => {}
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

/// What this invocation of `syna-server` should do.
enum Command {
    /// Take a hot backup.
    Backup {
        /// Directory the sealed archive is written to.
        destination: PathBuf,
        /// Recipient public key as hex, when sealing to a public key.
        recipient: Option<String>,
    },
    /// Verify and unseal a backup, optionally writing the plaintext tree.
    Restore {
        /// Sealed archive or plaintext backup directory.
        source: PathBuf,
        /// Where the plaintext tree is written; `None` verifies only.
        destination: Option<PathBuf>,
        /// Recipient private key file, when the archive is recipient-sealed.
        recipient_key: Option<PathBuf>,
    },
    /// Verify a backup without writing anything.
    Verify {
        /// Sealed archive or plaintext backup directory.
        source: PathBuf,
        /// Recipient private key file, when the archive is recipient-sealed.
        recipient_key: Option<PathBuf>,
    },
    /// Generate an X25519 recipient key pair for public-key sealed backups.
    BackupKeygen {
        /// New owner-only file that receives the private key.
        key_file: PathBuf,
    },
    /// Verify the owner-audit hash chain in the live database.
    VerifyAudit,
    /// Start the relay (the default).
    Serve,
}

impl Command {
    /// Parses arguments, falling back to the historical environment variables
    /// (`SYNA_BACKUP_DIR`, `SYNA_RESTORE_FROM`, `SYNA_RESTORE_DIR`).
    ///
    /// Both forms exist because the Server GUI launches the backup process with
    /// environment variables only, while an operator restoring by hand types
    /// flags. Flags win over the environment.
    fn from_args() -> Result<Self, Box<dyn Error + Send + Sync>> {
        let mut arguments = std::env::args().skip(1);
        let mut mode: Option<&'static str> = None;
        let mut source: Option<PathBuf> = None;
        let mut destination: Option<PathBuf> = None;
        let mut recipient: Option<String> = None;
        let mut recipient_key: Option<PathBuf> = None;
        let mut key_file: Option<PathBuf> = None;
        while let Some(argument) = arguments.next() {
            match argument.as_str() {
                "--backup" => mode = Some("backup"),
                "--restore" => mode = Some("restore"),
                "--verify" => mode = Some("verify"),
                "--verify-audit" => mode = Some("verify-audit"),
                "--backup-keygen" => mode = Some("backup-keygen"),
                "--from" | "--source" => {
                    source = Some(PathBuf::from(next_value(&mut arguments, &argument)?));
                }
                "--dir" | "--to" => {
                    destination = Some(PathBuf::from(next_value(&mut arguments, &argument)?));
                }
                "--recipient" => {
                    recipient = Some(next_value(&mut arguments, &argument)?);
                }
                "--recipient-key" => {
                    recipient_key = Some(PathBuf::from(next_value(&mut arguments, &argument)?));
                }
                "--key-file" => {
                    key_file = Some(PathBuf::from(next_value(&mut arguments, &argument)?));
                }
                "--help" | "-h" => {
                    print_usage();
                    std::process::exit(0);
                }
                other => {
                    return Err(
                        format!("unknown argument {other:?}; run `syna-server --help`").into(),
                    );
                }
            }
        }
        let mode = match mode {
            Some(mode) => mode,
            None => {
                if env_path("SYNA_BACKUP_DIR").is_some() {
                    "backup"
                } else if env_path("SYNA_RESTORE_FROM").is_some() {
                    "restore"
                } else if std::env::var("SYNA_AUDIT_VERIFY")
                    .map(|value| matches!(value.trim(), "1" | "true" | "TRUE" | "yes"))
                    .unwrap_or(false)
                {
                    "verify-audit"
                } else {
                    return Ok(Self::Serve);
                }
            }
        };
        match mode {
            "backup" => {
                let destination = destination
                    .or_else(|| env_path("SYNA_BACKUP_DIR"))
                    .ok_or("backup mode needs --dir or SYNA_BACKUP_DIR")?;
                Ok(Self::Backup {
                    destination,
                    recipient,
                })
            }
            "restore" | "verify" => {
                let source = source
                    .or_else(|| env_path("SYNA_RESTORE_FROM"))
                    .ok_or("restore mode needs --from or SYNA_RESTORE_FROM")?;
                let destination = destination.or_else(|| env_path("SYNA_RESTORE_DIR"));
                let recipient_key =
                    recipient_key.or_else(|| env_path("SYNA_BACKUP_RECIPIENT_KEY_FILE"));
                if mode == "verify" && destination.is_none() {
                    Ok(Self::Verify {
                        source,
                        recipient_key,
                    })
                } else {
                    Ok(Self::Restore {
                        source,
                        destination,
                        recipient_key,
                    })
                }
            }
            "backup-keygen" => {
                let key_file = key_file
                    .or_else(|| env_path("SYNA_BACKUP_KEY_FILE"))
                    .ok_or("--backup-keygen needs --key-file (or SYNA_BACKUP_KEY_FILE)")?;
                Ok(Self::BackupKeygen { key_file })
            }
            "verify-audit" => Ok(Self::VerifyAudit),
            _ => Ok(Self::Serve),
        }
    }
}

/// Verifies the owner-audit hash chain and exits.
fn run_audit_verify() -> Result<(), Box<dyn Error + Send + Sync>> {
    let paths = DataPaths::resolve();
    let report = audit::verify(&paths.database)?;
    println!(
        "Audit chain verified: {} entries, head id {}, head sha256 {}",
        report.entries, report.head_id, report.head_hex
    );
    println!(
        "Ship the head hash to an append-only sink; this check cannot detect a \
root attacker who rewrites the chain and the head together."
    );
    Ok(())
}

fn next_value(
    arguments: &mut impl Iterator<Item = String>,
    flag: &str,
) -> Result<String, Box<dyn Error + Send + Sync>> {
    arguments
        .next()
        .filter(|value| !value.is_empty())
        .ok_or_else(|| format!("{flag} needs a value").into())
}

fn print_usage() {
    println!(
        "syna-server — Syna self-hosted relay\n\
         \n\
         Usage:\n\
         \x20 syna-server                     start the relay\n\
         \x20 syna-server --backup --dir DIR   write a sealed hot backup to DIR\n\
         \x20   [--recipient HEX]              seal to an X25519 public key (suite 1)\n\
         \x20 syna-server --backup-keygen --key-file FILE\n\
         \x20                                create a recipient key pair (loud warning)\n\
         \x20 syna-server --restore --from SRC [--dir DIR] [--recipient-key FILE]\n\
         \x20                                verify and unseal SRC into DIR\n\
         \x20 syna-server --verify --from SRC [--recipient-key FILE]\n\
         \x20                                verify a backup without writing\n\
         \x20 syna-server --verify-audit      verify the owner-audit hash chain\n\
         \n\
         Backup environment:\n\
         \x20 SYNA_BACKUP_DIR                 destination (same as --dir)\n\
         \x20 SYNA_BACKUP_PASSPHRASE_FILE     passphrase file, first line, mode 0600\n\
         \x20 SYNA_BACKUP_RECIPIENT_FILE      public key file, hex line, mode 0600\n\
         \x20 SYNA_BACKUP_UNENCRYPTED=1       keep a plaintext tree (loud warning)\n\
         \n\
         Restore environment:\n\
         \x20 SYNA_RESTORE_FROM               sealed archive or backup directory\n\
         \x20 SYNA_RESTORE_DIR                where the plaintext tree is written\n\
         \x20 SYNA_BACKUP_RECIPIENT_KEY_FILE  private key file, mode 0600\n\
         \x20 SYNA_RESTORE_UNENCRYPTED=1      allow restoring a plaintext backup\n\
         \n\
         Backups are encrypted by default, with a passphrase or a recipient\n\
         public key. A backup without either fails closed; there is no silent\n\
         plaintext off-host backup."
    );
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
/// HTTP server or open SQLite for writing.
///
/// Encryption is the default. The passphrase comes from
/// `SYNA_BACKUP_PASSPHRASE_FILE`, or the archive is sealed to the public key in
/// `--recipient`/`SYNA_BACKUP_RECIPIENT_FILE`. A plaintext backup requires
/// `SYNA_BACKUP_UNENCRYPTED=1` and prints a warning that names the risk.
fn run_backup(
    destination: &Path,
    recipient_hex: Option<&str>,
) -> Result<(), Box<dyn Error + Send + Sync>> {
    let paths = DataPaths::resolve();
    let tls_enabled = tls_enabled();
    let unencrypted = matches!(
        std::env::var("SYNA_BACKUP_UNENCRYPTED").as_deref(),
        Ok("1") | Ok("true") | Ok("yes")
    );
    let passphrase_file = env_path("SYNA_BACKUP_PASSPHRASE_FILE");
    let passphrase = match passphrase_file.as_deref() {
        Some(path) => Some(backup::BackupPassphrase::from_file(path)?),
        None => None,
    };
    let recipient = match recipient_hex {
        Some(hex) => Some(backup::BackupRecipient::from_hex(hex)?),
        None => match env_path("SYNA_BACKUP_RECIPIENT_FILE") {
            Some(path) => Some(backup::BackupRecipient::from_file(&path)?),
            None => None,
        },
    };
    if !unencrypted && recipient.is_some() && passphrase_file.is_some() {
        return Err(
            "refusing an ambiguous backup: set a passphrase file or a recipient public key, \
             not both"
                .into(),
        );
    }
    let (mode, secret) = if unencrypted {
        println!(
            "WARNING: SYNA_BACKUP_UNENCRYPTED=1 — this backup is PLAINTEXT. It contains the\n\
             server identity seed and the TLS private key. Never move it off this host or\n\
             store it on shared media. Delete it after use."
        );
        if passphrase.is_some() || recipient.is_some() {
            println!(
                "WARNING: a passphrase or recipient was given but is ignored in plaintext mode."
            );
        }
        (backup::BackupMode::Unencrypted, None)
    } else if let Some(recipient) = recipient.as_ref() {
        (
            backup::BackupMode::Sealed,
            Some(backup::BackupSecret::Recipient(recipient)),
        )
    } else {
        let passphrase = passphrase.as_ref().ok_or(
            "refusing to write an unencrypted backup: set SYNA_BACKUP_PASSPHRASE_FILE to a \
             mode-0600 file whose first line is the backup passphrase, set --recipient (or \
             SYNA_BACKUP_RECIPIENT_FILE) to a recipient public key, or acknowledge plaintext \
             with SYNA_BACKUP_UNENCRYPTED=1",
        )?;
        (
            backup::BackupMode::Sealed,
            Some(backup::BackupSecret::Passphrase(passphrase)),
        )
    };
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
        mode,
        secret,
    )?;
    println!("Backup written to {}", report.destination.display());
    println!(
        "Copied {} blob files and {} avatar files; TLS included: {}.",
        report.blobs, report.avatars, report.included_tls
    );
    match report.sealed_archive.as_deref() {
        Some(archive) if recipient.is_some() => println!(
            "Sealed archive: {} ({} bytes, HPKE X25519_HKDF_SHA256 suite 1, AES-256-GCM).\n\
             The recipient private key is required to restore it; keep it offline and separate \
             from the archive.",
            archive.display(),
            report.sealed_bytes
        ),
        Some(archive) => println!(
            "Sealed archive: {} ({} bytes, AES-256-GCM, Argon2id 64 MiB/t=3/p=1).\n\
             The passphrase is required to restore it; store it separately from the archive.",
            archive.display(),
            report.sealed_bytes
        ),
        None => println!(
            "PLAINTEXT tree retained at {} — it contains the server identity seed and the TLS \
             private key.",
            report.destination.display()
        ),
    }
    println!(
        "Server ID: {} (record it; restore verifies the same ID before writing anything).",
        hex(&report.server_id)
    );
    Ok(())
}

/// Restore/unseal mode: verifies the backup, then writes the plaintext tree.
///
/// `destination` is the directory that receives `syna.db`, `tls/`, `blobs/`,
/// and `avatars/`. With no destination the backup is verified and unpacked into
/// a scratch directory that is deleted, which is the drill and audit path.
fn run_restore(
    source: &Path,
    destination: Option<&Path>,
    recipient_key_file: Option<&Path>,
) -> Result<(), Box<dyn Error + Send + Sync>> {
    let allow_plaintext = matches!(
        std::env::var("SYNA_RESTORE_UNENCRYPTED").as_deref(),
        Ok("1") | Ok("true") | Ok("yes")
    );
    let passphrase = match env_path("SYNA_BACKUP_PASSPHRASE_FILE") {
        Some(path) => Some(backup::BackupPassphrase::from_file(&path)?),
        None => None,
    };
    let recipient_key = match recipient_key_file {
        Some(path) => Some(recipient::RecipientPrivateKey::from_file(path)?),
        None => None,
    };
    if restore::source_kind(source) == restore::SourceKind::Plaintext && !allow_plaintext {
        println!(
            "The source is an unencrypted backup directory. Set SYNA_RESTORE_UNENCRYPTED=1 only \
             if you are sure it was never stored off-host in the clear."
        );
    }
    // The archive header selects the key: a passphrase archive is never opened
    // with a recipient key, and a recipient archive never with a passphrase.
    let verified = restore::open_and_verify(
        source,
        passphrase.as_ref().map(backup::BackupPassphrase::secret),
        recipient_key.as_ref(),
        allow_plaintext,
    )?;
    for warning in &verified.warnings {
        println!("Warning: {warning}");
    }
    println!(
        "Verified {} backup: schema {}, {} files, {} blob files, {} avatar files, created {}.",
        if verified.sealed {
            "sealed"
        } else {
            "plaintext"
        },
        verified.manifest.schema,
        verified.manifest.files,
        verified.manifest.blobs,
        verified.manifest.avatars,
        verified.manifest.created_at_ms
    );
    println!(
        "Server ID: {} (manifest and database agree).",
        restore::hex_bytes(&verified.identity.server_id)
    );
    if let Some(fingerprint) = verified.tls_fingerprint {
        println!("TLS fingerprint: {}", hex(&fingerprint));
    } else {
        println!("TLS fingerprint: (backup contains no TLS material)");
    }
    match destination {
        Some(destination) => {
            restore::copy_tree(verified.tree.path(), destination)?;
            println!(
                "Restored plaintext tree to {}. Stop the relay before starting it on this \
                 directory, and revoke pre-backup sessions (DELETE FROM tokens).",
                destination.display()
            );
        }
        None => {
            println!(
                "Verification only: the backup was unpacked into a scratch directory and \
                 discarded. Pass --dir (or SYNA_RESTORE_DIR) to write the tree."
            );
        }
    }
    Ok(())
}

/// Verifies a backup without writing a tree.
fn run_verify(
    source: &Path,
    recipient_key_file: Option<&Path>,
) -> Result<(), Box<dyn Error + Send + Sync>> {
    run_restore(source, None, recipient_key_file)
}

/// Generates an X25519 recipient key pair. The private key goes to a new
/// owner-only file; only the public key is printed.
fn run_backup_keygen(key_file: &Path) -> Result<(), Box<dyn Error + Send + Sync>> {
    if key_file.exists() {
        return Err(format!(
            "{} already exists; refusing to overwrite a recipient key",
            key_file.display()
        )
        .into());
    }
    let (private, public) = recipient::generate_keypair()?;
    private.write_new(key_file)?;
    println!(
        "WARNING: the private key in {} decrypts EVERY backup sealed to this recipient.\n\
         WARNING: store it offline, mode 0600, separately from the archives. A stolen key\n\
         plus a stolen archive is a stolen backup. Rotate by generating a new pair and\n\
         re-sealing; there is no forward secrecy and no re-keying of old archives.",
        key_file.display()
    );
    println!("Recipient public key (hex): {public}");
    println!(
        "Use it with --backup --recipient <hex> or a mode-0600 file named by \
         SYNA_BACKUP_RECIPIENT_FILE."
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
    let state = Arc::new({
        let mut state = AppState::new_with_tls(
            &database_path,
            material.as_ref().map(|value| value.fingerprint),
        )?;
        if tls_enabled {
            // Only a relay that owns the TLS session can recompute the exporter
            // on every authenticated request, so only it may advertise the
            // capability (SRV-01).
            state.enable_tls_exporter();
        }
        // MET-13 default: a server release refuses v1 at the edge. The
        // compatibility opt-out keeps v1 for one release window.
        state.set_require_v2_envelopes(syna_server::api::v2_only_default_from_env());
        state
    });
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
    if state.require_v2_envelopes() {
        println!("Envelope policy: v2-only (v1 refused with 426 v2_required)");
    } else {
        println!("Envelope policy: v1 compatibility enabled (SYNA_REQUIRE_V2_ENVELOPES=0)");
    }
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
        let config = std::sync::Arc::new(tls::server_config(&material)?);
        tracing::info!(
            %address,
            kx = %tls::kx_offer_summary(),
            "Syna server listening with TLS 1.3; key-exchange offer order (most preferred first)"
        );
        println!("TLS key exchange offer: {}", tls::kx_offer_summary());
        println!(
            "TLS channel binding: the relay recomputes the RFC 9266 exporter on every \
             authenticated request (capability `tls-exporter`)."
        );
        let listener = tokio::net::TcpListener::bind(address).await?;
        tls::serve(listener, config, app(state)).await?;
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
