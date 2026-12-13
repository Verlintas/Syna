# Traffic-shape measurement (MET-12)

Status: deterministic harness plus residual-risk record. Syna is unaudited; this
page describes what the harness measures, not a traffic-analysis resistance
claim. Owner: security programme. The v1 and v2 1:1 paths are both measured;
the v2 numbers were added by MET-13.

## 1. What the harness measures

The relay sees a Syna ciphertext length, not a payload length. The same relay
also sees when each envelope arrives. The harness measures the deterministic
part of that exposure:

- **Size, 1:1 path.** `core::padding::padded_ciphertext_len` maps the canonical
  payload length to the smallest shared bucket in `PAD_BUCKETS` (512 B … 1 MiB).
  The test covers every bucket boundary, the bucket maximum, one byte past the
  maximum, and mid-bucket sizes.
- **Size, v2 path (MET-13).** The v2 recipient-wrapped header keeps the body on
  the same bucket and adds a fixed outer framing. Measured by
  `cargo test -p syna-core --test envelope_v2 padding_report_v2`:
  a v1 ratchet envelope is bucket + 143 B (145 B from 65,536 B because the CBOR
  `size_class` widens), and a v2 ratchet envelope is bucket + 311 B (315 B from
  65,536 B). The offset is constant inside each width class, so v2 does not add
  a new content class for ordinary ratchets; it shifts every wire boundary.
  A SESSION_INIT keeps its own larger 64-byte header class, as in v1.

  Measured wire boundaries (ratchet kind, one envelope):

  | body bucket | v1 envelope | v2 envelope |
  | ---: | ---: | ---: |
  | 512 | 655 | 823 |
  | 1,024 | 1,167 | 1,335 |
  | 2,048 | 2,191 | 2,359 |
  | 4,096 | 4,239 | 4,407 |
  | 8,192 | 8,335 | 8,503 |
  | 16,384 | 16,527 | 16,695 |
  | 32,768 | 32,911 | 33,079 |
  | 65,536 | 65,681 | 65,851 |
  | 131,072 | 131,217 | 131,387 |
  | 262,144 | 262,289 | 262,459 |
  | 524,288 | 524,433 | 524,603 |
  | 1,048,576 | 1,048,721 | 1,048,891 |
- **Size, MLS path.** It creates real MLS application messages through
  `MlsClient::create_message`, records the serialized wire length, and checks
  that the bucket ciphertext is the same shared bucket plus the fixed 62–64-byte
  MLS framing prefix. It also reuses the operator table from
  `scripts/padding-report.sh` (the MET-05 regression test).
- **Timing policy.** It reads the production bound
  `SendJitter.DEFAULT_MAX_DELAY_MS = 500` from
  `android/app/src/main/java/com/syna/app/data/SendJitter.kt`, then samples the
  pure policy (`Random.nextLong(max + 1)` is uniform over `0..=max`) with a
  deterministic PRNG. It does not sleep, so the result cannot flake on a busy
  machine. The Kotlin implementation itself is covered by
  `android/app/src/test/java/com/syna/app/data/SendJitterTest.kt`.

The test asserts:

1. every 1:1 and MLS payload lands exactly on a shared bucket;
2. the bucket sequence is monotonic in payload length;
3. both paths reach the same 12-bucket set — the regression gate that fails if
   MLS padding, framing, or a new bucket drifts away from the 1:1 path;
4. the v2 ratchet wrapper overhead is exactly 311 B up to the 32,768 B bucket
   and 315 B from 65,536 B, so a padding or framing change cannot silently add
   a size class;
5. the jitter policy stays inside `0..=500 ms`, reaches both boundaries, has a
   mean near 250 ms, a standard deviation near `501 / sqrt(12) ≈ 144.6 ms`, and
   populates every 50 ms band.

## 2. Running it

```sh
./scripts/traffic-shape.sh
```

The script prints the MLS table, the shared-bucket table, and the jitter
distribution. Attach that stdout to the audit packet. The gate also runs as part
of the workspace suite:

```sh
cargo test --locked -p syna-core --test traffic_shape
cargo test --locked -p syna-core --test envelope_v2 padding_report_v2 -- --nocapture
```

## 3. What the harness proves

- The two shipped padding paths have the same ciphertext-length classes for
  application messages, so a small group message and a small 1:1 message do not
  separate by length at the relay.
- Padding is applied at every bucket, including the boundaries, and a payload
  just past a boundary moves to the next bucket rather than leaking its exact
  length.
- The send-jitter policy is a bounded uniform delay, not a constant or an
  unbounded sleep.
- A regression in any of those properties fails the workspace test suite.

It does **not** prove that the relay cannot infer content, activity, or
relationships. It measures Syna ciphertext (the payload the relay stores inside
TLS), not the bytes an observer sees on the network.

## 4. Residual leaks

These are accepted for v1 and are visible to the relay (and to an observer that
can correlate traffic):

- **Message count.** Every send is one envelope or one MLS message; the relay
  counts them per sender, recipient, and group. There is no cover traffic.
- **Recipient and fan-out count.** A group message is fanned out per member, so
  the relay sees the roster size and which mailbox receives a copy. Recipient
  IDs are routing metadata, not hidden by padding.
- **Ciphertext bucket.** Padding hides the exact payload length inside a bucket,
  but the bucket itself is a coarse content class. A 512 B message and a 1 MiB
  message are distinguishable, and repeated traffic in one bucket can be
  compared. A v2 envelope is bucket + a fixed 311/315 B offset, so it does not
  refine the bucket; it does make the stored length differ from v1 by a constant
  that identifies the layout (v1 vs v2) and, for an init, the header class.
- **Timing.** The 0–500 ms delay blunts sub-second correlation between an event
  (typing, receipt, notification, another message) and the following send. It is
  not cover traffic: message rate, burst shape, time of day, and relative order
  remain visible. The delay is independent per send and does not batch.
- **Handshake and Welcome sizes.** MLS proposal/commit private messages use a
  separate fixed 512-byte block and can land outside the twelve buckets; Welcomes
  are HPKE-encrypted group info and are not block-padded, so their size still
  tracks group state. Application vs handshake is therefore distinguishable.
- **TLS and packet boundaries.** The relay sees the post-TLS ciphertext length it
  stores. A passive network observer sees TLS 1.3 records, TCP segmentation, and
  IP headers, which can add their own boundaries and timing. The harness does not
  model those layers.
- **Fetch and push.** Fetch pages are fixed at 50 envelopes and 100 MLS messages,
  but the last page is short and the byte cap can shorten a page; push wake
  timing and frequency remain visible. See `docs/threat-model.md` §7 and §11.

## 5. What remains manual

The deterministic harness is not a substitute for a lab capture. A release
review still needs a real device and relay:

1. Run a relay and two clients on a controlled network; capture TLS records at
   the relay (or on the loopback interface) while sending a scripted mix of 1:1
   and MLS payload sizes, receipts, typing indicators, and retries.
2. Record the observed TLS record size and inter-arrival distribution, and
   compare it with the harness table. TLS record padding and TCP segmentation are
   expected to differ from the Syna ciphertext length.
3. Measure message counts, recipient/fan-out counts, and coarse timing as the
   relay records them; confirm the residuals in §4 are the only ones present.
4. Repeat after adding PQ, attachments, or a padding change, and attach both
   captures to the audit packet.

That capture needs a real device/relay and is therefore outside the deterministic
gate; it is a release-checklist step, not a claim that the harness already made.
