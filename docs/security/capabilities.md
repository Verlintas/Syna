# Capability and crypto-suite registry

Cryptographic changes need a way to say "this peer can do X" without a flag day
and without a silent downgrade. This page describes the registry in
`core/src/capability.rs`, which is the single place that names suites and
capabilities, and the rules a caller must follow.

## Suites

A suite is the algorithm bundle an envelope is protected with. The identifier is
inside the envelope header and is covered by the transcript, so a peer cannot
change it unnoticed.

| ID | Name | Components | Status |
| --- | --- | --- | --- |
| 1 | `classic` | X25519 X3DH, Ed25519, AES-256-GCM, HKDF-SHA256 | shipped (0.1.x) |
| 2 | `hybrid-x25519-mlkem768` | X25519 + ML-KEM-768 KEM, Ed25519 | defined, **not implemented** |
| 3 | `hybrid-pq-signatures` | suite 2 + ML-DSA-65 composite signatures | reserved |

`suite_supported` is deliberately conservative: only `classic` returns true
today. A build that cannot verify ML-DSA-65 must reject suite 3 rather than
treat it as classic, and `suite_name` returns an error for any id the build does
not know.

## Capabilities

Capabilities are optional features that do **not** change the wire format on
their own. They are negotiated as an intersection; an empty intersection is a
decision for the caller (refuse the session, or warn and continue in legacy
mode), never a silent default.

| Bit | Token | Meaning | Shipped |
| --- | --- | --- | --- |
| 0 | `pq-tls` | transport offers `X25519MLKEM768` | relay: yes; client: yes (bundled Conscrypt 2.10.0) |
| 1 | `pqxdh` | PQXDH-style 1:1 handshake | no |
| 2 | `pq-signatures` | ML-DSA-65 composite identity signatures | no |
| 3 | `group-checkpoint` | signed group consistency checkpoints | relay: yes; client: yes |
| 4 | `mls-pq` | MLS PQ ciphersuites (experimental) | no |
| 5 | `header-confidentiality` | recipient-encrypted envelope headers | no |

The relay advertises its set in `GET /v1/server` as a comma-separated
`capabilities` string. A test asserts it never lists a capability the relay does
not implement, so the advertisement cannot run ahead of the code.

`pq-tls` means the transport offers the hybrid group; it says nothing about the
E2EE payload, the identity signature (still Ed25519), or forward secrecy. See
[transport](../transport.md) for what hybrid TLS does and does not protect.

## Rules for callers

1. **Parse, do not guess.** `Capabilities::parse` rejects unknown and duplicate
   tokens. Dropping what you do not understand turns a downgrade into a default.
2. **Negotiate by intersection.** `Capabilities::negotiate` never invents a
   capability and never keeps one the peer did not offer.
3. **Require what you depend on.** `Capabilities::require(bit)` is the
   enforcement point; a feature that needs `pqxdh` must fail closed when the
   intersection lacks it, with a warning the user can see.
4. **Never reuse a suite id or bit.** Removed values are reserved forever.
5. **Advertise only shipped capabilities.** `relay_capabilities` and the client
   equivalent must track the implementation, and a test should pin it.

## Rollout checklist for a new capability

- [ ] Add the bit and token; add a test for parse/render/unknown/duplicate.
- [ ] Implement the feature behind the capability check, with the legacy path
      still working.
- [ ] Advertise it only after the feature is tested; update this table.
- [ ] Add a downgrade test: a peer that claims the capability but omits the
      payload must be rejected, not silently downgraded.
- [ ] Record the control in [controls.toml](controls.toml) with evidence.

## What this does not do

- It does not negotiate **for** the caller; a caller that ignores the
  intersection gets no protection from this module.
- It does not make the relay honest. Capabilities are claims; a malicious peer
  can lie about them, and only the protocol transcript (suite inside the
  signature) makes a lie detectable in the cases where that matters.
- It does not implement any algorithm. It records what exists.
