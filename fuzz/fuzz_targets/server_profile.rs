//! Fuzz target: server_profile. Decoding must return a typed error on hostile input,
//! never panic, abort, or allocate without bound.
#![no_main]

use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    let _ = syna_core::server_profile::ServerProfile::from_bytes(data);
});
