//! Fuzz target: envelope wire decoding.
//!
//! Envelopes arrive from the relay and from untrusted peers, so a malformed
//! length, integer, or CBOR nesting must never panic.
#![no_main]

use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    let _ = syna_core::envelope::Envelope::from_bytes(data);
});