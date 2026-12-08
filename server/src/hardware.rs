//! Hardware-aware sizing for the Tokio runtime and SQLite connections.
//!
//! Syna is a single-process relay backed by one SQLite database. The useful
//! parallelism is therefore not "one worker per logical CPU": reads can run in
//! parallel, but SQLite still serializes writes. The defaults below scale with
//! the detected CPU and memory instead of assuming a particular machine. Every
//! value has an environment override for operators who need to tune a host.

use std::sync::OnceLock;

const MIB: u64 = 1024 * 1024;
const MAX_DB_READERS: usize = 16;
const MAX_WORKERS: usize = 32;
const MIN_CACHE_BYTES: u64 = 16 * MIB;
const MAX_CACHE_BYTES: u64 = 512 * MIB;
const MIN_MMAP_BYTES: u64 = 64 * MIB;
const MAX_MMAP_BYTES: u64 = 1024 * MIB;
const DEFAULT_BUSY_TIMEOUT_MS: u64 = 5_000;

/// Sizing derived from the host that is actually running the relay.
#[derive(Debug, Clone, Copy)]
pub struct HardwareProfile {
    /// Logical CPUs visible to the process.
    pub logical_cpus: usize,
    /// Physical cores, when the platform can report them.
    pub physical_cpus: Option<usize>,
    /// Total RAM in bytes, when the platform can report it.
    pub total_memory_bytes: Option<u64>,
    /// Number of SQLite connections held by the read pool.
    pub db_pool_size: usize,
    /// Tokio worker threads.
    pub worker_threads: usize,
    /// SQLite page-cache target per connection, in bytes.
    pub sqlite_cache_bytes: u64,
    /// SQLite memory-map target per connection, in bytes.
    pub sqlite_mmap_bytes: u64,
    /// SQLite busy timeout for concurrent writers, in milliseconds.
    pub db_busy_timeout_ms: u64,
    /// WAL pages between automatic checkpoints.
    pub wal_autocheckpoint_pages: u32,
}

impl HardwareProfile {
    /// A one-line summary suitable for the startup log.
    pub fn summary(&self) -> String {
        let memory = self
            .total_memory_bytes
            .map(|bytes| format!("{:.1} GiB", bytes as f64 / (1024.0 * 1024.0 * 1024.0)))
            .unwrap_or_else(|| "unknown RAM".to_owned());
        let physical = self
            .physical_cpus
            .map(|cores| format!("{cores} physical cores, "))
            .unwrap_or_default();
        format!(
            "{physical}{} logical CPUs, {memory}; {pool} database readers, \
             {workers} runtime workers, {cache} MiB SQLite cache/connection, \
             {mmap} MiB mmap/connection",
            self.logical_cpus,
            pool = self.db_pool_size,
            workers = self.worker_threads,
            cache = self.sqlite_cache_bytes / MIB,
            mmap = self.sqlite_mmap_bytes / MIB,
        )
    }
}

static PROFILE: OnceLock<HardwareProfile> = OnceLock::new();

/// Returns the process-wide hardware profile, detecting it once.
pub fn profile() -> &'static HardwareProfile {
    PROFILE.get_or_init(detect)
}

fn detect() -> HardwareProfile {
    let logical_cpus = std::thread::available_parallelism()
        .map(|count| count.get())
        .unwrap_or(4)
        .max(1);
    let (physical_cpus, total_memory_bytes) = platform_facts();

    let db_pool_size = env_usize("SYNA_DB_POOL_SIZE")
        .unwrap_or_else(|| default_pool_size(logical_cpus))
        .clamp(1, 64);
    let worker_threads = env_usize("SYNA_WORKER_THREADS")
        .unwrap_or_else(|| default_worker_threads(logical_cpus, db_pool_size))
        .clamp(1, 256);
    let sqlite_cache_bytes = env_mib("SYNA_SQLITE_CACHE_MB")
        .map(|value| value.clamp(MIN_CACHE_BYTES, 8 * 1024 * MIB))
        .unwrap_or_else(|| default_cache_bytes(total_memory_bytes, logical_cpus));
    let sqlite_mmap_bytes = env_mib("SYNA_SQLITE_MMAP_MB")
        .map(|value| value.clamp(MIN_MMAP_BYTES, 64 * 1024 * MIB))
        .unwrap_or_else(|| default_mmap_bytes(total_memory_bytes));
    let db_busy_timeout_ms = env_u64("SYNA_DB_BUSY_TIMEOUT_MS")
        .unwrap_or(DEFAULT_BUSY_TIMEOUT_MS)
        .clamp(100, 60_000);
    let wal_autocheckpoint_pages = default_wal_autocheckpoint(sqlite_cache_bytes);

    HardwareProfile {
        logical_cpus,
        physical_cpus,
        total_memory_bytes,
        db_pool_size,
        worker_threads,
        sqlite_cache_bytes,
        sqlite_mmap_bytes,
        db_busy_timeout_ms,
        wal_autocheckpoint_pages,
    }
}

