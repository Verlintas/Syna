//! Fuzz target: encrypted message-body decoding.
//!
//! The body decoder is the last hop before plaintext is exposed; a panic here
//! is a remotely reachable crash.
#![no_main]

use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    let _ = syna_core::message_body::MessageBody::from_bytes(data);
});