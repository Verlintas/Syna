//! Syna self-hosted relay server library.
//!
//! M1 provides the first HTTP/REST surface: server identity, setup/invite
//! admission, challenge-response authentication, prekey lookup, and a
//! ciphertext mailbox. Message payloads remain opaque to the server.

// `deny` rather than `forbid`, so a single narrowly scoped `allow` can cover
// the Windows free-space API call in `api::available_disk_bytes`; all other
// server code must remain unsafe-free.
#![deny(unsafe_code)]
#![deny(missing_docs)]

mod db;
mod fsutil;
mod store;

pub mod api;
pub mod at_rest;
pub mod audit;
pub mod backup;
pub mod data_root;
pub mod hardware;
pub mod recipient;
pub mod redact;
pub mod restore;
pub mod seal;
pub mod setup_link;
pub mod tls;
