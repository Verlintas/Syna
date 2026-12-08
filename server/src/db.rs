//! Small bounded SQLite connection pool.
//!
//! The relay is a single-process, single-database service. SQLite allows many
//! concurrent readers in WAL mode but only one writer at a time, so a pool is
//! useful for read-heavy endpoints without pretending the database can shard.
//! The pool is deliberately tiny and synchronous: callers already execute
//! database work on Tokio worker threads, and existing store APIs take a
//! borrowed `rusqlite::Connection`.

use rusqlite::Connection;
use std::ops::{Deref, DerefMut};
use std::sync::{Arc, Condvar, Mutex};

/// Acquires a pooled connection and returns it when the guard is dropped.
pub(crate) struct DbGuard {
    pool: Arc<DbPool>,
    connection: Option<Connection>,
}

impl Deref for DbGuard {
    type Target = Connection;

    fn deref(&self) -> &Self::Target {
        self.connection
            .as_ref()
            .expect("database guard is only empty during drop")
    }
}

impl DerefMut for DbGuard {
    fn deref_mut(&mut self) -> &mut Self::Target {
        self.connection
            .as_mut()
            .expect("database guard is only empty during drop")
    }
}

impl Drop for DbGuard {
    fn drop(&mut self) {
        if let Some(connection) = self.connection.take() {
            self.pool.release(connection);
        }
    }
}

/// A fixed-size pool of already-open SQLite connections.
pub(crate) struct DbPool {
    connections: Mutex<Vec<Connection>>,
    available: Condvar,
}

impl DbPool {
    /// Creates a pool around the startup connection. Additional connections are
    /// opened with the same WAL/foreign-key/busy-timeout pragmas as the primary
    /// connection; schema migration remains a one-time startup operation.
    pub(crate) fn new(
        path: &str,
        first: Connection,
        requested_size: usize,
    ) -> Result<Arc<Self>, crate::store::StoreError> {
        let size = if path == ":memory:" {
            1
        } else {
            requested_size.clamp(1, 32)
        };
        let mut connections = Vec::with_capacity(size);
        connections.push(first);
        while connections.len() < size {
            match crate::store::open_replica(path) {
                Ok(connection) => connections.push(connection),
                Err(error) => {
                    tracing::warn!(
                        %error,
                        opened = connections.len(),
                        requested = size,
                        "could not open an additional database reader; continuing with fewer"
                    );
                    break;
                }
            }
        }
        let opened = connections.len();
        if opened > 1 {
            tracing::info!(connections = opened, "database read pool ready");
        }
        Ok(Arc::new(Self {
            connections: Mutex::new(connections),
            available: Condvar::new(),
        }))
    }

    /// Returns a connection to the pool, waking one waiter.
    fn release(&self, connection: Connection) {
        if let Ok(mut connections) = self.connections.lock() {
            connections.push(connection);
            self.available.notify_one();
        }
    }

    /// Waits for a free connection.
    pub(crate) fn acquire(self: &Arc<Self>) -> Result<DbGuard, DbPoolError> {
        let mut connections = self.connections.lock().map_err(|_| DbPoolError::Poisoned)?;
        while connections.is_empty() {
            connections = self
                .available
                .wait(connections)
                .map_err(|_| DbPoolError::Poisoned)?;
        }
        let connection = connections.pop().ok_or(DbPoolError::Poisoned)?;
        Ok(DbGuard {
            pool: Arc::clone(self),
            connection: Some(connection),
        })
    }
}

#[derive(Debug)]
pub(crate) enum DbPoolError {
    Poisoned,
}

impl std::fmt::Display for DbPoolError {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Poisoned => formatter.write_str("database pool is poisoned"),
        }
    }
}

impl std::error::Error for DbPoolError {}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Barrier;
    use std::thread;

    #[test]
    fn read_pool_serves_more_threads_than_connections() {
        let directory = tempfile::tempdir().expect("tempdir");
        let path = directory.path().join("syna.db");
        let path_text = path.to_str().expect("utf-8 path");
        let first = crate::store::open(path_text).expect("open database");
        let pool = DbPool::new(path_text, first, 4).expect("pool");

        let barrier = Arc::new(Barrier::new(9));
        let mut handles = Vec::new();
        for _ in 0..8 {
            let pool = Arc::clone(&pool);
            let barrier = Arc::clone(&barrier);
            handles.push(thread::spawn(move || {
                barrier.wait();
                for _ in 0..25 {
                    let connection = pool.acquire().expect("connection");
                    let value: i64 = connection
                        .query_row("SELECT 1", [], |row| row.get(0))
                        .expect("query");
                    assert_eq!(value, 1);
                }
            }));
        }
        barrier.wait();
        for handle in handles {
            handle.join().expect("reader thread");
        }
    }
}
