//! MET-12: deterministic traffic-shape measurement and regression gate.
//!
//! The relay (and anyone who can read the relay's database) sees the Syna
//! ciphertext length, not the payload length. This test measures the two
//! padding paths that produce that length:
//!
//! * the 1:1 ratchet envelope, whose padded ciphertext length comes directly
//!   from [`syna_core::padding::padded_ciphertext_len`];
//! * MLS application messages, whose serialized length is the same bucket plus
//!   the fixed 62–64-byte MLS framing prefix.
//!
//! It also measures the send-jitter policy from its pure form: a uniform sample
//! in `0..=500 ms` (the Kotlin `SendJitter.DEFAULT_MAX_DELAY_MS` bound, read from
//! the app source below) mapped to a delay without sleeping. The test never
//! waits, so the distribution is deterministic and not a wall-clock flake.
//!
//! Run the operator report with:
//!
//! ```sh
//! ./scripts/traffic-shape.sh
//! ```
//!
//! The assertions are the regression gate: a message that stops landing on a
//! shared bucket, a bucket that stops being monotonic, a new bucket only one
//! path uses, or a jitter policy outside the documented window fails
//! `cargo test --workspace`. What this does not measure (real TLS records,
//! packet boundaries, message/recipient counts, correlation over time) is
//! listed in `docs/security/traffic-analysis.md`.

use std::collections::BTreeSet;

use syna_core::crypto::TAG_LEN;
use syna_core::identity::Identity;
use syna_core::mls::MlsClient;
use syna_core::padding::{
    MAX_PAD_PAYLOAD, PAD_BUCKETS, PAD_LEN_BYTES, bucket_for_len, padded_ciphertext_len,
};

/// Conservative bound on MLS content framing, the Ed25519 signature, and the
/// AEAD tag (`MLS_APPLICATION_OVERHEAD` in `core/src/mls.rs`).
const MLS_APPLICATION_OVERHEAD: usize = 128;
/// Smallest and largest observed MLS wire overhead over the bucket ciphertext.
const MLS_FRAMING_MIN: usize = 62;
const MLS_FRAMING_MAX: usize = 64;
/// Number of deterministic jitter samples per report.
const JITTER_SAMPLES: usize = 10_000;
/// The Kotlin implementation is the authority for the production bound.
const SEND_JITTER_SOURCE: &str =
    include_str!("../../android/app/src/main/java/com/syna/app/data/SendJitter.kt");

fn documented_jitter_max() -> u64 {
    let marker = "DEFAULT_MAX_DELAY_MS = ";
    let start = SEND_JITTER_SOURCE
        .find(marker)
        .expect("SendJitter.DEFAULT_MAX_DELAY_MS is missing")
        + marker.len();
    let digits: String = SEND_JITTER_SOURCE[start..]
        .chars()
        .take_while(char::is_ascii_digit)
        .collect();
    digits
        .parse()
        .expect("SendJitter.DEFAULT_MAX_DELAY_MS is not a number")
}

/// Deterministic replacement for the platform RNG. Xorshift64* is enough to
/// model a uniform policy; it is not used for any secret.
struct Sample(u64);

impl Sample {
    fn next_u64(&mut self) -> u64 {
        let mut value = self.0;
        value ^= value >> 12;
        value ^= value << 25;
        value ^= value >> 27;
        self.0 = value;
        value.wrapping_mul(0x2545_F491_4F6C_DD1D)
    }
}

/// The pure send-jitter policy: `Random.nextLong(max + 1)` is uniform over
/// `0..=max`, and this maps one uniform word to that delay without sleeping.
fn jitter_delay_ms(sample: u64, max_ms: u64) -> u64 {
    if max_ms == 0 {
        0
    } else {
        sample % (max_ms + 1)
    }
}

fn sorted_unique(mut values: Vec<usize>) -> Vec<usize> {
    values.sort_unstable();
    values.dedup();
    values
}

