#!/usr/bin/env python3
"""Emit a deterministic CycloneDX SBOM for the Rust workspace.

Reads Cargo.lock plus `cargo metadata` for license facts and writes a
CycloneDX 1.5 JSON document covering every locked crate. No extra tooling
(cargo-cyclonedx, syft, ...) is required.

Determinism: this is the property CI relies on to regenerate the SBOM and diff
it against the released copy.

  * components are sorted by purl;
  * no wall-clock timestamp is embedded; the document timestamp is derived from
    SOURCE_DATE_EPOCH (or the git commit time of HEAD, which is stable for a
    tag);
  * the serial number is a UUIDv5-shaped value derived from the SBOM content,
    so identical inputs produce an identical file;
  * `cargo metadata` is run with `--locked --offline` so resolution cannot drift.

Usage:
    scripts/generate-sbom.py --output build/sbom/syna-rust.cdx.json
    scripts/generate-sbom.py --check build/sbom/syna-rust.cdx.json

Exit status: 0 ok, 1 mismatch/error.
"""

from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import os
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LOCK = ROOT / "Cargo.lock"
FORMAT = "CycloneDX"
SPEC_VERSION = "1.5"
TOOL = ("syna-sbom", "0.1.0")


class Problem(Exception):
    pass


def run(*args: str) -> str:
    try:
        result = subprocess.run(
            args,
            cwd=ROOT,
            check=False,
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )
    except OSError as error:
        raise Problem(f"cannot run {args[0]}: {error}") from error
    if result.returncode != 0:
        raise Problem(f"{' '.join(args)} failed: {result.stderr.strip()}")
    return result.stdout


def locked_packages() -> list[dict]:
    if not LOCK.is_file():
        raise Problem("Cargo.lock is missing")
    import tomllib

    data = tomllib.loads(LOCK.read_text(encoding="utf-8"))
    packages = data.get("package", [])
    if not packages:
        raise Problem("Cargo.lock has no [[package]] entries")
    return packages


def metadata() -> dict:
    """Return `cargo metadata`, preferring an offline (cache-only) run.

    The offline run is the reproducible path CI uses; the online fallback keeps
    a fresh release runner working without a pre-warmed registry. Both are
    `--locked`, so resolution cannot drift from Cargo.lock.
    """
    try:
        return json.loads(
            run("cargo", "metadata", "--format-version", "1", "--locked", "--offline")
        )
    except Problem:
        print(
            "sbom note: offline metadata failed (cold registry cache); "
            "retrying with network",
            file=sys.stderr,
        )
        return json.loads(run("cargo", "metadata", "--format-version", "1", "--locked"))


def metadata_licenses(metadata: dict) -> dict[tuple[str, str], str]:
    licenses: dict[tuple[str, str], str] = {}
    for package in metadata.get("packages", []):
        key = (package.get("name", ""), package.get("version", ""))
        value = package.get("license") or ""
        if value:
            licenses[key] = value
    return licenses


def workspace_members(metadata: dict) -> set[tuple[str, str]]:
    members = set()
    for package in metadata.get("packages", []):
        if package.get("source") is None:
            members.add((package.get("name", ""), package.get("version", "")))
    return members


def bom_timestamp() -> str:
    epoch = os.environ.get("SOURCE_DATE_EPOCH", "").strip()
    if epoch.isdigit():
        seconds = int(epoch)
    else:
        raw = run("git", "log", "-1", "--format=%ct", "HEAD").strip()
        seconds = int(raw) if raw.isdigit() else 0
    if seconds <= 0:
        raise Problem(
            "cannot derive a content timestamp; set SOURCE_DATE_EPOCH or run in a git checkout"
        )
    return (
        dt.datetime.fromtimestamp(seconds, tz=dt.timezone.utc)
        .strftime("%Y-%m-%dT%H:%M:%SZ")
    )


def purl(name: str, version: str, is_member: bool) -> str:
    if is_member:
        # Workspace crates are not published; name the repository instead of a
        # registry so consumers do not try to resolve them from crates.io.
        return f"pkg:cargo/{name}@{version}?repository_url=https://github.com/syna-software/syna"
    return f"pkg:cargo/{name}@{version}"


def serial_number(payload: dict) -> str:
    digest = hashlib.sha256(
        json.dumps(payload, sort_keys=True, separators=(",", ":")).encode()
    ).hexdigest()
    return f"urn:uuid:{digest[:8]}-{digest[8:12]}-5{digest[13:16]}-{digest[16:20]}-{digest[20:32]}"


