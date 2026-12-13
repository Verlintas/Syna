#!/usr/bin/env python3
"""Syna security programme: one closed loop from plan to evidence to gate.

Three artefacts, one source of truth each:

    docs/security-upgrade-checklist.md   what and why   (human prose, ids)
    docs/security/controls.toml          state          (phase, status, evidence)
    docs/security-program.md             how            (gates, gates' exit rules)
    scripts/security-program.py          the loop       (this file)

What is derived, never hand-maintained:

* The checklist's "Phased plan" section is generated from controls.toml.
* Gate and workstream come from the checklist section a control lives in.
* Titles come from the checklist.

What the loop enforces (`--check`, used by CI):

* The id set in the checklist and in controls.toml is identical.
* Every control has a phase, a gate, and a valid status.
* `verified` requires evidence that exists in the repository plus a test or
  verification command. "Implemented" is not acceptance.
* `implemented` requires a test or verification command.
* `waived` requires a reason and an unexpired date, so accepted risk can never
  silently become permanent.
* The generated phased plan is current (`--sync` after editing controls.toml).

Usage:
    python3 scripts/security-program.py            # progress report
    python3 scripts/security-program.py --check    # CI: drift/evidence/waiver errors
    python3 scripts/security-program.py --sync     # regenerate phased plan
    python3 scripts/security-program.py --gate G2  # CI: fail unless gate is ready
    python3 scripts/security-program.py --json     # machine-readable state
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import re
import sys
import tomllib
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
CHECKLIST = ROOT / "docs" / "security-upgrade-checklist.md"
REGISTER = ROOT / "docs" / "security" / "controls.toml"

BEGIN = "<!-- BEGIN GENERATED PHASED PLAN (scripts/security-program.py --sync) -->"
END = "<!-- END GENERATED PHASED PLAN -->"

# Checklist section letter -> workstream. The gate is derived from the
# workstream, so a control cannot be filed under a gate it does not belong to.
SECTIONS: dict[str, tuple[str, str]] = {
    "0": ("baseline", "G0"),
    "A": ("post-quantum", "G6"),
    "B": ("protocol", "G6"),
    "C": ("metadata", "G5"),
    "D": ("android", "G4"),
    "E": ("server-transport", "G3"),
    "F": ("backup-keys", "G2"),
    "G": ("supply-chain", "G1"),
    "H": ("assurance", "G7"),
    "I": ("operations", "G7"),
    "J": ("documentation", "G0"),
}

PHASE_GATES: dict[str, list[str]] = {
    "P0": ["G1", "G2", "G3", "G4", "G0"],
    "P1": ["G2", "G3", "G5", "G6", "G7"],
    "P2": ["G6", "G5", "G4"],
    "P3": ["G6", "G5"],
}

GATES: dict[str, str] = {
    "G0": "Baseline, claims, and documentation truth",
    "G1": "Supply chain and release integrity",
    "G2": "Data protection at rest: backup, keys, restore",
    "G3": "Transport and server identity",
    "G4": "Android endpoint hardening",
    "G5": "Metadata and traffic-analysis privacy",
    "G6": "Protocol and key lifecycle",
    "G7": "Assurance, testing, and operations",
}

PHASES: dict[str, str] = {
    "P0": "Phase 0 — next 30 days, no protocol break",
    "P1": "Phase 1 — 1–3 months, contained design work",
    "P2": "Phase 2 — 3–6 months, protocol/privacy migration",
    "P3": "Phase 3 — 6–12 months, research and default flips",
}

STATUSES = {"planned", "in-progress", "implemented", "verified", "waived", "not-applicable"}
DONE = {"verified", "waived", "not-applicable"}

ID_RE = re.compile(r"\*\*([A-Z]{2,4}-\d{2}) ([^*]+?)\.\*\*")
SECTION_RE = re.compile(r"^## ([0-9A-Z])\. ")
FIELD_ORDER = (
    "id",
    "phase",
    "status",
    "owner",
    "evidence",
    "tests",
    "notes",
    "waiver_reason",
    "waiver_expires",
)


class Problem(Exception):
    pass


# --------------------------------------------------------------------------
# Checklist
# --------------------------------------------------------------------------


def strip_generated(text: str) -> str:
    start = text.find(BEGIN)
    if start == -1:
        return text
    end = text.find(END, start)
    if end == -1:
        raise Problem(f"{BEGIN} without {END}")
    return text[:start] + text[end + len(END) :]


def parse_checklist() -> dict[str, dict[str, str]]:
    """Returns {id: {title, section, gate, workstream}}."""
    if not CHECKLIST.is_file():
        raise Problem(f"missing {CHECKLIST.relative_to(ROOT)}")
    text = CHECKLIST.read_text(encoding="utf-8")
    lines = strip_generated(text).splitlines()

    controls: dict[str, dict[str, str]] = {}
    section = None
    for line in lines:
        heading = SECTION_RE.match(line)
        if heading:
            section = heading.group(1)
            if section not in SECTIONS:
                raise Problem(f"unknown checklist section heading {line!r}")
            continue
        match = ID_RE.search(line)
        if not match:
            continue
        if section is None:
            raise Problem(f"control {match.group(1)} before the first numbered section")
        control_id, title = match.group(1), " ".join(match.group(2).split())
        if control_id in controls:
            raise Problem(f"duplicate checklist id {control_id}")
        workstream, gate = SECTIONS[section]
        controls[control_id] = {
            "title": title.rstrip("."),
            "section": section,
            "gate": gate,
            "workstream": workstream,
        }
    if not controls:
        raise Problem("no control ids found in the checklist")
    return controls


# --------------------------------------------------------------------------
# Register
# --------------------------------------------------------------------------


def load_register() -> list[dict[str, Any]]:
    if not REGISTER.is_file():
        return []
    with REGISTER.open("rb") as handle:
        data = tomllib.load(handle)
    entries = data.get("controls", [])
    if not isinstance(entries, list):
        raise Problem("controls.toml: controls must be an array of tables")
    return entries


def render_register(entries: list[dict[str, Any]]) -> str:
    header = """# Syna security control register.
