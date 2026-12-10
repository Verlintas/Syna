#![no_main]
use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    let _ = syna_core::group::GroupEvent::from_bytes(data);
});
