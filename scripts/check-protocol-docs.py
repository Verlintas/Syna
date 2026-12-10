#!/usr/bin/env python3
"""Check that the documented protocol version model matches the source (BASE-02).

Three values must agree, and a fourth must be consistent with them:

1. `ENVELOPE_VERSION` in core/src/envelope.rs;
2. `SUITE_CLASSIC` in core/src/envelope.rs;
3. the `envelope` / `suite_classic` / `generation` block in docs/protocol.md;
4. `[protocol] envelope` and `current_generation` in docs/compatibility.toml.

The protocol document also has to keep saying that v0.1.2 is a prekey/SPK
generation boundary rather than an envelope bump, because that sentence is the
thing readers get wrong.

Usage:
    python3 scripts/check-protocol-docs.py
"""

from __future__ import annotations

import re
import sys
import tomllib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ENVELOPE_RS = ROOT / "core" / "src" / "envelope.rs"
PROTOCOL = ROOT / "docs" / "protocol.md"
COMPAT = ROOT / "docs" / "compatibility.toml"
THREAT_MODEL = ROOT / "docs" / "threat-model.md"

BEGIN = "<!-- BEGIN PROTOCOL-VERSIONS -->"
END = "<!-- END PROTOCOL-VERSIONS -->"

errors: list[str] = []


def read(path: Path) -> str:
    if not path.is_file():
        errors.append(f"missing {path.relative_to(ROOT)}")
        return ""
    return path.read_text(encoding="utf-8")


def rust_const(name: str) -> int | None:
    text = read(ENVELOPE_RS)
    match = re.search(
        rf"^pub const {name}: u16 = (\d+);$", text, re.MULTILINE
    )
    if not match:
        errors.append(f"core/src/envelope.rs has no `pub const {name}: u16 = <int>;`")
        return None
    return int(match.group(1))


envelope = rust_const("ENVELOPE_VERSION")
suite = rust_const("SUITE_CLASSIC")

protocol_text = read(PROTOCOL)
start = protocol_text.find(BEGIN)
end = protocol_text.find(END, start)
block: dict[str, str] = {}
if start == -1 or end == -1:
    errors.append(f"docs/protocol.md needs {BEGIN} and {END}")
else:
    body = protocol_text[start + len(BEGIN) : end]
    for line in body.splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        match = re.fullmatch(r"([a-z_]+)\s*=\s*(.+)", line)
        if not match:
            errors.append(f"docs/protocol.md version block has a bad line: {line!r}")
            continue
        key, value = match.group(1), match.group(2).strip()
        if key in block:
            errors.append(f"docs/protocol.md version block repeats {key}")
        block[key] = value
    for key in ("envelope", "suite_classic", "generation"):
        if key not in block:
            errors.append(f"docs/protocol.md version block is missing {key}")

try:
    compat = tomllib.loads(read(COMPAT))
except tomllib.TOMLDecodeError as problem:
    errors.append(f"docs/compatibility.toml is not valid TOML: {problem}")
    compat = {}
protocol = compat.get("protocol", {})

if envelope is not None and "envelope" in block:
    if not re.fullmatch(r"\d+", block["envelope"]):
        errors.append("docs/protocol.md `envelope` must be an integer")
    elif int(block["envelope"]) != envelope:
        errors.append(
            f"docs/protocol.md says envelope {block['envelope']}, "
            f"core/src/envelope.rs says {envelope}"
        )
if suite is not None and "suite_classic" in block:
    if not re.fullmatch(r"\d+", block["suite_classic"]):
        errors.append("docs/protocol.md `suite_classic` must be an integer")
    elif int(block["suite_classic"]) != suite:
        errors.append(
            f"docs/protocol.md says suite {block['suite_classic']}, "
            f"core/src/envelope.rs says {suite}"
        )

if envelope is not None and "envelope" in protocol:
    if protocol["envelope"] != envelope:
        errors.append(
            f"docs/compatibility.toml says envelope {protocol['envelope']}, "
            f"core/src/envelope.rs says {envelope}"
        )

generation = block.get("generation", "").strip('"')
if generation and protocol.get("current_generation") not in (None, generation):
    errors.append(
        f"docs/protocol.md generation {generation!r} != "
        f"docs/compatibility.toml current_generation "
        f"{protocol.get('current_generation')!r}"
    )

# The generation-boundary sentence is the point of BASE-02: keep it explicit.
boundary = re.compile(
    r"v0\.1\.2[^.]{0,200}(prekey|SPK)[^.]{0,200}(not a new envelope|envelope)",
    re.IGNORECASE | re.DOTALL,
)
if not boundary.search(protocol_text):
    errors.append(
        "docs/protocol.md no longer states that the v0.1.2 prekey/SPK change "
        "is a generation boundary, not an envelope bump"
    )

if errors:
    for error in errors:
        print(f"error: {error}", file=sys.stderr)
    print(f"protocol docs check FAILED ({len(errors)} error(s))", file=sys.stderr)
    sys.exit(1)
print(
    f"protocol docs OK: envelope {envelope}, suite {suite}, generation {generation}"
)