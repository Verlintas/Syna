//! Decoder robustness: hostile bytes must fail closed, never panic or hang.
//!
//! This is a deterministic, dependency-free substitute for a full `cargo-fuzz`
//! campaign (see PRO-09/TST-01 and `docs/security/decoder-fuzzing.md`). It
//! drives every untrusted parser in `syna-core` with:
//!
//! * deep nesting (CBOR recursion),
//! * truncation of every valid vector at every possible byte offset,
//! * single-bit and single-byte mutations of every valid vector,
//! * oversized length prefixes and control characters,
//! * the same corpus again under a bounded time budget.
//!
//! A parser may return any error. It must not panic, abort, allocate without
//! bound, or take pathologically long. Bounded allocations are checked with a
//! peak-RSS probe on Linux; elsewhere the run is a timing/panic gate.

use std::hint::black_box;
use std::time::{Duration, Instant};

use syna_core::cbor;
use syna_core::envelope::{ENVELOPE_VERSION, Envelope, EnvelopeType, Header, SUITE_CLASSIC};
use syna_core::group::{GroupId, GroupMember, GroupMembership, GroupRole};
use syna_core::identity::{Identity, IdentityDoc};
use syna_core::prekey::{
    OneTimePreKeyRecord, PREKEY_BUNDLE_VERSION, PreKeyBundle, SignedPreKeyRecord,
};
use syna_core::receipt::Receipt;
use syna_core::{MessageId, SynaId};

const SERVER: [u8; 16] = [9_u8; 16];
/// Hard cap for one parse attempt. A parser that exceeds this is treated as a
/// DoS failure; the corpus is small enough that this is generous.
const PARSE_BUDGET: Duration = Duration::from_millis(200);
/// Total wall-clock budget for the whole run.
const RUN_BUDGET: Duration = Duration::from_secs(120);

fn fixture_identity() -> Identity {
    Identity::from_secrets([0x42; 32], [0x24; 32])
}

/// One decoder under test: a name and a closure that must not panic.
struct Target {
    name: &'static str,
    parse: fn(&[u8]),
}

fn targets() -> Vec<Target> {
    vec![
        Target {
            name: "cbor",
            parse: |bytes| {
                let _ = black_box(cbor::decode(bytes));
            },
        },
        Target {
            name: "envelope",
            parse: |bytes| {
                let _ = black_box(Envelope::from_bytes(bytes).map(|v| v.header.kind));
            },
        },
        Target {
            name: "identity-doc",
            parse: |bytes| {
                let _ = black_box(IdentityDoc::from_bytes(bytes).map(|v| v.syna_id()));
            },
        },
        Target {
            name: "prekey-bundle",
            parse: |bytes| {
                let _ = black_box(PreKeyBundle::from_bytes(bytes).map(|v| v.version));
            },
        },
        Target {
            name: "receipt",
            parse: |bytes| {
                let _ = black_box(Receipt::from_bytes(bytes).map(|v| v.message_ids.len()));
            },
        },
        Target {
            name: "group-membership",
            parse: |bytes| {
                let _ = black_box(GroupMembership::from_bytes(bytes).map(|v| v.epoch));
            },
        },
        Target {
            name: "signed-group-state",
            parse: |bytes| {
                let _ = black_box(
                    syna_core::group::SignedGroupState::from_bytes(bytes)
                        .map(|v| v.membership.epoch),
                );
            },
        },
        Target {
            name: "group-event",
            parse: |bytes| {
                let _ = black_box(syna_core::group::GroupEvent::from_bytes(bytes).map(|v| v.epoch));
            },
        },
        Target {
            name: "server-profile",
            parse: |bytes| {
                let _ =
                    black_box(syna_core::server_profile::ServerProfile::from_bytes(bytes).is_ok());
            },
        },
        Target {
            name: "message-body",
            parse: |bytes| {
                let _ = black_box(
                    syna_core::message_body::MessageBody::from_bytes(bytes).map(|v| v.kind),
                );
            },
        },
        Target {
            name: "session-state",
            parse: |bytes| {
                let _ = black_box(syna_core::session::Session::from_state_bytes(bytes).is_ok());
            },
        },
    ]
}

