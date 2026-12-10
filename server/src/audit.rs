//! Owner-audit hash-chain verification.
//!
//! Every audit row carries `prev_hash` and `entry_hash`, so an edit, insertion,
//! deletion in the middle, or a truncated tail is detectable by walking the
//! chain and comparing the result with the stored head. Pruning re-anchors the
//! chain at the newest removed entry, so bounded retention does not look like
//! tampering.
//!
//! Run it with `SYNA_AUDIT_VERIFY=1` (and the usual `SYNA_DATA_ROOT`/`SYNA_DB`).
//! The head hash printed by a successful run is the value an operator should
//! ship to an append-only sink; this check cannot detect a root attacker who
//! rewrites the whole chain *and* the stored head.

use std::path::Path;

use thiserror::Error;

/// Outcome of a successful chain verification.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AuditChainReport {
    /// Number of retained audit entries that were verified.
    pub entries: usize,
    /// Id of the newest verified entry, or 0 when the log is empty.
    pub head_id: i64,
    /// Lowercase hex hash of the newest entry (all zeroes when empty).
    pub head_hex: String,
}

/// Errors returned while verifying the audit chain.
#[derive(Debug, Error)]
pub enum AuditError {
    /// The database could not be opened or queried.
    #[error("audit database error: {0}")]
    Database(String),
    /// The hash chain does not verify.
    #[error("owner-audit hash chain does not verify")]
    Broken,
}

/// Opens the relay database and verifies the retained audit chain.
pub fn verify(database: &Path) -> Result<AuditChainReport, AuditError> {
    let path = database.to_string_lossy();
    let connection =
        crate::store::open(&path).map_err(|error| AuditError::Database(error.to_string()))?;
    let report = crate::store::verify_audit_chain(&connection).map_err(|error| match error {
        crate::store::StoreError::AuditChainBroken { .. } => AuditError::Broken,
        other => AuditError::Database(other.to_string()),
    })?;
    Ok(AuditChainReport {
        entries: report.entries,
        head_id: report.head_id,
        head_hex: report
            .head
            .iter()
            .map(|byte| format!("{byte:02x}"))
            .collect(),
    })
}
