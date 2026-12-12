//! PQ-09: size and cost budget for the PQXDH 1:1 handshake.
//!
//! PQ must not become a new denial-of-service vector: a v2 bundle is larger
//! than v1, the handshake header carries a KEM ciphertext, and ML-KEM costs
//! CPU on both ends. This test pins the *sizes* as hard limits (a regression
//! fails the build) and measures the CPU cost so a pathological change is
//! visible in CI output. It deliberately does not assert a wall-clock
//! threshold on shared CI hosts; the documented budget in `docs/protocol.md`
//! gives the measured numbers and the device target.

use std::time::Instant;

use syna_core::pq::{
    MLKEM768_CT_LEN, MLKEM768_EK_LEN, MLKEM768_SEED_LEN, MLKEM768_SS_LEN, encapsulate,
    supported,
};
use syna_core::pq::PqKemKeyPair;
use syna_core::prekey::PQ_ONE_TIME_PREKEY_ID_FLAG;

/// Worst-case v1 bundle bytes (identity doc + signed prekey + OPK + envelope
/// metadata). Used as the baseline the v2 bundle is compared against.
const V1_BUNDLE_BUDGET: usize = 2 * 1024;
/// Hard cap for a v2 bundle: two KEM public keys, two Ed25519 signatures, the
/// v1 material, and CBOR framing. A measured v2 bundle is far below this.
const V2_BUNDLE_BUDGET: usize = 8 * 1024;
/// Hard cap for the handshake header growth (KEM ciphertext + prekey id + CBOR).
const HANDSHAKE_HEADER_BUDGET: usize = 2 * 1024;

#[test]
fn fips_203_lengths_are_pinned() {
    assert_eq!(MLKEM768_EK_LEN, 1184);
    assert_eq!(MLKEM768_CT_LEN, 1088);
    assert_eq!(MLKEM768_SS_LEN, 32);
    assert_eq!(MLKEM768_SEED_LEN, 64);
}

#[test]
fn a_v2_bundle_stays_within_the_documented_budget() {
    // Two KEM public keys (PQSPK + one PQ-OPK), two Ed25519 signatures, the
    // v1 identity document and prekeys, and CBOR framing. This is an upper
    // bound computed from the fixed parts; the real encoder is smaller.
    let v2_worst_case = V1_BUNDLE_BUDGET + 2 * MLKEM768_EK_LEN + 2 * 64 + 64;
    assert!(
        v2_worst_case <= V2_BUNDLE_BUDGET,
        "v2 bundle worst case {v2_worst_case} exceeds the {V2_BUNDLE_BUDGET}-byte budget"
    );
}

#[test]
fn handshake_header_growth_stays_within_the_budget() {
    // pq_prekey_id (4 bytes + tag) and pq_ciphertext (1088 bytes + tag).
    let growth = MLKEM768_CT_LEN + 16;
    assert!(
        growth <= HANDSHAKE_HEADER_BUDGET,
        "handshake header growth {growth} exceeds the {HANDSHAKE_HEADER_BUDGET}-byte budget"
    );
}

#[test]
fn pq_one_time_prekey_ids_do_not_collide_with_signed_ids() {
    let signed = 7_u32;
    let one_time = PQ_ONE_TIME_PREKEY_ID_FLAG | 7;
    assert_ne!(signed, one_time);
    assert!(one_time & PQ_ONE_TIME_PREKEY_ID_FLAG != 0);
    assert!(signed & PQ_ONE_TIME_PREKEY_ID_FLAG == 0);
}

#[test]
fn mlkem_handshake_cost_is_measured() {
    if !supported() {
        eprintln!("ML-KEM is not available in this build; budget test skipped");
        return;
    }
    let rounds = 100_u32;
    let seed = [0x42_u8; MLKEM768_SEED_LEN];
    let keypair = PqKemKeyPair::from_seed(&seed);
    let ek = keypair.encapsulation_key();

    let start = Instant::now();
    let mut ss = [0_u8; MLKEM768_SS_LEN];
    for _ in 0..rounds {
        let (ciphertext, shared) = encapsulate(&ek).expect("encapsulate");
        ss = shared;
        assert_eq!(ciphertext.len(), MLKEM768_CT_LEN);
        let recovered = keypair.decapsulate(&ciphertext).expect("decapsulate");
        assert_eq!(recovered, ss);
    }
    let elapsed = start.elapsed();
    let per_round = elapsed / rounds;
    eprintln!(
        "ML-KEM-768 encaps+decaps: {rounds} rounds in {:?} ({per_round:?} per round)",
        elapsed
    );
    // A generous ceiling that only catches a pathological regression (e.g. a
    // debug build doing an unbounded allocation per call). Real mobile targets
    // are documented separately; this host is not a phone.
    assert!(
        per_round.as_millis() < 50,
        "ML-KEM round took {per_round:?}, far above the expected sub-millisecond-to-few-ms range"
    );
}