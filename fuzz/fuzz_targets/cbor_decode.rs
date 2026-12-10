//! Fuzz target: canonical CBOR decoding.
//!
//! Any input must either decode or return a typed error. The fuzzer fails on a
//! panic, an abort, or a hang. Seeds live in `corpus/cbor_decode/`.
#![no_main]

use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    let _ = syna_core::cbor::decode(data);
});