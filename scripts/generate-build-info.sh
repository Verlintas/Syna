#!/usr/bin/env bash
# Writes reproducible build metadata for a release artifact.
#
# Usage: scripts/generate-build-info.sh <output.json> <tag> [version] [platform]
#
# The output contains client/relay versions, toolchain versions, the resolved
# cryptographic crate versions, the Cargo.lock SHA-256, and every action pin
# found in .github/workflows. It never contains signing secrets. The same
# inventory is rendered for review at docs/security/dependency-inventory.md by
# scripts/security-inventory.py (BASE-01).
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=scripts/release-common.sh
. "$ROOT/scripts/release-common.sh"

OUT="${1:-}"
TAG="${2:-${GITHUB_REF_NAME:-}}"
VERSION="${3:-${TAG#v}}"
PLATFORM="${4:-${RUNNER_OS:-unknown}}"

[ -n "$OUT" ] || release_fail "usage: $0 <output.json> <tag> [version] [platform]"
[ -n "$TAG" ] || release_fail "a tag is required"
if command -v python3 >/dev/null 2>&1; then
    PYTHON=python3
elif command -v python >/dev/null 2>&1; then
    PYTHON=python
else
    release_fail "python3 or python is required to generate build-info.json"
fi

"$PYTHON" - "$ROOT" "$OUT" "$TAG" "$VERSION" "$PLATFORM" <<'PY'
import datetime
import hashlib
import json
import os
import re
import subprocess
import sys
from pathlib import Path

root = Path(sys.argv[1])
out = Path(sys.argv[2])
tag = sys.argv[3]
version = sys.argv[4]
platform = sys.argv[5]


def run(*args):
    try:
        result = subprocess.run(
            args,
            cwd=root,
            check=False,
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
        )
        return result.stdout.strip() if result.returncode == 0 else ""
    except OSError:
        return ""


def sha256(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def read_properties(path, wanted):
    found = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        if key.strip() in wanted:
            found[key.strip()] = value.strip()
    return found


# Both sides are recorded in every build so a client-only release still states
# which relay version it pairs with, and a relay release states the client it
# was tested against.
client_properties = read_properties(
    root / "android" / "gradle.properties",
    {"syna.versionName", "syna.versionCode"},
)
server_properties = read_properties(
    root / "server" / "version.properties",
    {"syna.server.versionName", "syna.server.versionCode"},
)

if tag.startswith("server-v"):
    properties_path = root / "server" / "version.properties"
    properties = server_properties
    version_key = "syna.server.versionName"
    code_key = "syna.server.versionCode"
else:
    properties_path = root / "android" / "gradle.properties"
    properties = client_properties
    version_key = "syna.versionName"
    code_key = "syna.versionCode"

version_name = properties.get(version_key, "")
version_code = properties.get(code_key, "")
if version_name != version:
    raise SystemExit(
        f"{properties_path.relative_to(root)} versionName {version_name!r} does not match {version!r}"
    )

tag_commit = run("git", "rev-parse", f"{tag}^{{commit}}")
head_commit = run("git", "rev-parse", "HEAD")
tag_present = bool(tag_commit)
if not tag_commit:
    tag_commit = head_commit
if not tag_commit:
    raise SystemExit("HEAD is not a commit")
if tag_present and tag_commit != head_commit:
    raise SystemExit(
        f"tag {tag!r} commit {tag_commit!r} does not match HEAD {head_commit!r}"
    )

lock = root / "Cargo.lock"
if not lock.is_file():
    raise SystemExit("Cargo.lock is missing")

wrapper = root / "android" / "gradle" / "wrapper" / "gradle-wrapper.properties"
wrapper_text = wrapper.read_text(encoding="utf-8") if wrapper.is_file() else ""
gradle_url = ""
gradle_sha256 = ""
for line in wrapper_text.splitlines():
    if line.startswith("distributionUrl="):
        gradle_url = line.split("=", 1)[1].replace("\\:", ":").strip()
    elif line.startswith("distributionSha256Sum="):
        gradle_sha256 = line.split("=", 1)[1].strip()

action_pins = {}
workflow_dir = root / ".github" / "workflows"
if workflow_dir.is_dir():
    for workflow in sorted(workflow_dir.glob("*.yml")):
        for line in workflow.read_text(encoding="utf-8").splitlines():
            match = re.search(r"uses:\s*([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)@([0-9a-f]{40})", line)
            if match:
                pin = f"{match.group(1)}@{match.group(2)}"
                action_pins.setdefault(pin, [])
                if workflow.name not in action_pins[pin]:
                    action_pins[pin].append(workflow.name)

ndk = os.environ.get("SYNA_NDK_PATH") or os.environ.get("ANDROID_NDK_HOME") or ""
ndk_revision = ""
if ndk:
    source_properties = Path(ndk) / "source.properties"
    if source_properties.is_file():
        for line in source_properties.read_text(encoding="utf-8", errors="replace").splitlines():
            if "=" in line and line.split("=", 1)[0].strip() == "Pkg.Revision":
                ndk_revision = line.split("=", 1)[1].strip()
                break

rust_channel = ""
toolchain_file = root / "rust-toolchain.toml"
if toolchain_file.is_file():
    for line in toolchain_file.read_text(encoding="utf-8").splitlines():
        match = re.match(r'\s*channel\s*=\s*"([^"]+)"', line)
        if match:
            rust_channel = match.group(1)
            break

java_version = run("java", "-version").splitlines()
java_version = java_version[0] if java_version else ""

# Resolved cryptographic crate versions, read from Cargo.lock so the release
# build info answers "which crypto code shipped" without a second source.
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
    "zeroize",
    "chacha20poly1305",
    "sha3",
)