/// Payload sizes that exercise every 1:1 bucket boundary: the largest payload
/// in the bucket, one byte past it, and a mid-bucket size.
fn one_to_one_payloads() -> Vec<usize> {
    let mut payloads = vec![0, 1, 2, 100, 491, 492, 493];
    for bucket in PAD_BUCKETS {
        let boundary = bucket - TAG_LEN - PAD_LEN_BYTES;
        payloads.push(boundary);
        if boundary < MAX_PAD_PAYLOAD {
            payloads.push(boundary + 1);
        }
        payloads.push(bucket / 2);
    }
    sorted_unique(payloads)
}

/// Payload sizes that exercise every MLS application bucket boundary. The MLS
/// path reserves 128 bytes of framing inside the bucket.
fn mls_payloads() -> Vec<usize> {
    let mut payloads = vec![0, 1, 2, 100];
    for bucket in PAD_BUCKETS {
        let boundary = bucket - MLS_APPLICATION_OVERHEAD;
        payloads.push(boundary);
        if bucket < PAD_BUCKETS[PAD_BUCKETS.len() - 1] {
            payloads.push(boundary + 1);
        }
        payloads.push(bucket / 2);
    }
    sorted_unique(payloads)
}

#[test]
fn size_buckets_are_shared_and_monotonic() {
    assert_eq!(
        documented_jitter_max(),
        500,
        "documented jitter window changed"
    );

    let one_to_one = one_to_one_payloads();
    let mut one_to_one_sizes = Vec::new();
    let mut one_to_one_buckets = BTreeSet::new();
    for &payload in &one_to_one {
        let size = padded_ciphertext_len(payload).expect("1:1 payload within the largest bucket");
        assert!(
            PAD_BUCKETS.contains(&size),
            "1:1 payload {payload} produced non-bucket size {size}"
        );
        assert_eq!(
            size,
            bucket_for_len(payload + TAG_LEN + PAD_LEN_BYTES).unwrap(),
            "1:1 bucketing is not the smallest fitting bucket"
        );
        one_to_one_sizes.push(size);
        one_to_one_buckets.insert(size);
    }

    // The size function is total and monotonic over payload length: the largest
    // payload in a bucket and one byte past it straddle the next bucket.
    for pair in one_to_one_sizes.windows(2) {
        assert!(
            pair[1] >= pair[0],
            "1:1 padded sizes are not monotonic: {pair:?}"
        );
    }
    assert_eq!(
        one_to_one_buckets,
        PAD_BUCKETS.into_iter().collect(),
        "1:1 path does not reach every shared bucket"
    );
    assert!(padded_ciphertext_len(MAX_PAD_PAYLOAD + 1).is_none());

    // MLS application messages: measure the real serialized wire length.
    let identity = Identity::generate().expect("identity");
    let mut client = MlsClient::new();
    client
        .create_group(&identity, [0x7A_u8; 16])
        .expect("MLS group");

    let mls = mls_payloads();
    let mut mls_wires = Vec::new();
    let mut mls_buckets = BTreeSet::new();
    for &payload in &mls {
        let wire = client
            .create_message(&identity, &vec![0x5A_u8; payload])
            .unwrap();
        let expected_bucket = bucket_for_len(payload + MLS_APPLICATION_OVERHEAD)
            .expect("MLS payload within the largest bucket");
        assert!(
            PAD_BUCKETS.contains(&expected_bucket),
            "MLS payload {payload} needs non-bucket {expected_bucket}"
        );
        let framing = wire.len() - expected_bucket;
        assert!(
            (MLS_FRAMING_MIN..=MLS_FRAMING_MAX).contains(&framing),
            "MLS payload {payload}: expected {expected_bucket}+62..64, got {} bytes",
            wire.len()
        );
        mls_wires.push(wire.len());
        mls_buckets.insert(expected_bucket);
    }
    for pair in mls_wires.windows(2) {
        assert!(
            pair[1] >= pair[0],
            "MLS wire sizes are not monotonic: {pair:?}"
        );
    }
    assert_eq!(
        mls_buckets,
        PAD_BUCKETS.into_iter().collect(),
        "MLS path does not reach every shared bucket"
    );

    // The regression gate the control names: both paths land in one bucket set.
    assert_eq!(
        one_to_one_buckets, mls_buckets,
        "1:1 and MLS no longer share the same bucket set"
    );

    println!("== MET-12 size report: shared buckets ==");
    println!("bucket rows: {}", PAD_BUCKETS.len());
    println!(
        "{:>10}  {:>12}  {:>12}",
        "bucket", "1:1 max payload", "MLS wire"
    );
    for bucket in PAD_BUCKETS {
        let max_payload = bucket - TAG_LEN - PAD_LEN_BYTES;
        let mls_wire = client
            .create_message(
                &identity,
                &vec![0x5A_u8; bucket.saturating_sub(MLS_APPLICATION_OVERHEAD)],
            )
            .map(|wire| wire.len())
            .unwrap_or(0);
        println!("{bucket:>10}  {max_payload:>12}  {mls_wire:>12}");
    }
    println!("1:1 bucket classes: {one_to_one_buckets:?}\nMLS bucket classes: {mls_buckets:?}");
}

