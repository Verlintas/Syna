#![no_main]
use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    let _ = syna_core::prekey::PreKeyBundle::from_bytes(data);
});
