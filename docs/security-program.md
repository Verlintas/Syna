# Syna security programme

This page explains how the security work is *run*, not just what it contains. The
plan itself is [security-upgrade-checklist.md](security-upgrade-checklist.md);
this page defines the loop that keeps the plan, the code, the evidence, and CI
in agreement.

## Why a programme and not a checklist

A checklist rots in three predictable ways:

1. **Status drift.** Someone ships a control, the checkbox is never ticked, and
   the next reader re-does the work or assumes it is unstarted.
2. **Evidence drift.** A control is marked done but nothing reproducible proves
   it; "implemented" silently becomes the acceptance criterion.
3. **Scope drift.** A gap is discovered, discussed, and never filed, so the plan
   looks complete while the tree has a hole.

The programme fixes all three with one rule: **state lives in exactly one file,
everything else is generated or checked.**

| Artefact | Role | Owner of truth |
| --- | --- | --- |
| [security-upgrade-checklist.md](security-upgrade-checklist.md) | What and why: ids, rationale, acceptance criteria, non-goals | Human prose |
| [security/controls.toml](security/controls.toml) | Phase, status, owner, evidence, tests, waivers | Machine state |
| [security-program.md](security-program.md) | Gates, definition of done, workflow | This page |
| [../scripts/security-program.py](../scripts/security-program.py) | Generator and CI gate | Code |

The phased plan inside the checklist is **generated** from `controls.toml`; it is
delimited by `BEGIN/END GENERATED PHASED PLAN` markers. Do not edit it by hand.

## Gates

A *gate* is a coherent bundle of controls that must all be done before a
milestone claim. Gates are how "systematic" is enforced: work is scheduled by
gate, and CI can refuse a release whose gate is open.

| Gate | Name | Closes when |
| --- | --- | --- |
| G0 | Baseline, claims, documentation truth | Version/dependency inventory exists, envelope model is documented, no unqualified security claim is published |
| G1 | Supply chain and release integrity | Dependency audit and deny policy are required CI jobs, an SBOM ships with every release, no unmaintained crate remains |
| G2 | Data protection at rest | Backups are encrypted by default, restore is verified, server keys are protected and a compromise runbook exists |
| G3 | Transport and server identity | TLS exporter/channel binding is real (not a fingerprint stand-in), TLS is hardened, WebSocket and push paths are constrained |
| G4 | Android endpoint | Keystore security level is surfaced, keys are bound where possible, device posture is warned, UI leak surfaces are closed |
| G5 | Metadata and traffic-analysis privacy | Split-view checkpoints exist, sender linkage at rest is removed, local DB metadata is minimized, padding reaches groups |
| G6 | Protocol and key lifecycle | Atomic OPK pool, SPK rotation, key deletion, fuzz tests, then PQXDH and PQ identity behind capability bits |
| G7 | Assurance and operations | Fuzz/property/interop/device/load tests, monitoring, incident response, audit-readiness packet current |

Run the state of every gate at any time:

```bash
python3 scripts/security-program.py
```

A gate is `READY` only when every control filed under it is `verified`,
`waived`, or `not-applicable`. Anything else blocks.

## Definition of done for a single control

A control is `verified` only when **all** of the following hold:

1. **Code or documentation exists** and is referenced in `evidence`.
2. **A test or verification command exists** and is referenced in `tests`. For
   documentation controls this is a checker script; for operational controls it
   is a runbook command that a second person can execute.
3. **The acceptance criterion in the checklist is met**, not paraphrased.
4. **The evidence path exists in the repository** — CI fails otherwise, so a
   stale path cannot pretend to prove anything.

`implemented` means "code exists, test recorded, acceptance not yet confirmed".
It is a legitimate intermediate state and is *not* done.

`waived` means "accepted risk, for now". It requires:

- `waiver_reason` — what risk is accepted and why now,
- `waiver_expires` — a date, in the future.

CI fails on an expired waiver, so accepted risk cannot become permanent by
neglect. Waivers expire loudly, on purpose.

`not-applicable` requires a decision recorded in `notes`. "We forgot" is not a
decision.

## Workflow

### Adding a control

1. Add the item to the checklist under its section, with the ID pattern
   `**ABC-99 Title.**` and an acceptance criterion.
2. `python3 scripts/security-program.py --seed` — registers it as `planned`/`P0`.
3. Edit `docs/security/controls.toml`: set `phase`, `owner`, and a real note.
4. `python3 scripts/security-program.py --sync` — regenerates the phased plan.
5. `python3 scripts/security-program.py --check` must pass.

Step 2 deliberately parks new controls in `P0`. A new control is a new risk; the
default must be "this is urgent", not "this is someone's future problem".

### Working a control

1. Move it to `in-progress` and set `owner`.
2. Implement, then record `tests` (the command a reviewer runs) and `evidence`
   (the files to read).
3. Move it to `implemented`.
4. A second person (or a later review pass) confirms the acceptance criterion
   and moves it to `verified`.

### Scheduling

Phases are time boxes, gates are dependency bundles. A control may move phase,
but only by editing `controls.toml` and re-running `--sync`, so the change is
visible in a diff. Phase moves are reviewable decisions, never silent drift.

## CI

`scripts/security-program.py --check` runs in the `release-metadata` job of
`.github/workflows/ci.yml` and fails the build on:

- an id present in the checklist but absent from the register (or vice versa),
- an invalid phase, status, or gate,
- `verified` without evidence, or without a test/verification command,
- `implemented` without a test/verification command,
- evidence pointing at a path that does not exist,
- an expired or malformed waiver,
- a stale generated phased plan.

`--gate G2` is the release-facing form: a release script can refuse to publish
while the gate it claims to satisfy is open. `scripts/check-security-release-gate.sh`
wraps it for the release checklist (default `G0 G1 G2 G3 G4 G5`, overridable
with arguments or `SYNA_SECURITY_GATES`); see [release.md](release.md) §10.

## What this programme does not do

- It does not audit the code. It makes the tree *audit-ready*.
- It does not turn a waiver into a guarantee.
- It does not replace review of the actual diff; it only prevents the plan and
  the evidence from lying to each other.
- It says nothing about the quality of a test — a bad test still counts as
  evidence. Choosing tests that actually fail when the control is broken remains
  an engineering responsibility, and is called out in each acceptance criterion.