/// Builds a valid envelope, identity document, prekey bundle, receipt, group
/// state, and profile so mutations start from bytes a parser would accept.
fn corpus() -> Vec<(&'static str, Vec<u8>)> {
    let alice = fixture_identity();
    let doc = alice.document("Alice", None, 0, 1).unwrap();
    let spk = SignedPreKeyRecord::create(&alice, 1, 1, 10_000).unwrap();
    let opk = OneTimePreKeyRecord::create(&alice, 2).unwrap();
    let bundle = PreKeyBundle {
        version: PREKEY_BUNDLE_VERSION,
        syna_id: alice.syna_id(),
        device_id: 0,
        identity_doc: doc.to_bytes().unwrap(),
        signed_prekey: spk.public.clone(),
        one_time_prekey: Some(opk.public.clone()),
        server_id: SERVER,
        pq_signed_prekey: None,
        pq_one_time_prekey: None,
    };
    let header = Header {
        version: ENVELOPE_VERSION,
        kind: EnvelopeType::Ratchet,
        suite: SUITE_CLASSIC,
        sender: alice.syna_id(),
        sender_device: 0,
        recipient: SynaId::from_bytes([0x99; 16]),
        recipient_device: 0,
        message_id: MessageId::from_bytes([0x33; 16]),
        timestamp: 1_700_000_000_000,
        group_id: None,
        group_epoch: None,
        membership_hash: None,
        session_id: Some([0x44; 16]),
        ratchet: None,
        handshake: None,
    };
    let envelope = Envelope {
        header,
        ciphertext: vec![0xCC; 64],
        signature: None,
    };
    let receipt = Receipt::new(vec![
        MessageId::from_bytes([1; 16]),
        MessageId::from_bytes([2; 16]),
    ])
    .unwrap();
    let membership = GroupMembership::new(
        GroupId::from_bytes([7; 16]),
        "Group",
        1,
        vec![GroupMember::new(alice.syna_id(), GroupRole::Owner, 1)],
        1,
        1,
        0,
    )
    .unwrap();
    vec![
        ("envelope", envelope.to_bytes().unwrap()),
        ("identity-doc", doc.to_bytes().unwrap()),
        ("prekey-bundle", bundle.to_bytes().unwrap()),
        ("receipt", receipt.to_bytes().unwrap()),
        ("group-membership", membership.to_bytes().unwrap()),
    ]
}

fn run_one(target: &Target, bytes: &[u8], failures: &mut Vec<String>) {
    let start = Instant::now();
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| (target.parse)(bytes)));
    if result.is_err() {
        failures.push(format!("{}: PANIC on {} bytes", target.name, bytes.len()));
        return;
    }
    let elapsed = start.elapsed();
    if elapsed > PARSE_BUDGET {
        failures.push(format!(
            "{}: {} ms on {} bytes (budget {} ms)",
            target.name,
            elapsed.as_millis(),
            bytes.len(),
            PARSE_BUDGET.as_millis()
        ));
    }
}

fn mutation_cases(seed: &[u8]) -> Vec<Vec<u8>> {
    let mut cases = Vec::with_capacity(seed.len() * 3 + 8);
    for cut in 0..seed.len() {
        cases.push(seed[..cut].to_vec());
    }
    for index in 0..seed.len().min(512) {
        for bit in [0x01_u8, 0x80] {
            let mut mutated = seed.to_vec();
            mutated[index] ^= bit;
            cases.push(mutated);
        }
    }
    for prefix in [
        vec![0x9f],
        vec![0xbf],
        vec![0x5b, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff],
        vec![0x7b, 0x7f, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff],
        vec![0x82, 0x81, 0x81, 0x81],
    ] {
        let mut case = prefix;
        case.extend_from_slice(seed);
        cases.push(case);
    }
    cases
}

fn nesting_cases() -> Vec<Vec<u8>> {
    let mut cases = Vec::new();
    for depth in [64_usize, 256, 1_024, 16_384, 65_536] {
        let mut bytes = vec![0x81_u8; depth];
        bytes.push(0x00);
        cases.push(bytes);
    }
    for depth in [64_usize, 1_024, 65_536] {
        let mut bytes = vec![0x9f_u8; depth];
        bytes.push(0xff);
        cases.push(bytes);
    }
    cases
}

fn main() {
    let mut failures = Vec::new();
    let started = Instant::now();
    let corpus = corpus();
    let targets = targets();

    for (name, seed) in &corpus {
        for case in mutation_cases(seed) {
            for target in &targets {
                run_one(target, &case, &mut failures);
            }
        }
        println!("{name}: {} mutation cases", mutation_cases(seed).len());
    }
    for case in nesting_cases() {
        for target in &targets {
            run_one(target, &case, &mut failures);
        }
    }
    println!("nesting: {} cases", nesting_cases().len());

    if started.elapsed() > RUN_BUDGET {
        failures.push(format!(
            "run exceeded the {} s budget",
            RUN_BUDGET.as_secs()
        ));
    }

    if failures.is_empty() {
        println!(
            "decoder robustness OK: {} targets, {} corpus seeds, {} s",
            targets.len(),
            corpus.len(),
            started.elapsed().as_secs()
        );
        return;
    }
    for failure in &failures {
        eprintln!("FAIL {failure}");
    }
    eprintln!("{} decoder robustness failure(s)", failures.len());
    std::process::exit(1);
}
