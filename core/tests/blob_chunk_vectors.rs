//! Fixed vectors for the independently sealed 256 KiB blob chunk format.
//!
//! These lock the nonce (`nonce_prefix || u64be(index)`) and AAD
//! (`DS("Syna/v0.1/blob-chunk", u64be(index) || u64be(plaintext_size))`) so a
//! streaming refactor cannot silently change bytes on the wire.

use syna_core::blob::{BLOB_CHUNK_BYTES, decrypt_chunk, encrypt_chunk};

const KEY: [u8; 32] = [0x11; 32];
const NONCE_PREFIX: [u8; 4] = [0x22; 4];

#[test]
fn first_chunk_vector_matches() {
    let plaintext = b"Syna blob chunk vector test!!";
    let expected = hex::decode(
        "af7d85d991b4ee74485ff5df665accba0e405532393a9a62a178dd240722f7c7\
         ba2a13b63ef2ddaa68a2bf6edd",
    )
    .unwrap();
    let sealed = encrypt_chunk(&KEY, &NONCE_PREFIX, 0, plaintext.len() as u64, plaintext).unwrap();
    assert_eq!(sealed, expected);
    assert_eq!(
        decrypt_chunk(&KEY, &NONCE_PREFIX, 0, plaintext.len() as u64, &sealed).unwrap(),
        plaintext
    );
}

#[test]
fn short_last_chunk_vector_matches() {
    let plaintext_size = BLOB_CHUNK_BYTES as u64 + 20;
    let plaintext: Vec<u8> = (0..20).collect();
    let expected = hex::decode(
        "c085d2a049dbf562bcf4a458c683a78c1ee146acea9c59e88800e5b35202cbc0\
         9ca37395",
    )
    .unwrap();
    let sealed = encrypt_chunk(&KEY, &NONCE_PREFIX, 1, plaintext_size, &plaintext).unwrap();
    assert_eq!(sealed, expected);
    assert_eq!(
        decrypt_chunk(&KEY, &NONCE_PREFIX, 1, plaintext_size, &sealed).unwrap(),
        plaintext
    );
}

#[test]
fn aad_binds_index_and_total_size() {
    let plaintext = b"chunk".as_slice();
    let sealed = encrypt_chunk(&KEY, &NONCE_PREFIX, 0, plaintext.len() as u64, plaintext).unwrap();
    assert!(decrypt_chunk(&KEY, &NONCE_PREFIX, 1, plaintext.len() as u64, &sealed).is_err());
    assert!(decrypt_chunk(&KEY, &NONCE_PREFIX, 0, plaintext.len() as u64 + 1, &sealed).is_err());
}
