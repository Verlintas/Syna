# Claims policy

Status: programme policy (DOC-02). Syna is **unaudited**. This page says what a
document, a release note, the website, or the app may say about security, and
how that is enforced.

The rule is one sentence: **no security claim without evidence, and no
"secure / private / anonymous / end-to-end" wording without an "unaudited"
qualifier next to it.**

## 1. What may be claimed today

These are facts about the tree, not assurances about outcomes. Each must still
be phrased as a mechanism, not a guarantee.

| May say | Condition |
| --- | --- |
| "End-to-end encrypted" | The message path is encrypted on the device and the relay stores ciphertext. Keep "unaudited" on the same page. Do not extend it to metadata, avatars, display names, or backups. |
| "The relay sees ciphertext and routing metadata" | Name the metadata: sender/recipient IDs, group membership, timing, sizes, IPs. Never "the relay sees only ciphertext". |
| "Self-hosted", "single-device", "no account recovery" | These are product properties with a documented limit (device loss is permanent). |
| "Forward secrecy" / "post-compromise recovery" | Only as the protocol property, with the dropped/skipped-key bound and ratchet caveat from `docs/protocol.md`. Not "forward-secure against a quantum adversary". |
| "Signed group events", "safety numbers", "pinned TLS" | Describe the mechanism and its limit (pinning is not an RFC 9266 exporter yet; safety numbers do not prove real-world identity). |
| "Unaudited", "pre-release", "known limitations" | Always allowed, and required on every claim surface. |

## 2. What may **not** be claimed

- Any unqualified "secure", "private", "anonymous", "unbreakable",
  "military-grade", "tamper-proof", "zero-knowledge", or "guaranteed".
- "Audited", "independently verified", "penetration tested", "certified", or
  "production-ready" — there is no external audit.
- "No metadata", "metadata-free", "anonymous", "untraceable", or "no logs". The
  relay deliberately sees the metadata listed in `docs/threat-model.md` §7.
- "Post-quantum" for message content, identity keys, or the ratchet. TLS hybrid
  key exchange is transport-only and is not implemented yet either; see
  `docs/threat-model.md` §16.
- "Encrypted backups" as a default. Backups are plaintext file trees until
  BKP-01 ships; operators must encrypt them.
- "Full revocation", "message deletion guarantee", or "burn is DRM". Removal and
  disappearing messages are sender- or client-enforced.
- "Group membership is hidden". MLS under server fan-out reveals the roster.

## 3. What needs a test or an audit before it may be claimed

| Claim | Needs |
| --- | --- |
| "Metadata-minimised" with a specific list | A leakage test (`TST-05`) that scans DB, logs, push, and wire output for the named fields |
| ~~"TLS exporter / channel binding"~~ | Shipped (`SRV-01`): the default client derives a per-connection RFC 9266 exporter whenever the relay advertises `tls-exporter`, and the relay verifies it; the OkHttp fingerprint fallback does not qualify for that claim |
| "Encrypted backups" | An authenticated archive implementation plus a restore drill (`BKP-01`/`BKP-03`) |
| "Post-quantum handshake" | PQXDH KATs, downgrade tests, and a negotiated-suite check (`PQ-02`, `TST-04`) |
| "Post-quantum forward secrecy" | A PQ ratchet design and tests (`PQ-07`); PQXDH alone is establishment only |
| "Audited" / "verified" | A published external audit report with scope and date |

## 4. Where the rule applies

- `README.md`, `SECURITY.md`, `docs/security-status.md`.
- Every page under `site/`.
- Every release note under `docs/release-notes/`, and the template.
- Every `docs/*.md` page (absolute claims are checked everywhere).
- Android user-visible strings: `res/values/strings.xml` and Kotlin string
  literals. The Android UI must carry at least one "unaudited/pre-release"
  statement.

Historical review snapshots under `docs/reviews/` are exempt: they describe the
tree as it was reviewed and are evidence about the past.

## 5. Enforcement

```sh
python3 scripts/security-claims.py          # CI gate
python3 scripts/security-claims.py --list   # what is allow-listed and why
python3 scripts/security-claims.py --check  # same as the default
```

The checker fails when:

- an absolute claim is not negated/limited in its own clause;
- a claim surface (README, site page, release note, security-status page) makes
  encryption/privacy claims without an "unaudited/pre-release" statement;
- a `audited` statement is positive and is not audit-log context;
- an allow-list entry in
  [`claims-allowlist.toml`](claims-allowlist.toml) no longer matches any line.

Allow-list entries are for text that is *not* a claim (protocol terminology,
negative statements, audit-log sentences, third-party products). They are not a
way to keep a real claim. Each entry needs a one-line `reason`, and a broad
pattern is a review flag.

## 6. Review rule

1. The author of any copy change runs `python3 scripts/security-claims.py`.
2. A reviewer reads every new claim and asks: *what evidence would make this
   false?* If the answer is "nothing we can test", delete the claim.
3. A claim that needs a control cites the control ID (for example `SRV-01`) in
   the text or the commit message.
4. Removing an "unaudited" note is a security change, not a copy edit.
5. If a release note or site page must describe an unreleased fix, phrase it as
   "intended" or "tracked" — not as shipped behaviour.

The register state for this rule is
[`controls.toml`](controls.toml) (`BASE-03`, `DOC-02`). It is `verified` only
while this page, the checker, and the CI step exist together.