def build() -> dict:
    packages = locked_packages()
    facts = metadata()
    licenses = metadata_licenses(facts)
    members = workspace_members(facts)
    components = []
    for package in packages:
        name = package.get("name", "")
        version = package.get("version", "")
        is_member = (name, version) in members
        component = {
            "type": "library",
            "bom-ref": purl(name, version, is_member),
            "name": name,
            "version": version,
            "purl": purl(name, version, is_member),
            "scope": "required",
        }
        license_id = licenses.get((name, version), "")
        if license_id:
            component["licenses"] = [{"license": {"id": license_id}}]
        if is_member:
            component["properties"] = [
                {"name": "syna:workspace-member", "value": "true"}
            ]
        components.append(component)

    components.sort(key=lambda item: item["purl"])
    body = {
        "bomFormat": FORMAT,
        "specVersion": SPEC_VERSION,
        "version": 1,
        "metadata": {
            "timestamp": bom_timestamp(),
            "tools": [{"vendor": TOOL[0], "name": "syna-sbom", "version": TOOL[1]}],
            "component": {
                "type": "application",
                "bom-ref": "pkg:cargo/syna-workspace",
                "name": "syna-workspace",
                "version": "0.0.0",
            },
        },
        "components": components,
    }
    body["serialNumber"] = serial_number(
        {"components": components, "metadata": body["metadata"]}
    )
    return body


def render(payload: dict) -> str:
    return json.dumps(payload, indent=2, sort_keys=True) + "\n"


def verify(sbom_path: Path, lock_path: str) -> int:
    """Check that every crate in an SBOM is still in the given Cargo.lock.

    Release notes and audit packets link a released SBOM next to a tag. This
    catches an SBOM that was generated from an uncommitted lockfile or edited
    by hand: a missing or extra crate is a hard failure.
    """
    if not sbom_path.is_file():
        print(f"sbom error: {sbom_path} is missing", file=sys.stderr)
        return 1
    try:
        document = json.loads(sbom_path.read_text(encoding="utf-8"))
    except json.JSONDecodeError as error:
        print(f"sbom error: {sbom_path} is not JSON: {error}", file=sys.stderr)
        return 1
    if document.get("bomFormat") != FORMAT or document.get("specVersion") != SPEC_VERSION:
        print(
            f"sbom error: {sbom_path} is not CycloneDX {SPEC_VERSION}",
            file=sys.stderr,
        )
        return 1

    import tomllib

    if lock_path == "-":
        lock_text = sys.stdin.read()
    else:
        candidate = Path(lock_path)
        if not candidate.is_file():
            print(f"sbom error: lockfile {lock_path} is missing", file=sys.stderr)
            return 1
        lock_text = candidate.read_text(encoding="utf-8")
    lock = {
        (package.get("name", ""), package.get("version", ""))
        for package in tomllib.loads(lock_text).get("package", [])
    }
    if not lock:
        print("sbom error: the given Cargo.lock has no packages", file=sys.stderr)
        return 1

    recorded = set()
    for component in document.get("components", []):
        recorded.add((component.get("name", ""), component.get("version", "")))
    missing_from_sbom = sorted(lock - recorded)
    missing_from_lock = sorted(recorded - lock)
    if missing_from_sbom or missing_from_lock:
        for name, version in missing_from_sbom:
            print(f"sbom error: {name} {version} is in Cargo.lock but not the SBOM", file=sys.stderr)
        for name, version in missing_from_lock:
            print(f"sbom error: {name} {version} is in the SBOM but not Cargo.lock", file=sys.stderr)
        return 1
    print(f"sbom verify OK: {len(recorded)} components match Cargo.lock")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, help="write the SBOM here")
    parser.add_argument(
        "--check",
        type=Path,
        metavar="EXISTING",
        help="regenerate and compare against an existing SBOM; exit 1 on drift",
    )
    parser.add_argument(
        "--verify",
        type=Path,
        metavar="SBOM",
        help="validate an SBOM against a lockfile (use with --lock)",
    )
    parser.add_argument(
        "--lock",
        metavar="PATH",
        help="Cargo.lock to verify against; '-' reads stdin (for `git show TAG:Cargo.lock`)",
    )
    args = parser.parse_args()
    modes = [bool(args.output), bool(args.check), bool(args.verify)]
    if sum(modes) != 1:
        parser.error("pass exactly one of --output, --check, or --verify")
    if args.verify and not args.lock:
        parser.error("--verify requires --lock")
    if args.lock and not args.verify:
        parser.error("--lock is only valid with --verify")

    if args.verify:
        return verify(args.verify, args.lock)

    try:
        text = render(build())
    except Problem as error:
        print(f"sbom error: {error}", file=sys.stderr)
        return 1

    if args.check:
        if not args.check.is_file():
            print(f"sbom error: {args.check} is missing", file=sys.stderr)
            return 1
        existing = args.check.read_text(encoding="utf-8")
        if existing != text:
            print(
                f"sbom error: {args.check} is stale; regenerate with "
                "scripts/generate-sbom.py --output",
                file=sys.stderr,
            )
            return 1
        print(f"sbom OK: {args.check} matches the lockfile")
        return 0

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(text, encoding="utf-8")
    print(f"wrote {args.output}")
    return 0


if __name__ == "__main__":
    sys.exit(main())