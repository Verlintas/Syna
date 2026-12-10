//! Fuzz target: receipt. Decoding must return a typed error on hostile input,
//! never panic, abort, or allocate without bound.
#![no_main]

use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    let _ = syna_core::receipt::Receipt::from_bytes(data);
});
