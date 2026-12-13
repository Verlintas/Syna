# Security programme status

Generated from `docs/security/controls.toml` on 2026-12-14. Do not edit by
hand; run `python3 scripts/security-program.py --write-status`.

**107 controls** — 82 verified, 0 waived, 3 not applicable, 17 implemented, 2 in progress, 3 planned.

## Gates

| Gate | Status | Done | Blockers |
| --- | --- | --- | --- |
| G0 — Baseline, claims, and documentation truth | READY | 8/8 | 0 |
| G1 — Supply chain and release integrity | open | 11/13 | 2 |
| G2 — Data protection at rest: backup, keys, restore | READY | 7/7 | 0 |
| G3 — Transport and server identity | READY | 12/12 | 0 |
| G4 — Android endpoint hardening | READY | 11/11 | 0 |
| G5 — Metadata and traffic-analysis privacy | open | 6/13 | 7 |
| G6 — Protocol and key lifecycle | open | 12/22 | 10 |
| G7 — Assurance, testing, and operations | open | 18/21 | 3 |

## Open P0

_None. Every Phase 0 control is verified, waived, or not applicable._

## By phase

- **P0** — Phase 0 — next 30 days, no protocol break: 32/32
- **P1** — Phase 1 — 1–3 months, contained design work: 43/53
- **P2** — Phase 2 — 3–6 months, protocol/privacy migration: 10/20
- **P3** — Phase 3 — 6–12 months, research and default flips: 0/2

## How to reproduce

```sh
python3 scripts/security-program.py --check        # register/evidence/waiver drift
python3 scripts/security-program.py --gate G2     # release gate
python3 scripts/security-program.py --write-status # regenerate this page
```

A gate is ready only when every control in it is verified, waived, or not
applicable. An external audit is still required before any external security
claim; this page records internal state, not assurance.
