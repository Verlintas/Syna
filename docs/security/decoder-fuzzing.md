# Decoder fuzzing

Every byte that reaches a Syna parser is attacker-controlled: envelopes,
prekey bundles, identity documents, receipts, group state and events, server
profiles, session snapshots, and (eventually) MLS wire objects. A decoder panic
can crash the relay; an unbounded allocation can take it down; a non-terminating
decode is the same denial of service with a nicer log line.

This page describes the gate that exists today and the campaign that is planned.

## Layer 1: deterministic robustness gate (required on every change)

`core/examples/decoder_robustness.rs` drives every untrusted decoder with:

| Input class | What it catches |
| --- | --- |
| Every truncation of a valid object, at every byte offset | length/offset bugs, slice panics |
| Single-bit mutations over the first 512 bytes | bounds, enum, and arithmetic bugs |
| Indefinite-length and oversized length prefixes | allocation bombs, integer overflow |
| Nested arrays 64 … 65,536 deep | CBOR recursion and stack exhaustion |
| Unbalanced container starts | missing-terminator hangs |

Each parse runs under `catch_unwind` with a per-input wall-clock budget
(`PARSE_BUDGET`) and a whole-run budget (`RUN_BUDGET`). A panic, a hang, or a
budget overrun fails the gate. Any `Err` is fine: decoders are allowed to reject
hostile input, they are not allowed to crash on it.

Run it directly:

```sh
./scripts/check-decoder-robustness.sh
```

It runs on the pinned stable toolchain with `--locked`, so it works in the
normal CI job without a nightly toolchain or a fuzz corpus.

Baseline facts the gate already confirms (2026-12):

- `cbor::decode` rejects nesting deeper than 1,000 without recursion; ciborium's
  own limit (256) is the effective bound, and the canonical re-encode pass is
  the second barrier.
- All five corpus formats round-trip and every truncation/mutation fails closed.

## Layer 2: coverage-guided fuzzing (scheduled)

`cargo-fuzz` (libFuzzer) needs a nightly toolchain and a corpus directory. When a
nightly toolchain is available the plan is:

```sh
cargo install cargo-fuzz --locked
cargo fuzz init
# targets map 1:1 to Layer 1
cargo fuzz add cbor_decode -- -max_total_time=60
cargo fuzz run identity_doc -- -max_total_time=60
cargo fuzz run envelope -- -max_total_time=60
cargo fuzz run prekey_bundle -- -max_total_time=60
cargo fuzz run receipt -- -max_total_time=60
cargo fuzz run group_membership -- -max_total_time=60
cargo fuzz run group_event -- -max_total_time=60
cargo fuzz run server_profile -- -max_total_time=60
cargo fuzz run session_state -- -max_total_time=60
```

Rules for the campaign:

- **One target per parser**, same seeds as the Layer 1 corpus (`corpus()` in the
  example).
- **Corpus is committed** under `fuzz/corpus/<target>/` so a new contributor
  starts from known-interesting inputs, not zero.
- **Crash artifacts are release blockers.** A minimized input that panics is
  added to the Layer 1 corpus and stays there.
- **Bounded time in CI**: 60 s per target on a schedule, not an hour, and never
  on a pull request (flaky signal would train reviewers to ignore it).
- **Pin the fuzz toolchain separately** from the release toolchain
  (`fuzz/rust-toolchain.toml`), so a nightly regression cannot block a release.

## Layer 3: MLS and transport

`openmls` parses KeyPackages, Welcomes, and PublicMessages. Syna already wraps
those calls (`core/src/mls.rs`); the fuzz targets above cover the CBOR around
them. MLS wire objects need their own target once the dependency can be driven
without a live group, and the server-side ClientHello path needs a transport-level
target when the transport moves into Rust.

## What this does not prove

- It does not prove absence of bugs; it proves the parsers' failure modes are
  crashes, not hangs or panics, for this corpus.
- It does not cover signature verification, AEAD decryption, or state-machine
  ordering; those are property tests (`TST-02`) and protocol interop (`TST-03`).
- It does not replace an audit.
