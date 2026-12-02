//! UniFFI binding generator for the Syna Kotlin client.
//!
//! Run from the repository root:
//! `cargo run -p syna-ffi --features bindgen --bin uniffi-bindgen -- generate ...`

fn main() {
    uniffi::uniffi_bindgen_main();
}
