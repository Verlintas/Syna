#!/usr/bin/env python3
"""Generate the Syna version and dependency inventory (BASE-01).

Source of truth (never copied by hand):

    android/gradle.properties          client version/code
    server/version.properties          relay version/code
    rust-toolchain.toml                Rust toolchain
    .github/workflows/ci.yml           CI toolchain/NDK/JDK pins
    Cargo.lock                          resolved crate versions
    android/gradle/wrapper/...         Gradle wrapper pin

Output: docs/security/dependency-inventory.md

Usage:
    python3 scripts/security-inventory.py           # write the inventory
    python3 scripts/security-inventory.py --check   # fail if it is stale
"""

from __future__ import annotations

import hashlib
import re
import sys
import tomllib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUTPUT = ROOT / "docs" / "security" / "dependency-inventory.md"
CI = ROOT / ".github" / "workflows" / "ci.yml"

# Crates whose resolved version is security-relevant. Prefix matches are used
# for crate families (openmls*, libcrux*, hpke-rs*).
CRATE_PREFIXES = (
    "openmls",
    "rustls",
    "aws-lc-rs",
    "ed25519-dalek",
    "x25519-dalek",
    "aes-gcm",
    "argon2",
    "hkdf",
    "sha2",
    "libcrux",
    "hpke-rs",
    "ml-kem",
    "ml-dsa",
    "zeroize",
    "chacha20poly1305",
    "sha3",
)


class Problem(Exception):
    pass


def read(path: Path) -> str:
    if not path.is_file():
        raise Problem(f"missing {path.relative_to(ROOT)}")
    return path.read_text(encoding="utf-8")


def properties(path: Path, keys: tuple[str, ...]) -> dict[str, str]:
    values: dict[str, str] = {}
    for line in read(path).splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        key = key.strip()
        if key in keys:
            values[key] = value.strip()
    missing = [key for key in keys if not values.get(key)]
    if missing:
        raise Problem(f"{path.relative_to(ROOT)} is missing {', '.join(missing)}")
    return values


def ci_pin(name: str) -> str:
    text = read(CI)
    match = re.search(rf"^\s*{re.escape(name)}:\s*\"([^\"]+)\"\s*$", text, re.MULTILINE)
    if not match:
        raise Problem(f".github/workflows/ci.yml has no {name} pin")
    return match.group(1)


def ci_jdk() -> str:
    text = read(CI)
    match = re.search(r"^\s*java-version:\s*\"([^\"]+)\"\s*$", text, re.MULTILINE)
    if not match:
        raise Problem(".github/workflows/ci.yml has no java-version pin")
    return match.group(1)


def rust_toolchain() -> str:
    text = read(ROOT / "rust-toolchain.toml")
    match = re.search(r'^\s*channel\s*=\s*"([^"]+)"\s*$', text, re.MULTILINE)
    if not match:
        raise Problem("rust-toolchain.toml has no channel pin")
    return match.group(1)


def gradle_wrapper() -> tuple[str, str]:
    text = read(ROOT / "android" / "gradle" / "wrapper" / "gradle-wrapper.properties")
    url = ""
    digest = ""
    for line in text.splitlines():
        if line.startswith("distributionUrl="):
            url = line.split("=", 1)[1].replace("\\:", ":").strip()
        elif line.startswith("distributionSha256Sum="):
            digest = line.split("=", 1)[1].strip()
    if not url or not re.fullmatch(r"[0-9a-f]{64}", digest):
        raise Problem("android Gradle wrapper is not pinned with a distribution SHA-256")
    return url, digest


def lock_packages() -> tuple[dict[str, list[str]], int, str]:
    path = ROOT / "Cargo.lock"
    raw = path.read_bytes()
    data = tomllib.loads(raw.decode("utf-8"))
    packages: dict[str, list[str]] = {}
    for package in data.get("package", []):
        name = str(package.get("name", ""))
        version = str(package.get("version", ""))
        if not name or not version:
            continue
        packages.setdefault(name, []).append(version)
    for versions in packages.values():
        versions.sort(key=version_key)
    return packages, len(data.get("package", [])), hashlib.sha256(raw).hexdigest()


def version_key(value: str) -> tuple:
    parts: list[object] = []
    for piece in re.split(r"[.+-]", value):
        parts.append((0, int(piece)) if piece.isdigit() else (1, piece))
    return tuple(parts)


def selected_crates(packages: dict[str, list[str]]) -> list[tuple[str, list[str]]]:
    rows = []
    for name in sorted(packages):
        if any(name == prefix or name.startswith(prefix + "-") or name.startswith(prefix + "_") for prefix in CRATE_PREFIXES):
            rows.append((name, packages[name]))
    return rows