#[test]
fn send_jitter_policy_is_uniform_within_the_documented_window() {
    let max_ms = documented_jitter_max();
    assert_eq!(max_ms, 500, "documented jitter window changed");
    assert_eq!(jitter_delay_ms(0, 0), 0, "disabled jitter must not sleep");

    let mut rng = Sample(0x9E37_79B9_7F4A_7C15);
    let mut delays = Vec::with_capacity(JITTER_SAMPLES);
    let mut deciles = [0_usize; 10];
    for _ in 0..JITTER_SAMPLES {
        let delay = jitter_delay_ms(rng.next_u64(), max_ms);
        assert!(
            delay <= max_ms,
            "jitter {delay} ms is outside the 0..={max_ms} ms window"
        );
        // Ten equal 50 ms bands, with the final band inclusive of 500.
        let band = ((delay * 10) / (max_ms + 1)) as usize;
        deciles[band.min(9)] += 1;
        delays.push(delay);
    }

    let total: u64 = delays.iter().sum();
    let mean = total as f64 / delays.len() as f64;
    let variance = delays
        .iter()
        .map(|delay| {
            let delta = *delay as f64 - mean;
            delta * delta
        })
        .sum::<f64>()
        / delays.len() as f64;
    let stddev = variance.sqrt();
    let min = *delays.iter().min().expect("samples");
    let max = *delays.iter().max().expect("samples");

    assert!(delays.contains(&0));
    assert!(delays.contains(&max_ms));
    assert!(
        (245.0..=255.0).contains(&mean),
        "uniform 0..=500 mean is {mean:.2}, expected about 250"
    );
    // Uniform 0..=500 has standard deviation 501 / sqrt(12) ~= 144.6.
    assert!(
        (135.0..=155.0).contains(&stddev),
        "uniform 0..=500 stddev is {stddev:.2}, expected about 144.6"
    );
    for (index, count) in deciles.iter().enumerate() {
        assert!(
            *count > 600,
            "jitter decile {index} only saw {count} of {JITTER_SAMPLES} samples"
        );
    }

    println!("== MET-12 send-jitter policy report ==");
    println!(
        "samples: {JITTER_SAMPLES}, window: 0..={max_ms} ms, min {min}, max {max}, mean {mean:.1}, stddev {stddev:.1}"
    );
    println!("deciles (50 ms bands): {deciles:?}");
    println!(
        "not measured: real scheduling latency, OS power state, retries, receipts, and typing indicators"
    );
    println!(
        "residual leaks: message count, recipient/fan-out count, ciphertext bucket, and coarse timing"
    );
}