/// Half the logical CPUs, bounded so small hosts still get a second reader and
/// large hosts do not open a connection per core.
fn default_pool_size(logical_cpus: usize) -> usize {
    if logical_cpus <= 1 {
        1
    } else {
        (logical_cpus / 2)
            .clamp(2, MAX_DB_READERS)
            .min(logical_cpus)
    }
}

/// Keep enough workers outside the pool to service I/O while readers are busy.
fn default_worker_threads(logical_cpus: usize, db_pool_size: usize) -> usize {
    db_pool_size
        .saturating_mul(2)
        .max(4)
        .min(logical_cpus.max(1))
        .min(MAX_WORKERS)
}

fn default_cache_bytes(total_memory_bytes: Option<u64>, logical_cpus: usize) -> u64 {
    match total_memory_bytes {
        Some(bytes) => (bytes / 128).clamp(MIN_CACHE_BYTES, MAX_CACHE_BYTES),
        // Without RAM information, scale with the CPU count rather than assume
        // a desktop-sized cache on a tiny host.
        None => ((logical_cpus as u64) * 8 * MIB).clamp(MIN_CACHE_BYTES, 256 * MIB),
    }
}

fn default_mmap_bytes(total_memory_bytes: Option<u64>) -> u64 {
    match total_memory_bytes {
        Some(bytes) => (bytes / 32).clamp(MIN_MMAP_BYTES, MAX_MMAP_BYTES),
        None => 256 * MIB,
    }
}

fn default_wal_autocheckpoint(cache_bytes: u64) -> u32 {
    // SQLite pages are 4 KiB by default. Checkpoint less often than the
    // default when the page cache is large, but keep the WAL bounded.
    let pages = cache_bytes / 4096 / 8;
    pages.clamp(1_000, 10_000) as u32
}

fn env_usize(name: &str) -> Option<usize> {
    std::env::var(name)
        .ok()
        .and_then(|value| value.trim().parse::<usize>().ok())
        .filter(|value| *value > 0)
}

fn env_u64(name: &str) -> Option<u64> {
    std::env::var(name)
        .ok()
        .and_then(|value| value.trim().parse::<u64>().ok())
        .filter(|value| *value > 0)
}

fn env_mib(name: &str) -> Option<u64> {
    env_u64(name).map(|value| value.saturating_mul(MIB))
}

fn platform_facts() -> (Option<usize>, Option<u64>) {
    let mut system = sysinfo::System::new();
    system.refresh_memory();
    let memory = system.total_memory();
    let total_memory_bytes = (memory > 0).then_some(memory);
    let physical_cpus = sysinfo::System::physical_core_count().filter(|count| *count > 0);
    (physical_cpus, total_memory_bytes)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pool_and_workers_scale_with_small_hosts() {
        assert_eq!(default_pool_size(1), 1);
        assert_eq!(default_pool_size(2), 2);
        assert_eq!(default_pool_size(4), 2);
        assert_eq!(default_pool_size(8), 4);
        assert_eq!(default_pool_size(48), 16);

        assert_eq!(default_worker_threads(1, 1), 1);
        assert_eq!(default_worker_threads(2, 2), 2);
        assert_eq!(default_worker_threads(4, 2), 4);
        assert_eq!(default_worker_threads(8, 4), 8);
        assert_eq!(default_worker_threads(48, 16), 32);
    }

    #[test]
    fn cache_and_mmap_scale_with_memory_and_stay_bounded() {
        assert_eq!(default_cache_bytes(Some(512 * MIB), 2), MIN_CACHE_BYTES);
        assert_eq!(default_cache_bytes(Some(8 * 1024 * MIB), 8), 64 * MIB,);
        assert_eq!(
            default_cache_bytes(Some(192 * 1024 * MIB), 48),
            MAX_CACHE_BYTES,
        );
        assert_eq!(default_mmap_bytes(Some(512 * MIB)), MIN_MMAP_BYTES);
        assert_eq!(default_mmap_bytes(Some(8 * 1024 * MIB)), 256 * MIB);
        assert_eq!(default_mmap_bytes(Some(192 * 1024 * MIB)), MAX_MMAP_BYTES,);
    }

    #[test]
    fn wal_checkpoint_is_bounded() {
        assert_eq!(default_wal_autocheckpoint(MIN_CACHE_BYTES), 1_000);
        assert_eq!(default_wal_autocheckpoint(MAX_CACHE_BYTES), 10_000);
    }

    #[test]
    fn profile_is_usable_on_this_host() {
        let profile = profile();
        assert!(profile.logical_cpus >= 1);
        assert!(profile.db_pool_size >= 1);
        assert!(profile.worker_threads >= 1);
        assert!(profile.sqlite_cache_bytes >= MIN_CACHE_BYTES);
        assert!(profile.sqlite_mmap_bytes >= MIN_MMAP_BYTES);
        assert!(!profile.summary().is_empty());
    }
}