def render() -> str:
    client = properties(
        ROOT / "android" / "gradle.properties",
        ("syna.versionName", "syna.versionCode"),
    )
    relay = properties(
        ROOT / "server" / "version.properties",
        ("syna.server.versionName", "syna.server.versionCode"),
    )
    rust_file = rust_toolchain()
    rust_ci = ci_pin("RUST_TOOLCHAIN")
    if rust_file != rust_ci:
        raise Problem(
            f"Rust toolchain drift: rust-toolchain.toml {rust_file!r} != ci.yml {rust_ci!r}"
        )
    ndk = ci_pin("NDK_VERSION")
    jdk = ci_jdk()
    gradle_url, gradle_sha = gradle_wrapper()
    packages, package_count, lock_sha = lock_packages()
    crates = selected_crates(packages)

    lines = [
        "# Version and dependency inventory",
        "",
        "Generated by `scripts/security-inventory.py` from the files in the tree.",
        "Do not edit by hand: run the script, and let CI fail when this page is stale",
        "(`python3 scripts/security-inventory.py --check`).",
        "",
        "This is an inventory, not an audit and not a security claim. Advisory",
        "status is tracked by SUP-01/SUP-11.",
        "",
        "## Release components",
        "",
        "| Component | Version | Build code | Source |",
        "| --- | --- | --- | --- |",
        f"| Android client | {client['syna.versionName']} | {client['syna.versionCode']} | "
        "`android/gradle.properties` |",
        f"| Rust relay (and desktop console) | {relay['syna.server.versionName']} | "
        f"{relay['syna.server.versionCode']} | `server/version.properties` |",
        "",
        "## Toolchain",
        "",
        "| Tool | Version | Source |",
        "| --- | --- | --- |",
        f"| Rust | {rust_file} | `rust-toolchain.toml` (CI pin agrees) |",
        f"| Android NDK | {ndk} | `.github/workflows/ci.yml` |",
        f"| JDK | {jdk} | `.github/workflows/ci.yml` |",
        f"| Gradle wrapper | `{gradle_url}` | `android/gradle/wrapper/gradle-wrapper.properties` |",
        f"| Gradle wrapper SHA-256 | `{gradle_sha}` | same |",
        "",
        "## Rust workspace",
        "",
        f"- `Cargo.lock` SHA-256: `{lock_sha}`",
        f"- Resolved packages: {package_count}",
        "",
        "## Resolved cryptographic crates",
        "",
        "Versions are read from `Cargo.lock`; a crate that resolves to more than one",
        "version lists every resolved version. Compare this table across releases when",
        "`Cargo.lock` changes.",
        "",
        "| Crate | Resolved version(s) |",
        "| --- | --- |",
    ]
    for name, versions in crates:
        lines.append(f"| `{name}` | {', '.join(f'`{version}`' for version in versions)} |")

    lines += [
        "",
        "## Watchlist notes",
        "",
        "- `rustls-pemfile` is unmaintained (RUSTSEC-2025-0134); SUP-11 replaces it",
        "  with `rustls-pki-types` `PemObject`.",
        "- `openmls 0.9.2` is the patched release for GHSA-94v4-rg25-x625 and",
        "  GHSA-p276-g3f3-wwgh; do not float it.",
        "- `ml-kem` and `ml-dsa` are resolved through the OpenMLS stack and are pinned",
        "  as direct dependencies for the capability-gated PQXDH (PQ-02/PQ-03) and",
        "  composite identity (PQ-04). A resolved crate is not a default and not a",
        "  post-quantum claim: PQ stays opt-in and unaudited (see `docs/protocol.md` and",
        "  `docs/security/capabilities.md`).",
        "",
        "## Release build info",
        "",
        "`scripts/generate-build-info.sh` records the same component versions, the",
        "resolved cryptographic crate versions, and the `Cargo.lock` SHA-256 in each",
        "release's `build-info.json`. CI runs this inventory check so a lockfile change",
        "cannot silently leave this page behind.",
        "",
    ]
    return "\n".join(lines)


def main() -> int:
    check = "--check" in sys.argv[1:]
    try:
        page = render()
    except (Problem, tomllib.TOMLDecodeError, UnicodeDecodeError) as problem:
        print(f"error: {problem}", file=sys.stderr)
        return 1
    if check:
        if not OUTPUT.is_file():
            print(
                f"error: {OUTPUT.relative_to(ROOT)} is missing; run scripts/security-inventory.py",
                file=sys.stderr,
            )
            return 1
        if OUTPUT.read_text(encoding="utf-8") != page:
            print(
                f"error: {OUTPUT.relative_to(ROOT)} is stale; run scripts/security-inventory.py",
                file=sys.stderr,
            )
            return 1
        print("dependency inventory check OK: Cargo.lock, versions, and toolchain pins are current")
        return 0
    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    OUTPUT.write_text(page, encoding="utf-8")
    print(f"wrote {OUTPUT.relative_to(ROOT)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
