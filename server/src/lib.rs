//! Syna self-hosted relay server library.
//!
//! M1 provides the first HTTP/REST surface: server identity, setup/invite
//! admission, challenge-response authentication, prekey lookup, and a
//! ciphertext mailbox. Message payloads remain opaque to the server.

#![forbid(unsafe_code)]
#![deny(missing_docs)]

mod store;

pub mod api;
pub mod backup;
pub mod setup_link;
pub mod tls;
