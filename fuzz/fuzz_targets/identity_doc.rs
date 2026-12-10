#![no_main]
use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    let _ = syna_core::identity::IdentityDoc::from_bytes(data);
});