#
# This file is the only place a control's phase, status, and evidence live.
# The human rationale is docs/security-upgrade-checklist.md; the phased plan in
# that document is generated from this file.
#
# After editing:  python3 scripts/security-program.py --sync
# CI gate:        python3 scripts/security-program.py --check
#
# A new checklist id must be added here (with a phase) before CI passes.
#
# status: planned | in-progress | implemented | verified | waived | not-applicable
#   planned         not started
#   in-progress     being worked on
#   implemented     code or docs exist, test/verification command recorded
#   verified        evidence path exists and a test proves it; acceptance met
#   waived          accepted risk; requires waiver_reason and waiver_expires
#   not-applicable  decided out of scope; put the decision in notes
#
# evidence: repo-relative paths or URLs that a reviewer can open.
# tests:    commands or test names that actually prove the control.
"""
    out = [header]
    for entry in entries:
        out.append("\n[[controls]]")
        for key in FIELD_ORDER:
            value = entry.get(key)
            if key in {"evidence", "tests"}:
                items = value or []
                rendered = ", ".join(json.dumps(str(item), ensure_ascii=False) for item in items)
                out.append(f"{key} = [{rendered}]")
            else:
                out.append(f"{key} = {json.dumps(str(value or ''), ensure_ascii=False)}")
    return "\n".join(out) + "\n"


def seed() -> int:
    """Adds checklist ids that are absent from the register, keeping state."""
    checklist = parse_checklist()
    existing = {str(entry.get("id", "")): entry for entry in load_register()}
    merged: list[dict[str, Any]] = []
    added: list[str] = []
    for control_id in sorted(checklist):
        spec = checklist[control_id]
        if control_id in existing:
            entry = dict(existing[control_id])
            entry.setdefault("owner", "")
            entry.setdefault("evidence", [])
            entry.setdefault("tests", [])
            entry.setdefault("notes", "")
            entry.setdefault("waiver_reason", "")
            entry.setdefault("waiver_expires", "")
            entry.setdefault("status", "planned")
            # A new control starts where its gate starts; the operator moves it.
            entry.setdefault("phase", "P0")
            merged.append(entry)
            continue
        merged.append(
            {
                "id": control_id,
                "phase": "P0",
                "status": "planned",
                "owner": "",
                "evidence": [],
                "tests": [],
                "notes": f"{spec['title']} — assign a phase and owner.",
                "waiver_reason": "",
                "waiver_expires": "",
            }
        )
        added.append(control_id)
    dropped = sorted(set(existing) - set(checklist))
    REGISTER.parent.mkdir(parents=True, exist_ok=True)
    REGISTER.write_text(render_register(merged), encoding="utf-8")
    print(f"register: {len(merged)} controls ({len(added)} added)")
    for control_id in added:
        print(f"  added {control_id}: {checklist[control_id]['title']}")
    for control_id in dropped:
        print(f"  dropped {control_id}: no longer in the checklist")
    return 0


# --------------------------------------------------------------------------
# Validation
# --------------------------------------------------------------------------


def parse_date(value: str) -> dt.date | None:
    try:
        return dt.date.fromisoformat(value)
    except (TypeError, ValueError):
        return None


def local_evidence(value: str) -> Path | None:
    if value.startswith(("http://", "https://")):
        return None
    candidate = (ROOT / value).resolve()
    if not str(candidate).startswith(str(ROOT) + "/") and candidate != ROOT:
        return None
    return candidate


def validate() -> tuple[list[str], list[str], dict[str, dict[str, str]], list[dict[str, Any]]]:
    errors: list[str] = []
    warnings: list[str] = []
    checklist = parse_checklist()
    entries = load_register()
    if not entries:
        raise Problem("controls.toml is empty or missing; run --seed")

    by_id: dict[str, dict[str, Any]] = {}
    for entry in entries:
        control_id = str(entry.get("id", "")).strip()
        if not control_id:
            errors.append("controls.toml: entry without an id")
            continue
        if control_id in by_id:
            errors.append(f"{control_id}: duplicate register entry")
            continue
        by_id[control_id] = entry

    for control_id in sorted(set(checklist) - set(by_id)):
        errors.append(f"{control_id}: in the checklist, missing from controls.toml")
    for control_id in sorted(set(by_id) - set(checklist)):
        errors.append(f"{control_id}: in controls.toml, missing from the checklist")

    today = dt.date.today()
    for control_id, entry in sorted(by_id.items()):
        spec = checklist.get(control_id)
        if spec is None:
            continue
        phase = str(entry.get("phase", ""))
        status = str(entry.get("status", ""))
        if phase not in PHASES:
            errors.append(f"{control_id}: invalid phase {phase!r}")
        if status not in STATUSES:
            errors.append(f"{control_id}: invalid status {status!r}")
        if status not in {"planned", "not-applicable"} and not str(entry.get("owner", "")).strip():
            warnings.append(f"{control_id}: {status} with no owner")

        evidence = entry.get("evidence", [])
        tests = entry.get("tests", [])
        if not isinstance(evidence, list) or not isinstance(tests, list):
            errors.append(f"{control_id}: evidence and tests must be arrays of strings")
            continue

        if status == "verified":
            if not evidence:
                errors.append(f"{control_id}: verified without evidence")
            if not tests:
                errors.append(f"{control_id}: verified without a test or verification command")
        elif status == "implemented":
            if not tests:
                errors.append(f"{control_id}: implemented without a test or verification command")
            if not evidence:
                warnings.append(f"{control_id}: implemented with no evidence path")
        elif status == "not-applicable":
            if not str(entry.get("notes", "")).strip():
                errors.append(f"{control_id}: not-applicable without a decision in notes")

        # An implemented/in-progress control must say what is still missing, or
        # the readiness page can only print "Implemented, not verified." Planned
        # items are exempt so a fresh --seed is still valid.
        if status in {"implemented", "in-progress"} and control_id not in EXTERNAL_BLOCKERS:
            notes = str(entry.get("notes", "")).lower()
            if "remaining" not in notes:
                errors.append(
                    f"{control_id}: {status} without a 'Remaining' sentence; "
                    "the release-readiness page needs one"
                )

        for item in evidence:
            text = str(item)
            path = local_evidence(text)
            if path is None:
                if not text.startswith(("http://", "https://")):
                    errors.append(f"{control_id}: evidence must be repo-relative or a URL: {text!r}")
            elif not path.exists():
                errors.append(f"{control_id}: evidence path does not exist: {text}")

        if status == "waived":
            reason = str(entry.get("waiver_reason", "")).strip()
            expires = parse_date(str(entry.get("waiver_expires", "")))
            if not reason:
                errors.append(f"{control_id}: waived without waiver_reason")
            if expires is None:
                errors.append(f"{control_id}: waived without a valid waiver_expires date")
            elif expires <= today:
                errors.append(f"{control_id}: waiver expired on {expires.isoformat()}")
            elif expires - today <= dt.timedelta(days=14):
                warnings.append(f"{control_id}: waiver expires {expires.isoformat()}")
        elif str(entry.get("waiver_expires", "")).strip():
            warnings.append(f"{control_id}: waiver_expires set on a non-waived control")

    return errors, warnings, checklist, entries


# --------------------------------------------------------------------------
# Generated phased plan
# --------------------------------------------------------------------------


def gate_of(entry: dict[str, Any], checklist: dict[str, dict[str, str]]) -> str:
    return checklist.get(str(entry.get("id", "")), {}).get("gate", "")


def render_plan(checklist: dict[str, dict[str, str]], entries: list[dict[str, Any]]) -> str:
    status_of = {str(entry["id"]): entry for entry in entries}
    lines = [BEGIN, ""]
    lines.append(
        "Generated from `docs/security/controls.toml`. Do not edit by hand; run\n"
        "`python3 scripts/security-program.py --sync`. Every checklist control\n"
        "appears in exactly one phase below."
    )
    lines.append("")
    for phase, title in PHASES.items():
        lines.append(f"### {title}")
        lines.append("")
        rows = [
            entry
            for control_id, entry in status_of.items()
            if control_id in checklist
            and str(entry.get("phase")) == phase
            and entry.get("status") not in {"not-applicable"}
        ]
        rows.sort(key=lambda entry: (gate_of(entry, checklist), str(entry["id"])))
        if not rows:
            lines.append("_Nothing scheduled._")
            lines.append("")
            continue
        lines.append("| Gate | Controls |")
        lines.append("| --- | --- |")
        for gate in sorted({gate_of(entry, checklist) for entry in rows}):
            ids = [
                f"`{entry['id']}`"
                for entry in rows
                if gate_of(entry, checklist) == gate
            ]
            lines.append(f"| {gate} — {GATES[gate]} | {', '.join(ids)} |")
        lines.append("")
        count = len(rows)
        done = sum(1 for entry in rows if entry.get("status") in DONE)
        lines.append(f"{done}/{count} done in this phase.")
        lines.append("")
    lines.append(END)
    return "\n".join(lines)


def sync() -> int:
    errors, _warnings, checklist, entries = validate()
    if errors:
        for error in errors:
            print(f"error: {error}", file=sys.stderr)
        print("refusing to sync while the register is invalid", file=sys.stderr)
        return 1
    text = CHECKLIST.read_text(encoding="utf-8")
    start = text.find(BEGIN)
    end = text.find(END, start)
    if start == -1 or end == -1:
        raise Problem(f"checklist needs {BEGIN} and {END} markers")
    block = render_plan(checklist, entries)
    updated = text[:start] + block + text[end + len(END) :]
    if updated != text:
        CHECKLIST.write_text(updated, encoding="utf-8")
        print("updated phased plan in docs/security-upgrade-checklist.md")
    else:
        print("phased plan already current")
    return 0


def check_plan() -> list[str]:
    errors, _warnings, checklist, entries = validate()
    if errors:
        return errors
    text = CHECKLIST.read_text(encoding="utf-8")
    start = text.find(BEGIN)
    end = text.find(END, start)
    if start == -1 or end == -1:
        return [f"checklist needs {BEGIN} and {END} markers"]
    current = text[start : end + len(END)]
    if current != render_plan(checklist, entries):
        return ["phased plan is stale: run python3 scripts/security-program.py --sync"]
    return []


# --------------------------------------------------------------------------
# Report
# --------------------------------------------------------------------------


def gate_state(
    entries: list[dict[str, Any]],
    checklist: dict[str, dict[str, str]],
    gate: str,
) -> tuple[list[str], list[str]]:
    done: list[str] = []
    blockers: list[str] = []
    for entry in sorted(entries, key=lambda item: str(item["id"])):
        if gate_of(entry, checklist) != gate:
            continue
        label = f"{entry['id']} [{entry.get('status')}] {entry.get('title') or ''}".strip()
        if entry.get("status") in DONE:
            done.append(label)
        else:
            blockers.append(label)
    return done, blockers


def report(entries: list[dict[str, Any]], checklist, errors: list[str], warnings: list[str]) -> int:
    total = len(entries)
    print("Syna security programme")
    print("=" * 78)
    print(f"{total} controls; {len(errors)} error(s), {len(warnings)} warning(s)")
    print()
    print("Gates (a gate closes only when every control in it is done)")
    for gate, label in GATES.items():
        done, blockers = gate_state(entries, checklist, gate)
        status = "READY  " if not blockers else "open   "
        print(f"  {gate} {status} {len(done):2}/{len(done) + len(blockers):<3} {label}")
    print()
    print("Phases")
    for phase, title in PHASES.items():
        rows = [entry for entry in entries if entry.get("phase") == phase]
        done = sum(1 for entry in rows if entry.get("status") in DONE)
        print(f"  {phase} {done:3}/{len(rows):<3} {title.split('—')[0].strip()}")
    print()

    open_p0 = [
        entry
        for entry in entries
        if entry.get("phase") == "P0" and entry.get("status") not in DONE
    ]
    if open_p0:
        print(f"P0 blockers ({len(open_p0)})")
        for entry in sorted(open_p0, key=lambda item: (gate_of(item, checklist), str(item["id"]))):
            print(
                f"  {gate_of(entry, checklist) or '??'} {entry['id']:8}"
                f" {entry.get('status', ''):12}"
                f" {checklist[str(entry['id'])]['title']}"
            )
        print()

    for warning in warnings:
        print(f"warning: {warning}")
    for error in errors:
        print(f"error: {error}")
    if errors:
        print(f"\n{len(errors)} error(s)", file=sys.stderr)
        return 1
    return 0


STATUS_DOC = ROOT / "docs" / "security" / "programme-status.md"


def render_status(checklist: dict[str, dict[str, str]], entries: list[dict[str, Any]]) -> str:
    """Renders the committed status page from the register."""
    today = dt.date.today().isoformat()
    total = len(entries)

    def count(status: str) -> int:
        return sum(1 for entry in entries if entry.get("status") == status)

    lines = [
        "# Security programme status",
        "",
        f"Generated from `docs/security/controls.toml` on {today}. Do not edit by",
        "hand; run `python3 scripts/security-program.py --write-status`.",
        "",
        f"**{total} controls** — {count('verified')} verified, "
        f"{count('waived')} waived, {count('not-applicable')} not applicable, "
        f"{count('implemented')} implemented, {count('in-progress')} in progress, "
        f"{count('planned')} planned.",
        "",
        "## Gates",
        "",
        "| Gate | Status | Done | Blockers |",
        "| --- | --- | --- | --- |",
    ]
    for gate, label in GATES.items():
        done, blockers = gate_state(entries, checklist, gate)
        status = "READY" if not blockers else "open"
        lines.append(
            f"| {gate} — {label} | {status} | {len(done)}/{len(done) + len(blockers)} | "
            f"{len(blockers)} |"
        )
    lines.append("")

    lines += ["## Open P0", ""]
    open_p0 = [
        entry
        for entry in entries
        if entry.get("phase") == "P0" and entry.get("status") not in DONE
    ]
    if open_p0:
        lines += ["| ID | Status | Title |", "| --- | --- | --- |"]
        for entry in sorted(open_p0, key=lambda item: str(item["id"])):
            lines.append(
                f"| {entry['id']} | {entry.get('status')} | "
                f"{checklist[str(entry['id'])]['title']} |"
            )
    else:
        lines.append("_None. Every Phase 0 control is verified, waived, or not applicable._")
    lines.append("")

    lines += ["## By phase", ""]
    for phase, title in PHASES.items():
        rows = [entry for entry in entries if entry.get("phase") == phase]
        done = sum(1 for entry in rows if entry.get("status") in DONE)
        lines.append(f"- **{phase}** — {title}: {done}/{len(rows)}")
    lines.append("")

    lines += [
        "## How to reproduce",
        "",
        "```sh",
        "python3 scripts/security-program.py --check        # register/evidence/waiver drift",
        "python3 scripts/security-program.py --gate G2     # release gate",
        "python3 scripts/security-program.py --write-status # regenerate this page",
        "```",
        "",
        "A gate is ready only when every control in it is verified, waived, or not",
        "applicable. An external audit is still required before any external security",
        "claim; this page records internal state, not assurance.",
    ]
    return "\n".join(lines) + "\n"


READINESS_DOC = ROOT / "docs" / "security" / "release-readiness.md"

# Blockers that cannot be closed inside this repository, with the reason an
# operator or maintainer has to act. Keep this list short and specific.
EXTERNAL_BLOCKERS: dict[str, str] = {
    "SUP-05": "Requires an HSM/offline token and split custody; the plan and checker exist, the hardware does not.",
    "SUP-06": "Requires an Apple Developer ID and a Windows code-signing certificate; unsigned status is documented.",
    "TST-08": "Requires real TEE and StrongBox devices, and real legacy-install migration.",
    "TST-11": "Requires real StrongBox/TEE hardware and forced key invalidation on a device.",
    "TST-03": "Requires running old v0.1.0/v0.1.1 binaries against the current tree; emulator-only today.",
    "PQ-07": "A true KEM ratchet (SPQR-style) is future protocol work; rekeying only bounds the window.",
    "PQ-06": "MLS PQ ciphersuites are still a draft with provisional code points; the 2026-12-14 spike is blocked on OpenMLS 0.10's MSRV 1.94.0 and on 0.9.2/0.10 coexistence (docs/security/mls-pq-pilot.md).",
    "MET-09": "Research: hiding the group roster needs blind-signature credentials or per-member fan-out.",
    "MET-10": "Research: IP unlinkability needs an OHTTP gateway or Tor; opt-in only.",
}


def render_readiness(checklist: dict[str, dict[str, str]], entries: list[dict[str, Any]]) -> str:
    """Renders the release-readiness page: what blocks a claim, and how to verify."""
    today = dt.date.today().isoformat()
    open_controls = [
        entry
        for entry in entries
        if entry.get("status") not in DONE
    ]
    lines = [
        "# Security release readiness",
        "",
        f"Generated from `docs/security/controls.toml` on {today}. Do not edit by",
        "hand; run `python3 scripts/security-program.py --write-readiness`.",
        "",
        "This page answers one question: **what blocks a security claim today, and",
        "what command proves the rest?** It is internal evidence, not an audit.",
        "",
        "## Gate readiness",
        "",
        "| Gate | Ready | Done | Open |",
        "| --- | --- | --- | --- |",
    ]
    for gate, label in GATES.items():
        done, blockers = gate_state(entries, checklist, gate)
        lines.append(
            f"| {gate} — {label} | {'yes' if not blockers else 'no'} | "
            f"{len(done)}/{len(done) + len(blockers)} | {len(blockers)} |"
        )
    lines.append("")

    lines += ["## Blockers", ""]
    if not open_controls:
        lines.append("_None._")
    else:
        lines += [
            "| ID | Phase | Status | Title | Why it is open |",
            "| --- | --- | --- | --- | --- |",
        ]
        for entry in sorted(open_controls, key=lambda item: (item.get("phase", ""), item["id"])):
            control_id = str(entry["id"])
            reason = EXTERNAL_BLOCKERS.get(control_id, "")
            if not reason:
                note = str(entry.get("notes", "")).strip()
                lower = note.lower()
                cut = lower.rfind("remaining")
                if cut != -1:
                    reason = note[cut:].strip()
                else:
                    reason = note.split(". ")[0].rstrip(".") + "." if note else ""
                if len(reason) > 260:
                    reason = reason[:257].rstrip() + "..."
                if not reason:
                    reason = "See controls.toml notes."
            lines.append(
                f"| {control_id} | {entry.get('phase')} | {entry.get('status')} | "
                f"{checklist[control_id]['title']} | {reason} |"
            )
    lines.append("")

    lines += [
        "## Verify the closed controls",
        "",
        "Every `verified` control names a command in `controls.toml`. The whole",
        "programme check is:",
        "",
        "```sh",
        "python3 scripts/security-program.py --check",
        "python3 scripts/security-program.py --check-status",
        "python3 scripts/security-program.py --check-readiness",
        "```",
        "",
        "Release gate (refuses a claim while a gate is open):",
        "",
        "```sh",
        "scripts/check-security-release-gate.sh G0 G2 G3 G4",
        "```",
        "",
        "Product checks:",
        "",
        "```sh",
        "PATH=\"$HOME/.cargo/bin:$PATH\" cargo test --locked --workspace",
        "cd android && ./gradlew --no-daemon :app:testDebugUnitTest :app:lintDebug :app:assembleDebug",
        "./scripts/restore-drill.sh",
        "./scripts/legacy-interop.sh",
        "./scripts/check-decoder-robustness.sh",
        "./scripts/check-systemd-hardening.sh",
        "./scripts/check-provenance.sh",
        "./scripts/check-release-key-custody.sh",
        "```",
        "",
        "## What still requires a human or hardware",
        "",
    ]
    external = [
        (control_id, reason)
        for control_id, reason in EXTERNAL_BLOCKERS.items()
        if control_id in {str(entry["id"]) for entry in open_controls}
    ]
    if external:
        for control_id, reason in external:
            lines.append(f"- **{control_id}**: {reason}")
    else:
        lines.append("- Nothing in the open set is externally blocked.")
    lines += [
        "",
        "## What this page does not claim",
        "",
        "- It is not an external audit and does not make a security guarantee.",
        "- A `verified` control means the named evidence exists and the named test",
        "  passes; it does not mean the design is optimal.",
        "- `implemented` controls are deliberately not counted as done.",
    ]
    return "\n".join(lines) + "\n"


def write_readiness() -> int:
    errors, _warnings, checklist, entries = validate()
    if errors:
        for error in errors:
            print(f"error: {error}", file=sys.stderr)
        return 1
    READINESS_DOC.parent.mkdir(parents=True, exist_ok=True)
    READINESS_DOC.write_text(render_readiness(checklist, entries), encoding="utf-8")
    print(f"wrote {READINESS_DOC.relative_to(ROOT)}")
    return 0


def check_readiness() -> list[str]:
    errors, _warnings, checklist, entries = validate()
    if errors:
        return errors
    if not READINESS_DOC.is_file():
        return [f"{READINESS_DOC.relative_to(ROOT)} is missing; run --write-readiness"]
    if READINESS_DOC.read_text(encoding="utf-8") != render_readiness(checklist, entries):
        return [f"{READINESS_DOC.relative_to(ROOT)} is stale; run --write-readiness"]
    return []


def write_status() -> int:
    errors, _warnings, checklist, entries = validate()
    if errors:
        for error in errors:
            print(f"error: {error}", file=sys.stderr)
        return 1
    STATUS_DOC.parent.mkdir(parents=True, exist_ok=True)
    STATUS_DOC.write_text(render_status(checklist, entries), encoding="utf-8")
    print(f"wrote {STATUS_DOC.relative_to(ROOT)}")
    return 0


def check_status() -> list[str]:
    errors, _warnings, checklist, entries = validate()
    if errors:
        return errors
    if not STATUS_DOC.is_file():
        return [f"{STATUS_DOC.relative_to(ROOT)} is missing; run --write-status"]
    if STATUS_DOC.read_text(encoding="utf-8") != render_status(checklist, entries):
        return [f"{STATUS_DOC.relative_to(ROOT)} is stale; run --write-status"]
    return []


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="CI: fail on drift, bad evidence, expired waiver")
    parser.add_argument("--sync", action="store_true", help="regenerate the phased plan in the checklist")
    parser.add_argument("--seed", action="store_true", help="add missing checklist ids to the register")
    parser.add_argument("--gate", metavar="G0..G7", help="CI: fail unless a gate is ready")
    parser.add_argument("--json", action="store_true", help="machine-readable state")
    parser.add_argument("--write-status", action="store_true", help="regenerate docs/security/programme-status.md")
    parser.add_argument("--check-status", action="store_true", help="CI: fail if the status page is stale")
    parser.add_argument("--write-readiness", action="store_true", help="regenerate docs/security/release-readiness.md")
    parser.add_argument("--check-readiness", action="store_true", help="CI: fail if the readiness page is stale")
    args = parser.parse_args()

    try:
        if args.seed:
            return seed()
        if args.sync:
            return sync()
        if args.write_status:
            return write_status()
        if args.write_readiness:
            return write_readiness()
        errors, warnings, checklist, entries = validate()
        if args.check:
            errors = errors + check_plan()
        if args.check_status:
            errors = errors + check_status()
        if args.check_readiness:
            errors = errors + check_readiness()
    except Problem as problem:
        print(f"error: {problem}", file=sys.stderr)
        return 1

    if args.gate:
        if args.gate not in GATES:
            print(f"error: unknown gate {args.gate}", file=sys.stderr)
            return 1
        done, blockers = gate_state(entries, checklist, args.gate)
        if not blockers:
            print(f"{args.gate} ready ({len(done)} controls done)")
            return 0
        print(f"{args.gate} not ready ({len(done)} done, {len(blockers)} open):", file=sys.stderr)
        for blocker in blockers:
            print(f"  {blocker}", file=sys.stderr)
        return 1

    if args.json:
        payload = {
            "errors": errors,
            "warnings": warnings,
            "gates": {
                gate: {
                    "label": GATES[gate],
                    "ready": not gate_state(entries, checklist, gate)[1],
                    "done": gate_state(entries, checklist, gate)[0],
                    "blockers": gate_state(entries, checklist, gate)[1],
                }
                for gate in GATES
            },
            "controls": entries,
        }
        print(json.dumps(payload, indent=2))
        return 1 if errors else 0

    return report(entries, checklist, errors, warnings)


if __name__ == "__main__":
    sys.exit(main())