def lock_crypto_crates(path):
    wanted = {}
    name = None
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line.startswith("name = "):
            name = line.split("=", 1)[1].strip().strip('"')
        elif line.startswith("version = ") and name:
            if any(
                name == prefix
                or name.startswith(prefix + "-")
                or name.startswith(prefix + "_")
                for prefix in CRATE_PREFIXES
            ):
                version = line.split("=", 1)[1].strip().strip('"')
                wanted.setdefault(name, []).append(version)
            name = None
    return {crate: sorted(versions) for crate, versions in sorted(wanted.items())}


info = {
    "schema": 1,
    "project": "Syna",
    "tag": tag,
    "version": version,
    "versionCode": int(version_code) if version_code.isdigit() else version_code,
    "commit": head_commit,
    "tagCommit": tag_commit,
    "tagPresent": tag_present,
    "platform": platform,
    "generatedAt": datetime.datetime.now(datetime.timezone.utc).isoformat(),
    "versions": {
        "client": {
            "versionName": client_properties.get("syna.versionName", ""),
            "versionCode": client_properties.get("syna.versionCode", ""),
        },
        "server": {
            "versionName": server_properties.get("syna.server.versionName", ""),
            "versionCode": server_properties.get("syna.server.versionCode", ""),
        },
    },
    "workflow": {
        "name": os.environ.get("GITHUB_WORKFLOW", ""),
        "runId": os.environ.get("GITHUB_RUN_ID", ""),
        "runAttempt": os.environ.get("GITHUB_RUN_ATTEMPT", ""),
        "event": os.environ.get("GITHUB_EVENT_NAME", ""),
        "ref": os.environ.get("GITHUB_REF", ""),
        "repository": os.environ.get("GITHUB_REPOSITORY", ""),
    },
    "toolchains": {
        "rust": rust_channel,
        "rustc": run("rustc", "--version"),
        "cargo": run("cargo", "--version"),
        "jdk": java_version,
        "gradleWrapper": gradle_url,
        "gradleWrapperSha256": gradle_sha256,
        "androidNdkPath": ndk,
        "androidNdkRevision": ndk_revision,
    },
    "cargoLockSha256": sha256(lock),
    "cryptoCrates": lock_crypto_crates(lock),
    "actionPins": action_pins,
}
out.parent.mkdir(parents=True, exist_ok=True)
out.write_text(json.dumps(info, indent=2, sort_keys=True) + "\n", encoding="utf-8")
print(f"wrote {out}")
PY

release_note "build-info OK: $OUT"
