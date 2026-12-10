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

## Layer 2: coverage-guided fuzzing (scheduled and on every PR)

`fuzz/` is a detached workspace with ten libFuzzer targets, one per untrusted
parser: `cbor_decode`, `envelope_decode`, `message_body_decode`, `receipt`,
`prekey_bundle`, `identity_doc`, `group_membership`, `group_event`,
`server_profile`, `session_state`.

`.github/workflows/fuzz.yml` builds them with a pinned nightly and runs a
bounded smoke on each push/PR plus a longer weekly run. Crash artifacts and the
evolved corpus are uploaded, never committed.

Run them locally (the `cargo` on `PATH` is not a rustup proxy on every machine,
so invoke the proxy explicitly):

```sh
cd fuzz
PATH="$HOME/.cargo/bin:$PATH" RUSTUP_TOOLCHAIN=nightly \
  "$HOME/.cargo/bin/cargo" fuzz build
PATH="$HOME/.cargo/bin:$PATH" RUSTUP_TOOLCHAIN=nightly \
  "$HOME/.cargo/bin/cargo" fuzz run prekey_bundle -- -runs=5000
```

Rules for the campaign:

- **One target per parser**, seeded from the Layer 1 corpus where practical.
- **A crash artifact is a release blocker**; add the minimized input to the
  Layer 1 corpus so the stable gate covers it forever.
- **Bounded time in CI**: 90 s per target on a pull request, 30 minutes weekly;
  never an hour on a PR.
- **Pin the fuzz toolchain separately** (`FUZZ_TOOLCHAIN` in the workflow) so a
  nightly regression is a scheduled decision, not a surprise.

## Layer 2.1: what the 0.1.x gate actually ran

On 2026-12-11 all ten targets built and ran 800 executions each with
`-max_len=2048` and no crash. The stable Layer 1 gate remains the required
check because it needs no nightly toolchain.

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
